package io.github.lordofpolls.shellwave.core.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HostDao {
    @Query("SELECT * FROM hosts ORDER BY label COLLATE NOCASE, hostname COLLATE NOCASE")
    fun observeAll(): Flow<List<HostEntity>>

    @Query("SELECT * FROM hosts WHERE lastConnectedAt IS NOT NULL ORDER BY lastConnectedAt DESC LIMIT :limit")
    fun observeRecents(limit: Int = 5): Flow<List<HostEntity>>

    @Query("SELECT * FROM hosts WHERE id = :id")
    suspend fun getById(id: Long): HostEntity?

    @Insert
    suspend fun insert(host: HostEntity): Long

    @Update
    suspend fun update(host: HostEntity)

    @Delete
    suspend fun delete(host: HostEntity)

    /**
     * `proxyJumpHostId` is `RESTRICT`, so deleting a host any of these depend on fails at the database
     * layer. The delete UI calls this first to turn that into a specific message.
     */
    @Query("SELECT * FROM hosts WHERE proxyJumpHostId = :hostId ORDER BY label COLLATE NOCASE, hostname COLLATE NOCASE")
    suspend fun getProxyJumpDependents(hostId: Long): List<HostEntity>

    /**
     * A host's credential is normally its own private row, but `~/.ssh/config` import can attach an
     * existing one to a new host. Deleting a host must only delete its credential when this returns 0,
     * or it pulls the key out from under whichever other host still points at it.
     */
    @Query("SELECT COUNT(*) FROM hosts WHERE credentialId = :credentialId AND id != :excludeHostId")
    suspend fun countOtherHostsUsingCredential(credentialId: Long, excludeHostId: Long): Int

    /**
     * The authoritative in-use check for deleting a credential. An observed `observeAll()` list
     * starts empty and so answers "unused" for the first frames after the Keys screen is composed;
     * `credentialId` is a RESTRICT foreign key, so acting on that answer hits a raw
     * `SQLiteConstraintException` instead of a block message.
     */
    @Query("SELECT COUNT(*) FROM hosts WHERE credentialId = :credentialId")
    suspend fun countHostsUsingCredential(credentialId: Long): Int

    /** What [block] writes, through any DAO of this database, commits or rolls back together. */
    @Transaction
    suspend fun inTransaction(block: suspend () -> Unit) {
        block()
    }

    // Never the app-wide default (the lowest id), never a row a host still points at.
    @Query(
        "DELETE FROM terminal_profiles WHERE id = :id AND id > (SELECT MIN(id) FROM terminal_profiles) " +
            "AND NOT EXISTS (SELECT 1 FROM hosts WHERE terminalProfileId = :id)",
    )
    suspend fun deleteUnusedTerminalProfile(id: Long)

    @Query(
        "DELETE FROM color_schemes WHERE id = :id AND id > (SELECT MIN(id) FROM color_schemes) " +
            "AND NOT EXISTS (SELECT 1 FROM hosts WHERE colorSchemeId = :id)",
    )
    suspend fun deleteUnusedColorScheme(id: Long)

    @Query("UPDATE hosts SET lastConnectedAt = :timestamp WHERE id = :id")
    suspend fun touchLastConnected(id: Long, timestamp: Long)

    @Query("UPDATE hosts SET connectCount = connectCount + 1 WHERE id = :id")
    suspend fun countConnect(id: Long)

    @Query("UPDATE hosts SET groupId = NULL WHERE groupId = :groupId")
    suspend fun clearGroup(groupId: Long)

    @Query("UPDATE hosts SET position = :position WHERE id = :id")
    suspend fun setPosition(id: Long, position: Int)

    @Transaction
    suspend fun setPositions(positions: Map<Long, Int>) {
        positions.forEach { (id, position) -> setPosition(id, position) }
    }
}
