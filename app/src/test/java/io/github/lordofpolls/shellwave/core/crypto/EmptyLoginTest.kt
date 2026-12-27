package io.github.lordofpolls.shellwave.core.crypto

import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.GeneratedKeyAlgorithm
import io.github.lordofpolls.shellwave.ssh.HardwareKeyLevel
import io.github.lordofpolls.shellwave.ssh.KeyboardInteractiveGate
import io.github.lordofpolls.shellwave.ssh.SignatureGate
import io.github.lordofpolls.shellwave.ssh.generateKeyPair
import io.github.lordofpolls.shellwave.ssh.replacementAlgorithm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class EmptyLoginTest {
    private fun row(type: CredentialType, alias: String? = null, sealed: Boolean = false, publicKey: String? = null) =
        CredentialEntity(
            id = 1,
            type = type.name,
            label = "password box",
            keystoreAlias = alias,
            secretIv = byteArrayOf(1).takeIf { sealed },
            secretCiphertext = byteArrayOf(2).takeIf { sealed },
            passphraseIv = null,
            passphraseCiphertext = null,
            publicKeyText = publicKey,
            createdAt = 0,
        )

    @Test
    fun passwordsAndKeysAreEmptyWithoutASealedSecret() {
        for (type in listOf(CredentialType.PASSWORD, CredentialType.PRIVATE_KEY)) {
            assertTrue(row(type).isEmptyLogin())
            assertFalse(row(type, alias = "vault_default", sealed = true).isEmptyLogin())
        }
        assertFalse(row(CredentialType.KEYBOARD_INTERACTIVE).isEmptyLogin())
    }

    @Test
    fun aHardwareKeyIsOnlyEmptyWhenKnownToBeGone() {
        val key = row(CredentialType.HARDWARE_KEY, alias = "a")
        assertTrue(row(CredentialType.HARDWARE_KEY).isEmptyLogin())
        assertTrue(key.isEmptyLogin(Result.success(null)))
        assertFalse(key.isEmptyLogin(Result.success(HardwareKeyLevel.STRONGBOX)))
        assertFalse(key.isEmptyLogin(Result.failure(IllegalStateException())))
        assertFalse(key.isEmptyLogin(null))
    }

    @Test
    fun anotherKeyStoresNothing() {
        val stored = row(CredentialType.PRIVATE_KEY, publicKey = generateKeyPair(GeneratedKeyAlgorithm.ED25519).publicKeyLine)
        // Any call past getById is a write, or leads to one.
        val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CredentialDao::class.java)) { _, method, _ ->
            if (method.name == "getById") stored else error("called ${method.name}")
        } as CredentialDao
        val vault = CredentialVault(VaultCrypto(), dao, BiometricGate(), KeyboardInteractiveGate(), SignatureGate())
        val other = generateKeyPair(GeneratedKeyAlgorithm.ED25519)

        val thrown = assertThrows(DifferentKeyException::class.java) {
            runBlocking { vault.restorePrivateKey(1, other.privateKeyPem, null, other.publicKeyLine, false, null) }
        }

        assertEquals("That's a different key. Its fingerprint doesn't match \"password box\".", thrown.message)
    }

    @Test
    fun aReplacementIsTheSameKindOfKey() {
        for (algorithm in GeneratedKeyAlgorithm.entries) {
            assertEquals(algorithm, replacementAlgorithm(generateKeyPair(algorithm).publicKeyLine))
        }
        assertEquals(GeneratedKeyAlgorithm.ECDSA_P256, replacementAlgorithm("ecdsa-sha2-nistp521 AAAA"))
        assertNull(replacementAlgorithm("ssh-dss AAAA"))
        assertNull(replacementAlgorithm("sk-ssh-ed25519@openssh.com AAAA"))
        assertNull(replacementAlgorithm(null))
    }
}
