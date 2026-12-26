package io.github.lordofpolls.shellwave.feature.host

import android.content.ContextWrapper
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SessionSummary
import io.github.lordofpolls.shellwave.ssh.SshConnection
import io.github.lordofpolls.shellwave.ssh.TunnelState
import io.github.lordofpolls.shellwave.ssh.TunnelStatus
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Test

class ForwardControlTest {
    private fun summary(id: Long, vararg tunnels: TunnelStatus) = SessionSummary(
        id = id,
        label = "user@example.invalid:22",
        status = SessionStatus.CONNECTED,
        error = null,
        connection = SshConnection(CoroutineScope(Job()), ContextWrapper(null)),
        connectedAtElapsedRealtime = null,
        hostId = 1L,
        colorScheme = DEFAULT_COLOR_SCHEME,
        terminalProfileId = null,
        keyBarLayoutId = null,
        tunnels = tunnels.toList(),
    )

    @Test
    fun `the running session owns the forward, else the first recorded status shows`() {
        val failed = TunnelStatus(7, TunnelState.FAILED, "Port already in use")
        val running = TunnelStatus(7, TunnelState.RUNNING)

        assertEquals(ForwardControl(running, 2), forwardControl(7, listOf(summary(1, failed), summary(2, running))))
        assertEquals(ForwardControl(failed, null), forwardControl(7, listOf(summary(1), summary(2, failed))))
        assertEquals(ForwardControl(null, null), forwardControl(7, listOf(summary(1))))
    }
}
