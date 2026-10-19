package com.maastudio.app

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun createExportEngine(context: Context): MediaExportEngine =
    TransformerExportEngine(context.applicationContext)

/** Only this source directory requires the optional, matching Media3 modules. */
@androidx.annotation.OptIn(UnstableApi::class)
private class TransformerExportEngine(private val context: Context) : MediaExportEngine {
    override val unavailableReason: String? = null

    override suspend fun render(plan: ExportPlan, output: File, onProgress: (Int?) -> Unit) {
        // Transformer must be called from one application thread. Its codecs, rendering
        // and muxing execute on Media3's worker threads, not on the UI thread.
        withContext(Dispatchers.Main.immediate) {
            coroutineScope {
                val items = plan.clips.map { clip ->
                    val media = MediaItem.Builder().setUri(clip.uri)
                        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build())
                        .build()
                    EditedMediaItem.Builder(media).setEffects(Effects(emptyList(), listOf(
                        Presentation.createForWidthAndHeight(plan.width, plan.height, Presentation.LAYOUT_SCALE_TO_FIT),
                        FrameDropEffect.createDefaultFrameDropEffect(plan.frameRate.toFloat())
                    ))).build()
                }
                // Explicit audio track also supplies silence when a clip has no audio.
                val sequence = EditedMediaItemSequence.withAudioAndVideoFrom(items)
                val composition = Composition.Builder(sequence)
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                    .build()
                val completion = CompletableDeferred<Unit>()
                val transformer = Transformer.Builder(context)
                    // The emulator's goldfish H.264 decoder can initialize but fail
                    // while draining to a GL surface. Prefer its platform software
                    // decoder; physical-device codec ordering remains unchanged.
                    .setAssetLoaderFactory(ExoPlayerAssetLoader.Factory(context,
                        DefaultDecoderFactory.Builder(context)
                            .setEnableDecoderFallback(true)
                            .setMediaCodecSelector { mime, secure, tunneling ->
                                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                                    .sortedBy { it.name.startsWith("c2.goldfish.") }
                            }.build(), Clock.DEFAULT))
                    .setEncoderFactory(DefaultEncoderFactory.Builder(context)
                        .setEnableFallback(false)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder()
                            .setBitrate(plan.videoBitrate).build()).build())
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            completion.complete(Unit)
                        }

                        override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                            logPlaybackFailure("export", exception)
                            completion.completeExceptionally(ExportFailure(
                                "The device could not process this video (code ${exception.errorCode}). Try a shorter timeline or another source video.", exception
                            ))
                        }
                    }).build()
                val progress = launch {
                    val holder = ProgressHolder()
                    while (true) {
                        onProgress(if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE)
                            holder.progress.coerceIn(0, 99) else null)
                        delay(400)
                    }
                }
                try {
                    transformer.start(composition, output.absolutePath)
                    completion.await()
                } finally {
                    progress.cancel()
                    transformer.cancel()
                }
            }
        }
    }
}
