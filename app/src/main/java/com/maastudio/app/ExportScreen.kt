package com.maastudio.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun ExportScreen(project: EditingProject, onBack: () -> Unit) {
    val controller = checkNotNull(LocalExportViewModel.current)
    val state by controller.status.collectAsState()
    val context = LocalContext.current
    var filename by rememberSaveable { mutableStateOf(project.name) }
    var portrait by rememberSaveable { mutableStateOf(project.aspect == ProjectAspect.PORTRAIT) }
    var fullHd by rememberSaveable { mutableStateOf(project.export.height == 1080) }
    var previewing by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var awaitingDocument by rememberSaveable { mutableStateOf(false) }
    val planResult = runCatching { ExportPlan.create(project.copy(
        aspect = if (portrait) ProjectAspect.PORTRAIT else ProjectAspect.LANDSCAPE,
        export = project.export.copy(height = if (fullHd) 1080 else 720)), filename) }
    val goBack = { if (state.running) confirmLeave = true else onBack() }
    BackHandler(onBack = goBack)

    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        val plan = controller.documentPlan
        controller.documentPlan = null
        awaitingDocument = false
        if (uri == null) notice = "No output location chosen. Your edit is unchanged."
        else if (plan != null) controller.start(plan, uri)
        else {
            controller.discardDocument(uri)
            notice = "Choose Export MP4 again to restart the interrupted save request."
        }
    }

    if (previewing && state.outputUri != null) {
        VideoPreviewScreen(uri = state.outputUri!!, filename = state.filename ?: "Exported video",
            onBack = { previewing = false }, title = "Exported video", backLabel = "Back to export")
        return
    }

    Column(Modifier.widthIn(max = 840.dp).fillMaxSize().verticalScroll(rememberScrollState())
        .padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TextButton(onClick = goBack) { Text("Back to Edit Clips") }
        Text("Export video", style = MaterialTheme.typography.headlineMedium)
        Text("${project.clips.size} clips • Estimated duration: ${project.durationMs?.let(::formatClipTime) ?: "Unknown"}")
        OutlinedTextField(value = filename, onValueChange = { filename = it }, enabled = !state.running,
            label = { Text("Output filename") }, supportingText = { Text("Saved as ${safeMp4Filename(filename)}") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChip(selected = !portrait, onClick = { portrait = false }, enabled = !state.running,
                label = { Text("Landscape 16:9") })
            FilterChip(selected = portrait, onClick = { portrait = true }, enabled = !state.running,
                label = { Text("Portrait 9:16") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChip(selected = !fullHd, onClick = { fullHd = false }, enabled = !state.running,
                label = { Text("720p") })
            FilterChip(selected = fullHd, onClick = { fullHd = true }, enabled = !state.running,
                label = { Text("1080p") })
        }
        planResult.getOrNull()?.let { plan ->
            Text("${plan.width} × ${plan.height} • H.264 MP4 • up to ${plan.frameRate} fps • ${plan.videoBitrate / 1_000_000} Mbps target • AAC source audio")
        }
        Text("Original sound is preserved; silent clips remain silent. Footage fits the frame without stretching; empty space may appear around it. Slower footage keeps its frame cadence.")
        Text(if (Build.VERSION.SDK_INT >= 29) "Saves to Movies / Maa Studio." else "Choose where to save your MP4.")
        Text("Keep Maa Studio open while exporting. Leaving the app stops the export safely.")
        controller.unavailableReason?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        planResult.exceptionOrNull()?.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.running) {
            if (state.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                LinearProgressIndicator(progress = { state.progress!! / 100f }, modifier = Modifier.fillMaxWidth())
                Text("${state.progress}%")
            }
            Button(onClick = { controller.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Cancel export") }
        } else {
            Button(enabled = controller.unavailableReason == null && planResult.isSuccess && !awaitingDocument,
                onClick = {
                    notice = null
                    val plan = planResult.getOrThrow()
                    if (Build.VERSION.SDK_INT >= 29) controller.start(plan) else {
                        controller.documentPlan = plan
                        awaitingDocument = true
                        try { documentPicker.launch(plan.filename) }
                        catch (_: Exception) {
                            controller.documentPlan = null
                            awaitingDocument = false
                            notice = "No document picker is available. Try another device."
                        }
                    }
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Export MP4") }
        }
        state.message?.let { Text(it, color = if (state.stage == ExportStage.FAILED)
            MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
        notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.stage == ExportStage.SUCCESS && state.outputUri != null) {
            Text("Last export: ${state.filename}")
            Button(onClick = { previewing = true }, modifier = Modifier.fillMaxWidth()) { Text("Preview exported video") }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { notice = openExport(context, Uri.parse(state.outputUri), share = false) }) { Text("Open video") }
                OutlinedButton(onClick = { notice = openExport(context, Uri.parse(state.outputUri), share = true) }) { Text("Share video") }
            }
        }
    }
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
        title = { Text("Stop exporting?") }, text = { Text("Your edit will be kept. The unfinished MP4 will be removed.") },
        confirmButton = { TextButton(onClick = { controller.cancel(); confirmLeave = false; onBack() }) { Text("Stop and go back") } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Keep exporting") } })
}

private fun openExport(context: Context, uri: Uri, share: Boolean): String? = try {
    val intent = if (share) Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
    } else Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newRawUri("Exported video", uri)
    context.startActivity(if (share) Intent.createChooser(intent, "Share video") else intent)
    null
} catch (_: Exception) { "No compatible app could open this video. Check the file is available and try again." }
