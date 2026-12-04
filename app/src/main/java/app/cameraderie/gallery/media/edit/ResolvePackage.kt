package app.cameraderie.gallery.media.edit

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.cameraderie.gallery.media.history.ProjectExportOrigin
import app.cameraderie.projects.ProjectStore
import app.cameraderie.telemetry.GpxOverlay
import app.cameraderie.telemetry.RideStore
import app.cameraderie.telemetry.TelemetryTrack
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParserFactory
import org.xmlpull.v1.XmlSerializer
import java.io.File
import java.io.IOException
import java.io.StringWriter
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.roundToLong

/** An editable cut and its verified source reference, with portable copies of its LUT and ride. */
internal object ResolvePackage {
    internal data class Rate(val timebase: Int, val ntsc: Boolean = false) {
        val fps get() = if (ntsc) timebase * 1_000.0 / 1_001 else timebase.toDouble()
        fun frames(ms: Long) = (ms * fps / 1_000).roundToLong()
        fun nanosAt(frame: Long) = (frame / fps * 1_000_000_000).roundToLong()
    }

    internal data class Media @JvmOverloads constructor(
        val rate: Rate, val durationMs: Long, val audio: Boolean, val startUs: Long = 0,
        val timecode: SourceTimecode? = null,
    ) {
        companion object {
            fun inspect(video: VerifiedVideo): Media = inspect(video.file, video.durationMs)

            fun inspect(file: File, fallbackDurationMs: Long): Media {
                val reader = MediaExtractor()
                try {
                    reader.setDataSource(file.path)
                    val timing = inspect(reader, videoTrack(reader), fallbackDurationMs)
                    return timing.copy(timecode = SourceTimecode.read(file, timing.rate))
                } finally { reader.release() }
            }

            fun videoTrack(reader: MediaExtractor): Int =
                (0 until reader.trackCount).firstOrNull {
                    reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                } ?: throw IOException("No video track is available.")

            fun inspect(reader: MediaExtractor, videoTrack: Int, fallbackDurationMs: Long): Media {
                val tracks = (0 until reader.trackCount).map(reader::getTrackFormat)
                reader.selectTrack(videoTrack)
                val times = buildList {
                    repeat(120) {
                        val sample = reader.sampleTime
                        if (sample < 0) return@buildList
                        add(sample)
                        if (!reader.advance()) return@buildList
                    }
                }.distinct().sorted()
                val steps = times.zipWithNext { first, next -> next - first }.sorted()
                val measured = steps.getOrNull(steps.size / 2)?.let { 1_000_000.0 / it }
                val format = tracks[videoTrack]
                val reported = format.getNumber(MediaFormat.KEY_FRAME_RATE, 0).toDouble()
                val nominal = measured?.takeIf { it in 1.0..240.1 }
                    ?: reported.takeIf { it in 1.0..240.1 }
                    ?: throw IOException("Couldn’t determine a timeline frame rate for this video.")
                val rates = (1..240).map(::Rate) + listOf(24, 30, 48, 60, 120, 240).map { Rate(it, true) }
                val rate = rates.minBy { abs(it.fps - nominal) }
                val duration = format.getLong(MediaFormat.KEY_DURATION, 0).let { if (it > 0) it / 1_000 else fallbackDurationMs }
                if (duration <= 0 || times.isEmpty()) throw IOException("Couldn’t read the clip’s complete timing.")
                val audio = tracks.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                return Media(rate, duration, audio, times.first())
            }
        }
    }

    internal data class Source(
        val name: String, val importId: String, val bytes: Long, val sha256: String,
        val width: Int, val height: Int, val camera: String?,
    )

    internal data class Input @JvmOverloads constructor(
        val source: Source, val edit: Media3VideoEdit, val media: Media,
        val origin: ProjectExportOrigin?, val ride: RideStore.ExportSnapshot?, val proxy: VideoProxy? = null,
    ) {
        companion object {
            fun from(context: Context, video: VerifiedVideo, edit: Media3VideoEdit, origin: ProjectExportOrigin?): Input {
                val receipt = checkNotNull(video.entry.receipt)
                val hash = checkNotNull(receipt.sha256)
                val source = Source(video.name, video.entry.draft.id, receipt.bytes, hash,
                    video.width, video.height, video.entry.draft.cameraModel)
                val proxy = VideoProxyStore(context.noBackupFilesDir, ProxySource(source.importId, hash)).read()
                return Input(source, edit, Media.inspect(video), origin, RideStore.exportSnapshot(context, hash, video.durationMs), proxy)
            }
        }
    }

