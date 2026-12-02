package com.shilapi.xcertplay.browsercast

import java.io.ByteArrayOutputStream

/**
 * Pure-Kotlin ISO-BMFF Fragmented MP4 (fMP4) muxer for H.264 streams.
 *
 * Converts incoming Annex-B NALUs (or `AVCDecoderConfigurationRecord` codec configs) into MSE-ready
 * `ftyp+moov` initialization segments and `moof+mdat` media segments compatible with desktop and
 * automotive browsers (Chrome, Safari/WebKit, Edge, Tesla, BYD/Geely/Chery WebView).
 *
 * Zero Android framework dependencies so it is directly unit-testable on the JVM and safe on API 17+.
 */
object Fmp4Muxer {

    const val TIMESCALE = 90_000
    private const val NAL_SLICE_NON_IDR = 1
    private const val NAL_SLICE_IDR = 5
    private const val NAL_SEI = 6
    private const val NAL_SPS = 7
    private const val NAL_PPS = 8
    private const val NAL_AUD = 9

    data class MediaSegmentResult(
        val bytes: ByteArray,
        val isKeyframe: Boolean,
    )

    /** Splits an Annex-B byte buffer into raw NAL units (without 3- or 4-byte start codes). */
    fun splitAnnexBNalus(data: ByteArray): List<ByteArray> {
        if (data.isEmpty()) return emptyList()
        val nalus = ArrayList<ByteArray>(4)
        var i = 0
        var nalStart = -1
        while (i < data.size) {
            val scLen = startCodeLength(data, i)
            if (scLen > 0) {
                if (nalStart >= 0 && i > nalStart) {
                    nalus.add(data.copyOfRange(nalStart, i))
                }
                i += scLen
                nalStart = i
            } else {
                i++
            }
        }
        if (nalStart >= 0 && nalStart < data.size) {
            nalus.add(data.copyOfRange(nalStart, data.size))
        }
        return nalus
    }

    /**
     * Parses SPS and PPS from an `AVCDecoderConfigurationRecord` (`avcC` payload delivered by AirPlay).
     */
    fun extractSpsPpsFromAvcc(avcC: ByteArray): Pair<ByteArray, ByteArray>? {
        if (avcC.size < 8) return null
        if ((avcC[0].toInt() and 0xff) != 1) return null
        var pos = 5
        val numSps = avcC[pos++].toInt() and 0x1f
        if (numSps == 0) return null
        var sps: ByteArray? = null
        for (i in 0 until numSps) {
            if (pos + 2 > avcC.size) return null
            val len = ((avcC[pos].toInt() and 0xff) shl 8) or (avcC[pos + 1].toInt() and 0xff)
            pos += 2
            if (len <= 0 || pos + len > avcC.size) return null
            if (sps == null) sps = avcC.copyOfRange(pos, pos + len)
            pos += len
        }
        if (pos >= avcC.size) return null
        val numPps = avcC[pos++].toInt() and 0xff
        var pps: ByteArray? = null
        for (i in 0 until numPps) {
            if (pos + 2 > avcC.size) return null
            val len = ((avcC[pos].toInt() and 0xff) shl 8) or (avcC[pos + 1].toInt() and 0xff)
            pos += 2
            if (len <= 0 || pos + len > avcC.size) return null
            if (pps == null) pps = avcC.copyOfRange(pos, pos + len)
            pos += len
        }
        return if (sps != null && pps != null) sps to pps else null
    }

    /** Builds the MSE MIME codec string (e.g. `video/mp4; codecs="avc1.640028"`). */
    fun codecMime(sps: ByteArray): String {
        val profile = if (sps.size > 1) sps[1].toInt() and 0xff else 0x42
        val compat = if (sps.size > 2) sps[2].toInt() and 0xff else 0x00
        val level = if (sps.size > 3) sps[3].toInt() and 0xff else 0x1e
        return "video/mp4; codecs=\"avc1.%02x%02x%02x\"".format(profile, compat, level)
    }

