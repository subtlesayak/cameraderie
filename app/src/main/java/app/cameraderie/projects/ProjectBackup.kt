package app.cameraderie.projects

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.cameraderie.gallery.media.FolderImportOutput
import app.cameraderie.gallery.media.history.ImportHistoryEntry
import app.cameraderie.gallery.media.history.ImportHistoryRepository
import app.cameraderie.sony.SonyOriginalVerification
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Copies verified Library files directly to a portable archive in the selected folder. */
internal object ProjectBackup {
    data class Result(val name: String, val count: Int, val receiptSaved: Boolean)

    fun save(context: Context, store: ProjectStore, history: ImportHistoryRepository, projectId: String,
             shootId: String?, folder: Uri, signal: CancellationSignal, progress: (String) -> Unit): Result {
        signal.throwIfCanceled()
        val snapshot = store.backupSnapshot(projectId, shootId) ?: throw IOException("This project or shoot is unavailable.")
        val entries = history.store.findAll(snapshot.media.map(ProjectMedia::importId).toSet())
        val resolver = context.contentResolver
        if (!DocumentsContract.isTreeUri(folder)) throw IOException("Choose a writable backup folder.")
        val treeId = DocumentsContract.getTreeDocumentId(folder)
        val root = DocumentsContract.buildDocumentUriUsingTree(folder, treeId)
        val rootInfo = FolderImportOutput.info(resolver, root, signal)
        if (rootInfo == null || rootInfo.flags and Document.FLAG_DIR_SUPPORTS_CREATE == 0) {
            throw IOException("Choose a folder where Cameraderie can create a backup.")
        }

        val base = backupName(snapshot)
        val stagedName = "$base.partial"
        val finalName = "$base.zip"
        var created: Uri? = null
        var createdName = stagedName

        fun ownDocument(uri: Uri): Boolean = uri.authority == folder.authority &&
            DocumentsContract.isDocumentUri(context, uri) && DocumentsContract.isTreeUri(uri) &&
            DocumentsContract.getTreeDocumentId(uri) == treeId

        val verified = try {
            signal.throwIfCanceled()
            val pending = DocumentsContract.createDocument(resolver, root, "application/octet-stream", stagedName)
                ?: throw IOException("Couldn’t create the backup in this folder.")
            if (!ownDocument(pending)) throw IOException("The backup folder returned an unexpected file.")
            val pendingInfo = FolderImportOutput.info(resolver, pending)
            if (pendingInfo?.name != stagedName) throw IOException("The folder couldn’t create $stagedName.")
            created = pending
            if (pendingInfo.flags and Document.FLAG_SUPPORTS_RENAME == 0) {
                throw IOException("Choose a folder where Cameraderie can rename the completed backup.")
            }

            val output = resolver.openAssetFileDescriptor(pending, "w", signal)
                ?: throw IOException("Couldn’t write to the backup folder.")
            val written = output.use {
                writeArchive(snapshot, entries, it.createOutputStream(), { signal.isCanceled }, progress) { entry ->
                    val local = history.local.snapshot(entry.draft.uri, signal)
                    if (local?.published != true) throw IOException("The saved file is unavailable.")
                    val asset = resolver.openAssetFileDescriptor(Uri.parse(entry.draft.uri), "r", signal)
                        ?: throw IOException("The saved file is unavailable.")
                    try { asset.createInputStream() } catch (error: Exception) { asset.close(); throw error }
                }
            }

            signal.throwIfCanceled()
            progress("Verifying saved backup…")
            val published = DocumentsContract.renameDocument(resolver, pending, finalName)
                ?: throw IOException("Couldn’t name the completed backup.")
            if (!ownDocument(published)) throw IOException("The backup folder returned an unexpected file.")
            created = published
            createdName = finalName
            val saved = FolderImportOutput.info(resolver, published, signal)
            if (saved?.name != finalName) throw IOException("Couldn’t confirm the saved backup name.")
            val readback = resolver.openAssetFileDescriptor(published, "r", signal)
                ?: throw IOException("Couldn’t reopen the saved backup.")
            readback.use {
                it.createInputStream().use { input -> verifyArchive(input, written, { signal.isCanceled }) }
            }
            BackupReceipt(finalName, System.currentTimeMillis(), written.bytes, written.sha256)
        } catch (error: Exception) {
            val owned = created
            if (owned != null && !runCatching { DocumentsContract.deleteDocument(resolver, owned) }.getOrDefault(false)) {
                throw IOException("Backup incomplete. Check the backup folder for $createdName.", error)
            }
            if (signal.isCanceled || error is InterruptedIOException || error is OperationCanceledException) {
                throw IOException("Backup cancelled.", error)
            }
            throw error
        }
        val recorded = runCatching { store.recordBackup(snapshot.media, verified) }.isSuccess
        return Result(finalName, snapshot.media.size, recorded)
    }

