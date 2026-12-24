package app.fds.relay

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotDocumentPickerTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun singleReadOnlyDocumentIntentAndNonReusedCodes() {
        val intent = SnapshotDocumentPicker.intent()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", intent.type)
        assertFalse(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, true))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertNull(intent.data)
        val a = requireNotNull(SnapshotDocumentPicker.allocateRequestCode())
        val b = requireNotNull(SnapshotDocumentPicker.allocateRequestCode())
        assertTrue(a in 1..999)
        assertTrue(b in 1..999)
        assertNotEquals(a, b)
    }

    @Test fun rejectsInvalidUrisMultipleSelectionAndForgedGrantFlags() {
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
            "primary:Download/fds-security-ci-not-a-real-file")
        fun result(u: Uri) = Intent().setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertNull(SnapshotDocumentPicker.selectedUri(context, null))
        assertNull(SnapshotDocumentPicker.selectedUri(context, Intent().setData(uri)))
        assertNull(SnapshotDocumentPicker.selectedUri(context, result(Uri.parse("file:///synthetic"))))
        assertNull(SnapshotDocumentPicker.selectedUri(context, result(Uri.parse("https://example.invalid/synthetic"))))
        assertNull(SnapshotDocumentPicker.selectedUri(context, result(
            DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Download"))))
        val clip = ClipData.newRawUri("synthetic", uri)
        clip.addItem(ClipData.Item(DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:Download/another-synthetic")))
        assertNull(SnapshotDocumentPicker.selectedUri(context, result(uri).apply { clipData = clip }))
        // A forged result flag is not an OS URI grant. Never open this synthetic URI.
        assertFalse(SnapshotDocumentPicker.read(context, uri, { true }) { fail("read without URI grant") })
    }
}
