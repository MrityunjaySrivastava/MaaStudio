package com.maastudio.app

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class SelectedVideo(
    val uri: String,
    val filename: String,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    val accessible: Boolean = true
)

/** A small, saved screen flow; media is always addressed through content URIs. */
@Composable
internal fun VideoSelectionFlow(editingState: ClipEditingState, onBack: () -> Unit) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var uris by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var previewUri by rememberSaveable { mutableStateOf<String?>(null) }
    var previewName by rememberSaveable { mutableStateOf("Video") }
    var route by rememberSaveable { mutableStateOf("select") }
    val reviewing = route == "review"
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var videos by remember { mutableStateOf<List<SelectedVideo>>(emptyList()) }
    var loadedUris by remember { mutableStateOf<List<String>?>(null) }
    var recheck by remember { mutableIntStateOf(0) }
    var continueRequested by remember { mutableStateOf(false) }
    val loading = loadedUris != uris
    val goBack = { if (reviewing) route = "select" else onBack() }
    BackHandler(onBack = goBack)

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { picked ->
        if (picked.isEmpty()) {
            notice = "No new videos selected. Your selection is unchanged."
        } else {
            uris = ArrayList((uris + picked.map(Uri::toString)).distinct())
            notice = null
        }
    }

    LaunchedEffect(uris.toList(), recheck) {
        val requested = uris.toList()
        val loaded = withContext(Dispatchers.IO) {
            requested.map { readVideo(context.applicationContext, it) }
        }
        editingState.syncSources(loaded)
        videos = loaded
        loadedUris = requested
        if (loaded.any { !it.accessible }) {
            notice = "Some videos cannot be opened. Remove them or choose them again."
            route = "select"
        } else if (continueRequested && loaded.isNotEmpty()) {
            route = "review"
            notice = null
        }
        continueRequested = false
    }

    if (route == "edit") {
        ClipEditorScreen(state = editingState, onBack = { route = "review" })
        return
    }

    previewUri?.let { uri ->
        VideoPreviewScreen(uri = uri, filename = previewName, onBack = { previewUri = null })
        return
    }

    Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 24.dp)) {
        TextButton(onClick = goBack, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (reviewing) "Back to Select Videos" else "Back to Home")
        }
        Text(if (reviewing) "Your selected videos" else "Select Videos",
            style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        if (reviewing) {
            Text("${uris.size} video${if (uris.size == 1) "" else "s"} selected. Tap a video to preview it.")
        } else {
            Text("Choose videos for your story. You can add more or remove any before continuing.")
            Spacer(Modifier.height(12.dp))
            Button(
                enabled = !loading,
                onClick = {
                    try {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    } catch (_: android.content.ActivityNotFoundException) {
                        notice = "No video picker is available on this device. Please try another device."
                    } catch (_: SecurityException) {
                        notice = "The video picker could not be opened. Please try again."
                    }
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("Choose Videos") }
        }
        notice?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        if (loading) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Checking selected videosâ€¦")
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (uris.isEmpty()) {
                item { Text("No videos selected yet. Tap Choose Videos to get started.") }
            }
            items(videos, key = { it.uri }) { video ->
                OutlinedCard(
                    Modifier.fillMaxWidth().then(
                        if (reviewing) Modifier.clickable(onClickLabel = "Preview ${video.filename}") {
                            android.util.Log.i(PLAYBACK_TAG, "Selected preview media=${mediaLogId(video.uri)}")
                            previewName = video.filename
                            previewUri = video.uri
                        } else Modifier
                    )
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(video.filename, style = MaterialTheme.typography.titleMedium)
                        Text(if (!video.accessible) "Video unavailable. Please remove it and choose it again."
                            else video.metadataText())
                        if (!reviewing) {
                            TextButton(
                                enabled = !loading,
                                onClick = {
                                    uris = ArrayList(uris.filterNot { it == video.uri })
                                    notice = null
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = "Remove ${video.filename}"
                                }
                            ) { Text("Remove") }
                        }
                    }
                }
            }
        }
        if (reviewing) {
            Button(
                enabled = !loading && videos.isNotEmpty(),
                onClick = { route = "edit" },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).heightIn(min = 52.dp)
            ) { Text("Edit Clips") }
        }
        if (!reviewing) {
            Button(
                enabled = !loading && videos.isNotEmpty() && videos.all { it.accessible },
                onClick = {
                    // Check again in case media was deleted or access revoked since selection.
                    continueRequested = true
                    loadedUris = null
                    recheck++
                },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).heightIn(min = 52.dp)
            ) { Text("Continue") }
        }
    }
}

private fun readVideo(context: Context, value: String): SelectedVideo {
    val uri = Uri.parse(value)
    var name = "Unnamed video"
    var bytes: Long? = null
    val resolver = context.contentResolver
    try {
        // Some providers grant session access only. Failure to persist is not a read failure.
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Temporary grants still support the current flow; restored URIs are checked again.
        } catch (_: UnsupportedOperationException) {
            // A fallback document provider may not support persistable grants.
        }
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameColumn >= 0 && !cursor.isNull(nameColumn)) {
                    name = cursor.getString(nameColumn)?.takeIf { it.isNotBlank() } ?: name
                }
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                    bytes = cursor.getLong(sizeColumn).takeIf { it >= 0 }
                }
            }
        }
        resolver.openAssetFileDescriptor(uri, "r")?.use { /* Verify read access without a file path. */ }
            ?: return SelectedVideo(value, name, accessible = false)
    } catch (_: Exception) {
        return SelectedVideo(value, name, accessible = false)
    }
    // Metadata is optional: a readable video should remain selectable if extraction fails.
    val duration = try {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it >= 0 }
        } finally {
            retriever.release()
        }
    } catch (_: Exception) {
        null
    }
    return SelectedVideo(value, name, duration, bytes)
}

private fun SelectedVideo.metadataText(): String {
    val duration = durationMs?.let {
        val seconds = it / 1000
        String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60)
    } ?: "Duration unavailable"
    val size = sizeBytes?.let {
        String.format(Locale.getDefault(), " â€¢ %.1f MB", it / 1_000_000.0)
    }.orEmpty()
    return duration + size
}

