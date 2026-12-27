package io.github.lordofpolls.shellwave.ssh

import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.crypto.MissingSecretException
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import java.io.Closeable
import java.io.IOException

/** In dial order, farthest from the target first. A bastion authenticates like any other host. */
data class ProxyHop(
    val hostname: String,
    val port: Int,
    val username: String,
    val authMethod: AuthMethod,
    /** The saved host this was resolved from, so a failure on it can send the user to edit it. */
    val hostId: Long? = null,
    val allowLegacyAlgorithms: Boolean = false,
)

private const val CLOSED_WHILE_CONNECTING = "Connection closed while connecting"

/**
 * Every client and tunnel channel one connection attempt opens, the final client included. Created
 * before dialling so [disconnect], from any thread, also stops an attempt that is still working
 * through its hops.
 */
class ProxyChain {
    private val lock = Any()
    private val open = mutableListOf<Closeable>()
    private val prompting = mutableSetOf<Thread>()
    private var closed = false
    private var connected = false

    internal fun add(resource: Closeable) = synchronized(lock) {
        checkOpen()
        open += resource
    }

    internal fun checkOpen() = synchronized(lock) {
        if (closed) throw IOException(CLOSED_WHILE_CONNECTING)
    }

    internal fun markConnected() = synchronized(lock) {
        checkOpen()
        connected = true
    }

    /**
     * sshj's reader thread sits in the prompt holding the lock that tearing the transport down needs,
     * so [disconnect] has to interrupt it first.
     */
    internal fun <T> prompting(block: () -> T): T {
        val thread = Thread.currentThread()
        synchronized(lock) {
            checkOpen()
            prompting += thread
        }
        try {
            return block()
        } finally {
            synchronized(lock) {
                prompting -= thread
                // An interrupt landing just as the prompt returns would make sshj's reader exit
                // without failing the attempt, so it becomes an exception instead.
                if (closed) {
                    Thread.interrupted()
                    checkOpen()
                }
            }
        }
    }

    internal fun guarded(method: AuthMethod): AuthMethod =
        if (method !is AuthMethod.KeyboardInteractive) {
            method
        } else {
            val inner = method.provider
            AuthMethod.KeyboardInteractive(
                object : ChallengeResponseProvider by inner {
                    override fun getResponse(prompt: String, echo: Boolean): CharArray =
                        prompting { inner.getResponse(prompt, echo) }
                }
            )
        }

    /**
     * Repeatable: a client dialled late, or a thread started late, is still closed by the next call.
     * Reverse order closes the final client, its channel, then the client carrying that. Closing the
     * channel first waits on the jump host and the client's own disconnect message is never sent.
     */
    fun disconnect() {
        val toClose: List<Closeable>
        val connecting: Boolean
        synchronized(lock) {
            closed = true
            prompting.forEach { it.interrupt() }
            toClose = open.toList()
            connecting = !connected
        }
        for (resource in toClose.asReversed()) {
            // disconnect() alone never wakes a thread waiting on key exchange, which would sit out
            // KEX_TIMEOUT_MS with its host key prompt still up.
            if (connecting && resource is SSHClient) {
                runCatching {
                    if (resource.transport.isRunning) {
                        resource.transport.die(TransportException(DisconnectReason.BY_APPLICATION, CLOSED_WHILE_CONNECTING))
                    }
                }
            }
            runCatching { resource.close() }
        }
    }
}

/**
 * sshj's own `SSHClient.connectVia(DirectConnection)` over a hand-rolled relay: each hop opens a
 * `direct-tcpip` channel through the previous hop's authenticated client, and [finalSsh] connects
 * the same way, so a chained connection is indistinguishable from a direct one afterwards.
 *
 * Every client, [finalSsh] included, is registered with [chain] before it is dialled, and [finalSsh]
 * and each hop client must come from [newSshClient] with the same [chain]. On failure everything is
 * torn down, [finalSsh] too, so the caller has nothing left to clean up.
 *
 * One [hostKeyVerifier] covers every hop including the target, so a bastion gets no relaxed policy.
 * A background run passes BackgroundKnownHostsVerifier, which refuses synchronously on an unknown
 * or changed key; this function does not distinguish the two.
 */
