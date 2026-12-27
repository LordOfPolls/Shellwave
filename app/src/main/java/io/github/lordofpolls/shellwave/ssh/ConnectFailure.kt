package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.connection.ConnectionException
import net.schmizz.sshj.connection.channel.OpenFailException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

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
internal fun describeConnectFailure(
    e: Throwable,
    authMethod: AuthMethod,
    allowLegacyAlgorithms: Boolean = false,
    jumpHost: String? = null,
    savedHost: Boolean = true,
): String {
    e.negotiationFailure()?.let { failure ->
        val server = jumpHost?.let { "Jump host $it" } ?: "The server"
        return when {
            allowLegacyAlgorithms || !failure.serverOffersLegacy() ->
                "$server and Shellwave have no SSH algorithms in common."
            savedHost -> "$server only offers old algorithms. Turn on \"Allow legacy algorithms\" for that host to connect."
            else -> "$server only offers old algorithms. Save this host and turn on \"Allow legacy algorithms\" there to connect."
        }
    }
    return when (e.signRefusal()) {
        SignRefusal.NO_SCREEN -> "Signing in needs your fingerprint and Shellwave wasn't on screen to ask."
        SignRefusal.NO_FINGERPRINT -> NO_FINGERPRINT_MESSAGE
        SignRefusal.DECLINED -> "You refused the signature."
        SignRefusal.TIMED_OUT -> "The fingerprint prompt timed out."
        SignRefusal.CANCELLED -> "The fingerprint prompt was cancelled."
        null -> describeOtherFailure(e, authMethod)
    }
}

// sshj 0.41.2's Proposal.firstMatch throws a TransportException with no DisconnectReason, reading
// "Unable to reach a settlement of <list>: [ours] and [theirs]". Theirs is raw server text, so
// nothing past <list> may reach the screen.
private fun Throwable.negotiationFailure(): TransportException? =
    generateSequence(this) { it.cause }.take(10)
        .filterIsInstance<TransportException>()
        .firstOrNull { it.message?.startsWith("Unable to reach a settlement of ") == true }

private fun TransportException.serverOffersLegacy(): Boolean =
    message.orEmpty().substringAfter("] and [", "").removeSuffix("]").split(", ").any { it in LEGACY_ALGORITHMS }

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

enum class FailureKind { REFUSED, NO_ROUTE, TIMED_OUT, UNKNOWN_HOST, AUTH, SIGN_REFUSED, SESSION_REFUSED, OTHER }

/**
 * What the status panel shows beyond [describeConnectFailure]'s sentence. [body] is shorter than that
 * sentence where the heading already says the same thing. [details] is class and message only, never
 * credentials. [hostId] is the saved jump host that failed, or null when the target did.
 */
data class ConnectFailureInfo(
    val kind: FailureKind,
    val heading: String,
    val body: String,
    val details: String,
    val hostId: Long? = null,
    /** Android is withholding the local network, which only the user can change. */
    val localNetworkBlocked: Boolean = false,
)

private const val LOCAL_NETWORK_BLOCKED =
    "Android is blocking Shellwave from your local network. Allow \"Nearby devices\" in the app's permissions, then retry."

// Android reports EHOSTUNREACH and ENETUNREACH as a plain ConnectException, with the errno only in
// the message (android.system.ErrnoException cannot be referenced from JVM tests).
private fun Throwable.isNoRoute(): Boolean =
    generateSequence(this) { it.cause }.any {
        it is NoRouteToHostException ||
            (it.message?.let { m -> "EHOSTUNREACH" in m || "ENETUNREACH" in m } == true)
    }

/**
 * Mirrors [describeConnectFailure]'s own checks, on the exception, so the display wording can change freely.
 * [tunnelled] is whether a failed channel open was a jump host forwarding onward; otherwise it was the shell's session channel.
 */
