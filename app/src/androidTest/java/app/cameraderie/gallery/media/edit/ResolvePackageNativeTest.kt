package app.cameraderie.gallery.media.edit

import app.cameraderie.NativeChecks
import app.cameraderie.gallery.media.history.ProjectExportOrigin
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files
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
}
