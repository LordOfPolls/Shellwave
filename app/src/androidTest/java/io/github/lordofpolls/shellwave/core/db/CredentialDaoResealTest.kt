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