    internal data class Project(val name: String, val id: String, val shootId: String?)

    private class Cut(input: Input, val index: Int, val timelineStartSeconds: Double, project: Boolean) {
        val source = input.source
        val media = input.media
        val folder = if (project) "clips/$index/" else ""
        val filename = source.name.also { value ->
            require(value.isNotBlank() && value != "." && value != ".." && value.none { it == '/' || it == '\\' || it.isISOControl() })
        }
        val path = URI(null, null, if (project) "media/$index/$filename" else "media/$filename", null).toASCIIString()
        val proxyPath = input.proxy?.let { proxy ->
            check(proxy.source == ProxySource(source.importId, source.sha256) && proxy.extension in setOf("mp4", "mov"))
            folder + "proxy/" + filename.substringBeforeLast('.') + "." + proxy.extension
        }
        val proxyUrl = proxyPath?.let { URI(null, null, it, null).toASCIIString() }
        val rate = media.rate
        val sourceStart = media.timecode?.frame ?: 0L
        val proxyTimecode = input.proxy?.let { SourceTimecode.read(it.file, rate) }
        val length = rate.frames(media.durationMs).coerceAtLeast(1)
        val first = rate.frames(input.edit.trim.startMs).coerceIn(0, length - 1)
        val last = rate.frames(input.edit.trim.endMs).coerceIn(first + 1, length)
        val frames = last - first
        val timelineEndSeconds = timelineStartSeconds + frames / rate.fps
        val startNanos = rate.nanosAt(first)
        val endNanos = rate.nanosAt(last)
        val markers = input.ride?.markers.orEmpty().filter {
            val timeNanos = it * 1_000_000.0
            timeNanos >= startNanos && timeNanos < endNanos
        }.map { (rate.frames(it) - first).coerceIn(0, frames - 1) }.distinct().sorted()
    }

    private data class Position(val cut: Cut, val start: Long, val end: Long)

    private class Timeline(val name: String, val rate: Rate, val cuts: List<Cut>) {
        val audio = cuts.any { it.media.audio }
        val positions = buildList {
            var cursor = 0L
            for (cut in cuts) {
                val end = (cut.timelineEndSeconds * rate.fps).roundToLong().coerceAtLeast(cursor + 1)
                add(Position(cut, cursor, end))
                cursor = end
            }
        }
        val xmlMarkers = positions.flatMap { (cut, start, end) ->
            cut.markers.map { frame ->
                (start + (frame / cut.rate.fps * rate.fps).roundToLong()).coerceAtMost(end - 1)
            }
        }
    }

    fun save(context: Context, destination: Uri, video: VerifiedVideo, edit: Media3VideoEdit, cancelled: () -> Boolean) {
        val origin = edit.projectId?.let { id -> ProjectStore(context).use { it.exportOrigin(id, video.entry) } }
        val input = Input.from(context, video, edit, origin)
        saveArchive(context, destination, cancelled) {
            writeArchive(it, sequenceOf(input), null, cancelled)
        }
    }

    fun saveProject(context: Context, destination: Uri, project: Project, clips: Sequence<Input>, cancelled: () -> Boolean) =
        saveArchive(context, destination, cancelled) { writeProject(it, project, clips, cancelled) }

