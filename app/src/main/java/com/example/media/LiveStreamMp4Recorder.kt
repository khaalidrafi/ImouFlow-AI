package com.example.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class RecordingResult(
    val elapsedSec: Int,
    val sizeBytes: Long,
    val framesWritten: Int,
    val wasPausedEarly: Boolean,
    val diagnosticMessage: String = ""
)

/**
 * Records live or playback RTSP/HLS streams to a standard H.264 MP4 using ExoPlayer +
 * MediaCodec surface encoding + MediaMuxer.
 *
 * Supports live progress reporting (elapsed seconds, bytes written, stage), graceful pause
 * finalization (flushes EOS + moov atom so partial MP4 chunks remain playable for resume),
 * and fresh stream/proxy creation on HD -> SD codec fallback.
 */
object LiveStreamMp4Recorder {
    private const val TAG = "LiveStreamMp4Recorder"
    private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val DRAIN_TIMEOUT_US = 10_000L

    @OptIn(UnstableApi::class)
    suspend fun recordToMp4(
        context: Context,
        streamUrl: String,
        isRtsp: Boolean,
        forceRtpTcp: Boolean,
        rtspTimeoutMs: Long,
        durationSec: Int,
        preferHd: Boolean,
        outputFile: File,
        stopGracefullySignal: AtomicBoolean? = null,
        onProgress: ((stage: String, elapsedSec: Int, bytesWritten: Long) -> Unit)? = null
    ): RecordingResult = recordToMp4WithSession(
        context = context,
        isRtsp = isRtsp,
        forceRtpTcp = forceRtpTcp,
        rtspTimeoutMs = rtspTimeoutMs,
        durationSec = durationSec,
        preferHd = preferHd,
        outputFile = outputFile,
        stopGracefullySignal = stopGracefullySignal,
        onProgress = onProgress,
        sessionFactory = { streamUrl to null }
    )

