package io.github.lordofpolls.shellwave.feature.keys

import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.HardwareKeyLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun eachKindOfEmptyLoginSaysWhatItNeeds() {
        val empty = hardwareKey(null)
        assertEquals("Needs password", loginNeed(empty.copy(type = "PASSWORD"), null))
        assertEquals("Needs key", loginNeed(empty.copy(type = "PRIVATE_KEY"), null))
        assertEquals("Key lost", loginNeed(empty, null))
        assertNull(loginNeed(empty.copy(type = "KEYBOARD_INTERACTIVE"), null))
        assertNull(loginNeed(hardwareKey("a"), null))
        assertNull(loginNeed(hardwareKey("a"), Result.failure(IllegalStateException())))
    }

    @Test
    fun anImportedKeyWithoutItsPrivateHalfIsMissing() {
        assertEquals("ecdsa-sha2-nistp256 · Missing", keyDescription(hardwareKey(null).copy(type = "PRIVATE_KEY")))
    }

    @Test
    fun hardwareKeyShowsItsSecurityLevel() {
        assertEquals("ECDSA · StrongBox", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to Result.success(HardwareKeyLevel.STRONGBOX))))
        assertEquals("ECDSA · Secure hardware", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to Result.success(HardwareKeyLevel.SECURE_HARDWARE))))
    }

    @Test
    fun hardwareKeyWithoutAnAliasIsMissing() {
        assertEquals("ECDSA · Missing", keyDescription(hardwareKey(null)))
    }

    @Test
    fun hardwareKeyWithAnUnreadableEntryIsMissing() {
        assertEquals("ECDSA · Missing", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to Result.success(null))))
    }

    @Test
    fun aKeystoreThatCannotBeReadDoesNotCountAsMissing() {
        assertEquals("ECDSA", keyDescription(hardwareKey("a"), hardwareLevels = mapOf("a" to Result.failure(IllegalStateException()))))
    }

    @Test
    fun hardwareKeyNotYetReadShowsOnlyTheAlgorithm() {
        assertEquals("ECDSA", keyDescription(hardwareKey("a")))
    }
}
