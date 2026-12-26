package io.github.lordofpolls.shellwave.core.review

import android.app.Activity
import com.google.android.play.core.ktx.launchReview
import com.google.android.play.core.ktx.requestReview
import com.google.android.play.core.review.ReviewManagerFactory
import io.github.lordofpolls.shellwave.core.prefs.SupportPreferences
import kotlinx.coroutines.CancellationException

suspend fun askForReview(activity: Activity) {
    val manager = ReviewManagerFactory.create(activity)
    try {
        val review = manager.requestReview()
        // A dialog or fingerprint prompt opened while Play was answering: ask another time.
        if (!activity.hasWindowFocus()) return
        // After the request so an offline failure is retried, before the launch so a rotation
        // cancelling it can't ask twice.
        SupportPreferences.markReviewAsked(activity)
        manager.launchReview(activity, review)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Not just ReviewException: the library also fails with bare RuntimeException and RemoteException.
    }
}
