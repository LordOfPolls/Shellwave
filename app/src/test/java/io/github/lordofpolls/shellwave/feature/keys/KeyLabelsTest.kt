package io.github.lordofpolls.shellwave.feature.keys

import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.HardwareKeyLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyLabelsTest {
    private fun hardwareKey(alias: String?) = CredentialEntity(
        type = "HARDWARE_KEY",
        label = "phone",
        keystoreAlias = alias,
        secretIv = null,
        secretCiphertext = null,
        passphraseIv = null,
        passphraseCiphertext = null,
        publicKeyText = "ecdsa-sha2-nistp256 AAAA phone",
        createdAt = 0,
    )

    @Test
    fun hardwareKeyShowsItsSecurityLevel() {
        assertEquals("ECDSA · StrongBox", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to HardwareKeyLevel.STRONGBOX)))
        assertEquals("ECDSA · Secure hardware", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to HardwareKeyLevel.SECURE_HARDWARE)))
    }

    @Test
    fun hardwareKeyWithoutAnAliasIsMissing() {
        assertEquals("ECDSA · Missing", keyDescription(hardwareKey(null)))
    }

    @Test
    fun hardwareKeyWithAnUnreadableEntryIsMissing() {
        assertEquals("ECDSA · Missing", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to null)))
    }

    @Test
    fun hardwareKeyNotYetReadShowsOnlyTheAlgorithm() {
        assertEquals("ECDSA", keyDescription(hardwareKey("a")))
    }
}
