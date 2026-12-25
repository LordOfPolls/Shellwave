package io.github.lordofpolls.shellwave.ssh

import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.Config
import net.schmizz.sshj.DefaultConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SshClientConfigTest {
    /** DefaultConfig's HEARTBEAT only sends IGNORE, so a dead connection is never noticed. */
    @Test
    fun `keepalives expect a reply`() = assertSame(KeepAliveProvider.KEEP_ALIVE, sshConfig().keepAliveProvider)

    private fun names(config: Config) = listOf(
        config.keyExchangeFactories.map { it.name },
        config.keyAlgorithms.map { it.name },
        config.cipherFactories.map { it.name },
        config.macFactories.map { it.name },
        config.compressionFactories.map { it.name },
    )

    @Test
    fun `legacy switch on leaves sshj's defaults as they were`() =
        assertEquals(names(DefaultConfig()), names(sshConfig(allowLegacy = true)))

    @Test
    fun `legacy switch off removes only the broken algorithms, in order`() {
        val removed = setOf(
            "diffie-hellman-group1-sha1",
            "ssh-dss", "ssh-dss-cert-v01@openssh.com",
            "arcfour", "arcfour128", "arcfour256",
            "hmac-md5", "hmac-md5-96", "hmac-md5-etm@openssh.com", "hmac-md5-96-etm@openssh.com",
        )
        val stock = names(DefaultConfig())

        assertEquals(stock.map { list -> list.filterNot { it in removed } }, names(sshConfig()))
        assertEquals(removed, stock.flatten().toSet() - names(sshConfig()).flatten().toSet())
        assertEquals(removed, LEGACY_ALGORITHMS)
        // Catches an sshj upgrade adding another variant the fixed set doesn't name.
        assertEquals(emptyList<String>(), names(sshConfig()).flatten().filter { "arcfour" in it || "md5" in it || "dss" in it })
    }
}