    private fun saveArchive(context: Context, destination: Uri, cancelled: () -> Boolean, write: (File) -> Unit) {
        val stage = File.createTempFile("resolve-package-", ".zip", context.cacheDir)
        try {
            write(stage)
            checkActive(cancelled)
            val resolver = context.contentResolver
            val expected = stage.inputStream().use { digest(it, cancelled) }
            checkNotNull(resolver.openOutputStream(destination, "wt")).use { output ->
                stage.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkActive(cancelled)
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(expected.contentEquals(checkNotNull(resolver.openInputStream(destination)).use { digest(it, cancelled) })) {
                "The saved package couldn’t be verified."
            }
        } finally { stage.delete() }
    }

    internal fun writeProject(file: File, project: Project, clips: Sequence<Input>, cancelled: () -> Boolean = { false }) =
        writeArchive(file, clips, project, cancelled)

    private fun writeArchive(file: File, inputs: Sequence<Input>, project: Project?, cancelled: () -> Boolean) {
        val files = JSONObject()
        val cuts = mutableListOf<Cut>()
        val clips = mutableListOf<JSONObject>()
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            fun add(path: String, bytes: ByteArray) {
                checkActive(cancelled)
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
                files.put(path, JSONObject().put("bytes", bytes.size).put("sha256", hash))
                zip.entry(path, bytes)
            }
            var next = 0.0
            for (input in inputs) {
                checkActive(cancelled)
                if (project != null) {
                    val origin = checkNotNull(input.origin)
                    check(origin.projectId == project.id && origin.sourceImportId == input.source.importId &&
                        origin.sourceSha256 == input.source.sha256)
                    check(project.shootId == null || origin.shootId == project.shootId)
                }
                val cut = Cut(input, cuts.size + 1, next, project != null)
                next = cut.timelineEndSeconds
                cuts.add(cut)
                val clip = manifestClip(input, cut)
                clips.add(clip)
                input.proxy?.let { proxy ->
                    val path = checkNotNull(cut.proxyPath)
                    zip.copyProxy(path, proxy, cancelled)
                    files.put(path, JSONObject().put("bytes", proxy.bytes).put("sha256", proxy.sha256))
                    clip.put("proxy", JSONObject().put("name", proxy.name).put("relativeUrl", cut.proxyUrl)
                        .put("bytes", proxy.bytes).put("sha256", proxy.sha256).apply {
                            cut.proxyTimecode?.let { put("startTimecode", it.text) }
                        })
                }
                input.edit.lut?.let {
                    val path = cut.folder + "look.cube"
                    add(path, cube(it).toByteArray(Charsets.UTF_8))
                    if (project != null) clip.put("lut", path)
                }
                input.ride?.let {
                    val alignment = cut.folder + "ride/alignment.json"
                    val track = cut.folder + "ride/track.${it.extension}"
                    add(alignment, it.alignment)
                    add(track, it.track)
                    val ride = JSONObject().put("alignment", alignment).put("track", track)
                    if (it.extension == "gpx") {
                        val capture = TelemetryTrack.instant(JSONObject(String(it.alignment, Charsets.UTF_8)).optString("captureStart"))
                        if (capture != null) {
                            val start = capture.plusNanos(cut.startNanos)
                            val end = capture.plusNanos(cut.endNanos)
                            val parts = JSONArray()
                            GpxOverlay.create(it.track, start, end, it.offsetMs, cancelled).forEachIndexed { index, part ->
                                val path = cut.folder + "ride/overlay-${index + 1}.gpx"
                                add(path, part.bytes)
                                parts.put(JSONObject().put("gpx", path).put("startSeconds", part.startSeconds)
                                    .put("endSeconds", part.endSeconds))
                            }
                            if (parts.length() > 0) ride.put("overlays", parts)
                        }
                    }
                    clip.put("ride", ride)
                }
            }
            val first = cuts.firstOrNull() ?: throw IOException("Mark at least one verified original video as a selected take.")
            val timeline = Timeline(project?.name ?: first.filename.substringBeforeLast('.') + " · Cameraderie", first.rate, cuts)
            add("timeline.otio", otio(timeline).toString(2).toByteArray(Charsets.UTF_8))
            add("timeline.xml", xml(timeline).toByteArray(Charsets.UTF_8))
            val manifest = if (project == null) clips.single().put("version", 1)
            else JSONObject().put("version", 2).put("projectId", project.id).putOpt("shootId", project.shootId)
                .put("timelineFps", timeline.rate.fps).put("clips", JSONArray(clips))
            manifest.put("files", files).put("timelineMarkers", JSONArray(timeline.xmlMarkers))
            // Keep the manifest’s checksum for readback without including it in the manifest itself.
            add("manifest.json", manifest.toString(2).toByteArray(Charsets.UTF_8))
        }
        ZipFile(file).use { zip ->
            check(zip.size() == files.length()) { "The package has missing or unexpected files." }
            for (path in files.keys()) {
                val entry = zip.getEntry(path) ?: throw IOException("The package is missing $path.")
                val receipt = files.getJSONObject(path)
                val hash = zip.getInputStream(entry).use { digest(it, cancelled).hex() }
                if (entry.size != receipt.getLong("bytes") || hash != receipt.getString("sha256")) {
                    throw IOException("Couldn’t verify $path in the package.")
                }
            }
        }
    }

