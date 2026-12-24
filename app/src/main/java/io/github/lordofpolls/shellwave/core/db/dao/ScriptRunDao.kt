package io.github.lordofpolls.shellwave.core.db.dao

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import io.github.lordofpolls.shellwave.core.db.entities.ScriptRunEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ScriptRunDao {
    @Query("SELECT * FROM script_runs WHERE scriptId = :scriptId ORDER BY startedAt DESC")
    fun observeForScript(scriptId: Long): Flow<List<ScriptRunEntity>>

    @Insert
    suspend fun insert(run: ScriptRunEntity): Long
}

/** Null if the script was deleted while it ran: its foreign key leaves nowhere to file the run. */
suspend fun ScriptRunDao.insertUnlessScriptDeleted(run: ScriptRunEntity): Long? =
    try {
        insert(run)
    } catch (e: SQLiteConstraintException) {
        null
    }
