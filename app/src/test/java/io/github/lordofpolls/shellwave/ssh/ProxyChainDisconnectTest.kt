package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.PublicKey
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Every blocking call runs off the test thread, so a regression fails on a timeout instead of hanging. */
class ProxyChainDisconnectTest {
    private val rejectAll = object : HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: PublicKey) = false
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
    }

    private fun hop(port: Int) = ProxyHop("127.0.0.1", port, "u", AuthMethod.Password("p"))

    private fun connectAsync(
        chain: ProxyChain,
        port: Int,
        hops: List<ProxyHop>,
        ssh: SSHClient = newSshClient(chain),
    ): CompletableFuture<Void> = CompletableFuture.runAsync {
        connectChainAndAuthenticate(chain, ssh, hops, "127.0.0.1", port, "u", AuthMethod.Password("p"), rejectAll)
    }

    private fun CompletableFuture<*>.assertFailsWithIOException() {
        val e = assertThrows(ExecutionException::class.java) { get(5, TimeUnit.SECONDS) }
        assertTrue(e.cause is IOException)
    }

    private fun hopsFor(port: Int) = listOf(emptyList(), listOf(hop(port)))

    @Test(timeout = 20_000)
    fun disconnectedChainNeverDials() {
        ServerSocket(0).use { server ->
            server.soTimeout = 200
            for (hops in hopsFor(server.localPort)) {
                val chain = ProxyChain().also { it.disconnect() }
                connectAsync(chain, server.localPort, hops).assertFailsWithIOException()
            }
            assertThrows(SocketTimeoutException::class.java) { server.accept() }
        }
    }

    /** [serve] runs against the accepted socket; the chain is torn down once it signals the client is stuck. */
    private fun disconnectMidConnect(hops: Boolean, serve: (Socket, CountDownLatch) -> Unit) {
        ServerSocket(0).use { server ->
            val chain = ProxyChain()
            val stuck = CountDownLatch(1)
            Thread { server.accept().use { serve(it, stuck); Thread.sleep(10_000) } }
                .apply { isDaemon = true }.start()
            val connecting = connectAsync(chain, server.localPort, if (hops) listOf(hop(server.localPort)) else emptyList())
            assertTrue(stuck.await(5, TimeUnit.SECONDS))
            CompletableFuture.runAsync { chain.disconnect() }.get(5, TimeUnit.SECONDS)
            connecting.assertFailsWithIOException()
        }
    }

    @Test(timeout = 20_000)
    fun disconnectStopsAttemptWaitingForServerBanner() {
        for (hops in listOf(false, true)) disconnectMidConnect(hops) { _, stuck -> stuck.countDown() }
    }

    @Test(timeout = 20_000)
    fun disconnectStopsAttemptWaitingInKeyExchange() {
        for (hops in listOf(false, true)) {
            disconnectMidConnect(hops) { socket, stuck ->
                socket.getOutputStream().apply { write("SSH-2.0-test\r\n".toByteArray()); flush() }
                val input = socket.getInputStream()
                // Past the client's ident line and into its KEXINIT, so it is waiting on ours.
                do { val b = input.read() } while (b != '\n'.code)
                assertTrue(input.read() >= 0)
                stuck.countDown()
            }
        }
    }

    @Test(timeout = 20_000)
    fun progressIsConnectingThenVerifyingOnceKeyExchangeStarts() {
        ServerSocket(0).use { server ->
            val chain = ProxyChain()
            val kexStarted = CountDownLatch(1)
            Thread {
                server.accept().use { socket ->
                    socket.getOutputStream().apply { write("SSH-2.0-test\r\n".toByteArray()); flush() }
                    val input = socket.getInputStream()
                    do { val b = input.read() } while (b != '\n'.code)
                    assertTrue(input.read() >= 0)
                    kexStarted.countDown()
                    Thread.sleep(10_000)
                }
            }.apply { isDaemon = true }.start()
            val seen = CopyOnWriteArrayList<Pair<Int, ConnectStep>>()
            val connecting = CompletableFuture.runAsync {
                connectChainAndAuthenticate(
                    chain, newSshClient(chain), listOf(hop(server.localPort)), "127.0.0.1", server.localPort,
                    "u", AuthMethod.Password("p"), rejectAll,
                ) { hop, step -> seen += hop to step }
            }
            assertTrue(kexStarted.await(5, TimeUnit.SECONDS))
            CompletableFuture.runAsync { chain.disconnect() }.get(5, TimeUnit.SECONDS)
            connecting.assertFailsWithIOException()
            assertEquals(listOf(0 to ConnectStep.CONNECTING, 0 to ConnectStep.VERIFYING), seen.distinct())
        }
    }

    @Test(timeout = 20_000)
    fun disconnectBeforeSocketExistsClosesTheLateSocket() {
        ServerSocket(0).use { server ->
            val chain = ProxyChain()
            val ssh = newSshClient(chain).apply {
                socketFactory = object : SocketFactory() {
                    override fun createSocket(): Socket {
                        chain.disconnect()
                        return Socket()
                    }
                    override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
                    override fun createSocket(host: String?, port: Int, a: java.net.InetAddress?, p: Int) =
                        throw UnsupportedOperationException()
                    override fun createSocket(a: java.net.InetAddress?, port: Int) = throw UnsupportedOperationException()
                    override fun createSocket(a: java.net.InetAddress?, port: Int, l: java.net.InetAddress?, p: Int) =
                        throw UnsupportedOperationException()
                }
            }
            val sawEof = CompletableFuture.supplyAsync { server.accept().use { it.getInputStream().read() } }
            connectAsync(chain, server.localPort, emptyList(), ssh).assertFailsWithIOException()
            assertEquals(-1, sawEof.get(5, TimeUnit.SECONDS))
        }
    }

    @Test(timeout = 20_000)
    fun connectTimeoutIsSet() {
        val port = ServerSocket(0).use { it.localPort }
        val ssh = newSshClient(ProxyChain())
        CompletableFuture.runAsync {
            connectAndAuthenticate(
                ssh, "127.0.0.1", port, "u", AuthMethod.Password("p"), rejectAll, SignTarget(Any(), "t", ProxyChain())
            )
        }.assertFailsWithIOException()
        assertEquals(CONNECT_TIMEOUT_MS, ssh.connectTimeout)
    }

    @Test(timeout = 20_000)
    fun disconnectFreesAThreadBlockedInAPromptAndClearsTheDialog() {
        val gate = KeyboardInteractiveGate()
        val chain = ProxyChain()
        val provider = (chain.guarded(AuthMethod.KeyboardInteractive(gate.newProvider())) as AuthMethod.KeyboardInteractive).provider
        val prompting = CompletableFuture.runAsync { provider.getResponse("code", false) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (gate.pending.value.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(gate.pending.value.isNotEmpty())
        CompletableFuture.runAsync { chain.disconnect() }.get(5, TimeUnit.SECONDS)
        assertThrows(ExecutionException::class.java) { prompting.get(5, TimeUnit.SECONDS) }
        assertTrue(gate.pending.value.isEmpty())
    }

    @Test(timeout = 20_000)
    fun promptOnAClosedChainThrowsWithoutRaisingADialog() {
        val gate = KeyboardInteractiveGate()
        val chain = ProxyChain().also { it.disconnect() }
        val provider = (chain.guarded(AuthMethod.KeyboardInteractive(gate.newProvider())) as AuthMethod.KeyboardInteractive).provider
        CompletableFuture.runAsync { provider.getResponse("code", false) }.assertFailsWithIOException()
        assertTrue(gate.pending.value.isEmpty())
    }

    @Test(timeout = 20_000)
    fun disconnectAsThePromptReturnsThrowsAndLeavesNoInterrupt() {
        val chain = ProxyChain()
        CompletableFuture.runAsync {
            assertThrows(IOException::class.java) { chain.prompting { chain.disconnect() } }
            assertFalse(Thread.currentThread().isInterrupted)
        }.get(5, TimeUnit.SECONDS)
    }

    @Test(timeout = 20_000)
    fun signatureOnAClosedChainIsNeverAsked() {
        val chain = ProxyChain().also { it.disconnect() }
        val keys = keyProviderFor(AuthMethod.PrivateKey(generateKeyPair(GeneratedKeyAlgorithm.ED25519, null).privateKeyPem, null))
            .gatedBy(SignApproval(SignatureGate(), "k"), SignTarget(Any(), "t", chain))
        val e = assertThrows(IOException::class.java) { keys.private }
        assertFalse(e is SignatureRefused)
    }

    @Test(timeout = 20_000)
    fun interruptedHostKeyPromptIsCleared() {
        val gate = HostVerificationGate()
        val reader = Thread {
            Thread.currentThread().interrupt()
            runCatching { gate.requestDecision(this, 0, "s", "h", "t", "f", isMismatch = false) }
        }.apply { isDaemon = true; start() }
        reader.join(5_000)
        assertFalse(reader.isAlive)
        assertTrue(gate.pending.value.isEmpty())
    }
}
