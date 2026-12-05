package io.github.lordofpolls.shellwave.ssh

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BackgroundRefusalTest {
    private val approval = SignApproval(SignatureGate(), "laptop")
    private val plain = AuthMethod.PrivateKey("pem", null)
    private val gated = AuthMethod.PrivateKey("pem", null, signApproval = approval)

    private fun hop(auth: AuthMethod) = ProxyHop("jump", 22, "me", auth)

    @Test
    fun ungatedTargetAndHopsAreAllowed() {
        assertNull(backgroundRefusal("run", plain, listOf(hop(plain))))
    }

    @Test
    fun gatedTargetIsRefused() {
        assertNotNull(backgroundRefusal("run", gated, emptyList()))
    }

    @Test
    fun gatedHopIsRefused() {
        assertNotNull(backgroundRefusal("run", plain, listOf(hop(gated))))
    }

    @Test
    fun gatedHardwareKeyIsRefused() {
        assertNotNull(backgroundRefusal("run", AuthMethod.HardwareKey("a", "l", approval), emptyList()))
    }
}