    private fun manifestClip(input: Input, cut: Cut): JSONObject {
        val source = input.source
        val reference = JSONObject().put("name", cut.filename).put("relativeUrl", cut.path)
            .put("importId", source.importId).put("bytes", source.bytes).put("sha256", source.sha256)
            .putOpt("camera", source.camera).apply {
                cut.media.timecode?.let { put("startTimecode", it.text).put("startTimecodeFrame", it.frame) }
            }
        val trim = input.edit.trim
        val range = JSONObject().put("startMs", trim.startMs).put("endMs", trim.endMs)
            .put("inFrame", cut.first).put("outFrame", cut.last).put("fps", cut.rate.fps)
        val clip = JSONObject().put("source", reference).put("trim", range)
            .putOpt("projectId", input.origin?.projectId).putOpt("shootId", input.origin?.shootId)
            .putOpt("telemetryOffsetMs", input.ride?.offsetMs)
        if (cut.folder.isNotEmpty()) clip.put("timelineStartSeconds", cut.timelineStartSeconds)
            .put("timelineEndSeconds", cut.timelineEndSeconds).put("sourceMarkers", JSONArray(cut.markers.map { cut.first + it }))
        input.edit.crop?.let { crop ->
            clip.put("crop", JSONObject().put("left", crop.left).put("right", crop.right)
                .put("top", crop.top).put("bottom", crop.bottom).put("width", crop.width).put("height", crop.height))
        }
        return clip
    }

    private fun otio(timeline: Timeline): JSONObject {
        fun typed(schema: String) = JSONObject().put("OTIO_SCHEMA", schema)
        fun time(frame: Double, rate: Rate) = typed("RationalTime.1").put("value", frame).put("rate", rate.fps)
        fun range(start: Double, duration: Double, rate: Rate) = typed("TimeRange.1")
            .put("start_time", time(start, rate)).put("duration", time(duration, rate))
        fun node(schema: String, label: String) = typed(schema).put("name", label).put("metadata", JSONObject())
            .put("source_range", JSONObject.NULL).put("effects", JSONArray()).put("markers", JSONArray())
        val kinds = if (timeline.audio) listOf("Video", "Audio") else listOf("Video")
        val tracks = kinds.map { kind ->
            val clips = timeline.cuts.map { cut ->
                val rate = cut.rate
                if (kind == "Audio" && !cut.media.audio) node("Gap.1", "")
                    .put("source_range", range(0.0, cut.frames.toDouble(), rate))
                else {
                    fun reference(url: String) = typed("ExternalReference.1").put("name", cut.filename).put("metadata", JSONObject())
                        .put("available_range", range(cut.sourceStart.toDouble(), cut.length.toDouble(), rate))
                        .put("target_url", url)
                    // Both references must use the same source coordinate system.
                    val proxy = cut.proxyUrl?.takeIf { cut.proxyTimecode == cut.media.timecode }
                    val sourceRange = range((cut.sourceStart + cut.first).toDouble(), cut.frames.toDouble(), rate)
                    if (proxy == null) node("Clip.1", cut.filename).put("source_range", sourceRange)
                        .put("media_reference", reference(cut.path))
                    else node("Clip.2", cut.filename).put("source_range", sourceRange)
                        .put("media_references", JSONObject().put("DEFAULT_MEDIA", reference(cut.path)).put("PROXY_MEDIA", reference(proxy)))
                        .put("active_media_reference_key", "DEFAULT_MEDIA")
                }
            }
            node("Track.1", kind).put("kind", kind).put("children", JSONArray(clips))
        }
        val positions = timeline.cuts.flatMap { cut ->
            cut.markers.map { (cut.timelineStartSeconds + it / cut.rate.fps) * timeline.rate.fps }
        }
        val markers = positions.mapIndexed { index, frame ->
            typed("Marker.2").put("metadata", JSONObject()).put("name", "Highlight ${index + 1}")
                .put("marked_range", range(frame, 0.0, timeline.rate)).put("color", "YELLOW").put("comment", "")
        }
        val stack = node("Stack.1", "tracks").put("children", JSONArray(tracks)).put("markers", JSONArray(markers))
        return typed("Timeline.1").put("metadata", JSONObject()).put("name", timeline.name)
            .put("global_start_time", time(0.0, timeline.rate)).put("tracks", stack)
    }

