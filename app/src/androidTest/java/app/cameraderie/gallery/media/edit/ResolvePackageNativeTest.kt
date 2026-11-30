package app.cameraderie.gallery.media.edit

import app.cameraderie.NativeChecks
import app.cameraderie.gallery.media.history.ProjectExportOrigin
import app.cameraderie.telemetry.RideFormat
import app.cameraderie.telemetry.RideStore
import app.cameraderie.telemetry.TelemetryTrack
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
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
                    val hash = MessageDigest.getInstance("SHA-256").digest(contents)
                        .joinToString("") { byte -> "%02x".format(byte) }
                    assertEquals(hash, receipt.getString("sha256"))
                }
            }
        } finally { file.delete() }
    }
}
