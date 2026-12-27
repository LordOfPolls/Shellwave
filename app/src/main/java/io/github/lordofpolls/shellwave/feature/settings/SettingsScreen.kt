package io.github.lordofpolls.shellwave.feature.settings

import android.content.ClipData
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.lordofpolls.shellwave.BuildConfig
import io.github.lordofpolls.shellwave.core.billing.SupporterState
import io.github.lordofpolls.shellwave.core.billing.SupporterTier
import io.github.lordofpolls.shellwave.core.prefs.ColourTheme
import io.github.lordofpolls.shellwave.core.prefs.PrivacyPreferences
import io.github.lordofpolls.shellwave.core.prefs.ReachabilityInterval
import io.github.lordofpolls.shellwave.core.prefs.ThemeMode
import io.github.lordofpolls.shellwave.core.prefs.rememberPrefState
import io.github.lordofpolls.shellwave.service.ACTION_RUN_SCRIPT
import io.github.lordofpolls.shellwave.service.EXTRA_SCRIPT_ID
import io.github.lordofpolls.shellwave.service.EXTRA_TOKEN
import io.github.lordofpolls.shellwave.ui.design.LocalReadableInset
import io.github.lordofpolls.shellwave.ui.design.MachineText
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * The Settings destination, as M3 preference groups built from [SettingsRow] and friends.
 *
 * Sections and not cards: a `titleSmall` header already groups its items, and a `Card` would spend
 * height drawing a container around that.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    colourTheme: ColourTheme,
    onColourThemeChange: (ColourTheme) -> Unit,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    exactSchemeColours: Boolean,
    onExactSchemeColoursChange: (Boolean) -> Unit,
    reachabilityEnabled: Boolean,
    onReachabilityEnabledChange: (Boolean) -> Unit,
    reachabilityInterval: ReachabilityInterval,
    onReachabilityIntervalChange: (ReachabilityInterval) -> Unit,
    reachabilityMetered: Boolean,
    onReachabilityMeteredChange: (Boolean) -> Unit,
    automationEnabled: Boolean,
    onAutomationEnabledChange: (Boolean) -> Unit,
    /** Null until the switch has been turned on for the first time, which is what mints one. */
    automationToken: String?,
    onRegenerateAutomationToken: () -> Unit,
    onOpenTerminalSettings: () -> Unit,
    onOpenKnownHosts: () -> Unit,
    onExportConfig: suspend (Uri) -> Unit,
    onImportConfig: suspend (Uri) -> ConfigImportSummary,
    onOpenLicenses: () -> Unit,
    supporterState: SupporterState,
    onBecomeSupporter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val hideScreenContents by rememberPrefState { PrivacyPreferences.hideScreenContents(it) }
    Scaffold(
        modifier = modifier,
        // MainActivity's Scaffold already applied the system bar insets without consuming them.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                windowInsets = WindowInsets(0, 0, 0, 0)
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LocalReadableInset.current)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsSectionHeader("Appearance", first = true)

            SettingsRadioGroup(
                label = "Theme",
                options = ThemeMode.entries,
                selected = themeMode,
                labelOf = { it.name.lowercase().replaceFirstChar(Char::uppercase) },
                onSelect = onThemeModeChange,
            )

            SettingsRadioGroup(
                label = "Colour",
                options = ColourTheme.entries,
                selected = colourTheme,
                labelOf = {
                    when (it) {
                        ColourTheme.DYNAMIC -> "Dynamic (Material You)"
                        ColourTheme.SCHEMATIC -> "Schematic"
                        ColourTheme.NOTHING -> "Nothing (dot-matrix)"
                    }
                },
                onSelect = onColourThemeChange,
            )

            SettingsSwitch(
                title = "Exact scheme colours",
                // Plain language over CAM16/HCT: the mechanism is documented at SchemeHarmonizer,
                // and a settings row has to say what changes.
                description = "Show colour schemes exactly as authored, without nudging them toward the app's accent. Only affects the terminal.",
                checked = exactSchemeColours,
                onCheckedChange = onExactSchemeColoursChange,
            )

            SettingsRow(
                title = "Terminal",
                description = "Font, cursor, scrollback, colour scheme, key bar layouts, bell and full-width mode.",
                chevron = true,
                onClick = onOpenTerminalSettings,
            )

            SettingsSectionHeader("Hosts")

            SettingsRow(
                title = "Trusted host keys",
                description = "The host keys accepted so far, with a fingerprint to check and a way to forget one.",
                chevron = true,
                onClick = onOpenKnownHosts,
            )

            SettingsSwitch(
                title = "Show which hosts are reachable",
                // This app makes no traffic the user did not ask for, so the one feature that
                // changes that says so in the row that turns it on.
                description = "Probes each saved host's SSH port and marks it UP or DOWN. No credentials used. Stops when you leave the app.",
                checked = reachabilityEnabled,
                onCheckedChange = onReachabilityEnabledChange,
            )

            if (reachabilityEnabled) {
                SettingsRadioGroup(
                    label = "How often",
                    options = ReachabilityInterval.entries,
                    selected = reachabilityInterval,
                    labelOf = { it.label },
                    onSelect = onReachabilityIntervalChange,
                )

                SettingsSwitch(
                    title = "Allow on mobile data",
                    description = "Off by default, so probing only happens on unmetered networks such as Wi-Fi.",
                    checked = reachabilityMetered,
                    onCheckedChange = onReachabilityMeteredChange,
                )

                Text(
                    "Hosts behind a jump host aren't probed - a direct connection to them would fail - so they show \"—\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSectionHeader("Privacy")

            SettingsSwitch(
                title = "Hide screen contents",
                description = "Blocks screenshots and screen recording, including your own, and blanks the Recents preview.",
                checked = hideScreenContents,
                onCheckedChange = { PrivacyPreferences.setHideScreenContents(context, it) },
            )

            SettingsSectionHeader("Automation")

            AutomationSettings(
                enabled = automationEnabled,
                onEnabledChange = onAutomationEnabledChange,
                token = automationToken,
                onRegenerate = onRegenerateAutomationToken,
            )

            SettingsSectionHeader("Backup")

            ConfigExportRow(onExport = onExportConfig)
            ConfigImportRow(onImport = onImportConfig)

            if (supporterState != SupporterState.Unavailable) {
                SettingsSectionHeader("Support")
                SupporterRow(state = supporterState, onBecomeSupporter = onBecomeSupporter)
            }

            SettingsSectionHeader("About")

            SettingsRow(
                title = "Version",
                description = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            )
            SettingsRow(
                title = "Source code",
                description = SOURCE_REPOSITORY_URL,
                onClick = { runCatching { uriHandler.openUri(SOURCE_REPOSITORY_URL) } },
            )
            SettingsRow(title = "Licences", chevron = true, onClick = onOpenLicenses)

            Spacer(modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}

/**
 * The app-wide automation gate: the switch, the token, and the two lines a user needs to wire up a
 * Tasker task without leaving the app to look up an action name.
 *
 * The description says what it lets other apps do. Every other switch here changes how Shellwave
 * looks or behaves; this one hands a capability to software the user has not audited, and the row
 * that turns it on is the only place that fact is guaranteed to be read.
 *
 * Regeneration sits behind a confirmation because it silently breaks every task holding the old
 * token, and the breakage shows up later as an automation that quietly stopped working.
 */
@Composable
private fun AutomationSettings(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    token: String?,
    onRegenerate: () -> Unit
) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmingRegenerate by rememberSaveable { mutableStateOf(false) }

    SettingsSwitch(
        title = "Let other apps run scripts",
        description = "Lets Tasker run a script over SSH with no confirmation. Each script must opt in, and the request needs the token below.",
        checked = enabled,
        onCheckedChange = onEnabledChange,
    )

    if (enabled && token != null) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = 8.dp)
        ) {
            Text("Token", style = MaterialTheme.typography.labelLarge)
            // A substituted lookalike glyph here would produce a silent, baffling failure in
            // another app.
            MachineText(token, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    scope.launch {
                        clipboard.setClipEntry(
                            ClipEntry(
                                ClipData.newPlainText(
                                    "Shellwave automation token",
                                    token
                                )
                            )
                        )
                    }
                    // Android 13+ confirms clipboard writes itself.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(context, "Token copied", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text("Copy token")
                }
                TextButton(onClick = { confirmingRegenerate = true }) { Text("Generate a new one") }
            }
            Text(
                "In Tasker: Send Intent, Target Activity, action $ACTION_RUN_SCRIPT, with extras " +
                        "$EXTRA_SCRIPT_ID (the script's id, shown when you edit it) and $EXTRA_TOKEN (the token above).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmingRegenerate) {
        AlertDialog(
            onDismissRequest = { confirmingRegenerate = false },
            title = { Text("Generate a new token?") },
            text = { Text("The old token stops working immediately - update any tasks using it.") },
            confirmButton = {
                TextButton(onClick = {
                    onRegenerate()
                    confirmingRegenerate = false
                }) {
                    Text("Generate")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    confirmingRegenerate = false
                }) { Text("Cancel") }
            },
        )
    }
}

