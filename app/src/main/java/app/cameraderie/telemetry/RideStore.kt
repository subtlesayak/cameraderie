package app.cameraderie.telemetry

import android.content.Context
import android.net.Uri
import app.cameraderie.io.readBounded
import android.provider.OpenableColumns
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.time.Instant

internal class RideStore(private val context: Context, sourceHash: String, private val durationMs: Long) {
    private val directory = rideDirectory(context, sourceHash)
    private val index = AtomicFile(File(directory, "alignment.json"))

    data class Ride(val name: String, val format: RideFormat, val hash: String, val timeline: RideTimeline,
        val capture: Instant?, val offsetMs: Long = 0, val markers: List<Long> = emptyList())

    fun get(): Ride? {
        val bytes = readAlignment(index) ?: return null
        val data = JSONObject(String(bytes, Charsets.UTF_8))
        check(data.getInt("version") == 1 && data.getString("originalVideoSha256") == directory.name)
        val format = RideFormat.valueOf(data.getString("format"))
        val hash = data.getString("sha256")
        val timeline = readTimeline(data, format) { verifiedTrack(directory, hash, format) }
        return Ride(data.getString("name"), format, hash, timeline, capture(data), data.getLong("offsetMs"),
            clipHighlights(data))
    }

    fun attach(uri: Uri, capture: Instant?): Ride {
        check(uri.scheme == "content")
        val resolver = context.contentResolver
        val name = checkNotNull(resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)).use {
            check(it.moveToFirst())
            it.getString(0)
        }
        val format = RideFormat.entries.firstOrNull { it.extension.equals(name.substringAfterLast('.'), ignoreCase = true) }
            ?: error("Choose a GPX, CSV or JSON file")
        val bytes = checkNotNull(resolver.openInputStream(uri)).use { it.readBounded(MAX_BYTES) }
        val timeline = TelemetryTrack.read(bytes, format)
        val hash = digest(bytes)
        val ride = Ride(name, format, hash, timeline, capture)
        check(directory.isDirectory || directory.mkdirs())
        write(AtomicFile(payload(ride)), bytes)
        save(ride)
        directory.listFiles()?.filter { payloadPattern.matches(it.name) && it.name != payload(ride).name }
            ?.forEach(File::delete)
        return ride
    }

    fun save(ride: Ride) { write(index, document(ride)) }

    fun export(ride: Ride, destination: Uri, alignment: Boolean) {
        val bytes = if (alignment) document(ride) else payload(ride).readBytes().also { check(digest(it) == ride.hash) }
        checkNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { it.write(bytes) }
    }

    private fun document(ride: Ride): ByteArray = JSONObject().put("version", 1).put("name", ride.name)
        .put("format", ride.format.name).put("sha256", ride.hash).put("samples", ride.timeline.points)
        .put("firstSample", ride.timeline.first.toString()).put("lastSample", ride.timeline.last.toString())
        .putOpt("captureStart", ride.capture?.toString()).put("offsetMs", ride.offsetMs)
        .put("originalVideoSha256", directory.name).put("highlightMarkersMs", JSONArray(ride.markers))
        .put("rideHighlightTimes", JSONArray(ride.timeline.highlights.map(Instant::toString)))
        .put("rideHighlightMarkersMs", JSONArray(ride.capture?.let {
            ride.timeline.alignedHighlights(it, durationMs, ride.offsetMs)
        }.orEmpty()))
        .toString(2).toByteArray(Charsets.UTF_8)

    private fun payload(ride: Ride) = File(directory, "${ride.hash}.${ride.format.extension}").also { check(hashPattern.matches(ride.hash)) }

    private fun write(file: AtomicFile, bytes: ByteArray) {
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    internal data class ExportSnapshot(
        val extension: String, val track: ByteArray, val alignment: ByteArray,
        val offsetMs: Long, val markers: List<Long>,
    )

    companion object {
        // Preserve the saved alignment document, including fields written by newer versions.
        fun exportSnapshot(context: Context, sourceHash: String, durationMs: Long): ExportSnapshot? {
            val directory = rideDirectory(context, sourceHash)
            val alignment = readAlignment(AtomicFile(File(directory, "alignment.json"))) ?: return null
            val data = JSONObject(String(alignment, Charsets.UTF_8))
            check(data.getInt("version") == 1 && data.getString("originalVideoSha256") == sourceHash)
            val format = RideFormat.valueOf(data.getString("format"))
            val track = verifiedTrack(directory, data.getString("sha256"), format)
            val offset = data.getLong("offsetMs")
            val rideHighlights = capture(data)?.let {
                readTimeline(data, format) { track }.alignedHighlights(it, durationMs, offset)
            }.orEmpty()
            val markers = (clipHighlights(data) + rideHighlights).distinct().sorted()
            return ExportSnapshot(format.extension, track, alignment, offset, markers)
        }

        private fun capture(data: JSONObject): Instant? =
            data.optString("captureStart").takeIf(String::isNotBlank)?.let(Instant::parse)

        private fun clipHighlights(data: JSONObject): List<Long> =
            data.getJSONArray("highlightMarkersMs").let { markers -> List(markers.length(), markers::getLong) }

        private fun readAlignment(index: AtomicFile): ByteArray? = try {
            index.openRead().use { it.readBounded(MAX_ALIGNMENT_BYTES) }
        } catch (_: FileNotFoundException) {
            null
        }

        private fun verifiedTrack(directory: File, hash: String, format: RideFormat): ByteArray {
            check(hashPattern.matches(hash))
            val track = File(directory, "$hash.${format.extension}").inputStream().use { it.readBounded(MAX_BYTES) }
            check(digest(track) == hash)
            return track
        }

        private fun readTimeline(data: JSONObject, format: RideFormat, track: () -> ByteArray): RideTimeline {
            val imported = data.optJSONArray("rideHighlightTimes")
            val stored = RideTimeline(Instant.parse(data.getString("firstSample")),
                Instant.parse(data.getString("lastSample")), data.getInt("samples"),
                imported?.let { times -> List(times.length()) { Instant.parse(times.getString(it)) } }.orEmpty())
            if (imported != null) return stored
            return try {
                TelemetryTrack.read(track(), format)
            } catch (error: InterruptedIOException) {
                throw error
            } catch (_: Exception) {
                stored
            }
        }

        private fun rideDirectory(context: Context, sourceHash: String): File {
            require(hashPattern.matches(sourceHash))
            return File(context.noBackupFilesDir, "ride-telemetry/$sourceHash")
        }

        private const val MAX_BYTES = 16 * 1024 * 1024
        private const val MAX_ALIGNMENT_BYTES = 1024 * 1024
        private val hashPattern = Regex("[0-9a-f]{64}")
        private val payloadPattern = Regex("[0-9a-f]{64}\\.(gpx|csv|json)")
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
