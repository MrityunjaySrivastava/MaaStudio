package com.maastudio.app

import android.content.Context
import android.media.MediaCodec
import android.net.Uri
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

internal const val PLAYBACK_TAG = "MaaStudioPlayback"

// Correlate selection, access checks and player events without logging the URI or filename.
internal fun mediaLogId(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }

internal data class PreviewReadCheck(val error: String? = null)

internal fun checkPreviewReadAccess(context: Context, value: String): PreviewReadCheck {
    val uri = Uri.parse(value)
    val id = mediaLogId(value)
    if (uri.scheme != "content") {
        Log.e(PLAYBACK_TAG, "media=$id rejected non-content URI")
        return PreviewReadCheck("This video reference is invalid. Go back and choose the video again.")
    }
    return try {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri)
        val persisted = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        val descriptor = resolver.openAssetFileDescriptor(uri, "r")
            ?: throw FileNotFoundException("No media descriptor")
        descriptor.use {
            val firstByte = it.createInputStream().use { stream -> stream.read() }
            if (firstByte == -1) throw IOException("Empty media stream")
            Log.i(PLAYBACK_TAG, "media=$id readable=true mime=$mimeType bytes=${it.declaredLength} " +
                "offset=${it.startOffset} persistedRead=$persisted")
        }
        PreviewReadCheck()
    } catch (exception: Exception) {
        logPlaybackFailure(id, exception)
        PreviewReadCheck(when (exception) {
            is SecurityException -> "Access to this video has expired. Go back and choose it again."
            is FileNotFoundException -> "This video is no longer available. Go back and choose it again."
            else -> "This video could not be read. Check that it is available on this device, then try again."
        })
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun logPlaybackFailure(id: String, exception: Throwable) {
    if (exception is PlaybackException) {
        Log.e(PLAYBACK_TAG, "media=$id errorCode=${exception.errorCode} name=${exception.errorCodeName}")
    }
    if (exception is ExoPlaybackException) {
        val format = exception.rendererFormat
        Log.e(PLAYBACK_TAG, "media=$id type=${exception.type} renderer=${exception.rendererName} " +
            "index=${exception.rendererIndex} formatSupport=${exception.rendererFormatSupport} " +
            "mime=${format?.sampleMimeType} codecs=${format?.codecs} " +
            "size=${format?.width}x${format?.height}")
    }
    // Do not pass an unfiltered Throwable to Log: source exception messages can contain URIs.
    var cause: Throwable? = exception
    val seen = mutableSetOf<Throwable>()
    while (cause != null && seen.add(cause)) {
        val current = cause
        Log.e(PLAYBACK_TAG, "media=$id cause=${current.javaClass.name}: ${safeDiagnostic(current.message)}")
        if (current is MediaCodecDecoderException) {
            Log.e(PLAYBACK_TAG, "media=$id decoder=${current.codecInfo?.name} diagnostic=${current.diagnosticInfo}")
        }
        if (current is MediaCodec.CodecException) {
            Log.e(PLAYBACK_TAG, "media=$id codecDiagnostic=${current.diagnosticInfo} " +
                "recoverable=${current.isRecoverable} transient=${current.isTransient}")
        }
        current.stackTrace.take(12).forEach { Log.e(PLAYBACK_TAG, "    at $it") }
        cause = current.cause
    }
}

private fun safeDiagnostic(message: String?): String = message.orEmpty()
    .replace(Regex("(?:content|file|https?)://\\S+"), "[redacted URI]")
    .replace(Regex("(?:[A-Za-z]:[\\\\/]|/)[^\\s,;)]*"), "[redacted path]")
    .take(1200)

internal fun playbackErrorMessage(exception: PlaybackException): String {
    val reason = when (exception.errorCode) {
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "Access to this video has expired. Go back and choose it again."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "This video is no longer available. Go back and choose it again."
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED -> "The device's video or audio decoder failed. Try again; if it still fails, try another device or video."
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This device cannot play this video's format. Try another device or video."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "This video is damaged or uses an unsupported container. Choose another video."
        else -> "This video could not be played. Try again or choose another video."
    }
    return "$reason (${exception.errorCodeName}, ${exception.errorCode})"
}
