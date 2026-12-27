package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

private class ProfileRows(val rows: MutableMap<Long, TerminalProfileEntity>) : TerminalProfileDao {
    private var nextId = 100L
    override suspend fun getAll() = rows.values.toList()
    override suspend fun getDefault() = rows.minByOrNull { it.key }?.value
    override fun observeDefault(): Flow<TerminalProfileEntity?> = TODO()
    override suspend fun getById(id: Long) = rows[id]
    override suspend fun insert(profile: TerminalProfileEntity): Long {
        val id = nextId++
        rows[id] = profile.copy(id = id)
        return id
    }
    override suspend fun update(profile: TerminalProfileEntity) {
        rows[profile.id] = profile
    }
    override suspend fun delete(profile: TerminalProfileEntity) = TODO()
    override suspend fun hostIdsUsing(profileId: Long): List<Long> = TODO()
    override suspend fun setHostProfile(hostId: Long, profileId: Long) = TODO()
}

private class SchemeRows(val rows: MutableMap<Long, ColorSchemeEntity>) : ColorSchemeDao {
    private var nextId = 100L
    override suspend fun getAll() = rows.values.toList()
    override suspend fun getDefault() = rows.minByOrNull { it.key }?.value
    override fun observeDefault(): Flow<ColorSchemeEntity?> = TODO()
    override suspend fun getById(id: Long) = rows[id]
    override suspend fun insert(scheme: ColorSchemeEntity): Long {
        val id = nextId++
        rows[id] = scheme.copy(id = id)
        return id
    }
    override suspend fun update(scheme: ColorSchemeEntity) {
        rows[scheme.id] = scheme
    }
    override suspend fun delete(scheme: ColorSchemeEntity) = TODO()
    override suspend fun hostIdsUsing(schemeId: Long): List<Long> = TODO()
    override suspend fun setHostScheme(hostId: Long, schemeId: Long) = TODO()
}

private class CredentialRows(val rows: MutableMap<Long, CredentialEntity>) : CredentialDao {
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
    override suspend fun getById(id: Long) = rows[id]
    override fun observeAll(): Flow<List<CredentialEntity>> = TODO()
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
    override suspend fun setConfirmEachSignature(id: Long, on: Boolean) = TODO()
    override suspend fun deleteUnusedPasswords(before: Long): Unit = TODO()
    override suspend fun delete(credential: CredentialEntity) {
        rows.remove(credential.id)
    }
}

class HostSaveTest {
    private val host =
        HostEntity(
            id = 1,
            label = "nas",
            hostname = "nas.example",
            port = 22,
            username = "polls",
            credentialId = 1,
            lastConnectedAt = null,
            createdAt = 1,
            terminalProfileId = 2,
            colorSchemeId = 2,
        )
    private val profiles =
        ProfileRows(
            mutableMapOf(
                1L to DEFAULT_TERMINAL_PROFILE.copy(id = 1),
                2L to DEFAULT_TERMINAL_PROFILE.copy(id = 2, name = "Host override"),
            ),
        )
    private val schemes =
        SchemeRows(
            mutableMapOf(
                1L to DEFAULT_COLOR_SCHEME.copy(id = 1),
                2L to DEFAULT_COLOR_SCHEME.copy(id = 2, name = "Custom"),
            ),
        )

    private val rows = mutableMapOf(1L to credential(1, "PASSWORD"), 2L to credential(2, "PASSWORD"))
    private val credentials = CredentialRows(rows)

    private fun credential(id: Long, type: String) =
        CredentialEntity(id, type, null, null, null, null, null, null, null, 1)

    private fun hostsWith(vararg seeded: HostEntity) =
        InMemoryHostDao(*seeded, profiles = profiles.rows, schemes = schemes.rows)

    private suspend fun save(
        hosts: InMemoryHostDao,
        saved: HostEntity,
        profile: TerminalProfileEntity?,
        scheme: ColorSchemeEntity?,
    ) = saveHost(saved, profile, scheme, hosts, profiles, schemes, credentials)

    @Test
    fun aNewOverrideIsStoredOnSaveWithItsEdits() = runBlocking {
        val hosts = hostsWith()

        save(hosts, host.copy(id = 0), DEFAULT_TERMINAL_PROFILE.copy(fontSizeSp = 20f), null)

        val saved = hosts.rows.values.single()
        assertEquals(20f, profiles.rows.getValue(saved.terminalProfileId!!).fontSizeSp)
        assertNull(saved.colorSchemeId)
        assertEquals(DEFAULT_TERMINAL_PROFILE.copy(id = 1), profiles.rows[1])
    }

