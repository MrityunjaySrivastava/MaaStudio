package com.maastudio.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Generated gray test frames are fixtures, never represented as event footage. */
class ExportMediaTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun realMp4CanBeVerifiedPublishedAndReopened() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val file = testVideo(64, 96, 100)
        val store = ExportOutputStore(context)
        var uri: Uri? = null
        try {
            store.verify(file, 2_000)
            uri = store.createMediaStoreOutput("MaaStudio-Publication-Test.mp4")
            store.publish(file, uri, 2_000)
            store.finish()
            store.verify(uri, 2_000)
            context.contentResolver.openFileDescriptor(uri, "r")!!.use { assertTrue(it.statSize > 0) }
        } finally {
            uri?.let { store.deletePending(it) }
            file.delete()
        }
    }

    @Test fun cancellationAfterPreflightRemovesPartialRenderAndPreservesSource() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val source = testVideo(64, 96, 100)
        val store = ExportOutputStore(context)
        var uri: Uri? = null
        var renderCalled = false
        try {
            val sourceUri = store.createMediaStoreOutput("MaaStudio-Cancellation-Source.mp4")
            uri = sourceUri
            store.publish(source, sourceUri, 2_000)
            store.finish()
            val project = EditingProject(clips = listOf(EditableClip(sourceUri.toString(), "Fixture", 2_000,
                TrimRange(300, 1_500), true)))
            val engine = object : MediaExportEngine {
                override val unavailableReason: String? = null
                override suspend fun render(plan: ExportPlan, output: File, onProgress: (Int?) -> Unit) {
                    renderCalled = true
                    output.writeText("Incomplete render")
                    throw CancellationException("Test cancellation")
                }
            }
            try {
                TimelineExporter(context, engine).export(ExportPlan.create(project, "Cancelled")) {}
                fail("Cancellation was swallowed")
            } catch (_: CancellationException) { }
            assertTrue(renderCalled)
            assertTrue(store.temporaryDirectory.listFiles().orEmpty().none { it.name.startsWith("render-") })
            store.verify(sourceUri, 2_000)
            assertEquals(TrimRange(300, 1_500), project.clips.single().trim)
        } finally {
            uri?.let { store.deletePending(it) }
            source.delete()
        }
    }

    @Test fun transformerCombinesTwoDifferentTrimRangesAndOrientations() = runBlocking {
        assumeTrue("Transformer dependency is unavailable in this build", createExportEngine(context).unavailableReason == null)
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val store = ExportOutputStore(context)
        val files = mutableListOf<File>()
        val uris = mutableListOf<Uri>()
        try {
            val silent = testVideo(96, 64, 45)
            files += silent
            files += withTone(silent)
            files += testVideo(64, 96, 200)
            files.drop(1).forEachIndexed { index, file ->
                val uri = store.createMediaStoreOutput("MaaStudio-Composition-Source-$index.mp4")
                uris += uri
                store.publish(file, uri, 2_000)
                store.finish()
            }
            val project = EditingProject(clips = listOf(
                EditableClip(uris[0].toString(), "Dark landscape", 2_000, TrimRange(200, 800), true),
                EditableClip(uris[1].toString(), "Light portrait", 2_000, TrimRange(500, 1_500), true)))
            val result = TimelineExporter(context).export(ExportPlan.create(project, "MaaStudio-Composition-Test")) {}
            uris += result
            store.verify(result, 1_600)
            assertToneThenSilence(result)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, result)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                assertTrue(kotlin.math.abs(duration - 1_600) <= 250)
                assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                val dark = retriever.getFrameAtTime(300_000, MediaMetadataRetriever.OPTION_CLOSEST)!!
                val light = retriever.getFrameAtTime(1_100_000, MediaMetadataRetriever.OPTION_CLOSEST)!!
                try {
                    assertEquals(1280, dark.width)
                    assertEquals(720, dark.height)
                    assertTrue(android.graphics.Color.red(light.getPixel(light.width / 2, light.height / 2)) >
                        android.graphics.Color.red(dark.getPixel(dark.width / 2, dark.height / 2)) + 60)
                } finally { dark.recycle(); light.recycle() }
            } finally { retriever.release() }
        } finally {
            uris.forEach { store.deletePending(it) }
            files.forEach { it.delete() }
        }
    }

    private fun assertToneThenSilence(uri: Uri) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var started = false
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm"
            }
            extractor.selectTrack(track)
            val codec = MediaCodec.createDecoderByType("audio/mp4a-latm")
            decoder = codec
            codec.configure(extractor.getTrackFormat(track), null, null, 0)
            codec.start()
            started = true
            var inputEnd = false
            var outputEnd = false
            var tonePeak = 0
            var silencePeak = 0
            var silenceSamples = 0
            // AAC priming may legitimately produce negative initial decoded PTS.
            var previousUs = Long.MIN_VALUE
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (!outputEnd) {
                check(SystemClock.elapsedRealtime() < deadline) { "Audio decode timed out" }
                if (!inputEnd) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(requireNotNull(codec.getInputBuffer(index)), 0)
                        inputEnd = size < 0
                        codec.queueInputBuffer(index, 0, maxOf(0, size), if (inputEnd) 0 else extractor.sampleTime,
                            if (inputEnd) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!inputEnd) extractor.advance()
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index >= 0) {
                    if (info.size > 0) {
                        assertTrue("Decoded audio PTS moved from $previousUs to ${info.presentationTimeUs}",
                            info.presentationTimeUs >= previousUs)
                        previousUs = info.presentationTimeUs
                        val buffer = requireNotNull(codec.getOutputBuffer(index)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        while (buffer.remaining() >= 2) {
                            val sample = kotlin.math.abs(buffer.short.toInt())
                            if (info.presentationTimeUs in 100_000..400_000) tonePeak = maxOf(tonePeak, sample)
                            if (info.presentationTimeUs in 900_000..1_300_000) {
                                silencePeak = maxOf(silencePeak, sample)
                                silenceSamples++
                            }
                        }
                    }
                    outputEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                }
            }
            assertTrue("Source tone was lost", tonePeak > 1000)
            assertTrue("No PCM decoded for silent segment", silenceSamples > 0)
            assertTrue("Source sound leaked into silent clip: $silencePeak", silencePeak < 200)
        } finally {
            try { if (started) decoder?.stop() } finally { decoder?.release(); extractor.release() }
        }
    }

    /** Real AAC tone plus video fixture, streamed through platform codecs/muxers. */
    private fun withTone(video: File): File {
        val audio = File(context.cacheDir, "tone-${java.util.UUID.randomUUID()}.m4a")
        val result = File(context.cacheDir, "av-${java.util.UUID.randomUUID()}.mp4")
        val encoder = MediaCodec.createEncoderByType("audio/mp4a-latm")
        val audioMuxer = MediaMuxer(audio.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        var muxing = false
        try {
            encoder.configure(MediaFormat.createAudioFormat("audio/mp4a-latm", 44_100, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            started = true
            var samples = 0
            var queuedEnd = false
            var ended = false
            var track = -1
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (!ended) {
                check(SystemClock.elapsedRealtime() < deadline) { "Audio fixture timed out" }
                if (!queuedEnd) {
                    val index = encoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = requireNotNull(encoder.getInputBuffer(index)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        buffer.clear()
                        val count = minOf(buffer.remaining() / 2, 1024, 88_200 - samples)
                        repeat(count) { offset ->
                            buffer.putShort((kotlin.math.sin((samples + offset) * 2 * Math.PI * 440 / 44_100) * 8_000).toInt().toShort())
                        }
                        encoder.queueInputBuffer(index, 0, count * 2, samples * 1_000_000L / 44_100,
                            if (count == 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        samples += count
                        queuedEnd = count == 0
                    }
                }
                val index = encoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = audioMuxer.addTrack(encoder.outputFormat)
                    audioMuxer.start()
                    muxing = true
                } else if (index >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        audioMuxer.writeSampleData(track, requireNotNull(encoder.getOutputBuffer(index)), info)
                    }
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(index, false)
                }
            }
        } finally {
            try { if (started) encoder.stop() } finally { encoder.release() }
            try { if (muxing) audioMuxer.stop() } finally { audioMuxer.release() }
        }
        val extractors = listOf(MediaExtractor(), MediaExtractor())
        val muxer = MediaMuxer(result.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var copying = false
        try {
            extractors[0].setDataSource(video.absolutePath)
            extractors[1].setDataSource(audio.absolutePath)
            val tracks = extractors.map { muxer.addTrack(it.getTrackFormat(0)) }
            muxer.start()
            copying = true
            val buffer = java.nio.ByteBuffer.allocate(256 * 1024)
            extractors.forEachIndexed { index, extractor ->
                extractor.selectTrack(0)
                while (extractor.sampleTime >= 0) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val info = MediaCodec.BufferInfo().apply {
                        set(0, size, extractor.sampleTime, extractor.sampleFlags)
                    }
                    muxer.writeSampleData(tracks[index], buffer, info)
                    if (!extractor.advance()) break
                }
            }
        } finally {
            extractors.forEach { it.release() }
            try { if (copying) muxer.stop() } finally { muxer.release(); audio.delete() }
        }
        return result
    }

    @Test fun singleClipUsesNonKeyframeTrimAndRotationMetadata() = runBlocking {
        assumeTrue(createExportEngine(context).unavailableReason == null)
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val store = ExportOutputStore(context)
        val file = testVideo(96, 64, 160, rotation = 90)
        val uris = mutableListOf<Uri>()
        try {
            val source = store.createMediaStoreOutput("MaaStudio-Rotation-Source.mp4")
            uris += source
            store.publish(file, source, 2_000)
            store.finish()
            val project = EditingProject(aspect = ProjectAspect.PORTRAIT, clips = listOf(
                EditableClip(source.toString(), "Rotated", 2_000, TrimRange(350, 1_450), true)))
            val result = TimelineExporter(context).export(ExportPlan.create(project, "MaaStudio-Single-Test")) {}
            uris += result
            store.verify(result, 1_100)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, result)
                val frame = requireNotNull(retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST))
                try {
                    assertEquals(720, frame.width)
                    assertEquals(1280, frame.height)
                    // A 96x64 encoded source rotated 90 degrees should nearly fill
                    // the portrait frame, rather than become a narrow landscape band.
                    assertTrue(android.graphics.Color.red(frame.getPixel(frame.width / 2, frame.height / 5)) > 80)
                } finally { frame.recycle() }
            } finally { retriever.release() }
        } finally {
            uris.forEach { store.deletePending(it) }
            file.delete()
        }
    }

    private fun testVideo(width: Int, height: Int, luminance: Int, rotation: Int = 0): File {
        val file = File(context.cacheDir, "fixture-${java.util.UUID.randomUUID()}.mp4")
        val format = MediaFormat.createVideoFormat("video/avc", width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 150_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoderName = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.contains("video/avc") }
            .sortedBy { if (it.name.startsWith("c2.android.") || it.name.startsWith("OMX.google.")) 0 else 1 }
            .first { it.getCapabilitiesForType("video/avc").colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) }.name
        val encoder = MediaCodec.createByCodecName(encoderName)
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(rotation)
        var muxing = false
        var encoding = false
        var complete = false
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            encoding = true
            val info = MediaCodec.BufferInfo()
            var frame = 0
            var track = -1
            val deadline = SystemClock.elapsedRealtime() + 45_000
            while (!complete) {
                check(SystemClock.elapsedRealtime() < deadline) { "Test encoder timed out" }
                if (frame <= 20) {
                    val input = encoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        if (frame == 20) {
                            encoder.queueInputBuffer(input, 0, 0, 2_000_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val image = requireNotNull(encoder.getInputImage(input))
                            try {
                                image.planes.forEachIndexed { planeIndex, plane ->
                                    val columns = if (planeIndex == 0) width else width / 2
                                    val rows = if (planeIndex == 0) height else height / 2
                                    val base = plane.buffer.position()
                                    for (row in 0 until rows) for (column in 0 until columns) {
                                        plane.buffer.put(base + row * plane.rowStride + column * plane.pixelStride,
                                            (if (planeIndex == 0) luminance else 128).toByte())
                                    }
                                }
                            } finally { image.close() }
                            encoder.queueInputBuffer(input, 0, width * height * 3 / 2, frame * 100_000L, 0)
                        }
                        frame++
                    }
                }
                val output = encoder.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxing = true
                } else if (output >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(muxing)
                        val buffer = requireNotNull(encoder.getOutputBuffer(output))
                        buffer.position(info.offset); buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    complete = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(output, false)
                }
            }
        } finally {
            if (encoding) encoder.stop()
            encoder.release()
            if (muxing) muxer.stop()
            muxer.release()
            if (!complete) file.delete()
        }
        return file
    }
}
