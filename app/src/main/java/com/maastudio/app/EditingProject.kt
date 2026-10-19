package com.maastudio.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

internal enum class ProjectAspect { LANDSCAPE, PORTRAIT }
internal enum class VideoStyle { DEVOTION, PERFORMANCE }

internal data class AudioSettings(
    val musicUri: String? = null,
    val offsetMs: Long = 0,
    val musicVolume: Float = 0.15f,
    val originalVolume: Float = 1f,
    val muteOriginal: Boolean = false,
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0
) {
    fun isValid(): Boolean = offsetMs >= 0 && fadeInMs >= 0 && fadeOutMs >= 0 &&
        musicVolume.isFinite() && musicVolume in 0f..1f &&
        originalVolume.isFinite() && originalVolume in 0f..1f &&
        (musicUri == null || musicUri.startsWith("content://"))
}

internal data class TitleSettings(
    val title: String = "",
    val subtitle: String = "",
    val event: String = "",
    val startMs: Long = 0,
    val endMs: Long = 5_000,
    val colorArgb: Int = -1,
    val atBottom: Boolean = true
)

internal data class SequenceSettings(
    val introDurationMs: Long = 0,
    val outroDurationMs: Long = 0,
    val closingMessage: String = "",
    val channelName: String = ""
)

internal data class ExportPreferences(val height: Int = 720, val frameRate: Int = 30) {
    fun isValid(): Boolean = height in setOf(720, 1080) && frameRate in setOf(24, 25, 30)
}

/** Editing data only. Players, Android Views and navigation never belong in a project. */
internal data class EditingProject(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "My video",
    val createdAtMs: Long = System.currentTimeMillis(),
    val modifiedAtMs: Long = createdAtMs,
    val clips: List<EditableClip> = emptyList(),
    val style: VideoStyle = VideoStyle.DEVOTION,
    val aspect: ProjectAspect = ProjectAspect.LANDSCAPE,
    val audio: AudioSettings = AudioSettings(),
    val titles: TitleSettings = TitleSettings(),
    val sequences: SequenceSettings = SequenceSettings(),
    val export: ExportPreferences = ExportPreferences()
) {
    val durationMs: Long? get() = totalDurationMs(clips)

    fun exportValidationError(): String? = when {
        clips.isEmpty() -> "Choose at least one video."
        clips.any { !it.accessible || !it.uri.startsWith("content://") } -> "Choose unavailable videos again."
        clips.any { it.durationMs == null || it.trim == null || it.trim.endMs > it.durationMs } ->
            "Open each clip and check its duration and trim."
        durationMs == null || durationMs == 0L -> "The edited duration is invalid."
        !audio.isValid() -> "Check the music offset and audio levels."
        !export.isValid() -> "Choose a supported export resolution and frame rate."
        titles.startMs < 0 || titles.endMs <= titles.startMs -> "Check the title display times."
        sequences.introDurationMs < 0 || sequences.outroDurationMs < 0 -> "Check the opening and closing durations."
        else -> null
    }
}

/** Versioned, bounded local metadata format. Source media bytes are never included. */
internal object ProjectCodec {
    private const val VERSION = 1
    private const val MAX_BYTES = 4 * 1024 * 1024

    fun encode(project: EditingProject): ByteArray {
        require(project.clips.size <= 10_000)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeUTF(project.id); out.writeUTF(project.name)
            out.writeLong(project.createdAtMs); out.writeLong(project.modifiedAtMs)
            out.writeInt(project.clips.size)
            project.clips.forEach { clip ->
                out.writeUTF(clip.uri); out.writeUTF(clip.filename)
                out.writeLong(clip.durationMs ?: -1)
                out.writeLong(clip.trim?.startMs ?: -1); out.writeLong(clip.trim?.endMs ?: -1)
                out.writeBoolean(clip.accessible)
            }
            out.writeUTF(project.style.name); out.writeUTF(project.aspect.name)
            with(project.audio) {
                out.writeUTF(musicUri.orEmpty()); out.writeLong(offsetMs)
                out.writeFloat(musicVolume); out.writeFloat(originalVolume); out.writeBoolean(muteOriginal)
                out.writeLong(fadeInMs); out.writeLong(fadeOutMs)
            }
            with(project.titles) {
                out.writeUTF(title); out.writeUTF(subtitle); out.writeUTF(event)
                out.writeLong(startMs); out.writeLong(endMs); out.writeInt(colorArgb); out.writeBoolean(atBottom)
            }
            with(project.sequences) {
                out.writeLong(introDurationMs); out.writeLong(outroDurationMs)
                out.writeUTF(closingMessage); out.writeUTF(channelName)
            }
            out.writeInt(project.export.height); out.writeInt(project.export.frameRate)
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun decode(bytes: ByteArray): EditingProject {
        require(bytes.size <= MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == VERSION) { "Unsupported project version" }
            val id = input.readUTF(); val name = input.readUTF()
            val created = input.readLong(); val modified = input.readLong()
            val count = input.readInt()
            require(count in 0..10_000)
            val clips = List(count) {
                val uri = input.readUTF(); val filename = input.readUTF()
                val duration = input.readLong().takeIf { it > 0 }
                val start = input.readLong(); val end = input.readLong()
                val accessible = input.readBoolean()
                val trim = if (start == -1L && end == -1L) null else TrimRange(start, end)
                require(trim == null || duration != null && trim.endMs <= duration)
                EditableClip(uri, filename, duration, trim, accessible)
            }
            require(clips.map { it.uri }.distinct().size == clips.size)
            val style = VideoStyle.valueOf(input.readUTF()); val aspect = ProjectAspect.valueOf(input.readUTF())
            val audio = AudioSettings(input.readUTF().ifEmpty { null }, input.readLong(), input.readFloat(),
                input.readFloat(), input.readBoolean(), input.readLong(), input.readLong())
            require(audio.isValid())
            val titles = TitleSettings(input.readUTF(), input.readUTF(), input.readUTF(), input.readLong(),
                input.readLong(), input.readInt(), input.readBoolean())
            val sequences = SequenceSettings(input.readLong(), input.readLong(), input.readUTF(), input.readUTF())
            val export = ExportPreferences(input.readInt(), input.readInt())
            require(export.isValid() && input.available() == 0)
            EditingProject(id, name, created, modified, clips, style, aspect, audio, titles, sequences, export)
        }
    }
}