    @OptIn(UnstableApi::class)
    suspend fun recordToMp4WithSession(
        context: Context,
        isRtsp: Boolean,
        forceRtpTcp: Boolean,
        rtspTimeoutMs: Long,
        durationSec: Int,
        preferHd: Boolean,
        outputFile: File,
        stopGracefullySignal: AtomicBoolean? = null,
        activeResourceRef: AtomicReference<Closeable?>? = null,
        onProgress: ((stage: String, elapsedSec: Int, bytesWritten: Long) -> Unit)? = null,
        onPartialChunkSaved: ((RecordingResult) -> Unit)? = null,
        sessionFactory: suspend (useHd: Boolean) -> Pair<String, Closeable?>
    ): RecordingResult {
        if (outputFile.exists()) outputFile.delete()
        val width = if (preferHd) 1280 else 640
        val height = if (preferHd) 720 else 360
        val bitrate = if (preferHd) 2_000_000 else 800_000
        val partialSaved = AtomicBoolean(false)
        val wrappedPartialCallback: ((RecordingResult) -> Unit)? = onPartialChunkSaved?.let { cb ->
            { res ->
                partialSaved.set(true)
                cb(res)
            }
        }

        return try {
            val (streamUrl, resource) = sessionFactory(preferHd)
            activeResourceRef?.set(resource)
            try {
                if (stopGracefullySignal?.get() == true) {
                    return RecordingResult(
                        elapsedSec = 0,
                        sizeBytes = 0L,
                        framesWritten = 0,
                        wasPausedEarly = true,
                        diagnosticMessage = "Paused before connecting."
                    )
                }
                recordInternal(
                    context = context,
                    streamUrl = streamUrl,
                    isRtsp = isRtsp,
                    forceRtpTcp = forceRtpTcp,
                    rtspTimeoutMs = rtspTimeoutMs,
                    durationSec = durationSec,
                    targetWidth = width,
                    targetHeight = height,
                    bitrate = bitrate,
                    outputFile = outputFile,
                    stopGracefullySignal = stopGracefullySignal,
                    onProgress = onProgress,
                    onPartialChunkSaved = wrappedPartialCallback
                )
            } finally {
                activeResourceRef?.compareAndSet(resource, null)
                if (resource != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { resource.close() }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediaCodec.CodecException) {
            if (!preferHd || stopGracefullySignal?.get() == true || partialSaved.get()) throw e
            Log.w(TAG, "HD encoder (${width}x$height) failed; retrying 640x360 with fresh session", e)
            onProgress?.invoke("Retrying in SD (640×360)...", 0, 0L)
            if (outputFile.exists()) outputFile.delete()
            // Always create a brand-new session/proxy so single-accept loopback sockets never hang
            val (retryUrl, retryResource) = sessionFactory(false)
            activeResourceRef?.set(retryResource)
            try {
                recordInternal(
                    context = context,
                    streamUrl = retryUrl,
                    isRtsp = isRtsp,
                    forceRtpTcp = forceRtpTcp,
                    rtspTimeoutMs = rtspTimeoutMs,
                    durationSec = durationSec,
                    targetWidth = 640,
                    targetHeight = 360,
                    bitrate = 800_000,
                    outputFile = outputFile,
                    stopGracefullySignal = stopGracefullySignal,
                    onProgress = onProgress,
                    onPartialChunkSaved = wrappedPartialCallback
                )
            } finally {
                activeResourceRef?.compareAndSet(retryResource, null)
                if (retryResource != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { retryResource.close() }
                    }
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun recordInternal(
        context: Context,
        streamUrl: String,
        isRtsp: Boolean,
        forceRtpTcp: Boolean,
        rtspTimeoutMs: Long,
        durationSec: Int,
        targetWidth: Int,
        targetHeight: Int,
        bitrate: Int,
        outputFile: File,
        stopGracefullySignal: AtomicBoolean?,
        onProgress: ((stage: String, elapsedSec: Int, bytesWritten: Long) -> Unit)?,
        onPartialChunkSaved: ((RecordingResult) -> Unit)? = null
    ): RecordingResult {
        val connectTimeoutMs = rtspTimeoutMs.coerceIn(5_000L, 30_000L) + 6_000L
        val recordDurationMs = durationSec.coerceIn(5, 600) * 1000L

        if (stopGracefullySignal?.get() == true) {
            return RecordingResult(elapsedSec = 0, sizeBytes = 0L, framesWritten = 0, wasPausedEarly = true)
        }

        val encoder = createAvcEncoder(targetWidth, targetHeight, bitrate)
        val inputSurface: Surface = encoder.createInputSurface()
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val stopDrain = AtomicBoolean(false)
        val muxerStarted = AtomicBoolean(false)
        val framesWritten = AtomicInteger(0)
        val encodedBytes = AtomicLong(0L)
        val lastEncodedDurationUs = AtomicLong(0L)
        val drainError = AtomicReference<Throwable?>(null)
        val completed = AtomicBoolean(false)
        val stoppedByPause = AtomicBoolean(false)
        val finishedNormally = AtomicBoolean(false)
        val startedAtMs = AtomicLong(0L)

        val drainThread = Thread({
            drainEncoderLoop(
                encoder = encoder,
                muxer = muxer,
                stopSignal = stopDrain,
                muxerStarted = muxerStarted,
                framesWritten = framesWritten,
                encodedBytes = encodedBytes,
                lastEncodedDurationUs = lastEncodedDurationUs,
                errorRef = drainError
            )
        }, "ImouMp4Drain").apply { start() }

        var player: ExoPlayer? = null
        var progressJob: Job? = null
        var connectWatchdogJob: Job? = null
        var readyFallbackJob: Job? = null
        val mainScope = CoroutineScope(Dispatchers.Main.immediate)

        try {
            encoder.start()
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine<Unit> { cont ->
                    fun finishSuccess(paused: Boolean = false) {
                        if (paused) stoppedByPause.set(true) else finishedNormally.set(true)
                        if (completed.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    fun finishError(t: Throwable) {
                        if (completed.compareAndSet(false, true) && cont.isActive) {
                            cont.resumeWithException(t)
                        }
                    }

                    val mediaSourceFactory: MediaSource.Factory = if (isRtsp) {
                        RtspMediaSource.Factory()
                            .setForceUseRtpTcp(forceRtpTcp)
                            .setTimeoutMs(rtspTimeoutMs.coerceIn(5_000L, 30_000L))
                    } else {
                        val httpFactory = DefaultHttpDataSource.Factory()
                            .setConnectTimeoutMs(12_000)
                            .setReadTimeoutMs(15_000)
                            .setAllowCrossProtocolRedirects(true)
                        if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                            HlsMediaSource.Factory(httpFactory)
                        } else {
                            DefaultMediaSourceFactory(context).setDataSourceFactory(httpFactory)
                        }
                    }

                    val exo = ExoPlayer.Builder(context)
                        .setMediaSourceFactory(mediaSourceFactory)
                        .build()
                    player = exo

                    exo.trackSelectionParameters = exo.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                        .build()
                    exo.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                    exo.volume = 0f
                    exo.setVideoSurface(inputSurface)

                    val startedRecording = AtomicBoolean(false)

                    fun beginRecordCountdown(reason: String) {
                        if (!startedRecording.compareAndSet(false, true)) return
                        connectWatchdogJob?.cancel()
                        readyFallbackJob?.cancel()
                        startedAtMs.set(SystemClock.elapsedRealtime())
                        Log.i(TAG, "Recording started ($reason) for ${durationSec}s -> ${outputFile.name}")
                        onProgress?.invoke(
                            if (framesWritten.get() > 0) "Downloading video..." else "Waiting for first video frame...",
                            0,
                            0L
                        )
                        progressJob = mainScope.launch {
                            while (isActive && !completed.get()) {
                                val wallElapsedMs = SystemClock.elapsedRealtime() - startedAtMs.get()
                                val currentFrames = framesWritten.get()
                                val recordedSec = computeRecordedSeconds(
                                    encodedDurationUs = lastEncodedDurationUs.get(),
                                    framesWritten = currentFrames,
                                    wallElapsedMs = wallElapsedMs,
                                    capSec = durationSec
                                )
                                val currentBytes = if (currentFrames > 0) maxOf(outputFile.length(), encodedBytes.get()) else 0L
                                if (stopGracefullySignal?.get() == true) {
                                    onProgress?.invoke(
                                        if (currentFrames > 0) "Saving partial clip..." else "Pausing...",
                                        recordedSec,
                                        currentBytes
                                    )
                                    finishSuccess(paused = true)
                                    break
                                }
                                onProgress?.invoke(
                                    if (currentFrames > 0) "Downloading video..." else "Waiting for first video frame...",
                                    recordedSec,
                                    currentBytes
                                )
                                if (wallElapsedMs >= recordDurationMs) {
                                    finishSuccess(paused = false)
                                    break
                                }
                                delay(350L)
                            }
                        }
                    }

                    connectWatchdogJob = mainScope.launch {
                        val deadline = SystemClock.elapsedRealtime() + connectTimeoutMs
                        while (isActive && !startedRecording.get() && !completed.get()) {
                            if (stopGracefullySignal?.get() == true) {
                                finishSuccess(paused = true)
                                return@launch
                            }
                            if (SystemClock.elapsedRealtime() >= deadline) {
                                val transport = if (isRtsp) {
                                    if (forceRtpTcp) "RTSP TCP" else "RTSP UDP"
                                } else {
                                    "Cloud HLS"
                                }
                                finishError(
                                    IOException(
                                        "$transport timed out after ${connectTimeoutMs / 1000}s waiting for video frames. " +
                                            "Check that recordings exist in this time range and camera is on the same LAN."
                                    )
                                )
                                return@launch
                            }
                            delay(150L)
                        }
                    }

                    exo.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            beginRecordCountdown("first_frame")
                        }

                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            if (videoSize.width > 0 && videoSize.height > 0 && exo.playbackState == Player.STATE_READY) {
                                beginRecordCountdown("video_size_${videoSize.width}x${videoSize.height}")
                            }
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            when (playbackState) {
                                Player.STATE_BUFFERING -> {
                                    if (!startedRecording.get()) {
                                        onProgress?.invoke("Buffering SD stream...", 0, 0L)
                                    }
                                }
                                Player.STATE_READY -> {
                                    if (readyFallbackJob == null && !startedRecording.get()) {
                                        readyFallbackJob = mainScope.launch {
                                            delay(800L)
                                            if (!completed.get()) {
                                                beginRecordCountdown("state_ready")
                                            }
                                        }
                                    }
                                }
                                Player.STATE_ENDED -> {
                                    if (startedRecording.get()) {
                                        finishSuccess(paused = false)
                                    } else {
                                        finishError(
                                            IOException(
                                                "Stream ended before any video frames arrived. For SD playback, verify recordings exist in that time range."
                                            )
                                        )
                                    }
                                }
                                else -> Unit
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            finishError(IOException(formatPlaybackError(error, isRtsp), error))
                        }
                    })

                    cont.invokeOnCancellation {
                        progressJob?.cancel()
                        connectWatchdogJob.cancel()
                        readyFallbackJob?.cancel()
                    }

                    exo.setMediaItem(MediaItem.fromUri(Uri.parse(streamUrl)))
                    exo.prepare()
                    exo.playWhenReady = true
                }
            }
        } finally {
            progressJob?.cancel()
            connectWatchdogJob?.cancel()
            readyFallbackJob?.cancel()

            // Stop player playback first so no new frames enter the surface,
            // while keeping the surface attached until encoder EOS finishes flushing.
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
                runCatching {
                    player?.stop()
                }
            }

            // Signal end of stream and allow encoder drain thread to finalize MP4 moov atom (bounded wait)
            var muxerStoppedCleanly = false
            var muxerStopError: Throwable? = null
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatching { encoder.signalEndOfInputStream() }
                val waitDeadline = SystemClock.elapsedRealtime() + 2_000L
                while (drainThread.isAlive && SystemClock.elapsedRealtime() < waitDeadline) {
                    runCatching { drainThread.join(100L) }
                }
                stopDrain.set(true)
                if (drainThread.isAlive) {
                    runCatching { drainThread.interrupt() }
                    runCatching { drainThread.join(500L) }
                }

                try {
                    if (muxerStarted.get() && framesWritten.get() > 0) {
                        muxer.stop()
                        muxerStoppedCleanly = true
                    }
                } catch (t: Throwable) {
                    muxerStopError = t
                    Log.w(TAG, "muxer.stop() failed during finalization", t)
                }
                runCatching { muxer.release() }
            }

            // Now safely detach surface and release player/encoder resources
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
                runCatching {
                    player?.clearVideoSurface(inputSurface)
                    player?.release()
                }
                player = null
            }
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatching { encoder.stop() }
                runCatching { encoder.release() }
                runCatching { inputSurface.release() }
            }

