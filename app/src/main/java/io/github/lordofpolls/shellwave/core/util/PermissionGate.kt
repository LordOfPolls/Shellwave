package io.github.lordofpolls.shellwave.core.util

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one way a runtime permission is requested, so two are never in flight: Android silently drops
 * the second. The pending answer lives here, not in the Activity, so a recreated one still delivers
 * it. State is main-thread only.
 *
 * An Activity is named by an id that survives recreation, because the result goes only to the one
 * that launched the prompt.
 */
object PermissionGate {
    private var activity: ComponentActivity? = null
    private var activityId = ""
    private var launcher: ActivityResultLauncher<String>? = null
    private var pending: CompletableDeferred<Boolean>? = null
    private var pendingId: String? = null

    fun attach(activity: ComponentActivity, id: String, launcher: ActivityResultLauncher<String>) {
        this.activity = activity
        activityId = id
        this.launcher = launcher
    }

    fun detach(activity: ComponentActivity, id: String) {
        if (activity.isFinishing) release(id)
        if (this.activity !== activity) return
        this.activity = null
        launcher = null
    }

    fun answered(granted: Boolean) {
        pending?.complete(granted)
        pending = null
        pendingId = null
    }

    /** [id] is gone for good: if it launched the pending prompt, no answer is coming. */
    internal fun release(id: String) {
        if (id == pendingId) answered(false)
    }

    /**
     * Returns once the user has answered, or at once with no Activity on screen. [onPrompt] runs only
     * if this call is the one that puts a prompt up.
     */
    suspend fun request(permission: String, onPrompt: () -> Unit = {}): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val current = activity ?: return@withContext false
            if (ContextCompat.checkSelfPermission(current, permission) == PackageManager.PERMISSION_GRANTED) {
                return@withContext true
            }
            if (!current.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@withContext false
            ask(activityId) {
                launcher?.launch(permission)
                onPrompt()
            }
        }

    /**
     * Joins a pending prompt instead of launching another. One belonging to a different instance is
     * hidden underneath this one and can't be answered until it closes, so that is not waited for.
     */
    internal suspend fun ask(id: String, launch: () -> Unit): Boolean {
        pending?.let { return if (id == pendingId) it.await() else false }
        val answer = CompletableDeferred<Boolean>()
        pending = answer
        pendingId = id
        launch()
        return answer.await()
    }

    /**
     * Asks, or opens the app's settings page once Android has stopped showing the prompt. The
     * rationale flag alone is false both before the first request and after a permanent refusal, so
     * it is read on both sides of the request.
     */
    suspend fun requestOrOpenSettings(permission: String) = withContext(Dispatchers.Main.immediate) {
        val couldExplain = activity?.shouldShowRequestPermissionRationale(permission) ?: return@withContext
        if (request(permission) || couldExplain) return@withContext
        val current = activity ?: return@withContext
        if (!current.shouldShowRequestPermissionRationale(permission)) {
            current.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${current.packageName}".toUri()),
            )
        }
    }
}
