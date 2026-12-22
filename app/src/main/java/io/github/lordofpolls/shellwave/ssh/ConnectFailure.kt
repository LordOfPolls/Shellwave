package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.userauth.UserAuthException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val SSHJ_EXHAUSTED_MESSAGE = "Exhausted available authentication methods"

/**
 * sshj reports a plain wrong password as "Exhausted available authentication methods", which
 * describes its own loop over candidate methods and so reads like a missing algorithm or provider.
 * That sent one debugging session after an imaginary R8 regression while the server's log had the
 * same event as `Failed password`.
 *
 * Matching a library's literal string is fragile across upgrades, but it is tolerable here because
 * of how it breaks: a reworded sshj release stops matching and the original message reaches the
 * user, which is where this started. The replacement claims only what sshj actually reports, that
 * the server rejected the attempt, and offers the username as a suspect because a wrong one fails
 * identically.
 *
 * Everything else passes through. sshj's other failures already name their cause, and friendlier
 * phrasing would cost the diagnosis.
 */
internal fun describeConnectFailure(e: Throwable, authMethod: AuthMethod): String =
    when (e.signRefusal()) {
        SignRefusal.NO_SCREEN -> "Signing in needs your fingerprint and Shellwave wasn't on screen to ask."
        SignRefusal.DECLINED -> "You refused the signature."
        SignRefusal.TIMED_OUT -> "The fingerprint prompt timed out."
        SignRefusal.CANCELLED -> "The fingerprint prompt was cancelled."
        null -> describeOtherFailure(e, authMethod)
    }

private fun describeOtherFailure(e: Throwable, authMethod: AuthMethod): String =
    when {
        e is UserAuthException && e.message == SSHJ_EXHAUSTED_MESSAGE ->
            when (authMethod) {
                is AuthMethod.Password -> "Authentication failed - the server rejected that username or password."
                is AuthMethod.PrivateKey -> "Authentication failed - the server rejected that username or key."
                is AuthMethod.HardwareKey -> "Authentication failed - the server rejected that username or key."
                // The username was already accepted, or the method would not have prompted.
                is AuthMethod.KeyboardInteractive -> "Authentication failed - the server rejected that response."
            }
        // The stock JDK messages are too bare to stand alone: "Connection refused" with no subject,
        // a bare hostname, and "Timeout expired: 30000 MILLISECONDS".
        e is ConnectException -> "Could not reach the server - nothing accepted a connection on that host and port."
        e is UnknownHostException -> "Could not find that host - the name did not resolve."
        e is SocketTimeoutException -> "The server did not respond in time."
        else -> e.message ?: "Connection failed"
    }

enum class FailureKind { REFUSED, TIMED_OUT, UNKNOWN_HOST, AUTH, SIGN_REFUSED, OTHER }

/** What the status panel shows beyond [describeConnectFailure]'s sentence. [details] is class and message only, never credentials. */
data class ConnectFailureInfo(val kind: FailureKind, val heading: String, val details: String)

/** Mirrors [describeConnectFailure]'s own checks, on the exception, so the display wording can change freely. */
internal fun classifyConnectFailure(e: Throwable): FailureKind =
    when {
        e.signRefusal() != null -> FailureKind.SIGN_REFUSED
        e is UserAuthException -> FailureKind.AUTH
        e is ConnectException -> FailureKind.REFUSED
        e is UnknownHostException -> FailureKind.UNKNOWN_HOST
        e is SocketTimeoutException -> FailureKind.TIMED_OUT
        else -> FailureKind.OTHER
    }

internal fun failureHeading(kind: FailureKind, host: String, port: Int): String =
    when (kind) {
        FailureKind.REFUSED, FailureKind.TIMED_OUT -> "Couldn't reach $host:$port"
        FailureKind.UNKNOWN_HOST -> "Couldn't find $host"
        FailureKind.AUTH, FailureKind.SIGN_REFUSED -> "Couldn't sign in to $host:$port"
        FailureKind.OTHER -> "Couldn't connect to $host:$port"
    }

internal fun connectFailureInfo(e: Throwable, host: String, port: Int): ConnectFailureInfo {
    val kind = classifyConnectFailure(e)
    return ConnectFailureInfo(
        kind,
        failureHeading(kind, host, port),
        listOfNotNull(e.javaClass.name, e.message).joinToString(": "),
    )
}
