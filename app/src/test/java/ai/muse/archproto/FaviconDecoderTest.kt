package ai.muse.archproto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class FaviconDecoderTest {

    private fun writeU16LE(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    private fun writeU32LE(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    private fun buildMultiEntryIco(entries: List<Triple<Int, Int, ByteArray>>): ByteArray {
        val headerAndDirSize = 6 + entries.size * 16
        val out = ByteArrayOutputStream()
        writeU16LE(out, 0)
        writeU16LE(out, 1)
        writeU16LE(out, entries.size)
        var offset = headerAndDirSize
        for ((dim, bpp, payload) in entries) {
            val dByte = if (dim >= 256) 0 else dim
            out.write(dByte)
            out.write(dByte)
            out.write(0)
            out.write(0)
            writeU16LE(out, 1)
            writeU16LE(out, bpp)
            writeU32LE(out, payload.size)
            writeU32LE(out, offset)
            offset += payload.size
        }
        for ((_, _, payload) in entries) {
            out.write(payload)
        }
        return out.toByteArray()
    }

    @Test
    fun extractBestIcoPayload_prefersHighResPngOver16pxFirstFrame() {
        val fakeBmp16 = byteArrayOf(0x28, 0x00, 0x00, 0x00, 0x10, 0x00, 0x00, 0x00)
        val fakePng64 = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x01, 0x02, 0x03, 0x04
        )
        val ico = buildMultiEntryIco(
            listOf(
                Triple(16, 4, fakeBmp16),
                Triple(64, 32, fakePng64)
            )
        )
        assertTrue(FaviconDecoder.isIco(ico))
        val best = FaviconDecoder.extractBestIcoPayload(ico)
        assertNotNull(best)
        assertArrayEquals(fakePng64, best)
    }

    @Test
    fun extractBestIcoPayload_rebuildsSingleEntryIcoForLargestBmpFrame() {
        val smallBmp = byteArrayOf(1, 2, 3, 4)
        val largeBmp = byteArrayOf(9, 8, 7, 6, 5, 4)
        val ico = buildMultiEntryIco(
            listOf(
                Triple(16, 8, smallBmp),
                Triple(48, 32, largeBmp)
            )
        )
        val best = FaviconDecoder.extractBestIcoPayload(ico)!!
        assertTrue(FaviconDecoder.isIco(best))
        // Entry count should now be 1
        assertEquals(1, best[4].toInt() and 0xFF)
        assertEquals(48, best[6].toInt() and 0xFF)
        assertArrayEquals(largeBmp, best.copyOfRange(22, best.size))
    }

    @Test
    fun extractBestIcoPayload_returnsNullForPlainPng() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertFalse(FaviconDecoder.isIco(png))
        assertNull(FaviconDecoder.extractBestIcoPayload(png))
    }

    @Test
    fun shouldReplaceExisting_protectsCrispIconFromLowResDowngrade() {
        assertFalse(FaviconDecoder.shouldReplaceExisting(64, 64, 16, 16))
        assertFalse(FaviconDecoder.shouldReplaceExisting(64, 64, 32, 32))
        assertTrue(FaviconDecoder.shouldReplaceExisting(16, 16, 64, 64))
        assertTrue(FaviconDecoder.shouldReplaceExisting(64, 64, 64, 64))
        assertTrue(FaviconDecoder.shouldReplaceExisting(64, 64, 128, 128))
    }
}
