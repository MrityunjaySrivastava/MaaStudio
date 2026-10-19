package com.maastudio.app

import org.junit.Assert.*
import org.junit.Test

class ExportPlanTest {
    private val first = EditableClip("content://test/a", "A.mp4", 20_000, TrimRange(1_234, 5_678), true)
    private val second = EditableClip("content://test/b", "B.mp4", 30_000, TrimRange(9_000, 14_000), true)
    private val project = EditingProject(clips = listOf(second, first))

    @Test fun exportMapsExactTrimMillisecondsInTimelineOrder() {
        val plan = ExportPlan.create(project, "My event")
        assertEquals(listOf(ExportClip(second.uri, 9_000, 14_000), ExportClip(first.uri, 1_234, 5_678)), plan.clips)
        assertEquals(9_444L, plan.durationMs)
        assertEquals("My event.mp4", plan.filename)
        assertEquals(1280, plan.width)
        assertEquals(720, plan.height)
        assertEquals(30, plan.frameRate)
    }

    @Test fun portraitAndLandscapeUseConsistentOutputDimensions() {
        val portrait = ExportPlan.create(project.copy(aspect = ProjectAspect.PORTRAIT,
            export = ExportPreferences(1080, 25)), "Portrait")
        assertEquals(1080, portrait.width)
        assertEquals(1920, portrait.height)
        assertEquals(25, portrait.frameRate)
    }

    @Test fun filenameCannotEscapeOutputLocation() {
        assertEquals("Maa Studio video.mp4", safeMp4Filename(" ... "))
        assertEquals("Event.mp4", safeMp4Filename(" Event.MP4 "))
        assertFalse(safeMp4Filename("../secret\\movie:*?\n").contains('/'))
        assertFalse(safeMp4Filename("../secret\\movie:*?\n").contains('\\'))
        assertEquals(84, safeMp4Filename("a".repeat(200)).length)
        assertEquals("भगवत कथा.mp4", safeMp4Filename("भगवत कथा"))
    }

    @Test fun invalidSourcesTrimsAndOutputSettingsAreRejected() {
        listOf(
            project.copy(clips = emptyList()),
            project.copy(clips = listOf(first.copy(accessible = false))),
            project.copy(clips = listOf(first.copy(uri = "content:///no-authority"))),
            project.copy(clips = listOf(first.copy(uri = "file:///source.mp4"))),
            project.copy(clips = listOf(first.copy(trim = null))),
            project.copy(clips = listOf(first.copy(trim = TrimRange(0, 20_001)))),
            project.copy(export = ExportPreferences(2160, 60)),
            project.copy(clips = listOf(first.copy(durationMs = Long.MAX_VALUE,
                trim = TrimRange(0, Long.MAX_VALUE))))
        ).forEach { invalid ->
            try { ExportPlan.create(invalid, "Video"); fail("Accepted invalid plan") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun unsupportedEffectsCannotBeSilentlyOmittedFromExport() {
        listOf(project.copy(audio = AudioSettings(musicUri = "content://test/music")),
            project.copy(audio = AudioSettings(originalVolume = .5f)),
            project.copy(titles = TitleSettings(title = "Title")),
            project.copy(sequences = SequenceSettings(outroDurationMs = 3_000))).forEach {
            try { ExportPlan.create(it, "Video"); fail("Silently dropped an effect") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun finalizedDurationMustBeCloseToThePlannedDuration() {
        assertTrue(exportDurationMatches(9_444, 9_500))
        assertTrue(exportDurationMatches(10_000, 10_249))
        assertFalse(exportDurationMatches(10_000, 10_999))
        assertFalse(exportDurationMatches(10_000, 5_000))
        assertFalse(exportDurationMatches(10_000, 0))
        assertFalse(exportDurationMatches(0, 0))
    }

    @Test fun qualityDefaultsAndSupportedFrameRatesAreExplicit() {
        for (rate in listOf(24, 25, 30)) {
            val plan = ExportPlan.create(project.copy(export = ExportPreferences(720, rate)), "Video")
            assertEquals(rate, plan.frameRate)
            assertEquals(5_000_000, plan.videoBitrate)
        }
        assertEquals(8_000_000, ExportPlan.create(project.copy(export = ExportPreferences(1080)), "HD").videoBitrate)
    }

    @Test fun timestampConversionIsExactAndBounded() {
        val clip = ExportClip(first.uri, 1_234, 5_678)
        assertEquals(1_234_000L, clip.startUs)
        assertEquals(5_678_000L, clip.endUs)
        assertEquals(4_444_000L, clip.endUs - clip.startUs)
        val limit = Long.MAX_VALUE / 1000
        assertEquals(limit * 1000, ExportClip(first.uri, limit - 1, limit).endUs)
        for ((start, end) in listOf(-1L to 10L, 10L to 10L, 11L to 10L, 0L to limit + 1)) {
            try { ExportClip(first.uri, start, end); fail("Invalid timestamps accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun exportSnapshotDoesNotFollowLaterTimelineMutations() {
        val clips = mutableListOf(first, second)
        val plan = ExportPlan.create(project.copy(clips = clips), "Snapshot")
        clips.reverse()
        clips.clear()
        assertEquals(listOf(first.uri, second.uri), plan.clips.map { it.uri })
        assertEquals(9_444L, plan.durationMs)
    }
}
