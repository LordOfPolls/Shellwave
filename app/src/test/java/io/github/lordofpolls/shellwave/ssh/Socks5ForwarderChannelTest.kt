package io.github.lordofpolls.shellwave.ssh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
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
}
