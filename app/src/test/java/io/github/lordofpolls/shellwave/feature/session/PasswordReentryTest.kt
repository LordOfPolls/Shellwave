package io.github.lordofpolls.shellwave.feature.session

import io.github.lordofpolls.shellwave.ssh.ConnectFailureInfo
import io.github.lordofpolls.shellwave.ssh.FailureKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordReentryTest {

    private fun failure(kind: FailureKind, jumpHostId: Long? = null) =
        ConnectFailureInfo(kind, "heading", "body", "details", jumpHostId)

    @Test
    fun `offered only when an unsaved target refused the sign-in`() {
        assertTrue(offersPasswordReentry(null, failure(FailureKind.AUTH)))
        assertFalse(offersPasswordReentry(1L, failure(FailureKind.AUTH)))
        assertFalse(offersPasswordReentry(null, failure(FailureKind.AUTH, jumpHostId = 2L)))
        assertFalse(offersPasswordReentry(null, failure(FailureKind.TIMED_OUT)))
        assertFalse(offersPasswordReentry(null, null))
    }
}
