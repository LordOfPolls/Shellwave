package io.github.lordofpolls.shellwave.feature.session

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SessionSummary
import io.github.lordofpolls.shellwave.ssh.TunnelState

/** Wraps [onClose] so that closing a session with running port forwards asks first. */
@Composable
internal fun rememberSessionCloser(
    summaries: List<SessionSummary>,
    hosts: List<HostEntity>,
    onClose: (Long) -> Unit,
): (Long) -> Unit {
    var pendingId by rememberSaveable { mutableStateOf<Long?>(null) }

    summaries.firstOrNull { it.id == pendingId }?.let { session ->
        val name = sessionDisplayName(session.hostId, session.label, hosts, session.slot)
        val hasSibling = summaries.any {
            it.id != session.id && it.hostId == session.hostId && it.status == SessionStatus.CONNECTED
        }
        AlertDialog(
            onDismissRequest = { pendingId = null },
            title = { Text("Close $name?") },
            text = {
                Text(
                    "Port forwards running in this session will stop." +
                            if (hasSibling) " Other sessions to this host won't take them over." else "",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingId = null
                    onClose(session.id)
                }) { Text("Close session") }
            },
            dismissButton = { TextButton(onClick = { pendingId = null }) { Text("Cancel") } },
        )
    }

    return { id ->
        val runsForwards = summaries.any { session ->
            session.id == id && session.tunnels.any { it.state == TunnelState.RUNNING }
        }
        if (runsForwards) pendingId = id else onClose(id)
    }
}
