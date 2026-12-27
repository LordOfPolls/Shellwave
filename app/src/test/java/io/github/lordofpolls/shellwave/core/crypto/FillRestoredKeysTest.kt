package io.github.lordofpolls.shellwave.core.crypto

import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.ssh.GeneratedKeyAlgorithm
import io.github.lordofpolls.shellwave.ssh.generateKeyPair
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FillDao(vararg seeded: CredentialEntity) : CredentialDao {
    val rows = seeded.associateBy { it.id }.toMutableMap()

    override fun observeAll(): Flow<List<CredentialEntity>> = flowOf(rows.values.toList())

    /** The SQL itself is covered by the instrumented CredentialDaoResealTest. */
    override suspend fun fillEmptyKey(
        id: Long,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        passphraseIv: ByteArray?,
        passphraseCiphertext: ByteArray?,
        certificate: String?,
    ): Int {
        val row = rows.getValue(id)
        if (row.secretCiphertext != null) return 0
        rows[id] = row.copy(
            keystoreAlias = keystoreAlias,
            secretIv = secretIv,
            secretCiphertext = secretCiphertext,
            passphraseIv = passphraseIv,
            passphraseCiphertext = passphraseCiphertext,
            certificate = certificate ?: row.certificate,
        )
        return 1
    }

    override suspend fun getById(id: Long): CredentialEntity? = TODO()
    override suspend fun insert(credential: CredentialEntity): Long = TODO()
    override suspend fun update(credential: CredentialEntity) = TODO()
    override suspend fun setCertificate(id: Long, certificate: String?) = TODO()
    override suspend fun setLabel(id: Long, label: String?) = TODO()
    override suspend fun updateSealed(
        id: Long,
        keystoreAlias: String,
        secretIv: ByteArray,
        secretCiphertext: ByteArray,
        passphraseIv: ByteArray?,
        passphraseCiphertext: ByteArray?,
    ) = TODO()
    override suspend fun replaceHardwareKey(id: Long, expectedAlias: String?, alias: String, publicKeyText: String): Int = TODO()
    override suspend fun replaceEmptyKey(id: Long, expectedPublicKeyText: String?, keystoreAlias: String, secretIv: ByteArray, secretCiphertext: ByteArray, publicKeyText: String): Int = TODO()
    override suspend fun setConfirmEachSignature(id: Long, on: Boolean) = TODO()
    override suspend fun delete(credential: CredentialEntity) = TODO()
    override suspend fun deleteUnusedPasswords(before: Long): Unit = TODO()
}

class FillRestoredKeysTest {
    private val line = generateKeyPair(GeneratedKeyAlgorithm.ED25519, "laptop").publicKeyLine
    private val sameKeyOtherComment = line.substringBeforeLast(' ') + " renamed on the server"

    private fun restored(id: Long, createdAt: Long = 0, publicKey: String = line) = CredentialEntity(
        id = id,
        type = "PRIVATE_KEY",
        label = "spare key",
        keystoreAlias = null,
        secretIv = null,
        secretCiphertext = null,
        passphraseIv = null,
        passphraseCiphertext = null,
        publicKeyText = publicKey,
        createdAt = createdAt,
        certificate = "old cert",
        confirmEachSignature = true,
    )

    private val sealed = SealedBox(byteArrayOf(1), byteArrayOf(2))

    private fun fill(dao: FillDao, publicKey: String = line, certificate: String? = null, preferredId: Long? = null) =
        runBlocking { fillRestoredKeys(dao, publicKey, "vault_default", sealed, null, certificate, preferredId) }

    @Test
    fun theSameKeyUnderAnotherCommentFillsTheRowAndKeepsItsSettings() {
        val dao = FillDao(restored(1))

        assertEquals(1L, fill(dao, sameKeyOtherComment))

        val row = dao.rows.getValue(1)
        assertArrayEquals(sealed.ciphertext, row.secretCiphertext)
        assertEquals(
            restored(1).copy(keystoreAlias = "vault_default", secretIv = sealed.iv, secretCiphertext = sealed.ciphertext),
            row,
        )
    }

    @Test
    fun aGivenCertificateReplacesTheRowsOwn() {
        val dao = FillDao(restored(1))

        fill(dao, certificate = "new cert")

        assertEquals("new cert", dao.rows.getValue(1).certificate)
    }

    @Test
    fun aDifferentKeyMatchesNothing() {
        val dao = FillDao(restored(1))

        assertNull(fill(dao, generateKeyPair(GeneratedKeyAlgorithm.ED25519).publicKeyLine))
        assertEquals(restored(1), dao.rows[1])
    }

    @Test
    fun aRowThatAlreadyHasASecretIsLeftAlone() {
        val working = restored(1).copy(keystoreAlias = "vault_default", secretIv = byteArrayOf(8), secretCiphertext = byteArrayOf(9))
        val dao = FillDao(working)

        assertNull(fill(dao))
        assertEquals(working, dao.rows[1])
    }

    @Test
    fun everyMatchIsFilledAndTheHostsOwnOrElseTheNewestIsReturned() {
        fun rows() = FillDao(restored(1, createdAt = 5), restored(2, createdAt = 9), restored(3, createdAt = 5))

        val dao = rows()
        assertEquals(2L, fill(dao, preferredId = 99))
        assertEquals(listOf(true, true, true), dao.rows.values.map { it.secretCiphertext != null })
        assertEquals(3L, fill(rows(), preferredId = 3))
    }

    @Test
    fun aKeyStoredAgainKeepsAskingBeforeItSigns() = runBlocking {
        val other = generateKeyPair(GeneratedKeyAlgorithm.ED25519, "other").publicKeyLine

        assertTrue(alreadyConfirms(FillDao(restored(1)), sameKeyOtherComment))
        assertFalse(alreadyConfirms(FillDao(restored(1)), other))
        assertFalse(alreadyConfirms(FillDao(restored(1).copy(confirmEachSignature = false)), line))
    }
}
