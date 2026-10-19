package com.maastudio.app

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class ExportStage { IDLE, PREPARING, RENDERING, SAVING, SUCCESS, FAILED, CANCELLED }

internal data class ExportStatus(
    val stage: ExportStage = ExportStage.IDLE,
    val progress: Int? = null,
    val message: String? = null,
    val outputUri: String? = null,
    val filename: String? = null
) {
    val running: Boolean get() = stage in setOf(ExportStage.PREPARING, ExportStage.RENDERING, ExportStage.SAVING)
}

/** Owns a single immutable export transaction, independent of Compose and the timeline. */
internal class TimelineExporter(
    private val context: Context,
    private val engine: MediaExportEngine = createExportEngine(context)
) {
    val unavailableReason: String? get() = engine.unavailableReason
    private val outputs = ExportOutputStore(context)

    suspend fun recover() = withContext(Dispatchers.IO) { outputs.recoverInterruptedExport() }

    suspend fun export(plan: ExportPlan, legacyDestination: Uri? = null, status: (ExportStatus) -> Unit): Uri {
        // Reject before acquiring/cleaning any destination: source URIs are read-only
        // inputs and must never enter the output transaction, even on invalid calls.
        if (legacyDestination != null && (Build.VERSION.SDK_INT >= 29 ||
                legacyDestination.scheme != "content" ||
                plan.clips.any { Uri.parse(it.uri) == legacyDestination })) {
            throw ExportFailure("Choose a new output document, separate from the source videos.")
        }
        var temporary: File? = null
        var destination = legacyDestination
        var committed = false
        try {
            unavailableReason?.let { throw ExportFailure(it) }
            status(ExportStatus(ExportStage.PREPARING, message = "Checking source videos…"))
            withContext(Dispatchers.IO) {
                outputs.recoverInterruptedExport()
                // On API 26–28 this URI comes only from ACTION_CREATE_DOCUMENT.
                destination?.let {
                    try {
                        context.contentResolver.takePersistableUriPermission(it,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        throw ExportFailure("This save location cannot retain access during an interruption. Choose another document provider.")
                    }
                    outputs.trackPending(it)
                }
                plan.clips.forEach { clip ->
                    currentCoroutineContext().ensureActive()
                    val uri = Uri.parse(clip.uri)
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { }
                        ?: throw FileNotFoundException()
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        if (duration == null || clip.endMs > duration ||
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") {
                            throw ExportFailure("A source video or trim range is no longer valid. Open the clip and check its trim.")
                        }
                    } finally { retriever.release() }
                }
                if (context.cacheDir.usableSpace < 32L * 1024 * 1024) {
                    throw ExportFailure("Storage is nearly full. Free some space before exporting.")
                }
                check(outputs.temporaryDirectory.isDirectory || outputs.temporaryDirectory.mkdirs())
                // Transformer requires an unused output path rather than an existing file.
                temporary = File(outputs.temporaryDirectory, "render-${java.util.UUID.randomUUID()}.mp4")
            }
            status(ExportStatus(ExportStage.RENDERING, message = "Creating your video…"))
            engine.render(plan, requireNotNull(temporary)) { percent ->
                status(ExportStatus(ExportStage.RENDERING, percent, "Creating your video…"))
            }
            currentCoroutineContext().ensureActive()
            status(ExportStatus(ExportStage.SAVING, message = "Checking and saving the MP4…"))
            return withContext(Dispatchers.IO) {
                outputs.verify(requireNotNull(temporary), plan.durationMs, plan)
                currentCoroutineContext().ensureActive()
                val uri = if (Build.VERSION.SDK_INT >= 29) {
                    outputs.createMediaStoreOutput(plan.filename).also { destination = it }
                } else requireNotNull(destination) { "Choose a location for the exported video." }
                outputs.publish(requireNotNull(temporary), uri, plan.durationMs)
                currentCoroutineContext().ensureActive()
                // Complete transaction without a cancellation gap between publishing and success.
                uri
            }.also {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable + Dispatchers.IO) { outputs.finish() }
                committed = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            logPlaybackFailure("export", exception)
            throw ExportFailure(exportErrorMessage(exception))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                if (!committed) destination?.let { outputs.deletePending(it) }
                temporary?.delete()
            }
        }
    }
}

internal fun exportErrorMessage(exception: Exception): String {
    val causes = generateSequence<Throwable>(exception) { it.cause }.take(12).toList()
    return when {
        causes.any { it is SecurityException } -> "Access to a source or output location has expired. Choose it again and retry."
        causes.any { it is FileNotFoundException } -> "A source video or output location is unavailable. Choose it again and retry."
        causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC ||
            it.message.orEmpty().contains("ENOSPC") || it.message.orEmpty().contains("No space left", true) } ->
            "There is not enough storage to finish. Free some space and export again."
        exception is ExportFailure -> exception.message ?: "Export failed. Please try again."
        else -> "The video could not be exported. Check storage and try a shorter timeline or another source video."
    }
}
