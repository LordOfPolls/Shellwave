package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal class InMemoryHostDao(
    vararg seeded: HostEntity,
    private val profiles: MutableMap<Long, TerminalProfileEntity> = mutableMapOf(),
    private val schemes: MutableMap<Long, ColorSchemeEntity> = mutableMapOf(),
) : HostDao {
    val rows = seeded.associateBy { it.id }.toMutableMap()
    private var nextId = 100L
    var failWrites = false

    override fun observeAll(): Flow<List<HostEntity>> = flowOf(rows.values.toList())
    override fun observeRecents(limit: Int): Flow<List<HostEntity>> = TODO()
    override suspend fun getById(id: Long): HostEntity? = rows[id]
    override suspend fun insert(host: HostEntity): Long {
        val id = nextId++
        rows[id] = host.copy(id = id)
        return id
    }
    override suspend fun update(host: HostEntity) {
        check(!failWrites) { "disk full" }
        rows[host.id] = host
    }
    override suspend fun delete(host: HostEntity) {
        rows.remove(host.id)
    }
    override suspend fun getProxyJumpDependents(hostId: Long) = rows.values.filter { it.proxyJumpHostId == hostId }
    override suspend fun countHostsUsingCredential(credentialId: Long) =
        rows.values.count { it.credentialId == credentialId }
    override suspend fun deleteUnusedTerminalProfile(id: Long) {
        if (id != profiles.keys.minOrNull() && rows.values.none { it.terminalProfileId == id }) profiles.remove(id)
    }
    override suspend fun deleteUnusedColorScheme(id: Long) {
        if (id != schemes.keys.minOrNull() && rows.values.none { it.colorSchemeId == id }) schemes.remove(id)
    }
    override suspend fun touchLastConnected(id: Long, timestamp: Long) = TODO()
    override suspend fun countConnect(id: Long) = TODO()
    override suspend fun clearGroup(groupId: Long) = TODO()
    override suspend fun setPosition(id: Long, position: Int) {
        rows[id] = rows.getValue(id).copy(position = position)
    }
}
