package io.github.lordofpolls.shellwave.feature.session

import android.Manifest
import android.content.ClipData
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.net.askForLocalNetwork
import io.github.lordofpolls.shellwave.core.util.PermissionGate
import io.github.lordofpolls.shellwave.feature.glance.wakeHostWithToast
import io.github.lordofpolls.shellwave.ssh.ConnectFailureInfo
import io.github.lordofpolls.shellwave.ssh.ConnectProgressInfo
import io.github.lordofpolls.shellwave.ssh.ConnectStep
import io.github.lordofpolls.shellwave.ssh.FailureKind
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SessionSummary
import io.github.lordofpolls.shellwave.ui.design.CollapsibleSection
import io.github.lordofpolls.shellwave.ui.design.MachineText
import io.github.lordofpolls.shellwave.ui.design.StatusMarker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// A connect that finishes inside this window never shows the panel, so a quick one doesn't flash it.
private const val PANEL_DELAY_MS = 300L
private const val SLOW_REPLY_MS = 5_000L

/** What retrying needs beyond the summary: the host row, editing it, and a retry that re-reads it. */
internal class SessionRecovery(
    val hosts: List<HostEntity>,
    val onEditHost: (hostId: Long) -> Unit,
    val onReconnect: (sessionId: Long) -> Unit,
)

/** Only quick connect opens a session with no host id, and it only signs in with a typed password. */
internal fun offersPasswordReentry(sessionHostId: Long?, failure: ConnectFailureInfo?): Boolean =
    sessionHostId == null && failure?.kind == FailureKind.AUTH && failure.hostId == null

@Composable
private fun rememberElapsedRealtime(): Long {
    val now by produceState(SystemClock.elapsedRealtime()) {
        while (true) {
            delay(1_000)
            value = SystemClock.elapsedRealtime()
        }
    }
    return now
}

@Composable
private fun PanelFrame(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) { content() }
}

/** Centred over a terminal with nothing on it yet. Callers show it only for CONNECTING and FAILED. */
@Composable
internal fun SessionStatusPanel(
    summary: SessionSummary,
    name: String,
    recovery: SessionRecovery,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    when (summary.status) {
        SessionStatus.CONNECTING -> ConnectingPanel(summary, name, onCancel)
        SessionStatus.FAILED -> FailedPanel(summary, recovery, onRetry)
        else -> Unit
    }
}

