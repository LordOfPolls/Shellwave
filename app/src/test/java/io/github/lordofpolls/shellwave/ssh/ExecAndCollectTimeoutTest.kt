package io.github.lordofpolls.shellwave.ssh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.InterruptedIOException
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ExecAndCollectTimeoutTest {
    private val never = CountDownLatch(1)
    private val closed = CountDownLatch(1)

    /** Blocks the way sshj's ChannelInputStream does, InterruptedIOException included. */
    private val silent = object : InputStream() {
        override fun read(): Int = try {
            never.await()
            -1
        } catch (e: InterruptedException) {
            throw InterruptedIOException()
        }
    }

    private inline fun <reified T> fake(crossinline call: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            call(method.name)
        } as T

    /** A server that sends neither output nor CLOSE, as for `sleep 99999`. */
    private val ssh = object : SSHClient() {
        override fun startSession(): Session = fake<Session> { name ->
            when (name) {
                "exec" -> fake<Session.Command> { if (it.endsWith("Stream")) silent else null }
                "close" -> {
                    closed.countDown()
                    never.await()
                }
                else -> null
            }
        }
    }

    @Test
    fun `a capture timeout returns although the server never closes the channel`() {
        val run = CompletableFuture.supplyAsync {
            runBlocking(Dispatchers.IO) { withTimeoutOrNull(500) { execAndCollect(ssh, "sleep 99999") } }
        }
        try {
            assertNull(run.get(5, TimeUnit.SECONDS))
            assertTrue(closed.await(5, TimeUnit.SECONDS))
        } finally {
            never.countDown()
        }
    }
}
