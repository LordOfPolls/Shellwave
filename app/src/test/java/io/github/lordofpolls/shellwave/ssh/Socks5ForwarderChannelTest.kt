package io.github.lordofpolls.shellwave.ssh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Socks5ForwarderChannelTest {
    /** sshj's newDirectConnection returns an already open channel; a second open() corrupts it. */
    @Test
    fun `the channel from newDirectConnection is not opened again`() {
        val opens = AtomicInteger()
        val ssh = object : SSHClient() {
            override fun newDirectConnection(hostname: String, port: Int): DirectConnection =
                object : DirectConnection(connection, hostname, port) {
                    override fun open() {
                        opens.incrementAndGet()
                    }

                    override fun getInputStream() = ByteArrayInputStream(ByteArray(0))
                    override fun getOutputStream() = ByteArrayOutputStream()
                    override fun close() = Unit
                }
        }
        val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val forwarder = Socks5Forwarder(ssh, serverSocket, scope)
        Thread(forwarder::listen).apply { isDaemon = true; start() }
        try {
            Socket(InetAddress.getLoopbackAddress(), serverSocket.localPort).use { client ->
                client.soTimeout = 5_000
                val input = DataInputStream(client.getInputStream())
                client.getOutputStream().write(byteArrayOf(5, 1, 0))
                input.readFully(ByteArray(2))
                client.getOutputStream().write(byteArrayOf(5, 1, 0, 1, 127, 0, 0, 1, 0, 80))
                input.readFully(ByteArray(10))
            }
            assertEquals(0, opens.get())
        } finally {
            forwarder.close()
            scope.cancel()
        }
    }

    @Test
    fun `clients past the cap are closed at once and the IO pool stays free`() {
        val serverSocket = ServerSocket(0, 100, InetAddress.getLoopbackAddress())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val forwarder = Socks5Forwarder(SSHClient(), serverSocket, scope) { _, _ -> error("unused") }
        Thread(forwarder::listen).apply { isDaemon = true; start() }
        // Each sends nothing, so its handler sits in a blocking read until the handshake timeout.
        val clients = List(64) { Socket(InetAddress.getLoopbackAddress(), serverSocket.localPort) }
        try {
            Thread.sleep(500)
            val ioTaskRan = CountDownLatch(1)
            scope.launch { ioTaskRan.countDown() }
            assertTrue(ioTaskRan.await(2, TimeUnit.SECONDS))
            Socket(InetAddress.getLoopbackAddress(), serverSocket.localPort).use { extra ->
                extra.soTimeout = 2_000
                assertEquals(-1, extra.getInputStream().read())
            }
        } finally {
            clients.forEach { it.close() }
            forwarder.close()
            scope.cancel()
        }
    }
}
