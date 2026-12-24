package io.github.lordofpolls.shellwave.feature.session

import android.content.ContextWrapper
import io.github.lordofpolls.shellwave.ssh.SshConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SessionLoggingControllerTest {
    private val connection = SshConnection(CoroutineScope(Dispatchers.Unconfined), ContextWrapper(null))
    private val controller = SessionLoggingController()

    @Test
    fun `a destination picked after the connection died reports an error instead of logging`() {
        var opened = false
        controller.requestStart(connection)

        controller.destinationPicked({ opened = true; ByteArrayOutputStream() }, isLive = { false })

        assertNotNull(controller.error)
        assertFalse(opened)
        assertFalse(connection.isLogging.value)
    }

    @Test
    fun `a live connection starts logging`() {
        controller.requestStart(connection)

        controller.destinationPicked({ ByteArrayOutputStream() }, isLive = { true })

        assertNull(controller.error)
        assertTrue(connection.isLogging.value)
    }
}
