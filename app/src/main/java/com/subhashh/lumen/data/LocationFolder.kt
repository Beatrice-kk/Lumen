package com.subhashh.lumen.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore

internal data class LocationFolder(val uri: Uri, val volume: String, val relative: String) {
    val label: String get() = relative

    fun includes(folder: String): Boolean = folder.trimEnd('/').let {
        it == relative || it.startsWith("$relative/")
    }

    fun document(folder: String, name: String): Uri? {
        val path = folder.trimEnd('/')
        if (!includes(path) || !validRelative(path) || !validSegment(name)) return null
        val root = DocumentsContract.getTreeDocumentId(uri).substringBefore(':')
        return DocumentsContract.buildDocumentUriUsingTree(uri, "$root:$path/$name")
    }

    companion object {
        fun fromUri(uri: Uri): LocationFolder? {
            if (uri.authority != "com.android.externalstorage.documents" || !DocumentsContract.isTreeUri(uri)) return null
            val id = DocumentsContract.getTreeDocumentId(uri)
            val root = id.substringBefore(':')
            val relative = id.substringAfter(':', "").trimEnd('/')
            if (root.isEmpty() || !validRelative(relative)) return null
            val volume = if (root == "primary") MediaStore.VOLUME_EXTERNAL_PRIMARY else root.lowercase(java.util.Locale.ROOT)
            return LocationFolder(uri, volume, relative)
        }

        fun granted(context: Context): List<LocationFolder> = context.contentResolver.persistedUriPermissions
            .mapNotNull { if (it.isReadPermission) fromUri(it.uri) else null }
            .sortedByDescending { it.relative.length }

        fun remember(context: Context, uri: Uri): Boolean {
            if (fromUri(uri) == null) return false
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            return true
        }

        private fun validRelative(path: String) = path.split('/').all(::validSegment)
        private fun validSegment(part: String) =
            part.isNotEmpty() && part != "." && part != ".." && '/' !in part && '\u0000' !in part
    }
}

internal data class LocationRecoveryReport(
    val candidates: Int,
    val processed: Int = 0,
    val recovered: Int = 0,
    val existing: Int = 0,
    val absent: Int = 0,
    val incomplete: Int = 0,
    val denied: Int = 0,
    val unmatched: Int = 0,
    val failed: Int = 0,
)
