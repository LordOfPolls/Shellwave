package io.github.lordofpolls.shellwave.core.prefs

import android.content.Context
import androidx.core.content.edit

private const val KEY_REMOTE_CLIPBOARD = "remote_clipboard"
private const val KEY_HIDE_SCREEN_CONTENTS = "hide_screen_contents"
private const val KEY_ALLOW_TERMINAL_DICTATION = "allow_terminal_dictation"

object PrivacyPreferences {
    fun remoteClipboardAllowed(context: Context): Boolean =
        sharedPrefs(context).getBoolean(KEY_REMOTE_CLIPBOARD, true)

    fun setRemoteClipboardAllowed(context: Context, allowed: Boolean) {
        sharedPrefs(context).edit { putBoolean(KEY_REMOTE_CLIPBOARD, allowed) }
    }

    fun hideScreenContents(context: Context): Boolean =
        sharedPrefs(context).getBoolean(KEY_HIDE_SCREEN_CONTENTS, false)

    fun setHideScreenContents(context: Context, hide: Boolean) {
        sharedPrefs(context).edit { putBoolean(KEY_HIDE_SCREEN_CONTENTS, hide) }
    }

    fun allowTerminalDictation(context: Context): Boolean =
        sharedPrefs(context).getBoolean(KEY_ALLOW_TERMINAL_DICTATION, false)

    fun setAllowTerminalDictation(context: Context, allowed: Boolean) {
        sharedPrefs(context).edit { putBoolean(KEY_ALLOW_TERMINAL_DICTATION, allowed) }
    }
}
