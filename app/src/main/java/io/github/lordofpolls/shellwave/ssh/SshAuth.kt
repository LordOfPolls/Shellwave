package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.password.PasswordUtils

/**
 * `sshj`'s own keepalive (`keepalive@openssh.com` global requests). 5 missed replies (sshj's own
 * default) x this interval is how long a silently-dead TCP connection takes to surface as an
 * [java.io.IOException] - see `SshConnection`'s class doc for where that matters for an interactive
 * shell. A headless [ScriptRunner] capture run is short-lived enough that this mostly never fires,
 * but it costs nothing to set the same way.
 */
internal const val KEEPALIVE_INTERVAL_SECONDS = 15

// sshj's 30s default bounds the KEX wait the host key dialog blocks inside. Comparing a
// fingerprint against the server and typing OVERRIDE on a phone keyboard takes longer than that.
// Only affects a server that completes TCP but never finishes KEX; socket connect is separate.
private const val KEX_TIMEOUT_MS = 180_000

// TCP connect only. Without it a black-holed host holds the session in CONNECTING for the OS's SYN
// retry limit, which is minutes.
internal const val CONNECT_TIMEOUT_MS = 15_000

// Bounds the wait for the server's ident line, which otherwise never ends on a silent server. Stays
// set afterwards: the transport reader carries on past a read timeout, so KEX_TIMEOUT_MS is unaffected.
internal const val IDENT_TIMEOUT_MS = 30_000

/**
 * Connect and authenticate one [SSHClient] - the half of "open an SSH connection" that has nothing
 * to do with what happens afterwards (a PTY + shell for SshConnection, a headless `exec` for
 * [ScriptRunner]'s capture mode). Both callers share every line of connect-and-auth logic,
 * including host key verification and every [AuthMethod] branch; only what runs after this differs.
 *
 * Callers run this on [kotlinx.coroutines.Dispatchers.IO] themselves (sshj's `connect`/`auth*`
 * calls block); this function does no dispatching of its own.
 *
 * [hostKeyVerifier] is mandatory, same as `SshConnection.connect`: there is no accept-all fallback
 * anywhere in this codebase.
 */
internal fun connectAndAuthenticate(
    ssh: SSHClient,
    host: String,
    port: Int,
    username: String,
    authMethod: AuthMethod,
    hostKeyVerifier: HostKeyVerifier,
    signTarget: SignTarget,
    identTimeoutMs: Int = IDENT_TIMEOUT_MS,
    onSigningIn: () -> Unit = {},
) {
    ssh.addHostKeyVerifier(hostKeyVerifier)
    // Must be set before connect(); sshj starts the keepalive thread right after KEX, inside
    // connect() itself, only if the interval is already non-zero at that point.
    ssh.connection.keepAlive.keepAliveInterval = KEEPALIVE_INTERVAL_SECONDS
    ssh.transport.timeoutMs = KEX_TIMEOUT_MS
    ssh.connectTimeout = CONNECT_TIMEOUT_MS
    ssh.timeout = identTimeoutMs
    ssh.connect(host, port)
    onSigningIn()
    authenticate(ssh, username, authMethod, signTarget)
}

/**
 * [connectAndAuthenticate]'s twin for a hop reached through an already-open ProxyJump tunnel.
 * [hostKeyVerifier] applies the same policy as a direct connection, never relaxed for a hop, and
 * the [AuthMethod] branches are shared via [authenticate] so the two paths cannot drift.
 */
internal fun connectViaAndAuthenticate(
    ssh: SSHClient,
    directConnection: DirectConnection,
    username: String,
    authMethod: AuthMethod,
    hostKeyVerifier: HostKeyVerifier,
    signTarget: SignTarget,
    onSigningIn: () -> Unit = {},
) {
    ssh.addHostKeyVerifier(hostKeyVerifier)
    ssh.connection.keepAlive.keepAliveInterval = KEEPALIVE_INTERVAL_SECONDS
    ssh.transport.timeoutMs = KEX_TIMEOUT_MS
    ssh.connectVia(directConnection)
    onSigningIn()
    authenticate(ssh, username, authMethod, signTarget)
}

/** Shared by [connectAndAuthenticate] and [connectViaAndAuthenticate] so the two cannot drift. */
private fun authenticate(ssh: SSHClient, username: String, authMethod: AuthMethod, signTarget: SignTarget) {
    when (authMethod) {
        is AuthMethod.Password -> ssh.authPassword(username, authMethod.password)
        // Gated here and not in keyProviderFor: agentKeyFrom reads the private key eagerly at resolve time.
        is AuthMethod.PrivateKey ->
            ssh.authPublickey(username, keyProviderFor(authMethod).gatedBy(authMethod.signApproval, signTarget))
        is AuthMethod.HardwareKey ->
            ssh.authPublickey(username, keyProviderFor(authMethod).gatedBy(authMethod.signApproval, signTarget))
        // TODO: this path is broken. sshj throws NullPointerException inside `UserAuthImpl.handle`
        // and reports it as "Exhausted available authentication methods". Reproduces identically on
        // an unoptimized debug build, so it is not R8. Not yet root-caused past that.
        is AuthMethod.KeyboardInteractive -> ssh.auth(
            username,
            AuthKeyboardInteractive(authMethod.provider)
        )
    }
}

/** The seam [authenticate]'s `PrivateKey` branch uses - a certificate goes through [loadKeysWithCertificate], otherwise the bare key. */
internal fun keyProviderFor(authMethod: AuthMethod.PrivateKey): KeyProvider {
    val certificate = authMethod.certificate
    if (certificate != null) {
        return loadKeysWithCertificate(authMethod.privateKeyPem, certificate, authMethod.passphrase)
    }
    val passwordFinder = authMethod.passphrase?.let { PasswordUtils.createOneOff(it.toCharArray()) }
    return SSHClient().loadKeys(authMethod.privateKeyPem, null, passwordFinder)
}