    @Test
    fun removedOverridesAreDeletedOnSave() = runBlocking {
        val hosts = hostsWith(host)

        save(hosts, host, null, null)

        assertNull(hosts.rows.getValue(1).terminalProfileId)
        assertEquals(setOf(1L), profiles.rows.keys)
        assertEquals(setOf(1L), schemes.rows.keys)
    }

    @Test
    fun aRowAnotherHostUsesOrTheDefaultIsKept() = runBlocking {
        val other = host.copy(id = 2, colorSchemeId = 1)
        val hosts = hostsWith(host.copy(colorSchemeId = 1), other)

        save(hosts, host, null, null)

        assertEquals(setOf(1L, 2L), profiles.rows.keys)
        save(hosts, other.copy(id = 2), null, null)
        assertEquals(setOf(1L), schemes.rows.keys.intersect(setOf(1L)))
    }

    @Test
    fun aReplacedPasswordIsDeletedUnlessAnotherHostUsesIt() = runBlocking {
        rows[3L] = credential(3, "PASSWORD")
        val hosts = hostsWith(host, host.copy(id = 2))

        save(hosts, host.copy(credentialId = 2), null, null)
        assertEquals(setOf(1L, 2L, 3L), rows.keys)

        save(hosts, host.copy(id = 2, credentialId = 3), null, null)
        assertEquals(setOf(2L, 3L), rows.keys)
    }

    @Test
    fun aReplacedKeyIsKept() = runBlocking {
        rows[1L] = credential(1, "PRIVATE_KEY")
        val hosts = hostsWith(host)

        save(hosts, host.copy(credentialId = 2), null, null)

        assertEquals(setOf(1L, 2L), rows.keys)
    }

    @Test
    fun deletingAHostTakesItsOwnRowsWithIt() = runBlocking {
        val hosts = hostsWith(host)

        assertNull(deleteHostWithCleanup(host, hosts, credentials))

        assertEquals(setOf(1L), profiles.rows.keys)
        assertEquals(setOf(1L), schemes.rows.keys)
        assertEquals(setOf(2L), rows.keys)
    }

    @Test
    fun aFailedSaveKeepsAKeyThatWasFilledForIt() {
        // A restored key filled in by this save looks new to saveHost.
        rows[3L] = credential(3, "PRIVATE_KEY")
        val hosts = hostsWith(host).apply { failWrites = true }

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                saveHost(host.copy(credentialId = 3), null, null, hosts, profiles, schemes, credentials, newCredential = true)
            }
        }

        assertEquals(setOf(1L, 2L, 3L), rows.keys)
    }

    @Test
    fun aFailedSaveDropsOnlyThePasswordSealedForIt() {
        rows[3L] = credential(3, "PASSWORD")
        val hosts = hostsWith(host).apply { failWrites = true }

        fun fail(credentialId: Long, new: Boolean) =
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    saveHost(host.copy(credentialId = credentialId), null, null, hosts, profiles, schemes, credentials, new)
                }
            }

        fail(2, new = false)
        assertEquals(setOf(1L, 2L, 3L), rows.keys)
        fail(3, new = true)
        assertEquals(setOf(1L, 2L), rows.keys)
    }

    @Test
    fun switchingToAKeyDropsThePasswordAndKeepsNewerHostFields() = runBlocking {
        val hosts = hostsWith(host.copy(lastConnectedAt = 99))

        switchHostCredential(1, 2, hosts, credentials)

        assertEquals(host.copy(credentialId = 2, lastConnectedAt = 99), hosts.rows[1])
        assertEquals(setOf(2L), rows.keys)
    }

    @Test
    fun switchingKeepsASharedPasswordOrAnOldKey() = runBlocking {
        rows[3L] = credential(3, "PRIVATE_KEY")
        val hosts = hostsWith(host, host.copy(id = 2), host.copy(id = 3, credentialId = 3))

        switchHostCredential(1, 2, hosts, credentials)
        switchHostCredential(3, 2, hosts, credentials)

        assertEquals(setOf(1L, 2L, 3L), rows.keys)
    }

    @Test
    fun switchingADeletedHostSaysSo() {
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                runBlocking { switchHostCredential(1, 2, hostsWith(), credentials) }
            }
        assertEquals("This host was deleted", thrown.message)
    }

    @Test
    fun draftsRoundTrip() {
        val profile = DEFAULT_TERMINAL_PROFILE.copy(id = 7, customFontUri = "content://font", fontSizeSp = 13.5f)
        val scheme = DEFAULT_COLOR_SCHEME.copy(id = 8, name = "Custom", isBuiltIn = false, cursor = 3)

        assertEquals(profile, terminalProfileFromDraft(profile.toDraft()))
        assertEquals(scheme, colorSchemeFromDraft(scheme.toDraft()))
    }
}
