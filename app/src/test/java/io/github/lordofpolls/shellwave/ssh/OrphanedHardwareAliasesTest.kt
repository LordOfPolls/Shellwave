package io.github.lordofpolls.shellwave.ssh

import org.junit.Assert.assertEquals
import org.junit.Test

class OrphanedHardwareAliasesTest {
    @Test
    fun sweepsOnlyUnreferencedHardwareAliasesFromEarlierProcesses() {
        val start = 1_000L
        val orphans = orphanedHardwareAliases(
            mapOf(
                "ssh_hw_orphan" to 500L,
                "ssh_hw_live" to 500L,
                "ssh_hw_being_generated" to 1_500L,
                "ssh_hw_undated" to null,
                "vault_default" to 500L,
            ),
            referencedAliases = setOf("ssh_hw_live"),
            processStartMillis = start,
        )
        assertEquals(listOf("ssh_hw_orphan"), orphans)
    }
}
