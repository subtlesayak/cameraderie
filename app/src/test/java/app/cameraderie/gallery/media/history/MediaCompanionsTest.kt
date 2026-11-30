package app.cameraderie.gallery.media.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCompanionsTest {
    @Test fun groupsVerifiedRawAndJpegWithMatchingCaptureAndKeepsFilteredMembersVisible() {
        val jpg = entry(1, "DSC01028.JPG", "image/jpeg")
        val raw = entry(2, "dsc01028.ARW", "image/x-sony-arw", model = "ILCE-6400")
        val earlier = entry(3, "DSC01028.ARW", "image/x-sony-arw", time = "14:17:01")
        val reduced = entry(4, "DSC01028.jpeg", "image/jpeg").let {
            it.copy(draft = it.draft.copy(provenance = ImportProvenance.PHONE_JPEG_REDUCTION, offeredReduced = true))
        }
        val links = MediaCompanions(listOf(raw, earlier, reduced, jpg))
        assertEquals(listOf(listOf("1", "2"), listOf("3"), listOf("4")), links.groups(listOf("2", "3", "4", "1")))
        assertEquals(listOf(listOf("2")), links.groups(listOf("2")))
        assertEquals(listOf(jpg), links.related("2"))
        assertEquals(listOf(raw), links.related("1"))
        assertEquals(listOf(listOf("2"), listOf("1")), links.groups(listOf("2", "1")) { "shoot-$it" })
    }

    @Test fun leavesAmbiguousAndUnverifiedMatchesAsIndividualFiles() {
        val jpg = entry(1, "DSC01028.JPG", "image/jpeg")
        val raw = entry(2, "DSC01028.ARW", "image/x-sony-arw")
        val secondRaw = entry(3, "DSC01028.ARW", "image/x-sony-arw")
        val unchecked = jpg.copy(receipt = jpg.receipt?.copy(sha256 = null, sourceHashMatched = false))
        val differentCamera = raw.copy(draft = raw.draft.copy(cameraModel = "Sony ILCE-7M3"))
        val differentScope = raw.copy(draft = raw.draft.copy(sourceScope = "other-body"))
        val firstScope = jpg.copy(draft = jpg.draft.copy(sourceScope = "first-body"))
        assertTrue(MediaCompanions(listOf(jpg, raw, secondRaw)).related("1").isEmpty())
        assertTrue(MediaCompanions(listOf(unchecked, raw)).related("1").isEmpty())
        assertTrue(MediaCompanions(listOf(jpg, differentCamera)).related("1").isEmpty())
        assertTrue(MediaCompanions(listOf(firstScope, differentScope)).related("1").isEmpty())
    }

    @Test fun linksCameraWavByExactParentReferenceAndRejectsFilenameOnlyMatches() {
        val parent = entry(1, "DJI_0123.MP4", "video/mp4").let {
            it.copy(draft = it.draft.copy(sourceItemReference = "camera-video-reference"))
        }
        val unrelated = entry(2, "DJI_0123.WAV", "audio/wav")
        val companion = entry(3, "DJI_0123.WAV", "audio/wav").let {
            it.copy(draft = it.draft.copy(companionFor = parent.draft.displayName,
                companionParentReference = parent.draft.sourceItemReference))
        }
        val links = MediaCompanions(listOf(unrelated, companion, parent))
        assertEquals(listOf(companion), links.related("1"))
        assertTrue(links.related("2").isEmpty())
        assertEquals(listOf(listOf("2"), listOf("1", "3")), links.groups(listOf("2", "3", "1")))
    }

    private fun entry(id: Int, name: String, mime: String, model: String = "Sony ILCE-6400",
                      time: String = "14:18:53") = ImportHistoryEntry(
        ImportHistoryDraft(id.toString(), "content://media/external_primary/images/media/$id", name, 64,
            0, ImportProvenance.DOCUMENT_BYTES, cameraModel = model),
        ImportHistoryStage.COMPLETE,
        ImportHistoryReceipt(64, "a".repeat(64), mime, true, captureDate = "2026-11-24", captureTime = time)
    )
}
