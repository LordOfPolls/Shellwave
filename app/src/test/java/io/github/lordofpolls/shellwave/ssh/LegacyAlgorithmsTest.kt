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

/** Gets as far as algorithm negotiation: an ident and a KEXINIT, by default offering only what's switched off. */
private fun fakeServer(kex: String): ServerSocket {
    val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    thread(isDaemon = true) {
        server.accept().use { socket ->
            val payload = ByteArrayOutputStream()
            DataOutputStream(payload).run {
                writeByte(20)
                write(ByteArray(16))
                val lists = listOf(kex, "ssh-dss") +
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

private const val OLD_KEX = "diffie-hellman-group1-sha1"
private const val NO_OVERLAP = "The server and Shellwave have no SSH algorithms in common."

private fun failureFrom(
    targetAllows: Boolean,
    jumpAllows: Boolean? = null,
    kex: String = OLD_KEX,
    hostId: Long? = 1,
): Pair<Throwable, ConnectionSpec> =
    fakeServer(kex).use { server ->
        val password = AuthMethod.Password("p")
        val hops = listOfNotNull(
            jumpAllows?.let { ProxyHop("127.0.0.1", server.localPort, "u", password, 2, allowLegacyAlgorithms = it) },
        )
        val chain = ProxyChain()
        val failure = runCatching {
            connectChainAndAuthenticate(
                chain, newSshClient(chain, targetAllows), hops, "127.0.0.1", server.localPort, "u", password,
                rejectAll,
            )
        }.exceptionOrNull()!!
        failure to ConnectionSpec(
            "127.0.0.1", server.localPort, "u", password, hostId,
            proxyHops = hops, allowLegacyAlgorithms = targetAllows,
        )
    }

private fun at(hop: Int) = ConnectProgressInfo(hop, ConnectStep.CONNECTING, emptyList(), 0)

class LegacyAlgorithmsTest {

    @Test
    fun `an old server is explained and not retried`() {
        val (e, spec) = failureFrom(targetAllows = false)

        assertEquals(
            "The server only offers old algorithms. Turn on \"$ADVICE\" for that host to connect.",
            describeConnectFailure(e, spec, null),
        )
        assertTrue(connectFailureInfo(e, spec, null).body.contains(ADVICE))
        assertTrue(needsUserAction(e))
    }

    @Test
    fun `an unrelated mismatch gets no advice and none of the server's text`() {
        val hostile = "made-up] and [$OLD_KEX" + "x".repeat(2_000)
        val (e, spec) = failureFrom(targetAllows = false, kex = hostile)
        val info = connectFailureInfo(e, spec, null)

        assertEquals(NO_OVERLAP, describeConnectFailure(e, spec, null))
        assertEquals(NO_OVERLAP, info.body)
        assertEquals(
            "net.schmizz.sshj.transport.TransportException: Unable to reach a settlement of KeyExchangeAlgorithms",
            info.details,
        )
        assertTrue(needsUserAction(e))
    }

    @Test
    fun `no advice once the switch is on`() {
        // Offers a removed host key, but the key exchange is what fails and the switch can't fix that.
        val (e, spec) = failureFrom(targetAllows = true, kex = "made-up")

        assertEquals(NO_OVERLAP, describeConnectFailure(e, spec, null))
    }

    @Test
    fun `quick connect is told to save the host first`() {
        val (e, spec) = failureFrom(targetAllows = false, hostId = null)

        assertTrue(describeConnectFailure(e, spec, null).contains("Save this host and turn on \"$ADVICE\" there"))
    }

    @Test
    fun `a jump host answers to its own switch and is named`() {
        val (e, spec) = failureFrom(targetAllows = true, jumpAllows = false, hostId = null)

        val message = describeConnectFailure(e, spec, at(0))
        assertTrue(message.startsWith("Jump host 127.0.0.1 only offers"))
        assertTrue(message.contains("for that host"))
    }

    @Test
    fun `a jump host with the switch on negotiates whatever the target says`() {
        val (e, spec) = failureFrom(targetAllows = false, jumpAllows = true)

        assertFalse(describeConnectFailure(e, spec, at(0)).contains("algorithms"))
        assertFalse(e.message.orEmpty().startsWith("Unable to reach a settlement"))
    }
}
