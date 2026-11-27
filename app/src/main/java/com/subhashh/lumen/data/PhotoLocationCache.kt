package com.subhashh.lumen.data

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LocatedMedia(val item: MediaItem, val point: GeoPoint)
internal data class PhotoLocationSnapshot(val located: List<LocatedMedia>, val remaining: Int)

/** Local cache of the visible library. Opening Places reads the cache only. */
internal class PhotoLocationCache(
    private val context: Context,
    private val canRead: () -> Boolean = { hasMediaLocationPermission(context) },
    private val mediaVersion: () -> String? = { storeVersion(context) },
    private val folderGrants: () -> List<LocationFolder> = { LocationFolder.granted(context) },
    private val readLocation: (MediaItem) -> MediaLocation = { readLocationOnly(context, it) },
) : SQLiteOpenHelper(context, File(context.noBackupFilesDir, "photo-locations.db").absolutePath, null, 1) {
    private data class Record(val modified: Long, val bytes: Long, val point: GeoPoint?, val sourceTree: String? = null) {
        fun matches(item: MediaItem) = modified == item.modified && bytes == item.size
    }

    private val write = Mutex()
    private val recoveryChanges = MutableStateFlow(0L)
    val folderChanges = recoveryChanges.asStateFlow()
    private val lastRecovery = MutableStateFlow<LocationRecoveryReport?>(null)
    val recoveryReport = lastRecovery.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE positions (uri TEXT PRIMARY KEY NOT NULL, store_version TEXT NOT NULL,
                modified INTEGER NOT NULL, bytes INTEGER NOT NULL, latitude REAL, longitude REAL)""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS scanned_location_folders (uri TEXT PRIMARY KEY NOT NULL)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS folder_positions (uri TEXT PRIMARY KEY NOT NULL, store_version TEXT NOT NULL,
               modified INTEGER NOT NULL, bytes INTEGER NOT NULL, latitude REAL, longitude REAL, source_tree TEXT NOT NULL)""",
        )
    }

    suspend fun cachedPosition(item: MediaItem): GeoPoint? = withContext(Dispatchers.IO) {
        if (!ExternalMedia.isMediaStore(item.uri) || !canRead()) return@withContext null
        val version = mediaVersion() ?: return@withContext null
        val grants = treeKeys()
        val selection = "uri = ? AND store_version = ? AND modified = ? AND bytes = ?"
        val args = arrayOf(cacheKey(item), version, item.modified.toString(), item.size.toString())
        readableDatabase.rawQuery(
            "SELECT latitude, longitude, NULL FROM positions WHERE $selection UNION ALL " +
                "SELECT latitude, longitude, source_tree FROM folder_positions WHERE $selection",
            args + args,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                if (!cursor.isNull(0) && !cursor.isNull(1) && canRead() &&
                    (cursor.isNull(2) || cursor.getString(2) in grants)) {
                    return@withContext GeoPoint(cursor.getDouble(0), cursor.getDouble(1))
                }
            }
            null
        }
    }

    suspend fun recoverFolders(
        visible: List<MediaItem>,
        incremental: Boolean = false,
        onProgress: (LocationRecoveryReport) -> Unit,
    ): LocationRecoveryReport = withContext(Dispatchers.IO) {
        write.withLock {
            if (!canRead()) return@withLock LocationRecoveryReport(0)
            val granted = folderGrants()
            if (granted.isEmpty()) return@withLock LocationRecoveryReport(0)
            val folders = if (incremental) {
                val initialized = readableDatabase.rawQuery("SELECT uri FROM scanned_location_folders", null).use {
                    buildSet { while (it.moveToNext()) add(it.getString(0)) }
                }
                granted.filter { it.uri.toString() in initialized }
            } else granted
            if (folders.isEmpty()) return@withLock LocationRecoveryReport(0)
            val items = eligible(visible).filter { item -> folders.any { it.includes(item.relativePath) } }
            val version = mediaVersion()
            var report = LocationRecoveryReport(items.size)
            if (!canRead() || version == null) return@withLock report.copy(denied = items.size)
            val known = read(version)
            val batch = LinkedHashMap<String, Record>()
            fun reportProgress() {
                if (!incremental) lastRecovery.value = report
                onProgress(report)
            }
            fun flush() {
                if (batch.isEmpty()) return
                val grants = if (canRead() && mediaVersion() == version) treeKeys() else emptySet()
                val permitted = batch.filterValues { it.sourceTree in grants }
                if (permitted.isNotEmpty()) save(version, permitted)
                val discarded = batch.values.filter { it.sourceTree !in grants }
                val lostLocations = discarded.count { it.point != null }
                report = report.copy(
                    recovered = report.recovered - lostLocations,
                    absent = report.absent - (discarded.size - lostLocations),
                    denied = report.denied + discarded.size,
                )
                batch.clear()
            }
            reportProgress()
            try {
                for (item in items) {
                    ensureActive()
                    val key = cacheKey(item)
                    val prior = known[key]?.takeIf { it.matches(item) }
                    val outcome = if (prior != null && (prior.point != null || prior.sourceTree != null)) {
                        RecoveryResult.Existing
                    } else if (!canRead()) {
                        RecoveryResult.Denied
                    } else {
                        try {
                            val before = stamp(context, item.uri)
                            val folder = folders.firstOrNull { it.volume == before?.volume && it.includes(item.relativePath) }
                            val doc = folder?.document(item.relativePath, item.name)
                            val original = doc?.let(::documentRevision)
                            if (before == null || folder == null || doc == null || original == null ||
                                before.modified != item.modified || before.bytes != item.size ||
                                before.folder != item.relativePath || before.name != item.name ||
                                original.first != before.bytes || original.second / 1000 != before.modified ||
                                !matchesDocument(context, item.id, before, doc)) {
                                RecoveryResult.Unmatched
                            } else {
                                val location = readLocationFromUri(context, item, doc)
                                if (documentRevision(doc) != original || stamp(context, item.uri) != before) {
                                    RecoveryResult.Unmatched
                                } else when (location.status) {
                                    LocationStatus.Available, LocationStatus.Absent -> {
                                        batch[key] = Record(item.modified, item.size, location.point, folder.uri.toString())
                                        if (location.point != null) RecoveryResult.Recovered else RecoveryResult.Absent
                                    }
                                    LocationStatus.IncompleteOriginal, LocationStatus.Invalid -> RecoveryResult.Incomplete
                                    LocationStatus.PermissionRequired -> RecoveryResult.Denied
                                    else -> RecoveryResult.Failed
                                }
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: SecurityException) {
                            RecoveryResult.Denied
                        } catch (_: Exception) {
                            RecoveryResult.Failed
                        }
                    }
                    report = when (outcome) {
                        RecoveryResult.Existing -> report.copy(existing = report.existing + 1)
                        RecoveryResult.Recovered -> report.copy(recovered = report.recovered + 1)
                        RecoveryResult.Absent -> report.copy(absent = report.absent + 1)
                        RecoveryResult.Incomplete -> report.copy(incomplete = report.incomplete + 1)
                        RecoveryResult.Denied -> report.copy(denied = report.denied + 1)
                        RecoveryResult.Unmatched -> report.copy(unmatched = report.unmatched + 1)
                        RecoveryResult.Failed -> report.copy(failed = report.failed + 1)
                    }.let { it.copy(processed = it.processed + 1) }
                    if (report.processed % 32 == 0 || report.processed == report.candidates) {
                        flush()
                        reportProgress()
                    }
                }
            } catch (error: CancellationException) {
                if (batch.isNotEmpty()) runCatching { flush() }
                if (!incremental) lastRecovery.value = report
                throw error
            } finally {
                if (report.recovered > 0 || report.absent > 0) recoveryChanges.update { it + 1 }
            }
            if (!incremental && canRead() && mediaVersion() == version) {
                val grants = treeKeys()
                transaction {
                    for (folder in folders) {
                        val key = folder.uri.toString()
                        if (key in grants) insertWithOnConflict("scanned_location_folders", null,
                            ContentValues().apply { put("uri", key) }, SQLiteDatabase.CONFLICT_IGNORE)
                    }
                }
            }
            report
        }
    }

    private enum class RecoveryResult { Existing, Recovered, Absent, Incomplete, Denied, Unmatched, Failed }

    suspend fun clearFolderRecovery() = withContext(Dispatchers.IO) {
        write.withLock {
            transaction {
                delete("folder_positions", null, null)
                delete("scanned_location_folders", null, null)
            }
            lastRecovery.value = null
            recoveryChanges.update { it + 1 }
        }
    }

    private fun documentRevision(uri: Uri): Pair<Long, Long>? = context.contentResolver.query(
        uri, arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null,
    )?.use {
        if (!it.moveToFirst() || it.isNull(0) || it.isNull(1)) null else it.getLong(0) to it.getLong(1)
    }

    private fun treeKeys(): Set<String> = folderGrants().mapTo(HashSet()) { it.uri.toString() }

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

    private fun read(version: String, grants: Set<String> = treeKeys()): Map<String, Record> = readableDatabase.rawQuery(
        "SELECT uri, modified, bytes, latitude, longitude, NULL FROM positions WHERE store_version = ? UNION ALL " +
            "SELECT uri, modified, bytes, latitude, longitude, source_tree FROM folder_positions WHERE store_version = ?",
        arrayOf(version, version),
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                val tree = cursor.getString(5)
                if (tree != null && tree !in grants) continue
                val point = if (cursor.isNull(3) || cursor.isNull(4)) null
                else GeoPoint(cursor.getDouble(3), cursor.getDouble(4))
                val key = cursor.getString(0)
                val record = Record(cursor.getLong(1), cursor.getLong(2), point, tree)
                val existing = get(key)
                if (existing == null || record.modified > existing.modified ||
                    (record.modified == existing.modified && existing.point == null)) put(key, record)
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
                if (record.sourceTree != null) put("source_tree", record.sourceTree)
            }
            val table = if (record.sourceTree != null) "folder_positions" else "positions"
            check(insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
        }
    }

    private fun prune(version: String, visible: List<MediaItem>, keys: Set<String>) = transaction {
        val current = visible.mapTo(HashSet(), ::cacheKey)
        delete("positions", "store_version != ?", arrayOf(version))
        delete("folder_positions", "store_version != ?", arrayOf(version))
        for (stale in keys) if (stale !in current) {
            delete("positions", "uri = ?", arrayOf(stale))
            delete("folder_positions", "uri = ?", arrayOf(stale))
        }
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