    /** Builds the fMP4 initialization segment (`ftyp` + `moov`). */
    fun buildInitSegment(
        sps: ByteArray,
        pps: ByteArray,
        width: Int,
        height: Int,
    ): ByteArray {
        val safeW = width.coerceAtLeast(16)
        val safeH = height.coerceAtLeast(16)
        val ftyp = box("ftyp") {
            ascii("isom")
            u32(512)
            ascii("isom")
            ascii("iso5")
            ascii("avc1")
            ascii("mp41")
        }
        val mvhd = fullBox("mvhd", version = 0, flags = 0) {
            u32(0) // creation_time
            u32(0) // modification_time
            u32(TIMESCALE)
            u32(0) // duration
            u32(0x00010000) // rate 1.0
            u16(0x0100) // volume 1.0
            u16(0) // reserved
            u32(0); u32(0)
            matrixIdentity()
            repeat(6) { u32(0) }
            u32(2) // next_track_ID
        }
        val tkhd = fullBox("tkhd", version = 0, flags = 0x000007) {
            u32(0); u32(0)
            u32(1) // track_ID
            u32(0)
            u32(0) // duration
            u32(0); u32(0)
            u16(0); u16(0); u16(0); u16(0)
            matrixIdentity()
            u32(safeW shl 16)
            u32(safeH shl 16)
        }
        val mdhd = fullBox("mdhd", version = 0, flags = 0) {
            u32(0); u32(0)
            u32(TIMESCALE)
            u32(0)
            u16(0x55c4) // 'und'
            u16(0)
        }
        val hdlr = fullBox("hdlr", version = 0, flags = 0) {
            u32(0)
            ascii("vide")
            u32(0); u32(0); u32(0)
            ascii("VideoHandler\u0000")
        }
        val vmhd = fullBox("vmhd", version = 0, flags = 1) {
            u16(0); u16(0); u16(0); u16(0)
        }
        val urlBox = fullBox("url ", version = 0, flags = 1) {}
        val dref = fullBox("dref", version = 0, flags = 0) {
            u32(1)
            bytes(urlBox)
        }
        val dinf = box("dinf") { bytes(dref) }
        val avcC = buildAvcCBox(sps, pps)
        val avc1 = box("avc1") {
            repeat(6) { u8(0) }
            u16(1) // data_reference_index
            u16(0); u16(0)
            u32(0); u32(0); u32(0)
            u16(safeW); u16(safeH)
            u32(0x00480000) // 72 dpi
            u32(0x00480000)
            u32(0)
            u16(1)
            repeat(32) { u8(0) }
            u16(0x0018)
            u16(0xffff)
            bytes(avcC)
        }
        val stsd = fullBox("stsd", version = 0, flags = 0) {
            u32(1)
            bytes(avc1)
        }
        val stts = fullBox("stts", version = 0, flags = 0) { u32(0) }
        val stsc = fullBox("stsc", version = 0, flags = 0) { u32(0) }
        val stsz = fullBox("stsz", version = 0, flags = 0) { u32(0); u32(0) }
        val stco = fullBox("stco", version = 0, flags = 0) { u32(0) }
        val stbl = box("stbl") {
            bytes(stsd); bytes(stts); bytes(stsc); bytes(stsz); bytes(stco)
        }
        val minf = box("minf") {
            bytes(vmhd); bytes(dinf); bytes(stbl)
        }
        val mdia = box("mdia") {
            bytes(mdhd); bytes(hdlr); bytes(minf)
        }
        val trak = box("trak") {
            bytes(tkhd); bytes(mdia)
        }
        val trex = fullBox("trex", version = 0, flags = 0) {
            u32(1) // track_ID
            u32(1) // default_sample_description_index
            u32(0)
            u32(0)
            u32(0)
        }
        val mvex = box("mvex") { bytes(trex) }
        val moov = box("moov") {
            bytes(mvhd); bytes(trak); bytes(mvex)
        }
        return ByteArray(ftyp.size + moov.size).also { out ->
            System.arraycopy(ftyp, 0, out, 0, ftyp.size)
            System.arraycopy(moov, 0, out, ftyp.size, moov.size)
        }
    }

