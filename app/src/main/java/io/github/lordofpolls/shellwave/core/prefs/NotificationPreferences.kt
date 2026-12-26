package io.github.lordofpolls.shellwave.core.prefs

import android.content.Context
import androidx.core.content.edit

private const val KEY_ASKED = "notifications_asked"
private const val KEY_BANNER_DISMISSED = "notifications_banner_dismissed"

object NotificationPreferences {
    fun wasAsked(context: Context): Boolean = sharedPrefs(context).getBoolean(KEY_ASKED, false)

    fun markAsked(context: Context) = sharedPrefs(context).edit { putBoolean(KEY_ASKED, true) }

    fun isBannerDismissed(context: Context): Boolean = sharedPrefs(context).getBoolean(KEY_BANNER_DISMISSED, false)

    fun dismissBanner(context: Context) = sharedPrefs(context).edit { putBoolean(KEY_BANNER_DISMISSED, true) }
}
