package app.cameraderie.gallery.media.edit

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale

/** Starting frame of a continuous camera timecode track, independent of media presentation time. */
internal data class SourceTimecode(val frame: Long, val text: String, val dropFrame: Boolean) {
    companion object {
        fun read(file: File, rate: ResolvePackage.Rate): SourceTimecode? = try {
            RandomAccessFile(file, "r").use { Reader(it).read(rate) }
        } catch (_: IOException) {
            null
        }

        fun fromFrames(frame: Long, rate: ResolvePackage.Rate, dropFrame: Boolean): SourceTimecode? {
            val nominal = rate.timebase
            if (nominal !in 1..60 || (dropFrame && (!rate.ntsc || nominal != 30))) return null
            val droppedPerMinute = if (dropFrame) 2 else 0
            val framesPerMinute = nominal * 60 - droppedPerMinute
            val framesPerTenMinutes = nominal * 600 - 9 * droppedPerMinute
            if (frame !in 0 until framesPerTenMinutes * 144L) return null

            val tenMinuteGroups = frame / framesPerTenMinutes
            val withinGroup = frame % framesPerTenMinutes
            val minutesWithDrops = (withinGroup - droppedPerMinute).coerceAtLeast(0) / framesPerMinute
            val label = frame + droppedPerMinute * (9 * tenMinuteGroups + minutesWithDrops)
            val seconds = label / nominal
            val text = String.format(Locale.ROOT, "%02d:%02d:%02d%s%02d",
                seconds / 3600, seconds / 60 % 60, seconds % 60, if (dropFrame) ";" else ":", label % nominal)
            return SourceTimecode(frame, text, dropFrame)
        }
    }

    private data class Box(val type: String, val data: Long, val end: Long) {
        val size get() = end - data
    }

    private class Reader(private val file: RandomAccessFile) {
        private var remainingBoxes = 16_384

        fun read(rate: ResolvePackage.Rate): SourceTimecode? {
            val top = children(Box("", 0, file.length())).toList()
            val fileType = top.singleOrNull { it.type == "ftyp" } ?: return null
            // Legacy QuickTime can store a packed clock instead of an MP4 frame count.
            if (type(fileType, 0) == "qt  ") return null
            val movie = top.singleOrNull { it.type == "moov" } ?: return null
            val tracks = children(movie).filter { it.type == "trak" }.toList()
            val video = tracks.firstOrNull { handler(it) == "vide" } ?: return null
            val reference = child(video, "tref")?.let { child(it, "tmcd") } ?: return null
            if (reference.size != 4L || !startsAtMovieOrigin(video, allowMediaOffset = true)) return null
            val timecodeId = u32(reference, 0)
            val track = tracks.singleOrNull { handler(it) == "tmcd" && trackId(it) == timecodeId } ?: return null
            if (!startsAtMovieOrigin(track, allowMediaOffset = false)) return null
            val media = child(track, "mdia") ?: return null
            val info = child(media, "minf") ?: return null
            val table = child(info, "stbl") ?: return null
            val descriptions = child(table, "stsd") ?: return null
            if (u32(descriptions, 4) != 1L) return null
            val format = children(descriptions, 8).singleOrNull { it.type == "tmcd" } ?: return null
            // Read the MP4 frame-counter form of tmcd with one sample covering the clip.
            val flags = u32(format, 12)
            val timeScale = u32(format, 16)
            val frameDuration = u32(format, 20)
            val nominal = byte(format, 24)
            if (nominal != rate.timebase || timeScale == 0L || frameDuration == 0L) return null
            if (timeScale * (if (rate.ntsc) 1001 else 1) != frameDuration * nominal * (if (rate.ntsc) 1000 else 1)) return null
            val frameOffset = sampleOffset(table) ?: return null
            val payload = top.firstOrNull { it.type == "mdat" && frameOffset in it.data..it.end - 4 } ?: return null
            return fromFrames(u32(payload, frameOffset - payload.data), rate, flags and 1L != 0L)
        }

        private fun sampleOffset(table: Box): Long? {
            val sizes = child(table, "stsz") ?: return null
            val chunks = child(table, "stsc") ?: return null
            val timing = child(table, "stts") ?: return null
            if (u32(timing, 4) != 1L || u32(timing, 8) != 1L || u32(timing, 12) == 0L) return null
            if (u32(sizes, 8) != 1L || u32(chunks, 4) != 1L) return null
            val fixedSize = u32(sizes, 4)
            if ((if (fixedSize == 0L) u32(sizes, 12) else fixedSize) != 4L) return null
            if (u32(chunks, 8) != 1L || u32(chunks, 12) != 1L || u32(chunks, 16) != 1L) return null
            val offsets = children(table).singleOrNull { it.type == "stco" || it.type == "co64" } ?: return null
            if (u32(offsets, 4) != 1L) return null
            return if (offsets.type == "co64") i64(offsets, 8).takeIf { it >= 0 } else u32(offsets, 8)
        }

        private fun startsAtMovieOrigin(track: Box, allowMediaOffset: Boolean): Boolean {
            val editList = child(track, "edts")?.let { child(it, "elst") } ?: return true
            if (u32(editList, 4) != 1L) return false
            val (duration, mediaStart, speed) = when (byte(editList, 0)) {
                0 -> Triple(u32(editList, 8), u32(editList, 12).toInt().toLong(), u32(editList, 16))
                1 -> Triple(i64(editList, 8), i64(editList, 16), u32(editList, 24))
                else -> return false
            }
            // An edit may normalize the video’s composition offset. The clock sample itself
            // must begin at zero so its frame number applies to the first presented image.
            return duration > 0 && speed == 0x00010000L &&
                (mediaStart == 0L || (allowMediaOffset && mediaStart > 0))
        }

        private fun handler(track: Box): String? =
            child(track, "mdia")?.let { child(it, "hdlr") }?.let { type(it, 8) }

        private fun trackId(track: Box): Long? {
            val header = child(track, "tkhd") ?: return null
            return when (byte(header, 0)) {
                0 -> u32(header, 12)
                1 -> u32(header, 20)
                else -> null
            }
        }

        private fun child(parent: Box, name: String): Box? =
            children(parent).firstOrNull { it.type == name }

        private fun children(parent: Box, prefix: Long = 0): Sequence<Box> = sequence {
            var offset = prefix
            while (offset < parent.size) {
                if (remainingBoxes-- <= 0) throw IOException("Too many media boxes")
                val field = u32(parent, offset)
                val name = type(parent, offset + 4)
                val header = if (field == 1L) 16 else 8
                val length = when (field) {
                    0L -> parent.size - offset
                    1L -> i64(parent, offset + 8)
                    else -> field
                }
                if (length < header || length > parent.size - offset) throw IOException("Invalid media box")
                yield(Box(name, parent.data + offset + header, parent.data + offset + length))
                offset += length
            }
        }

        private fun byte(box: Box, offset: Long): Int {
            seek(box, offset, 1)
            return file.readUnsignedByte()
        }

        private fun u32(box: Box, offset: Long): Long {
            seek(box, offset, 4)
            return file.readInt().toLong() and 0xFFFFFFFFL
        }

        private fun i64(box: Box, offset: Long): Long {
            seek(box, offset, 8)
            return file.readLong()
        }

        private fun type(box: Box, offset: Long): String {
            seek(box, offset, 4)
            return ByteArray(4).also(file::readFully).toString(Charsets.ISO_8859_1)
        }

        private fun seek(box: Box, offset: Long, bytes: Int) {
            if (offset < 0 || offset > box.size - bytes) throw IOException("Truncated media box")
            file.seek(box.data + offset)
        }
    }
}
