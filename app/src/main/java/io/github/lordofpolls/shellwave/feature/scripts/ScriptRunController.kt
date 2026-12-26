package io.github.lordofpolls.shellwave.feature.scripts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.crypto.isBiometricCancellation
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.dao.ScriptRunDao
import io.github.lordofpolls.shellwave.core.db.dao.insertUnlessScriptDeleted
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.ScriptEntity
import io.github.lordofpolls.shellwave.core.db.entities.ScriptRunEntity
import io.github.lordofpolls.shellwave.core.prefs.SupportPreferences
import io.github.lordofpolls.shellwave.core.util.substituteParams
import io.github.lordofpolls.shellwave.ssh.CaptureResult
import io.github.lordofpolls.shellwave.ssh.ConnectionSpec
import io.github.lordofpolls.shellwave.ssh.ScriptRunner
import io.github.lordofpolls.shellwave.ssh.SessionManager
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SessionSummary
import io.github.lordofpolls.shellwave.ssh.SshConnection
import io.github.lordofpolls.shellwave.ssh.resolveConnectionSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val RUN_ERROR_TITLE = "Couldn't run script"

data class CaptureRunUiState(
    val scriptName: String,
    val running: Boolean,
    val run: ScriptRunEntity? = null,
    val error: String? = null
)

/**
 * Drives a script run through whichever of the three modes it declares. One instance is shared by
 * every screen that can trigger a run - the same no-`ViewModel` state-holder pattern as
 * TerminalSelectionState.
 *
 * [request] captures which SshConnection a run should target, and optionally which host to run
 * against, overriding [ScriptEntity.targetHostId]. A connection means two things depending on mode,
 * though both arrive from the same "Run script here" menu: [ScriptMode.SEND_TO_CURRENT] types into
 * that session's shell, while `ScriptMode.CAPTURE` opens its own `exec` channel on it.
 *
 * A null [ScriptEntity.targetHostId] is one more thing to collect before executing, so it joins the
 * collect-then-execute machine already here for `{{param}}` prompting rather than getting a
 * parallel one: [pendingHostChoice] -> [chooseHost] -> [pending] -> [confirmRun] -> `execute`.
 */
