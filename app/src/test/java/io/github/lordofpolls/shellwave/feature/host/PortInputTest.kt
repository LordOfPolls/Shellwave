package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.entities.PortForwardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PortInputTest {
    @Test
    fun onlyRealPortNumbersParse() {
        assertEquals(1, parsePortOrNull("1"))
        assertEquals(65535, parsePortOrNull("65535"))
        listOf("0", "-1", "65536", "", "22a").forEach { assertNull(it, parsePortOrNull(it)) }
    }

    @Test
    fun onlyARemoteForwardMayAskForPortZero() {
        assertEquals(0, parseBindPortOrNull("0", PortForwardType.REMOTE))
        assertNull(parseBindPortOrNull("0", PortForwardType.LOCAL))
        assertNull(parseBindPortOrNull("0", PortForwardType.DYNAMIC))
        assertEquals(22, parseBindPortOrNull("22", PortForwardType.LOCAL))
        assertNull(parseBindPortOrNull("65536", PortForwardType.REMOTE))
    }
}
