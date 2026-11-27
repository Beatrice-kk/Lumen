package com.subhashh.lumen.data

import android.content.ContentUris
import android.content.ContextWrapper
import android.net.Uri
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** The public fixture set is installed separately under Pictures/LumenCN-Phase3-Public. */
@RunWith(AndroidJUnit4::class)
class PhotoLocationDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun readsPublicFixturesThroughMediaStore() = runBlocking {
        val media = fixtures().associateBy { it.name }
        assertEquals(6, media.size)
        val expected = mapOf(
            "beijing-public.jpg" to GeoPoint(39.9055, 116.3976),
            "hangzhou-rotated.jpg" to GeoPoint(30.2472, 120.1451),
            "shanghai-motion.jpg" to GeoPoint(31.2304, 121.4737),
            "origin.jpg" to GeoPoint(0.0, 0.0),
        )
        for ((file, point) in expected) {
            val details = MediaDetailsLoader.load(context, media.getValue(file))
            assertEquals(file, LocationStatus.Available, details.locationStatus)
            val actual = checkNotNull(details.location)
            assertEquals(file, point.latitude, actual.latitude, 0.0001)
            assertEquals(file, point.longitude, actual.longitude, 0.0001)
        }
        val missing = MediaDetailsLoader.load(context, media.getValue("no-gps.jpg"))
        assertEquals(LocationStatus.Absent, missing.locationStatus)
        assertNull(missing.location)
    }

    @Test fun readsThePublicRawVideoAndReportsProviderRedactionSeparately() = runBlocking {
        val fixture = File(context.cacheDir, "phase3-sydney-video.mp4")
        assertEquals("bcc666580a29f94c5c9eec388ba2c21a39211845cd7928c4013f523c830c9276", hash(fixture.readBytes()))
        fun assertSydney(point: GeoPoint?) {
            assertNotNull(point)
            assertEquals(-33.8568, checkNotNull(point).latitude, 0.0001)
            assertEquals(151.2153, point.longitude, 0.0001)
        }
        fixture.inputStream().use { assertSydney(readLocationBox(it.channel)?.point) }
        val video = fixtures().single { it.name == "sydney-video.mp4" }
        val original = MediaStore.setRequireOriginal(video.uri)
        val bytes = context.contentResolver.openInputStream(original)?.use { it.readBytes() } ?: error("No fixture stream")
        val details = MediaDetailsLoader.load(context, video)
        val hasLoci = bytes.toString(Charsets.ISO_8859_1).contains("loci")
        logLocationStage(context, "publicVideoOriginalMatches=${hash(bytes) == hash(fixture.readBytes())} publicVideoHasLoci=$hasLoci")
        if (hasLoci || details.location != null) {
            assertEquals(LocationStatus.Available, details.locationStatus)
            assertSydney(details.location)
        } else {
            assertEquals(LocationStatus.Absent, details.locationStatus)
            assertNull(details.location)
        }
    }

    private fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun authorizedFoldersRecoverRealVisibleMediaAndReuseTheCache() = runBlocking {
        val folders = LocationFolder.granted(context)
        assertTrue("The device test needs an explicitly authorized camera folder", folders.isNotEmpty())
        val exclusions = LumenPrefs(context).exclusions
        val visible = MediaRepository(context).loadLibrary().filterNot { exclusions.covers(it) }
            .filter { item -> folders.any { it.includes(item.relativePath) } }.takeLast(32)
        assertTrue(visible.isNotEmpty())
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "folder-locations-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = temp
        }
        try {
            val initial = PhotoLocationCache(isolated).use { cache ->
                assertEquals(0, cache.recoverFolders(visible, incremental = true) {}.candidates)
                val initialLibrary = visible.dropLast(1)
                val report = cache.recoverFolders(initialLibrary) {}
                android.util.Log.i("LumenFolderTest", report.toString())
                assertEquals(initialLibrary.size, report.processed)
                assertTrue(report.recovered > 0)
                val visibleIds = initialLibrary.map { it.id }.toSet()
                cache.cached(initialLibrary).located.also {
                    assertEquals(report.recovered, it.size)
                    assertTrue(it.all { row -> row.item.id in visibleIds })
                }
            }
            PhotoLocationCache(isolated).use { cache ->
                assertEquals(initial, cache.cached(visible).located)
                val incremental = cache.recoverFolders(visible, incremental = true) {}
                assertEquals(1, incremental.recovered + incremental.absent)
                assertEquals(0, cache.recoverFolders(visible) {}.recovered)
                assertEquals(initial.first().point, cache.cachedPosition(initial.first().item))
                assertNull(cache.cachedPosition(initial.first().item.copy(modified = 0)))
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun cancelledRecoveryKeepsCommittedResultsAndCanResumeAfterReopening() = runBlocking<Unit> {
        val folders = LocationFolder.granted(context)
        val exclusions = LumenPrefs(context).exclusions
        val visible = MediaRepository(context).loadLibrary()
            .filter { item -> !exclusions.covers(item) && folders.any { it.includes(item.relativePath) } }
            .takeLast(96)
        assertTrue("The device test requires more than one batch of authorized media", visible.size > 32)
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "folder-cancel-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = temp
        }
        try {
            val partial = PhotoLocationCache(isolated).use { cache ->
                val scan = launch {
                    cache.recoverFolders(visible) { report ->
                        if (report.processed >= 32) cancel()
                    }
                }
                scan.join()
                assertTrue(scan.isCancelled)
                checkNotNull(cache.recoveryReport.value)
            }
            assertEquals(32, partial.processed)
            assertTrue(partial.recovered > 0)
            var effectiveFolders = folders
            PhotoLocationCache(isolated, folderGrants = { effectiveFolders }).use { cache ->
                assertEquals(partial.recovered, cache.cached(visible).located.size)
                assertEquals(0, cache.recoverFolders(visible, incremental = true) {}.candidates)
                val resumed = cache.recoverFolders(visible) {}
                assertEquals(partial.recovered + partial.absent, resumed.existing)
                assertEquals(visible.size, resumed.processed)
                assertEquals(partial.recovered + resumed.recovered, cache.cached(visible).located.size)
                effectiveFolders = emptyList()
                assertTrue(cache.cached(visible).located.isEmpty())
                assertEquals(0, cache.recoverFolders(visible, incremental = true) {}.candidates)
                effectiveFolders = folders
                assertEquals(partial.recovered + resumed.recovered, cache.cached(visible).located.size)
                val startAgain = cache.cached(visible).located.first().item
                cache.clearFolderRecovery()
                assertTrue(cache.cached(visible).located.isEmpty())
                assertNull(cache.cachedPosition(startAgain))
                assertEquals(0, cache.recoverFolders(listOf(startAgain), incremental = true) {}.candidates)
                assertEquals(folders, LocationFolder.granted(context))
                assertEquals(1, cache.recoverFolders(listOf(startAgain)) {}.recovered)
                android.util.Log.i("LumenRecoveryLifecycle", "cancelledAfter=${partial.processed} " +
                    "committed=${partial.recovered} resumed=${resumed.processed} reused=${resumed.existing} " +
                    "newLocations=${resumed.recovered} unavailableGrantFiltersCache=true clearedAndRestarted=true")
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun measuresInitialRecoveryAndCachedRescans() = runBlocking<Unit> {
        val folders = LocationFolder.granted(context)
        val exclusions = LumenPrefs(context).exclusions
        val visible = MediaRepository(context).loadLibrary()
            .filter { item -> !exclusions.covers(item) && folders.any { it.includes(item.relativePath) } }
            .takeLast(512)
        assertTrue("The device test needs at least two batches of authorized media", visible.size >= 64)
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "folder-performance-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = temp
        }
        try {
            PhotoLocationCache(isolated).use { cache ->
                val fdPath = File("/proc/self/fd")
                val initialPssKb = Debug.getPss()
                val initialFds = fdPath.list()?.size
                var largestSampledPssKb = initialPssKb
                val start = SystemClock.elapsedRealtime()
                val initial = cache.recoverFolders(visible) { report ->
                    if (report.processed % 128 == 0) {
                        largestSampledPssKb = maxOf(largestSampledPssKb, Debug.getPss())
                    }
                }
                val coldMs = SystemClock.elapsedRealtime() - start
                assertEquals(visible.size, initial.processed)
                assertTrue(initial.recovered > 0)
                val warmMs = List(3) {
                    val warmStart = SystemClock.elapsedRealtime()
                    val report = cache.recoverFolders(visible, incremental = true) {}
                    val duration = SystemClock.elapsedRealtime() - warmStart
                    assertEquals(visible.size, report.processed)
                    assertEquals(initial.recovered + initial.absent, report.existing)
                    assertEquals(0, report.recovered)
                    duration
                }
                android.util.Log.i("LumenRecoveryPerformance", "items=${initial.processed} " +
                    "recovered=${initial.recovered} cached=${initial.recovered + initial.absent} " +
                    "freshCacheMs=$coldMs incrementalMs=$warmMs initialPssKb=$initialPssKb " +
                    "largestSampledPssKb=$largestSampledPssKb finalPssKb=${Debug.getPss()} " +
                    "initialFds=$initialFds finalFds=${fdPath.list()?.size}")
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun cachesPublicLocationsAndMatchesChineseNamesAfterReopening() = runBlocking {
        val photos = fixtures().filterNot { it.isVideo }
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "public-locations-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = temp
        }
        try {
            PhotoLocationCache(isolated).use { cache ->
                assertEquals(photos.size, cache.cached(photos).remaining)
                assertEquals(4, cache.scan(photos) { _, _ -> }.located.size)
            }
            PhotoLocationCache(isolated).use { cache ->
                val existing = cache.cached(photos)
                assertEquals(0, existing.remaining)
                val groups = PlaceLookup.groupChineseMedia(context, existing.located)
                val queries = mapOf(
                    "杭州" to "hangzhou-rotated.jpg",
                    "杭州市" to "hangzhou-rotated.jpg",
                    "浙江" to "hangzhou-rotated.jpg",
                    "西湖区" to "hangzhou-rotated.jpg",
                    "上海" to "shanghai-motion.jpg",
                    "北京" to "beijing-public.jpg",
                )
                for ((query, file) in queries) {
                    assertEquals(listOf(file), groups.filter { it.name.matchesPlaceQuery(query) }
                        .flatMap { it.photos }.map { it.item.name })
                }
                val removed = photos.filterNot { it.name == "hangzhou-rotated.jpg" }
                assertEquals(3, cache.cached(removed).located.size)
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun selectedPhotoNeverGuessesMissingGpsDirections() = runBlocking {
        val id = InstrumentationRegistry.getArguments().getString("selectedImageId")?.toLongOrNull()
        assumeTrue(id != null)
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), checkNotNull(id))
        val item = checkNotNull(ExternalMedia.item(context, uri, "image/jpeg"))
        if (InstrumentationRegistry.getArguments().getString("probeExif") == "true") {
            probeOriginal(uri, ExifInterface.TAG_GPS_LATITUDE_REF, "NS")
            probeOriginal(uri, ExifInterface.TAG_GPS_LONGITUDE_REF, "EW")
        }
        val details = MediaDetailsLoader.load(context, item)
        if (details.locationStatus == LocationStatus.Available) assertNotNull(details.location)
        else {
            assertEquals(LocationStatus.IncompleteOriginal, details.locationStatus)
            assertNull(details.location)
        }
    }

    private fun probeOriginal(uri: Uri, tag: String, axis: String) {
        val resolver = context.contentResolver
        val original = MediaStore.setRequireOriginal(uri)
        val range = openExif(context, original).getAttributeRange(tag) ?: return
        logLocationStage(context, "sourceProbeOffset=${range[0]} size=${range[1]}")
        val modes = listOf(original to "original", uri to "normal")
        fun readByte(input: FileInputStream): String {
            input.channel.position(range[0])
            val first = input.read()
            return when {
                first < 0 -> "eof"
                first == 0 -> "zero"
                first.toChar() in axis -> "valid"
                else -> "other"
            }
        }
        for ((source, label) in modes) {
            val fd = resolver.openFileDescriptor(source, "r") ?: continue
            val axisByte = ParcelFileDescriptor.AutoCloseInputStream(fd).use(::readByte)
            logLocationStage(context, "sourceProbe=$label axisByte=$axisByte")
        }
        val typed = runCatching {
            val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
            resolver.openTypedAssetFileDescriptor(original, "image/jpeg", options)?.use { asset ->
                asset.createInputStream().use(::readByte)
            }
        }.getOrNull()
        val originalFormat = runCatching {
            resolver.openFileDescriptor(original, "r")?.use { fd ->
                val preserved = MediaStore.getOriginalMediaFormatFileDescriptor(context, fd)
                ParcelFileDescriptor.AutoCloseInputStream(preserved).use(::readByte)
            }
        }.getOrNull()
        logLocationStage(context, "sourceProbe=typedOriginal axisByte=$typed formatOriginal=$originalFormat")
        @Suppress("DEPRECATION")
        val path = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val raw = path?.let {
            runCatching {
                FileInputStream(it).use(::readByte)
            }.getOrNull()
        }
        logLocationStage(context, "sourceProbe=filesystem axisByte=$raw")
    }

    private suspend fun fixtures(): List<MediaItem> {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val entries = context.contentResolver.query(
            files,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.MIME_TYPE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf("Pictures/LumenCN-Phase3-Public/"),
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }.orEmpty()
        return entries.map { (id, mime) ->
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val collection = if (mime.startsWith("video/")) MediaStore.Video.Media.getContentUri(volume)
            else MediaStore.Images.Media.getContentUri(volume)
            checkNotNull(ExternalMedia.item(context, ContentUris.withAppendedId(collection, id), mime))
        }
    }
}
