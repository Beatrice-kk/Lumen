package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.MediaStore
import java.io.File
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

    suspend fun cached(visible: List<MediaItem>): PhotoLocationSnapshot = withContext(Dispatchers.IO) {
        val items = eligible(visible)
        if (!canRead()) return@withContext PhotoLocationSnapshot(emptyList(), items.size)
        val records = mediaVersion()?.let(::read).orEmpty()
        val located = ArrayList<LocatedMedia>()
        var missing = 0
        for (item in items) {
            ensureActive()
            val record = records[item.uri.toString()]?.takeIf { it.matches(item) }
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
                val pending = items.count { records[it.uri.toString()]?.matches(it) != true }
                val batch = LinkedHashMap<String, Record>()
                var done = 0
                var failures = 0
                onProgress(done, pending)
                for (item in items) {
                    ensureActive()
                    val key = item.uri.toString()
                    val known = records[key]?.takeIf { it.matches(item) }
                    if (known != null) {
                        known.point?.let { located += LocatedMedia(item, it) }
                        continue
                    }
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
        val current = visible.mapTo(HashSet()) { it.uri.toString() }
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

    private companion object {
        fun storeVersion(context: Context): String? = runCatching {
            MediaStore.getExternalVolumeNames(context).sorted().joinToString("|") { name ->
                "$name:${MediaStore.getVersion(context, name)}"
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
