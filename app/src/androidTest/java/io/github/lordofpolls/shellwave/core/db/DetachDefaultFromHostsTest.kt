package io.github.lordofpolls.shellwave.core.db

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetachDefaultFromHostsTest {
    private lateinit var db: ShellwaveDatabase

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, ShellwaveDatabase::class.java).build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun hostsSharingTheDefaultEachGetACopy() = runBlocking {
        val profiles = db.terminalProfileDao()
        val schemes = db.colorSchemeDao()
        val leakedProfile = DEFAULT_TERMINAL_PROFILE.copy(name = "Host override", fontSizeSp = 22f)
        val leakedScheme = DEFAULT_COLOR_SCHEME.copy(name = "Custom", background = 0x123456)
        val profileId = profiles.insert(leakedProfile)
        val schemeId = schemes.insert(leakedScheme)
        val credentialId = db.credentialDao().insert(
            CredentialEntity(
                type = "PASSWORD", label = null, keystoreAlias = null, secretIv = null, secretCiphertext = null,
                passphraseIv = null, passphraseCiphertext = null, publicKeyText = null, createdAt = 0,
            ),
        )
        val host = HostEntity(
            label = "h", hostname = "h", port = 22, username = "u", credentialId = credentialId,
            lastConnectedAt = null, createdAt = 0, terminalProfileId = profileId, colorSchemeId = schemeId,
        )
        val sharing = listOf(db.hostDao().insert(host), db.hostDao().insert(host))
        val plain = db.hostDao().insert(host.copy(terminalProfileId = null, colorSchemeId = null))

        profiles.detachDefaultFromHosts()
        schemes.detachDefaultFromHosts()
        db.withTransaction {
            profiles.detachDefaultFromHosts()
            schemes.detachDefaultFromHosts()
        }

        assertEquals(leakedProfile.copy(id = profileId), profiles.getDefault())
        assertEquals(leakedScheme.copy(id = schemeId), schemes.getDefault())
        assertEquals(3, profiles.getAll().size)
        assertEquals(3, schemes.getAll().size)
        val after = sharing.map { db.hostDao().getById(it)!! }
        assertEquals(3, (after.map { it.terminalProfileId } + profileId).toSet().size)
        assertEquals(3, (after.map { it.colorSchemeId } + schemeId).toSet().size)
        after.forEach {
            assertEquals(leakedProfile, profiles.getById(it.terminalProfileId!!)!!.copy(id = 0))
            assertEquals(leakedScheme, schemes.getById(it.colorSchemeId!!)!!.copy(id = 0))
        }
        val untouched = db.hostDao().getById(plain)!!
        assertNull(untouched.terminalProfileId)
        assertNull(untouched.colorSchemeId)
    }
}
