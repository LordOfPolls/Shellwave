package io.github.lordofpolls.shellwave.feature.session

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DeletingUnfinishedTest {
    private var deletes = 0

    @Test
    fun `a finished download is kept`() = runBlocking {
        deletingUnfinished({ deletes++ }) { Result.success(1L) }
        assertEquals(0, deletes)
    }

    @Test
    fun `a failed download is deleted`() = runBlocking {
        deletingUnfinished({ deletes++ }) { Result.failure<Long>(IOException("directory")) }
        assertEquals(1, deletes)
    }

    @Test
    fun `a cancelled download is deleted`() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            deletingUnfinished<Long>({ deletes++ }) { awaitCancellation() }
        }
        job.cancelAndJoin()
        assertEquals(1, deletes)
    }

    @Test
    fun `only an empty file newer than the request was made by the picker`() {
        assertTrue(isMadeByPicker(size = 0, lastModified = 10_000, requestedAt = 10_900))
        assertFalse(isMadeByPicker(size = 0, lastModified = 9_999, requestedAt = 10_000))
        assertFalse(isMadeByPicker(size = 0, lastModified = null, requestedAt = 10_000))
        assertFalse(isMadeByPicker(size = null, lastModified = 11_000, requestedAt = 10_000))
        assertFalse(isMadeByPicker(size = 5, lastModified = 11_000, requestedAt = 10_000))
    }
}
