package io.github.lordofpolls.shellwave.ssh

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TransferCancelTest {
    @Test
    fun `a cancelled transfer stops the copy and reports no more progress`() {
        val job = Job()
        val reported = mutableListOf<Long>()
        val copy = CoroutineScope(job)
            .fileTransferListener { transferred, _ -> reported += transferred }
            .file("f", 10)

        copy.reportProgress(1)
        job.cancel()

        assertThrows(CancellationException::class.java) { copy.reportProgress(2) }
        assertEquals(listOf(1L), reported)
    }
}