            val totalWallMs = if (startedAtMs.get() > 0L) (SystemClock.elapsedRealtime() - startedAtMs.get()) else 0L

            // Preserve any valid finalized partial MP4 if the stream errored or coroutine cancelled mid-chunk
            if (!finishedNormally.get() && !stoppedByPause.get()) {
                val canSavePartial = drainError.get() == null &&
                    muxerStoppedCleanly &&
                    framesWritten.get() > 0 &&
                    outputFile.exists() &&
                    outputFile.length() > 0L
                if (canSavePartial && onPartialChunkSaved != null) {
                    val partialElapsedSec = computeRecordedSeconds(
                        encodedDurationUs = lastEncodedDurationUs.get(),
                        framesWritten = framesWritten.get(),
                        wallElapsedMs = totalWallMs,
                        capSec = durationSec
                    )
                    if (partialElapsedSec >= 1) {
                        runCatching {
                            onPartialChunkSaved.invoke(
                                RecordingResult(
                                    elapsedSec = partialElapsedSec,
                                    sizeBytes = outputFile.length(),
                                    framesWritten = framesWritten.get(),
                                    wasPausedEarly = true
                                )
                            )
                        }
                    } else {
                        runCatching { if (outputFile.exists()) outputFile.delete() }
                    }
                }
            }

