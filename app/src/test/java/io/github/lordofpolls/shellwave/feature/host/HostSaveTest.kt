package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun hostsWith(vararg seeded: HostEntity) =
        InMemoryHostDao(*seeded, profiles = profiles.rows, schemes = schemes.rows)

    private suspend fun save(
        hosts: InMemoryHostDao,
        saved: HostEntity,
        profile: TerminalProfileEntity?,
        scheme: ColorSchemeEntity?,
    ) = saveHost(saved, profile, scheme, hosts, profiles, schemes)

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
    fun draftsRoundTrip() {
        val profile = DEFAULT_TERMINAL_PROFILE.copy(id = 7, customFontUri = "content://font", fontSizeSp = 13.5f)
        val scheme = DEFAULT_COLOR_SCHEME.copy(id = 8, name = "Custom", isBuiltIn = false, cursor = 3)

        assertEquals(profile, terminalProfileFromDraft(profile.toDraft()))
        assertEquals(scheme, colorSchemeFromDraft(scheme.toDraft()))
    }
}
