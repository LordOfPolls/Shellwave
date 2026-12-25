package io.github.lordofpolls.shellwave.core.prefs

import android.content.Context

private const val KEY_REMOTE_CLIPBOARD = "remote_clipboard"

object PrivacyPreferences {
    fun remoteClipboardAllowed(context: Context): Boolean =
        sharedPrefs(context).getBoolean(KEY_REMOTE_CLIPBOARD, true)

    fun setRemoteClipboardAllowed(context: Context, allowed: Boolean) {
        sharedPrefs(context).edit().putBoolean(KEY_REMOTE_CLIPBOARD, allowed).apply()
    }
}
