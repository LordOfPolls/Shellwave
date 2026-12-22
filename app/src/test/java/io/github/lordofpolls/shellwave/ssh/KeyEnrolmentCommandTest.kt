package io.github.lordofpolls.shellwave.ssh

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeyEnrolmentCommandTest {
    @get:Rule val home = TemporaryFolder()

    private val key = "ssh-ed25519 AAAAC3Nza Dan's server key"

    private fun enrol(seed: String?, key: String = this.key): String {
        val file = File(home.root, ".ssh/authorized_keys")
        if (seed != null) {
            file.parentFile!!.mkdirs()
            file.writeText(seed)
        }
        val process =
            ProcessBuilder("/bin/sh", "-c", enrolmentCommand(key))
                .redirectErrorStream(true)
                .apply {
                    environment()["HOME"] = home.root.path
                    environment()["LC_ALL"] = "C.UTF-8"
                }
                .start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        assertTrue(output, ENROLMENT_OK_MARKER in output)
        assertFalse(output, ENROLMENT_FAIL_MARKER in output)
        return file.readText()
    }

    @Test fun missingFile() = assertEquals("$key\n", enrol(null))

    @Test fun emptyFile() = assertEquals("$key\n", enrol(""))

    @Test fun newlineTerminated() = assertEquals("ssh-rsa AAA a@b\n$key\n", enrol("ssh-rsa AAA a@b\n"))

    @Test fun unterminated() = assertEquals("ssh-rsa AAA a@b\n$key\n", enrol("ssh-rsa AAA a@b"))

    @Test fun unterminatedMultibyte() =
        assertEquals("ssh-rsa AAA user@café\n$key\n", enrol("ssh-rsa AAA user@café"))

    @Test fun alreadyPresent() = assertEquals("$key\nssh-rsa AAA a@b\n", enrol("$key\nssh-rsa AAA a@b\n"))

    @Test fun dropsWhatFishAndCshExpandInsideQuotes() {
        assertEquals("ssh-ed25519 AAA '; echo hi #ab\n", enrol("", "ssh-ed25519 AAA \\'; echo hi #a!b"))
        assertFalse('!' in enrolmentCommand("a!b"))
    }

    @Test fun shapeSurvivesCshAndFish() {
        val match = Regex("sh -c '([^']*)' sh '.*'", RegexOption.DOT_MATCHES_ALL).matchEntire(enrolmentCommand(key))
        assertNotNull(match)
        assertFalse('\n' in match!!.groupValues[1])
    }
}
