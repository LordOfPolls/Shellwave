package io.github.lordofpolls.shellwave.core.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CredentialDaoResealTest {
    private lateinit var db: ShellwaveDatabase

    @Before
    fun createDb() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, ShellwaveDatabase::class.java).build()
    }

    @After
    fun closeDb() {
        db.close()
    }

    @Test
    fun aHardwareKeyIsOnlyReplacedWhileItStillNamesTheExpectedAlias() = runBlocking {
        val dao = db.credentialDao()
        val id = dao.insert(
            CredentialEntity(
                type = "HARDWARE_KEY",
                label = "phone",
                keystoreAlias = null,
                secretIv = null,
                secretCiphertext = null,
                passphraseIv = null,
                passphraseCiphertext = null,
                publicKeyText = "old",
                createdAt = 5L,
                certificate = "cert",
                confirmEachSignature = true,
            ),
        )
        val before = dao.getById(id)!!

        assertEquals(1, dao.replaceHardwareKey(id, null, "ssh_hw_new", "new"))
        val replaced = before.copy(keystoreAlias = "ssh_hw_new", publicKeyText = "new", certificate = null)
        assertEquals(replaced, dao.getById(id))

        assertEquals(0, dao.replaceHardwareKey(id, null, "ssh_hw_other", "other"))
        assertEquals(0, dao.replaceHardwareKey(id, "ssh_hw_gone", "ssh_hw_other", "other"))
        assertEquals(replaced, dao.getById(id))
    }

    @Test
    fun anEmptyKeyIsOnlyReplacedWhileItStillHoldsTheOldPublicKey() = runBlocking {
        val dao = db.credentialDao()
        val id = dao.insert(
            CredentialEntity(
                type = "PRIVATE_KEY",
                label = "spare",
                keystoreAlias = null,
                secretIv = null,
                secretCiphertext = null,
                passphraseIv = byteArrayOf(5),
                passphraseCiphertext = byteArrayOf(6),
                publicKeyText = "old",
                createdAt = 5L,
                certificate = "cert",
                confirmEachSignature = true,
            ),
        )
        val before = dao.getById(id)!!

        assertEquals(0, dao.replaceEmptyKey(id, "other", "vault_default", byteArrayOf(1), byteArrayOf(2), "new"))
        assertEquals(before, dao.getById(id))

        assertEquals(1, dao.replaceEmptyKey(id, "old", "vault_default", byteArrayOf(1), byteArrayOf(2), "new"))
        val replaced = before.copy(
            keystoreAlias = "vault_default",
            secretIv = byteArrayOf(1),
            secretCiphertext = byteArrayOf(2),
            passphraseIv = null,
            passphraseCiphertext = null,
            publicKeyText = "new",
            certificate = null,
        )
        assertEquals(replaced, dao.getById(id))

        assertEquals(0, dao.replaceEmptyKey(id, "new", "vault_default", byteArrayOf(3), byteArrayOf(4), "newer"))
        assertEquals(replaced, dao.getById(id))
    }

    @Test
    fun anImportedKeyIsFilledOnceAndKeepsWhatItHad() = runBlocking {
        val dao = db.credentialDao()
        val id = dao.insert(
            CredentialEntity(
                type = "PRIVATE_KEY",
                label = "spare",
                keystoreAlias = null,
                secretIv = null,
                secretCiphertext = null,
                passphraseIv = null,
                passphraseCiphertext = null,
                publicKeyText = "key",
                createdAt = 5L,
                certificate = "cert",
                confirmEachSignature = true,
            ),
        )
        val before = dao.getById(id)!!

        assertEquals(1, dao.fillEmptyKey(id, "vault_default", byteArrayOf(1), byteArrayOf(2), null, null, null))
        val filled = dao.getById(id)!!
        assertEquals(
            before.copy(keystoreAlias = "vault_default", secretIv = filled.secretIv, secretCiphertext = filled.secretCiphertext),
            filled,
        )
        assertArrayEquals(byteArrayOf(2), filled.secretCiphertext)

        assertEquals(0, dao.fillEmptyKey(id, "vault_biometric_windowed", byteArrayOf(3), byteArrayOf(4), null, null, "other"))
        assertEquals(filled, dao.getById(id))
    }

    @Test
    fun resealKeepsSettingsChangedSinceTheRowWasRead() = runBlocking {
        val dao = db.credentialDao()
        val id = dao.insert(
            CredentialEntity(
                type = "PRIVATE_KEY",
                label = "old",
                keystoreAlias = "vault_biometric",
                secretIv = byteArrayOf(1),
                secretCiphertext = byteArrayOf(2),
                passphraseIv = null,
                passphraseCiphertext = null,
                publicKeyText = null,
                createdAt = 0L,
            ),
        )
        dao.setConfirmEachSignature(id, true)
        dao.setLabel(id, "new")
        dao.setCertificate(id, "cert")

        dao.updateSealed(id, "vault_biometric_windowed", byteArrayOf(3), byteArrayOf(4), null, null)

        val row = dao.getById(id)!!
        assertTrue(row.confirmEachSignature)
        assertEquals("new", row.label)
        assertEquals("cert", row.certificate)
        assertEquals("vault_biometric_windowed", row.keystoreAlias)
        assertArrayEquals(byteArrayOf(3), row.secretIv)
        assertArrayEquals(byteArrayOf(4), row.secretCiphertext)
    }
}
