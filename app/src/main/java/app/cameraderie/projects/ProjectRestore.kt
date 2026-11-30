package app.cameraderie.projects

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import app.cameraderie.gallery.media.AlbumMediaFile
import app.cameraderie.gallery.media.MediaImportTransaction
import app.cameraderie.gallery.media.history.ImportHistoryDraft
import app.cameraderie.gallery.media.history.ImportHistoryEntry
import app.cameraderie.gallery.media.history.ImportHistoryGate
import app.cameraderie.gallery.media.history.ImportHistoryReceipt
import app.cameraderie.gallery.media.history.ImportHistoryRepository
import app.cameraderie.gallery.media.history.ImportProvenance
import app.cameraderie.sony.SonyMediaStore
import app.cameraderie.sony.SonyOriginalVerification
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

internal object ProjectRestore {
    data class Result(val projectId: String, val restored: Int, val reused: Int)

    private data class Member(
        val index: Int,
        val media: ProjectMedia,
        val file: AlbumMediaFile,
        val receipt: ImportHistoryReceipt,
        val camera: String?,
        val quality: String?,
        val provenance: ImportProvenance,
        val offeredReduced: Boolean?,
        val companionFor: String?,
    )

    private data class Manifest(val project: Project, val shoots: List<ProjectShoot>, val members: List<Member>)

    fun restore(context: Context, store: ProjectStore, history: ImportHistoryRepository, source: Uri,
                signal: CancellationSignal, progress: (String) -> Unit): Result {
        val scratch = File(context.cacheDir, "project-restore")
        synchronized(this) {
            signal.throwIfCanceled()
            if (!scratch.isDirectory && !scratch.mkdirs()) throw IOException("Couldn’t prepare temporary restore storage.")
            // Only one restore runs in this process, including cleanup after process death.
            scratch.listFiles().orEmpty().filter { it.name.startsWith("backup-") }.forEach(File::delete)
            val staged = File.createTempFile("backup-", ".zip", scratch)
            try {
                progress("Reading backup…")
                val asset = context.contentResolver.openAssetFileDescriptor(source, "r", signal)
                    ?: throw IOException("Couldn’t open the selected backup.")
                val digest = MessageDigest.getInstance("SHA-256")
                asset.use {
                    DigestInputStream(it.createInputStream().buffered(), digest).use { input ->
                        staged.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                signal.throwIfCanceled()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
                return restoreStaged(context, store, history, staged, digest.digest().toHexString(), signal, progress)
            } finally {
                staged.delete()
            }
        }
    }

    internal fun restoreStaged(context: Context, store: ProjectStore, history: ImportHistoryRepository,
                               archive: File, archiveHash: String, signal: CancellationSignal,
                               progress: (String) -> Unit = {}): Result {
        val cancelled = { signal.isCanceled }
        progress("Checking backup…")
        val zip = try { ZipFile(archive) } catch (error: IOException) {
            throw IOException("Choose a complete Cameraderie backup ZIP.", error)
        }
        zip.use {
            val manifest = try { readManifest(zip) } catch (error: Exception) {
                throw IOException("This ZIP doesn’t contain a valid Cameraderie backup.", error)
            }
            val members = manifest.members
            // Preflight all members before publishing a single local file.
            for (member in members) {
                signal.throwIfCanceled()
                progress("Checking ${member.index} of ${members.size} files…")
                verifyMember(zip, member, cancelled)
            }
            signal.throwIfCanceled()
            history.reconcile(cancelled)
            val existing = history.list(cancelled).mapNotNull { entry ->
                ProjectMedia.from(entry)?.let { (it.name to it.sha256) to entry }
            }.groupBy({ it.first }, { it.second })
            val session = UUID.randomUUID().toString().takeLast(12)
            val mediaStore = SonyMediaStore(context, history)
            var restored = 0
            var reused = 0
            val references = members.map { member ->
                signal.throwIfCanceled()
                progress("Restoring ${member.index} of ${members.size} files…")
                val candidates = existing[member.media.name to member.media.sha256].orEmpty()
                    .sortedBy { it.draft.id != member.media.importId }
                val saved = candidates.firstOrNull { entry ->
                    runCatching {
                        history.local.snapshot(entry.draft.uri, signal)?.name == member.media.name &&
                            history.local.verify(entry, cancelled)
                    }.getOrDefault(false)
                }
                val local = if (saved != null) {
                    reused++
                    saved
                } else {
                    signal.throwIfCanceled()
                    publish(context, mediaStore, history, zip, member, archiveHash, session, cancelled).also { restored++ }
                }
                val verified = checkNotNull(ProjectMedia.from(local))
                check(verified.sha256 == member.media.sha256 && verified.name == member.media.name)
                member.media.copy(importId = verified.importId)
            }
            signal.throwIfCanceled()
            val id = store.restoreProject(manifest.project, manifest.shoots, references)
            return Result(id, restored, reused)
        }
    }

    private fun readManifest(zip: ZipFile): Manifest {
        val manifest = requireNotNull(zip.getEntry("manifest.json"))
        // Keep memory bounded even if the ZIP headers advertise a false size.
        require(manifest.size in 1..MAX_MANIFEST.toLong())
        val bytes = ByteArray(manifest.size.toInt())
        DataInputStream(zip.getInputStream(manifest)).use {
            it.readFully(bytes)
            require(it.read() == -1)
        }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.getInt("version") == 1 && json.getString("format") == "cameraderie-project-backup")
        val project = json.getJSONObject("project")
        val shoots = json.getJSONArray("shoots").let { rows ->
            List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                ProjectShoot(row.identifier("id"), row.title(), row.notes(), 0)
            }
        }
        val shootIds = shoots.map(ProjectShoot::id).toSet()
        require(shootIds.size == shoots.size)
        val scope = json.optional("shootId")
        require(scope == null || shootIds == setOf(scope))

        val files = json.getJSONArray("files")
        require(zip.size().toLong() == files.length().toLong() + 1)
        val originalIds = HashSet<String>()
        val hashes = HashSet<String>()
        val members = List(files.length()) { index ->
            val row = files.getJSONObject(index)
            val id = row.identifier("importId")
            val name = row.getString("name")
            val file = requireNotNull(AlbumMediaFile.document(name))
            val path = memberPath(index + 1, name)
            val hash = row.getString("sha256")
            require(originalIds.add(id) && hashes.add(hash) && path == row.getString("path"))
            val assigned = row.optional("shootId")
            require((assigned == null || assigned in shootIds) && (scope == null || assigned == scope))
            val receipt = ImportHistoryReceipt(
                row.getLong("bytes"), hash, row.getString("mime"), true,
                width = row.optionalInt("width"), height = row.optionalInt("height"),
                exifOrientation = row.optionalInt("exifOrientation"),
                captureDate = row.optional("captureDate"), captureTime = row.optional("captureTime"),
                captureOffset = row.optional("captureOffset"), captureSource = row.optional("captureSource"),
                indexingZone = row.optional("indexingZone"), displayName = name,
            )
            val entry = requireNotNull(zip.getEntry(path))
            require(!entry.isDirectory && entry.size == receipt.bytes)
            Member(index + 1, ProjectMedia(id, hash, name, assigned, row.getBoolean("selectedTake")), file, receipt,
                row.optional("camera"), row.optional("requestedQuality"),
                ImportProvenance.valueOf(row.getString("provenance")),
                row.takeUnless { it.isNull("offeredReduced") }?.getBoolean("offeredReduced"), row.optional("companionFor"))
        }
        return Manifest(Project(project.identifier("id"), project.title(), project.notes(), members.size), shoots, members)
    }

