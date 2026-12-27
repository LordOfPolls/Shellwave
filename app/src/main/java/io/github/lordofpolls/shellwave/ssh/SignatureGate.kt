package io.github.lordofpolls.shellwave.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import java.io.IOException
import java.security.PrivateKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

private const val SIGN_CONFIRM_TIMEOUT_MS = 60_000L

enum class SignRefusal { NO_SCREEN, NO_FINGERPRINT, DECLINED, TIMED_OUT, CANCELLED }

/** An [IOException] because sshj's `putSig` only turns that into a clean `UserAuthException`; anything else kills the transport reader thread. */
class SignatureRefused(val reason: SignRefusal) : IOException("Signature refused: $reason")

data class SignPrompt(
    val title: String,
    val subtitle: String,
    val description: String? = null,
    val negativeLabel: String = "Cancel",
)

data class SignApproval(val gate: SignatureGate, val keyLabel: String)

internal class SignTarget(val owner: Any, val subtitle: String, val chain: ProxyChain)

/**
 * The blocking bridge, as in [KeyboardInteractiveGate], between sshj/agent IO threads that need a
 * signature and the foreground biometric prompt. [serve] runs only while MainActivity is started, so
 * with no screen [confirm] refuses at once rather than queueing a prompt nobody can see.
 */
@Singleton
class SignatureGate internal constructor(private val timeoutMs: Long) {
    @Inject
    constructor() : this(SIGN_CONFIRM_TIMEOUT_MS)

    private class Request(val owner: Any, val prompt: SignPrompt) {
        val result = CompletableDeferred<SignRefusal?>()
    }

    private val screens = AtomicInteger(0)
    private val inbox = Channel<Request>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap.newKeySet<Request>()

    suspend fun serve(prompter: suspend (SignPrompt) -> Boolean, canAsk: () -> Boolean = { true }) {
        screens.incrementAndGet()
        try {
            for (request in inbox) {
                if (request.result.isCompleted) continue
                // The prompt would only fail, and read as the user refusing.
                if (!canAsk()) {
                    request.result.complete(SignRefusal.NO_FINGERPRINT)
                    continue
                }
                coroutineScope {
                    val prompting = launch {
                        val approved = prompter(request.prompt)
                        // The prompter may swallow cancellation into "not approved"; leaving the
                        // screen must read as CANCELLED, not as the user refusing.
                        ensureActive()
                        request.result.complete(if (approved) null else SignRefusal.DECLINED)
                    }
                    // Dismissed from here, on serve's (main) thread, not whichever thread completed
                    // the result: BiometricPrompt's cancel touches the FragmentManager.
                    val dismiss = launch {
                        request.result.join()
                        prompting.cancel()
                    }
                    prompting.join()
                    dismiss.cancel()
                }
            }
        } finally {
            screens.decrementAndGet()
            pending.forEach { it.result.complete(SignRefusal.CANCELLED) }
        }
    }

    /** Blocks the calling IO thread. Null means approved. */
    fun confirm(owner: Any, prompt: SignPrompt): SignRefusal? {
        if (screens.get() == 0) return SignRefusal.NO_SCREEN
        val request = Request(owner, prompt)
        pending.add(request)
        try {
            inbox.trySend(request)
            if (screens.get() == 0) request.result.complete(SignRefusal.NO_SCREEN)
            return runBlocking {
                val answered = withTimeoutOrNull(timeoutMs) { request.result.join() } != null
                if (!answered) request.result.complete(SignRefusal.TIMED_OUT)
                request.result.await()
            }
        } catch (_: InterruptedException) {
            // sshj interrupts its reader thread when the transport dies mid-prompt.
            Thread.currentThread().interrupt()
            return SignRefusal.CANCELLED
        } finally {
            // Unconditionally, or an interrupted caller leaves its prompt on screen with nobody waiting.
            request.result.complete(SignRefusal.CANCELLED)
            pending.remove(request)
        }
    }

    /** Releases every thread blocked in [confirm] for [owner], so closing a session strands none. */
    fun cancel(owner: Any) {
        pending.filter { it.owner === owner }.forEach { it.result.complete(SignRefusal.CANCELLED) }
    }
}

/** Only [KeyProvider.getPrivate] asks: sshj's PK_OK probe calls `getPublic`, and `getPrivate` once per signed request. */
internal fun gatedKeyProvider(provider: KeyProvider, confirm: () -> SignRefusal?): KeyProvider =
    object : KeyProvider by provider {
        override fun getPrivate(): PrivateKey {
            confirm()?.let { throw SignatureRefused(it) }
            return provider.private
        }
    }

internal fun KeyProvider.gatedBy(approval: SignApproval?, target: SignTarget): KeyProvider =
    if (approval == null) {
        this
    } else {
        gatedKeyProvider(this) {
            target.chain.prompting {
                approval.gate.confirm(target.owner, SignPrompt("Sign in with ${approval.keyLabel}?", target.subtitle))
            }
        }
    }

internal fun AuthMethod.signApprovalOrNull(): SignApproval? =
    when (this) {
        is AuthMethod.PrivateKey -> signApproval
        is AuthMethod.HardwareKey -> signApproval
        is AuthMethod.Password, is AuthMethod.KeyboardInteractive -> null
    }

internal fun signApprovalsOf(authMethod: AuthMethod, hops: List<ProxyHop>): List<SignApproval> =
    (listOf(authMethod) + hops.map { it.authMethod }).mapNotNull { it.signApprovalOrNull() }

internal fun Throwable.signRefusal(): SignRefusal? =
    generateSequence(this) { it.cause }.take(10).filterIsInstance<SignatureRefused>().firstOrNull()?.reason
