package io.github.lordofpolls.shellwave.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One test per branch of [parseQuickConnect]: user present or absent, port present, absent or
 * invalid, and the blank and host-less rejections.
 */
class QuickConnectTest {

    @Test
    fun `full form parses user, host and port`() {
        assertEquals(
            QuickConnectTarget("alice", "example.com", 2222),
            parseQuickConnect("alice@example.com:2222")
        )
    }

    @Test
    fun `missing user defaults to root`() {
        assertEquals(
            QuickConnectTarget("root", "example.com", 2222),
            parseQuickConnect("example.com:2222")
        )
    }

    @Test
    fun `missing port defaults to 22`() {
        assertEquals(
            QuickConnectTarget("alice", "example.com", 22),
            parseQuickConnect("alice@example.com")
        )
    }

    @Test
    fun `missing both user and port uses both defaults`() {
        assertEquals(
            QuickConnectTarget("root", "example.com", 22),
            parseQuickConnect("example.com")
        )
    }

    @Test
    fun `a non-numeric port falls back to 22`() {
        assertEquals(
            QuickConnectTarget("alice", "example.com", 22),
            parseQuickConnect("alice@example.com:not-a-port")
        )
    }

    @Test
    fun `blank user before the at-sign falls back to root`() {
        assertEquals(
            QuickConnectTarget("root", "example.com", 22),
            parseQuickConnect("@example.com")
        )
    }

    @Test
    fun `blank input returns null`() {
        assertNull(parseQuickConnect(""))
        assertNull(parseQuickConnect("   "))
    }

    @Test
    fun `host-less input returns null`() {
        assertNull(parseQuickConnect("alice@"))
    }

    @Test
    fun `surrounding whitespace is trimmed`() {
        assertEquals(
            QuickConnectTarget("alice", "example.com", 22),
            parseQuickConnect("  alice@example.com  ")
        )
    }

    @Test
    fun `a bare IPv6 literal is all host`() {
        assertEquals(QuickConnectTarget("root", "fe80::1", 22), parseQuickConnect("fe80::1"))
        assertEquals(QuickConnectTarget("alice", "2001:db8::22", 22), parseQuickConnect("alice@2001:db8::22"))
    }

    @Test
    fun `a bracketed IPv6 literal can carry a port`() {
        assertEquals(QuickConnectTarget("root", "[fe80::1]", 2222), parseQuickConnect("[fe80::1]:2222"))
        assertEquals(QuickConnectTarget("root", "[fe80::1]", 22), parseQuickConnect("[fe80::1]"))
    }

    @Test
    fun `pasted SSH commands and addresses are understood`() {
        mapOf(
            "ssh sam@host" to 22,
            "ssh sam@host:2252" to 2252,
            "ssh sam@host -p 2252" to 2252,
            "ssh -p 2252 sam@host" to 2252,
            "ssh -p2252 sam@host" to 2252,
            "ssh -l sam host" to 22,
            "ssh://sam@host:2252" to 2252,
            "ssh://sam@host:2252/" to 2252,
            "sam@ host" to 22,
            "sam @host" to 22,
            "sam @ host" to 22,
        ).forEach { (text, port) ->
            assertEquals(text, QuickConnectTarget("sam", "host", port), parseQuickConnect(text))
        }
    }

    @Test
    fun `anything more than an address is refused`() {
        listOf(
            "ssh -i key sam@host",
            "ssh -J jump sam@host",
            "ssh sam@host uptime",
            "ssh -p sam@host",
            "ssh sam@host -p",
            "ssh -l",
            "sam@host -p 2252",
            "my host",
            "ssh://sam:secret@host",
            "ssh://sam@host/path",
            "sam@host:0",
            "sam@host:65536",
            "sam@host:99999999999",
            "sam@host:-1",
            "ssh -p 70000 sam@host",
        ).forEach { assertNull(it, parseQuickConnect(it)) }
    }

    @Test
    fun `the last at sign splits the user from the host`() {
        assertEquals(QuickConnectTarget("sam@corp.example", "host", 22), parseQuickConnect("sam@corp.example@host"))
    }

    @Test
    fun `the ssh prefix matches in any case`() {
        val expected = QuickConnectTarget("sam", "host", 22)
        listOf("SSH://sam@host", "Ssh sam@host").forEach { assertEquals(it, expected, parseQuickConnect(it)) }
    }

    @Test
    fun `ssh on its own is a host`() {
        assertEquals(QuickConnectTarget("root", "ssh", 22), parseQuickConnect("ssh"))
    }

    @Test
    fun `only an attempt at an address looks like one`() {
        listOf("sam@", "ssh host", "ssh://host").forEach { assertTrue(it, looksLikeAddress(it)) }
        listOf("", "ssh", "sshbox", "my server", "host:22").forEach { assertFalse(it, looksLikeAddress(it)) }
    }
}
