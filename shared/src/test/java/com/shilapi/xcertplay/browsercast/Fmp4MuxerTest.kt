package com.shilapi.xcertplay.browsercast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Fmp4MuxerTest {

    private val sampleSps = byteArrayOf(0x67, 0x64, 0x00, 0x28, 0xac.toByte(), 0xd9.toByte(), 0x40)
    private val samplePps = byteArrayOf(0x68, 0xee.toByte(), 0x3c, 0x80.toByte())

    @Test
    fun splitsMixedThreeAndFourByteStartCodes() {
        val stream = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1e,
            0, 0, 1, 0x68, 0xce.toByte(), 0x38, 0x80.toByte(),
            0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(),
        )
        val nalus = Fmp4Muxer.splitAnnexBNalus(stream)
        assertEquals(3, nalus.size)
        assertEquals(7, nalus[0][0].toInt() and 0x1f)
        assertEquals(8, nalus[1][0].toInt() and 0x1f)
        assertEquals(5, nalus[2][0].toInt() and 0x1f)
    }

    @Test
    fun extractsSpsAndPpsFromAvccRecord() {
        val avcC = byteArrayOf(
            0x01, 0x64, 0x00, 0x28, 0xff.toByte(),
            0xe1.toByte(), 0x00, sampleSps.size.toByte(),
            *sampleSps,
            0x01, 0x00, samplePps.size.toByte(),
            *samplePps,
        )
        val pair = Fmp4Muxer.extractSpsPpsFromAvcc(avcC)
        assertNotNull(pair)
        assertTrue(sampleSps.contentEquals(pair!!.first))
        assertTrue(samplePps.contentEquals(pair.second))
        assertEquals("video/mp4; codecs=\"avc1.640028\"", Fmp4Muxer.codecMime(pair.first))
    }

    @Test
    fun buildsValidInitAndMediaSegmentsWithExactDataOffset() {
        val init = Fmp4Muxer.buildInitSegment(sampleSps, samplePps, 1280, 720)
        assertEquals("ftyp", boxType(init, 0))
        val ftypSize = readU32(init, 0)
        assertEquals("moov", boxType(init, ftypSize))
        assertEquals(init.size, ftypSize + readU32(init, ftypSize))

        val idr = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte(), 0x21)
        val seg = Fmp4Muxer.buildMediaSegment(
            nalus = listOf(sampleSps, samplePps, idr),
            sequenceNumber = 1,
            baseDecodeTime = 0L,
            durationTicks = 3000,
        )
        assertNotNull(seg)
        assertTrue(seg!!.isKeyframe)
        assertEquals("moof", boxType(seg.bytes, 0))
        val moofSize = readU32(seg.bytes, 0)
        assertEquals("mdat", boxType(seg.bytes, moofSize))
        assertEquals(seg.bytes.size, moofSize + readU32(seg.bytes, moofSize))
        // Verify trun.data_offset equals moofSize + 8 (the 8-byte mdat header).
        val trunDataOffset = findTrunDataOffset(seg.bytes, moofSize)
        assertEquals(moofSize + 8, trunDataOffset)

        val nonIdr = byteArrayOf(0x41, 0x9a.toByte(), 0x22)
        val pSeg = Fmp4Muxer.buildMediaSegment(listOf(nonIdr), sequenceNumber = 2, baseDecodeTime = 3000L)
        assertNotNull(pSeg)
        assertFalse(pSeg!!.isKeyframe)

        // AUD/SPS-only packet yields no VCL media segment.
        val audOnly = Fmp4Muxer.buildMediaSegment(listOf(byteArrayOf(0x09, 0x10)), sequenceNumber = 3, baseDecodeTime = 6000L)
        assertNull(audOnly)
    }

    private fun boxType(data: ByteArray, offset: Int): String =
        String(data, offset + 4, 4, Charsets.US_ASCII)

    private fun readU32(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xff) shl 24) or
            ((data[offset + 1].toInt() and 0xff) shl 16) or
            ((data[offset + 2].toInt() and 0xff) shl 8) or
            (data[offset + 3].toInt() and 0xff)

    private fun findTrunDataOffset(segment: ByteArray, moofSize: Int): Int {
        for (i in 0 until moofSize - 24) {
            if (segment[i] == 't'.code.toByte() &&
                segment[i + 1] == 'r'.code.toByte() &&
                segment[i + 2] == 'u'.code.toByte() &&
                segment[i + 3] == 'n'.code.toByte()
            ) {
                // FullBox header: 4B type + 4B version/flags + 4B sample_count + 4B data_offset
                return readU32(segment, i + 12)
            }
        }
        return -1
    }
}
