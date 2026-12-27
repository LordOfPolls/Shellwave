package io.github.lordofpolls.shellwave

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.view.WindowManager
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.github.lordofpolls.shellwave.core.billing.SupporterBilling
import io.github.lordofpolls.shellwave.core.billing.SupporterState
import io.github.lordofpolls.shellwave.core.crypto.BiometricGate
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.crypto.MissingSecretException
import io.github.lordofpolls.shellwave.feature.keys.loginNeed
import io.github.lordofpolls.shellwave.feature.keys.rememberHardwareLevels
import io.github.lordofpolls.shellwave.ssh.MissingSecretPrompt
import io.github.lordofpolls.shellwave.ssh.hostUsingCredential
import io.github.lordofpolls.shellwave.ssh.missingSecretPrompt
import io.github.lordofpolls.shellwave.core.crypto.isBiometricCancellation
import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.dao.GroupDao
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.dao.KeyBarLayoutDao
import io.github.lordofpolls.shellwave.core.db.dao.PortForwardDao
import io.github.lordofpolls.shellwave.core.db.dao.ScriptDao
import io.github.lordofpolls.shellwave.core.db.dao.ScriptRunDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.decodeAgentKeyIds
import io.github.lordofpolls.shellwave.core.net.HostReachabilityProbe
import io.github.lordofpolls.shellwave.core.net.askForLocalNetwork
import io.github.lordofpolls.shellwave.core.net.sendMagicPacket
import io.github.lordofpolls.shellwave.core.prefs.AppearancePreferences
import io.github.lordofpolls.shellwave.core.prefs.AutomationPreferences
import io.github.lordofpolls.shellwave.core.prefs.NotificationPreferences
import io.github.lordofpolls.shellwave.core.prefs.PrivacyPreferences
import io.github.lordofpolls.shellwave.core.prefs.ReachabilityPreferences
import io.github.lordofpolls.shellwave.core.prefs.SupportPreferences
import io.github.lordofpolls.shellwave.core.prefs.rememberPrefState
import io.github.lordofpolls.shellwave.core.prefs.ThemeMode
import io.github.lordofpolls.shellwave.core.review.askForReview
import io.github.lordofpolls.shellwave.core.ui.AgentConsentRequest
import io.github.lordofpolls.shellwave.core.ui.agentConsentRequestSaver
import io.github.lordofpolls.shellwave.core.ui.AgentForwardingDialog
import io.github.lordofpolls.shellwave.core.ui.offeredAgentKeys
import io.github.lordofpolls.shellwave.core.ui.HostVerificationDialog
import io.github.lordofpolls.shellwave.core.ui.KeyboardInteractiveDialog
import io.github.lordofpolls.shellwave.core.ui.QuickConnectPasswordDialog
import io.github.lordofpolls.shellwave.core.ui.QuickConnectSavedHostDialog
import io.github.lordofpolls.shellwave.core.ui.SupportPromptDialog
import io.github.lordofpolls.shellwave.core.util.PermissionGate
import io.github.lordofpolls.shellwave.feature.glance.updateDynamicShortcuts
import io.github.lordofpolls.shellwave.feature.home.HomeScreen
import io.github.lordofpolls.shellwave.feature.home.QuickConnectTarget
import io.github.lordofpolls.shellwave.feature.home.savedHostsMatching
import io.github.lordofpolls.shellwave.feature.home.sessionToResume
import io.github.lordofpolls.shellwave.feature.host.AddEditHostScreen
import io.github.lordofpolls.shellwave.feature.host.ImportSshConfigScreen
import io.github.lordofpolls.shellwave.feature.host.deleteHostWithCleanup
import io.github.lordofpolls.shellwave.feature.host.duplicateHost
import io.github.lordofpolls.shellwave.feature.keys.KeysScreen
import io.github.lordofpolls.shellwave.feature.nav.AppDestination
import io.github.lordofpolls.shellwave.feature.nav.isNavAtRoot
import io.github.lordofpolls.shellwave.feature.nav.sessionWentWell
import io.github.lordofpolls.shellwave.feature.nav.popNav
import io.github.lordofpolls.shellwave.feature.nav.useNavigationRail
import io.github.lordofpolls.shellwave.feature.scripts.RunHistoryScreen
import io.github.lordofpolls.shellwave.feature.scripts.ScriptEditorScreen
import io.github.lordofpolls.shellwave.feature.scripts.ScriptMode
import io.github.lordofpolls.shellwave.feature.scripts.ScriptRunController
import io.github.lordofpolls.shellwave.feature.scripts.ScriptRunDialogs
import io.github.lordofpolls.shellwave.feature.scripts.ScriptTemplates
import io.github.lordofpolls.shellwave.feature.scripts.ScriptsScreen
import io.github.lordofpolls.shellwave.feature.scripts.unlockFailureMessage
import io.github.lordofpolls.shellwave.feature.session.FileTransferController
import io.github.lordofpolls.shellwave.feature.session.FileTransferDialogs
import io.github.lordofpolls.shellwave.feature.session.RemoteTextEditorScreen
import io.github.lordofpolls.shellwave.feature.session.SessionLoggingController
import io.github.lordofpolls.shellwave.feature.session.SessionLoggingEffects
import io.github.lordofpolls.shellwave.feature.session.SessionsListScreen
import io.github.lordofpolls.shellwave.feature.session.SessionsScreen
import io.github.lordofpolls.shellwave.feature.session.offersPasswordReentry
import io.github.lordofpolls.shellwave.feature.session.SftpBrowserScreen
import io.github.lordofpolls.shellwave.feature.session.cdCommand
import io.github.lordofpolls.shellwave.feature.settings.ConfigExporter
import io.github.lordofpolls.shellwave.feature.settings.ConfigImporter
import io.github.lordofpolls.shellwave.feature.settings.KeyBarLayoutsScreen
import io.github.lordofpolls.shellwave.feature.settings.KnownHostsScreen
import io.github.lordofpolls.shellwave.feature.settings.LicenseScreen
import io.github.lordofpolls.shellwave.feature.settings.SettingsScreen
import io.github.lordofpolls.shellwave.feature.settings.TerminalSettingsScreen
import io.github.lordofpolls.shellwave.service.SessionAlerts
import io.github.lordofpolls.shellwave.service.SessionService
import io.github.lordofpolls.shellwave.ssh.AgentKey
import io.github.lordofpolls.shellwave.ssh.AuthMethod
import io.github.lordofpolls.shellwave.ssh.ConnectionSpec
import io.github.lordofpolls.shellwave.ssh.HostVerificationGate
import io.github.lordofpolls.shellwave.ssh.KNOWN_HOSTS_FILE_NAME
import io.github.lordofpolls.shellwave.ssh.KeyEnrolment
import io.github.lordofpolls.shellwave.ssh.KeyboardInteractiveGate
import io.github.lordofpolls.shellwave.ssh.ScriptRunner
import io.github.lordofpolls.shellwave.ssh.SessionManager
import io.github.lordofpolls.shellwave.ssh.dials
import io.github.lordofpolls.shellwave.ssh.SessionStatus
import io.github.lordofpolls.shellwave.ssh.SignatureGate
import io.github.lordofpolls.shellwave.ssh.resolveAgentKeys
import io.github.lordofpolls.shellwave.ssh.retainedAgentKeys
import io.github.lordofpolls.shellwave.ssh.sameDestination
import io.github.lordofpolls.shellwave.ssh.resolveConnectionSpec
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.ui.design.LocalReadableInset
import io.github.lordofpolls.shellwave.ui.design.ShellwaveTheme
import io.github.lordofpolls.shellwave.ui.design.readableInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

/**
 * Screens pushed on top of whichever [AppDestination] tab is selected, except
 * [Hosts]/[Sessions]/[Scripts]/[Keys]/[Settings], which are also a tab's own root content. They stay
 * [Screen] cases and don't fold into [AppDestination] because rendering needs per-instance data an
 * enum cannot carry.
 */
private sealed class Screen {
    data object Hosts : Screen()

    data class AddEditHost(val hostId: Long?) : Screen()

    /** The overview list. The terminal itself is [Terminal]. */
    data object Sessions : Screen()

    /**
     * Pushed above the nav bar onto whichever destination opened the session, which makes "back returns
     * to where the session was opened from" fall out of [popNav] with no rule of its own.
     *
     * Carries no session id: `targetSessionId` and SessionsScreen's own selection decide which session
     * shows, so the terminal can switch sessions without navigating.
     */
    data object Terminal : Screen()