            if (stoppedByPause.get() && !muxerStoppedCleanly && framesWritten.get() > 0 && muxerStopError != null) {
                if (outputFile.exists()) outputFile.delete()
                return RecordingResult(
                    elapsedSec = 0,
                    sizeBytes = 0L,
                    framesWritten = 0,
                    wasPausedEarly = true,
                    diagnosticMessage = "MP4 finalize error: ${muxerStopError?.localizedMessage ?: muxerStopError?.javaClass?.simpleName}."
                )
            }
        }

        val totalWallMs = if (startedAtMs.get() > 0L) (SystemClock.elapsedRealtime() - startedAtMs.get()) else 0L

        // If user paused gracefully before any frame arrived, preserve zero-progress cleanly with reason
        if (stoppedByPause.get() && framesWritten.get() <= 0) {
            if (outputFile.exists()) outputFile.delete()
            return RecordingResult(
                elapsedSec = 0,
                sizeBytes = 0L,
                framesWritten = 0,
                wasPausedEarly = true,
                diagnosticMessage = "No video frames decoded yet when paused."
            )
        }

        drainError.get()?.let { err ->
            if (outputFile.exists()) outputFile.delete()
            throw IOException("MP4 encoding failed: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
        }

        if (framesWritten.get() <= 0 || !outputFile.exists() || outputFile.length() == 0L) {
            if (outputFile.exists()) outputFile.delete()
            throw IOException(
                "Connected to stream, but 0 video frames were encoded. Confirm camera streams H.264/H.265 and try SD sub-stream (subtype=1)."
            )
        }

        val finalElapsedSec = if (stoppedByPause.get()) {
            computeRecordedSeconds(
                encodedDurationUs = lastEncodedDurationUs.get(),
                framesWritten = framesWritten.get(),
                wallElapsedMs = totalWallMs,
                capSec = durationSec
            )
        } else {
            maxOf(
                computeRecordedSeconds(
                    encodedDurationUs = lastEncodedDurationUs.get(),
                    framesWritten = framesWritten.get(),
                    wallElapsedMs = totalWallMs,
                    capSec = durationSec
                ),
                durationSec
            ).coerceAtMost(durationSec)
        }

        if (stoppedByPause.get() && finalElapsedSec < 1) {
            val frames = framesWritten.get()
            if (outputFile.exists()) outputFile.delete()
            return RecordingResult(
                elapsedSec = 0,
                sizeBytes = 0L,
                framesWritten = 0,
                wasPausedEarly = true,
                diagnosticMessage = "Only $frames frame${if (frames == 1) "" else "s"} (<1s) encoded when paused."
            )
        }

        return RecordingResult(
            elapsedSec = finalElapsedSec,
            sizeBytes = outputFile.length(),
            framesWritten = framesWritten.get(),
            wasPausedEarly = stoppedByPause.get()
        )
    }

    internal fun computeRecordedSeconds(
        encodedDurationUs: Long,
        framesWritten: Int,
        wallElapsedMs: Long,
        capSec: Int
    ): Int {
        if (framesWritten <= 0) return 0
        val byEncoded = (encodedDurationUs / 1_000_000L).toInt()
        if (byEncoded >= 1) return byEncoded.coerceIn(1, capSec)
        val byFrames = framesWritten / 15
        val byWall = (wallElapsedMs / 1000L).toInt()
        val fallback = when {
            byFrames >= 1 -> byFrames
            framesWritten >= 5 && byWall >= 1 -> byWall.coerceAtMost(2)
            else -> 0
        }
        return fallback.coerceIn(0, capSec)
    }

    private fun createAvcEncoder(width: Int, height: Int, bitrate: Int): MediaCodec {
        val safeW = (width / 2) * 2
        val safeH = (height / 2) * 2
        val format = MediaFormat.createVideoFormat(MIME_AVC, safeW, safeH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 15)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        return MediaCodec.createEncoderByType(MIME_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    private fun drainEncoderLoop(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        stopSignal: AtomicBoolean,
        muxerStarted: AtomicBoolean,
        framesWritten: AtomicInteger,
        encodedBytes: AtomicLong,
        lastEncodedDurationUs: AtomicLong,
        errorRef: AtomicReference<Throwable?>
    ) {
        val bufferInfo = MediaCodec.BufferInfo()
        var videoTrackIndex = -1
        var firstPtsUs = -1L
        var lastPtsUs = -1L

        try {
            while (!stopSignal.get()) {
                val outputIndex = try {
                    encoder.dequeueOutputBuffer(bufferInfo, DRAIN_TIMEOUT_US)
                } catch (e: IllegalStateException) {
                    break
                }

                when {
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted.get()) {
                            videoTrackIndex = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted.set(true)
                        }
                    }
                    outputIndex >= 0 -> {
                        val encodedData = encoder.getOutputBuffer(outputIndex)
                        if (encodedData != null && muxerStarted.get()) {
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && bufferInfo.size > 0) {
                                if (firstPtsUs < 0L) {
                                    firstPtsUs = bufferInfo.presentationTimeUs
                                }
                                var normalizedPts = (bufferInfo.presentationTimeUs - firstPtsUs).coerceAtLeast(0L)
                                if (normalizedPts <= lastPtsUs) {
                                    normalizedPts = lastPtsUs + 1L
                                }
                                lastPtsUs = normalizedPts
                                bufferInfo.presentationTimeUs = normalizedPts

                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                                framesWritten.incrementAndGet()
                                encodedBytes.addAndGet(bufferInfo.size.toLong())
                                lastEncodedDurationUs.set(normalizedPts)
                            }
                        }
                        encoder.releaseOutputBuffer(outputIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Encoder drain loop error", e)
            errorRef.compareAndSet(null, e)
        }
    }

    @OptIn(UnstableApi::class)
    private fun formatPlaybackError(error: PlaybackException, isRtsp: Boolean): String {
        val codeName = error.errorCodeName
        val rootCause = generateSequence<Throwable>(error) { it.cause }.lastOrNull()
        val detail = rootCause?.localizedMessage?.takeIf { it.isNotBlank() }
            ?: error.localizedMessage?.takeIf { it.isNotBlank() }
            ?: codeName
        return formatErrorDetails(codeName, detail, isRtsp)
    }

    internal fun formatErrorDetails(codeName: String, detail: String, isRtsp: Boolean): String {
        val lower = "$codeName $detail".lowercase()
        val hint = when {
            "401" in lower || "unauthorized" in lower ->
                " (Check RTSP username 'admin' & Safety Code on the camera label.)"
            "454" in lower || "session not found" in lower ->
                " (Camera closed RTSP session; try again or toggle RTP over TCP.)"
            "404" in lower || "not found" in lower ->
                " (Stream path not found — for SD playback, confirm recordings exist in this time range.)"
            "missing sprop" in lower ->
                " (Camera did not advertise H.264/H.265 SPS/PPS parameters in SDP; try switching stream subtype.)"
            "missing attribute control" in lower ->
                " (Camera SDP omitted track control URI.)"
            "fmtp" in lower ->
                " (Camera SDP omitted fmtp parameters; retrying through local SDP proxy.)"
            "timeout" in lower || "timed out" in lower ->
                " (Check that phone & camera are on the same LAN/Wi-Fi.)"
            "refused" in lower ->
                " (Connection refused — verify camera IP & RTSP port 554.)"
            isRtsp ->
                ""
            else ->
                ""
        }
        return "$codeName: $detail$hint"
    }
}
