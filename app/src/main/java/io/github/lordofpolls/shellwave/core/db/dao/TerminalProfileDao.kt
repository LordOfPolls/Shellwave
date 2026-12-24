package io.github.lordofpolls.shellwave.core.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_TERMINAL_PROFILE
import kotlinx.coroutines.flow.Flow

@Dao
interface TerminalProfileDao {
    @Query("SELECT * FROM terminal_profiles")
    suspend fun getAll(): List<TerminalProfileEntity>

    @Query("SELECT * FROM terminal_profiles ORDER BY id LIMIT 1")
    suspend fun getDefault(): TerminalProfileEntity?

    @Query("SELECT * FROM terminal_profiles ORDER BY id LIMIT 1")
    fun observeDefault(): Flow<TerminalProfileEntity?>

    @Query("SELECT * FROM terminal_profiles WHERE id = :id")
    suspend fun getById(id: Long): TerminalProfileEntity?

    @Insert
    suspend fun insert(profile: TerminalProfileEntity): Long

    @Update
    suspend fun update(profile: TerminalProfileEntity)

    @Delete
    suspend fun delete(profile: TerminalProfileEntity)

    // Atomic, so two quick first edits can't each insert a "default".
    @Transaction
    suspend fun upsertDefault(profile: TerminalProfileEntity) {
        val id = getDefault()?.id
        if (id == null) insert(profile.copy(id = 0)) else update(profile.copy(id = id))
    }

    // The default is just the lowest id, so it has to exist before any other row does.
    @Transaction
    suspend fun insertOverride(): TerminalProfileEntity {
        if (getDefault() == null) insert(DEFAULT_TERMINAL_PROFILE.copy(id = 0))
        val fresh = DEFAULT_TERMINAL_PROFILE.copy(id = 0, name = "Host override")
        return fresh.copy(id = insert(fresh))
    }

    @Query("SELECT id FROM hosts WHERE terminalProfileId = :profileId")
    suspend fun hostIdsUsing(profileId: Long): List<Long>

    @Query("UPDATE hosts SET terminalProfileId = :profileId WHERE id = :hostId")
    suspend fun setHostProfile(hostId: Long, profileId: Long)

    // Repairs installs where a host's override was inserted first and so became the app-wide default.
    // A copy per host: disabling an override deletes its row.
    @Transaction
    suspend fun detachDefaultFromHosts() {
        val default = getDefault() ?: return
        hostIdsUsing(default.id).forEach { setHostProfile(it, insert(default.copy(id = 0))) }
    }
}
