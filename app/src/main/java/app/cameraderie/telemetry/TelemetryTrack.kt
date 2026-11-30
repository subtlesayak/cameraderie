package app.cameraderie.telemetry

import app.cameraderie.gallery.media.history.ImportHistoryReceipt
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class RideFormat(val mime: String) {
    GPX("application/gpx+xml"), CSV("text/csv"), JSON("application/json");
    val extension get() = name.lowercase(Locale.ROOT)
}

internal data class RideTimeline(
    val first: Instant, val last: Instant, val points: Int, val highlights: List<Instant> = emptyList(),
) {
    fun alignedHighlights(capture: Instant, durationMs: Long, offsetMs: Long): List<Long> {
        val end = capture.plusMillis(durationMs)
        return highlights.asSequence().map { it.plusMillis(offsetMs) }
            .filter { it >= capture && it <= end }
            .map { Duration.between(capture, it).toMillis() }.distinct().sorted().toList()
    }

    fun overlap(capture: Instant, durationMs: Long, offsetMs: Long): ClosedRange<Long>? {
        val start = first.plusMillis(offsetMs).toEpochMilli() - capture.toEpochMilli()
        val end = last.plusMillis(offsetMs).toEpochMilli() - capture.toEpochMilli()
        val from = maxOf(0L, start)
        val through = minOf(durationMs, end)
        return if (from <= through) from..through else null
    }
}

internal object TelemetryTrack {
    private data class TimedEntry(val time: Instant, val highlight: Boolean = false)

    private const val GPX_NAMESPACE = "http://www.topografix.com/GPX/1/1"
    private const val OPENGRIP_NAMESPACE = "https://opengrip.app/telemetry/1"
    private val timeKeys = setOf("time", "timestamp", "datetime", "timestamp_ms", "time_ms")
    private val containerDate = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss[.SSS]X", Locale.ROOT)

    fun instant(value: String): Instant? {
        val text = value.trim()
        return runCatching {
            text.toLongOrNull()?.let { raw ->
                require(raw in 946_684_800L..4_102_444_800_000L)
                if (raw < 10_000_000_000L) Instant.ofEpochSecond(raw) else Instant.ofEpochMilli(raw)
            } ?: Instant.parse(text)
        }.getOrNull()?.takeIf { it.epochSecond in 0L..32_503_680_000L }
    }

    fun captureStart(receipt: ImportHistoryReceipt, container: String?): Instant? {
        val local = receipt.captureDate?.let { day -> receipt.captureTime?.let { LocalDateTime.parse("${day}T$it") } }
        val offset = receipt.captureOffset?.let(ZoneOffset::of)
        if (local != null && offset != null) return local.toInstant(offset)
        container?.let { value ->
            (instant(value) ?: runCatching { Instant.from(containerDate.parse(value)) }.getOrNull())?.let { return it }
        }
        val zone = receipt.indexingZone?.let(ZoneId::of)
        return if (local != null && zone != null) local.atZone(zone).toInstant() else null
    }

    fun read(bytes: ByteArray, format: RideFormat): RideTimeline {
        val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val times = when (format) {
            RideFormat.GPX -> gpx(text)
            RideFormat.CSV -> csv(text)
            RideFormat.JSON -> json(text)
        }
        var first: Instant? = null
        var last: Instant? = null
        var count = 0
        val highlights = sortedSetOf<Instant>()
        for ((time, highlight) in times) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            if (highlight) {
                highlights += time
                check(highlights.size <= 10_000) { "Too many ride highlights" }
            } else {
                if (first == null || time < first) first = time
                if (last == null || time > last) last = time
                check(++count <= 500_000) { "Too many ride samples" }
            }
        }
        val start = checkNotNull(first ?: highlights.firstOrNull()) { "Ride file has no absolute timestamps" }
        return RideTimeline(start, last ?: highlights.last(), count, highlights.toList())
    }

    private fun gpx(text: String): Sequence<TimedEntry> = sequence {
        require(!text.contains("<!DOCTYPE", ignoreCase = true))
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(text.reader())
        var pointDepth = 0
        var rootSeen = false
        var inRootExtensions = false
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                if (parser.depth == 1) {
                    check(parser.name == "gpx")
                    rootSeen = true
                }
                if (parser.depth == 2 && parser.name == "extensions" && parser.namespace in setOf("", GPX_NAMESPACE))
                    inRootExtensions = true
                if (inRootExtensions && parser.depth == 3 && parser.name == "highlight" && parser.namespace == OPENGRIP_NAMESPACE) {
                    parser.getAttributeValue("", "time")?.let(::instant)?.let { yield(TimedEntry(it, highlight = true)) }
                }
                if (parser.name == "trkpt" || parser.name == "rtept") pointDepth = parser.depth
                if (rootSeen && pointDepth > 0 && parser.depth == pointDepth + 1 && parser.name == "time") {
                    instant(parser.nextText())?.let { yield(TimedEntry(it)) }
                }
            }
            if (parser.eventType == XmlPullParser.END_TAG) {
                if (parser.depth == pointDepth) pointDepth = 0
                if (parser.depth == 2) inRootExtensions = false
            }
            parser.next()
        }
    }

    private fun csv(text: String): Sequence<TimedEntry> = sequence {
        val lines = text.lineSequence().filter(String::isNotBlank).iterator()
        check(lines.hasNext())
        val header = columns(lines.next()).map { it.trim().lowercase(Locale.ROOT) }
        val timeIndex = header.indexOfFirst { it in timeKeys }
        val typeIndex = header.indexOf("type")
        check(timeIndex >= 0) { "CSV needs a time or timestamp column" }
        for (line in lines) {
            val row = columns(line)
            val time = row.getOrNull(timeIndex)?.let(::instant) ?: continue
            yield(TimedEntry(time, row.getOrNull(typeIndex)?.trim()?.equals("marker", ignoreCase = true) == true))
        }
    }

    private fun columns(line: String): List<String> {
        val values = mutableListOf<String>()
        val value = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            val char = line[index++]
            when {
                char == '"' && quoted && line.getOrNull(index) == '"' -> { value.append('"'); index++ }
                char == '"' -> quoted = !quoted
                char == ',' && !quoted -> { values.add(value.toString()); value.clear() }
                else -> value.append(char)
            }
        }
        check(!quoted) { "Incomplete quoted CSV field" }
        return values + value.toString()
    }

    private fun json(text: String): Sequence<TimedEntry> = sequence {
        val root = JsonParser.parseString(text)
        val fields = root.takeIf(JsonElement::isJsonObject)?.asJsonObject
        val rows = if (fields == null) root else listOf("points", "samples", "locations", "trackpoints")
            .firstNotNullOfOrNull { fields.get(it)?.takeIf(JsonElement::isJsonArray) }
        val markers = fields?.get("markers")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
        check(rows != null || markers != null) { "Ride file has no samples or highlights" }
        rows?.asJsonArray?.forEach { row -> readEntryTime(row)?.let { yield(TimedEntry(it)) } }
        markers?.forEach { marker -> readEntryTime(marker)?.let { yield(TimedEntry(it, highlight = true)) } }
    }

    private fun readEntryTime(row: JsonElement): Instant? =
        row.takeIf(JsonElement::isJsonObject)?.asJsonObject?.entrySet()?.firstOrNull {
            it.key.lowercase(Locale.ROOT) in timeKeys && it.value.isJsonPrimitive
        }?.value?.asString?.let(::instant)
}
