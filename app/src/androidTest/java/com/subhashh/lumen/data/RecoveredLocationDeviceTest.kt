package com.subhashh.lumen.data

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Checks the real app cache after a user-initiated folder recovery. No media or location leaves the device. */
@RunWith(AndroidJUnit4::class)
class RecoveredLocationDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun restoredRecordsReachOriginalDetailsAndLocalPlaceLookup() = runBlocking<Unit> {
        val exclusions = LumenPrefs(context).exclusions
        val visible = MediaRepository(context).loadLibrary().filterNot { exclusions.covers(it) }
        val saved = SQLiteDatabase.openDatabase(File(context.noBackupFilesDir, "photo-locations.db").path,
            null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT uri FROM folder_positions WHERE latitude IS NOT NULL AND longitude IS NOT NULL", null).use {
                buildSet { while (it.moveToNext()) add(it.getString(0)) }
            }
        }
        assertTrue("Expected a completed authorized folder recovery", saved.isNotEmpty())
        val located = PhotoLocationCache(context).use { it.cached(visible).located }
        val recovered = located.filter { it.item.uri.toString() in saved }
        assertTrue("Expected visible restored positions", recovered.size >= 20)
        val folders = LocationFolder.granted(context)
        val samples = recovered.groupBy { (item, _) ->
            val folder = folders.firstOrNull { it.includes(item.relativePath) }
            folder?.uri to item.isVideo
        }.values.flatMap { group ->
            group.filterIndexed { index, _ -> index % (group.size / 20).coerceAtLeast(1) == 0 }.take(20)
        }
        var motionPhotos = 0
        var videos = 0
        for ((item, point) in samples) {
            val confirmed = folders.filter { it.includes(item.relativePath) }.any { folder ->
                val uri = folder.document(item.relativePath, item.name) ?: return@any false
                runCatching {
                    if (item.isVideo) {
                        if (readLocationFromUri(context, item, uri).point != point) false
                        else { videos++; true }
                    } else {
                        val exif = openExif(context, uri)
                        if (exif.readLocation().point != point) false
                        else {
                            if (MotionPhotos.canPlayJpeg(exif.getAttribute(ExifInterface.TAG_XMP))) motionPhotos++
                            true
                        }
                    }
                }.getOrDefault(false)
            }
            assertTrue("Recovered cached position differs from the selected original", confirmed)
            val normalItem = MediaDetailsLoader.load(context, item)
            assertTrue("Normal photo details did not show the recovered position", normalItem.location == point)
        }
        val groups = PlaceLookup.groupChineseMedia(context, recovered)
        assertTrue("Expected restored media in the local geographic index", groups.isNotEmpty())
        val group = groups.first()
        val query = group.name.city.ifEmpty { group.name.province }
        assertTrue("Actual restored item did not match its geographic query",
            groups.filter { it.name.matchesPlaceQuery(query) }.flatMap { it.photos }.contains(group.photos.first()))
        Log.i("LumenFolderAcceptance", "stored=${saved.size} visibleRestored=${recovered.size} totalVisibleLocations=${located.size} " +
            "checkedOriginalAndDetails=${samples.size} motion=$motionPhotos videos=$videos " +
            "still=${samples.size - motionPhotos - videos} geographicGroups=${groups.size} geoQueryMatched=true")
    }
}
