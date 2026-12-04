package app.cameraderie.gallery.media

import app.cameraderie.gallery.media.edit.ResolvePackage
import app.cameraderie.gallery.protocol.GalleryCameraEvidence.Store
import org.junit.Assert.*
import org.junit.Test

class CameraClipDraftTest {
    private val proxy = ResolvePackage.Media(ResolvePackage.Rate(30), 3000, true)
    private val trim = CameraClipTrim(500, 2500, 1280, 720, proxy)

    @Test fun keepsTheWindowWhenTheVerifiedOriginalHasMatchingTimingAndFraming() {
        assertArrayEquals(floatArrayOf(500f, 2500f), trim.matchOriginal(proxy, 3840, 2160, 3000), 0f)
        assertArrayEquals(floatArrayOf(500f, 3001f),
            trim.copy(endMs = 3000).matchOriginal(proxy, 3840, 2160, 3001), 0f)
    }

    @Test fun rejectsIncompatiblePreviewTimingAndFraming() {
        assertNull(trim.matchOriginal(proxy.copy(startUs = 300_000), 3840, 2160, 3000))
        assertNull(trim.matchOriginal(proxy.copy(durationMs = 2900), 3840, 2160, 2900))
        assertNull(trim.matchOriginal(proxy.copy(rate = ResolvePackage.Rate(60)), 3840, 2160, 3000))
        assertNull(trim.matchOriginal(proxy, 3840, 1920, 3000))
    }

    @Test fun draftDownloadRetainsCameraAndStorageIdentity() {
        val source = GalleryDownloadQueue.Source("file", "DJI_0001.MP4", 500, Store.SD)
        val draft = CameraClipDraft("camera", source, trim, jobId = "job")
        val job = GalleryDownloadQueue.Job("job", "camera", source)
        assertTrue(draft.matches(job))
        assertFalse(draft.matches(job.copy(camera = "another camera")))
        assertFalse(draft.matches(job.copy(source = source.copy(store = Store.INTERNAL))))
    }
}