    data object Scripts : Screen()

    data class AddEditScript(val scriptId: Long?) : Screen()

    data class ScriptHistory(val scriptId: Long) : Screen()

    data object Keys : Screen()

    data object Settings : Screen()

    data object TerminalSettings : Screen()

    data object KeyBarLayouts : Screen()

    data object KnownHosts : Screen()

    data object License : Screen()

    data object ImportSshConfig : Screen()

    data class SftpBrowser(val sessionId: Long) : Screen()

    data class RemoteEdit(val sessionId: Long, val path: String) : Screen()
}

/**
 * A quick-connect target that matched something already saved, waiting on the user to choose.
 *
 * The target is kept beside the matches because "Enter password" has to fall through to the
 * connection the user typed, and reparsing the box would reread text they may have edited since.
 */
private data class SavedHostOffer(
    val target: QuickConnectTarget,
    val matches: List<HostEntity>,
)

private data class PendingAgentConsent(val host: HostEntity, val keys: List<CredentialEntity>, val sessionId: Long? = null)

/**
 * A quick-connect password the user asked to keep, held until its session authenticates or fails.
 *
 * A type instead of three loose `var`s so a save cannot be attributed to the wrong session id and
 * write one host's password against another host's row. [password] lives here in memory and nowhere
 * else until storePassword takes it; never in saved instance state.
 */
