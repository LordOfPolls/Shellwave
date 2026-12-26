package io.github.lordofpolls.shellwave.core.prefs

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportPreferencesTest {

    private val prefs = FakeSharedPreferences()
    private val context: Context = object : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private val day = 24 * 60 * 60 * 1000L
    private val installed = 1000 * day

    private fun use(times: Int) = repeat(times) { SupportPreferences.recordUse(context) }

    private fun reviewDue(days: Long) =
        SupportPreferences.shouldAskForReview(context, installed + days * day, installed)

    private fun donationDue(days: Long) =
        SupportPreferences.shouldPrompt(context, installed + days * day, installed)

    @Test
    fun `a review needs 15 uses and 7 days, then 100 more uses and 90 more days`() {
        use(14)
        assertFalse(reviewDue(7))
        use(1)
        assertFalse(reviewDue(6))
        assertTrue(reviewDue(7))

        SupportPreferences.markReviewAsked(context, installed + 7 * day)
        use(99)
        assertFalse(reviewDue(97))
        use(1)
        assertFalse(reviewDue(96))
        assertTrue(reviewDue(97))
    }

    @Test
    fun `the donation prompt needs 50 uses and 30 days, and never returns once settled`() {
        use(49)
        assertFalse(donationDue(30))
        use(1)
        assertFalse(donationDue(29))
        assertTrue(donationDue(30))

        SupportPreferences.markPromptSettled(context, installed + 30 * day)
        assertFalse(donationDue(1000))
    }

    @Test
    fun `a review and the donation prompt stay 14 days apart, either way round`() {
        use(50)
        SupportPreferences.markReviewAsked(context, installed + 40 * day)
        assertFalse(donationDue(53))
        assertTrue(donationDue(54))

        prefs.edit().clear().apply()
        use(50)
        SupportPreferences.markPromptSettled(context, installed + 40 * day)
        assertFalse(reviewDue(53))
        assertTrue(reviewDue(54))
    }

    @Test
    fun `a donation prompt settled before timestamps existed does not hold back a review`() {
        use(15)
        prefs.edit().putBoolean("support_prompt_settled", true).apply()
        assertTrue(reviewDue(7))
    }
}
