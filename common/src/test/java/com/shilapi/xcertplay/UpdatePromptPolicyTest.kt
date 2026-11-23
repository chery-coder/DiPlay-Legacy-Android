package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The background check runs a few seconds after boot. If it ever opens a dialog again, it covers
 * the page the driver just opened and needs a Cancel tap before anything else works.
 */
class UpdatePromptPolicyTest {
    @Test
    fun automaticCheckNeverOpensADialog() {
        assertFalse(UpdatePromptPolicy.opensDialog(manual = false))
    }

    @Test
    fun manualCheckStillOpensTheReleaseSheet() {
        assertTrue(UpdatePromptPolicy.opensDialog(manual = true))
    }
}
