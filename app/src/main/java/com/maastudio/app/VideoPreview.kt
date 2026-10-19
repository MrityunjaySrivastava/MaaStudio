package com.maastudio.app

import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Owns one foreground player; saved playback state contains no player or View references. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun VideoPreviewScreen(
    uri: String,
    filename: String,
    onBack: () -> Unit,
    trimRange: TrimRange? = null,
    title: String = "Video preview",
    backLabel: String = "Back to selected videos",
    onSourceDuration: (Long) -> Unit = {},
    sequence: List<EditableClip>? = null,
    controls: @Composable ColumnScope.() -> Unit = {}
) {
    // Applying a new range resets relative playback position and releases the old player.
    key(uri, trimRange, sequence) {
        VideoPreviewContent(uri, filename, onBack, trimRange, title, backLabel, onSourceDuration, sequence, controls)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoPreviewContent(
    uri: String, filename: String, onBack: () -> Unit, trimRange: TrimRange?,
    title: String, backLabel: String, onSourceDuration: (Long) -> Unit,
    sequence: List<EditableClip>?,
    controls: @Composable ColumnScope.() -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = checkNotNull(LocalView.current.findViewTreeLifecycleOwner())
    var position by rememberSaveable(uri) { mutableLongStateOf(0L) }
    var itemIndex by rememberSaveable(uri) { mutableIntStateOf(0) }
    var playWhenReady by rememberSaveable(uri) { mutableStateOf(false) }
    var error by remember(uri) { mutableStateOf<String?>(null) }
    var retry by remember(uri) { mutableIntStateOf(0) }
    var player by remember(uri) { mutableStateOf<ExoPlayer?>(null) }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    val reportSourceDuration by rememberUpdatedState(onSourceDuration)
    val mediaId = remember(uri) { mediaLogId(uri) }
    // Reset synchronously on Retry so a stale successful check cannot prepare a new player.
    var readCheck by remember(uri, retry) { mutableStateOf<PreviewReadCheck?>(null) }
    LaunchedEffect(uri, retry) {
        readCheck = withContext(Dispatchers.IO) {
            (sequence?.map { it.uri } ?: listOf(uri)).map {
                checkPreviewReadAccess(context.applicationContext, it)
            }.firstOrNull { it.error != null } ?: PreviewReadCheck()
        }
    }
    BackHandler(onBack = onBack)

    DisposableEffect(uri, lifecycleOwner, retry, readCheck) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val state = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> playbackState.toString()
                }
                if (playbackState == Player.STATE_READY && trimRange == null && sequence == null) {
                    player?.duration?.takeIf { it > 0 }?.let { reportSourceDuration(it) }
                }
                Log.i(PLAYBACK_TAG, "media=$mediaId state=$state position=${player?.currentPosition} duration=${player?.duration}")
            }

            override fun onRenderedFirstFrame() {
                Log.i(PLAYBACK_TAG, "media=$mediaId first video frame rendered")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.i(PLAYBACK_TAG, "media=$mediaId isPlaying=$isPlaying")
                playerView?.keepScreenOn = isPlaying
            }

            override fun onPlayerError(playbackError: PlaybackException) {
                logPlaybackFailure(mediaId, playbackError)
                error = playbackErrorMessage(playbackError)
                player?.pause()
                playWhenReady = false
            }
        }

        val analytics = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime,
                decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i(PLAYBACK_TAG, "media=$mediaId videoDecoder=$decoderName")
            }
            override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) {
                logPlaybackFailure(mediaId, videoCodecError)
            }
            override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
                logPlaybackFailure(mediaId, audioCodecError)
            }
        }

        fun releasePlayer() {
            player?.let { current ->
                position = current.currentPosition.coerceAtLeast(0L)
                itemIndex = current.currentMediaItemIndex.coerceAtLeast(0)
                playWhenReady = current.playWhenReady && current.playerError == null
                playerView?.keepScreenOn = false
                playerView?.player = null
                current.removeListener(listener)
                current.removeAnalyticsListener(analytics)
                Log.i(PLAYBACK_TAG, "media=$mediaId releasing player position=$position")
                current.release()
            }
            player = null
        }

        fun startPlayer() {
            if (player != null || readCheck == null) return
            if (readCheck?.error != null) {
                error = readCheck?.error
                return
            }
            error = null
            try {
                // This emulator's Goldfish H.264/HEVC codecs advertise support but fail
                // while queuing buffers. Prefer the platform software alternatives on
                // Goldfish/Ranchu only; physical devices keep the default codec order.
                val renderers = DefaultRenderersFactory(context.applicationContext)
                    .setEnableDecoderFallback(true)
                if (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") {
                    renderers.setMediaCodecSelector { mimeType, secure, tunneling ->
                        val candidates = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
                        val ordered = candidates.sortedBy { it.name.startsWith("c2.goldfish.") }
                        Log.i(PLAYBACK_TAG, "media=$mediaId emulator decoders mime=$mimeType order=${ordered.map { it.name }}")
                        ordered
                    }
                }
                val current = ExoPlayer.Builder(context.applicationContext, renderers).build()
                player = current // Retain ownership even if configuration or preparation fails.
                current.addListener(listener)
                current.addAnalyticsListener(analytics)
                current.setAudioAttributes(AudioAttributes.DEFAULT, true)
                current.setHandleAudioBecomingNoisy(true)
                val mediaItem = MediaItem.Builder().setUri(Uri.parse(uri)).apply {
                    trimRange?.let { range ->
                        setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(range.startMs)
                            .setEndPositionMs(range.endMs)
                            .build())
                    }
                }.build()
                if (sequence == null) current.setMediaItem(mediaItem) else {
                    current.setMediaItems(sequence.map { clip ->
                        MediaItem.Builder().setUri(Uri.parse(clip.uri)).setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(clip.trim!!.startMs)
                                .setEndPositionMs(clip.trim.endMs).build()
                        ).build()
                    })
                }
                current.seekTo(itemIndex, position)
                current.playWhenReady = playWhenReady
                Log.i(PLAYBACK_TAG, "media=$mediaId prepare uriMatches=${current.currentMediaItem?.localConfiguration?.uri == Uri.parse(uri)} resumeMs=$position")
                Log.i(PLAYBACK_TAG, "media=$mediaId trimStartMs=${trimRange?.startMs ?: 0} trimEndMs=${trimRange?.endMs ?: "source-end"}")
                current.prepare()
            } catch (exception: Exception) {
                logPlaybackFailure(mediaId, exception)
                releasePlayer()
                error = "Video playback could not start. Please try again or choose another video."
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            Log.d(PLAYBACK_TAG, "media=$mediaId lifecycle=$event")
            when (event) {
                Lifecycle.Event.ON_START -> startPlayer()
                Lifecycle.Event.ON_STOP -> releasePlayer()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            startPlayer()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            releasePlayer()
        }
    }

    Column(Modifier.widthIn(max = 840.dp).fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(backLabel)
        }
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(filename, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = true
                    controllerAutoShow = true
                    controllerHideOnTouch = false
                    controllerShowTimeoutMs = 0 // Keep time, seek bar and playback controls visible.
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setShowNextButton(sequence != null)
                    setShowPreviousButton(sequence != null)
                    playerView = this
                }
            },
            update = { view ->
                view.player = player
                view.showController()
                view.keepScreenOn = player?.isPlaying == true
            },
            onRelease = { view ->
                view.player = null
                view.keepScreenOn = false
                if (playerView === view) playerView = null
            },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
        error?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 12.dp))
            TextButton(onClick = { retry++ }) { Text("Try again") }
        }
        controls()
        Spacer(Modifier.height(16.dp))
    }
}
