package com.maastudio.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ClipEditorScreen(state: ClipEditingState, onBack: () -> Unit) {
    var activeUri by rememberSaveable { mutableStateOf<String?>(null) }
    var previewing by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    val clip = state.clips.find { it.uri == activeUri }
    BackHandler(onBack = onBack)
    if (exporting) {
        ExportScreen(project = EditingProject(clips = state.clips), onBack = { exporting = false })
        return
    }
    if (previewing && state.clips.isNotEmpty()) {
        VideoPreviewScreen(uri = state.clips.first().uri, filename = "Complete editing sequence",
            onBack = { previewing = false }, title = "Timeline preview", backLabel = "Back to Edit Clips",
            sequence = state.clips)
        return
    }
    if (clip != null) {
        // The untrimmed item lets ExoPlayer discover the exact source duration. Once
        // trimmed, ExoPlayer's timeline and seek controls are relative to the range.
        val playbackRange = clip.trim?.takeUnless { it.startMs == 0L && it.endMs == clip.durationMs }
        VideoPreviewScreen(
            uri = clip.uri, filename = clip.filename, onBack = { activeUri = null },
            trimRange = playbackRange, title = "Trim clip", backLabel = "Back to Edit Clips",
            onSourceDuration = { state.setDuration(clip.uri, it) }
        ) {
            val index = state.clips.indexOfFirst { it.uri == clip.uri }
            Text("Clip ${index + 1} of ${state.clips.size}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = index > 0, onClick = { activeUri = state.clips[index - 1].uri }) {
                    Text("Previous clip")
                }
                TextButton(enabled = index < state.clips.lastIndex, onClick = { activeUri = state.clips[index + 1].uri }) {
                    Text("Next clip")
                }
                TextButton(onClick = { state.remove(clip.uri); activeUri = null }) { Text("Remove") }
            }
            ClipTrimControls(clip,
                onApply = { state.setTrim(clip.uri, it) },
                onReset = { state.resetTrim(clip.uri) })
        }
        return
    }

    Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 24.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Back to selected videos")
        }
        Text("Edit Clips", style = MaterialTheme.typography.headlineMedium)
        Text(totalDurationMs(state.clips)?.let { "Total duration: ${formatClipTime(it)}" }
            ?: "Total duration unavailable until all clips have been checked.")
        Text("Tap a clip to trim it. Use Move up or Move down to change the order.")
        Button(enabled = EditingProject(clips = state.clips).exportValidationError() == null,
            onClick = { previewing = true }) { Text("Preview timeline") }
        Button(enabled = state.clips.isNotEmpty(), onClick = { exporting = true }) { Text("Export video") }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.clips.isEmpty()) {
                item { Text("Your editing sequence is empty. Your selected videos are still available on the previous screen.") }
            }
            itemsIndexed(state.clips, key = { _, item -> item.uri }) { index, item ->
                OutlinedCard(Modifier.fillMaxWidth().clickable(onClickLabel = "Trim ${item.filename}") {
                    activeUri = item.uri
                }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${index + 1}. ${item.filename}", style = MaterialTheme.typography.titleMedium)
                        if (item.isTrimmed) Text("Trim applied", color = MaterialTheme.colorScheme.primary)
                        Text(item.trim?.let { "Trimmed duration: ${formatClipTime(it.durationMs)}" }
                            ?: "Duration unavailable. Open the clip to check it.")
                        if (!item.accessible) {
                            Text("Video unavailable. You can remove it or choose it again.",
                                color = MaterialTheme.colorScheme.error)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { state.move(item.uri, -1) }, enabled = index > 0,
                                modifier = Modifier.weight(1f).semantics { contentDescription = "Move ${item.filename} up" }
                            ) { Text("Move up") }
                            TextButton(
                                onClick = { state.move(item.uri, 1) }, enabled = index < state.clips.lastIndex,
                                modifier = Modifier.weight(1f).semantics { contentDescription = "Move ${item.filename} down" }
                            ) { Text("Move down") }
                        }
                        TextButton(onClick = { state.remove(item.uri) },
                            modifier = Modifier.semantics { contentDescription = "Remove ${item.filename} from sequence" }) {
                            Text("Remove from sequence")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipTrimControls(clip: EditableClip, onApply: (TrimRange) -> Unit, onReset: () -> Unit) {
    val range = clip.trim
    val duration = clip.durationMs
    Column(
        Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (range == null || duration == null) {
            Text("Waiting for the video's duration. Trimming will be available when the video is ready.")
            return@Column
        }
        var startText by rememberSaveable(clip.uri, range) { mutableStateOf(secondsText(range.startMs)) }
        var endText by rememberSaveable(clip.uri, range) { mutableStateOf(secondsText(range.endMs)) }
        val start = parseTrimSeconds(startText)
        val end = parseTrimSeconds(endText)
        val valid = start != null && end != null && start < end && end <= duration
        Text("Source duration: ${formatClipTime(duration)}")
        Text("Start: ${formatClipTime(range.startMs)}   End: ${formatClipTime(range.endMs)}")
        Text("Trimmed duration: ${formatClipTime(range.durationMs)}")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = startText, onValueChange = { startText = it }, label = { Text("Start (seconds)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                modifier = Modifier.weight(1f).semantics { contentDescription = "Trim start in seconds" }
            )
            OutlinedTextField(
                value = endText, onValueChange = { endText = it }, label = { Text("End (seconds)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                modifier = Modifier.weight(1f).semantics { contentDescription = "Trim end in seconds" }
            )
        }
        if (!valid) {
            Text("Enter times within the video: 0 ≤ start < end ≤ ${secondsText(duration)} seconds. Use up to 3 decimal places.",
                color = MaterialTheme.colorScheme.error)
        } else {
            Text("Selected duration: ${formatClipTime(end!! - start!!)}")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = valid && (start != range.startMs || end != range.endMs),
                onClick = { if (valid) onApply(TrimRange(start!!, end!!)) }
            ) { Text("Apply Trim") }
            TextButton(onClick = onReset, enabled = range.startMs != 0L || range.endMs != duration) {
                Text("Reset Trim")
            }
        }
        Text("Preview plays only the applied range. Your original video is unchanged.",
            style = MaterialTheme.typography.bodySmall)
    }
}
