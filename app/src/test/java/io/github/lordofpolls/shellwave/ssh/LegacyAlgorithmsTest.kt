package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.PublicKey
import kotlin.concurrent.thread

private const val ADVICE = "Allow legacy algorithms"

private val rejectAll = object : HostKeyVerifier {
    override fun verify(hostname: String, port: Int, key: PublicKey) = false
    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
}

/** Gets as far as algorithm negotiation: an ident and a KEXINIT offering only what's switched off. */
private fun legacyOnlyServer(): ServerSocket {
    val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    thread(isDaemon = true) {
        server.accept().use { socket ->
            val payload = ByteArrayOutputStream()
            DataOutputStream(payload).run {
                writeByte(20)
                write(ByteArray(16))
                val lists = listOf("diffie-hellman-group1-sha1", "ssh-dss") +
                    listOf("aes128-ctr", "hmac-md5", "none").flatMap { listOf(it, it) } + listOf("", "")
                lists.forEach {
                    writeInt(it.length)
                    writeBytes(it)
                }
                writeByte(0)
                writeInt(0)
            }
            val padding = 16 - (payload.size() + 5) % 8
            DataOutputStream(socket.getOutputStream()).run {
                writeBytes("SSH-2.0-old\r\n")
                writeInt(1 + payload.size() + padding)
                writeByte(padding)
                write(payload.toByteArray())
                write(ByteArray(padding))
                flush()
            }
            socket.soTimeout = 1_000
            runCatching { while (socket.getInputStream().read() >= 0) {} }
        }
    }
    return server
}

private fun failureFrom(targetAllows: Boolean, jumpAllows: Boolean? = null): Pair<Throwable, ConnectionSpec> =
    legacyOnlyServer().use { server ->
        val password = AuthMethod.Password("p")
        val hops = listOfNotNull(
            jumpAllows?.let { ProxyHop("127.0.0.1", server.localPort, "u", password, allowLegacyAlgorithms = it) },
        )
        val chain = ProxyChain()
        val failure = runCatching {
            connectChainAndAuthenticate(
                chain, newSshClient(chain, targetAllows), hops, "127.0.0.1", server.localPort, "u", password,
                rejectAll,
            )
        }.exceptionOrNull()!!
        failure to ConnectionSpec(
            "127.0.0.1", server.localPort, "u", password, null,
            proxyHops = hops, allowLegacyAlgorithms = targetAllows,
        )
    }

private fun at(hop: Int) = ConnectProgressInfo(hop, ConnectStep.CONNECTING, emptyList(), 0)

class LegacyAlgorithmsTest {

    @Test
    fun `an old server is explained and not retried`() {
        val (e, spec) = failureFrom(targetAllows = false)

        assertTrue(describeConnectFailure(e, spec, null).startsWith("The server only offers old algorithms."))
        assertTrue(connectFailureInfo(e, spec, null).body.contains(ADVICE))
        assertTrue(needsUserAction(e))
    }

    @Test
    fun `no advice once the switch is on`() {
        val (e, spec) = failureFrom(targetAllows = true)

        assertFalse(describeConnectFailure(e, spec, null).contains(ADVICE))
    }

    @Test
    fun `a jump host answers to its own switch and is named`() {
        val (e, spec) = failureFrom(targetAllows = true, jumpAllows = false)

        assertTrue(describeConnectFailure(e, spec, at(0)).startsWith("Jump host 127.0.0.1 only offers"))
    }

    @Test
    fun `a jump host with the switch on negotiates whatever the target says`() {
        val (e, spec) = failureFrom(targetAllows = false, jumpAllows = true)

        assertEquals(e.message, describeConnectFailure(e, spec, at(0)))
        assertFalse(e.message.orEmpty().startsWith("Unable to reach a settlement"))
    }
}
