package io.github.lordofpolls.shellwave.core.util

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionGateTest {
    private var launches = 0

    @After
    fun reset() = PermissionGate.answered(false)

    @Test
    fun aSecondAskJoinsThePendingPrompt() = runBlocking {
        val first = async(start = CoroutineStart.UNDISPATCHED) { PermissionGate.ask("a") { launches++ } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { PermissionGate.ask("a") { launches++ } }
        PermissionGate.answered(true)

        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(1, launches)
    }

    @Test
    fun anotherInstancesPromptIsNeitherWaitedForNorDoubled() = runBlocking {
        val first = async(start = CoroutineStart.UNDISPATCHED) { PermissionGate.ask("a") { launches++ } }

        assertFalse(PermissionGate.ask("b") { launches++ })
        assertEquals(1, launches)
        PermissionGate.answered(true)
        assertTrue(first.await())
    }

    @Test
    fun onlyTheLaunchingInstanceFinishingReleasesTheWait() = runBlocking {
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { PermissionGate.ask("a") { launches++ } }

        PermissionGate.release("b")
        yield()
        assertFalse(waiter.isCompleted)

        PermissionGate.release("a")
        assertFalse(waiter.await())
        val next = async(start = CoroutineStart.UNDISPATCHED) { PermissionGate.ask("b") { launches++ } }
        assertEquals(2, launches)
        PermissionGate.answered(true)
        assertTrue(next.await())
    }
}
