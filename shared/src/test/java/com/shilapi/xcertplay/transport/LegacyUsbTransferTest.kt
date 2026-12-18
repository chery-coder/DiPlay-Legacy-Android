package com.shilapi.xcertplay.transport

import org.junit.Assert.*
import org.junit.Test

class LegacyUsbTransferTest {
    @Test fun api17AndMissingOffsetOverloadsCopyOnlyTheBytesActuallyRead() {
        for (missingMethod in listOf(false, true)) {
            val data = ByteArray(8) { 9 }
            val bytes = bulkTransferWithFallback(
                data, offset = 2, count = 4, isInput = { true },
                withOffset = { if (missingMethod) throw NoSuchMethodError() else null },
            ) { target, size ->
                assertEquals(4, size)
                target.fill(7)
                2
            }
            assertEquals(2, bytes)
            assertArrayEquals(byteArrayOf(9, 9, 7, 7, 9, 9, 9, 9), data)
        }
    }

    @Test fun legacyZeroOffsetReadsRespectCountAndFailedReadsDoNotOverwriteTheCaller() {
        val data = ByteArray(7) { 9 }
        assertEquals(3, bulkTransferWithFallback(data, 0, 3, { true }, { null }) { target, size ->
            assertSame(data, target)
            assertEquals(3, size)
            target.fill(4, 0, size)
            size
        })
        for (failure in listOf(0, -1)) {
            assertEquals(failure, bulkTransferWithFallback(data, 3, 3, { true }, { null }) { target, _ ->
                target.fill(8)
                failure
            })
        }
        assertArrayEquals(byteArrayOf(4, 4, 4, 9, 9, 9, 9), data)
    }

    @Test fun legacyWritesTransferOnlyTheRequestedSliceAndModernFailuresAreNeverRetried() {
        val data = byteArrayOf(0, 1, 2, 3, 4, 5)
        assertEquals(3, bulkTransferWithFallback(data, 2, 3, { false }, { null }) { source, size ->
            assertEquals(3, size)
            assertArrayEquals(byteArrayOf(2, 3, 4), source)
            size
        })
        for (result in listOf(-1, 0, 1, 3)) {
            assertEquals(result, bulkTransferWithFallback(data, 2, 3, { error("legacy direction") }, { result }) { _, _ ->
                error("duplicate USB transaction")
            })
        }
    }

    @Test fun usbmuxAndNcmReadSizesFitAndroidEightLimit() {
        for (sdk in listOf(19, 24, 26, 27)) {
            assertEquals(16384, usbTransferSize(sdk, 65536))
            assertEquals(16384, usbTransferSize(sdk, 32768))
            assertEquals(512, usbTransferSize(sdk, 512))
        }
        assertEquals(65536, usbTransferSize(28, 65536))
    }

    @Test fun largeWritesPreserveEveryByteAndOffsetOnLegacyAndroid() {
        val data = ByteArray(65573) { (it % 251).toByte() }
        for (sdk in listOf(19, 24, 25, 26, 27, 28)) {
            val output = java.io.ByteArrayOutputStream()
            val sizes = mutableListOf<Int>()
            assertEquals(data.size, writeUsbChunks(data.size, sdk, 1000) { offset, count, timeout ->
                assertTrue(timeout in 1..1000)
                if (sdk < 28) assertTrue(count <= 16384)
                sizes += count
                output.write(data, offset, count)
                count
            })
            assertArrayEquals(data, output.toByteArray())
            assertEquals(if (sdk < 28) listOf(16384, 16384, 16384, 16384, 37) else listOf(data.size), sizes)
        }
    }

    @Test fun failedOrShortWritesAreReportedWithoutRetryingCorruptFrames() {
        assertEquals(-1, writeUsbChunks(20000, 27, 1000) { _, _, _ -> -1 })
        assertEquals(16384, writeUsbChunks(20000, 27, 1000) { offset, count, _ -> if (offset == 0) count else -1 })
        var calls = 0
        assertEquals(100, writeUsbChunks(20000, 27, 1000) { _, _, _ -> calls++; 100 })
        assertEquals(1, calls)
    }
}
