package io.github.lordofpolls.shellwave.ssh

import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.credentialLabel

/**
 * Parsed once so the PEM does not outlive this call. The certificate is dropped on purpose: the
 * agent matches blobs by exact bytes and refuses `*-cert-v01@openssh.com`, so a certificate-form
 * public key would be advertised and then never signable.
 */
internal fun agentKeyFrom(auth: AuthMethod, label: String): AgentKey {
    val provider = when (auth) {
        is AuthMethod.PrivateKey -> keyProviderFor(auth.copy(certificate = null))
        is AuthMethod.HardwareKey -> keyProviderFor(auth)
        is AuthMethod.Password, is AuthMethod.KeyboardInteractive ->
            error("Only key credentials can be offered to an agent")
    }
    return AgentKey(provider.private, provider.public, label, auth.signApprovalOrNull())
}

/** Needs the Activity, since unsealing may prompt; this is why keys cannot be resolved inside [SshConnection]. */
internal suspend fun resolveAgentKeys(
    keys: List<CredentialEntity>,
    credentialVault: CredentialVault,
    activity: FragmentActivity,
): List<AgentKey> =
    keys.map { agentKeyFrom(credentialVault.resolve(it.id, activity), credentialLabel(it)) }
