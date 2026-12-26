package io.github.lordofpolls.shellwave.core.prefs

import android.content.Context
import androidx.core.content.edit

private const val PREFS_NAME = "shellwave_prefs"
private const val KEY_USE_COUNT = "support_use_count"
private const val KEY_PROMPT_SETTLED = "support_prompt_settled"
private const val KEY_PROMPT_SETTLED_AT = "support_prompt_settled_at"
private const val KEY_REVIEW_DUE_AT = "support_review_due_at"
private const val KEY_REVIEW_ASKED_AT = "support_review_asked_at"

private const val DAY_MS = 24 * 60 * 60 * 1000L

private const val REVIEW_AT_USE = 15
private const val REVIEW_AFTER_INSTALL_MS = 7 * DAY_MS
private const val REVIEW_AGAIN_AFTER = 100
private const val REVIEW_AGAIN_AFTER_MS = 90 * DAY_MS
private const val PROMPT_AT_USE = 50
private const val PROMPT_AFTER_INSTALL_MS = 30 * DAY_MS
private const val GAP_BETWEEN_ASKS_MS = 14 * DAY_MS

/**
 * A local tally of successful connections and script runs, used with the install age to decide when
 * to offer the donation prompt and when to ask for a store review
 */
object SupportPreferences {
    @Synchronized
    fun recordUse(context: Context) {
        val prefs = prefs(context)
        prefs.edit().putInt(KEY_USE_COUNT, prefs.getInt(KEY_USE_COUNT, 0) + 1).apply()
    }

    fun shouldPrompt(
        context: Context,
        now: Long = System.currentTimeMillis(),
        installedAt: Long = installedAt(context),
    ): Boolean {
        val prefs = prefs(context)
        return !prefs.getBoolean(KEY_PROMPT_SETTLED, false) &&
            prefs.getInt(KEY_USE_COUNT, 0) >= PROMPT_AT_USE &&
            now - installedAt >= PROMPT_AFTER_INSTALL_MS &&
            now - prefs.getLong(KEY_REVIEW_ASKED_AT, 0) >= GAP_BETWEEN_ASKS_MS
    }

    fun markPromptSettled(context: Context, now: Long = System.currentTimeMillis()) {
        prefs(context).edit {
            putBoolean(KEY_PROMPT_SETTLED, true)
            putLong(KEY_PROMPT_SETTLED_AT, now)
        }
    }

    fun shouldAskForReview(
        context: Context,
        now: Long = System.currentTimeMillis(),
        installedAt: Long = installedAt(context),
    ): Boolean {
        val prefs = prefs(context)
        return prefs.getInt(KEY_USE_COUNT, 0) >= prefs.getInt(KEY_REVIEW_DUE_AT, REVIEW_AT_USE) &&
            now - installedAt >= REVIEW_AFTER_INSTALL_MS &&
            now - prefs.getLong(KEY_REVIEW_ASKED_AT, 0) >= REVIEW_AGAIN_AFTER_MS &&
            now - prefs.getLong(KEY_PROMPT_SETTLED_AT, 0) >= GAP_BETWEEN_ASKS_MS
    }

    fun markReviewAsked(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = prefs(context)
        prefs.edit {
            putInt(KEY_REVIEW_DUE_AT, prefs.getInt(KEY_USE_COUNT, 0) + REVIEW_AGAIN_AFTER)
            putLong(KEY_REVIEW_ASKED_AT, now)
        }
    }

    private fun installedAt(context: Context) =
        context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
