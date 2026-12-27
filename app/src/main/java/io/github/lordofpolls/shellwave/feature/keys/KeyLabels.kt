package io.github.lordofpolls.shellwave.feature.keys

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import io.github.lordofpolls.shellwave.core.crypto.CredentialType
import io.github.lordofpolls.shellwave.core.crypto.isEmptyLogin
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.HardwareKeyLevel
import io.github.lordofpolls.shellwave.ssh.hardwareKeyLevel
import io.github.lordofpolls.shellwave.ssh.isHardwareKeyMissing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keystore IPC, so read off the main thread; an alias is absent until read. See [isHardwareKeyMissing]. */
@Composable
internal fun rememberHardwareLevels(keys: List<CredentialEntity>): Map<String, Result<HardwareKeyLevel?>> {
    val aliases = keys.filter { it.type == CredentialType.HARDWARE_KEY.name }.mapNotNull { it.keystoreAlias }
    return produceState(emptyMap(), aliases) {
        value = withContext(Dispatchers.IO) {
            aliases.associateWith { runCatching { hardwareKeyLevel(it) } }
        }
    }.value
}

/** What a host card says about its own login, or null if it has what it needs as far as is known. */
internal fun loginNeed(key: CredentialEntity, hardwareRead: Result<HardwareKeyLevel?>?): String? =
    when {
        !key.isEmptyLogin(hardwareRead) -> null
        key.type == CredentialType.PASSWORD.name -> "Needs password"
        key.type == CredentialType.PRIVATE_KEY.name -> "Needs key"
        else -> "Key lost"
    }

/**
 * Algorithm, plus a flag for a certificate. Where [forwarded], the flag says the certificate is not
 * sent: the agent offers only the plain key, so claiming CA reach there would mislead.
 */
internal fun keyDescription(
    key: CredentialEntity,
    forwarded: Boolean = false,
    hardwareLevels: Map<String, Result<HardwareKeyLevel?>> = emptyMap(),
): String =
    listOfNotNull(
        if (key.type == CredentialType.HARDWARE_KEY.name) {
            val alias = key.keystoreAlias
            val read = alias?.let(hardwareLevels::get)
            if (isHardwareKeyMissing(alias, read)) {
                "ECDSA · Missing"
            } else {
                listOfNotNull("ECDSA", read?.getOrNull()?.label).joinToString(" · ")
            }
        } else {
            listOfNotNull(key.publicKeyText?.substringBefore(' '), "Missing".takeIf { key.isEmptyLogin() })
                .joinToString(" · ")
                .ifEmpty { null }
        },
        (if (forwarded) "Certificate not forwarded" else "Certificate").takeIf { key.certificate != null },
        "Asks on every signature".takeIf { key.confirmEachSignature },
    ).joinToString(" · ")
