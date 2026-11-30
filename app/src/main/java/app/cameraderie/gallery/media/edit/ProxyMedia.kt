package app.cameraderie.gallery.media.edit

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs

internal object ProxyMedia {
    fun attach(resolver: ContentResolver, store: VideoProxyStore, original: VerifiedVideo, uri: Uri,
               signal: CancellationSignal): VideoProxy {
        val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null, signal)?.use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0) to if (cursor.isNull(1)) null else cursor.getLong(1).takeIf { it >= 0 }
        } ?: throw IOException("Couldn’t read the selected proxy.")
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension !in setOf("mp4", "mov", "lrf")) throw IOException("Choose an MP4, MOV, or DJI LRF proxy.")
        if (extension == "lrf" && !name.substringBeforeLast('.').equals(original.name.substringBeforeLast('.'), true)) {
            throw IOException("Choose the LRF with the same base name as this original.")
        }
        val source = ResolvePackage.Media.inspect(original)
        val asset = resolver.openAssetFileDescriptor(uri, "r", signal)
            ?: throw IOException("Couldn’t open the selected proxy.")
        return asset.use {
            it.createInputStream().use { input ->
                store.attach(name, size, input, { signal.isCanceled }) { file -> checkTiming(source, original, file) }
            }
        }
    }

    private fun checkTiming(source: ResolvePackage.Media, original: VerifiedVideo, file: File): String {
        val info = MediaMetadataRetriever().use { reader ->
            reader.setDataSource(file.path)
            fun value(key: Int) = reader.extractMetadata(key)
            val width = value(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = value(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = value(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val duration = value(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val container = when (value(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)) {
                "video/mp4" -> "mp4"
                "video/quicktime" -> "mov"
                else -> throw IOException("The proxy container must be MP4 or MOV.")
            }
            val frame = if (rotation % 180 == 0) width to height else height to width
            ClipInfo(frame.first, frame.second, duration, container)
        }
        val proxy = ResolvePackage.Media.inspect(file, info.duration)
        if (source.timecode != null && proxy.timecode != null && source.timecode != proxy.timecode) {
            throw IOException("Choose a proxy with the original’s starting timecode.")
        }
        if (!compatible(source, proxy, original.width, original.height, info.width, info.height)) {
            throw IOException("Choose a full-length proxy that matches the original’s frame rate, framing, timing, and audio.")
        }
        return info.container
    }

    internal fun compatible(source: ResolvePackage.Media, proxy: ResolvePackage.Media,
                            width: Int, height: Int, proxyWidth: Int, proxyHeight: Int): Boolean {
        if (width <= 0 || height <= 0 || proxyWidth !in 1..width || proxyHeight !in 1..height) return false
        if (source.rate != proxy.rate || source.audio != proxy.audio) return false
        if (source.rate.frames(source.durationMs) != proxy.rate.frames(proxy.durationMs)) return false
        if (abs(source.startUs.toDouble() - proxy.startUs) > 500_000 / source.rate.fps) return false
        return abs(proxyWidth.toDouble() * height / (proxyHeight.toDouble() * width) - 1) <= 0.01
    }

    private data class ClipInfo(val width: Int, val height: Int, val duration: Long, val container: String)
}
