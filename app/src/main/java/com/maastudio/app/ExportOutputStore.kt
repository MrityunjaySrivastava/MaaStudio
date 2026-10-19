package com.maastudio.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun exportDurationMatches(expectedMs: Long, actualMs: Long): Boolean =
    expectedMs > 0 && actualMs > 0 &&
        kotlin.math.abs(expectedMs - actualMs) <= maxOf(250L, minOf(1000L, expectedMs / 100))

/** Stores only outputs created by this app, never source videos. All calls are on IO. */
internal class ExportOutputStore(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val journal = context.getSharedPreferences("pending-export", Context.MODE_PRIVATE)
    val temporaryDirectory = File(context.cacheDir, "timeline-exports")

    fun recoverInterruptedExport() {
        journal.getString("pendingUri", null)?.let { deletePending(Uri.parse(it)) }
        if (journal.contains("pendingUri")) {
            throw ExportFailure("The previous unfinished export could not be removed. Check that its storage location is available and try again.")
        }
        temporaryDirectory.listFiles()?.filter { it.isFile && it.name.startsWith("render-") && it.extension == "mp4" }
            ?.forEach { it.delete() }
    }

    fun trackPending(uri: Uri) {
        if (!journal.edit().putString("pendingUri", uri.toString()).commit()) {
            deletePending(uri)
            throw ExportFailure("Could not prepare the output file. Free some storage and try again.")
        }
    }

    fun deletePending(uri: Uri) {
        try {
            resolver.delete(uri, null, null)
            if (uri.authority != MediaStore.AUTHORITY) {
                try {
                    resolver.releasePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: SecurityException) { /* A temporary grant needs no release. */ }
            }
            if (journal.getString("pendingUri", null) == uri.toString()) {
                journal.edit().remove("pendingUri").commit()
            }
        } catch (_: Exception) {
            // Retain the journal to retry cleanup after a provider becomes available.
        }
    }

    fun finish() {
        if (!journal.edit().remove("pendingUri").commit()) {
            throw ExportFailure("The saved video could not be finalized. Free storage and try again.")
        }
    }

    fun createMediaStoreOutput(filename: String): Uri {
        check(Build.VERSION.SDK_INT >= 29)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, filename)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Maa Studio")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw ExportFailure("Could not create a video in Movies. Free some storage and try again.")
        trackPending(uri)
        return uri
    }

    suspend fun publish(file: File, uri: Uri, expectedMs: Long) = withContext(Dispatchers.IO) {
        resolver.openOutputStream(uri, "w")?.use { output ->
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.flush()
            }
        } ?: throw ExportFailure("The output location could not be opened. Choose another location and retry.")
        currentCoroutineContext().ensureActive()
        verify(uri, expectedMs)
        if (Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY) {
            val updated = resolver.update(uri, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null)
            if (updated != 1) throw ExportFailure("The video could not be finalized. Please export again.")
        }
        // Verify that the finalized content URI can actually be opened before success.
        resolver.openFileDescriptor(uri, "r")?.use { require(it.statSize != 0L) }
            ?: throw ExportFailure("The saved video could not be opened. Please export again.")
    }

    suspend fun verify(file: File, expectedMs: Long, plan: ExportPlan? = null) {
        if (!file.isFile || file.length() == 0L) throw ExportFailure("The video processor produced an empty file.")
        inspectTracks(expectedMs, plan) { it.setDataSource(file.absolutePath) }
        inspect(expectedMs) { it.setDataSource(file.absolutePath) }
    }

    suspend fun verify(uri: Uri, expectedMs: Long) {
        inspectTracks(expectedMs) { it.setDataSource(context, uri, null) }
        inspect(expectedMs) { it.setDataSource(context, uri) }
    }

    private suspend fun inspectTracks(expectedMs: Long, plan: ExportPlan? = null, setSource: (MediaExtractor) -> Unit) {
        val extractor = MediaExtractor()
        try {
            setSource(extractor)
            val video = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "video/avc"
            } ?: throw ExportFailure("The output has no playable H.264 video track. Please export again.")
            val format = extractor.getTrackFormat(video)
            if (plan != null) {
                val rotated = format.containsKey(MediaFormat.KEY_ROTATION) &&
                    format.getInteger(MediaFormat.KEY_ROTATION) % 180 != 0
                val width = format.getInteger(if (rotated) MediaFormat.KEY_HEIGHT else MediaFormat.KEY_WIDTH)
                val height = format.getInteger(if (rotated) MediaFormat.KEY_WIDTH else MediaFormat.KEY_HEIGHT)
                val hasAudio = (0 until extractor.trackCount).any {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm"
                }
                if (width != plan.width || height != plan.height || !hasAudio) {
                    throw ExportFailure("The device could not produce the selected dimensions and AAC sound. Try 720p or another device.")
                }
            }
            if (format.getInteger(MediaFormat.KEY_WIDTH) <= 0 || format.getInteger(MediaFormat.KEY_HEIGHT) <= 0 ||
                !exportDurationMatches(expectedMs, format.getLong(MediaFormat.KEY_DURATION) / 1000)) {
                throw ExportFailure("The output video track is incomplete. Please export again.")
            }
            extractor.selectTrack(video)
            // Walk sample metadata without buffering compressed video bytes. PTS can be
            // reordered by B-frames, so compare the range rather than decode-order PTS.
            var count = 0L
            var firstUs = Long.MAX_VALUE
            var lastUs = -1L
            while (extractor.sampleTime >= 0) {
                currentCoroutineContext().ensureActive()
                firstUs = minOf(firstUs, extractor.sampleTime)
                lastUs = maxOf(lastUs, extractor.sampleTime)
                count++
                if (!extractor.advance()) break
            }
            if (count == 0L || firstUs > 250_000 || lastUs > expectedMs * 1000 + 1_000_000 ||
                !exportDurationMatches(expectedMs, (lastUs - firstUs) / 1000 + 1)) {
                throw ExportFailure("The output video timestamps are incomplete. Please export again.")
            }
        } finally { extractor.release() }
    }

    private fun inspect(expectedMs: Long, setSource: (MediaMetadataRetriever) -> Unit) {
        val retriever = MediaMetadataRetriever()
        try {
            setSource(retriever)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (!exportDurationMatches(expectedMs, duration) ||
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) != "video/mp4") {
                throw ExportFailure("The output video is incomplete or its duration is incorrect. Please export again.")
            }
            // Decode a real frame at each end; a non-empty file alone is not success.
            for (timeUs in listOf(0L, (duration - 100).coerceAtLeast(0L) * 1000)) {
                val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: throw ExportFailure("The exported video could not be decoded on this device. Try another source video.")
                frame.recycle()
            }
        } finally {
            retriever.release()
        }
    }
}
