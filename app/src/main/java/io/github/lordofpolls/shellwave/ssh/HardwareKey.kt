package io.github.lordofpolls.shellwave.ssh

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val HARDWARE_ALIAS_PREFIX = "ssh_hw_"

internal enum class HardwareKeyLevel(val label: String) {
    STRONGBOX("StrongBox"),
    SECURE_HARDWARE("Secure hardware"),
    SOFTWARE("Software"),
}

internal sealed interface HardwareKeyResult {
    data class Created(val alias: String, val publicKeyLine: String, val level: HardwareKeyLevel) : HardwareKeyResult
    data object NotInHardware : HardwareKeyResult
}

private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

private fun generate(alias: String, strongBox: Boolean): PublicKey {
    val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
    generator.initialize(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setIsStrongBoxBacked(strongBox)
            .build(),
    )
    return generator.generateKeyPair().public
}

internal fun generateHardwareKey(label: String?): HardwareKeyResult {
    val alias = "$HARDWARE_ALIAS_PREFIX${UUID.randomUUID()}"
    val publicKey = try {
        generate(alias, strongBox = true)
    } catch (_: StrongBoxUnavailableException) {
        generate(alias, strongBox = false)
    }
    try {
        val level = hardwareKeyLevel(alias)
        if (level == null || level == HardwareKeyLevel.SOFTWARE) {
            deleteHardwareKey(alias)
            return HardwareKeyResult.NotInHardware
        }
        return HardwareKeyResult.Created(alias, opensshPublicKeyLine(publicKey, publicKeyComment(label)), level)
    } catch (e: Exception) {
        runCatching { deleteHardwareKey(alias) }
        throw e
    }
}

internal fun deleteHardwareKey(alias: String) {
    keyStore().deleteEntry(alias)
}

/**
 * Only aliases created before this process started are candidates: a key generated now exists in
 * Keystore a moment before its row is inserted, and must not be swept in that gap.
 */
internal fun orphanedHardwareAliases(
    createdAtByAlias: Map<String, Long?>,
    referencedAliases: Set<String>,
    processStartMillis: Long,
): List<String> = createdAtByAlias.filter { (alias, createdAt) ->
    alias.startsWith(HARDWARE_ALIAS_PREFIX) && alias !in referencedAliases &&
        createdAt != null && createdAt < processStartMillis
}.keys.toList()

internal fun sweepOrphanedHardwareKeys(referencedAliases: Set<String>, processStartMillis: Long) {
    val store = keyStore()
    val createdAtByAlias = store.aliases().toList().associateWith { store.getCreationDate(it)?.time }
    orphanedHardwareAliases(createdAtByAlias, referencedAliases, processStartMillis).forEach {
        runCatching { store.deleteEntry(it) }
    }
}

internal fun hardwareKeyLevel(alias: String): HardwareKeyLevel? {
    val key = keyStore().getKey(alias, null) as? PrivateKey ?: return null
    val info = KeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java)
    return when (info.securityLevel) {
        KeyProperties.SECURITY_LEVEL_STRONGBOX -> HardwareKeyLevel.STRONGBOX
        KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE ->
            HardwareKeyLevel.SECURE_HARDWARE
        else -> HardwareKeyLevel.SOFTWARE
    }
}

/** [read] is [hardwareKeyLevel]'s outcome: a null success means no such entry, a failure means the Keystore couldn't say. */
internal fun isHardwareKeyMissing(alias: String?, read: Result<HardwareKeyLevel?>?): Boolean =
    alias == null || (read != null && read.isSuccess && read.getOrNull() == null)

internal fun lostHardwareKeyMessage(label: String): String =
    "The hardware key \"$label\" was lost when Shellwave was removed or moved to another phone. Replace it on the Keys screen."

internal fun unusableHardwareKeyMessage(label: String, alias: String, read: Result<HardwareKeyLevel?>): String =
    if (isHardwareKeyMissing(alias, read)) {
        lostHardwareKeyMessage(label)
    } else {
        "Android's key storage couldn't be read, so the hardware key \"$label\" can't be used right now. Try again in a moment."
    }

internal fun keyProviderFor(authMethod: AuthMethod.HardwareKey): KeyProvider {
    val entry = keyStore().getEntry(authMethod.alias, null) as? KeyStore.PrivateKeyEntry
        // getEntry is also null when the Keystore merely failed; hardwareKeyLevel throws then.
        ?: error(unusableHardwareKeyMessage(authMethod.label, authMethod.alias, runCatching { hardwareKeyLevel(authMethod.alias) }))
    val publicKey = entry.certificate.publicKey
    return object : KeyProvider {
        override fun getPrivate(): PrivateKey = entry.privateKey
        override fun getPublic(): PublicKey = publicKey
        override fun getType(): KeyType = KeyType.ECDSA256
    }
}