internal fun classifyConnectFailure(e: Throwable, tunnelled: Boolean = false): FailureKind =
    when {
        e.signRefusal() != null -> FailureKind.SIGN_REFUSED
        e is UserAuthException -> FailureKind.AUTH
        e is OpenFailException -> if (tunnelled) FailureKind.REFUSED else FailureKind.SESSION_REFUSED
        (e is ConnectException || e is NoRouteToHostException) && e.isNoRoute() -> FailureKind.NO_ROUTE
        e is ConnectException -> FailureKind.REFUSED
        e is UnknownHostException -> FailureKind.UNKNOWN_HOST
        e is SocketTimeoutException -> FailureKind.TIMED_OUT
        else -> FailureKind.OTHER
    }

private const val NO_FINGERPRINT_MESSAGE =
    "This key asks for your fingerprint before every signature, and none is set up. Add one in Android's " +
        "settings, or turn off \"Confirm each signature\" on the Keys screen."

/** Whether retrying would fail the same way until the user changes something or answers differently. */
internal fun needsUserAction(e: Throwable): Boolean {
    e.signRefusal()?.let {
        return it == SignRefusal.NO_FINGERPRINT || it == SignRefusal.DECLINED || it == SignRefusal.TIMED_OUT
    }
    if (e.negotiationFailure() != null) return true
    val causes = generateSequence(e) { it.cause }.take(10).toList()
    if (causes.any { (it as? SSHException)?.disconnectReason == DisconnectReason.HOST_KEY_NOT_VERIFIABLE }) return true
    // OpenSSH reports MaxAuthTries as a PROTOCOL_ERROR, so only its message tells it from a drop.
    val tooManyTries = causes.any {
        (it as? SSHException)?.disconnectReason == DisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE ||
            it.message?.contains("Too many authentication failures") == true
    }
    if (tooManyTries) return true
    // sshj also wraps a transport that died mid-auth, its keyboard-interactive NPE included, in a UserAuthException.
    return classifyConnectFailure(e) == FailureKind.AUTH &&
        causes.none {
            it is TransportException || it is ConnectionException || it is SocketException ||
                it is InterruptedIOException || it is TimeoutException || it is NullPointerException
        }
}

/** Fixed wording only: this goes in a notification, so nothing the server sent may reach it. */
internal fun stopReason(e: Throwable, promptCancelled: Boolean): String =
    when {
        promptCancelled -> "You cancelled the sign-in prompt."
        e.signRefusal() == SignRefusal.NO_FINGERPRINT -> NO_FINGERPRINT_MESSAGE
        e.signRefusal() == SignRefusal.DECLINED -> "You refused the signature."
        e.signRefusal() == SignRefusal.TIMED_OUT -> "The fingerprint prompt timed out."
        generateSequence(e) { it.cause }.take(10).any {
            (it as? SSHException)?.disconnectReason == DisconnectReason.HOST_KEY_NOT_VERIFIABLE
        } -> "The server's host key wasn't accepted."
        e.negotiationFailure() != null -> "No algorithms in common with the server."
        else -> "Sign-in failed."
    }

internal fun failureHeading(
    kind: FailureKind,
    host: String,
    port: Int,
    jumpHost: Boolean = false,
    via: String? = null,
): String {
    val subject = (if (jumpHost) "jump host " else "") + if (kind == FailureKind.UNKNOWN_HOST) host else "$host:$port"
    val where = subject + (via?.let { " via $it" } ?: "")
    return when (kind) {
        FailureKind.REFUSED, FailureKind.NO_ROUTE, FailureKind.TIMED_OUT -> "Couldn't reach $where"
        FailureKind.UNKNOWN_HOST -> "Couldn't find $where"
        FailureKind.AUTH, FailureKind.SIGN_REFUSED -> "Couldn't sign in to $where"
        FailureKind.SESSION_REFUSED -> "Couldn't open a shell on $where"
        FailureKind.OTHER -> "Couldn't connect to $where"
    }
}

