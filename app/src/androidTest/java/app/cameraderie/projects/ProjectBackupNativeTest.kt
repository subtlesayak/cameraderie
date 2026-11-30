package app.cameraderie.projects

import app.cameraderie.NativeChecks
import app.cameraderie.gallery.media.history.ImportHistoryDraft
import app.cameraderie.gallery.media.history.ImportHistoryEntry
import app.cameraderie.gallery.media.history.ImportHistoryReceipt
import app.cameraderie.gallery.media.history.ImportHistoryStage
import app.cameraderie.gallery.media.history.ImportProvenance
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

class ProjectBackupNativeTest {
    @Test fun savesExactOriginalsAndAnOrderedProjectAndKeepsTheirVerifiedReceipt() {
        val context = NativeChecks.instance.targetContext
        val db = "backup-test-${UUID.randomUUID()}.db"
        val output = File.createTempFile("project-backup-", ".zip", context.cacheDir)
        val raw = "raw-camera-fixture".toByteArray()
        val jpeg = "different-jpeg-fixture".toByteArray()
        val photo = entry(1, "ridge.jpg", "image/jpeg", jpeg, "Sony a6400")
        val video = entry(2, "ridge.jpg", "video/mp4", raw, "Osmo Action 6")
        val entries = listOf(photo, video).associateBy { it.draft.id }
        try {
            val backup = ProjectStore(context, db).use { store ->
                val id = store.create("Malaysian Diaries", "Hill road")
                val first = store.createShoot(id, "Day 1", "Departure")
                val second = store.createShoot(id, "Day 2", "Mountain pass")
                store.addMedia(id, listOf(photo), first)
                store.addMedia(id, listOf(video), second)
                store.setSelectedTake(id, video.draft.id, true)

                val shoot = checkNotNull(store.backupSnapshot(id, second))
                assertEquals(listOf(second), shoot.shoots.map(ProjectShoot::id))
                assertEquals(listOf(video.draft.id), shoot.media.map(ProjectMedia::importId))
                assertNull(store.backupSnapshot(id, "absent"))

                val snapshot = checkNotNull(store.backupSnapshot(id, null))
                val verified = ProjectBackup.writeArchive(snapshot, entries, output.outputStream(), { false }) { entry ->
                    (if (entry == photo) jpeg else raw).inputStream()
                }
                output.inputStream().use { ProjectBackup.verifyArchive(it, verified) { false } }
                assertEquals(verified.bytes, output.length())
                assertEquals(verified.sha256, sha256(output.readBytes()))
                ZipFile(output).use { zip ->
                    fun bytes(path: String) = zip.getInputStream(checkNotNull(zip.getEntry(path))).use { it.readBytes() }
                    val manifest = JSONObject(bytes("manifest.json").toString(Charsets.UTF_8))
                    assertEquals("Malaysian Diaries", manifest.getJSONObject("project").getString("name"))
                    assertEquals("Hill road", manifest.getJSONObject("project").getString("notes"))
                    assertEquals(first, manifest.getJSONArray("shoots").getJSONObject(0).getString("id"))
                    assertEquals("Mountain pass", manifest.getJSONArray("shoots").getJSONObject(1).getString("notes"))
                    val files = manifest.getJSONArray("files")
                    val savedPhoto = files.getJSONObject(0)
                    val savedVideo = files.getJSONObject(1)
                    assertEquals("media/1/ridge.jpg", savedPhoto.getString("path"))
                    assertEquals("media/2/ridge.jpg", savedVideo.getString("path"))
                    assertArrayEquals(jpeg, bytes(savedPhoto.getString("path")))
                    assertArrayEquals(raw, bytes(savedVideo.getString("path")))
                    assertEquals(sha256(raw), savedVideo.getString("sha256"))
                    assertEquals(second, savedVideo.getString("shootId"))
                    assertTrue(savedVideo.getBoolean("selectedTake"))
                    assertEquals("2026-11-24", savedPhoto.getString("captureDate"))
                }
                BackupReceipt("Verified.zip", 10, verified.bytes, verified.sha256).also { receipt ->
                    store.recordBackup(snapshot.media, receipt)
                    store.moveMedia(id, video.draft.id, first)
                    store.recordBackup(snapshot.media, receipt.copy(name = "Earlier.zip", verifiedAt = 9))
                }
            }
            ProjectStore(context, db).use { store ->
                val hash = checkNotNull(video.receipt?.sha256)
                assertEquals(backup, store.lastBackup(video.draft.id, hash))
                assertNull(store.lastBackup(video.draft.id, sha256(jpeg)))
            }
        } finally {
            output.delete()
            context.deleteDatabase(db)
        }
    }

    @Test fun rejectsChangedSourcesAndDamagedDestinations() {
        val bytes = "exact-original".toByteArray()
        val original = entry(3, "ride.MP4", "video/mp4", bytes, "Osmo Action 6")
        val item = checkNotNull(ProjectMedia.from(original))
        val snapshot = ProjectBackupSnapshot(Project("project", "Diaries", "", 1), emptyList(), null, listOf(item))
        val entries = mapOf(item.importId to original)
        val changed = bytes.copyOf().apply { this[0] = 0 }
        assertThrows(IOException::class.java) {
            ProjectBackup.writeArchive(snapshot, entries, ByteArrayOutputStream(), { false }) { changed.inputStream() }
        }
        assertThrows(InterruptedIOException::class.java) {
            ProjectBackup.writeArchive(snapshot, entries, ByteArrayOutputStream(), { true }) { bytes.inputStream() }
        }
        val output = ByteArrayOutputStream()
        val receipt = ProjectBackup.writeArchive(snapshot, entries, output, { false }) { bytes.inputStream() }
        val damaged = output.toByteArray().apply { this[lastIndex - 2] = 7 }
        assertThrows(IOException::class.java) {
            ProjectBackup.verifyArchive(damaged.inputStream(), receipt) { false }
        }
    }

    private fun entry(id: Int, name: String, mime: String, bytes: ByteArray, model: String) = ImportHistoryEntry(
        ImportHistoryDraft("import-$id", "content://media/external_primary/file/$id", name, bytes.size.toLong(),
            1, ImportProvenance.DOCUMENT_BYTES, cameraModel = model),
        ImportHistoryStage.COMPLETE,
        ImportHistoryReceipt(bytes.size.toLong(), sha256(bytes), mime, true, captureDate = "2026-11-24")
    )

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
}
