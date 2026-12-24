package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

private class InMemoryProfileDao(val rows: MutableMap<Long, TerminalProfileEntity> = mutableMapOf()) :
    TerminalProfileDao {
    val hosts = mutableMapOf<Long, Long>()
    private var nextId = 1L

    override suspend fun getAll(): List<TerminalProfileEntity> = rows.values.toList()
    override suspend fun getDefault(): TerminalProfileEntity? = rows.minByOrNull { it.key }?.value
    override fun observeDefault(): Flow<TerminalProfileEntity?> = TODO()
    override suspend fun getById(id: Long): TerminalProfileEntity? = rows[id]
    override suspend fun insert(profile: TerminalProfileEntity): Long {
        val id = nextId++
        rows[id] = profile.copy(id = id)
        return id
    }
    override suspend fun update(profile: TerminalProfileEntity) {
        rows[profile.id] = profile
    }
    override suspend fun delete(profile: TerminalProfileEntity) = TODO()
    override suspend fun hostIdsUsing(profileId: Long) = hosts.filterValues { it == profileId }.keys.toList()
    override suspend fun setHostProfile(hostId: Long, profileId: Long) {
        hosts[hostId] = profileId
    }
}

private class InMemorySchemeDao(val rows: MutableMap<Long, ColorSchemeEntity> = mutableMapOf()) : ColorSchemeDao {
    val hosts = mutableMapOf<Long, Long>()
    private var nextId = 1L

    override suspend fun getAll(): List<ColorSchemeEntity> = rows.values.toList()
    override suspend fun getDefault(): ColorSchemeEntity? = rows.minByOrNull { it.key }?.value
    override fun observeDefault(): Flow<ColorSchemeEntity?> = TODO()
    override suspend fun getById(id: Long): ColorSchemeEntity? = rows[id]
    override suspend fun insert(scheme: ColorSchemeEntity): Long {
        val id = nextId++
        rows[id] = scheme.copy(id = id)
        return id
    }
    override suspend fun update(scheme: ColorSchemeEntity) {
        rows[scheme.id] = scheme
    }
    override suspend fun delete(scheme: ColorSchemeEntity) = TODO()
    override suspend fun hostIdsUsing(schemeId: Long) = hosts.filterValues { it == schemeId }.keys.toList()
    override suspend fun setHostScheme(hostId: Long, schemeId: Long) {
        hosts[hostId] = schemeId
    }
}

class InsertOverrideTest {

    @Test
    fun profileOverride_neverBecomesTheDefault() = runBlocking {
        val dao = InMemoryProfileDao()
        val first = dao.insertOverride()
        val defaultId = dao.getDefault()?.id
        assertNotEquals(first.id, defaultId)
        assertEquals("Default", dao.getDefault()?.name)
        assertEquals(2, dao.rows.size)
        dao.insertOverride()
        assertEquals(defaultId, dao.getDefault()?.id)
        assertEquals(3, dao.rows.size)
    }

    @Test
    fun schemeOverride_neverBecomesTheDefault() = runBlocking {
        val dao = InMemorySchemeDao()
        val first = dao.insertOverride()
        val defaultId = dao.getDefault()?.id
        assertNotEquals(first.id, defaultId)
        assertEquals(2, dao.rows.size)
        dao.insertOverride()
        assertEquals(defaultId, dao.getDefault()?.id)
        assertEquals(3, dao.rows.size)
    }

    @Test
    fun editsMadeBeforeTheDefaultHasAnIdShareOneRow() = runBlocking {
        val profiles = InMemoryProfileDao()
        profiles.upsertDefault(DEFAULT_TERMINAL_PROFILE.copy(fontSizeSp = 11f))
        profiles.upsertDefault(DEFAULT_TERMINAL_PROFILE.copy(fontSizeSp = 12f))
        assertEquals(12f, profiles.rows.values.single().fontSizeSp)

        val schemes = InMemorySchemeDao()
        schemes.upsertDefault(DEFAULT_COLOR_SCHEME.copy(background = 1))
        schemes.upsertDefault(DEFAULT_COLOR_SCHEME.copy(background = 2))
        assertEquals(2, schemes.rows.values.single().background)
    }

    @Test
    fun profileRepair_givesEachHostItsOwnCopy_once() = runBlocking {
        val dao = InMemoryProfileDao()
        val other = dao.insertOverride()
        val default = dao.getDefault()!!
        dao.hosts.putAll(mapOf(1L to default.id, 2L to default.id, 3L to other.id))

        dao.detachDefaultFromHosts()

        assertEquals(default, dao.getDefault())
        assertEquals(other.id, dao.hosts[3L])
        assertEquals(3, dao.hosts.values.toSet().size)
        listOf(1L, 2L).forEach {
            val copy = dao.rows.getValue(dao.hosts.getValue(it))
            assertNotEquals(default.id, copy.id)
            assertEquals(default, copy.copy(id = default.id))
        }
        val repaired = dao.rows.toMap()
        dao.detachDefaultFromHosts()
        assertEquals(repaired, dao.rows)
    }

    @Test
    fun schemeRepair_givesEachHostItsOwnCopy_once() = runBlocking {
        val dao = InMemorySchemeDao()
        val other = dao.insertOverride()
        val default = dao.getDefault()!!
        dao.hosts.putAll(mapOf(1L to default.id, 2L to default.id, 3L to other.id))

        dao.detachDefaultFromHosts()

        assertEquals(default, dao.getDefault())
        assertEquals(other.id, dao.hosts[3L])
        assertEquals(3, dao.hosts.values.toSet().size)
        listOf(1L, 2L).forEach {
            val copy = dao.rows.getValue(dao.hosts.getValue(it))
            assertNotEquals(default.id, copy.id)
            assertEquals(default, copy.copy(id = default.id))
        }
        val repaired = dao.rows.toMap()
        dao.detachDefaultFromHosts()
        assertEquals(repaired, dao.rows)
    }
}
