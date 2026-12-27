package io.github.lordofpolls.shellwave.ssh

import io.github.lordofpolls.shellwave.core.crypto.CredentialType
import io.github.lordofpolls.shellwave.core.crypto.MissingSecretException
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import java.io.Serializable
import kotlin.coroutines.cancellation.CancellationException

/** What a foreground connect says about a login that isn't there. [editHostId] null means "Open Keys". */
internal data class MissingSecretPrompt(
    val title: String,
    val body: String,
    val credentialId: Long,
    val editHostId: Long?,
) : Serializable {
    val action: String get() = if (editHostId != null) "Edit host" else "Open Keys"
}

/** [host] is the one whose login is missing, which may be a jump host. */
internal fun missingSecretPrompt(missing: MissingSecretException, host: HostEntity): MissingSecretPrompt {
    val (title, body) = when (missing.type) {
        CredentialType.PRIVATE_KEY -> "Key needed" to
            "The private key \"${missing.label}\" isn't on this phone. Import it, or replace it with a new one."
        CredentialType.HARDWARE_KEY -> "Key lost" to lostHardwareKeyMessage(missing.label)
        else -> "Password needed" to
            "The password for ${host.label ?: host.hostname} wasn't in the config you imported. Enter it to connect."
    }
    return MissingSecretPrompt(
        title,
        body,
        missing.credentialId,
        host.id.takeIf { missing.type == CredentialType.PASSWORD },
    )
}

/** In the order [resolveConnectionSpec] resolves: the target, then its jump hosts from the farthest. */
internal suspend fun hostUsingCredential(target: HostEntity, hostDao: HostDao, credentialId: Long): HostEntity =
    if (target.credentialId == credentialId) {
        target
    } else {
        // Runs while reporting a failure, so a chain that can't be walked must not raise another.
        try {
            resolveProxyChain(target, hostDao).firstOrNull { it.credentialId == credentialId } ?: target
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            target
        }
    }
