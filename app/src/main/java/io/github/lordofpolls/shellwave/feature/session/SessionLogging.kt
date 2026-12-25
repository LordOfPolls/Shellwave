package io.github.lordofpolls.shellwave.feature.session

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.lordofpolls.shellwave.ssh.SshConnection
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One SAF picker away from a session log: whether a session is currently logging lives on
 * [SshConnection.isLogging] itself, not duplicated here, since that is what the "Stop logging"
 * label in the overflow menu needs to read live.
 */
@Singleton
internal class SessionLoggingController @Inject constructor() {
    val picker = PickerLaunch()

    var pendingTarget by mutableStateOf<SshConnection?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    fun requestStart(connection: SshConnection) {
        pendingTarget = connection
        picker.request()
    }

    /** The `CreateDocument` launcher's result; a null [open] means the picker was cancelled. */
    fun destinationPicked(open: (() -> OutputStream?)?, isLive: (SshConnection) -> Boolean) {
        val connection = pendingTarget
        pendingTarget = null
        if (connection == null && open != null) {
            error = "Shellwave restarted while the picker was open, so nothing is being logged. The new file may be empty."
        }
        if (connection == null || open == null) return
        // A reconnect replaces the connection, so the one the picker was opened for may be gone.
        if (!isLive(connection)) {
            error = "The session ended before the log could start. Nothing is being logged."
            return
        }
        val out = runCatching(open).getOrNull()
        if (out == null) {
            error = "Couldn't open that file for logging."
            return
        }
        connection.startLogging(out) { error = "Could not finish writing the session log - it is incomplete." }
    }

    fun clearError() {
        error = null
    }
}

/** Owns the `CreateDocument` launcher [controller] needs, and the toast for a write failure. */
@Composable
internal fun SessionLoggingEffects(controller: SessionLoggingController, isLive: (SshConnection) -> Boolean) {
    val context = LocalContext.current

    val createDocument =
        // "text/plain" makes SAF append .txt to the suggested name; octet-stream keeps ".log".
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            controller.destinationPicked(
                uri?.let { { context.contentResolver.openOutputStream(it, "wa") } },
                isLive,
            )
        }
    LaunchedEffect(controller.picker.requestId) {
        if (controller.picker.claim() && controller.pendingTarget != null) createDocument.launch("shellwave-session.log")
    }

    val error = controller.error
    LaunchedEffect(error) {
        if (error != null) {
            Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            controller.clearError()
        }
    }
}
