package app.cameraderie.telemetry

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InterruptedIOException
import java.io.StringWriter
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/** A continuous part of the ride with timing relative to a video cut. */
internal object GpxOverlay {
    data class Part(val startSeconds: Double, val endSeconds: Double, val bytes: ByteArray)

    private const val GPX = "http://www.topografix.com/GPX/1/1"
    private const val GPX_10 = "http://www.topografix.com/GPX/1/0"

    private data class Point(val time: Instant, val lat: Double, val lon: Double, val elevation: Double?)

    fun create(bytes: ByteArray, start: Instant, end: Instant, offsetMs: Long,
               cancelled: () -> Boolean): Sequence<Part> {
        require(start < end)
        val sourceStart = start.minusMillis(offsetMs)
        val sourceEnd = end.minusMillis(offsetMs)
        val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        if (text.contains("<!DOCTYPE", ignoreCase = true)) return emptySequence()
        val slices = try {
            readSlices(text, sourceStart, sourceEnd, cancelled)
        } catch (_: XmlPullParserException) {
            return emptySequence()
        }
        return slices.asSequence().map { points ->
            Part(seconds(sourceStart, points.first().time), seconds(sourceStart, points.last().time),
                serialize(points, offsetMs, cancelled))
        }
    }

    private fun readSlices(text: String, start: Instant, end: Instant, cancelled: () -> Boolean): List<List<Point>> {
        val reader = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        reader.setInput(text.reader())
        if (reader.nextTag() != XmlPullParser.START_TAG || reader.name != "gpx" ||
            reader.namespace !in setOf(GPX, GPX_10, "")) return emptyList()

        val namespace = reader.namespace
        val slices = mutableListOf<List<Point>>()
        var track = false
        while (reader.nextInside(1)) {
            checkActive(cancelled)
            if (reader.namespace != namespace) continue
            if (reader.depth == 2 && reader.name == "trk") {
                track = reader.eventType == XmlPullParser.START_TAG
            } else if (reader.eventType == XmlPullParser.START_TAG) {
                when {
                    track && reader.depth == 3 && reader.name == "trkseg" ->
                        readSegment(reader, "trkpt", start, end, cancelled, slices)
                    reader.depth == 2 && reader.name == "rte" ->
                        readSegment(reader, "rtept", start, end, cancelled, slices)
                }
            }
        }
        return slices
    }

    private fun readSegment(reader: XmlPullParser, pointName: String, start: Instant, end: Instant,
                            cancelled: () -> Boolean, slices: MutableList<List<Point>>) {
        val depth = reader.depth
        val namespace = reader.namespace
        var points = mutableListOf<Point>()
        var previous: Point? = null
        fun finish() {
            if (points.size >= 2) slices.add(points)
            points = mutableListOf()
            previous = null
        }
        while (reader.nextInside(depth)) {
            checkActive(cancelled)
            if (reader.eventType != XmlPullParser.START_TAG || reader.depth != depth + 1 ||
                reader.namespace != namespace || reader.name != pointName) continue
            val point = readPoint(reader, cancelled)
            if (point == null) {
                finish()
                continue
            }
            val prior = previous
            if (prior != null) {
                if (point.time == prior.time) continue
                if (point.time < prior.time) {
                    finish()
                } else {
                    if (prior.time < start && start < point.time) points.add(interpolate(prior, point, start))
                    if (prior.time < end && end < point.time) points.add(interpolate(prior, point, end))
                }
            }
            if (point.time >= start && point.time <= end) points.add(point)
            previous = point
        }
        finish()
    }

    private fun readPoint(reader: XmlPullParser, cancelled: () -> Boolean): Point? {
        val depth = reader.depth
        val namespace = reader.namespace
        val lat = reader.getAttributeValue("", "lat")?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
        val lon = reader.getAttributeValue("", "lon")?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
        var time: Instant? = null
        var elevation: Double? = null
        while (reader.nextInside(depth)) {
            checkActive(cancelled)
            if (reader.eventType != XmlPullParser.START_TAG || reader.depth != depth + 1 || reader.namespace != namespace) continue
            when (reader.name) {
                "time" -> time = TelemetryTrack.instant(reader.nextText())
                "ele" -> elevation = reader.nextText().toDoubleOrNull()?.takeIf(Double::isFinite)
            }
        }
        return if (lat != null && lon != null && time != null) Point(time, lat, wrapLongitude(lon), elevation) else null
    }

    private fun interpolate(left: Point, right: Point, time: Instant): Point {
        val fraction = seconds(left.time, time) / seconds(left.time, right.time)
        val lonDelta = wrapLongitude(right.lon - left.lon)
        val elevation = if (left.elevation != null && right.elevation != null)
            (left.elevation * (1 - fraction) + right.elevation * fraction).takeIf(Double::isFinite) else null
        return Point(time, left.lat * (1 - fraction) + right.lat * fraction,
            wrapLongitude(left.lon + lonDelta * fraction), elevation)
    }

    private fun serialize(points: List<Point>, offsetMs: Long, cancelled: () -> Boolean): ByteArray {
        val result = StringWriter()
        val writer = XmlPullParserFactory.newInstance().newSerializer()
        writer.setOutput(result)
        writer.startDocument("UTF-8", true)
        writer.setPrefix("", GPX)
        writer.startTag(GPX, "gpx").attribute("", "version", "1.1").attribute("", "creator", "Cameraderie")
        writer.startTag(GPX, "trk").startTag(GPX, "trkseg")
        for (point in points) {
            checkActive(cancelled)
            writer.startTag(GPX, "trkpt").attribute("", "lat", decimal(point.lat)).attribute("", "lon", decimal(point.lon))
            point.elevation?.let { writer.startTag(GPX, "ele").text(decimal(it)).endTag(GPX, "ele") }
            writer.startTag(GPX, "time").text(point.time.plusMillis(offsetMs).toString()).endTag(GPX, "time")
            writer.endTag(GPX, "trkpt")
        }
        writer.endTag(GPX, "trkseg").endTag(GPX, "trk").endTag(GPX, "gpx").endDocument()
        return result.toString().toByteArray(Charsets.UTF_8)
    }

    private fun XmlPullParser.nextInside(containerDepth: Int): Boolean =
        when (next()) {
            XmlPullParser.END_DOCUMENT -> false
            XmlPullParser.END_TAG -> depth > containerDepth
            else -> true
        }

    private fun wrapLongitude(lon: Double): Double = when {
        lon >= 180.0 -> lon - 360.0
        lon < -180.0 -> lon + 360.0
        else -> lon
    }
    private fun decimal(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    private fun seconds(from: Instant, to: Instant): Double =
        Duration.between(from, to).let { it.seconds + it.nano / 1_000_000_000.0 }

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) throw InterruptedIOException("GPX overlay export interrupted.")
    }
}
