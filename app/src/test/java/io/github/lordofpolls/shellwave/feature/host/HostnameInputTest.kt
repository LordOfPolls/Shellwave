package io.github.lordofpolls.shellwave.feature.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostnameInputTest {

    private fun split(hostname: String) = AddressFields(hostname, "2000", "me").split()

    @Test
    fun `a pasted address fills the fields it names`() {
        assertEquals(AddressFields("host", "2252", "sam"), split("sam@host:2252"))
        assertEquals(AddressFields("host", "2252", "sam"), split("ssh -p 2252 sam@host"))
    }

    @Test
    fun `port and username are kept when the text names none`() {
        assertEquals(AddressFields("host", "2000", "me"), split("ssh host"))
        assertEquals(AddressFields("host", "2000", "me"), split("@host"))
        assertEquals(AddressFields("host", "2000", "root"), split("root@host"))
        assertEquals(AddressFields("host", "22", "me"), split("ssh://host:22"))
    }

    @Test
    fun `a plain hostname or IPv6 literal is left as typed`() {
        listOf("example.com", " example.com ", "fe80::1", "[fe80::1]:22", "host:2222").forEach {
            assertEquals(AddressFields(it, "2000", "me"), split(it))
            assertFalse(isUnreadableAddress(it))
        }
    }

    @Test
    fun `an unreadable address is left in place and flagged`() {
        assertEquals(AddressFields("ssh -i key sam@host", "2000", "me"), split("ssh -i key sam@host"))
        assertTrue(isUnreadableAddress("ssh -i key sam@host"))
        assertTrue(isUnreadableAddress("sam@"))
    }
}
