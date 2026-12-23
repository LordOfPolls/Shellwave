package io.github.lordofpolls.shellwave.ssh

import net.schmizz.keepalive.KeepAliveProvider
import org.junit.Assert.assertSame
import org.junit.Test

class SshClientConfigTest {
    /** DefaultConfig's HEARTBEAT only sends IGNORE, so a dead connection is never noticed. */
    @Test
    fun `keepalives expect a reply`() = assertSame(KeepAliveProvider.KEEP_ALIVE, sshConfig().keepAliveProvider)
}
