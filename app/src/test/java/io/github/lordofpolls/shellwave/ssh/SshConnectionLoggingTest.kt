package io.github.lordofpolls.shellwave.ssh

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SshConnectionLoggingTest {

    private val connection = SshConnection(CoroutineScope(Dispatchers.Unconfined), ContextWrapper(null))

    private class FailingFlush(private val gate: CountDownLatch) : OutputStream() {
        override fun write(b: Int) = Unit

        override fun flush() {
            gate.await(5, TimeUnit.SECONDS)
            throw IOException("disk full")
        }
    }

    @Test
    fun `a replaced log failing to flush leaves its successor logging`() {
        val gate = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val firstFailures = AtomicInteger()
        val secondFailures = AtomicInteger()

        connection.startLogging(FailingFlush(gate)) {
            firstFailures.incrementAndGet()
            failed.countDown()
        }
        val secondClosed = CountDownLatch(1)
        val second = object : ByteArrayOutputStream() {
            override fun close() = secondClosed.countDown()
        }
        connection.startLogging(second) { secondFailures.incrementAndGet() }
        gate.countDown()

        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertTrue(connection.isLogging.value)
        // Only a sink that is still attached gets closed by this.
        connection.stopLogging()
        assertTrue(secondClosed.await(5, TimeUnit.SECONDS))
        assertEquals(1, firstFailures.get())
        assertEquals(0, secondFailures.get())
    }

    @Test
    fun `a stopped log failing to flush is still reported`() {
        val failed = CountDownLatch(1)

        connection.startLogging(FailingFlush(CountDownLatch(0))) { failed.countDown() }
        connection.stopLogging()

        assertTrue(failed.await(5, TimeUnit.SECONDS))
    }
}
