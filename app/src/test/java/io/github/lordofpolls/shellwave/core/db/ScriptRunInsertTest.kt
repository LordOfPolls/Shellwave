package io.github.lordofpolls.shellwave.core.db

import android.database.sqlite.SQLiteConstraintException
import io.github.lordofpolls.shellwave.core.db.dao.ScriptRunDao
import io.github.lordofpolls.shellwave.core.db.dao.insertUnlessScriptDeleted
import io.github.lordofpolls.shellwave.core.db.entities.ScriptRunEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScriptRunInsertTest {
    private class Dao(private val failure: Exception?) : ScriptRunDao {
        override fun observeForScript(scriptId: Long): Flow<List<ScriptRunEntity>> = emptyFlow()
        override suspend fun insert(run: ScriptRunEntity): Long = failure?.let { throw it } ?: 7L
    }

    private val run = ScriptRunEntity(scriptId = 1, startedAt = 0, finishedAt = 1, exitStatus = 0, stdout = "", stderr = "")

    @Test
    fun `a run whose script was deleted is dropped rather than thrown`() = runBlocking {
        assertEquals(7L, Dao(null).insertUnlessScriptDeleted(run))
        assertNull(Dao(SQLiteConstraintException()).insertUnlessScriptDeleted(run))
    }

    @Test(expected = IllegalStateException::class)
    fun `other insert failures are not swallowed`() {
        runBlocking { Dao(IllegalStateException()).insertUnlessScriptDeleted(run) }
    }
}
