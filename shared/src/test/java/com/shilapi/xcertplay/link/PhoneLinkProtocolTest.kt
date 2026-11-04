package com.shilapi.xcertplay.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The availability table is a claim about the outside world, so it is pinned: if someone flips HiCar to
 * `available = true` without a licensed SDK behind it, this fails instead of the settings screen grow a
 * button that cannot work.
 *
 * The other direction is pinned too, which is the one that actually went wrong: CarLife spent a while
 * counted as offered while no screen could start it. [PhoneLinkProtocol.exposed] is what the UI is
 * allowed to promise, so "offered" and "the driver can reach it" have to stay the same set.
 */
class PhoneLinkProtocolTest {

    @Test
    fun onlyCarplayAndAndroidAutoAreOffered() {
        assertEquals(
            setOf(PhoneLinkProtocol.CARPLAY, PhoneLinkProtocol.ANDROID_AUTO),
            PhoneLinkProtocol.offered().toSet(),
        )
    }

    @Test
    fun huaweiAndTheAllianceAreBlockedWithAReason() {
        val blocked = PhoneLinkProtocol.blocked()
        assertEquals(
            setOf(PhoneLinkProtocol.HICAR, PhoneLinkProtocol.ICCOA_CARLINK),
            blocked.toSet(),
        )
        blocked.forEach {
            assertFalse(it.name, it.available)
            assertFalse(it.name, it.wired)
            assertFalse(it.name, it.exposed)
            assertTrue(it.name, !it.blockedReason.isNullOrBlank())
        }
    }

    @Test
    fun everythingOfferedCarriesNoExcuse() {
        PhoneLinkProtocol.offered().forEach {
            assertNull(it.name, it.blockedReason)
            assertNull(it.name, it.hiddenReason)
        }
    }

    /** Nothing may be offered without an implementation, or implemented for a protocol we cannot speak. */
    @Test
    fun offeredImpliesWiredImpliesAvailable() {
        PhoneLinkProtocol.entries.forEach {
            if (it.exposed) assertTrue("${it.name}: exposed implies wired", it.wired)
            if (it.wired) assertTrue("${it.name}: wired implies available", it.available)
        }
    }

    /** Every protocol is either offered or blocked: no third state hiding in the table. */
    @Test
    fun theTwoSetsCoverEveryProtocolExactlyOnce() {
        val all = PhoneLinkProtocol.entries.toSet()
        assertEquals(all, (PhoneLinkProtocol.offered() + PhoneLinkProtocol.blocked()).toSet())
        assertTrue(PhoneLinkProtocol.offered().intersect(PhoneLinkProtocol.blocked().toSet()).isEmpty())
    }

    @Test
    fun lookupByStoredNameCircle() {
        assertEquals(PhoneLinkProtocol.ANDROID_AUTO, PhoneLinkProtocol.fromName("ANDROID_AUTO"))
        assertNull(PhoneLinkProtocol.fromName("CARLIFE"))
        assertNull(PhoneLinkProtocol.fromName(null))
    }
}
