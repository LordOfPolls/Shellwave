package io.github.lordofpolls.shellwave.feature.host

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SshConfigImportTest {
    private fun entry(alias: String, jump: String? = null, credential: (suspend () -> Long?)? = { 1L }) =
        SshImportEntry(alias, "$alias.example", 22, "polls", jump, credential)

    @Test
    fun linksJumpHostsAndSaysWhichItCouldNot() = runBlocking {
        val hosts = InMemoryHostDao()

        val summary =
            importSshEntries(
                listOf(entry("web", jump = "bastion"), entry("bastion"), entry("db", jump = "gone")),
                hosts,
            )

        val byLabel = hosts.rows.values.associateBy { it.label }
        assertEquals(byLabel.getValue("bastion").id, byLabel.getValue("web").proxyJumpHostId)
        assertNull(byLabel.getValue("db").proxyJumpHostId)
        assertTrue(summary.single { "gone" in it }.contains("connect directly"))
    }

    @Test
    fun anEntryWithoutACredentialIsSkipped() = runBlocking {
        val hosts = InMemoryHostDao()

        val summary = importSshEntries(listOf(entry("web", credential = null)), hosts)

        assertTrue(hosts.rows.isEmpty())
        assertEquals(listOf("web: skipped - no credential chosen"), summary)
    }

    @Test
    fun aFailedSealReachesTheCallerSoTheTransactionRollsBack() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                importSshEntries(listOf(entry("web", credential = { error("keystore") })), InMemoryHostDao())
            }
        }
    }
}
