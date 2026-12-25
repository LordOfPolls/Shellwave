package io.github.lordofpolls.shellwave.core.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lordofpolls.shellwave.core.crypto.CredentialType
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnusedPasswordCleanupTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext,
        ShellwaveDatabase::class.java,
    ).build()

    @After
    fun close() = db.close()

    private suspend fun credential(label: String, type: CredentialType, createdAt: Long = 1_000) =
        db.credentialDao().insert(
            CredentialEntity(
                type = type.name,
                label = label,
                keystoreAlias = null,
                secretIv = null,
                secretCiphertext = null,
                passphraseIv = null,
                passphraseCiphertext = null,
                publicKeyText = null,
                createdAt = createdAt,
            ),
        )

    @Test
    fun removesOnlyOldPasswordsNoHostUses() = runBlocking {
        credential("orphan", CredentialType.PASSWORD)
        val used = credential("in use", CredentialType.PASSWORD)
        credential("private key", CredentialType.PRIVATE_KEY)
        credential("hardware key", CredentialType.HARDWARE_KEY)
        credential("new", CredentialType.PASSWORD, createdAt = 2_000)
        db.hostDao().insert(
            HostEntity(
                label = null,
                hostname = "h",
                port = 22,
                username = "u",
                credentialId = used,
                lastConnectedAt = null,
                createdAt = 1_000,
            ),
        )

        db.credentialDao().deleteUnusedPasswords(before = 2_000)

        assertEquals(
            setOf("in use", "private key", "hardware key", "new"),
            db.credentialDao().observeAll().first().map { it.label }.toSet(),
        )
    }
}
