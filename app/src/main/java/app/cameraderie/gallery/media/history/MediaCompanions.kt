package app.cameraderie.gallery.media.history

import app.cameraderie.gallery.media.AlbumMediaFile
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale

/** Verified originals stay separate records. This index groups them for display. */
internal class MediaCompanions(entries: List<ImportHistoryEntry>) {
    private data class Capture(
        val stem: String, val model: String, val day: LocalDate, val time: LocalTime, val offset: ZoneOffset?,
    )

    private val links: Map<String, List<ImportHistoryEntry>>

    init {
        val verified = entries.filter { entry ->
            entry.stage == ImportHistoryStage.COMPLETE && entry.receipt?.sha256 != null &&
                entry.draft.sourceProvenance in ORIGINAL_PROVENANCE && entry.draft.offeredReduced != true
        }
        val bySource = verified.filter { it.draft.companionParentReference == null }
            .mapNotNull { entry -> entry.draft.sourceItemReference?.let { it to entry } }
            .groupBy({ it.first }, { it.second })

        val companions = mutableMapOf<ImportHistoryEntry, MutableList<ImportHistoryEntry>>()
        val linked = mutableSetOf<String>()
        for (sidecar in verified) {
            val source = sidecar.draft.companionParentReference ?: continue
            val candidates = bySource[source].orEmpty().filter { compatible(it, sidecar) }
            val parent = candidates.filter { it.draft.folderTree == sidecar.draft.folderTree }.singleOrNull()
                ?: candidates.singleOrNull() ?: continue
            companions.getOrPut(parent, ::mutableListOf).add(sidecar)
            linked.add(parent.draft.id)
            linked.add(sidecar.draft.id)
        }

        val pairs = verified.asSequence()
            .filter { it.draft.id !in linked && it.draft.companionParentReference == null }
            .mapNotNull { entry -> capture(entry)?.let { it to entry } }
            .groupBy({ it.first }, { it.second })
        for (candidates in pairs.values) {
            val jpeg = candidates.filter(::isJpeg).singleOrNull() ?: continue
            val raw = candidates.filter(::isRaw).singleOrNull() ?: continue
            val jpegScope = jpeg.draft.sourceScope
            val rawScope = raw.draft.sourceScope
            if (jpegScope != null && rawScope != null && jpegScope != rawScope) continue
            companions.getOrPut(jpeg, ::mutableListOf).add(raw)
        }

        links = buildMap {
            for ((primary, related) in companions) {
                val group = listOf(primary) + related
                group.forEach { put(it.draft.id, group) }
            }
        }
    }

    val hasGroups get() = links.isNotEmpty()

    fun related(id: String): List<ImportHistoryEntry> = links[id].orEmpty().filter { it.draft.id != id }

    fun groups(visibleIds: List<String>, shoot: (String) -> String? = { null }): List<List<String>> {
        val visible = visibleIds.toHashSet()
        val seen = mutableSetOf<String>()
        return buildList {
            for (id in visibleIds) {
                if (!seen.add(id)) continue
                val currentShoot = shoot(id)
                val group = links[id]?.map { it.draft.id }?.filter { it in visible && shoot(it) == currentShoot }.orEmpty()
                add(group.ifEmpty { listOf(id) })
                seen.addAll(group)
            }
        }
    }

    private fun capture(entry: ImportHistoryEntry): Capture? {
        if (!isRaw(entry) && !isJpeg(entry)) return null
        val model = entry.draft.cameraModel?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return null
        val receipt = checkNotNull(entry.receipt)
        val day = receipt.captureDate?.let(LocalDate::parse) ?: return null
        val time = receipt.captureTime?.let(LocalTime::parse) ?: return null
        val stem = entry.draft.displayName.substringBeforeLast('.').lowercase(Locale.ROOT)
        val normalizedModel = if (model.startsWith("sony ilce-")) model.removePrefix("sony ") else model
        return Capture(stem, normalizedModel, day, time, receipt.captureOffset?.let(ZoneOffset::of))
    }

    private fun compatible(parent: ImportHistoryEntry, sidecar: ImportHistoryEntry): Boolean = when {
        isRaw(sidecar) -> isJpeg(parent)
        sidecar.receipt?.mime in WAV_MIME -> parent.receipt?.mime?.startsWith("video/") == true
        else -> false
    }

    private fun isJpeg(entry: ImportHistoryEntry) = entry.receipt?.mime == "image/jpeg" &&
        AlbumMediaFile.document(entry.draft.displayName)?.mime == "image/jpeg"

    private fun isRaw(entry: ImportHistoryEntry) = entry.receipt?.mime?.startsWith("image/") == true &&
        AlbumMediaFile.document(entry.draft.displayName)?.raw == true

    private companion object {
        val ORIGINAL_PROVENANCE =             setOf(ImportProvenance.OFFERED_CAMERA_BYTES, ImportProvenance.DOCUMENT_BYTES)
        val WAV_MIME = setOf("audio/wav", "audio/x-wav")
    }
}
