package com.maastudio.app

import org.junit.Assert.*
import org.junit.Test

class EditingProjectTest {
    private val clip = EditableClip("content://videos/1", "Event.mp4", 10_000,
        TrimRange(1_000, 8_000), true)

    @Test fun projectRoundTripPreservesEverySettingAndClipOrder() {
        val project = EditingProject(name = "My event", clips = listOf(clip,
            clip.copy(uri = "content://videos/2", trim = TrimRange(0, 2_000))),
            style = VideoStyle.PERFORMANCE, aspect = ProjectAspect.PORTRAIT,
            audio = AudioSettings("content://music/1", 500, .2f, .8f, true, 1_000, 2_000),
            titles = TitleSettings("Title", "Subtitle", "Event", 100, 2_000, 123, false),
            sequences = SequenceSettings(2_000, 3_000, "Thank you", "Channel"),
            export = ExportPreferences(1080, 24))
        assertEquals(project, ProjectCodec.decode(ProjectCodec.encode(project)))
        assertEquals(9_000L, project.durationMs)
    }

    @Test fun corruptAndFutureProjectFilesAreRejected() {
        val bytes = ProjectCodec.encode(EditingProject(clips = listOf(clip)))
        listOf(bytes.copyOf(10), byteArrayOf(0, 0, 0, 99), bytes + byteArrayOf(1)).forEach {
            try { ProjectCodec.decode(it); fail("Accepted invalid metadata") }
            catch (_: Exception) { }
        }
    }

    @Test fun audioAndExportSettingsRejectInvalidValues() {
        assertTrue(AudioSettings().isValid())
        assertFalse(AudioSettings(offsetMs = -1).isValid())
        assertFalse(AudioSettings(musicVolume = Float.NaN).isValid())
        assertFalse(AudioSettings(originalVolume = 1.1f).isValid())
        assertFalse(AudioSettings(fadeOutMs = -1).isValid())
        assertFalse(AudioSettings(musicUri = "file:///music").isValid())
        assertTrue(ExportPreferences().isValid())
        assertFalse(ExportPreferences(4000, 60).isValid())
    }

    @Test fun exportValidationRequiresUsableSourcesAndValidTrims() {
        assertNotNull(EditingProject().exportValidationError())
        val project = EditingProject(clips = listOf(clip))
        assertNull(project.exportValidationError())
        assertNotNull(project.copy(clips = listOf(clip.copy(accessible = false))).exportValidationError())
        assertNotNull(project.copy(clips = listOf(clip.copy(trim = TrimRange(0, 20_000)))).exportValidationError())
        assertNotNull(project.copy(audio = AudioSettings(offsetMs = -1)).exportValidationError())
        assertNotNull(project.copy(export = ExportPreferences(height = 1)).exportValidationError())
    }
}
