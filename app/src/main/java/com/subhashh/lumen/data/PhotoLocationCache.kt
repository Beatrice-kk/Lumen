package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LocatedMedia(val item: MediaItem, val point: GeoPoint)
internal data class PhotoLocationSnapshot(val located: List<LocatedMedia>, val remaining: Int)

/** Local cache of the visible library. Opening Places reads the cache only. */
internal class PhotoLocationCache(
    context: Context,
    private val canRead: () -> Boolean = { hasMediaLocationPermission(context) },
    private val mediaVersion: () -> String? = { storeVersion(context) },
    private val readLocation: (MediaItem) -> MediaLocation = { readLocationOnly(context, it) },
) : SQLiteOpenHelper(context, File(context.noBackupFilesDir, "photo-locations.db").absolutePath, null, 1) {
    private data class Record(val modified: Long, val bytes: Long, val point: GeoPoint?) {
        fun matches(item: MediaItem) = modified == item.modified && bytes == item.size
    }

    private val write = Mutex()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE positions (uri TEXT PRIMARY KEY NOT NULL, store_version TEXT NOT NULL,
                modified INTEGER NOT NULL, bytes INTEGER NOT NULL, latitude REAL, longitude REAL)""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Rebuild this derived cache if its schema changes.
        db.execSQL("DROP TABLE positions")
        onCreate(db)
    }

    suspend fun cachedPosition(item: MediaItem): GeoPoint? = withContext(Dispatchers.IO) {
        if (!ExternalMedia.isMediaStore(item.uri) || !canRead()) return@withContext null
        val version = mediaVersion() ?: return@withContext null
        readableDatabase.query(
            "positions", arrayOf("latitude", "longitude"),
            "uri = ? AND store_version = ? AND modified = ? AND bytes = ?",
            arrayOf(cacheKey(item), version, item.modified.toString(), item.size.toString()),
            null, null, null,
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0) || cursor.isNull(1) || !canRead()) null
            else GeoPoint(cursor.getDouble(0), cursor.getDouble(1))
        }
    }

    /** Remembers only a user-selected document that Android maps to this same library item. */
    suspend fun rememberDocument(context: Context, item: MediaItem, document: Uri): Boolean = withContext(Dispatchers.IO) {
        if (!ExternalMedia.isMediaStore(item.uri) || !canRead() || item.isVideo) return@withContext false
        val version = mediaVersion() ?: return@withContext false
        val before = stamp(context, item.uri) ?: return@withContext false
        if (!matchesDocument(context, item.id, before, document)) {
            logLocationStage(context, "documentLocation=unmatched")
            return@withContext false
        }
        val point = openExif(context, document).readLocation().point ?: return@withContext false
        if (!canRead() || mediaVersion() != version || stamp(context, item.uri) != before) return@withContext false
        save(version, mapOf(cacheKey(item) to Record(before.modified, before.bytes, point)))
        logLocationStage(context, "documentLocation=stored")
        true
    }

    suspend fun cached(visible: List<MediaItem>): PhotoLocationSnapshot = withContext(Dispatchers.IO) {
        val items = eligible(visible)
        if (!canRead()) return@withContext PhotoLocationSnapshot(emptyList(), items.size)
        val records = mediaVersion()?.let(::read).orEmpty()
        val located = ArrayList<LocatedMedia>()
        var missing = 0
        for (item in items) {
            ensureActive()
            val record = records[cacheKey(item)]?.takeIf { it.matches(item) }
            if (record == null) missing++
            else record.point?.let { located += LocatedMedia(item, it) }
        }
        if (canRead()) PhotoLocationSnapshot(located, missing) else PhotoLocationSnapshot(emptyList(), items.size)
    }

    suspend fun scan(visible: List<MediaItem>, onProgress: (done: Int, total: Int) -> Unit): PhotoLocationSnapshot =
        withContext(Dispatchers.IO) {
            write.withLock {
                val items = eligible(visible)
                if (!canRead()) return@withLock PhotoLocationSnapshot(emptyList(), items.size)
                val version = mediaVersion()
                val records = version?.let(::read).orEmpty()
                val located = ArrayList<LocatedMedia>()
                val pending = items.count { records[cacheKey(it)]?.matches(it) != true }
                val batch = LinkedHashMap<String, Record>()
                var done = 0
                var failures = 0
                onProgress(done, pending)
                try {
                    for (item in items) {
                        ensureActive()
                        val key = cacheKey(item)
                        val known = records[key]?.takeIf { it.matches(item) }
                        if (known != null) {
                            known.point?.let { located += LocatedMedia(item, it) }
                            continue
                        }
                        if (!canRead()) return@withLock PhotoLocationSnapshot(emptyList(), items.size)
                        val location = readLocation(item)
                        if (location.status == LocationStatus.Available || location.status == LocationStatus.Absent) {
                            batch[key] = Record(item.modified, item.size, location.point)
                            location.point?.let { located += LocatedMedia(item, it) }
                        } else {
                            failures++
                        }
                        done++
                        if (done % 32 == 0 || done == pending) {
                            if (version != null) save(version, batch)
                            batch.clear()
                            onProgress(done, pending)
                        }
                    }
                } catch (error: CancellationException) {
                    if (version != null && batch.isNotEmpty() && canRead()) {
                        runCatching { save(version, batch) }
                    }
                    throw error
                }
                // Rows outside the current library are never queried by the UI. Prune them on an
                // explicit refresh, along with caches for detached volumes or MediaStore resets.
                if (version != null) prune(version, items, records.keys)
                if (canRead()) PhotoLocationSnapshot(located, failures)
                else PhotoLocationSnapshot(emptyList(), items.size)
            }
        }

    private fun read(version: String): Map<String, Record> = readableDatabase.query(
        "positions", arrayOf("uri", "modified", "bytes", "latitude", "longitude"),
        "store_version = ?", arrayOf(version), null, null, null,
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                val point = if (cursor.isNull(3) || cursor.isNull(4)) null
                else GeoPoint(cursor.getDouble(3), cursor.getDouble(4))
                put(cursor.getString(0), Record(cursor.getLong(1), cursor.getLong(2), point))
            }
        }
    }

    private fun save(version: String, batch: Map<String, Record>) = transaction {
        for ((uri, record) in batch) {
            val values = ContentValues().apply {
                put("uri", uri)
                put("store_version", version)
                put("modified", record.modified)
                put("bytes", record.bytes)
                put("latitude", record.point?.latitude)
                put("longitude", record.point?.longitude)
            }
            insertWithOnConflict("positions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun prune(version: String, visible: List<MediaItem>, keys: Set<String>) = transaction {
        val current = visible.mapTo(HashSet(), ::cacheKey)
        delete("positions", "store_version != ?", arrayOf(version))
        for (stale in keys) if (stale !in current) delete("positions", "uri = ?", arrayOf(stale))
    }

    private fun transaction(action: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.action()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun eligible(visible: List<MediaItem>): List<MediaItem> =
        visible.filter { ExternalMedia.isMediaStore(it.uri) }

    private fun cacheKey(item: MediaItem): String {
        val collection = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return ContentUris.withAppendedId(collection, item.id).toString()
    }

    private data class Stamp(
        val volume: String,
        val modified: Long,
        val bytes: Long,
        val folder: String?,
        val name: String?,
    )

    private fun stamp(context: Context, uri: Uri): Stamp? = context.contentResolver.query(
        uri, arrayOf(
            MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
        ),
        null, null, null,
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            Stamp(cursor.getString(0), cursor.getLong(1), cursor.getLong(2), cursor.getString(3), cursor.getString(4))
        } else null
    }

    private fun matchesDocument(context: Context, id: Long, expected: Stamp, document: Uri): Boolean {
        val matchesMapping = runCatching {
            val mapped = MediaStore.getMediaUri(context, document) ?: return@runCatching false
            if (!ExternalMedia.isMediaStore(mapped) || ContentUris.parseId(mapped) != id) return@runCatching false
            val volume = MediaStore.getVolumeName(mapped)
            volume == expected.volume || (volume == MediaStore.VOLUME_EXTERNAL && stamp(context, mapped) == expected)
        }.getOrDefault(false)
        if (matchesMapping) return true
        if (document.authority != "com.android.externalstorage.documents" || !DocumentsContract.isDocumentUri(context, document)) {
            return false
        }
        val name = expected.name ?: return false
        val volume = if (expected.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) "primary" else expected.volume
        val relative = expected.folder?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { "$it/$name" } ?: name
        // The system storage provider identifies documents by volume and relative path.
        return DocumentsContract.getDocumentId(document) == "$volume:$relative"
    }

    private companion object {
        fun storeVersion(context: Context): String? = runCatching {
            MediaStore.getExternalVolumeNames(context).sorted().joinToString("|") { name ->
                "$name:${MediaStore.getVersion(context, name)}"
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