internal fun connectChainAndAuthenticate(
    chain: ProxyChain,
    finalSsh: SSHClient,
    hops: List<ProxyHop>,
    targetHost: String,
    targetPort: Int,
    targetUsername: String,
    targetAuthMethod: AuthMethod,
    hostKeyVerifier: HostKeyVerifier,
    signOwner: Any = Any(),
    // Index into [hops], or hops.size for the target. Runs on the calling thread and sshj's
    // transport thread, never under the chain's lock.
    onProgress: (hop: Int, step: ConnectStep) -> Unit = { _, _ -> },
) {
    val targetSign = SignTarget(signOwner, "$targetUsername@$targetHost:$targetPort", chain)
    // Agent forwarding is attached to finalSsh alone, by the caller. Each hop is its own SSHClient
    // with its own key exchange, so a jump host sees neither a forwarded channel nor a signature.
    try {
        var previous: SSHClient? = null
        for ((index, hop) in hops.withIndex()) {
            onProgress(index, ConnectStep.CONNECTING)
            val prev = previous
            // Channel before client in the list, so teardown closes the client first and its
            // disconnect message still has the channel to travel over.
            val channel = prev?.openTunnel(hop.hostname, hop.port)?.also(chain::add)
            val client = newSshClient(chain, hop.allowLegacyAlgorithms)
            chain.add(client)
            val hopSign = SignTarget(signOwner, "jump host ${hop.username}@${hop.hostname}", chain)
            if (channel == null) {
                connectAndAuthenticate(
                    client,
                    hop.hostname,
                    hop.port,
                    hop.username,
                    chain.guarded(hop.authMethod),
                    hostKeyVerifier.reporting(index, onProgress),
                    hopSign,
                    onSigningIn = { onProgress(index, ConnectStep.SIGNING_IN) },
                )
            } else {
                connectViaAndAuthenticate(
                    client,
                    channel,
                    hop.username,
                    chain.guarded(hop.authMethod),
                    hostKeyVerifier.reporting(index, onProgress),
                    hopSign,
                    onSigningIn = { onProgress(index, ConnectStep.SIGNING_IN) },
                )
            }
            previous = client
        }
        onProgress(hops.size, ConnectStep.CONNECTING)
        val finalChannel = previous?.openTunnel(targetHost, targetPort)?.also(chain::add)
        chain.add(finalSsh)
        if (finalChannel == null) {
            connectAndAuthenticate(
                finalSsh,
                targetHost,
                targetPort,
                targetUsername,
                chain.guarded(targetAuthMethod),
                hostKeyVerifier.reporting(hops.size, onProgress),
                targetSign,
                onSigningIn = { onProgress(hops.size, ConnectStep.SIGNING_IN) },
            )
        } else {
            connectViaAndAuthenticate(
                finalSsh,
                finalChannel,
                targetUsername,
                chain.guarded(targetAuthMethod),
                hostKeyVerifier.reporting(hops.size, onProgress),
                targetSign,
                onSigningIn = { onProgress(hops.size, ConnectStep.SIGNING_IN) },
            )
        }
        chain.markConnected()
    } catch (e: Exception) {
        chain.disconnect()
        throw e
    }
}

internal fun promptProviders(authMethod: AuthMethod, hops: List<ProxyHop>, targetLabel: String) =
    (hops.map { it.authMethod to "jump host ${it.username}@${it.hostname}" } + (authMethod to targetLabel))
        .mapNotNull { (method, label) -> (method as? AuthMethod.KeyboardInteractive)?.let { it.provider to label } }

/**
 * A tunnel has no socket to set a timeout on, so the channel's read timeout bounds the ident wait.
 * sshj fixes it when the channel is built, and the transport reader carries on past it afterwards.
 */
internal fun SSHClient.openTunnel(host: String, port: Int, readTimeoutMs: Int = IDENT_TIMEOUT_MS): DirectConnection {
    val config = transport.config
    val previous = config.channelReadTimeoutMs
    config.channelReadTimeoutMs = readTimeoutMs
    try {
        return newDirectConnection(host, port)
    } finally {
        config.channelReadTimeoutMs = previous
    }
}