@Composable
private fun ConnectingPanel(summary: SessionSummary, name: String, onCancel: () -> Unit) {
    val since = summary.attemptStartedAtElapsedRealtime
    val now = rememberElapsedRealtime()
    // Not keyed on since: it restarts after a permission prompt, which would blank a panel already showing.
    var visible by remember(summary.id) { mutableStateOf(SystemClock.elapsedRealtime() - since >= PANEL_DELAY_MS) }
    LaunchedEffect(summary.id) {
        if (!visible) {
            delay((PANEL_DELAY_MS - (SystemClock.elapsedRealtime() - since)).coerceAtLeast(0))
            visible = true
        }
    }
    if (!visible) return
    val elapsedMs = now - since
    PanelFrame {
        Text(
            name,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        MachineText(summary.label, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        val progress = summary.progress
        progress?.route?.take(progress.hop)?.forEach { reached ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("Reached $reached", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(16.dp)
                    .clearAndSetSemantics {},
                strokeWidth = 2.dp,
            )
            // The one thing announced as it changes; the counter beside it is not.
            Text(
                stepText(progress),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                "${(elapsedMs / 1_000).coerceAtLeast(0)}s",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        // Only while dialling: a host-key or sign-in prompt is waiting on the user, not on the server.
        val stepElapsedMs = now - (progress?.sinceElapsedRealtime ?: since)
        if ((progress == null || progress.step == ConnectStep.CONNECTING) && stepElapsedMs >= SLOW_REPLY_MS) {
            Text(
                "Still waiting for a reply",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

private fun stepText(progress: ConnectProgressInfo?): String {
    if (progress == null) return "Connecting…"
    val name = progress.route.getOrNull(progress.hop)?.takeIf { progress.route.size > 1 }
    return when (progress.step) {
        ConnectStep.CONNECTING -> if (name != null) "Connecting to $name…" else "Connecting…"
        ConnectStep.VERIFYING -> if (name != null) "Checking $name's host key…" else "Checking the host key…"
        ConnectStep.SIGNING_IN -> if (name != null) "Signing in to $name…" else "Signing in…"
        ConnectStep.OPENING_SHELL -> if (name != null) "Opening a shell on $name…" else "Opening a shell…"
    }
}

@Composable
private fun FailedPanel(summary: SessionSummary, recovery: SessionRecovery, onRetry: () -> Unit) {
    val failure = summary.failure
    // A failed jump host is the one to edit or wake when it is a saved host.
    val hostId = failure?.hostId ?: summary.hostId
    val host = hostId?.let { id -> recovery.hosts.firstOrNull { it.id == id } }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    PanelFrame {
        StatusMarker(SessionStatus.FAILED)
        Text(
            failure?.heading ?: "Couldn't connect",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            failure?.body ?: summary.error ?: "Connection failed",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRetry) {
                Text(if (offersPasswordReentry(summary.hostId, failure)) "Enter password" else "Retry")
            }
            when {
                // The SDK check only repeats what localNetworkBlocked implies, for lint.
                failure?.localNetworkBlocked == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN ->
                    OutlinedButton(onClick = {
                        scope.launch { PermissionGate.requestOrOpenSettings(Manifest.permission.ACCESS_LOCAL_NETWORK) }
                    }) { Text("Allow access") }

                (failure?.kind == FailureKind.TIMED_OUT || failure?.kind == FailureKind.NO_ROUTE) && host?.macAddress != null ->
                    OutlinedButton(onClick = {
                        scope.launch {
                            askForLocalNetwork(context, null)
                            wakeHostWithToast(context, host.id)
                        }
                    }) {
                        Text("Wake host")
                    }

                hostId != null ->
                    OutlinedButton(onClick = { recovery.onEditHost(hostId) }) { Text("Edit host") }
            }
        }
        if (failure != null) {
            CollapsibleSection("Details", modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MachineText(failure.details, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipEntry(ClipData.newPlainText("Connection failure", failure.details))
                            )
                        }
                        // Android 13+ confirms clipboard writes itself.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("Copy") }
                }
            }
        }
    }
}

/** Above a dimmed terminal that still has the last connection's output on it. Nothing for CONNECTED. */
@Composable
internal fun SessionStatusBar(summary: SessionSummary, onRetry: () -> Unit) {
    val now = rememberElapsedRealtime()
    // What a screen reader announces: the state alone, so the countdown ticking never re-announces.
    val announcement =
        when (summary.status) {
            SessionStatus.RECONNECTING -> "Connection lost. Retrying"
            SessionStatus.CONNECTING -> "Reconnecting"
            SessionStatus.DISCONNECTED -> "Session ended"
            SessionStatus.FAILED -> summary.error ?: "Connection failed"
            SessionStatus.CONNECTED -> return
        }
    val (text, action) =
        when (summary.status) {
            SessionStatus.RECONNECTING -> {
                val seconds = summary.nextRetryAtElapsedRealtime?.let { (it - now + 999) / 1_000 }
                (if (seconds != null && seconds > 0) "Connection lost. Retrying in ${seconds}s" else "Connection lost. Retrying") to "Retry now"
            }

            SessionStatus.CONNECTING -> "Reconnecting…" to null
            SessionStatus.DISCONNECTED -> "Session ended" to "Reconnect"
            SessionStatus.FAILED -> (summary.error ?: "Connection failed") to "Retry"
            SessionStatus.CONNECTED -> return
        }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcement
                },
        )
        if (action != null) TextButton(onClick = onRetry) { Text(action) }
    }
}
