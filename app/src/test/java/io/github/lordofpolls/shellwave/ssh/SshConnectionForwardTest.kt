package io.github.lordofpolls.shellwave.ssh

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.connection.channel.OpenFailException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** The client is created but never connected: binding and accepting need no server. */
class SshConnectionForwardTest {
    private val stopped = CountDownLatch(1)
    private var stopError: String? = "not stopped"
    private val connection = SshConnection(
        CoroutineScope(Dispatchers.IO),
        ContextWrapper(null),
        onForwardStopped = { _, error ->
            stopError = error
            stopped.countDown()
        },
    )

    init {
        connection.createClient(allowLegacyAlgorithms = false)
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun assertFree(port: Int) = ServerSocket().use {
        it.reuseAddress = true
        it.bind(InetSocketAddress("127.0.0.1", port))
    }

    @Test
    fun `a forward registering after teardown leaves no port bound`() = runBlocking {
        connection.stopAllForwards()
        val local = freePort()
        assertTrue(connection.startLocalForward(1, "127.0.0.1", local, "h", 1).isFailure)
        assertFree(local)
        val dynamic = freePort()
        assertTrue(connection.startDynamicForward(2, "127.0.0.1", dynamic).isFailure)
        assertFree(dynamic)
    }

    @Test
    fun `use before connect fails as not connected and disconnect stays safe`() = runBlocking {
        val early = SshConnection(CoroutineScope(Dispatchers.IO), ContextWrapper(null))

        assertEquals("Not connected", early.listRemoteDirectory("/").exceptionOrNull()?.message)
        val port = freePort()
        assertTrue(early.startLocalForward(1, "127.0.0.1", port, "h", 1).isFailure)
        assertFree(port)
        early.disconnect()
    }

    @Test
    fun `an invalid port is a failure, not a crash`() = runBlocking {
        assertTrue(connection.startLocalForward(1, "127.0.0.1", 70_000, "h", 1).isFailure)
        assertTrue(connection.startDynamicForward(2, "127.0.0.1", 70_000).isFailure)
        assertTrue(connection.startRemoteForward(3, "127.0.0.1", 1, "127.0.0.1", 70_000).isFailure)
    }

    @Test
    fun `stopping a local forward ends its loop and frees the port`() = runBlocking {
        val port = freePort()
        connection.startLocalForward(1, "127.0.0.1", port, "h", 1).getOrThrow()
        connection.stopForward(1)
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        assertEquals(null, stopError)
        assertFree(port)
    }

    @Test
    fun `only a newer listener supersedes an old one`() {
        val old = Any()
        assertFalse(emptyMap<Long, Any>().superseded(1, old))
        assertFalse(mapOf(1L to old).superseded(1, old))
        assertTrue(mapOf(1L to Any()).superseded(1, old))
    }

    private fun refused() = OpenFailException("direct-tcpip", OpenFailException.Reason.CONNECT_FAILED.code, "no")

    private fun serve(server: ForwardServerSocket, transportUp: Boolean, accepted: CountDownLatch) =
        CompletableFuture.runAsync {
            serveForward(server, { transportUp }) {
                server.accept().close()
                accepted.countDown()
                throw refused()
            }
        }

    private fun server() = ForwardServerSocket().apply { bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)) }

    @Test
    fun `a refused target keeps the listener accepting`() {
        server().use { server ->
            val accepted = CountDownLatch(2)
            val loop = serve(server, transportUp = true, accepted)
            repeat(2) { Socket(InetAddress.getLoopbackAddress(), server.localPort).close() }
            assertTrue(accepted.await(5, TimeUnit.SECONDS))
            server.close()
            loop.get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `a failure with the transport down ends the loop`() {
        server().use { server ->
            val loop = serve(server, transportUp = false, CountDownLatch(1))
            Socket(InetAddress.getLoopbackAddress(), server.localPort).close()
            assertThrows(ExecutionException::class.java) { loop.get(5, TimeUnit.SECONDS) }
        }
    }
}
