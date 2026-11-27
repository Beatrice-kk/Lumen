package com.subhashh.lumen.data

import android.net.Uri
import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocationFolderTest {
    private fun folder(id: String) = LocationFolder.fromUri(
        DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id),
    )

    @Test fun createsChildUrisOnlyWithinTheExactAuthorizedFolder() {
        val live = checkNotNull(folder("primary:DCIM/Live"))
        assertEquals("primary:DCIM/Live/2026/IMG_1.jpg",
            DocumentsContract.getDocumentId(checkNotNull(live.document("DCIM/Live/2026/", "IMG_1.jpg"))))
        assertNull(live.document("DCIM/LiveBackup/", "IMG_1.jpg"))
        assertNull(live.document("DCIM/Live/../Camera/", "IMG_1.jpg"))
        assertNull(live.document("DCIM/Live/", "../IMG_1.jpg"))
    }

    @Test fun rejectsRootsAndOtherProvidersAndPreservesExternalVolumeDocumentId() {
        assertNull(folder("primary:"))
        assertNull(LocationFolder.fromUri(Uri.parse("content://example.invalid/tree/a")))
        val sd = checkNotNull(folder("ABC1-00FD:DCIM/Camera"))
        assertEquals("abc1-00fd", sd.volume)
        assertEquals("ABC1-00FD:DCIM/Camera/IMG_1.jpg",
            DocumentsContract.getDocumentId(checkNotNull(sd.document("DCIM/Camera/", "IMG_1.jpg"))))
    }
}
