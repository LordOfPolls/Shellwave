package io.github.lordofpolls.shellwave.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class UriFileTransferTest {
    @Test
    fun overwriteTruncates() = assertEquals("wt", openMode(append = false))

    @Test
    fun appendDoesNotTruncate() = assertEquals("wa", openMode(append = true))

    @Test
    fun failedStat_isNotVerified() = assertNotNull(uploadVerificationError(null, 10L))

    @Test
    fun failedStat_withUnknownSize_isNotVerified() = assertNotNull(uploadVerificationError(null, -1L))

    @Test
    fun sizeMismatch_isReported() = assertNotNull(uploadVerificationError(5L, 10L))

    @Test
    fun matchingSize_passes() = assertNull(uploadVerificationError(10L, 10L))

    @Test
    fun unknownSourceSize_passes() = assertNull(uploadVerificationError(10L, -1L))

    /** For classes whose constructor needs a Uri, which the JVM lacks. */
    private inline fun <reified T> unconstructed(): T {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
            .apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, T::class.java) as T
    }

    @Test
    fun directoryDownload_failsWithAnException() {
        val dest = unconstructed<UriDestFile>()
        assertThrows(IOException::class.java) { dest.getTargetDirectory("d") }
        assertThrows(IOException::class.java) { dest.getChild("d") }
    }
}
