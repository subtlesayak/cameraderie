package app.cameraderie

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.cameraderie.io.readBounded
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.WindowInsets
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import app.cameraderie.gallery.media.DocumentFolder
import app.cameraderie.gallery.media.GalleryDownloadQueue
import app.cameraderie.gallery.media.GalleryQueueJournal
import app.cameraderie.gallery.media.history.ImportHistoryEntry
import app.cameraderie.gallery.media.history.ImportHistoryReceipt
import app.cameraderie.gallery.media.history.ImportHistoryRepository
import app.cameraderie.gallery.media.history.ImportHistoryStage
import app.cameraderie.gallery.media.history.ImportCompletionKind
import app.cameraderie.gallery.media.history.LocalMediaIdentity
import app.cameraderie.gallery.media.history.SqliteImportHistoryStore
import app.cameraderie.gallery.protocol.GalleryCameraEvidence.Store
import app.cameraderie.sony.SonyOriginalVerification
import app.cameraderie.ui.CameraderieActivity
import app.cameraderie.ui.UiKit
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.concurrent.Executors

class LibraryTransferActivity : CameraderieActivity() {
    private lateinit var model: LibraryTransferModel
    private var manifest: Uri? = null
    private var selectedTree: Uri? = null
    private val originalMediaAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val source = manifest
        val tree = selectedTree
        if (granted && source != null && tree != null) model.link(source, tree)
        else if (!granted) model.originalAccessDenied()
    }
    private val selectManifest = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val granted = runCatching { keepReadAccess(uri) }.isSuccess
            if (granted) {
                manifest = uri
                selectedTree = null
            }
            model.report(if (granted) "Transfer selected. Choose a folder or restore the queue." else "Couldn’t retain read access to the transfer file.")
        }
    }
    private val selectFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        val source = manifest
        if (folder != null && source != null) {
            val granted = runCatching { LocalMediaIdentity.requireFolderTree(folder.toString()); keepReadAccess(folder) }.isSuccess
            if (granted) {
                selectedTree = folder
                model.link(source, folder)
            } else model.report("Choose a folder on your phone, SD card, or USB storage and allow read access.")
        }
    }

    private fun keepReadAccess(uri: Uri) = contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manifest = savedInstanceState?.getString("manifest")?.let(Uri::parse)
        selectedTree = savedInstanceState?.getString("selectedTree")?.let(Uri::parse)
        model = ViewModelProvider(this)[LibraryTransferModel::class.java]
        val ui = UiKit(this)
        val (scroll, body) = ui.page()
        scroll.setBackgroundColor(ui.tone.background)
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        ui.add(body, ui.text("Relink OpenGrip library", UiKit.Type.title, bold = true).apply { isAccessibilityHeading = true }, 20)
        ui.add(body, ui.text("In OpenBridge, open Settings and choose Export transfer for Cameraderie. Select that file here, then choose each folder that holds your imports. Files are linked when their saved checksums match."), 12)
        val pick = ui.action("Choose transfer file", primary = true) { selectManifest.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        val folder = ui.action("Choose media folder") { selectFolder.launch(null) }
        val originals = ui.action("Allow original media access") {
            originalMediaAccess.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        val queue = ui.action("Restore download queue") { manifest?.let(model::restoreQueue) }
        listOf(pick, folder, originals, queue).forEach { ui.add(body, it, 12) }
        ui.add(body, ui.text("Restored downloads start from the beginning after you authorize and reconnect the same DJI camera."), 12)
        val status = ui.text("", secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(body, status, 16)
        setContentView(scroll)
        model.state.observe(this) { state ->
            status.text = state.message
            pick.isEnabled = !state.busy
            folder.isEnabled = !state.busy && manifest != null
            originals.visibility = if (state.needsOriginalAccess && manifest != null && selectedTree != null) {
                View.VISIBLE
            } else View.GONE
            originals.isEnabled = !state.busy
            queue.isEnabled = !state.busy && manifest != null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        manifest?.let { outState.putString("manifest", it.toString()) }
        selectedTree?.let { outState.putString("selectedTree", it.toString()) }
        super.onSaveInstanceState(outState)
    }
}

internal class LibraryTransferModel(application: Application) : AndroidViewModel(application) {
    data class State(val message: String, val busy: Boolean = false, val needsOriginalAccess: Boolean = false)
    val state = MutableLiveData(State("Choose the JSON file exported by OpenGrip."))
    private val app = application
    private val worker = Executors.newSingleThreadExecutor()
    private val cancelled = { Thread.currentThread().isInterrupted }

    fun report(message: String) { state.value = State(message) }

    fun originalAccessDenied() {
        if (state.value?.needsOriginalAccess == true) {
            state.value = state.value?.copy(message =
                "Original media access was declined. Previously linked files are available. To try the remaining photos, enable location metadata access in Android Settings, then choose the folder again.")
        }
    }

    fun link(manifest: Uri, tree: Uri) = run("Verifying files in the selected folder…") {
        val data = read(manifest)
        val receipts = data.getJSONArray("receipts")
        check(receipts.length() <= MAX_RECEIPTS)
        val history = ImportHistoryRepository.get(app)
        val store = history.store as SqliteImportHistoryStore
        val records = List(receipts.length()) { index -> receipts.getJSONObject(index) }
        val names = records.map { name(it) }.toSet()
        val byName = DocumentFolder.listNamed(app.contentResolver, tree, MAX_RECEIPTS, cancelled, names::contains).groupBy { it.name }
        val hasOriginalAccess = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        var needsOriginalAccess = false
        var linked = 0
        for (record in records) {
            if (cancelled()) throw InterruptedIOException()
            val receipt = store.decodeReceipt(record.getJSONObject("receipt")).copy(verifiedFolderFile = null)
            val hash = checkNotNull(receipt.sha256)
            val name = name(record)
            for (file in byName[name].orEmpty()) {
                if (cancelled()) throw InterruptedIOException()
                val readback = readChecksum(file.uri, receipt)
                if (readback != hash) {
                    if (readback == null || !receipt.mime.startsWith("image/")) continue
                    if (!hasOriginalAccess) {
                        needsOriginalAccess = true
                        continue
                    }
                    val media = runCatching { MediaStore.getMediaUri(app, file.uri) }.getOrNull() ?: continue
                    // Android 12 can grant the MediaStore URI without its require-original query.
                    if (readChecksum(media, receipt) != hash &&
                        readChecksum(MediaStore.setRequireOriginal(media), receipt) != hash) continue
                }
                val draft = store.decodeDraft(record.getJSONObject("draft")
                    .put("uri", file.uri.toString()).put("folderTree", tree.toString()))
                val time = record.optLong("completed", -1).takeIf { it >= 0 }
                val completion = record.optString("completionKind").takeIf { it.isNotEmpty() }?.let(ImportCompletionKind::valueOf)
                if (store.relink(ImportHistoryEntry(draft, ImportHistoryStage.COMPLETE, receipt, time, completion))) {
                    linked++
                    break
                }
            }
        }
        val result = "$linked of ${records.size} receipts linked from this folder."
        val next = if (needsOriginalAccess) {
            "Android may hide location metadata in some photos. Allow original media access to verify their full checksums and retry this folder."
        } else "Choose any other import folders to continue."
        State("$result $next", needsOriginalAccess = needsOriginalAccess)
    }

    private fun readChecksum(uri: Uri, receipt: ImportHistoryReceipt): String? = try {
        app.contentResolver.openInputStream(uri)?.use {
            SonyOriginalVerification.verify(it, receipt.bytes, false, cancelled).sha256
        }
    } catch (error: InterruptedIOException) {
        throw error
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }

    fun restoreQueue(manifest: Uri) = run("Restoring camera download entries…") {
        val rows = read(manifest).getJSONArray("queue")
        check(rows.length() <= GalleryDownloadQueue.MAX_FILES)
        val candidates = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val camera = row.getString("camera").also { check(HEX.matches(it)) }
            val file = row.getString("file").also { check(HEX.matches(it)) }
            val name = safeName(row.getString("name"))
            val bytes = row.getLong("bytes").also { check(it > 0) }
            camera to GalleryDownloadQueue.Source(file, name, bytes, Store.valueOf(row.getString("storage")))
        }
        val added = GalleryQueueJournal.get(app).restore(candidates)
        State("$added new downloads restored. Connect the same camera and refresh its library to start them.")
    }

    private fun name(record: JSONObject): String = safeName(record.getJSONObject("receipt").optString("actualName")
        .ifBlank { record.getJSONObject("draft").getString("name") })

    private fun safeName(value: String): String = value.also {
        check(it.length in 1..255 && it !in setOf(".", "..") && it.none { ch -> ch == '/' || ch == '\\' || ch.isISOControl() })
    }

    private fun read(uri: Uri): JSONObject {
        check(uri.scheme == "content")
        val bytes = checkNotNull(app.contentResolver.openInputStream(uri)).use { it.readBounded(MAX_BYTES) }
        return JSONObject(bytes.toString(Charsets.UTF_8)).also {
            check(it.getString("format") == "opengrip-library-transfer" && it.getInt("version") == 1)
        }
    }

    private fun run(message: String, work: () -> State) {
        if (state.value?.busy == true) return
        state.value = State(message, busy = true)
        worker.execute {
            val result = runCatching(work).getOrElse {
                State("Couldn’t complete the transfer. Check the selected file, folder access, and available queue space, then try again.")
            }
            state.postValue(result)
        }
    }

    override fun onCleared() { worker.shutdownNow() }

    companion object {
        private val HEX = Regex("[0-9a-f]{64}")
        private const val MAX_BYTES = 8 * 1024 * 1024
        private const val MAX_RECEIPTS = 10_000
    }
}