    private fun xml(timeline: Timeline): String {
        val result = StringWriter()
        val xml = XmlPullParserFactory.newInstance().newSerializer().apply {
            setOutput(result)
            startDocument("UTF-8", true)
        }
        fun XmlSerializer.rate(value: Rate) = tag("rate") {
            textTag("timebase", value.timebase)
            textTag("ntsc", if (value.ntsc) "TRUE" else "FALSE")
        }
        fun XmlSerializer.clip(position: Position, audio: Boolean, audioIndex: Int) {
            val (cut, start, end) = position
            val videoId = "clipitem-${2 * cut.index - 1}"
            val audioId = "clipitem-${2 * cut.index}"
            tag("clipitem", "id" to if (audio) audioId else videoId) {
                textTag("name", cut.filename)
                rate(cut.rate)
                textTag("duration", cut.frames)
                textTag("start", start)
                textTag("end", end)
                textTag("in", cut.first)
                textTag("out", cut.last)
                tag("file", "id" to "file-${cut.index}") {
                    if (!audio) {
                        textTag("name", cut.filename)
                        textTag("pathurl", cut.path)
                        rate(cut.rate)
                        textTag("duration", cut.length)
                        cut.media.timecode?.let { timecode -> tag("timecode") {
                            rate(cut.rate)
                            textTag("string", timecode.text)
                            textTag("frame", timecode.frame)
                            textTag("displayformat", if (timecode.dropFrame) "DF" else "NDF")
                        } }
                        tag("media") {
                            tag("video") { }
                            if (cut.media.audio) tag("audio") { }
                        }
                    }
                }
                tag("sourcetrack") {
                    textTag("mediatype", if (audio) "audio" else "video")
                    textTag("trackindex", 1)
                }
                if (cut.media.audio) {
                    for ((linkId, type) in listOf(videoId to "video", audioId to "audio")) tag("link") {
                        textTag("linkclipref", linkId)
                        textTag("mediatype", type)
                        textTag("trackindex", 1)
                        textTag("clipindex", if (type == "audio") audioIndex else cut.index)
                    }
                }
            }
        }
        val withAudio = timeline.positions.filter { it.cut.media.audio }
        val audioIndices = withAudio.mapIndexed { index, position -> position.cut.index to index + 1 }.toMap()
        val source = timeline.cuts.first().source
        xml.tag("xmeml", "version" to "4") {
            tag("sequence", "id" to "sequence-1") {
                textTag("name", timeline.name)
                textTag("duration", timeline.positions.last().end)
                rate(timeline.rate)
                tag("media") {
                    tag("video") {
                        tag("format") { tag("samplecharacteristics") {
                            rate(timeline.rate)
                            textTag("width", source.width)
                            textTag("height", source.height)
                            textTag("pixelaspectratio", "square")
                        } }
                        tag("track") { timeline.positions.forEach { clip(it, false, audioIndices[it.cut.index] ?: 0) } }
                    }
                    if (timeline.audio) tag("audio") { tag("track") {
                        withAudio.forEachIndexed { index, position -> clip(position, true, index + 1) }
                    } }
                }
                timeline.xmlMarkers.forEachIndexed { index, frame -> tag("marker") {
                    textTag("name", "Highlight ${index + 1}")
                    textTag("in", frame)
                    textTag("out", frame)
                } }
            }
        }
        xml.endDocument()
        return result.toString()
    }

    private inline fun XmlSerializer.tag(name: String, attribute: Pair<String, String>? = null, body: XmlSerializer.() -> Unit) {
        startTag(null, name)
        attribute?.let { attribute(null, it.first, it.second) }
        body()
        endTag(null, name)
    }

    private fun XmlSerializer.textTag(name: String, value: Any) = tag(name) { text(value.toString()) }

    private fun ZipOutputStream.entry(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }

    private fun ZipOutputStream.copyProxy(path: String, proxy: VideoProxy, cancelled: () -> Boolean) {
        putNextEntry(ZipEntry(path))
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val stream = try { proxy.file.inputStream() } catch (error: IOException) {
            throw IOException("The attached proxy is unavailable. Attach it again before exporting.", error)
        }
        stream.use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                checkActive(cancelled)
                val count = input.read(buffer)
                if (count < 0) break
                if (count > proxy.bytes - copied) throw IOException("The attached proxy changed. Attach it again before exporting.")
                write(buffer, 0, count)
                digest.update(buffer, 0, count)
                copied += count
            }
        }
        val hash = digest.digest().hex()
        if (copied != proxy.bytes || hash != proxy.sha256) {
            throw IOException("The attached proxy couldn’t be verified. Attach it again before exporting.")
        }
        closeEntry()
    }

    private fun cube(lut: CubeLut) = buildString {
        append("LUT_3D_SIZE ").append(lut.size).append('\n')
        for (index in lut.rgb.indices step 3) {
            append(lut.rgb[index]).append(' ').append(lut.rgb[index + 1]).append(' ').append(lut.rgb[index + 2]).append('\n')
        }
    }

    private fun digest(input: java.io.InputStream, cancelled: () -> Boolean): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkActive(cancelled)
            val count = input.read(buffer)
            if (count < 0) return digest.digest()
            digest.update(buffer, 0, count)
        }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) throw IOException("Package export interrupted.")
    }
}
