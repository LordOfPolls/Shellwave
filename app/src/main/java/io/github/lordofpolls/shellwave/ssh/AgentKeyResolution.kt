package io.github.lordofpolls.shellwave.ssh

import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.credentialLabel

/**
 * Parsed once so the PEM does not outlive this call. The certificate is dropped on purpose: the
 * agent matches blobs by exact bytes and refuses `*-cert-v01@openssh.com`, so a certificate-form
 * public key would be advertised and then never signable.
 */
internal fun agentKeyFrom(auth: AuthMethod, label: String, credentialId: Long? = null): AgentKey {
    val provider = when (auth) {
        is AuthMethod.PrivateKey -> keyProviderFor(auth.copy(certificate = null))
        is AuthMethod.HardwareKey -> keyProviderFor(auth)
        is AuthMethod.Password, is AuthMethod.KeyboardInteractive ->
            error("Only key credentials can be offered to an agent")
    }
    return AgentKey(provider.private, provider.public, label, auth.signApprovalOrNull(), credentialId)
}

/** Needs the Activity, since unsealing may prompt; this is why keys cannot be resolved inside [SshConnection]. */
internal suspend fun resolveAgentKeys(
    keys: List<CredentialEntity>,
    credentialVault: CredentialVault,
    activity: FragmentActivity,
): List<AgentKey> =
    keys.map { agentKeyFrom(credentialVault.resolve(it.id, activity), credentialLabel(it), it.id) }

/** Where a connection ends up: the target and every jump host on the way, not how it signs in. */
internal fun sameDestination(a: ConnectionSpec, b: ConnectionSpec): Boolean =
    a.route() == b.route()

internal fun ConnectionSpec.dials(host: HostEntity): Boolean =
    hostname == host.hostname && port == host.port && username == host.username

private fun ConnectionSpec.route() =
    proxyHops.map { Triple(it.hostname, it.port, it.username) } + Triple(hostname, port, username)

/** Only keys already consented to, and only while [stillAllowed] says the host's current settings still offer them. */
internal fun retainedAgentKeys(consented: List<AgentKey>, stillAllowed: Set<Long>): List<AgentKey> =
    consented.filter { key -> key.credentialId?.let { it in stillAllowed } == true }
