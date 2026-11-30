package app.cameraderie.gallery.media.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class VideoProxyStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun verifiedProxyIsScopedToAnExactOriginalAndSurvivesARejectedReplacement() {
        val original = ProxySource("import", "a".repeat(64))
        val store = VideoProxyStore(folder.root, original)
        val bytes = "proxy".toByteArray()
        val attached = bytes.inputStream().use {
            store.attach("camera.LRF", bytes.size.toLong(), it, { false }) { "mp4" }
        }
        assertEquals(attached, VideoProxyStore(folder.root, original).read())
        assertEquals("camera.LRF", attached.name)
        assertEquals("mp4", attached.extension)
        assertTrue(bytes.contentEquals(attached.file.readBytes()))
        assertNull(VideoProxyStore(folder.root, original.copy(importId = "other import")).read())
        assertNull(VideoProxyStore(folder.root, original.copy(sha256 = "b".repeat(64))).read())
        bytes.inputStream().use {
            assertThrows(IOException::class.java) {
                store.attach("replacement.mp4", bytes.size.toLong(), it, { false }) { throw IOException("Timing differs") }
            }
        }
        assertEquals(attached, store.read())
        val replacement = "replacement proxy".byteInputStream().use {
            store.attach("another proxy.mov", null, it, { false }) { "mov" }
        }
        assertEquals(replacement, store.read())
        assertFalse(attached.file.exists())
        store.remove()
        assertNull(store.read())
        assertFalse(replacement.file.exists())
    }

    @Test fun rejectsAProxyWithAnOffsetDifferentRateOrDifferentDuration() {
        val original = ResolvePackage.Media(ResolvePackage.Rate(24, true), 4504, true)
        fun matches(proxy: ResolvePackage.Media) = ProxyMedia.compatible(original, proxy, 3840, 2160, 1280, 720)
        assertTrue(matches(original.copy(durationMs = 4505)))
        assertFalse(matches(original.copy(startUs = 41_708)))
        assertFalse(matches(original.copy(durationMs = 4400)))
        assertFalse(matches(original.copy(rate = ResolvePackage.Rate(24))))
        assertFalse(matches(original.copy(audio = false)))
        assertFalse(ProxyMedia.compatible(original, original, 3840, 2160, 720, 1280))
    }
}
