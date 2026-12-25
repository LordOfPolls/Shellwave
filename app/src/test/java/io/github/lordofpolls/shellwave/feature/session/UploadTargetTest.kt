package io.github.lordofpolls.shellwave.feature.session

import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.sftp.Response.StatusCode
import net.schmizz.sshj.sftp.SFTPException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UploadTargetTest {
    private fun resolve(typed: String, existing: Set<String>, directories: Set<String>) = runBlocking {
        resolveUploadTarget(typed, "a.txt") { path ->
            if (path.endsWith("/.") && path.removeSuffix("/.") !in directories) Result.failure(SFTPException(StatusCode.FAILURE, "Failure"))
            else Result.success(path.removeSuffix("/.") in existing)
        }.getOrThrow()
    }

    @Test
    fun `a check that fails for another reason is a failure, not a file`() = runBlocking {
        val target = resolveUploadTarget("/srv", "a.txt") { path ->
            if (path.endsWith("/.")) Result.failure(IOException("timed out")) else Result.success(true)
        }
        assertTrue(target.isFailure)
    }

    @Test
    fun `a home-relative directory is expanded before it is checked`() {
        assertEquals(UploadTarget("./up/a.txt", exists = false), resolve("~/up", setOf("./up"), setOf("./up")))
    }

    @Test
    fun `an existing directory targets the file inside it`() {
        assertEquals(UploadTarget("/srv/a.txt", exists = false), resolve("/srv", setOf("/srv"), setOf("/srv")))
        assertEquals(
            UploadTarget("/srv/a.txt", exists = true),
            resolve("/srv", setOf("/srv", "/srv/a.txt"), setOf("/srv")),
        )
    }

    @Test
    fun `a file or a new path is used as typed`() {
        assertEquals(UploadTarget("/srv/b", exists = true), resolve("/srv/b", setOf("/srv/b"), emptySet()))
        assertEquals(UploadTarget("/srv/new", exists = false), resolve("/srv/new", emptySet(), emptySet()))
    }
}
