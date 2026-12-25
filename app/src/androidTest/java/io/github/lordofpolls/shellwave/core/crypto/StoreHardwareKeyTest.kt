package io.github.lordofpolls.shellwave.core.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.KeyboardInteractiveGate
import io.github.lordofpolls.shellwave.ssh.SignatureGate
import io.github.lordofpolls.shellwave.ssh.hardwareKeyLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

private class ThrowingInsertDao : CredentialDao {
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

@RunWith(AndroidJUnit4::class)
class StoreHardwareKeyTest {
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
