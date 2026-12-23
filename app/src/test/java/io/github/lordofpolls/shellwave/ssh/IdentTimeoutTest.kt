package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.security.PublicKey
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

class IdentTimeoutTest {
    private val rejectAll = object : HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: PublicKey) = false
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
    }

    @Test
    fun `a server that accepts and stays silent fails the attempt`() {
        ServerSocket(0).use { server ->
            val chain = ProxyChain()
            val connecting = CompletableFuture.runAsync {
                connectAndAuthenticate(
                    newSshClient(chain), "127.0.0.1", server.localPort, "u", AuthMethod.Password("p"), rejectAll,
                    SignTarget(Any(), "t", chain), identTimeoutMs = 500,
                )
            }
            try {
                val e = assertThrows(ExecutionException::class.java) { connecting.get(5, TimeUnit.SECONDS) }
                assertTrue(e.cause is IOException)
            } finally {
                chain.disconnect()
            }
        }
    }

    @Test
    fun `a tunnel channel is built with the read timeout, which is then restored`() {
        var atCreation = -1
        val ssh = object : SSHClient() {
            override fun newDirectConnection(hostname: String, port: Int): DirectConnection {
                atCreation = transport.config.channelReadTimeoutMs
                return DirectConnection(connection, hostname, port)
            }
        }
        ssh.openTunnel("h", 22, readTimeoutMs = 500)
        assertEquals(500, atCreation)
        assertEquals(0, ssh.transport.config.channelReadTimeoutMs)
    }
}
