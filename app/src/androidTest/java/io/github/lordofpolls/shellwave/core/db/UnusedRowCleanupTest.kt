package io.github.lordofpolls.shellwave.core.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnusedRowCleanupTest {
    private lateinit var db: ShellwaveDatabase

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, ShellwaveDatabase::class.java).build()
    }

    @After
    fun tearDown() = db.close()

    private val credential =
        CredentialEntity(
            type = "PASSWORD", label = null, keystoreAlias = null, secretIv = null, secretCiphertext = null,
            passphraseIv = null, passphraseCiphertext = null, publicKeyText = null, createdAt = 0,
        )

    private fun host(credentialId: Long, profileId: Long? = null, schemeId: Long? = null) =
        HostEntity(
            label = "h", hostname = "h", port = 22, username = "u", credentialId = credentialId,
            lastConnectedAt = null, createdAt = 0, terminalProfileId = profileId, colorSchemeId = schemeId,
        )

    @Test
    fun onlyRowsThatAreNeitherTheDefaultNorInUseAreDeleted() = runBlocking {
        val profiles = db.terminalProfileDao()
        val schemes = db.colorSchemeDao()
        val (defaultProfile, sharedProfile, unusedProfile) = List(3) { profiles.insert(DEFAULT_TERMINAL_PROFILE) }
        val (defaultScheme, sharedScheme, unusedScheme) = List(3) { schemes.insert(DEFAULT_COLOR_SCHEME) }
        val credentialId = db.credentialDao().insert(credential)
        db.hostDao().insert(host(credentialId, sharedProfile, sharedScheme))
        db.hostDao().insert(host(credentialId))

        listOf(defaultProfile, sharedProfile, unusedProfile).forEach { db.hostDao().deleteUnusedTerminalProfile(it) }
        listOf(defaultScheme, sharedScheme, unusedScheme).forEach { db.hostDao().deleteUnusedColorScheme(it) }

        assertEquals(setOf(defaultProfile, sharedProfile), profiles.getAll().map { it.id }.toSet())
        assertEquals(setOf(defaultScheme, sharedScheme), schemes.getAll().map { it.id }.toSet())
    }

    @Test
    fun aThrowInsideInTransactionRollsEveryDaoBack() = runBlocking {
        val thrown =
            runCatching {
                db.hostDao().inTransaction {
                    db.terminalProfileDao().insert(DEFAULT_TERMINAL_PROFILE)
                    db.hostDao().insert(host(db.credentialDao().insert(credential)))
                    error("boom")
                }
            }.exceptionOrNull()

        assertEquals("boom", thrown?.message)
        assertEquals(0, db.terminalProfileDao().getAll().size)
        assertEquals(0, db.hostDao().countHostsUsingCredential(1))
        assertEquals(null, db.credentialDao().getById(1))
    }
}
