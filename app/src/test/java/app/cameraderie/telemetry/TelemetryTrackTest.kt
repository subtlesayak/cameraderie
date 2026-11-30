package app.cameraderie.telemetry

import app.cameraderie.gallery.media.history.ImportHistoryReceipt
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TelemetryTrackTest {
    @Test fun openGripCsvAndJsonKeepRideHighlightsSeparateAndAlignWithClip() {
        val csv = """type,timestamp,latitude,longitude,elevation_m,speed_mps,accuracy_m,segment
            sample,2026-01-01T00:00:01Z,1,2,,,,0
            sample,2026-01-01T00:00:05Z,1,2,,,,0
            marker,2026-01-01T00:00:00Z,,,,,,
            marker,2026-01-01T00:00:04.250Z,,,,,,
            marker,2026-01-01T00:00:20Z,,,,,,
        """.trimIndent()
        val json = """{"version":1,"samples":[{"timestamp":"2026-01-01T00:00:01Z"},{"timestamp":"2026-01-01T00:00:05Z"}],
            "markers":[{"timestamp":"2026-01-01T00:00:00Z"},{"timestamp":"2026-01-01T00:00:04.250Z"},{"timestamp":"2026-01-01T00:00:20Z"}]}"""
        val clip = Instant.parse("2026-01-01T00:00:02Z")
        val fromCsv = TelemetryTrack.read(csv.toByteArray(), RideFormat.CSV)
        val fromJson = TelemetryTrack.read(json.toByteArray(), RideFormat.JSON)
        assertEquals(fromCsv, fromJson)
        assertEquals(2, fromCsv.points)
        assertEquals(3, fromCsv.highlights.size)
        assertEquals(0L..3000L, fromCsv.overlap(clip, 6000, 0))
        assertEquals(listOf(2250L), fromCsv.alignedHighlights(clip, 6000L, 0L))
        assertEquals(listOf(3250L), fromCsv.alignedHighlights(clip, 6000L, 1000L))
    }

    @Test fun markerOnlyJsonCanAlignWithoutGpsSamples() {
        val json = """{"markers":[{"time":"2026-01-01T00:00:00.0004Z"},
            {"time":"2026-01-01T00:00:01.2505Z"}]}"""
        val ride = TelemetryTrack.read(json.toByteArray(), RideFormat.JSON)
        assertEquals(0, ride.points)
        assertEquals(listOf(1250L), ride.alignedHighlights(Instant.parse("2026-01-01T00:00:00.0005Z"), 2000, 0))
    }

    @Test fun csvOffsetsAlignClipAndTrackWindows() {
        val csv = "\uFEFFtimestamp,description\n\"2026-01-01T01:00:05Z\",\"turn, right\"\n2026-01-01T01:00:00Z,start"
        val ride = TelemetryTrack.read(csv.toByteArray(), RideFormat.CSV)
        val clip = Instant.parse("2026-01-01T01:00:03Z")
        assertEquals(2, ride.points)
        assertEquals(0L..2000L, ride.overlap(clip, 5000, 0))
        assertEquals(1000L..5000L, ride.overlap(clip, 5000, 4000))
        assertNull(ride.overlap(clip, 5000, -3000))
    }

    @Test fun jsonReadsEpochSecondsAndMillisecondsAndDoesNotGuessLocalTime() {
        val json = """{"samples":[{"time":"2026-01-01T01:00:00"},{"time":1767225600},{"timestamp_ms":1767225605000}]}"""
        val ride = TelemetryTrack.read(json.toByteArray(), RideFormat.JSON)
        assertEquals(2, ride.points)
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), ride.first)
        assertEquals(Instant.parse("2026-01-01T00:00:05Z"), ride.last)
    }

    @Test fun captureTimeUsesExplicitOffsetBeforeContainerMetadata() {
        val receipt = ImportHistoryReceipt(1, null, "video/mp4", false, captureDate = "2026-01-02",
            captureTime = "08:00:00", captureOffset = "+05:30")
        assertEquals(Instant.parse("2026-01-02T02:30:00Z"), TelemetryTrack.captureStart(receipt, "20260102T030000.000Z"))
        assertEquals(Instant.parse("2026-01-02T03:00:00Z"), TelemetryTrack.captureStart(receipt.copy(captureOffset = null), "20260102T030000.000Z"))
        assertNull(TelemetryTrack.captureStart(receipt.copy(captureOffset = null), null))
    }
}
