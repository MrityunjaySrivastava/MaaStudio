package com.maastudio.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExportWorkflowTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val project get() = EditingProject(clips = listOf(
        EditableClip("content://test/a", "A.mp4", 10_000, TrimRange(1_000, 4_000), true),
        EditableClip("content://test/b", "B.mp4", 20_000, TrimRange(5_000, 9_000), true)))

    @Test fun unavailableEngineIsExplicitAndCannotStartAnExport() {
        assumeTrue(createExportEngine(context).unavailableReason != null)
        withHost({ ExportScreen(project) {} }) {
            node("Export video")
            node("2 clips • Estimated duration: 0:07.000")
            node(createExportEngine(context).unavailableReason!!, scroll = true)
            val label = node("Export MP4", scroll = true)
            // Disabled Compose controls can expose a plain text accessibility node.
            // Verify the public action is absent and cannot be activated.
            assertFalse(label.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
            assertFalse(label.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
    }

    @Test fun editingTimelineCanReachExportAndReturn() {
        val edit = ClipEditingState().apply {
            syncSources(listOf(SelectedVideo("content://test/a", "A.mp4", 10_000)))
            setTrim("content://test/a", TrimRange(1_000, 4_000))
        }
        withHost({ ClipEditorScreen(edit) {} }) {
            click("Export video")
            node("Back to Edit Clips")
            click("Back to Edit Clips")
            node("Edit Clips")
            assertEquals(TrimRange(1_000, 4_000), edit.clips.single().trim)
        }
    }

    @Test fun invalidOutputAndInaccessibleSourcesCannotReachRendering() = runBlocking {
        val store = ExportOutputStore(context)
        val corrupt = File.createTempFile("invalid-export-", ".mp4", context.cacheDir)
        try {
            corrupt.writeText("This is not a video")
            try { store.verify(corrupt, 7_000); fail("Accepted invalid output") }
            catch (_: Exception) { }
        } finally { corrupt.delete() }
        // This checks preflight failure, not video composition.
        var called = false
        val engine = object : MediaExportEngine {
            override val unavailableReason: String? = null
            override suspend fun render(plan: ExportPlan, output: File, onProgress: (Int?) -> Unit) {
                called = true
                throw kotlinx.coroutines.CancellationException()
            }
        }
        // Inaccessible content URIs must fail during preflight, before engine execution.
        try {
            TimelineExporter(context, engine).export(ExportPlan.create(project, "Test")) {}
            fail("Accepted inaccessible source")
        } catch (_: ExportFailure) { }
        assertFalse(called)
        assertTrue(store.temporaryDirectory.listFiles().orEmpty().none { it.name.startsWith("render-") })
    }

    // Public platform accessibility avoids Espresso 3.5's removed InputManager API
    // on API 37. These exercise the same screen actions and semantics on-device.
    private fun withHost(content: @Composable () -> Unit, assertions: () -> Unit) {
        val store = ViewModelStore()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controller = ViewModelProvider(store, ExportViewModel.Factory(context))[ExportViewModel::class.java]
                activity.setContent {
                    CompositionLocalProvider(LocalExportViewModel provides controller) {
                        MaterialTheme { content() }
                    }
                }
            }
            try { assertions() } finally { scenario.onActivity { store.clear() } }
        }
    }

    private fun descendants(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (index in 0 until root.childCount) root.getChild(index)?.let { yieldAll(descendants(it)) }
    }

    private fun node(text: String, scroll: Boolean = false): AccessibilityNodeInfo {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.elapsedRealtime() + 20_000
        var nextScroll = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val nodes = automation.rootInActiveWindow?.let { descendants(it).toList() }.orEmpty()
            nodes.firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }
                ?.let { return it }
            if (scroll && SystemClock.elapsedRealtime() >= nextScroll) {
                nodes.firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                nextScroll = SystemClock.elapsedRealtime() + 600
            }
            SystemClock.sleep(50)
        }
        throw AssertionError("Accessible control not found: $text")
    }

    private fun click(text: String) {
        var target = node(text)
        while (!target.isClickable && target.parent != null) target = target.parent
        assertTrue(target.isEnabled)
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
}
