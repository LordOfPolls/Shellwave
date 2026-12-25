package io.github.lordofpolls.shellwave.feature.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Launches a system picker once per request. A recreated composition must not launch it again, and a
 * null check on the pending request can't tell: a parked result clears it after the effect captured it.
 */
internal class PickerLaunch {
    var requestId by mutableStateOf(0L)
        private set
    private var launchedId = 0L

    fun request() {
        requestId++
    }

    fun claim(): Boolean = (launchedId != requestId).also { launchedId = requestId }
}
