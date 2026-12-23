package io.github.lordofpolls.shellwave.feature.scripts

import android.content.ContextWrapper
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SessionSummary
import io.github.lordofpolls.shellwave.ssh.SshConnection
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AwaitConnectOutcomeTest {
    private fun summary(status: SessionStatus) = SessionSummary(
        id = 1L,
        label = "user@example.invalid:22",
        status = status,
        error = null,
        connection = SshConnection(CoroutineScope(Job()), ContextWrapper(null)),
        connectedAtElapsedRealtime = null,
        hostId = null,
        colorScheme = DEFAULT_COLOR_SCHEME,
        terminalProfileId = null,
        keyBarLayoutId = null,
    )

    @Test
    fun `a session closed while connecting ends the wait with null`() = runBlocking {
        val summaries = flowOf(listOf(summary(SessionStatus.CONNECTING)), emptyList())

        assertNull(withTimeout(1_000) { awaitConnectOutcome(summaries, 1L) })
    }

    @Test
    fun `the wait returns the summary once it leaves connecting`() = runBlocking {
        val connected = summary(SessionStatus.CONNECTED)
        val summaries = flowOf(listOf(summary(SessionStatus.CONNECTING)), listOf(connected))

        assertEquals(connected, withTimeout(1_000) { awaitConnectOutcome(summaries, 1L) })
    }
}
