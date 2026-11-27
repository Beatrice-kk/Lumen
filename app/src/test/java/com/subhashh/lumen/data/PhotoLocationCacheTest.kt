package com.subhashh.lumen.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PhotoLocationCacheTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val first = item(1)
    private val second = item(2)
    private val hidden = item(3).copy(uri = Uri.parse("file:///storage/hidden/3.jpg"))

    @Test fun locationsAreCollectedOnlyByAnExplicitScanAndRememberAbsence() = runBlocking {
        val reads = mutableListOf<Long>()
        PhotoLocationCache(context, { true }, { "volume" }) {
            reads += it.id
            if (it == first) MediaLocation.fromCoordinates(0.0, 0.0)
            else MediaLocation.missing(LocationStatus.Absent)
        }.use { cache ->
            val visible = listOf(first, second, hidden)
            assertEquals(PhotoLocationSnapshot(emptyList(), 2), cache.cached(visible))
            assertTrue(reads.isEmpty())
            val scanned = cache.scan(visible) { _, _ -> }
            assertEquals(PhotoLocationSnapshot(listOf(LocatedMedia(first, GeoPoint(0.0, 0.0))), 0), scanned)
            assertEquals(scanned, cache.cached(visible))
            assertEquals(scanned, cache.scan(visible) { _, _ -> })
            assertEquals(listOf(1L, 2L), reads)
        }
    }

    @Test fun cacheNeverShowsRowsOutsideTheCurrentLibraryOrWithoutPermission() = runBlocking {
        var allowed = true
        PhotoLocationCache(context, { allowed }, { "volume" }) { item ->
            MediaLocation.fromCoordinates(item.id.toDouble(), 120.0)
        }.use { cache ->
            cache.scan(listOf(first, second)) { _, _ -> }
            // Deleted, moved to Hidden, excluded and outside a partial grant all disappear from the library list.
            assertEquals(listOf(second), cache.cached(listOf(second)).located.map { it.item })
            allowed = false
            assertTrue(cache.cached(listOf(first, second)).located.isEmpty())
            assertTrue(cache.scan(listOf(first)) { _, _ -> }.located.isEmpty())
        }
    }

    @Test fun fileChangesAndProviderResetsInvalidateLocationsAndFailuresCanBeRetried() = runBlocking {
        var volume = "before-reset"
        var deniedRead = false
        PhotoLocationCache(context, { true }, { volume }) { item ->
            if (deniedRead) MediaLocation.missing(LocationStatus.OriginalUnavailable)
            else MediaLocation.fromCoordinates(item.modified.toDouble(), 120.0)
        }.use { cache ->
            cache.scan(listOf(first)) { _, _ -> }
            val edited = first.copy(modified = 2L)
            assertEquals(PhotoLocationSnapshot(emptyList(), 1), cache.cached(listOf(edited)))
            deniedRead = true
            assertEquals(PhotoLocationSnapshot(emptyList(), 1), cache.scan(listOf(edited)) { _, _ -> })
            deniedRead = false
            assertEquals(GeoPoint(2.0, 120.0), cache.scan(listOf(edited)) { _, _ -> }.located.single().point)
            volume = "after-reset"
            assertEquals(PhotoLocationSnapshot(emptyList(), 1), cache.cached(listOf(edited)))
        }
    }

    @Test fun cancellationPersistsThePartialBatchAndResumesAfterReopening() = runBlocking {
        var scan: Job? = null
        val reads = mutableListOf<Long>()
        val reader: (MediaItem) -> MediaLocation = {
            reads += it.id
            if (it == first) scan?.cancel()
            MediaLocation.fromCoordinates(it.id.toDouble(), 120.0)
        }
        val visible = listOf(first, second)
        PhotoLocationCache(context, { true }, { "volume" }, readLocation = reader).use { cache ->
            launch {
                scan = coroutineContext.job
                cache.scan(visible) { _, _ -> }
            }.join()
        }
        PhotoLocationCache(context, { true }, { "volume" }, readLocation = reader).use { cache ->
            assertEquals(listOf(first), cache.cached(visible).located.map { it.item })
            assertEquals(1, cache.cached(visible).remaining)
            assertEquals(visible, cache.scan(visible) { _, _ -> }.located.map { it.item })
            assertEquals(listOf(1L, 2L), reads)
        }
    }

    @Test fun folderLocationsDisappearWhenTheGrantIsRevokedButExistingCoordinatesRemain() = runBlocking {
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:DCIM/Test")
        var grants = listOf(checkNotNull(LocationFolder.fromUri(tree)))
        PhotoLocationCache(context, { true }, { "volume" }, folderGrants = { grants }) {
            if (it == first) MediaLocation.fromCoordinates(0.0, 0.0) else MediaLocation.missing(LocationStatus.Absent)
        }.use { cache ->
            cache.scan(listOf(first, second)) { _, _ -> }
            cache.writableDatabase.execSQL(
                "INSERT INTO folder_positions VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(second.uri.toString(), "volume", second.modified, second.size, -30.0, -70.0, tree.toString()),
            )
            assertEquals(GeoPoint(-30.0, -70.0), cache.cachedPosition(second))
            assertEquals(listOf(first, second), cache.cached(listOf(first, second)).located.map { it.item })
            grants = emptyList()
            assertEquals(null, cache.cachedPosition(second))
            assertEquals(listOf(first), cache.cached(listOf(first, second)).located.map { it.item })
        }
    }

    @Test fun legacyLocationDatabaseCanInitializeFolderRecoveryWithoutLosingLocations() = runBlocking<Unit> {
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:DCIM/Test")
        val folders = listOf(checkNotNull(LocationFolder.fromUri(tree)))
        PhotoLocationCache(context, { true }, { "volume" }, folderGrants = { folders }) {
            MediaLocation.fromCoordinates(0.0, 0.0)
        }.use { cache ->
            cache.scan(listOf(first)) { _, _ -> }
            cache.writableDatabase.execSQL("DROP TABLE scanned_location_folders")
        }
        PhotoLocationCache(context, { true }, { "volume" }, folderGrants = { folders }).use { cache ->
            assertEquals(0, cache.recoverFolders(listOf(first), incremental = true) {}.candidates)
            assertEquals(1, cache.recoverFolders(listOf(first)) {}.existing)
            assertEquals(1, cache.recoverFolders(listOf(first), incremental = true) {}.candidates)
            assertEquals(GeoPoint(0.0, 0.0), cache.cachedPosition(first))
        }
    }

    @Test fun clearingFolderRecoveryPreservesOrdinaryLocationsAndRequiresAnExplicitRestart() = runBlocking<Unit> {
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:DCIM/Test")
        val folders = listOf(checkNotNull(LocationFolder.fromUri(tree)))
        PhotoLocationCache(context, { true }, { "volume" }, folderGrants = { folders }) {
            MediaLocation.fromCoordinates(0.0, 0.0)
        }.use { cache ->
            cache.scan(listOf(first)) { _, _ -> }
            cache.recoverFolders(listOf(first)) {}
            cache.writableDatabase.execSQL(
                "INSERT INTO folder_positions VALUES (?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(second.uri.toString(), "volume", second.modified, second.size, -30.0, -70.0, tree.toString()),
            )
            assertEquals(GeoPoint(-30.0, -70.0), cache.cachedPosition(second))
            assertEquals(1, cache.recoverFolders(listOf(first), incremental = true) {}.candidates)
            val changes = cache.folderChanges.value
            cache.clearFolderRecovery()
            assertEquals(changes + 1, cache.folderChanges.value)
            assertNull(cache.recoveryReport.value)
        }
        PhotoLocationCache(context, { true }, { "volume" }, folderGrants = { folders }).use { cache ->
            assertEquals(GeoPoint(0.0, 0.0), cache.cachedPosition(first))
            assertNull(cache.cachedPosition(second))
            assertEquals(0, cache.recoverFolders(listOf(first), incremental = true) {}.candidates)
            assertEquals(1, cache.recoverFolders(listOf(first)) {}.existing)
            assertEquals(1, cache.recoverFolders(listOf(first), incremental = true) {}.candidates)
        }
    }

    private fun item(id: Long) = MediaItem(
        id, Uri.parse("content://media/external/images/media/$id"), "image/jpeg", false,
        1, 0, false, "DCIM/Test/", 1, "Test", 1, 1, 1, "$id.jpg", 7L,
    )
}
