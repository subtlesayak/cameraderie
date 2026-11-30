package app.cameraderie.gallery.media.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class SourceTimecodeTest {
    @get:Rule val folder = TemporaryFolder()
    private val rate = ResolvePackage.Rate(24, true)

    @Test fun readsTheReferencedMp4TimecodeWithBothChunkOffsetWidths() {
        val expected = SourceTimecode(1_735_044, "20:04:53:12", false)
        for (wideOffset in listOf(false, true)) {
            val input = folder.newFile().apply { writeBytes(cameraFile(wideOffset = wideOffset, videoEditStart = 2002)) }
            assertEquals(expected, SourceTimecode.read(input, rate))
        }
    }

    @Test fun ignoresTimecodesThatCannotBeSafelyAppliedToTheVideoStart() {
        val input = folder.newFile()
        input.writeBytes(cameraFile(trackReference = 3))
        assertNull(SourceTimecode.read(input, rate))
        input.writeBytes(cameraFile(clockEditStart = 1001))
        assertNull(SourceTimecode.read(input, rate))
        input.writeBytes(cameraFile(brand = "qt  "))
        assertNull(SourceTimecode.read(input, rate))
        input.writeBytes(cameraFile().dropLast(1).toByteArray())
        assertNull(SourceTimecode.read(input, rate))
        input.writeBytes(cameraFile())
        assertNull(SourceTimecode.read(input, ResolvePackage.Rate(24)))
    }

    @Test fun displaysDropFrameLabelsAtMinuteAndTenMinuteBoundaries() {
        val dropRate = ResolvePackage.Rate(30, true)
        assertEquals("00:00:59;29", SourceTimecode.fromFrames(1799, dropRate, true)?.text)
        assertEquals("00:01:00;02", SourceTimecode.fromFrames(1800, dropRate, true)?.text)
        assertEquals("00:10:00;00", SourceTimecode.fromFrames(17_982, dropRate, true)?.text)
        assertNull(SourceTimecode.fromFrames(1800, rate, true))
    }

    private fun cameraFile(wideOffset: Boolean = false, trackReference: Int = 8,
                           videoEditStart: Int = 0, clockEditStart: Int = 0, brand: String = "mp42"): ByteArray {
        val fileType = box("ftyp", brand.toByteArray() + words(0))
        val data = box("mdat", words(1_735_044))
        val offset = fileType.size + 8
        val offsets = if (wideOffset) box("co64", words(0, 1, 0, offset)) else box("stco", words(0, 1, offset))
        val timecodeFormat = box("tmcd", words(0, 1, 0, 2, 24_000, 1001) + byteArrayOf(24, 0, 0, 0))
        val sampleTable = box("stbl", box("stsd", words(0, 1) + timecodeFormat) +
            box("stts", words(0, 1, 1, 108 * 1001)) + box("stsz", words(0, 4, 1)) +
            box("stsc", words(0, 1, 1, 1, 1)) + offsets)
        val timestampTrack = box("trak", box("tkhd", words(0, 0, 0, 8)) +
            box("edts", box("elst", words(0, 1, 4504, clockEditStart, 0x10000))) +
            box("mdia", box("hdlr", words(0, 0) + "tmcd".toByteArray()) + box("minf", sampleTable)))
        val videoTrack = box("trak", box("tref", box("tmcd", words(trackReference))) +
            box("edts", box("elst", words(0, 1, 4504, videoEditStart, 0x10000))) +
            box("mdia", box("hdlr", words(0, 0) + "vide".toByteArray())))
        return fileType + data + box("moov", videoTrack + timestampTrack)
    }

    private fun box(name: String, payload: ByteArray) = words(payload.size + 8) + name.toByteArray() + payload

    private fun words(vararg values: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output -> values.forEach(output::writeInt) }
        return bytes.toByteArray()
    }
}
