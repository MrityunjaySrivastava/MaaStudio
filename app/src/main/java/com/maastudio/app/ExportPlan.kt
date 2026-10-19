package com.maastudio.app

import java.net.URI

internal data class ExportClip(val uri: String, val startMs: Long, val endMs: Long) {
    init {
        require(startMs >= 0 && endMs > startMs && endMs <= Long.MAX_VALUE / 1000) {
            "Choose a positive trim range within the source video."
        }
    }
    val durationMs: Long get() = endMs - startMs
    val startUs: Long get() = startMs * 1000
    val endUs: Long get() = endMs * 1000
}

/** Immutable snapshot: later timeline edits cannot change an in-progress export. */
internal class ExportPlan private constructor(
    val filename: String,
    val clips: List<ExportClip>,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val frameRate: Int
) {
    // Fixed quality presets avoid changing the versioned project serialization.
    val videoBitrate: Int get() = if (minOf(width, height) == 720) 5_000_000 else 8_000_000
    companion object {
        fun create(project: EditingProject, filename: String): ExportPlan {
            project.exportValidationError()?.let { throw IllegalArgumentException(it) }
            require(project.audio == AudioSettings() && project.titles.title.isBlank() &&
                project.titles.subtitle.isBlank() && project.titles.event.isBlank() &&
                project.sequences == SequenceSettings()) {
                "This exporter supports trimmed clips and source audio only."
            }
            require(project.clips.all {
                val uri = runCatching { URI(it.uri) }.getOrNull()
                uri?.scheme == "content" && !uri.authority.isNullOrBlank() &&
                    it.trim!!.endMs <= Long.MAX_VALUE / 1000
            }) { "Choose valid source videos and trim times." }
            val duration = requireNotNull(project.durationMs)
            require(duration <= Long.MAX_VALUE / 1000) { "The timeline is too long to export." }
            val shortSide = project.export.height
            val longSide = if (shortSide == 720) 1280 else 1920
            return ExportPlan(safeMp4Filename(filename), project.clips.map {
                ExportClip(it.uri, it.trim!!.startMs, it.trim.endMs)
            }, duration,
                if (project.aspect == ProjectAspect.LANDSCAPE) longSide else shortSide,
                if (project.aspect == ProjectAspect.LANDSCAPE) shortSide else longSide,
                project.export.frameRate)
        }
    }
}

internal fun safeMp4Filename(value: String): String {
    val base = value.trim().replace(Regex("(?i)\\.mp4$"), "")
        .replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), "_")
        .trim(' ', '.').take(80).trimEnd(' ', '.')
    return "${base.ifBlank { "Maa Studio video" }}.mp4"
}