    private fun verifyMember(zip: ZipFile, member: Member, cancelled: () -> Boolean,
                             output: java.io.OutputStream? = null): SonyOriginalVerification.Receipt {
        val entry = checkNotNull(zip.getEntry(memberPath(member.index, member.file.name)))
        return try {
            zip.getInputStream(entry).use {
                SonyOriginalVerification.verify(it, member.receipt.bytes, false, cancelled, member.media.sha256, output)
            }
        } catch (error: IOException) {
            if (cancelled()) throw error
            throw IOException("Couldn’t verify ${member.file.name}. Check the backup file and available space.", error)
        }
    }

    private fun publish(context: Context, mediaStore: SonyMediaStore, history: ImportHistoryRepository, zip: ZipFile,
                        member: Member, archiveHash: String, session: String, cancelled: () -> Boolean): ImportHistoryEntry {
        val id = UUID.randomUUID().toString()
        val item = MediaImportTransaction.Item(id, member.file.name, member.receipt.bytes)
        val restored = SonyMediaStore.RestoredFile("${AlbumMediaFile.RESTORE_ROOT}$session-${member.index}/", member.receipt)
        val port = mediaStore.port(
            copy = { _, destination ->
                val output = checkNotNull(context.contentResolver.openOutputStream(destination, "w"))
                val verified = output.use { verifyMember(zip, member, cancelled, it) }
                MediaImportTransaction.Copied(verified.bytes, verified.sha256)
            },
            cancelled = cancelled,
            historyDraft = { _, destination ->
                ImportHistoryDraft(id, destination.toString(), item.name, item.bytes, System.currentTimeMillis(),
                    ImportProvenance.PROJECT_BACKUP_BYTES, requestedQuality = member.quality, cameraModel = member.camera,
                    sourceScope = archiveHash, sourceScopeKind = "PROJECT_BACKUP", sourceItemReference = member.media.importId,
                    offeredReduced = member.offeredReduced, companionFor = member.companionFor,
                    backupProvenance = member.provenance.takeUnless { it == ImportProvenance.PROJECT_BACKUP_BYTES })
            },
            documentFile = member.file,
            restoredFile = restored,
        )
        val result = ImportHistoryGate.process.importing { MediaImportTransaction().run(listOf(item), port, cancelled) }
        if (result.followUpFailed || result.reconciliationRequired) history.reconcile(cancelled)
        return history.store.find(id)?.takeIf { ProjectMedia.from(it) != null }
            ?: throw IOException("Couldn’t restore ${member.file.name}. Check available space and try again.")
    }

    private fun memberPath(index: Int, name: String) = "media/$index/${ProjectBackup.portableFilename(name)}"
    private fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)
    private fun JSONObject.optionalInt(key: String) = if (isNull(key)) null else getInt(key)
    private fun JSONObject.identifier(key: String) = getString(key).also { require(it.isNotBlank()) }
    private fun JSONObject.title() = getString("name").also { require(it.trim().length in 1..ProjectStore.MAX_NAME) }
    private fun JSONObject.notes() = getString("notes").also { require(it.length <= ProjectStore.MAX_NOTES) }
    private const val MAX_MANIFEST = 16 * 1024 * 1024
}
