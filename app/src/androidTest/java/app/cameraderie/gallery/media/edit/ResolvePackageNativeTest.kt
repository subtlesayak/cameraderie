package app.cameraderie.gallery.media.edit

import app.cameraderie.NativeChecks
import app.cameraderie.gallery.media.history.ProjectExportOrigin
import app.cameraderie.telemetry.RideFormat
import app.cameraderie.telemetry.RideStore
import app.cameraderie.telemetry.TelemetryTrack
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.random.Random

class ResolvePackageNativeTest {
    @Test fun readsTimelineAndProxyFromAndroidGeneratedArchive() {
        val context = NativeChecks.instance.targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "resolve-proxy-").toFile()
        try {
            val project = ResolvePackage.Project("Mountain pass", "project", "shoot")
            val source = ResolvePackage.Source("ride.MP4", "verified-import", 450_000, "a".repeat(64), 3840, 2160, "Action 6")
            val origin = ProjectExportOrigin(project.id, project.shootId, source.importId, source.sha256)
            val proxyBytes = Random(7).nextBytes(294_480)
            val store = VideoProxyStore(directory, ProxySource(source.importId, source.sha256))
            val proxy = proxyBytes.inputStream().use {
                store.attach("ride.LRF", proxyBytes.size.toLong(), it, { false }) { "mp4" }
            }
            val input = ResolvePackage.Input(source, Media3VideoEdit(TrimRange(0, 4_504), null, null),
                ResolvePackage.Media(ResolvePackage.Rate(24, true), 4_504, true), origin, null, proxy)
            val file = directory.resolve("resolve.zip")
            ResolvePackage.writeProject(file, project, sequenceOf(input))
            ZipFile(file).use { zip ->
                fun bytes(path: String) = zip.getInputStream(checkNotNull(zip.getEntry(path))).use { it.readBytes() }
                val manifest = JSONObject(String(bytes("manifest.json"), Charsets.UTF_8))
                val proxyInfo = manifest.getJSONArray("clips").getJSONObject(0).getJSONObject("proxy")
                val path = "clips/1/proxy/ride.mp4"
                assertEquals(proxy.sha256, proxyInfo.getString("sha256"))
                assertEquals(path, proxyInfo.getString("relativeUrl"))
                assertArrayEquals(proxyBytes, bytes(path))
                val timeline = JSONObject(String(bytes("timeline.otio"), Charsets.UTF_8))
                val clip = timeline.getJSONObject("tracks").getJSONArray("children").getJSONObject(0)
                    .getJSONArray("children").getJSONObject(0)
                assertEquals("DEFAULT_MEDIA", clip.getString("active_media_reference_key"))
                assertEquals(path, clip.getJSONObject("media_references").getJSONObject("PROXY_MEDIA").getString("target_url"))
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun exportsFrameAlignedGpxPartsWithAnOffsetAndARealGap() {
        val context = NativeChecks.instance.targetContext
        val file = Files.createTempFile(context.cacheDir.toPath(), "resolve-ride-", ".zip").toFile()
        try {
            val track = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">
                <trk><trkseg>
                <trkpt lat="10" lon="179.99"><ele>100</ele><time>2026-11-24T14:18:51Z</time></trkpt>
                <trkpt lat="10" lon="-179.99"><ele>200</ele><time>2026-11-24T14:18:51.500Z</time></trkpt>
                <trkpt lat="10" lon="-179.98"><ele>250</ele><time>2026-11-24T14:18:52Z</time></trkpt>
                </trkseg><trkseg>
                <trkpt lat="11" lon="5"><ele>400</ele><time>2026-11-24T14:18:53Z</time></trkpt>
                <trkpt lat="11" lon="6"><ele>500</ele><time>2026-11-24T14:18:55Z</time></trkpt>
                </trkseg></trk>
                </gpx>""".toByteArray()
            val capture = "2026-11-24T14:18:51Z"
            val offsetMs = 250L
            val alignment = JSONObject().put("captureStart", capture).put("offsetMs", offsetMs).toString().toByteArray()
            val ride = RideStore.ExportSnapshot("gpx", track, alignment, offsetMs, listOf(800, 2_600))
            val project = ResolvePackage.Project("Mountain pass", "project", "shoot")
            val source = ResolvePackage.Source("ride.MP4", "verified-import", 450_000, "a".repeat(64), 3840, 2160, "Action 6")
            val origin = ProjectExportOrigin(project.id, project.shootId, source.importId, source.sha256)
            val input = ResolvePackage.Input(source, Media3VideoEdit(TrimRange(500, 3_500), null, null),
                ResolvePackage.Media(ResolvePackage.Rate(24, true), 4_504, true), origin, ride)
            ResolvePackage.writeProject(file, project, sequenceOf(input))
            ZipFile(file).use { zip ->
                fun bytes(path: String) = zip.getInputStream(checkNotNull(zip.getEntry(path))).use { it.readBytes() }
                val manifest = JSONObject(String(bytes("manifest.json"), Charsets.UTF_8))
                val clip = manifest.getJSONArray("clips").getJSONObject(0)
                val rideInfo = clip.getJSONObject("ride")
                val overlays = rideInfo.getJSONArray("overlays")
                assertArrayEquals(track, bytes(rideInfo.getString("track")))
                assertArrayEquals(alignment, bytes(rideInfo.getString("alignment")))
                assertEquals(2, overlays.length())
                val first = overlays.getJSONObject(0)
                val second = overlays.getJSONObject(1)
                assertEquals(0.0, first.getDouble("startSeconds"), 1e-9)
                assertEquals(0.7495, first.getDouble("endSeconds"), 1e-9)
                assertEquals(1.7495, second.getDouble("startSeconds"), 1e-9)
                assertEquals(3.003, second.getDouble("endSeconds"), 1e-9)
                val firstGpx = bytes(first.getString("gpx"))
                val secondGpx = bytes(second.getString("gpx"))
                val firstTimeline = TelemetryTrack.read(firstGpx, RideFormat.GPX)
                val secondTimeline = TelemetryTrack.read(secondGpx, RideFormat.GPX)
                assertEquals(3, firstTimeline.points)
                assertEquals(2, secondTimeline.points)
                assertEquals(Instant.parse("2026-11-24T14:18:51.500500Z"), firstTimeline.first)
                assertEquals(Instant.parse("2026-11-24T14:18:54.503500Z"), secondTimeline.last)
                // The edge interpolation follows the short path across the antimeridian.
                val firstLongitude = checkNotNull(Regex("lon=\"([^\"]+)\"")
                    .find(firstGpx.toString(Charsets.UTF_8))).groupValues[1].toDouble()
                assertEquals(-179.99998, firstLongitude, 1e-8)
                listOf(first, second).forEach {
                    val path = it.getString("gpx")
                    val receipt = manifest.getJSONObject("files").getJSONObject(path)
                    val contents = bytes(path)
                    assertEquals(contents.size, receipt.getInt("bytes"))
                    assertEquals(sha256(contents), receipt.getString("sha256"))
                }
            }
        } finally { file.delete() }
    }

    @Test fun restoresLegacyRideHighlightsAndExportsThemInsideTheFractionalCut() {
        val context = NativeChecks.instance.targetContext
        val sourceHash = sha256(UUID.randomUUID().toString().toByteArray())
        val directory = File(context.noBackupFilesDir, "ride-telemetry/$sourceHash")
        val file = Files.createTempFile(context.cacheDir.toPath(), "resolve-highlights-", ".zip").toFile()
        try {
            check(directory.mkdirs())
            val capture = "2026-11-24T14:18:53Z"
            val track = """{"version":1,"samples":[{"timestamp":"$capture"}],"markers":[
                {"timestamp":"2026-11-24T14:18:53.244Z"},
                {"timestamp":"2026-11-24T14:18:53.255Z"},
                {"timestamp":"2026-11-24T14:18:53.850Z"},
                {"timestamp":"2026-11-24T14:18:57.252Z"},
                {"timestamp":"2026-11-24T14:18:57.255Z"}]}""".toByteArray()
            val trackHash = sha256(track)
            File(directory, "$trackHash.json").writeBytes(track)
            val originalAlignment = JSONObject().put("version", 1).put("name", "ride.json")
                .put("format", "JSON").put("sha256", trackHash).put("originalVideoSha256", sourceHash)
                .put("samples", 6).put("firstSample", capture).put("lastSample", "2026-11-24T14:18:57.255Z")
                .put("captureStart", capture).put("offsetMs", 250)
                .put("highlightMarkersMs", JSONArray(listOf(900, 1100))).toString().toByteArray()
            val alignment = File(directory, "alignment.json")
            alignment.writeBytes(originalAlignment)
            val ride = checkNotNull(RideStore.exportSnapshot(context, sourceHash, 4523))
            assertEquals(listOf(494L, 505L, 900L, 1100L, 4502L, 4505L), ride.markers)
            assertArrayEquals(track, ride.track)
            assertArrayEquals(originalAlignment, ride.alignment)
            assertArrayEquals(originalAlignment, alignment.readBytes())

            val project = ResolvePackage.Project("Mountain pass", "project", "shoot")
            val source = ResolvePackage.Source("ride.MP4", "verified-import", 450_000, sourceHash, 3840, 2160, "Action 6")
            val origin = ProjectExportOrigin(project.id, project.shootId, source.importId, sourceHash)
            val rate = ResolvePackage.Rate(24, true)
            val timecode = checkNotNull(SourceTimecode.fromFrames(1_735_044, rate, false))
            val input = ResolvePackage.Input(source, Media3VideoEdit(TrimRange(489, 4500), null, null),
                ResolvePackage.Media(rate, 4504, true, timecode = timecode), origin, ride)
            ResolvePackage.writeProject(file, project, sequenceOf(input))
            ZipFile(file).use { zip ->
                val manifest = zip.getInputStream(checkNotNull(zip.getEntry("manifest.json"))).use { inputStream ->
                    JSONObject(inputStream.reader(Charsets.UTF_8).readText())
                }
                val markers = manifest.getJSONArray("timelineMarkers")
                assertEquals(listOf(0L, 10L, 14L, 95L), List(markers.length(), markers::getLong))
                val clip = manifest.getJSONArray("clips").getJSONObject(0)
                assertEquals("20:04:53:12", clip.getJSONObject("source").getString("startTimecode"))
                assertEquals(12L, clip.getJSONObject("trim").getLong("inFrame"))
                val timeline = zip.getInputStream(checkNotNull(zip.getEntry("timeline.otio"))).use {
                    JSONObject(it.reader(Charsets.UTF_8).readText())
                }
                val tracks = timeline.getJSONObject("tracks").getJSONArray("children")
                for (index in 0 until tracks.length()) {
                    val node = tracks.getJSONObject(index).getJSONArray("children").getJSONObject(0)
                    val available = node.getJSONObject("media_reference").getJSONObject("available_range")
                    val sourceRange = node.getJSONObject("source_range")
                    assertEquals(1_735_044L, available.getJSONObject("start_time").getLong("value"))
                    assertEquals(1_735_056L, sourceRange.getJSONObject("start_time").getLong("value"))
                }
                val xml = zip.getInputStream(checkNotNull(zip.getEntry("timeline.xml"))).use {
                    it.reader(Charsets.UTF_8).readText()
                }
                check("<string>20:04:53:12</string><frame>1735044</frame><displayformat>NDF</displayformat>" in xml)
                check("<in>12</in><out>108</out>" in xml)
            }

            val store = RideStore(context, sourceHash, 4523)
            val restored = checkNotNull(store.get())
            assertEquals(1, restored.timeline.points)
            assertEquals(5, restored.timeline.highlights.size)
            store.save(restored.copy(offsetMs = 500))
            assertEquals(listOf(744L, 755L, 900L, 1100L, 1350L),
                RideStore.exportSnapshot(context, sourceHash, 4523)?.markers)
        } finally {
            directory.deleteRecursively()
            file.delete()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
