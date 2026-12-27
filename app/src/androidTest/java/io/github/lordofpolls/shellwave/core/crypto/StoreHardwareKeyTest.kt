package io.github.lordofpolls.shellwave.core.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.KeyboardInteractiveGate
import io.github.lordofpolls.shellwave.ssh.SignatureGate
import io.github.lordofpolls.shellwave.ssh.deleteHardwareKey
import io.github.lordofpolls.shellwave.ssh.hardwareKeyLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

private class ThrowingInsertDao : CredentialDao {
    override suspend fun fillEmptyKey(
        id: Long,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        passphraseIv: ByteArray?,
        passphraseCiphertext: ByteArray?,
        certificate: String?,
    ): Int = TODO()
    override suspend fun replaceHardwareKey(id: Long, expectedAlias: String?, alias: String, publicKeyText: String): Int = TODO()
    override suspend fun replaceEmptyKey(id: Long, expectedPublicKeyText: String?, keystoreAlias: String, secretIv: ByteArray, secretCiphertext: ByteArray, publicKeyText: String): Int = TODO()
    override suspend fun getById(id: Long): CredentialEntity? = null
    override fun observeAll(): Flow<List<CredentialEntity>> = emptyFlow()
    override suspend fun insert(credential: CredentialEntity): Long = throw IllegalStateException("insert failed")
    override suspend fun update(credential: CredentialEntity) = Unit
    override suspend fun setCertificate(id: Long, certificate: String?) = Unit
    override suspend fun setLabel(id: Long, label: String?) = Unit
    override suspend fun updateSealed(
        id: Long,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        passphraseIv: ByteArray?,
        passphraseCiphertext: ByteArray?,
    ) = Unit
    override suspend fun setConfirmEachSignature(id: Long, on: Boolean) = Unit
    override suspend fun deleteUnusedPasswords(before: Long): Unit = TODO()
    override suspend fun delete(credential: CredentialEntity) = Unit
}

private class OneRowDao(private val row: CredentialEntity, private val write: () -> Int) : CredentialDao by ThrowingInsertDao() {
    var writes = 0
    override suspend fun getById(id: Long): CredentialEntity = row
    override suspend fun replaceHardwareKey(id: Long, expectedAlias: String?, alias: String, publicKeyText: String): Int {
        writes++
        return write()
    }
}

private fun generateAlias(): String {
    val alias = "ssh_hw_test_${System.nanoTime()}"
    KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
        initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
    }.generateKeyPair()
    return alias
}

private fun row(type: String, alias: String?) = CredentialEntity(
    id = 1,
    type = type,
    label = "k",
    keystoreAlias = alias,
    secretIv = null,
    secretCiphertext = null,
    passphraseIv = null,
    passphraseCiphertext = null,
    publicKeyText = "old",
    createdAt = 0,
)

private fun vaultOver(dao: CredentialDao) =
    CredentialVault(VaultCrypto(), dao, BiometricGate(), KeyboardInteractiveGate(), SignatureGate())

@RunWith(AndroidJUnit4::class)
class StoreHardwareKeyTest {
    @Test
    fun replaceHardwareKey_keepsTheNewAliasWhenTheRowIsWritten() = runBlocking {
        val dao = OneRowDao(row("HARDWARE_KEY", null)) { 1 }
        val alias = generateAlias()

        assertTrue(vaultOver(dao).replaceHardwareKey(1, alias, "new"))

        assertNotNull(hardwareKeyLevel(alias))
        deleteHardwareKey(alias)
    }

    @Test
    fun replaceHardwareKey_leavesAKeyThatIsStillThere() = runBlocking {
        val present = generateAlias()
        val dao = OneRowDao(row("HARDWARE_KEY", present)) { 1 }
        val alias = generateAlias()

        assertFalse(vaultOver(dao).replaceHardwareKey(1, alias, "new"))

        assertEquals(0, dao.writes)
        assertNull(hardwareKeyLevel(alias))
        assertNotNull(hardwareKeyLevel(present))
        deleteHardwareKey(present)
    }

    @Test
    fun replaceHardwareKey_leavesARowOfAnotherType() = runBlocking {
        val dao = OneRowDao(row("PRIVATE_KEY", null)) { 1 }
        val alias = generateAlias()

        assertFalse(vaultOver(dao).replaceHardwareKey(1, alias, "new"))

        assertEquals(0, dao.writes)
        assertNull(hardwareKeyLevel(alias))
    }

    @Test
    fun replaceHardwareKey_deletesTheNewAliasWhenNothingIsWritten() = runBlocking {
        val alias = generateAlias()
        assertFalse(vaultOver(OneRowDao(row("HARDWARE_KEY", null)) { 0 }).replaceHardwareKey(1, alias, "new"))
        assertNull(hardwareKeyLevel(alias))

        val failing = generateAlias()
        val vault = vaultOver(OneRowDao(row("HARDWARE_KEY", null)) { throw IllegalStateException("write failed") })
        assertThrows(IllegalStateException::class.java) { runBlocking { vault.replaceHardwareKey(1, failing, "new") } }
        assertNull(hardwareKeyLevel(failing))
    }

    @Test
    fun storeHardwareKey_deletesTheAliasWhenTheInsertThrows() {
        val alias = "ssh_hw_test_${System.nanoTime()}"
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
        }.generateKeyPair()
        assertNotNull(hardwareKeyLevel(alias))
        val vault = CredentialVault(VaultCrypto(), ThrowingInsertDao(), BiometricGate(), KeyboardInteractiveGate(), SignatureGate())

        assertThrows(IllegalStateException::class.java) {
            runBlocking { vault.storeHardwareKey(alias, "ecdsa-sha2-nistp256 AAAA k", "k") }
        }

        assertNull(hardwareKeyLevel(alias))
    }
}