    /**
     * Wraps one video access unit (list of raw NAL units without start codes) into a `moof` + `mdat`
     * media segment. Returns null if no VCL/SEI payload remains after filtering SPS/PPS/AUD.
     */
    fun buildMediaSegment(
        nalus: List<ByteArray>,
        sequenceNumber: Int,
        baseDecodeTime: Long,
        durationTicks: Int = TIMESCALE / 30,
    ): MediaSegmentResult? {
        var isKeyframe = false
        val sampleOut = ByteArrayOutputStream(8192)
        for (nal in nalus) {
            if (nal.isEmpty()) continue
            val nalType = nal[0].toInt() and 0x1f
            if (nalType == NAL_SPS || nalType == NAL_PPS || nalType == NAL_AUD) continue
            if (nalType == NAL_SLICE_IDR) isKeyframe = true
            val len = nal.size
            sampleOut.write((len ushr 24) and 0xff)
            sampleOut.write((len ushr 16) and 0xff)
            sampleOut.write((len ushr 8) and 0xff)
            sampleOut.write(len and 0xff)
            sampleOut.write(nal)
        }
        val sampleBytes = sampleOut.toByteArray()
        if (sampleBytes.isEmpty()) return null

        val sampleFlags = if (isKeyframe) 0x02000000 else 0x01010000
        val mfhd = fullBox("mfhd", version = 0, flags = 0) {
            u32(sequenceNumber)
        }
        val tfhd = fullBox("tfhd", version = 0, flags = 0x020000) { // default-base-is-moof
            u32(1)
        }
        val tfdt = fullBox("tfdt", version = 1, flags = 0) {
            u64(baseDecodeTime.coerceAtLeast(0L))
        }
        // Build moof first with placeholder dataOffset=0 to measure exact moof size, then patch trun.
        val trunFlags = 0x000001 or 0x000100 or 0x000200 or 0x000400 // data_offset + duration + size + flags
        val trunSize = 12 + 4 + 4 + 12 // fullBox header(12) + count(4) + data_offset(4) + 1 sample(dur,size,flags)
        val trafInnerSize = tfhd.size + tfdt.size + trunSize
        val trafSize = 8 + trafInnerSize
        val moofSize = 8 + mfhd.size + trafSize
        val dataOffset = moofSize + 8

        val trun = fullBox("trun", version = 0, flags = trunFlags) {
            u32(1) // sample_count
            u32(dataOffset)
            u32(durationTicks.coerceAtLeast(1))
            u32(sampleBytes.size)
            u32(sampleFlags)
        }
        val traf = box("traf") {
            bytes(tfhd); bytes(tfdt); bytes(trun)
        }
        val moof = box("moof") {
            bytes(mfhd); bytes(traf)
        }
        val mdat = box("mdat") {
            bytes(sampleBytes)
        }
        val segment = ByteArray(moof.size + mdat.size)
        System.arraycopy(moof, 0, segment, 0, moof.size)
        System.arraycopy(mdat, 0, segment, moof.size, mdat.size)
        return MediaSegmentResult(bytes = segment, isKeyframe = isKeyframe)
    }

    private fun buildAvcCBox(sps: ByteArray, pps: ByteArray): ByteArray = box("avcC") {
        u8(1)
        u8(if (sps.size > 1) sps[1].toInt() and 0xff else 0x42)
        u8(if (sps.size > 2) sps[2].toInt() and 0xff else 0x00)
        u8(if (sps.size > 3) sps[3].toInt() and 0xff else 0x1e)
        u8(0xff) // lengthSizeMinusOne = 3 (4-byte NALU lengths)
        u8(0xe1) // numOfSequenceParameterSets = 1
        u16(sps.size)
        bytes(sps)
        u8(1) // numOfPictureParameterSets = 1
        u16(pps.size)
        bytes(pps)
    }

    private fun startCodeLength(data: ByteArray, offset: Int): Int {
        if (offset + 3 <= data.size &&
            data[offset].toInt() == 0 &&
            data[offset + 1].toInt() == 0
        ) {
            if (data[offset + 2].toInt() == 1) return 3
            if (offset + 4 <= data.size &&
                data[offset + 2].toInt() == 0 &&
                data[offset + 3].toInt() == 1
            ) return 4
        }
        return 0
    }

    private class BoxWriter {
        private val buf = ByteArrayOutputStream(128)
        fun u8(v: Int) = buf.write(v and 0xff)
        fun u16(v: Int) {
            buf.write((v ushr 8) and 0xff)
            buf.write(v and 0xff)
        }
        fun u32(v: Int) {
            buf.write((v ushr 24) and 0xff)
            buf.write((v ushr 16) and 0xff)
            buf.write((v ushr 8) and 0xff)
            buf.write(v and 0xff)
        }
        fun u64(v: Long) {
            u32((v ushr 32).toInt())
            u32(v.toInt())
        }
        fun ascii(s: String) = buf.write(s.toByteArray(Charsets.US_ASCII))
        fun bytes(b: ByteArray) = buf.write(b)
        fun matrixIdentity() {
            u32(0x00010000); u32(0); u32(0)
            u32(0); u32(0x00010000); u32(0)
            u32(0); u32(0); u32(0x40000000)
        }
        fun toByteArray(): ByteArray = buf.toByteArray()
    }

    private inline fun box(type: String, block: BoxWriter.() -> Unit): ByteArray {
        val body = BoxWriter().apply(block).toByteArray()
        val total = 8 + body.size
        return BoxWriter().apply {
            u32(total)
            ascii(type)
            bytes(body)
        }.toByteArray()
    }

    private inline fun fullBox(
        type: String,
        version: Int,
        flags: Int,
        block: BoxWriter.() -> Unit,
    ): ByteArray = box(type) {
        u32(((version and 0xff) shl 24) or (flags and 0xffffff))
        block()
    }
}
