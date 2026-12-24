package io.github.lordofpolls.shellwave.feature.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveConflictPromptTest {
    @Test
    fun `a mismatch after our own failed save is not blamed on the server`() {
        val prompt = saveConflictPrompt("a.conf", lastSaveFailed = true)

        assertFalse(prompt.title.contains("changed on the server"))
        assertFalse(prompt.offerReload)
    }

    @Test
    fun `a mismatch with no failed save offers a reload`() {
        val prompt = saveConflictPrompt("a.conf", lastSaveFailed = false)

        assertTrue(prompt.title.contains("changed on the server"))
        assertTrue(prompt.offerReload)
    }
}
