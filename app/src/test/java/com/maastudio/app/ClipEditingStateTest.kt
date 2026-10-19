package com.maastudio.app

import org.junit.Assert.*
import org.junit.Test

class ClipEditingStateTest {
    @Test fun timelineDurationUsesAppliedTrimsAndRejectsUnknownOrOverflow() {
        val state = ClipEditingState()
        state.syncSources(listOf(source("a"), source("b", 10_000)))
        state.setTrim(source("a").uri, TrimRange(2_000, 8_000))
        assertEquals(16_000L, totalDurationMs(state.clips))
        assertTrue(state.clips.first().isTrimmed)
        state.remove(source("b").uri)
        assertEquals(6_000L, totalDurationMs(state.clips))
        val unknown = EditableClip("content://test/unknown", "Unknown", null, null, true)
        assertNull(totalDurationMs(listOf(unknown)))
        val huge = unknown.copy(durationMs = Long.MAX_VALUE)
        assertNull(totalDurationMs(listOf(huge, huge)))
        assertEquals(0L, totalDurationMs(emptyList()))
    }

    @Test fun duplicateSourcesDoNotCreateDuplicateTimelineKeysAndMetadataCanRecover() {
        val a = source("a")
        val state = ClipEditingState()
        state.syncSources(listOf(a.copy(durationMs = null), a.copy(durationMs = null)))
        assertEquals(1, state.clips.size)
        state.syncSources(listOf(a))
        assertEquals(TrimRange(0, 30_000), state.clips.single().trim)
    }
    private fun source(id: String, duration: Long = 30_000) =
        SelectedVideo("content://test/videos/$id", "$id.mp4", durationMs = duration)

    @Test fun trimInputRejectsInvalidAndOverflowingTimes() {
        assertEquals(1234L, parseTrimSeconds("1.234"))
        assertEquals(1500L, parseTrimSeconds("1,5"))
        listOf("-1", "NaN", "Infinity", "", "1.0001", "999999999999999999999")
            .forEach { assertNull(it, parseTrimSeconds(it)) }
    }

    @Test fun invalidRangesCannotBeCreatedOrApplied() {
        listOf(-1L to 2L, 2L to 2L, 3L to 2L).forEach { (start, end) ->
            try { TrimRange(start, end); fail("Accepted invalid range") }
            catch (_: IllegalArgumentException) { }
        }
        val state = ClipEditingState()
        state.syncSources(listOf(source("a")))
        assertFalse(state.setTrim(source("a").uri, TrimRange(0, 30_001)))
        assertEquals(TrimRange(0, 30_000), state.clips.single().trim)
    }

    @Test fun reorderPreservesTrimAndNewSourcesAppend() {
        val a = source("a")
        val b = source("b")
        val state = ClipEditingState()
        state.syncSources(listOf(a, b))
        state.setTrim(a.uri, TrimRange(2000, 8000))
        state.move(a.uri, 1)
        state.syncSources(listOf(a, b, source("c")))
        assertEquals(listOf(b.uri, a.uri, source("c").uri), state.clips.map { it.uri })
        assertEquals(6000L, state.clips[1].trim!!.durationMs)
        state.move(b.uri, -1)
        assertEquals(b.uri, state.clips.first().uri)
    }

    @Test fun sequenceRemovalDoesNotChangeSelectionOrResurrectOnRefresh() {
        val sources = listOf(source("a"), source("b"))
        val state = ClipEditingState()
        state.syncSources(sources)
        state.remove(sources.first().uri)
        state.syncSources(sources)
        assertEquals(listOf(sources.last().uri), state.clips.map { it.uri })
        assertEquals(2, sources.size)
    }

    @Test fun resetAndDurationCorrectionStayInsideSourceBounds() {
        val a = source("a")
        val state = ClipEditingState()
        state.syncSources(listOf(a))
        state.setTrim(a.uri, TrimRange(29_000, 30_000))
        state.setDuration(a.uri, 20_000)
        val trimmed = state.clips.single().trim!!
        assertTrue(trimmed.startMs >= 0 && trimmed.startMs < trimmed.endMs)
        assertEquals(20_000L, trimmed.endMs)
        state.resetTrim(a.uri)
        assertEquals(TrimRange(0, 20_000), state.clips.single().trim)
        state.setDuration(a.uri, 21_000)
        assertEquals(TrimRange(0, 21_000), state.clips.single().trim)
    }

    @Test fun unknownDurationPreventsTrimUntilResolved() {
        val a = source("a").copy(durationMs = null)
        val state = ClipEditingState()
        state.syncSources(listOf(a))
        assertFalse(state.setTrim(a.uri, TrimRange(0, 1000)))
        state.setDuration(a.uri, 5000)
        assertTrue(state.setTrim(a.uri, TrimRange(1000, 3000)))
    }
}