private data class PendingCredentialSave(
    val sessionId: Long,
    val target: QuickConnectTarget,
    val password: String,
)

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    companion object {
        private const val STATE_INSTANCE_ID = "instanceId"
        private const val STATE_NOTIFICATIONS_GRANTED = "notificationsGranted"

        /** Set on the notification's PendingIntent by buildNotification - see [handleIntent]. */
        const val EXTRA_OPEN_SESSIONS = "io.github.lordofpolls.shellwave.extra.OPEN_SESSIONS"

        /** Set by a script's dynamic App Shortcut (updateDynamicShortcuts) - see [handleIntent]. */
        const val EXTRA_RUN_SCRIPT_ID = "io.github.lordofpolls.shellwave.extra.RUN_SCRIPT_ID"

        /** Set by a host's dynamic App Shortcut (updateDynamicShortcuts) - see [handleIntent]. */
        const val EXTRA_OPEN_HOST_ID = "io.github.lordofpolls.shellwave.extra.OPEN_HOST_ID"
    }

    @Inject
    lateinit var hostDao: HostDao

    @Inject
    lateinit var groupDao: GroupDao

    @Inject
    lateinit var credentialDao: CredentialDao

    @Inject
    lateinit var credentialVault: CredentialVault

    @Inject
    lateinit var hostVerificationGate: HostVerificationGate

    @Inject
    lateinit var keyboardInteractiveGate: KeyboardInteractiveGate

    @Inject
    lateinit var sessionManager: SessionManager

    @Inject
    lateinit var scriptDao: ScriptDao

    @Inject
    lateinit var scriptRunDao: ScriptRunDao

    @Inject
    lateinit var terminalProfileDao: TerminalProfileDao

    @Inject
    lateinit var colorSchemeDao: ColorSchemeDao

    @Inject
    lateinit var keyBarLayoutDao: KeyBarLayoutDao

    @Inject
    lateinit var portForwardDao: PortForwardDao

    @Inject
    lateinit var scriptRunner: ScriptRunner

    @Inject
    lateinit var configExporter: ConfigExporter

    @Inject
    lateinit var configImporter: ConfigImporter

    @Inject
    lateinit var keyEnrolment: KeyEnrolment

    @Inject
    lateinit var reachabilityProbe: HostReachabilityProbe

    @Inject lateinit var supporterBilling: SupporterBilling

    @Inject lateinit var sessionAlerts: SessionAlerts

    @Inject lateinit var signatureGate: SignatureGate

    @Inject lateinit var biometricGate: BiometricGate

    @Inject lateinit var scriptRunController: ScriptRunController

    @Inject internal lateinit var fileTransferController: FileTransferController

    @Inject internal lateinit var loggingController: SessionLoggingController

    private val requestPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), PermissionGate::answered)

    private var notificationsGranted = mutableStateOf(true)

    // Kept across recreation, which is how PermissionGate knows the successor from a second instance.
    private var instanceId = UUID.randomUUID().toString()

    // Consumed by a LaunchedEffect in setContent, the only scope screenKind lives in.
    private val openSessionsRequested = mutableStateOf(false)

    // -1L means "nothing pending". A shortcut brings the app to the foreground, so unlike the widget
    // and QS-tile paths these run through ScriptRunController with real dialogs.
    private val runScriptRequested = mutableStateOf(-1L)
    private val openHostRequested = mutableStateOf(-1L)

    private fun hasFingerprintToAsk(): Boolean {
        val available = BiometricManager.from(this).canAuthenticate(BIOMETRIC_STRONG)
        return available != BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED &&
            available != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scriptRunController.attach(this)
        savedInstanceState?.getString(STATE_INSTANCE_ID)?.let { instanceId = it }
        savedInstanceState?.let { notificationsGranted.value = it.getBoolean(STATE_NOTIFICATIONS_GRANTED, true) }
        PermissionGate.attach(this, instanceId, requestPermission)
        // A fresh root has nothing underneath that could still be handed a pending prompt's answer.
        if (savedInstanceState == null && isTaskRoot) PermissionGate.answered(false)
        enableEdgeToEdge()
        applyScreenPrivacy(PrivacyPreferences.hideScreenContents(this))
        // A recreated Activity still holds the launch intent, which has already been acted on.
        if (savedInstanceState == null) handleIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                signatureGate.serve(canAsk = ::hasFingerprintToAsk, prompter = { p ->
                    runCatching {
                        biometricGate.authenticate(
                            this@MainActivity,
                            p.title,
                            p.subtitle,
                            description = p.description,
                            negativeLabel = p.negativeLabel,
                        )
                    }.isSuccess
                })
            }
        }

        setContent {
            val hideScreenContents by rememberPrefState { PrivacyPreferences.hideScreenContents(it) }
            LaunchedEffect(hideScreenContents) { applyScreenPrivacy(hideScreenContents) }
            // Disk stays the source of truth; rememberPrefState re-reads on any change.
            val colourTheme by rememberPrefState { AppearancePreferences.getColourTheme(it) }
            val themeMode by rememberPrefState { AppearancePreferences.getThemeMode(it) }
            val exactSchemeColours by rememberPrefState { AppearancePreferences.getExactSchemeColours(it) }

            // These three exist only to render the Settings controls and gate the indicator: each
            // setter writes the pref and calls start(), and the probe re-reads all of them on
            // restart.
            val reachabilityEnabled by rememberPrefState { ReachabilityPreferences.isEnabled(it) }
            val reachabilityInterval by rememberPrefState { ReachabilityPreferences.interval(it) }
            val reachabilityMetered by rememberPrefState { ReachabilityPreferences.allowsMetered(it) }
            val reachability by reachabilityProbe.states.collectAsState()

            val automationEnabled by rememberPrefState { AutomationPreferences.isEnabled(it) }
            val automationToken by rememberPrefState { AutomationPreferences.token(it) }

            val supporterState by supporterBilling.state.collectAsState()

            val systemDarkTheme = isSystemInDarkTheme()
            val darkTheme =
                when (themeMode) {
                    ThemeMode.SYSTEM -> systemDarkTheme
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }

            // enableEdgeToEdge() picks the bar icon tint from the system's night mode, which is the
            // wrong bit whenever the theme-mode setting overrides it: forcing Light under a dark
            // system left white status-bar icons on a white app. Set via the insets controller, not
            // the statusBarColor/navigationBarColor setters deprecated in API 35.
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }

            ShellwaveTheme(darkTheme = darkTheme, colourTheme = colourTheme) {
                // A pair instead of one flat back stack, so a tab switch and a push-within-a-tab
                // stay distinguishable; see [popNav] and [isNavAtRoot].
                var destination by rememberSaveable { mutableStateOf(AppDestination.HOSTS) }
                var subStack by rememberSaveable { mutableStateOf(emptyList<String>()) }

                fun push(kind: String) {
                    // Every "addEdit" shows editingHostId, so there is only ever room for one.
                    subStack = (if (kind == "addEdit") subStack - kind else subStack) + kind
                }

                // False at the true root, where the BackHandler below is disabled so the system
                // finishes the Activity. Back from Home has to exit the app rather than trap the
                // user.
                fun popBack(): Boolean {
                    val popped = popNav(destination, subStack) ?: return false
                    destination = popped.first
                    subStack = popped.second
                    return true
                }

                // Plain `remember`: restored after process death, it could ask at launch.
                var sessionWentWell by remember { mutableStateOf(false) }

                // A tab switch is never a push, so any screen mid-flow inside the previous tab is
                // dropped.
                fun selectDestination(dest: AppDestination) {
                    // Off to do something else, so not the moment to ask for a review or donation.
                    sessionWentWell = false
                    destination = dest
                    subStack = emptyList()
                }

                // Idempotent on the top of the stack: a second open while the terminal is already
                // showing - tapping another session in the wide-window list pane, a script run -
                // must not stack a second entry that back would then have to be pressed through
                // twice.
                fun openTerminal() {
                    if (subStack.lastOrNull() != "terminal") push("terminal")
                }

                // Nested screens pop this same state through their own back affordance, so system back is
                // wired in once here instead of per screen.
                //
                // Deliberately ignores SessionsScreen's ListDetailPaneScaffoldNavigator: that
                // navigator's "list" destination is unreachable here, since SessionsScreen jumps
                // straight to Detail and the tab row already switches sessions. Popping to it would
                // insert a screen the user has never seen.
                BackHandler(enabled = !isNavAtRoot(destination, subStack)) { popBack() }

                var editingHostId by rememberSaveable { mutableStateOf(-1L) }
                var editingScriptId by rememberSaveable { mutableStateOf(-1L) }
                // By name: a ScriptTemplate is a plain constant, so this stays `rememberSaveable`
                // without the type having to be Parcelable. Null for an ordinary "add script".
                var prefillTemplateName by rememberSaveable { mutableStateOf<String?>(null) }
                var historyScriptId by rememberSaveable { mutableStateOf(-1L) }
                var pendingQuickConnect by remember { mutableStateOf<QuickConnectTarget?>(null) }
                var passwordRetrySessionId by remember { mutableStateOf<Long?>(null) }
                // The "Save host and password" choice per quick connect session, for a retry to start from.
                var savingSessionIds by rememberSaveable { mutableStateOf(emptySet<Long>()) }
                var hostPrefill by rememberSaveable { mutableStateOf<QuickConnectTarget?>(null) }
                var showSupportPrompt by remember { mutableStateOf(false) }
                // Plain `remember`: a question that outlived the process that asked it would be
                // answered blind.
                var pendingSavedHostOffer by remember { mutableStateOf<SavedHostOffer?>(null) }
                // Plain `remember`, never `rememberSaveable`: it holds a password for as long as
                // the attempt it belongs to, and saved instance state would put a plaintext
                // credential somewhere the vault does not control.
                var pendingCredentialSave by remember { mutableStateOf<PendingCredentialSave?>(null) }
                // Only ids are saved, so the Activity being recreated (fold, rotation) does not eat
                // the prompt. The host and keys are re-read from the database on restore and the
                // user answers the dialog again; the saver drops it after process death.
                var agentConsentRequest by rememberSaveable(stateSaver = agentConsentRequestSaver()) {
                    mutableStateOf<AgentConsentRequest?>(null)
                }
                var pendingAgentConsent by remember { mutableStateOf<PendingAgentConsent?>(null) }
                var missingSecret by rememberSaveable { mutableStateOf<MissingSecretPrompt?>(null) }
                var keyToShow by rememberSaveable { mutableStateOf<Long?>(null) }
                // Waiting on the open host editor to agree to be left.
                var leavingEditorFor by rememberSaveable { mutableStateOf<MissingSecretPrompt?>(null) }
                // Set when a specific session is tapped, rather than always landing on the first
                // one.
                var targetSessionId by rememberSaveable { mutableStateOf<Long?>(null) }
                var viewedSessionIds by rememberSaveable { mutableStateOf(emptyList<Long>()) }
                LaunchedEffect(targetSessionId) {
                    targetSessionId?.let { viewedSessionIds = viewedSessionIds - it + it }
                }
                var browsingSessionId by rememberSaveable { mutableStateOf<Long?>(null) }
                var editingRemotePath by rememberSaveable { mutableStateOf<String?>(null) }
                var browsingPath by rememberSaveable { mutableStateOf(".") }
                val scope = rememberCoroutineScope()

                val summaries by sessionManager.summaries.collectAsState()
                // The terminal hides nav chrome, so left up with nothing to show it strands the user
                // on an empty state with no tabs (issue #4). The tab underneath has its own.
                val terminalOnTop = subStack.lastOrNull() == "terminal"
                LaunchedEffect(terminalOnTop, summaries.isEmpty()) {
                    if (terminalOnTop && summaries.isEmpty()) popBack()
                }
                // Declared before the effect that reads it, so leaving the terminal is judged first.
                val targetStatus = summaries.firstOrNull { it.id == targetSessionId }?.status
                LaunchedEffect(terminalOnTop, targetStatus) {
                    sessionWentWell = sessionWentWell(sessionWentWell, terminalOnTop, targetStatus)
                }
                val atRoot = isNavAtRoot(destination, subStack)
                LaunchedEffect(atRoot) {
                    if (!atRoot || !sessionWentWell) return@LaunchedEffect
                    sessionWentWell = false
                    if (SupportPreferences.shouldAskForReview(this@MainActivity)) {
                        askForReview(this@MainActivity)
                    } else if (supporterState is SupporterState.Purchasable &&
                        SupportPreferences.shouldPrompt(this@MainActivity)
                    ) {
                        showSupportPrompt = true
                    }
                }
                val screen =
                    when (subStack.lastOrNull()) {
                        "addEdit" -> Screen.AddEditHost(editingHostId.takeIf { it >= 0 })
                        "addEditScript" -> Screen.AddEditScript(editingScriptId.takeIf { it >= 0 })
                        "scriptHistory" -> Screen.ScriptHistory(historyScriptId)
                        "keyBarLayouts" -> Screen.KeyBarLayouts
                        "knownHosts" -> Screen.KnownHosts
                        "terminalSettings" -> Screen.TerminalSettings
                        "license" -> Screen.License
                        "importSshConfig" -> Screen.ImportSshConfig
                        "sftpBrowser" -> browsingSessionId?.let { Screen.SftpBrowser(it) } ?: Screen.Terminal
                        "remoteEdit" -> {
                            val sessionId = browsingSessionId
                            val remotePath = editingRemotePath
                            if (sessionId != null && remotePath != null) Screen.RemoteEdit(sessionId, remotePath)
                            else Screen.Terminal
                        }
                        "terminal" -> Screen.Terminal
                        else ->
                            when (destination) {
                                AppDestination.HOSTS -> Screen.Hosts
                                AppDestination.SESSIONS -> Screen.Sessions
                                AppDestination.SCRIPTS -> Screen.Scripts
                                AppDestination.KEYS -> Screen.Keys
                                AppDestination.SETTINGS -> Screen.Settings
                            }
                    }

                // Recording the id matters: leaving `targetSessionId` on whatever was last tapped
                // means connecting to a second host opens the first, with the second running unseen
                // behind it.
                fun openSession(spec: ConnectionSpec, agentKeys: List<AgentKey> = emptyList()): Long {
                    val id = sessionManager.openSession(spec, agentKeys)
                    targetSessionId = id
                    openTerminal()
                    return id
                }

                val openedSessionId = scriptRunController.openedSessionId
                LaunchedEffect(openedSessionId) {
                    if (openedSessionId != null) {
                        targetSessionId = openedSessionId
                        openTerminal()
                        scriptRunController.sessionShown()
                    }
                }

                suspend fun reportUnlockFailure(e: Exception, host: HostEntity?) {
                    // A cancelled biometric prompt is the user changing their mind.
                    if (e.isBiometricCancellation()) return
                    if (e is MissingSecretException && host != null) {
                        missingSecret = missingSecretPrompt(e, hostUsingCredential(host, hostDao, e.credentialId))
                    } else {
                        scriptRunController.reportError(unlockFailureMessage(e), title = "Couldn't unlock credential")
                    }
                }

                // A key that cannot be unsealed costs the forwarding, never the connection.
                suspend fun unsealApprovedKeys(approvedKeys: List<CredentialEntity>): List<AgentKey> =
                    try {
                        resolveAgentKeys(approvedKeys, credentialVault, this@MainActivity)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!e.isBiometricCancellation()) scriptRunController.reportError(
                            "Couldn't unlock a key to forward, so this connection has no agent forwarding: " +
                                    (e.message ?: "unknown error"),
                            title = "Agent forwarding is off",
                        )
                        emptyList()
                    }

                /**
                 * Connect to a host exactly as saved - vault credential, resilient-session and proxy-jump settings,
                 * and its id on the session.
                 *
                 * Hoisted out of `HomeScreen`'s `onConnectSaved` so the quick-connect offer runs the same path. A
                 * near-copy would drift - quietly losing proxy hops, say - and a host that connects from one button
                 * and fails from the other is the result.
                 *
                 * Skips the agent consent prompt: only [connectSaved] and the dialog's answers may call it.
                 */
                fun connectSavedResolved(
                    host: HostEntity,
                    approvedKeys: List<CredentialEntity> = emptyList(),
                    notice: String? = null,
                ) {
                    scope.launch {
                        try {
                            val spec = resolveConnectionSpec(
                                host,
                                hostDao,
                                credentialVault,
                                this@MainActivity
                            )
                            val agentKeys = unsealApprovedKeys(approvedKeys)
                            val id = openSession(spec, agentKeys)
                            notice?.let { sessionAlerts.notice(id, spec.hostname, it) }
                        } catch (e: Exception) {
                            reportUnlockFailure(e, host)
                        }
                    }
                }

                /**
                 * A manual retry of a dead saved-host tab re-reads the host, so an edit made since the tab
                 * opened is used. Never for RECONNECTING: that is the background loop's, and must not prompt.
                 * On any failure the tab is left as it is.
                 */
                fun reconnectSession(id: Long) {
                    val summary = sessionManager.summaries.value.firstOrNull { it.id == id } ?: return
                    val hostId = summary.hostId
                    if (summary.status == SessionStatus.FAILED && offersPasswordReentry(hostId, summary.failure)) {
                        passwordRetrySessionId = id
                        return
                    }
                    if (hostId == null || (summary.status != SessionStatus.FAILED && summary.status != SessionStatus.DISCONNECTED)) {
                        sessionManager.reconnectNow(id)
                        return
                    }
                    scope.launch {
                        var host: HostEntity? = null
                        try {
                            host = hostDao.getById(hostId)
                            if (host == null) {
                                // Deleted: the stored spec still dials, but its forwarding fails closed.
                                sessionManager.reconnectNow(id, sessionManager.specOf(id))
                                return@launch
                            }
                            val spec = resolveConnectionSpec(host, hostDao, credentialVault, this@MainActivity)
                            val current = sessionManager.specOf(id) ?: return@launch
                            if (sameDestination(current, spec)) {
                                // Consent was for this destination: keep what it covered that the host
                                // still offers, add nothing.
                                val consented = sessionManager.agentKeysOf(id)
                                val allowed = offeredAgentKeys(
                                    host,
                                    consented.mapNotNull { it.credentialId },
                                    credentialDao::getById,
                                ).map { it.id }.toSet()
                                sessionManager.reconnectNow(id, spec, retainedAgentKeys(consented, allowed))
                            } else {
                                val offered = offeredAgentKeys(host, decodeAgentKeyIds(host.agentKeyIdsJson), credentialDao::getById)
                                if (offered.isEmpty()) {
                                    sessionManager.reconnectNow(id, spec)
                                } else {
                                    agentConsentRequest = AgentConsentRequest(host.id, offered.map { it.id }, id)
                                    pendingAgentConsent = PendingAgentConsent(host, offered, id)
                                }
                            }
                        } catch (e: Exception) {
                            reportUnlockFailure(e, host)
                        }
                    }
                }

                // A selected key that no longer exists is not offered, so a deleted key can never be
                // forwarded.
                fun connectSaved(host: HostEntity) {
                    scope.launch {
                        val offered = offeredAgentKeys(host, decodeAgentKeyIds(host.agentKeyIdsJson), credentialDao::getById)
                        if (offered.isEmpty()) {
                            // Forwarding is on but nothing can be offered: connect, but say so, or the
                            // switch reads as working.
                            val name = host.label?.takeIf { it.isNotBlank() } ?: host.hostname
                            connectSavedResolved(
                                host,
                                notice = "No keys to forward for $name. Pick one in host settings."
                                    .takeIf { host.agentForwarding },
                            )
                        } else {
                            agentConsentRequest = AgentConsentRequest(host.id, offered.map { it.id })
                            pendingAgentConsent = PendingAgentConsent(host, offered)
                        }
                    }
                }

                // These used to end in a live connection and still must, so a dead session is retried.
                fun resumeSaved(host: HostEntity) {
                    // One still live from before the host's address was edited goes to the old address.
                    val sessions = sessionManager.summaries.value.filter {
                        it.status == SessionStatus.FAILED || it.status == SessionStatus.DISCONNECTED ||
                            sessionManager.specOf(it.id)?.dials(host) == true
                    }
                    val session = sessionToResume(sessions, host.id, viewedSessionIds)
                    if (session == null) {
                        connectSaved(host)
                        return
                    }
                    targetSessionId = session.id
                    openTerminal()
                    if (session.status == SessionStatus.FAILED || session.status == SessionStatus.DISCONNECTED) {
                        reconnectSession(session.id)
                    }
                }

                // The destination changed since this tab was consented, so the dialog's answer is what it forwards.
                fun reconnectWithConsent(id: Long, host: HostEntity, approvedKeys: List<CredentialEntity>) {
                    scope.launch {
                        try {
                            val spec = resolveConnectionSpec(host, hostDao, credentialVault, this@MainActivity)
                            sessionManager.reconnectNow(id, spec, unsealApprovedKeys(approvedKeys))
                        } catch (e: Exception) {
                            reportUnlockFailure(e, host)
                        }
                    }
                }

                fun clearAgentConsent() {
                    agentConsentRequest = null
                    pendingAgentConsent = null
                }

                LaunchedEffect(Unit) {
                    val request = agentConsentRequest
                    if (request == null || pendingAgentConsent != null) return@LaunchedEffect
                    val host = hostDao.getById(request.hostId)
                    val offered = offeredAgentKeys(host, request.keyIds, credentialDao::getById)
                    // A tap on another host while this was reading owns the prompt now.
                    if (agentConsentRequest != request || pendingAgentConsent != null) return@LaunchedEffect
                    if (host == null || offered.isEmpty()) {
                        agentConsentRequest = null
                    } else {
                        pendingAgentConsent = PendingAgentConsent(host, offered, request.sessionId)
                    }
                }

                val openSessionsRequestedState by openSessionsRequested
                LaunchedEffect(openSessionsRequestedState) {
                    if (openSessionsRequestedState) {
                        openTerminal()
                        openSessionsRequested.value = false
                    }
                }

                // A shortcut is launcher-level state; no one screen owns it.
                val scriptsForShortcuts by scriptDao.observeAll()
                    .collectAsState(initial = emptyList())
                val hostsForShortcuts by hostDao.observeRecents()
                    .collectAsState(initial = emptyList())

                // Every saved host, for ScriptRunDialogs' "ask each run" picker. The dialogs are
                // rendered once at the top of the composition, so a run started anywhere resolves
                // wherever the user ends up.
                val hostsForScriptPicker by hostDao.observeAll()
                    .collectAsState(initial = emptyList())
                val groupsForScriptPicker by groupDao.observeAll()
                    .collectAsState(initial = emptyList())

                // Null until something inserts the default row; SessionsScreen uses
                // DEFAULT_TERMINAL_PROFILE meanwhile.
                val terminalProfile by terminalProfileDao.observeDefault()
                    .collectAsState(initial = null)

                // SessionManager stays Compose-free, so this is the one dynamicLightColorScheme
                // call. Light rather than dark is immaterial: harmonization reads only the hue,
                // which both variants of a dynamic scheme share.
                LaunchedEffect(Unit) {
                    sessionManager.setDynamicAccent(dynamicLightColorScheme(this@MainActivity).primary.toArgb())
                }

                // Unlike terminalProfile this is also applied as it changes:
                // SessionManager.attemptConnect only covers new and reconnecting sessions, so a
                // Settings edit would otherwise never reach one already running.
                val colorScheme by colorSchemeDao.observeDefault().collectAsState(initial = null)
                // Keyed on exactSchemeColours too, since SessionManager.harmonized reads that
                // preference every time it resolves a scheme.
                LaunchedEffect(colorScheme, exactSchemeColours) {
                    sessionManager.applyDefaultColorScheme(colorScheme ?: DEFAULT_COLOR_SCHEME)
                }
                fun recordSaveChoice(sessionId: Long, target: QuickConnectTarget, password: String, save: Boolean) {
                    savingSessionIds = if (save) savingSessionIds + sessionId else savingSessionIds - sessionId
                    if (save) pendingCredentialSave = PendingCredentialSave(sessionId, target, password)
                }

                // The other half of the opt-in save: wait for the session the user ticked the box for to
                // settle, and write the host and credential only if it reached CONNECTED.
                //
                // Waits on `sessionManager.summaries` rather than the `summaries` collected above.
                // Keying on the collected list ran the effect against whatever snapshot composition
                // held when the save was recorded - for the composition that sets it, the list from
                // before `openSession` registered anything - so the session looked absent, the effect
                // concluded it had gone, and the save was dropped. Ticked box, successful connect,
                // nothing saved.
                //
                // `seen` separates "hasn't appeared yet" from "appeared and then vanished". Without
                // it the first looks like the second and the save is dropped again.
                val saveRequest = pendingCredentialSave
                LaunchedEffect(saveRequest) {
                    if (saveRequest == null) return@LaunchedEffect
                    var seen = false
                    val settled =
                        sessionManager.summaries.first { list ->
                            val summary = list.firstOrNull { it.id == saveRequest.sessionId }
                            if (summary != null) seen = true
                            when (summary?.status) {
                                SessionStatus.CONNECTED, SessionStatus.FAILED, SessionStatus.DISCONNECTED -> true
                                SessionStatus.CONNECTING, SessionStatus.RECONNECTING -> false
                                // Absent: not registered yet, or closed after we saw it.
                                null -> seen
                            }
                        }

                    // Clearing `pendingCredentialSave` last is load-bearing. It is this effect's
                    // own key, so writing to it recomposes and cancels the coroutine currently
                    // running; clearing before the vault write cancelled `storePassword` mid-flight
                    // and nothing was persisted. Traced on device: the effect reached CONNECTED and
                    // then stopped. Every exit path below falls through to the single clear at the
                    // end.
                    val connected =
                        settled.firstOrNull { it.id == saveRequest.sessionId }?.status == SessionStatus.CONNECTED
                    if (connected) {

                        // `requireBiometric = false`: a host being created right now is not
                        // configured for biometric gating, and defaulting it on would impose a
                        // prompt nobody asked for.
                        val target = saveRequest.target
                        val credentialId =
                            credentialVault.storePassword(
                                password = saveRequest.password,
                                label = "${target.username}@${target.host}",
                                requireBiometric = false,
                                activity = this@MainActivity,
                            )
                        hostDao.insert(
                            HostEntity(
                                label = null,
                                hostname = target.host,
                                port = target.port,
                                username = target.username,
                                credentialId = credentialId,
                                lastConnectedAt = System.currentTimeMillis(),
                                createdAt = System.currentTimeMillis(),
                            ),
                        )
                        savingSessionIds -= saveRequest.sessionId
                    }
                    pendingCredentialSave = null
                }

                LaunchedEffect(scriptsForShortcuts, hostsForShortcuts) {
                    updateDynamicShortcuts(
                        this@MainActivity,
                        scriptsForShortcuts,
                        hostsForShortcuts
                    )
                }

                val runScriptRequestedState by runScriptRequested
                LaunchedEffect(runScriptRequestedState) {
                    if (runScriptRequestedState >= 0) {
                        // Read directly: the shortcuts flow starts empty during a cold launch.
                        scriptDao.getById(runScriptRequestedState)
                            ?.let { scriptRunController.request(it.copy(confirmBeforeRun = true)) }
                        runScriptRequested.value = -1L
                    }
                }

                fun follow(prompt: MissingSecretPrompt) {
                    val hostId = prompt.editHostId
                    if (hostId != null) {
                        editingHostId = hostId
                        push("addEdit")
                    } else {
                        keyToShow = prompt.credentialId
                        selectDestination(AppDestination.KEYS)
                    }
                }
                LaunchedEffect(subStack.lastOrNull()) {
                    if (subStack.lastOrNull() != "addEdit") leavingEditorFor = null
                }
                missingSecret?.let { prompt ->
                    AlertDialog(
                        onDismissRequest = { missingSecret = null },
                        title = { Text(prompt.title) },
                        text = { Text(prompt.body) },
                        confirmButton = {
                            TextButton(onClick = {
                                missingSecret = null
                                if (subStack.lastOrNull() != "addEdit") {
                                    follow(prompt)
                                } else if (prompt.editHostId != editingHostId) {
                                    leavingEditorFor = prompt
                                }
                            }) { Text(prompt.action) }
                        },
                        dismissButton = { TextButton(onClick = { missingSecret = null }) { Text("Cancel") } },
                    )
                }

                var shortcutHostId by rememberSaveable { mutableStateOf(-1L) }
                var shortcutHost by remember { mutableStateOf<HostEntity?>(null) }
                fun closeShortcutPrompt() {
                    shortcutHostId = -1L
                    shortcutHost = null
                }
                LaunchedEffect(shortcutHostId) {
                    shortcutHost = if (shortcutHostId >= 0) hostDao.getById(shortcutHostId) else null
                }
                shortcutHost?.let { host ->
                    AlertDialog(
                        onDismissRequest = ::closeShortcutPrompt,
                        title = { Text("Connect to saved host?") },
                        text = { Text("Connect to ${host.username}@${host.hostname}:${host.port}?") },
                        confirmButton = {
                            TextButton(onClick = {
                                closeShortcutPrompt()
                                resumeSaved(host)
                            }) { Text("Connect") }
                        },
                        dismissButton = {
                            TextButton(onClick = ::closeShortcutPrompt) { Text("Cancel") }
                        },
                    )
                }
                val openHostRequestedState by openHostRequested
                LaunchedEffect(openHostRequestedState) {
                    if (openHostRequestedState >= 0) {
                        shortcutHostId = openHostRequestedState
                        openHostRequested.value = -1L
                    }
                }

                // Sessions work without the grant, so it is asked for once, when there is first a session
                // worth keeping an eye on, and never over another prompt.
                val hostKeyPrompts by hostVerificationGate.pending.collectAsState()
                val signInPrompts by keyboardInteractiveGate.pending.collectAsState()
                val askForNotifications = !notificationsGranted.value &&
                        summaries.any { it.status == SessionStatus.CONNECTED } &&
                        hostKeyPrompts.isEmpty() && signInPrompts.isEmpty() && !showSupportPrompt &&
                        missingSecret == null &&
                        shortcutHost == null && pendingSavedHostOffer == null && pendingQuickConnect == null &&
                        passwordRetrySessionId == null && pendingAgentConsent == null && scriptRunController.pending == null &&
                        scriptRunController.pendingHostChoice == null && scriptRunController.error == null &&
                        scriptRunController.captureUiState == null
                LaunchedEffect(askForNotifications) {
                    if (!askForNotifications) return@LaunchedEffect
                    // Each resume, so a turn lost to another prompt comes round again.
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        if (!NotificationPreferences.wasAsked(this@MainActivity) && !notificationsGranted.value) {
                            PermissionGate.request(Manifest.permission.POST_NOTIFICATIONS) {
                                NotificationPreferences.markAsked(this@MainActivity)
                            }
                        }
                    }
                }

                // The chrome decorates a destination's own root only; anything pushed on top reads
                // as a focused flow. That is also what hoists the terminal above the nav bar: with
                // no bottomBar, Scaffold's contentWindowInsets shrink to the status bar and it gets
                // the whole window.
                val navChromeVisible = subStack.isEmpty()

                val useRail = useNavigationRail(currentWindowAdaptiveInfoV2().windowSizeClass)

                // Identical either way; only the surrounding chrome differs by width class.
                val screenContent: @Composable (PaddingValues) -> Unit = { innerPadding ->
                    BoxWithConstraints(modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)) {
                        val fullWidth =
                            screen is Screen.Terminal || screen is Screen.SftpBrowser || screen is Screen.RemoteEdit
                        CompositionLocalProvider(
                            LocalReadableInset provides if (fullWidth) 0.dp else readableInset(maxWidth),
                        ) {
                            Column(
                                modifier =
                                    if (fullWidth) Modifier.fillMaxSize()
                                    else Modifier
                                        .fillMaxSize()
                                        .consumeWindowInsets(innerPadding)
                                        .imePadding()
                            ) {
                                val notificationsAsked by rememberPrefState { NotificationPreferences.wasAsked(it) }
                                val bannerDismissed by rememberPrefState { NotificationPreferences.isBannerDismissed(it) }
                                // Never over the terminal, whose chrome is fixed at two strips - this
                                // made a third, pushing the grid down. It loses nothing by being
                                // absent: it is about sessions running in the background, which is not
                                // what you are looking at.
                                if (notificationsAsked && !bannerDismissed && !notificationsGranted.value &&
                                    summaries.isNotEmpty() && screen !is Screen.Terminal
                                ) {
                                    NotificationsDeniedBanner(
                                        onOpenSettings = {
                                            startActivity(
                                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                                            )
                                        },
                                        onDismiss = { NotificationPreferences.dismissBanner(this@MainActivity) },
                                    )
                                }
                                when (val current = screen) {
                                    is Screen.Hosts -> {
                                        val hosts by hostDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val recents by hostDao.observeRecents()
                                            .collectAsState(initial = emptyList())
                                        val scripts by scriptDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val groups by groupDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val credentials by credentialDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val hardwareLevels = rememberHardwareLevels(credentials)
                                        HomeScreen(
                                            loginNeeds = credentials.mapNotNull { credential ->
                                                loginNeed(credential, credential.keystoreAlias?.let(hardwareLevels::get))
                                                    ?.let { credential.id to it }
                                            }.toMap(),
                                            hosts = hosts,
                                            recents = recents,
                                            groups = groups,
                                            onUpdateGroup = { scope.launch { groupDao.update(it) } },
                                            onDeleteGroup = { g ->
                                                scope.launch {
                                                    hostDao.clearGroup(g.id)
                                                    groupDao.delete(g)
                                                }
                                            },
                                            onSetHostPositions = { hostDao.setPositions(it) },
                                            onSetGroupPositions = { groupDao.setPositions(it) },
                                            onMoveToGroup = { host, groupId ->
                                                scope.launch { hostDao.update(host.copy(groupId = groupId, position = null)) }
                                            },
                                            scripts = scripts,
                                            liveSessions = summaries,
                                            onQuickConnect = { target: QuickConnectTarget ->
                                                // Offer the saved credential instead of asking for a
                                                // password the vault already holds. `hosts` is the same
                                                // observeAll() the cards are drawn from, so the offer
                                                // can never rest on a staler list than the screen.
                                                val matches = savedHostsMatching(target, hosts)
                                                if (matches.isEmpty()) {
                                                    pendingQuickConnect = target
                                                } else {
                                                    pendingSavedHostOffer =
                                                        SavedHostOffer(target, matches)
                                                }
                                            },
                                            onOpenSession = { id ->
                                                targetSessionId = id
                                                openTerminal()
                                            },
                                            onOpenSessionList = { selectDestination(AppDestination.SESSIONS) },
                                            onConnectSaved = { host -> connectSaved(host) },
                                            onResumeSaved = { host -> resumeSaved(host) },
                                            viewedSessionIds = viewedSessionIds,
                                            onAddHost = {
                                                hostPrefill = null
                                                editingHostId = -1L
                                                push("addEdit")
                                            },
                                            onEditHost = {
                                                editingHostId = it.id
                                                push("addEdit")
                                            },
                                            onDeleteHost = { host ->
                                                scope.launch {
                                                    deleteHostWithCleanup(host, hostDao, credentialDao)
                                                        ?.let { scriptRunController.reportError(it, title = "Couldn't delete host") }
                                                }
                                            },
                                            onDuplicateHost = { host ->
                                                scope.launch {
                                                    duplicateHost(
                                                        host,
                                                        hostDao,
                                                        terminalProfileDao,
                                                        colorSchemeDao,
                                                        portForwardDao,
                                                    )
                                                }
                                            },
                                            onWakeHost = { host ->
                                                scope.launch {
                                                    askForLocalNetwork(this@MainActivity, null)
                                                    val message =
                                                        runCatching { sendMagicPacket(host.macAddress.orEmpty()) }
                                                            .fold(
                                                                { "Wake packet sent to ${host.label ?: host.hostname}" },
                                                                { it.message ?: "Couldn't send the wake packet" },
                                                            )
                                                    Toast.makeText(
                                                        this@MainActivity,
                                                        message,
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            },
                                            reachability = reachability,
                                            reachabilityEnabled = reachabilityEnabled,
                                            onRunScript = { script, host ->
                                                scriptRunController.request(
                                                    script,
                                                    hostId = host.id
                                                )
                                            },
                                            onImportSshConfig = { push("importSshConfig") },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.AddEditHost -> {
                                        val hosts by hostDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        // Another host gets a new form: nothing typed for one, a password
                                        // above all, may be saved to another.
                                        key(current.hostId ?: -1L) {
                                            AddEditHostScreen(
                                                existing = hosts.firstOrNull { it.id == current.hostId },
                                                hostDao = hostDao,
                                                groupDao = groupDao,
                                                credentialVault = credentialVault,
                                                credentialDao = credentialDao,
                                                keyEnrolment = keyEnrolment,
                                                terminalProfileDao = terminalProfileDao,
                                                colorSchemeDao = colorSchemeDao,
                                                keyBarLayoutDao = keyBarLayoutDao,
                                                portForwardDao = portForwardDao,
                                                scriptRunner = scriptRunner,
                                                sessionManager = sessionManager,
                                                onDone = { popBack() },
                                                modifier = Modifier.weight(1f),
                                                prefill = hostPrefill.takeIf { current.hostId == null },
                                                leaveRequested = leavingEditorFor != null,
                                                onLeaveAnswered = { leave ->
                                                    val prompt = leavingEditorFor
                                                    leavingEditorFor = null
                                                    if (leave && prompt != null) follow(prompt)
                                                },
                                            )
                                        }
                                    }

                                    is Screen.Sessions -> {
                                        // Only for resolving each session's display name:
                                        // SessionSummary carries a hostId; the row itself never travels
                                        // with it.
                                        val hosts by hostDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        SessionsListScreen(
                                            summaries = summaries,
                                            hosts = hosts,
                                            onOpenSession = { id ->
                                                targetSessionId = id
                                                openTerminal()
                                            },
                                            onReconnect = { reconnectSession(it) },
                                            onClose = sessionManager::closeSession,
                                            onOpenHosts = { selectDestination(AppDestination.HOSTS) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.Terminal -> {
                                        val scripts by scriptDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val sendToCurrentScripts =
                                            scripts.filter { runCatching { ScriptMode.valueOf(it.mode) }.getOrNull() == ScriptMode.SEND_TO_CURRENT }
                                        // Unfiltered by host: which ones suit the selected session is a
                                        // question only SessionsScreen can answer.
                                        val captureScripts =
                                            scripts.filter { runCatching { ScriptMode.valueOf(it.mode) }.getOrNull() == ScriptMode.CAPTURE }
                                        val hosts by hostDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        SessionsScreen(
                                            sessionManager = sessionManager,
                                            fileTransferController = fileTransferController,
                                            loggingController = loggingController,
                                            hosts = hosts,
                                            onNewSession = {
                                                selectDestination(AppDestination.HOSTS)
                                            },
                                            onNewSessionOnHost = { connectSaved(it) },
                                            onEditHost = {
                                                editingHostId = it
                                                push("addEdit")
                                            },
                                            onReconnect = { reconnectSession(it) },
                                            initialSessionId = targetSessionId,
                                            onSessionSelected = { targetSessionId = it },
                                            sendToCurrentScripts = sendToCurrentScripts,
                                            captureScripts = captureScripts,
                                            onRunScript = { script, connection ->
                                                scriptRunController.request(
                                                    script,
                                                    connection
                                                )
                                            },
                                            onBrowseFiles = { sessionId, _ ->
                                                if (sessionId != browsingSessionId) browsingPath = "."
                                                browsingSessionId = sessionId
                                                push("sftpBrowser")
                                            },
                                            terminalProfile = terminalProfile,
                                            terminalProfileDao = terminalProfileDao,
                                            keyBarLayoutDao = keyBarLayoutDao,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.Scripts -> {
                                        val scripts by scriptDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val hosts by hostDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        ScriptsScreen(
                                            scripts = scripts,
                                            hosts = hosts,
                                            onRun = { scriptRunController.request(it) },
                                            onAdd = {
                                                editingScriptId = -1L
                                                prefillTemplateName = null
                                                push("addEditScript")
                                            },
                                            onEdit = {
                                                editingScriptId = it.id
                                                prefillTemplateName = null
                                                push("addEditScript")
                                            },
                                            onDelete = { script ->
                                                scope.launch {
                                                    scriptDao.delete(
                                                        script
                                                    )
                                                }
                                            },
                                            onHistory = {
                                                historyScriptId = it.id
                                                push("scriptHistory")
                                            },
                                            modifier = Modifier.weight(1f),
                                            onAddFromTemplate = { template ->
                                                editingScriptId = -1L
                                                prefillTemplateName = template.name
                                                push("addEditScript")
                                            },
                                        )
                                    }

                                    is Screen.AddEditScript -> {
                                        val scripts by scriptDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val hosts by hostDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        // Once per template rather than per composition: the editor
                                        // keys its field state on this value, and toEntity() stamps
                                        // createdAt with the current time, so a fresh entity each
                                        // recomposition would reset the form under the user's fingers.
                                        val prefill = remember(prefillTemplateName) {
                                            ScriptTemplates.ALL.firstOrNull { it.name == prefillTemplateName }
                                                ?.toEntity()
                                        }
                                        ScriptEditorScreen(
                                            existing = scripts.firstOrNull { it.id == current.scriptId },
                                            hosts = hosts,
                                            scriptDao = scriptDao,
                                            onDone = { popBack() },
                                            modifier = Modifier.weight(1f),
                                            prefill = prefill,
                                        )
                                    }

                                    is Screen.ScriptHistory -> {
                                        val scripts by scriptDao.observeAll()
                                            .collectAsState(initial = emptyList())
                                        val runs by scriptRunDao.observeForScript(current.scriptId)
                                            .collectAsState(initial = emptyList())
                                        RunHistoryScreen(
                                            scriptName = scripts.firstOrNull { it.id == current.scriptId }?.name
                                                ?: "Script",
                                            runs = runs,
                                            onBack = { popBack() },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.Settings -> {
                                        SettingsScreen(
                                            colourTheme = colourTheme,
                                            onColourThemeChange = {
                                                AppearancePreferences.setColourTheme(
                                                    this@MainActivity,
                                                    it
                                                )
                                            },
                                            themeMode = themeMode,
                                            onThemeModeChange = {
                                                AppearancePreferences.setThemeMode(
                                                    this@MainActivity,
                                                    it
                                                )
                                            },
                                            exactSchemeColours = exactSchemeColours,
                                            onExactSchemeColoursChange = {
                                                AppearancePreferences.setExactSchemeColours(
                                                    this@MainActivity,
                                                    it
                                                )
                                            },
                                            // Each writes its pref and restarts the probe, which
                                            // re-reads all three.
                                            reachabilityEnabled = reachabilityEnabled,
                                            onReachabilityEnabledChange = {
                                                ReachabilityPreferences.setEnabled(
                                                    this@MainActivity,
                                                    it
                                                )
                                                reachabilityProbe.start()
                                            },
                                            reachabilityInterval = reachabilityInterval,
                                            onReachabilityIntervalChange = {
                                                ReachabilityPreferences.setInterval(
                                                    this@MainActivity,
                                                    it
                                                )
                                                reachabilityProbe.start()
                                            },
                                            reachabilityMetered = reachabilityMetered,
                                            onReachabilityMeteredChange = {
                                                ReachabilityPreferences.setAllowsMetered(
                                                    this@MainActivity,
                                                    it
                                                )
                                                reachabilityProbe.start()
                                            },
                                            automationEnabled = automationEnabled,
                                            onAutomationEnabledChange = {
                                                AutomationPreferences.setEnabled(this@MainActivity, it)
                                            },
                                            automationToken = automationToken,
                                            onRegenerateAutomationToken = {
                                                AutomationPreferences.regenerateToken(this@MainActivity)
                                            },
                                            onOpenTerminalSettings = { push("terminalSettings") },
                                            onOpenKnownHosts = { push("knownHosts") },
                                            onExportConfig = configExporter::writeTo,
                                            onImportConfig = { uri ->
                                                configImporter.readFrom(uri).also {
                                                    // rememberPrefState already reflects the imported
                                                    // values; only the probe needs a deliberate kick.
                                                    reachabilityProbe.start()
                                                }
                                            },
                                            onOpenLicenses = { push("license") },
                                            supporterState = supporterState,
                                            onBecomeSupporter = { purchaseOptionId -> supporterBilling.launchPurchase(this@MainActivity, purchaseOptionId) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.TerminalSettings -> {
                                        TerminalSettingsScreen(
                                            terminalProfileDao = terminalProfileDao,
                                            colorSchemeDao = colorSchemeDao,
                                            onOpenKeyBarLayouts = { push("keyBarLayouts") },
                                            onBack = { popBack() },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.SftpBrowser -> {
                                        val connection =
                                            summaries.firstOrNull { it.id == current.sessionId }?.connection
                                        if (connection == null) {
                                            // The session closed while this screen was open - nothing
                                            // left to browse.
                                            LaunchedEffect(Unit) { popBack() }
                                        } else {
                                            SftpBrowserScreen(
                                                connection = connection,
                                                fileTransferController = fileTransferController,
                                                onBack = { popBack() },
                                                onEdit = { entry ->
                                                    editingRemotePath = entry.path
                                                    push("remoteEdit")
                                                },
                                                onOpenInTerminal = { path ->
                                                    cdCommand(path)?.let { connection.write(it) }
                                                    targetSessionId = current.sessionId
                                                    popBack()
                                                },
                                                modifier = Modifier.weight(1f),
                                                startPath = browsingPath,
                                                onPathChange = { browsingPath = it },
                                            )
                                        }
                                    }

                                    is Screen.RemoteEdit -> {
                                        RemoteTextEditorScreen(
                                            connection = summaries.firstOrNull { it.id == current.sessionId }?.connection,
                                            sessionId = current.sessionId,
                                            path = current.path,
                                            onBack = { popBack() },
                                            darkTheme = darkTheme,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.KeyBarLayouts -> {
                                        KeyBarLayoutsScreen(
                                            keyBarLayoutDao = keyBarLayoutDao,
                                            onBack = { popBack() },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.Keys -> {
                                        KeysScreen(
                                            credentialDao = credentialDao,
                                            credentialVault = credentialVault,
                                            hostDao = hostDao,
                                            biometricGate = biometricGate,
                                            showKeyId = keyToShow,
                                            onKeyShown = { keyToShow = null },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.KnownHosts -> {
                                        KnownHostsScreen(
                                            knownHostsFile = File(filesDir, KNOWN_HOSTS_FILE_NAME),
                                            onBack = { popBack() },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.License -> {
                                        LicenseScreen(
                                            onBack = { popBack() },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    is Screen.ImportSshConfig -> {
                                        ImportSshConfigScreen(
                                            hostDao = hostDao,
                                            credentialDao = credentialDao,
                                            credentialVault = credentialVault,
                                            onDone = { popBack() },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }

                        val pendingHostVerification by hostVerificationGate.pending.collectAsState()
                        pendingHostVerification.values.firstOrNull()
                            ?.let { HostVerificationDialog(it) }

                        val pendingKeyboardInteractive by keyboardInteractiveGate.pending.collectAsState()
                        pendingKeyboardInteractive.values.firstOrNull()
                            ?.let { KeyboardInteractiveDialog(it) }

                        ScriptRunDialogs(
                            scriptRunController,
                            hostsForScriptPicker,
                            groupsForScriptPicker,
                            // A tab switch drops the sub-stack, so never offered over a pushed screen.
                            onOpenHosts = { selectDestination(AppDestination.HOSTS) }.takeIf { subStack.isEmpty() },
                        )

                        // Never shown alongside the password prompt: "Enter password" hands the
                        // same target to it.
                        pendingSavedHostOffer?.let { offer ->
                            QuickConnectSavedHostDialog(
                                target = offer.target,
                                matches = offer.matches,
                                onUseSaved = { host ->
                                    pendingSavedHostOffer = null
                                    connectSaved(host)
                                },
                                onEnterPassword = {
                                    pendingSavedHostOffer = null
                                    pendingQuickConnect = offer.target
                                },
                                onCancel = { pendingSavedHostOffer = null },
                            )
                        }

                        pendingAgentConsent?.let { consent ->
                            AgentForwardingDialog(
                                // A retry asks because the address changed, which the label would hide.
                                hostName = consent.host.label?.takeIf { it.isNotBlank() && consent.sessionId == null }
                                    ?: consent.host.hostname,
                                keys = consent.keys,
                                onForward = { approved ->
                                    clearAgentConsent()
                                    consent.sessionId?.let { reconnectWithConsent(it, consent.host, approved) }
                                        ?: connectSavedResolved(consent.host, approved)
                                },
                                onWithoutForwarding = {
                                    clearAgentConsent()
                                    consent.sessionId?.let { reconnectWithConsent(it, consent.host, emptyList()) }
                                        ?: connectSavedResolved(consent.host)
                                },
                                // Backing out of a retry leaves the tab as it was.
                                onDismiss = if (consent.sessionId != null) {
                                    { clearAgentConsent() }
                                } else {
                                    {
                                        clearAgentConsent()
                                        connectSavedResolved(consent.host)
                                    }
                                },
                            )
                        }

                        val supportTiers = (supporterState as? SupporterState.Purchasable)?.tiers
                        if (showSupportPrompt && supportTiers != null && isNavAtRoot(destination, subStack)) {
                            SupportPromptDialog(
                                tiers = supportTiers,
                                onBecomeSupporter = { purchaseOptionId ->
                                    showSupportPrompt = false
                                    SupportPreferences.markPromptSettled(this@MainActivity)
                                    supporterBilling.launchPurchase(this@MainActivity, purchaseOptionId)
                                },
                                onDismiss = {
                                    showSupportPrompt = false
                                    SupportPreferences.markPromptSettled(this@MainActivity)
                                },
                            )
                        }

                        pendingQuickConnect?.let { target ->
                            QuickConnectPasswordDialog(
                                target = target,
                                onCancel = { pendingQuickConnect = null },
                                onConnect = { password, save ->
                                    pendingQuickConnect = null
                                    val sessionId =
                                        sessionManager.openSession(
                                            ConnectionSpec(
                                                target.host,
                                                target.port,
                                                target.username,
                                                AuthMethod.Password(password),
                                                hostId = null
                                            ),
                                        )
                                    // Recorded here, acted on by the LaunchedEffect below once the
                                    // session is actually CONNECTED. Saving on the tap would
                                    // happily persist a typo.
                                    recordSaveChoice(sessionId, target, password, save)
                                    // Quick connect goes through sessionManager directly, having a
                                    // password to hand off, so it needs its own copy of
                                    // openSession's landing behaviour.
                                    targetSessionId = sessionId
                                    openTerminal()
                                },
                                onUseKey = {
                                    pendingQuickConnect = null
                                    hostPrefill = target
                                    editingHostId = -1L
                                    push("addEdit")
                                },
                            )
                        }

                        // Gone with its tab, or once that is no longer failed.
                        passwordRetrySessionId
                            ?.takeIf { id -> summaries.any { it.id == id && it.status == SessionStatus.FAILED } }
                            ?.let { id -> sessionManager.specOf(id)?.let { id to it } }
                            ?.let { (id, spec) ->
                                val target = QuickConnectTarget(spec.username, spec.hostname, spec.port)
                                QuickConnectPasswordDialog(
                                    target = target,
                                    initialSave = id in savingSessionIds,
                                    onCancel = { passwordRetrySessionId = null },
                                    onConnect = { password, save ->
                                        passwordRetrySessionId = null
                                        val retry = spec.copy(authMethod = AuthMethod.Password(password))
                                        if (sessionManager.reconnectNow(id, retry)) recordSaveChoice(id, target, password, save)
                                    },
                                )
                            }
                    }
                }

                // Outside screenContent, which the two layouts below call from different places.
                FileTransferDialogs(fileTransferController)
                SessionLoggingEffects(loggingController) { connection ->
                    sessionManager.summaries.value.any { it.connection === connection && it.status == SessionStatus.CONNECTED }
                }

                if (useRail) {
                    // Medium/expanded width: a side rail beside the content, both in one Row.
                    // Scaffold has no side-rail slot, so the rail sits outside it and the inner
                    // Scaffold still only handles the status/nav bar insets; the rail's width is
                    // reserved by the Row's weight.
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (navChromeVisible) {
                            ShellwaveNavigationRail(
                                selected = destination,
                                onSelect = ::selectDestination
                            )
                        }
                        Scaffold(modifier = Modifier.weight(1f)) { innerPadding ->
                            screenContent(
                                innerPadding
                            )
                        }
                    }
                } else {
                    // Compact width: Scaffold's own bottomBar slot, so its insets fold into
                    // innerPadding.
                    Scaffold(
                        bottomBar = {
                            if (navChromeVisible) ShellwaveNavigationBar(
                                selected = destination,
                                onSelect = ::selectDestination
                            )
                        },
                    ) { innerPadding -> screenContent(innerPadding) }
                }
            }
        }
    }

    override fun onDestroy() {
        scriptRunController.detach(this)
        PermissionGate.detach(this, instanceId)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_INSTANCE_ID, instanceId)
        outState.putBoolean(STATE_NOTIFICATIONS_GRANTED, notificationsGranted.value)
    }

    override fun onResume() {
        super.onResume()
        // A second instance may have taken the gate over and since gone.
        PermissionGate.attach(this, instanceId, requestPermission)
        // Also picks up a grant made in system settings.
        val granted =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
        // Android dropped the notification posted before the grant, so have the service post it again.
        if (granted && !notificationsGranted.value && sessionManager.summaries.value.isNotEmpty()) {
            startService(Intent(this, SessionService::class.java))
        }
        notificationsGranted.value = granted
    }

    // MainActivity is launchMode="singleTop" (see the manifest), so tapping the notification while
    // the app is already running redelivers here instead of creating a second instance.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun applyScreenPrivacy(hide: Boolean) {
        if (hide) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Cold start (via [onCreate]) and warm relaunch (via [onNewIntent]) both funnel through here. */
    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_SESSIONS, false) == true) {
            openSessionsRequested.value = true
        }
        intent?.getLongExtra(EXTRA_RUN_SCRIPT_ID, -1L)?.takeIf { it >= 0 }
            ?.let { runScriptRequested.value = it }
        intent?.getLongExtra(EXTRA_OPEN_HOST_ID, -1L)?.takeIf { it >= 0 }
            ?.let { openHostRequested.value = it }
    }
}

/**
 * One item per [AppDestination], in enum declaration order.
 *
 * [alwaysShowLabel] stays `true`, so the visible label is also the accessible name and
 * `contentDescription = null` on the [Icon] is correct: a description would make TalkBack read
 * every tab twice.
 */
@Composable
private fun ShellwaveNavigationBar(
    selected: AppDestination,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationBar(modifier = modifier) {
        AppDestination.entries.forEach { destination ->
            NavigationBarItem(
                selected = destination == selected,
                onClick = { onSelect(destination) },
                icon = { Icon(destination.icon, contentDescription = null) },
                label = { Text(destination.label) },
            )
        }
    }
}

/** [ShellwaveNavigationBar] for medium/expanded widths - rail components, same reasoning. */
@Composable
private fun ShellwaveNavigationRail(
    selected: AppDestination,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationRail(modifier = modifier) {
        AppDestination.entries.forEach { destination ->
            NavigationRailItem(
                selected = destination == selected,
                onClick = { onSelect(destination) },
                icon = { Icon(destination.icon, contentDescription = null) },
                label = { Text(destination.label) },
            )
        }
    }
}

/** A slim card - it never blocks anything, so a dialog would overstate it. */
@Composable
private fun NotificationsDeniedBanner(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onOpenSettings,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = LocalReadableInset.current)
            .padding(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Notifications are off - running sessions won't show a status, and widget and tile script results only flash up briefly. Tap to turn them on.",
                modifier = Modifier.weight(1f).padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss notifications banner")
            }
        }
    }
}