    internal fun writeArchive(snapshot: ProjectBackupSnapshot, entries: Map<String, ImportHistoryEntry>,
                              output: OutputStream, cancelled: () -> Boolean,
                              progress: (String) -> Unit = {}, open: (ImportHistoryEntry) -> InputStream): SonyOriginalVerification.Receipt {
        val digest = MessageDigest.getInstance("SHA-256")
        val counted = object : FilterOutputStream(output) {
            var bytes = 0L
                private set
            override fun write(b: Int) {
                out.write(b)
                bytes++
            }
            override fun write(b: ByteArray, offset: Int, length: Int) {
                out.write(b, offset, length)
                bytes += length
            }
        }
        val rows = JSONArray()
        ZipOutputStream(DigestOutputStream(counted, digest).buffered()).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            for ((index, item) in snapshot.media.withIndex()) {
                checkActive(cancelled)
                val entry = entries[item.importId]?.takeIf { ProjectMedia.from(it)?.sha256 == item.sha256 }
                    ?: throw IOException("The verified receipt for ${item.name} is unavailable.")
                val receipt = checkNotNull(entry.receipt)
                val relative = "media/${index + 1}/${portableFilename(item.name)}"
                progress("Backing up ${index + 1} of ${snapshot.media.size} files…")
                zip.putNextEntry(ZipEntry(relative))
                try {
                    open(entry).use {
                        SonyOriginalVerification.verify(it, receipt.bytes, false, cancelled, item.sha256, zip)
                    }
                } catch (error: IOException) {
                    checkActive(cancelled)
                    throw IOException("Couldn’t copy and verify ${item.name}. Check the saved file and backup space.", error)
                }
                zip.closeEntry()
                rows.put(manifestFile(item, entry, relative))
            }
            checkActive(cancelled)
            val project = JSONObject().put("id", snapshot.project.id)
                .put("name", snapshot.project.name).put("notes", snapshot.project.notes)
            val shoots = JSONArray(snapshot.shoots.map {
                JSONObject().put("id", it.id).put("name", it.name).put("notes", it.notes)
            })
            val manifest = JSONObject().put("version", 1).put("format", "cameraderie-project-backup")
                .put("project", project).putOpt("shootId", snapshot.shootId).put("shoots", shoots).put("files", rows)
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return SonyOriginalVerification.Receipt(counted.bytes, digest.digest().toHexString())
    }

    internal fun verifyArchive(input: InputStream, expected: SonyOriginalVerification.Receipt, cancelled: () -> Boolean) {
        try {
            SonyOriginalVerification.verify(input, expected.bytes, false, cancelled, expected.sha256)
        } catch (error: IOException) {
            checkActive(cancelled)
            throw IOException("The saved backup failed readback verification.", error)
        }
    }

    private fun manifestFile(item: ProjectMedia, entry: ImportHistoryEntry, relative: String): JSONObject {
        val receipt = checkNotNull(entry.receipt)
        return JSONObject().put("importId", item.importId).put("name", item.name).put("path", relative)
            .put("bytes", receipt.bytes).put("sha256", item.sha256).put("mime", receipt.mime)
            .put("sourceHashMatched", receipt.sourceHashMatched).put("provenance", entry.draft.sourceProvenance.name)
            .putOpt("camera", entry.draft.cameraModel).putOpt("companionFor", entry.draft.companionFor)
            .putOpt("requestedQuality", entry.draft.requestedQuality).putOpt("offeredReduced", entry.draft.offeredReduced)
            .putOpt("captureDate", receipt.captureDate).putOpt("captureTime", receipt.captureTime)
            .putOpt("captureOffset", receipt.captureOffset).putOpt("captureSource", receipt.captureSource)
            .putOpt("indexingZone", receipt.indexingZone).putOpt("importedAt", entry.completedAt)
            .putOpt("width", receipt.width).putOpt("height", receipt.height).putOpt("exifOrientation", receipt.exifOrientation)
            .putOpt("shootId", item.shootId).put("selectedTake", item.selectedTake)
            .apply {
                entry.draft.projectExport?.let { source ->
                    put("exportSource", JSONObject().put("importId", source.sourceImportId)
                        .put("sha256", source.sourceSha256))
                }
            }
    }

    private fun backupName(snapshot: ProjectBackupSnapshot): String {
        val label = snapshot.shoots.singleOrNull()?.name?.takeIf { snapshot.shootId != null } ?: snapshot.project.name
        val safe = label.replace(Regex("[^A-Za-z0-9_-]+"), "-").take(48).trim('-').ifEmpty { "Project" }
        return "Cameraderie-$safe-${Instant.now().toString().take(10)}-${UUID.randomUUID().toString().take(12)}"
    }

    internal fun portableFilename(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]|\\p{Cntrl}"), "_").trimEnd('.', ' ').takeIf { it.isNotBlank() } ?: "file"

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) throw InterruptedIOException("Backup cancelled.")
    }
}
