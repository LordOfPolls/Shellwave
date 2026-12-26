package io.github.lordofpolls.shellwave.feature.home

import android.content.ContextWrapper
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SessionSummary
import io.github.lordofpolls.shellwave.ssh.SshConnection
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionToResumeTest {
    private fun summary(id: Long, status: SessionStatus, hostId: Long = 1L) = SessionSummary(
        id = id,
        label = "user@example.invalid:22",
        status = status,
        error = null,
        connection = SshConnection(CoroutineScope(Job()), ContextWrapper(null)),
        connectedAtElapsedRealtime = null,
        hostId = hostId,
        colorScheme = DEFAULT_COLOR_SCHEME,
        terminalProfileId = null,
        keyBarLayoutId = null,
    )

    private fun resumed(sessions: List<SessionSummary>, vararg viewed: Long) =
        sessionToResume(sessions, 1L, viewed.toList())?.id

    @Test
    fun `a live session beats a dead one, then the last viewed, then the newest`() {
        val first = summary(1, SessionStatus.CONNECTED)
        val second = summary(2, SessionStatus.RECONNECTING)
        val dead = summary(3, SessionStatus.FAILED)

        assertEquals(2L, resumed(listOf(first, second, dead)))
        assertEquals(1L, resumed(listOf(first, second, dead), 2, 1, 3))
        assertEquals(4L, resumed(listOf(dead, summary(4, SessionStatus.DISCONNECTED))))
        assertEquals(3L, resumed(listOf(dead, summary(4, SessionStatus.DISCONNECTED)), 3))
    }

    @Test
    fun `a host with no session has nothing to resume`() {
        assertNull(resumed(listOf(summary(1, SessionStatus.CONNECTED, hostId = 2))))
    }
}
