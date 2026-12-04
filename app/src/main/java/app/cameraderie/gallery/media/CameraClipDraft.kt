package app.cameraderie.gallery.media

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import app.cameraderie.gallery.media.edit.ProxyMedia
import app.cameraderie.gallery.media.edit.ResolvePackage
import app.cameraderie.gallery.media.edit.VerifiedVideo
import app.cameraderie.gallery.protocol.GalleryCameraEvidence.Store
import org.json.JSONObject
import java.io.IOException

internal data class CameraClipTrim(
    val startMs: Long,
    val endMs: Long,
    val width: Int,
    val height: Int,
    val timing: ResolvePackage.Media,
) {
    init {
        require(width > 0 && height > 0 && startMs >= 0 && endMs > startMs && endMs <= timing.durationMs)
    }

    fun matchOriginal(
        original: ResolvePackage.Media, originalWidth: Int, originalHeight: Int, durationMs: Long,
    ): FloatArray? {
        if (!ProxyMedia.compatible(original, timing, originalWidth, originalHeight, width, height)) return null
        val end = if (endMs == timing.durationMs) durationMs else endMs.coerceAtMost(durationMs)
        if (end <= startMs) return null
        return floatArrayOf(startMs.toFloat(), end.toFloat())
    }

    fun matchOriginal(original: VerifiedVideo): FloatArray? = matchOriginal(
        ResolvePackage.Media.inspect(original), original.width, original.height, original.durationMs,
    )

    companion object {
        /** A read-only view over the open playback cache. The player still owns its lifetime. */
        fun inspect(source: GalleryClipDataSource, startMs: Long, endMs: Long, durationMs: Long): CameraClipTrim {
            val reader = MediaExtractor()
            try {
                reader.setDataSource(object : MediaDataSource() {
                    override fun getSize() = source.getSize()
                    override fun readAt(position: Long, bytes: ByteArray, offset: Int, size: Int) =
                        source.readAt(position, bytes, offset, size)
                    override fun close() = Unit
                })
                val video = ResolvePackage.Media.videoTrack(reader)
                val format = reader.getTrackFormat(video)
                val rotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
                val width = format.getInteger(MediaFormat.KEY_WIDTH, 0)
                val height = format.getInteger(MediaFormat.KEY_HEIGHT, 0)
                val timing = ResolvePackage.Media.inspect(reader, video, durationMs)
                val end = endMs.coerceAtMost(timing.durationMs)
                if (end <= startMs || width <= 0 || height <= 0) {
                    throw IOException("Couldn’t verify the preview timing.")
                }
                return if (rotation % 180 == 0) CameraClipTrim(startMs, end, width, height, timing)
                    else CameraClipTrim(startMs, end, height, width, timing)
            } finally {
                reader.release()
            }
        }
    }
}

internal data class CameraClipDraft(
    val camera: String,
    val source: GalleryDownloadQueue.Source,
    val trim: CameraClipTrim,
    val jobId: String? = null,
    val importId: String? = null,
) {
    val key get() = "$camera/${source.identity}"
    fun matches(job: GalleryDownloadQueue.Job) = job.camera == camera && job.source == source

    fun encode(): String {
        val timing = trim.timing
        return JSONObject().put("camera", camera).put("file", source.identity)
            .put("store", source.store.name).put("name", source.name).put("bytes", source.bytes)
            .put("start", trim.startMs).put("end", trim.endMs).put("width", trim.width).put("height", trim.height)
            .put("duration", timing.durationMs).put("startUs", timing.startUs).put("audio", timing.audio)
            .put("rate", timing.rate.timebase).put("ntsc", timing.rate.ntsc)
            .put("job", jobId).put("import", importId).toString()
    }

    companion object {
        fun decode(value: String): CameraClipDraft {
            val row = JSONObject(value)
            val source = GalleryDownloadQueue.Source(
                row.getString("file"), row.getString("name"), row.getLong("bytes"), Store.valueOf(row.getString("store")),
            )
            val timing = ResolvePackage.Media(
                ResolvePackage.Rate(row.getInt("rate"), row.getBoolean("ntsc")),
                row.getLong("duration"), row.getBoolean("audio"), row.getLong("startUs"),
            )
            val trim = CameraClipTrim(
                row.getLong("start"), row.getLong("end"), row.getInt("width"), row.getInt("height"), timing,
            )
            return CameraClipDraft(
                row.getString("camera"), source, trim,
                row.optString("job").ifEmpty { null }, row.optString("import").ifEmpty { null },
            )
        }
    }
}

internal class CameraClipDrafts(context: Context) {
    private val prefs = context.getSharedPreferences("camera-clip-drafts", Context.MODE_PRIVATE)

    fun find(key: String): CameraClipDraft? =
        prefs.getString(key, null)?.let { runCatching { CameraClipDraft.decode(it) }.getOrNull() }

    fun list(): List<CameraClipDraft> = prefs.all.keys.mapNotNull(::find).sortedBy { it.source.name }
    fun save(draft: CameraClipDraft): Boolean = prefs.edit().putString(draft.key, draft.encode()).commit()
    fun remove(draft: CameraClipDraft): Boolean = prefs.edit().remove(draft.key).commit()
}
