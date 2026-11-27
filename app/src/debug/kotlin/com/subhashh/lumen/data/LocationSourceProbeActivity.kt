package com.subhashh.lumen.data

import android.content.ContentUris
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Temporary debug probe. Outputs only result classes and counts. */
class LocationSourceProbeActivity : ComponentActivity() {
    private lateinit var result: TextView
    private val select = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val uri = response.data?.data ?: return@registerForActivityResult
        val read = response.data?.flags?.and(Intent.FLAG_GRANT_READ_URI_PERMISSION) ?: 0
        runCatching { contentResolver.takePersistableUriPermission(uri, read) }
        report { probeTree(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        result = TextView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 120, 40, 40)
            addView(Button(context).apply {
                text = "选择相机文件夹（只读诊断）"
                setOnClickListener {
                    select.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                    ))
                }
            })
            addView(result)
        }
        setContentView(root)
        report {
            val cache = File(noBackupFilesDir, "photo-locations.db")
            val counts = if (cache.isFile) SQLiteDatabase.openDatabase(cache.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT count(*), count(latitude) FROM positions", null).use {
                    it.moveToFirst()
                    "cachedRows=${it.getInt(0)} cachedPositions=${it.getInt(1)}"
                }
            } else "cacheMissing"
            val probe = selectedMedia()?.let { compare(it.uri) }.orEmpty()
            val grants = contentResolver.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
            val persisted = grants.joinToString("\n") { probeTree(it.uri) }
            "$counts\n$probe\n$persisted"
        }
    }

    private fun report(probe: () -> String) {
        lifecycleScope.launch {
            val summary = withContext(Dispatchers.IO) { checked(probe) }
            android.util.Log.i("LumenLocationSourceProbe", summary)
            result.append("$summary\n")
        }
    }

    private data class SelectedMedia(val uri: Uri, val storageDocumentId: String?)

    private fun selectedMedia(): SelectedMedia? {
        val id = intent.getLongExtra("selectedImageId", -1)
        if (id < 0) return null
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val columns = arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME)
        return contentResolver.query(uri, columns, null, null, null)?.use {
            if (!it.moveToFirst()) return@use null
            val volume = it.getString(0)
            val root = if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) "primary" else volume
            val path = it.getString(1).orEmpty() + it.getString(2)
            SelectedMedia(uri, "$root:$path")
        }
    }

    private fun compare(uri: Uri): String {
        val original = MediaStore.setRequireOriginal(uri)
        val mapped = runCatching { MediaStore.getDocumentUri(this, uri) }.getOrNull()
        return listOf(
            "mediaDefault=${location(uri, "image/jpeg")}",
            "mediaOriginal=${location(original, "image/jpeg")}",
            "originalAsset=${checked {
                contentResolver.openAssetFileDescriptor(original, "r")?.use { asset ->
                    asset.createInputStream().use { ExifInterface(it).readLocation().status.name }
                } ?: "unavailable"
            }}",
            "documentMapped=${mapped != null} mappedRead=${mapped?.let { location(it, "image/jpeg") } ?: "unavailable"}",
        ).joinToString("\n")
    }

    private fun probeTree(tree: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val control = selectedMedia()
        val summary = sortedMapOf<String, Int>()
        val comparison = sortedMapOf<String, Int>()
        var controlResult = "not-in-tested-children"
        var read = 0
        contentResolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE),
            null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0)
                val mime = cursor.getString(1).orEmpty()
                if (!mime.startsWith("image/") && !mime.startsWith("video/")) continue
                val isControl = tree.authority == "com.android.externalstorage.documents" && docId == control?.storageDocumentId
                if (read >= 80 && !isControl) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                val status = location(uri, mime)
                val mapped = runCatching { MediaStore.getMediaUri(this, uri) }.getOrNull()
                if (isControl) {
                    val matches = mapped?.lastPathSegment == control?.uri?.lastPathSegment
                    val matchesCached = if (status == "Available" && control != null) {
                        val point = openExif(this, uri).readLocation().point
                        SQLiteDatabase.openDatabase(File(noBackupFilesDir, "photo-locations.db").path, null,
                            SQLiteDatabase.OPEN_READONLY).use { db ->
                            db.rawQuery("SELECT latitude, longitude FROM positions WHERE uri = ?",
                                arrayOf(control.uri.toString())).use {
                                when {
                                    !it.moveToFirst() || it.isNull(0) || it.isNull(1) -> "missing"
                                    point == GeoPoint(it.getDouble(0), it.getDouble(1)) -> "exact"
                                    point != null && kotlin.math.abs(point.latitude - it.getDouble(0)) < 0.000001 &&
                                        kotlin.math.abs(point.longitude - it.getDouble(1)) < 0.000001 -> "within-1e-6-degree"
                                    else -> "different"
                                }
                            }
                        }
                    } else "unavailable"
                    controlResult = "status=$status idMatches=$matches matchesPriorSingleSelection=$matchesCached"
                }
                val kind = if (mime.startsWith("video/")) "video" else "image"
                val label = "$kind/$status"
                summary[label] = (summary[label] ?: 0) + 1
                val ordinary = mapped?.let { location(MediaStore.setRequireOriginal(it), mime) } ?: "unmapped"
                val compared = "$kind/tree:$status/original:$ordinary"
                comparison[compared] = (comparison[compared] ?: 0) + 1
                read++
            }
        }
        val persisted = contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
        return "treePersisted=$persisted childrenSampled=$read control=$controlResult counts=$summary comparison=$comparison"
    }

    private fun location(uri: Uri, mime: String): String = checked {
        if (mime.startsWith("video/")) {
            MediaMetadataRetriever().use {
                it.setDataSource(this, uri)
                readVideoLocation(this, uri, mime, it).status.name
            }
        } else openExif(this, uri).readLocation().status.name
    }

    private fun checked(action: () -> String): String = try {
        action()
    } catch (error: Exception) {
        error.javaClass.simpleName
    }
}
