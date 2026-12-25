package io.github.lordofpolls.shellwave.feature.session

import android.content.ContextWrapper
import io.github.lordofpolls.shellwave.ssh.SshConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickerRequestTest {
    private val connection = SshConnection(CoroutineScope(Dispatchers.Unconfined), ContextWrapper(null))
    private val controller = FileTransferController(CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun `a new request replaces the old pending one`() {
        controller.requestDownload(connection, "/a")
        controller.requestBatchDownload(connection, listOf("/b", "/c"), emptyList())
        assertNull(controller.pendingDownload)

        controller.requestUpload(connection)
        assertNull(controller.pendingBatch)

        controller.requestDownload(connection, "/a")
        assertNull(controller.uploadSourcePrompt)
        assertEquals("/a", controller.pendingDownload?.remotePath)
    }

    @Test
    fun `asking for the same file again is a new request`() {
        controller.requestDownload(connection, "/a")
        val first = controller.picker.requestId
        controller.requestDownload(connection, "/a")

        assertNotEquals(first, controller.picker.requestId)
    }
}