@Singleton
class ScriptRunController
internal constructor(
    private val scope: CoroutineScope,
    private val hostDao: HostDao,
    private val credentialVault: CredentialVault,
    private val scriptRunner: ScriptRunner,
    private val scriptRunDao: ScriptRunDao,
    private val sessionManager: SessionManager,
) {
    @Inject
    constructor(
        hostDao: HostDao,
        credentialVault: CredentialVault,
        scriptRunner: ScriptRunner,
        scriptRunDao: ScriptRunDao,
        sessionManager: SessionManager,
    ) : this(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        hostDao,
        credentialVault,
        scriptRunner,
        scriptRunDao,
        sessionManager,
    )

    private var activity: FragmentActivity? = null
    private val unlocks = SupervisorJob(scope.coroutineContext.job)

    var openedSessionId by mutableStateOf<Long?>(null)
        private set

    var pending by mutableStateOf<ScriptEntity?>(null)
        private set
    var pendingConnection: SshConnection? = null
        private set

    /** Captured by each dialog callback, including repeated requests for the same script. */
    var pendingRequestId by mutableStateOf(0L)
        private set

    /**
     * A script saved with "ask each run", launched from somewhere that does not imply a host.
     * ScriptRunDialogs renders the picker; [chooseHost] answers it.
     */
    var pendingHostChoice by mutableStateOf<ScriptEntity?>(null)
        private set

    /** The caller's override, the script's own target, or the picker's answer. */
    var pendingHostId: Long? = null
        private set

    var captureUiState by mutableStateOf<CaptureRunUiState?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set
    var errorTitle by mutableStateOf(RUN_ERROR_TITLE)
        private set

    fun attach(activity: FragmentActivity) {
        // Reopening the app can create the new Activity before the old one is destroyed.
        if (this.activity != null && this.activity !== activity) unlocks.cancelChildren()
        this.activity = activity
    }

    fun detach(activity: FragmentActivity) {
        if (this.activity !== activity) return
        // A destroyed Activity takes the prompt's callback with it; a configuration change hands it on.
        if (!activity.isChangingConfigurations) unlocks.cancelChildren()
        this.activity = null
    }

    fun sessionShown() {
        openedSessionId = null
    }

    /**
     * [activeConnection] is the session to run on: required for [ScriptMode.SEND_TO_CURRENT], and for
     * `ScriptMode.CAPTURE` it means "run it on this open connection" (see [runCaptureMode]). [hostId]
     * overrides [ScriptEntity.targetHostId] for callers that already know the host.
     */
    fun request(
        script: ScriptEntity,
        activeConnection: SshConnection? = null,
        hostId: Long? = null
    ) {
        // A new request replaces every pending prompt and its target together.
        dismiss()
        pendingRequestId++
        pendingConnection = activeConnection
        pendingHostId = hostId ?: script.targetHostId
        val mode = runCatching { ScriptMode.valueOf(script.mode) }.getOrNull()
        // SEND_TO_CURRENT targets a session and never a host. Nor does a CAPTURE run that arrived
        // with a live connection: "run it here" already named the machine.
        val runsOnActiveConnection =
            mode == ScriptMode.SEND_TO_CURRENT || (mode == ScriptMode.CAPTURE && activeConnection != null)
        if (pendingHostId == null && !runsOnActiveConnection) {
            pendingHostChoice = script
        } else {
            pending = script
        }
    }

    fun chooseHost(script: ScriptEntity, hostId: Long, requestId: Long) {
        if (requestId != pendingRequestId || pendingHostChoice != script) return
        pendingHostId = hostId
        pendingHostChoice = null
        pending = script
    }

    fun dismiss() {
        pending = null
        pendingHostChoice = null
        pendingConnection = null
        pendingHostId = null
    }

    fun clearError() {
        error = null
    }

    /** So MainActivity's direct connect paths share this error dialog instead of owning one. */
    fun reportError(message: String, title: String = RUN_ERROR_TITLE) {
        errorTitle = title
        error = message
    }

    fun dismissCapture() {
        captureUiState = null
    }

    fun confirmRun(script: ScriptEntity, values: Map<String, String>, requestId: Long) {
        // A callback from an older dialog must never consume the newer request's host/session.
        if (requestId != pendingRequestId || pending != script) return
        val connection = pendingConnection
        val hostId = pendingHostId
        pending = null
        pendingConnection = null
        pendingHostId = null
        scope.launch { execute(script, values, connection, hostId) }
    }

    private suspend fun execute(
        script: ScriptEntity,
        values: Map<String, String>,
        activeConnection: SshConnection?,
        hostId: Long?
    ) {
        when (runCatching { ScriptMode.valueOf(script.mode) }.getOrNull()) {
            ScriptMode.CAPTURE -> runCaptureMode(script, values, hostId, activeConnection)
            ScriptMode.ATTACH -> runAttachMode(script, values, hostId)
            ScriptMode.SEND_TO_CURRENT -> runSendToCurrent(script, values, activeConnection)
            null -> reportError("Unknown script mode \"${script.mode}\"")
        }
    }

    /**
     * A non-null [activeConnection] is the "run a script here" path: a capture run on an
     * already-authenticated connection via [SshConnection.execCapture] instead of dialling a second
     * one. Everything after the run is shared with the other path - same redaction, same
     * ScriptRunEntity written to history, same result sheet.
     */
    private suspend fun runCaptureMode(
        script: ScriptEntity,
        values: Map<String, String>,
        hostId: Long?,
        activeConnection: SshConnection?
    ) {
        val command = substituteParams(script.snippet, values)
        val startedAt: Long
        val result: CaptureResult

        if (activeConnection != null) {
            captureUiState = CaptureRunUiState(script.name, running = true)
            startedAt = System.currentTimeMillis()
            result = activeConnection.execCapture(command)
        } else {
            if (hostId == null) {
                // Unreachable through request(), which sends a hostless script to the picker first.
                // Kept because the id is nullable all the way down and a silent no-op would be
                // worse.
                reportError("\"${script.name}\" has no host to run against")
                return
            }
            val host = hostDao.getById(hostId)
            if (host == null) {
                reportError("The host this script targets no longer exists. Edit the script and pick another.")
                return
            }
            captureUiState = CaptureRunUiState(script.name, running = true)
            val spec = unlock(host)
            if (spec == null) {
                captureUiState = null
                return
            }
            // After the unlock: a biometric prompt sits there as long as the user takes to answer
            // it, and that wait is not part of how long the script ran.
            startedAt = System.currentTimeMillis()
            result = scriptRunner.runCapture(
                "Script: ${script.name}",
                host.hostname,
                host.port,
                host.username,
                spec.authMethod,
                command,
                spec.proxyHops,
                spec.allowLegacyAlgorithms,
            )
        }
        val finishedAt = System.currentTimeMillis()
        if (result.error == null && result.exitStatus == 0) activity?.let { SupportPreferences.recordUse(it) }

        // Secret param values must never be persisted. The runner never writes them itself, but the
        // remote command could have echoed one back on stdout/stderr.
        val secretValues = decodeParams(script.paramsJson).filter { it.type == ParamType.SECRET }
            .mapNotNull { values[it.name] }.filter { it.isNotEmpty() }
        val stdout = redact(mark(result.stdout, result.stdoutTruncated), secretValues)
        val stderr = redact(mark(result.stderr, result.stderrTruncated), secretValues)

        val entity = ScriptRunEntity(
            scriptId = script.id,
            startedAt = startedAt,
            finishedAt = finishedAt,
            exitStatus = result.exitStatus,
            stdout = stdout,
            stderr = stderr
        )
        val id = scriptRunDao.insertUnlessScriptDeleted(entity) ?: 0
        captureUiState = CaptureRunUiState(
            script.name,
            running = false,
            run = entity.copy(id = id),
            error = result.error
        )
    }

    private suspend fun runAttachMode(
        script: ScriptEntity,
        values: Map<String, String>,
        hostId: Long?
    ) {
        if (hostId == null) {
            reportError("\"${script.name}\" has no host to run against")
            return
        }
        val host = hostDao.getById(hostId)
        if (host == null) {
            reportError("The host this script targets no longer exists. Edit the script and pick another.")
            return
        }
        val spec = unlock(host) ?: return
        val sessionId = sessionManager.openSession(spec)
        openedSessionId = sessionId
        val command = substituteParams(script.snippet, values)
        val summary = awaitConnectOutcome(sessionManager.summaries, sessionId)
        if (summary == null) {
            reportError("The session closed before the script could run")
        } else if (summary.status == SessionStatus.CONNECTED) {
            summary.connection.write("$command\n")
            if (script.disconnectAfter) summary.connection.write("exit\n")
        } else {
            reportError(summary.error ?: "Connection failed")
        }
    }

    /** Null if the unlock was abandoned, or failed and has been reported. */
    private suspend fun unlock(host: HostEntity): ConnectionSpec? =
        try {
            scope.async(unlocks) { resolveConnectionSpec(host, hostDao, credentialVault, activity) }.await()
        } catch (e: CancellationException) {
            null
        } catch (e: Exception) {
            if (!e.isBiometricCancellation()) reportError(unlockFailureMessage(e))
            null
        }

    private fun runSendToCurrent(
        script: ScriptEntity,
        values: Map<String, String>,
        activeConnection: SshConnection?
    ) {
        if (activeConnection == null) {
            reportError("Open a session first to use \"${script.name}\"")
            return
        }
        val command = substituteParams(script.snippet, values)
        activeConnection.write("$command\n")
    }
}

/** `null` if the session is closed while still connecting. It must already be published when called. */
internal suspend fun awaitConnectOutcome(summaries: Flow<List<SessionSummary>>, sessionId: Long): SessionSummary? =
    summaries
        .map { list -> list.firstOrNull { it.id == sessionId } }
        .first { it?.status != SessionStatus.CONNECTING }
