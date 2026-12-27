package io.github.lordofpolls.shellwave.ssh

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.signature.SignatureECDSA
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Security
import java.security.spec.ECGenParameterSpec

@RunWith(AndroidJUnit4::class)
class HardwareKeyTest {
    private val alias = "hw_test_${System.nanoTime()}"
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Before
    fun bouncyCastleFirst() {
        Security.removeProvider("BC")
        Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(), 1)
    }

    @After
    fun cleanUp() {
        store.deleteEntry(alias)
    }

    private fun createKey(alias: String = this.alias) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
        }.generateKeyPair()
    }

    @Test
    fun keyProvider_signsAndVerifies() {
        createKey()
        val provider = keyProviderFor(AuthMethod.HardwareKey(alias, "test"))
        assertEquals(KeyType.ECDSA256, provider.type)
        val message = "payload".toByteArray()

        val signer = KeystoreCapableEcdsaSignature()
        signer.initSign(provider.private)
        signer.update(message)
        val blob = Buffer.PlainBuffer().putString(signer.signatureName).putString(signer.encode(signer.sign())).compactData

        val verifier = SignatureECDSA("SHA256withECDSA", "ecdsa-sha2-nistp256")
        verifier.initVerify(provider.public)
        verifier.update(message)
        assertTrue(verifier.verify(blob))
    }

    @Test
    fun deleteHardwareKey_removesTheEntry() {
        createKey()
        assertNotNull(hardwareKeyLevel(alias))

        deleteHardwareKey(alias)

        assertNull(hardwareKeyLevel(alias))
    }

    @Test
    fun sweep_deletesOnlyUnreferencedSshKeysFromEarlierProcesses() {
        val orphan = "ssh_hw_sweep_${System.nanoTime()}"
        createKey()
        createKey(orphan)
        try {
            val afterCreation = System.currentTimeMillis() + 1_000
            val everyOtherKey = store.aliases().toList().filter { it != orphan }.toSet()

            sweepOrphanedHardwareKeys(everyOtherKey, processStartMillis = 0)
            assertNotNull(store.getEntry(orphan, null))

            sweepOrphanedHardwareKeys(everyOtherKey + orphan, afterCreation)
            assertNotNull(store.getEntry(orphan, null))

            sweepOrphanedHardwareKeys(everyOtherKey, afterCreation)
            assertNull(store.getEntry(orphan, null))
            assertNotNull(store.getEntry(alias, null))
        } finally {
            store.deleteEntry(orphan)
        }
    }

    @Test
    fun missingAlias_namesTheKey() {
        val thrown = assertThrows(IllegalStateException::class.java) {
            keyProviderFor(AuthMethod.HardwareKey("ssh_hw_gone", "laptop key"))
        }
        assertTrue(thrown.message, thrown.message!!.contains("\"laptop key\""))
        assertTrue(thrown.message, thrown.message!!.contains("Replace it on the Keys screen"))
    }

    @Test
    fun generate_isCreatedInHardwareOrRefusedWithoutLeavingAnEntry() {
        when (val result = generateHardwareKey("test")) {
            is HardwareKeyResult.Created -> {
                try {
                    assertTrue(result.publicKeyLine.startsWith("ecdsa-sha2-nistp256 "))
                    assertTrue(result.level != HardwareKeyLevel.SOFTWARE)
                    assertEquals(result.level, hardwareKeyLevel(result.alias))
                } finally {
                    deleteHardwareKey(result.alias)
                }
            }
            HardwareKeyResult.NotInHardware ->
                assertTrue(store.aliases().toList().none { it.startsWith("ssh_hw_") })
        }
    }
}
