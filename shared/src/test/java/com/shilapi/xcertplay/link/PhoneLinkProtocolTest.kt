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
 * The same applies to the other direction, which is the one that actually went wrong before: CarLife was
 * counted as offered while no screen could start it. [PhoneLinkProtocol.exposed] is what the UI is
 * allowed to promise, and these tests keep "offered" and "the driver can reach it" the same set.
 */
class PhoneLinkProtocolTest {

    @Test
    fun carplayAdbAndAndroidAutoAreOffered() {
        val offered = PhoneLinkProtocol.offered()
        assertTrue(offered.contains(PhoneLinkProtocol.CARPLAY))
        assertTrue(offered.contains(PhoneLinkProtocol.ADB_MIRROR))
        assertTrue(offered.contains(PhoneLinkProtocol.ANDROID_AUTO))
    }

    @Test
    fun carlifeIsWiredButNotOffered() {
        val carlife = PhoneLinkProtocol.CARLIFE
        assertTrue(carlife.available)
        assertTrue(carlife.wired)
        assertFalse(carlife.exposed)
        assertTrue(!carlife.hiddenReason.isNullOrBlank())
        assertFalse(PhoneLinkProtocol.offered().contains(carlife))
        assertEquals(listOf(carlife), PhoneLinkProtocol.wiredButHidden())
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

    /** Every protocol is in exactly one of the three buckets: offered, wired-but-hidden, blocked. */
    @Test
    fun theThreeBucketsPartitionEveryProtocol() {
        val offered = PhoneLinkProtocol.offered().toSet()
        val hidden = PhoneLinkProtocol.wiredButHidden().toSet()
        val blocked = PhoneLinkProtocol.blocked().toSet()
        assertEquals(PhoneLinkProtocol.entries.toSet(), offered + hidden + blocked)
        assertTrue(offered.intersect(hidden).isEmpty())
        assertTrue(offered.intersect(blocked).isEmpty())
        assertTrue(hidden.intersect(blocked).isEmpty())
    }

    @Test
    fun lookupByStoredNameCircle() {
        assertEquals(PhoneLinkProtocol.CARLIFE, PhoneLinkProtocol.fromName("CARLIFE"))
        assertNull(PhoneLinkProtocol.fromName("CARLIFE_V2"))
        assertNull(PhoneLinkProtocol.fromName(null))
    }
}