/**
 * A one-time, no-functionality purchase, so the copy says up front that it unlocks nothing.
 *
 * Callers skip this entirely for [SupporterState.Unavailable] - an F-Droid build or a Play Console
 * listing where no tier resolves - so there's nothing to render for that case here.
 */
@Composable
private fun SupporterRow(state: SupporterState, onBecomeSupporter: (String) -> Unit) {
    when (state) {
        is SupporterState.Loading, is SupporterState.Unavailable -> Unit

        is SupporterState.Purchasable -> Column {
            SettingsRow(
                title = "Become a supporter",
                description = "A one-time purchase that unlocks nothing - just a way to say thanks. " +
                    "Pick whatever feels right.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.tiers.forEach { tier: SupporterTier ->
                    FilledTonalButton(onClick = { onBecomeSupporter(tier.purchaseOptionId) }) {
                        Text(tier.priceLabel)
                    }
                }
            }
        }

        is SupporterState.Supporter -> SettingsRow(
            title = "You're a supporter",
            description = "Thank you!",
        )
    }
}

/** `CreateDocument` rather than a fixed path: no storage permission, and the user picks where it lands. */
@Composable
private fun ConfigExportRow(onExport: suspend (Uri) -> Unit) {
    val scope = rememberCoroutineScope()
    var outcome by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            outcome = null
            scope.launch {
                outcome =
                    runCatching { onExport(uri) }
                        .fold(
                            { "Configuration exported." },
                            { it.message ?: "Could not write the export." },
                        )
            }
        }

    SettingsRow(
        title = "Export configuration",
        description = "Writes your hosts, groups, tunnels, scripts and settings to a JSON file, without passwords " +
                "or private keys. Hardware keys can't be backed up or moved, so make sure there's another way " +
                "into those servers before you uninstall.",
        onClick = { launcher.launch("shellwave-config-${LocalDate.now()}.json") },
    )
    outcome?.let {
        Text(it, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * `OpenDocument`, plus a confirmation the export has no need of: picking a file to read looks
 * harmless, while what follows writes rows and replaces every app-wide setting. The dialog is where
 * that gap gets closed, and it says what an export cannot carry before the picker opens rather than
 * after the import lands.
 *
 * The summary is a list of lines and not one string, because a line per skipped host is the useful
 * shape - see [ConfigImportSummary.lines].
 */
@Composable
private fun ConfigImportRow(onImport: suspend (Uri) -> ConfigImportSummary) {
    val scope = rememberCoroutineScope()
    var confirming by rememberSaveable { mutableStateOf(false) }
    var outcome by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var importing by remember { mutableStateOf(false) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null || importing) return@rememberLauncherForActivityResult
            importing = true
            outcome = emptyList()
            scope.launch {
                outcome =
                    runCatching { onImport(uri) }
                        .fold(
                            { it.lines() },
                            { listOf(it.message ?: "Could not read that file.") },
                        )
                importing = false
            }
        }

    SettingsRow(
        title = "Import configuration",
        description = "Reads a file written by Export. Hosts, tunnels, scripts and layouts are added " +
                "to what you already have; app-wide settings are replaced. Nothing is deleted.",
        onClick = { if (!importing) confirming = true },
    )
    outcome.forEach {
        Text(it, style = MaterialTheme.typography.bodySmall)
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Import a configuration?") },
            text = {
                Text(
                    "Everything in the file is added alongside what you already have, so hosts and " +
                            "scripts you kept will appear twice if the file also holds them. Your " +
                            "app-wide settings, terminal profile and colour scheme are replaced by the " +
                            "file's. Passwords and keys are not in an export, so you'll need to enter " +
                            "those again and replace any hardware keys.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    // Any type: a document provider can hand back a .json as text/plain or
                    // application/octet-stream, and refusing those means the file is unpickable.
                    launcher.launch(arrayOf("*/*"))
                }) {
                    Text("Choose file")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text("Cancel") }
            },
        )
    }
}
