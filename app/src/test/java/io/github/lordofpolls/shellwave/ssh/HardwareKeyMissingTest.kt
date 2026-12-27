package io.github.lordofpolls.shellwave.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareKeyMissingTest {
    @Test
    fun onlyANullAliasOrAnAbsentEntryIsMissing() {
        assertTrue(isHardwareKeyMissing(null, null))
        assertTrue(isHardwareKeyMissing("a", Result.success(null)))
        assertFalse(isHardwareKeyMissing("a", Result.success(HardwareKeyLevel.STRONGBOX)))
        assertFalse(isHardwareKeyMissing("a", Result.failure(IllegalStateException())))
        assertFalse(isHardwareKeyMissing("a", null))
    }

    @Test
    fun onlyAMissingKeyIsReportedAsLost() {
        assertEquals(
            "The hardware key \"k\" was lost when Shellwave was removed or moved to another phone. Replace it on the Keys screen.",
            unusableHardwareKeyMessage("k", "a", Result.success(null)),
        )
        val unreadable = "Android's key storage couldn't be read, so the hardware key \"k\" can't be used right now. Try again in a moment."
        assertEquals(unreadable, unusableHardwareKeyMessage("k", "a", Result.failure(IllegalStateException())))
        assertEquals(unreadable, unusableHardwareKeyMessage("k", "a", Result.success(HardwareKeyLevel.STRONGBOX)))
    }
}