/** Which jump host an attempt died on, taken from the last progress it reported; null [hop] is the target. */
internal class FailedHop(val hop: ProxyHop?, val via: String?) {
    val tunnelled get() = via != null
}

/**
 * The exception stays untouched, so [signRefusal] and the type checks above still see it; the hop comes
 * from [progress] instead. A failure while connecting to a hop past the first can only be the previous
 * jump host failing to open the channel onward, so that one is named as the way in.
 */
internal fun failedHop(spec: ConnectionSpec, progress: ConnectProgressInfo?): FailedHop {
    val index = (progress?.hop ?: spec.proxyHops.size).coerceIn(0, spec.proxyHops.size)
    val via = if (progress?.step == ConnectStep.CONNECTING && index > 0) spec.proxyHops[index - 1].hostname else null
    return FailedHop(spec.proxyHops.getOrNull(index), via)
}

/** [describeConnectFailure] with the credential of the host that actually failed. */
internal fun describeConnectFailure(e: Throwable, spec: ConnectionSpec, progress: ConnectProgressInfo?): String {
    val hop = failedHop(spec, progress).hop
    return describeConnectFailure(
        e,
        hop?.authMethod ?: spec.authMethod,
        hop?.allowLegacyAlgorithms ?: spec.allowLegacyAlgorithms,
        hop?.hostname,
        savedHost = hop != null || spec.hostId != null,
    )
}

private fun failureBody(kind: FailureKind, e: Throwable, tunnelled: Boolean, description: String): String =
    when {
        kind == FailureKind.SESSION_REFUSED -> "Signed in, but the server refused a session."
        e is OpenFailException && tunnelled -> "The jump host couldn't open a connection onward to it."
        kind == FailureKind.NO_ROUTE -> "No route to it. It may be off or on another network."
        kind == FailureKind.REFUSED -> "Nothing is listening on that port."
        kind == FailureKind.TIMED_OUT -> "No reply. It may be off, or a firewall is dropping the connection."
        kind == FailureKind.UNKNOWN_HOST -> "The name didn't resolve."
        else -> description
    }

/**
 * The only failures a missing local network grant can cause: no answer from the hop dialled directly.
 * Anything past it travels inside the tunnel, out of the permission's reach.
 */
internal fun mayBeLocalNetworkBlock(e: Throwable, spec: ConnectionSpec, progress: ConnectProgressInfo?): Boolean {
    val failed = failedHop(spec, progress)
    val kind = classifyConnectFailure(e, failed.tunnelled)
    return (kind == FailureKind.TIMED_OUT || kind == FailureKind.NO_ROUTE) && failed.hop == spec.proxyHops.firstOrNull()
}

/** [localNetworkBlocked] is that the permission is missing and the first hop's address is local. */
internal fun connectFailureInfo(
    e: Throwable,
    spec: ConnectionSpec,
    progress: ConnectProgressInfo?,
    localNetworkBlocked: Boolean = false,
): ConnectFailureInfo {
    val failed = failedHop(spec, progress)
    val kind = classifyConnectFailure(e, failed.tunnelled)
    val host = failed.hop?.hostname ?: spec.hostname
    val port = failed.hop?.port ?: spec.port
    val negotiation = e.negotiationFailure()
    val cause = negotiation ?: e
    val causeMessage = if (negotiation != null) negotiation.message?.substringBefore(':') else e.message
    val blocked = localNetworkBlocked && mayBeLocalNetworkBlock(e, spec, progress)
    return ConnectFailureInfo(
        kind,
        failureHeading(kind, host, port, jumpHost = failed.hop != null, via = failed.via),
        if (blocked) LOCAL_NETWORK_BLOCKED else failureBody(kind, e, failed.tunnelled, describeConnectFailure(e, spec, progress)),
        listOfNotNull(cause.javaClass.name, causeMessage).joinToString(": "),
        failed.hop?.hostId,
        blocked,
    )
}
