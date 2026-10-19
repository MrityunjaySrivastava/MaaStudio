package com.maastudio.app

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import java.math.RoundingMode
import java.util.Locale

internal data class TrimRange(val startMs: Long, val endMs: Long) {
    init {
        require(startMs >= 0 && endMs > startMs)
    }
    val durationMs: Long get() = endMs - startMs
}

internal data class EditableClip(
    val uri: String,
    val filename: String,
    val durationMs: Long?,
    val trim: TrimRange?,
    val accessible: Boolean
) {
    val effectiveDurationMs: Long? get() = trim?.durationMs ?: durationMs
    val isTrimmed: Boolean get() = trim != null &&
        (trim.startMs != 0L || trim.endMs != durationMs)
}

/** Unknown source durations must never be silently counted as zero. */
internal fun totalDurationMs(clips: List<EditableClip>): Long? {
    var total = 0L
    for (clip in clips) {
        val duration = clip.effectiveDurationMs ?: return null
        if (duration <= 0 || Long.MAX_VALUE - total < duration) return null
        total += duration
    }
    return total
}

/** Source selection and editing sequence are separate: removal here never deletes media. */
internal class ClipEditingState {
    var clips by mutableStateOf<List<EditableClip>>(emptyList())
        private set
    private var excludedUris = setOf<String>()

    fun syncSources(videos: List<SelectedVideo>) {
        val uniqueVideos = videos.distinctBy { it.uri }
        val sources = uniqueVideos.associateBy { it.uri }
        excludedUris = excludedUris.intersect(sources.keys)
        val retained = clips.mapNotNull { clip ->
            sources[clip.uri]?.let { source ->
                clip.copy(filename = source.filename, accessible = source.accessible)
            }
        }
        val retainedUris = retained.map { it.uri }.toSet()
        clips = retained + uniqueVideos.filter { it.uri !in retainedUris && it.uri !in excludedUris }.map {
            val duration = it.durationMs?.takeIf { value -> value > 0 }
            EditableClip(it.uri, it.filename, duration, duration?.let { end -> TrimRange(0, end) }, it.accessible)
        }
        uniqueVideos.forEach { source -> source.durationMs?.let { setDuration(source.uri, it) } }
    }

    fun setDuration(uri: String, durationMs: Long) {
        if (durationMs <= 0) return
        clips = clips.map { clip ->
            if (clip.uri != uri) clip else {
                val wasFullRange = clip.trim == null ||
                    (clip.trim.startMs == 0L && clip.trim.endMs == clip.durationMs)
                val end = (if (wasFullRange) durationMs else clip.trim!!.endMs).coerceIn(1L, durationMs)
                val start = (clip.trim?.startMs ?: 0L).coerceIn(0L, end - 1)
                clip.copy(durationMs = durationMs, trim = TrimRange(start, end))
            }
        }
    }

    fun setTrim(uri: String, range: TrimRange): Boolean {
        val clip = clips.find { it.uri == uri } ?: return false
        val duration = clip.durationMs ?: return false
        if (range.endMs > duration) return false
        clips = clips.map { if (it.uri == uri) it.copy(trim = range) else it }
        return true
    }

    fun resetTrim(uri: String) {
        val duration = clips.find { it.uri == uri }?.durationMs ?: return
        setTrim(uri, TrimRange(0, duration))
    }

    fun move(uri: String, offset: Int) {
        val index = clips.indexOfFirst { it.uri == uri }
        val target = index + offset
        if (index < 0 || target !in clips.indices) return
        clips = clips.toMutableList().apply { add(target, removeAt(index)) }
    }

    fun remove(uri: String) {
        excludedUris = excludedUris + uri
        clips = clips.filterNot { it.uri == uri }
    }

    companion object {
        // Instance state only; no project files, preferences or database are written.
        val StateSaver = Saver<ClipEditingState, Bundle>(
            save = { state -> Bundle().apply {
                putStringArrayList("excluded", ArrayList(state.excludedUris))
                putParcelableArrayList("clips", ArrayList(state.clips.map { clip -> Bundle().apply {
                    putString("uri", clip.uri)
                    putString("name", clip.filename)
                    putLong("duration", clip.durationMs ?: -1)
                    putLong("start", clip.trim?.startMs ?: -1)
                    putLong("end", clip.trim?.endMs ?: -1)
                    putBoolean("accessible", clip.accessible)
                } }))
            } },
            restore = { bundle -> ClipEditingState().apply {
                excludedUris = bundle.getStringArrayList("excluded")?.toSet().orEmpty()
                @Suppress("DEPRECATION")
                val savedClips = bundle.getParcelableArrayList<Bundle>("clips").orEmpty()
                clips = savedClips.map { entry ->
                    val start = entry.getLong("start")
                    val end = entry.getLong("end")
                    EditableClip(entry.getString("uri").orEmpty(), entry.getString("name").orEmpty(),
                        entry.getLong("duration").takeIf { it > 0 },
                        if (start >= 0 && end > start) TrimRange(start, end) else null,
                        entry.getBoolean("accessible"))
                }
            } }
        )
    }
}

internal fun formatClipTime(ms: Long): String = String.format(
    Locale.getDefault(), "%d:%02d.%03d", ms / 60_000, (ms / 1000) % 60, ms % 1000
)

internal fun secondsText(ms: Long): String = java.math.BigDecimal.valueOf(ms, 3)
    .stripTrailingZeros().toPlainString()

/** Exact millisecond input; reject negatives, non-finite input, excess precision and overflow. */
internal fun parseTrimSeconds(text: String): Long? = try {
    text.trim().replace(',', '.').toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
        ?.movePointRight(3)?.setScale(0, RoundingMode.UNNECESSARY)?.longValueExact()
} catch (_: ArithmeticException) { null }