/** Delegates unchanged: this only reports that the key exchange has reached this hop's host key check. */
private fun HostKeyVerifier.reporting(hop: Int, onProgress: (Int, ConnectStep) -> Unit): HostKeyVerifier {
    val delegate = this
    return object : HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: java.security.PublicKey): Boolean {
            onProgress(hop, ConnectStep.VERIFYING)
            return delegate.verify(hostname, port, key)
        }

        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> {
            onProgress(hop, ConnectStep.VERIFYING)
            return delegate.findExistingAlgorithms(hostname, port)
        }
    }
}

/**
 * Every jump host that has to be dialled before [target], farthest first. Empty means connect
 * directly.
 *
 * A cycle and a dangling jump id both raise [IllegalStateException] with a message written for the
 * user, instead of looping forever or dereferencing a null. The dangling case cannot arise through
 * this app's own delete path - `HostEntity.proxyJumpHostId` is `onDelete = RESTRICT` - but a
 * restored backup or direct database surgery can still produce one.
 */
suspend fun resolveProxyChain(target: HostEntity, hostDao: HostDao): List<HostEntity> {
    val chain = mutableListOf<HostEntity>()
    val visited = mutableSetOf(target.id)
    var current = target
    while (true) {
        val jumpId = current.proxyJumpHostId ?: break
        check(visited.add(jumpId)) {
            "Proxy jump chain for ${target.label ?: target.hostname} has a cycle - it loops back to a host already earlier in the chain."
        }
        val jumpHost =
            hostDao.getById(jumpId)
                ?: error("The proxy jump host configured for ${target.label ?: target.hostname} no longer exists.")
        chain += jumpHost
        current = jumpHost
    }
    return chain.asReversed()
}

private suspend fun CredentialVault.resolveLogin(
    host: HostEntity,
    activity: FragmentActivity?,
    trigger: CredentialVault.TriggerAuth?,
): AuthMethod =
    try {
        resolve(host.credentialId, activity, trigger)
    } catch (e: MissingSecretException) {
        throw MissingSecretException(e.credentialId, e.type, e.label, host.label ?: host.hostname)
    }

/**
 * [resolveProxyChain] with each hop's own credential resolved through the same [CredentialVault]
 * every host uses. [activity] is forwarded unchanged, so a biometric-gated hop fails a background
 * run the same way a biometric-gated target does. Resolving a keyboard-interactive hop succeeds
 * here, since it only returns a provider, because that refusal belongs in
 * [ScriptRunner.runCaptureBackground], which checks the hops and the target together.
 *
 * [trigger] is forwarded unchanged into every hop's [CredentialVault.resolve], exactly like [activity].
 */
suspend fun resolveProxyHops(
    target: HostEntity,
    hostDao: HostDao,
    credentialVault: CredentialVault,
    activity: FragmentActivity?,
    trigger: CredentialVault.TriggerAuth? = null,
): List<ProxyHop> =
    resolveProxyChain(target, hostDao).map { host ->
        ProxyHop(
            host.hostname,
            host.port,
            host.username,
            credentialVault.resolveLogin(host, activity, trigger),
            host.id,
            host.allowLegacyAlgorithms,
        )
    }

suspend fun resolveConnectionSpec(
    host: HostEntity,
    hostDao: HostDao,
    credentialVault: CredentialVault,
    activity: FragmentActivity?,
    trigger: CredentialVault.TriggerAuth? = null,
): ConnectionSpec {
    val authMethod = credentialVault.resolveLogin(host, activity, trigger)
    val hops = resolveProxyHops(host, hostDao, credentialVault, activity, trigger)
    return ConnectionSpec(
        host.hostname,
        host.port,
        host.username,
        authMethod,
        hostId = host.id,
        resilientSession = host.resilientSession,
        proxyHops = hops,
        allowLegacyAlgorithms = host.allowLegacyAlgorithms,
    )
}

/** A reconnect reuses the stored spec, so each hop's switch has to be read again from its own host. */
internal suspend fun ConnectionSpec.withCurrentAlgorithmSettings(hostDao: HostDao): ConnectionSpec {
    // A host deleted under its open session keeps what the session was opened with.
    suspend fun allowed(id: Long?, stored: Boolean) =
        id?.let { hostDao.getById(it) }?.allowLegacyAlgorithms ?: stored
    return copy(
        allowLegacyAlgorithms = allowed(hostId, allowLegacyAlgorithms),
        proxyHops = proxyHops.map { it.copy(allowLegacyAlgorithms = allowed(it.hostId, it.allowLegacyAlgorithms)) },
    )
}
