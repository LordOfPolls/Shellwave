package io.github.lordofpolls.shellwave.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.core.prefs.BellMode
import io.github.lordofpolls.shellwave.core.prefs.BellPreferences
import io.github.lordofpolls.shellwave.core.prefs.PrivacyPreferences
import io.github.lordofpolls.shellwave.core.prefs.SessionLayoutPreferences
import io.github.lordofpolls.shellwave.core.prefs.rememberPrefState
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import io.github.lordofpolls.shellwave.ui.design.BackTopBar
import io.github.lordofpolls.shellwave.ui.design.LocalReadableInset
import kotlinx.coroutines.launch

/**
 * Font size, cursor style and sixteen ANSI hex values are real settings nobody opens twice, so they
 * are a pushed screen rather than disclosure groups on the main Settings scroll.
 *
 * Writing is all this screen does: MainActivity's observeDefault() collector calls
 * SessionManager.applyDefaultColorScheme so an edit reaches an already-open session.
 */
@Composable
fun TerminalSettingsScreen(
    terminalProfileDao: TerminalProfileDao,
    colorSchemeDao: ColorSchemeDao,
    onOpenKeyBarLayouts: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val bellMode by rememberPrefState { BellPreferences.get(it) }
    val remoteClipboard by rememberPrefState { PrivacyPreferences.remoteClipboardAllowed(it) }
    val allowTerminalDictation by rememberPrefState { PrivacyPreferences.allowTerminalDictation(it) }
    val fullWidthTerminal by rememberPrefState { SessionLayoutPreferences.getFullWidthTerminal(it) }
    val hideKeyBarWithKeyboard by rememberPrefState { SessionLayoutPreferences.getHideKeyBarWithKeyboard(it) }

    var profile by remember { mutableStateOf(DEFAULT_TERMINAL_PROFILE) }
    var profileLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        terminalProfileDao.getDefault()?.let { profile = it }
        profileLoaded = true
    }

    fun save(updated: TerminalProfileEntity) {
        profile = updated
        scope.launch { terminalProfileDao.upsertDefault(updated) }
    }

    var scheme by remember { mutableStateOf(DEFAULT_COLOR_SCHEME) }
    var schemeLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        colorSchemeDao.getDefault()?.let { scheme = it }
        schemeLoaded = true
    }

    fun saveScheme(updated: ColorSchemeEntity) {
        scheme = updated
        scope.launch { colorSchemeDao.upsertDefault(updated) }
    }

    Column(modifier = modifier.fillMaxSize()) {
        BackTopBar(title = "Terminal", onBack = onBack)

        // A font picked across a rotation arrives as soon as the fields compose, so not before the load.
        if (profileLoaded && schemeLoaded) Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LocalReadableInset.current)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsSectionHeader("Profile", first = true)
            TerminalProfileFields(profile = profile, onChange = ::save, previewScheme = scheme)

            SettingsSectionHeader("Colour scheme")
            ColorSchemeFields(scheme = scheme, onChange = ::saveScheme)

            SettingsSectionHeader("Key bar")
            Text(
                "Custom keys, macros, one or two rows. A layout is assigned per host.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsRow(
                title = "Manage key bar layouts",
                chevron = true,
                onClick = onOpenKeyBarLayouts,
            )
            SettingsSwitch(
                title = "Hide with a physical keyboard",
                description = "Hide the key bar while a hardware keyboard is attached.",
                checked = hideKeyBarWithKeyboard,
                onCheckedChange = { SessionLayoutPreferences.setHideKeyBarWithKeyboard(context, it) },
            )

            SettingsSectionHeader("Sessions")
            SettingsRadioGroup(
                label = "Bell",
                options = BellMode.entries,
                selected = bellMode,
                labelOf = BellPreferences::modeName,
                onSelect = { BellPreferences.set(context, it) },
            )
            SettingsSwitch(
                title = "Let servers copy to the clipboard",
                description = "Programs on the server, such as tmux, can replace what's on your clipboard. Your own Copy and Paste always work.",
                checked = remoteClipboard,
                onCheckedChange = { PrivacyPreferences.setRemoteClipboardAllowed(context, it) },
            )
            SettingsSwitch(
                title = "Allow voice dictation in terminal",
                description = "Uses a normal text field instead of a visible password field so dictation tools (like Wispr Flow) can appear. Your keyboard and dictation apps can see lines you type, including passwords at prompts like sudo, and may show suggestions.",
                checked = allowTerminalDictation,
                onCheckedChange = { PrivacyPreferences.setAllowTerminalDictation(context, it) },
            )
            SettingsSwitch(
                title = "Full-width terminal",
                description = "On a wide or unfolded screen, give the terminal the whole window instead of splitting it with the session list.",
                checked = fullWidthTerminal,
                onCheckedChange = { SessionLayoutPreferences.setFullWidthTerminal(context, it) },
            )

            Spacer(modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}
