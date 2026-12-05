package io.github.lordofpolls.shellwave.feature.keys

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import io.github.lordofpolls.shellwave.core.crypto.CredentialType
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.HardwareKeyLevel
import io.github.lordofpolls.shellwave.ssh.hardwareKeyLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Keystore IPC, so read off the main thread; an alias is absent until read, and maps to `null` when
 * the entry is missing or the Keystore threw.
 */
@Composable
internal fun rememberHardwareLevels(keys: List<CredentialEntity>): Map<String, HardwareKeyLevel?> {
    val aliases = keys.filter { it.type == CredentialType.HARDWARE_KEY.name }.mapNotNull { it.keystoreAlias }
    return produceState(emptyMap(), aliases) {
        value = withContext(Dispatchers.IO) {
            aliases.associateWith { runCatching { hardwareKeyLevel(it) }.getOrNull() }
        }
    }.value
}

/**
 * Algorithm, plus a flag for a certificate. Where [forwarded], the flag says the certificate is not
 * sent: the agent offers only the plain key, so claiming CA reach there would mislead.
 */
internal fun keyDescription(
    key: CredentialEntity,
    forwarded: Boolean = false,
    hardwareLevels: Map<String, HardwareKeyLevel?> = emptyMap(),
): String =
    listOfNotNull(
        if (key.type == CredentialType.HARDWARE_KEY.name) {
            val alias = key.keystoreAlias
            when {
                alias == null -> "ECDSA · Missing"
                alias !in hardwareLevels -> "ECDSA"
                else -> "ECDSA · ${hardwareLevels[alias]?.label ?: "Missing"}"
            }
        } else {
            key.publicKeyText?.substringBefore(' ')
        },
        (if (forwarded) "Certificate not forwarded" else "Certificate").takeIf { key.certificate != null },
        "Asks on every signature".takeIf { key.confirmEachSignature },
    ).joinToString(" · ")
