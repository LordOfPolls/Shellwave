package io.github.lordofpolls.shellwave.ssh

enum class ConnectStep { CONNECTING, VERIFYING, SIGNING_IN, OPENING_SHELL }

/**
 * Where an attempt has got to. [hop] indexes [route] (each jump host, then the target last), so
 * every earlier entry has already authenticated.
 */
data class ConnectProgressInfo(
    val hop: Int,
    val step: ConnectStep,
    val route: List<String>,
    val sinceElapsedRealtime: Long,
)
