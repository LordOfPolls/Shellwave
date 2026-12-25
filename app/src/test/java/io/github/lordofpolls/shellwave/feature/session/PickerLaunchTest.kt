package io.github.lordofpolls.shellwave.feature.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerLaunchTest {
    private val picker = PickerLaunch()

    @Test
    fun `a request can be claimed once`() {
        assertFalse(picker.claim())
        picker.request()

        assertTrue(picker.claim())
        assertFalse(picker.claim())
    }

    @Test
    fun `an identical second request is claimable again`() {
        picker.request()
        picker.claim()
        picker.request()

        assertTrue(picker.claim())
    }
}
