package io.github.lordofpolls.shellwave.core.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.terminal.DEFAULT_COLOR_SCHEME
import kotlinx.coroutines.flow.Flow

@Dao
interface ColorSchemeDao {
    @Query("SELECT * FROM color_schemes")
    suspend fun getAll(): List<ColorSchemeEntity>

    @Query("SELECT * FROM color_schemes ORDER BY id LIMIT 1")
    suspend fun getDefault(): ColorSchemeEntity?

    @Query("SELECT * FROM color_schemes ORDER BY id LIMIT 1")
    fun observeDefault(): Flow<ColorSchemeEntity?>

    @Query("SELECT * FROM color_schemes WHERE id = :id")
    suspend fun getById(id: Long): ColorSchemeEntity?

    @Insert
    suspend fun insert(scheme: ColorSchemeEntity): Long

    @Update
    suspend fun update(scheme: ColorSchemeEntity)

    @Delete
    suspend fun delete(scheme: ColorSchemeEntity)

    // Atomic, so two quick first edits can't each insert a "default".
    @Transaction
    suspend fun upsertDefault(scheme: ColorSchemeEntity) {
        val id = getDefault()?.id
        if (id == null) insert(scheme.copy(id = 0)) else update(scheme.copy(id = id))
    }

    // The default is just the lowest id, so it has to exist before any other row does.
    @Transaction
    suspend fun insertOverride(): ColorSchemeEntity {
        if (getDefault() == null) insert(DEFAULT_COLOR_SCHEME.copy(id = 0))
        val fresh = DEFAULT_COLOR_SCHEME.copy(id = 0, name = "Custom")
        return fresh.copy(id = insert(fresh))
    }

    @Query("SELECT id FROM hosts WHERE colorSchemeId = :schemeId")
    suspend fun hostIdsUsing(schemeId: Long): List<Long>

    @Query("UPDATE hosts SET colorSchemeId = :schemeId WHERE id = :hostId")
    suspend fun setHostScheme(hostId: Long, schemeId: Long)

    // Repairs installs where a host's override was inserted first and so became the app-wide default.
    // A copy per host: disabling an override deletes its row.
    @Transaction
    suspend fun detachDefaultFromHosts() {
        val default = getDefault() ?: return
        hostIdsUsing(default.id).forEach { setHostScheme(it, insert(default.copy(id = 0))) }
    }
}
