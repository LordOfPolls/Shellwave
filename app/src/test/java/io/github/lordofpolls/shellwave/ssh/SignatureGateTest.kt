package io.github.lordofpolls.shellwave.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey

class SignatureGateTest {
    private val prompt = SignPrompt("t", "s")

    private fun confirmAsync(gate: SignatureGate, owner: Any = Any()) =
        runBlockingAsync { gate.confirm(owner, prompt) }

    private fun <T> runBlockingAsync(block: () -> T) =
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { block() }

    private suspend fun awaitScreen(gate: SignatureGate) {
        while (gate.confirm(Any(), prompt) == SignRefusal.NO_SCREEN) delay(5)
    }

    /** [awaitScreen]'s probe is always the first prompt [serve] sees; approve it, then behave as [rest]. */
    private fun probeThen(rest: suspend () -> Boolean): suspend (SignPrompt) -> Boolean {
        var probed = false
        return { if (probed) rest() else { probed = true; true } }
    }

    @Test
    fun noScreenRefusesImmediately() {
        assertEquals(SignRefusal.NO_SCREEN, SignatureGate().confirm(Any(), prompt))
    }

    @Test
    fun approvedPromptReturnsNull() = runBlocking {
        val gate = SignatureGate()
        val serving = launch(Dispatchers.Default) { gate.serve({ true }) }
        awaitScreen(gate)
        assertNull(confirmAsync(gate).await())
        serving.cancelAndJoin()
    }

    @Test
    fun withNoFingerprintItRefusesAsSuchWithoutPrompting() = runBlocking {
        val gate = SignatureGate()
        val serving = launch(Dispatchers.Default) { gate.serve(prompter = { error("prompted") }, canAsk = { false }) }
        awaitScreen(gate)
        assertEquals(SignRefusal.NO_FINGERPRINT, confirmAsync(gate).await())
        assertTrue(needsUserAction(SignatureRefused(SignRefusal.NO_FINGERPRINT)))
        serving.cancelAndJoin()
    }

    @Test
    fun declinedPromptIsDeclined() = runBlocking {
        val gate = SignatureGate()
        val serving = launch(Dispatchers.Default) { gate.serve(probeThen { false }) }
        awaitScreen(gate)
        assertEquals(SignRefusal.DECLINED, confirmAsync(gate).await())
        serving.cancelAndJoin()
    }

    @Test
    fun unansweredPromptTimesOut() = runBlocking {
        val gate = SignatureGate(100)
        val serving = launch(Dispatchers.Default) { gate.serve(probeThen { awaitCancellation() }) }
        awaitScreen(gate)
        assertEquals(SignRefusal.TIMED_OUT, confirmAsync(gate).await())
        serving.cancelAndJoin()
    }

    @Test
    fun cancelReleasesABlockedConfirm() = runBlocking {
        val gate = SignatureGate()
        val prompting = CompletableDeferred<Unit>()
        val serving = launch(Dispatchers.Default) {
            gate.serve(probeThen { prompting.complete(Unit); awaitCancellation() })
        }
        awaitScreen(gate)
        val owner = Any()
        val blocked = confirmAsync(gate, owner)
        prompting.await()
        gate.cancel(owner)
        assertEquals(SignRefusal.CANCELLED, blocked.await())
        serving.cancelAndJoin()
    }

    @Test
    fun cancellingServeMidPromptReleasesConfirm() = runBlocking {
        val gate = SignatureGate()
        val prompting = CompletableDeferred<Unit>()
        val serving = launch(Dispatchers.Default) {
            gate.serve(probeThen { prompting.complete(Unit); awaitCancellation() })
        }
        awaitScreen(gate)
        val blocked = confirmAsync(gate)
        prompting.await()
        serving.cancelAndJoin()
        assertEquals(SignRefusal.CANCELLED, blocked.await())
        assertEquals(SignRefusal.NO_SCREEN, gate.confirm(Any(), prompt))
    }

    @Test
    fun leavingTheScreenMidPromptIsCancelledEvenIfThePrompterSwallowsIt() = runBlocking {
        val gate = SignatureGate()
        val prompting = CompletableDeferred<Unit>()
        val serving = launch(Dispatchers.Default) {
            gate.serve(probeThen { prompting.complete(Unit); runCatching { awaitCancellation() }.isSuccess })
        }
        awaitScreen(gate)
        val blocked = confirmAsync(gate)
        prompting.await()
        serving.cancelAndJoin()
        assertEquals(SignRefusal.CANCELLED, blocked.await())
    }

    @Test
    fun interruptingABlockedConfirmDismissesItsPrompt() = runBlocking {
        val gate = SignatureGate()
        val prompting = CompletableDeferred<Unit>()
        val dismissed = CompletableDeferred<Unit>()
        val serving = launch(Dispatchers.Default) {
            gate.serve(probeThen {
                prompting.complete(Unit)
                try { awaitCancellation() } finally { dismissed.complete(Unit) }
            })
        }
        awaitScreen(gate)
        var result: SignRefusal? = null
        val caller = Thread { result = gate.confirm(Any(), prompt) }.apply { start() }
        prompting.await()
        caller.interrupt()
        caller.join(5_000)
        assertEquals(SignRefusal.CANCELLED, result)
        withTimeout(5_000) { dismissed.await() }
        serving.cancelAndJoin()
    }

    private class FakeProvider : KeyProvider {
        private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        var privateCalls = 0
        var publicCalls = 0
        override fun getPrivate(): PrivateKey { privateCalls++; return pair.private }
        override fun getPublic(): PublicKey { publicCalls++; return pair.public }
        override fun getType(): KeyType = KeyType.ED25519
    }

    @Test
    fun gatedProviderOnlyConsultsOnGetPrivate() {
        val inner = FakeProvider()
        var asked = 0
        val gated = gatedKeyProvider(inner) { asked++; null }

        gated.public
        gated.type
        assertEquals(0, asked)
        gated.private
        gated.private
        assertEquals(2, asked)
        assertEquals(2, inner.privateCalls)
    }

    @Test
    fun gatedProviderRefusalIsAnIoExceptionAndSkipsTheKey() {
        val inner = FakeProvider()
        val gated = gatedKeyProvider(inner) { SignRefusal.DECLINED }

        val thrown = assertThrows(SignatureRefused::class.java) { gated.private }
        assertTrue(thrown is IOException)
        assertEquals(0, inner.privateCalls)
    }
}
