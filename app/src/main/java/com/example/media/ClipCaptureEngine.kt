package com.example.media

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.example.data.local.ClipHistoryEntity
import com.example.data.local.ClipHistoryRepository
import com.example.data.local.SettingsRepository
import com.example.imou.ImouOpenApiClient
import com.example.model.CameraSettings
import com.example.model.RoutingMode
import com.example.photos.GooglePhotosClient
import java.io.File
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

data class CaptureOutcome(
    val clipId: Long,
    val filename: String,
    val mediaStoreUri: String,
    val sourceMode: String,
    val sizeBytes: Long,
    val durationSec: Int,
    val photosUploaded: Boolean = false,
    val localDeleted: Boolean = false
)

class ClipCaptureEngine(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val clipHistoryRepository: ClipHistoryRepository,
    private val mediaStoreClipSaver: MediaStoreClipSaver,
    private val imouOpenApiClient: ImouOpenApiClient,
    private val googlePhotosClient: GooglePhotosClient
) {
    companion object {
        private const val TAG = "ClipCaptureEngine"
        private val FILE_TS_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

        fun buildLiveRtspUrl(settings: CameraSettings, subtypeOverride: Int? = null): String {
            val encodedUser = URLEncoder.encode(settings.rtspUsername.ifBlank { "admin" }, "UTF-8")
            val encodedPass = URLEncoder.encode(settings.safetyCode, "UTF-8")
            val subtype = subtypeOverride ?: settings.streamSubtype
            return "rtsp://$encodedUser:$encodedPass@${settings.cameraIp}:${settings.rtspPort}" +
                "/cam/realmonitor?channel=1&subtype=$subtype"
        }

        fun buildPlaybackRtspUrl(
            settings: CameraSettings,
            startTimeParam: String,
            endTimeParam: String,
            subtypeOverride: Int? = null
        ): String {
            val encodedUser = URLEncoder.encode(settings.rtspUsername.ifBlank { "admin" }, "UTF-8")
            val encodedPass = URLEncoder.encode(settings.safetyCode, "UTF-8")
            val subtype = subtypeOverride ?: settings.streamSubtype
            return "rtsp://$encodedUser:$encodedPass@${settings.cameraIp}:${settings.rtspPort}" +
                "/cam/playback?channel=1&subtype=$subtype&starttime=$startTimeParam&endtime=$endTimeParam"
        }

        fun buildMaskedRtspUrl(settings: CameraSettings, subtypeOverride: Int? = null): String {
            val user = settings.rtspUsername.ifBlank { "admin" }
            val subtype = subtypeOverride ?: settings.streamSubtype
            val masked = if (settings.safetyCode.isBlank()) "<safety_code>" else "••••••"
            return "rtsp://$user:$masked@${settings.cameraIp}:${settings.rtspPort}" +
                "/cam/realmonitor?channel=1&subtype=$subtype"
        }
    }

    suspend fun captureLiveClip(
        settings: CameraSettings? = null,
        filenamePrefixOverride: String? = null,
        isAutoScheduled: Boolean = false,
        aiTierUsed: String = "None",
        summary: String = "",
        suspicious: Boolean = false,
        durationOverrideSec: Int? = null,
        subtypeOverride: Int? = null
    ): CaptureOutcome {
        val activeSettings = settings ?: settingsRepository.getCameraSettingsOnce()
        val durationSec = (durationOverrideSec ?: activeSettings.clipDurationSec).coerceIn(5, 120)
        val prefix = filenamePrefixOverride
            ?: if (isAutoScheduled) activeSettings.autoFilePrefix else activeSettings.liveFilePrefix
        val ts = LocalDateTime.now().format(FILE_TS_FORMATTER)
        val filename = "${prefix}_$ts.mp4"

        return when (activeSettings.routingMode) {
            RoutingMode.RTSP_ONLY -> {
                captureFromRtsp(
                    settings = activeSettings,
                    rtspUrl = buildLiveRtspUrl(activeSettings, subtypeOverride),
                    filename = filename,
                    sourceMode = "RTSP Live",
                    durationSec = durationSec,
                    aiTierUsed = aiTierUsed,
                    summary = summary.ifBlank { "Local LAN RTSP capture (0 MB cloud quota)." },
                    suspicious = suspicious
                )
            }
            RoutingMode.CLOUD_API_ONLY -> {
                captureFromCloudHls(
                    settings = activeSettings,
                    filename = filename,
                    durationSec = durationSec,
                    aiTierUsed = aiTierUsed,
                    summary = summary.ifBlank { "Imou Cloud Open Platform HLS capture." },
                    suspicious = suspicious
                )
            }
            RoutingMode.AUTO -> {
                try {
                    captureFromRtsp(
                        settings = activeSettings,
                        rtspUrl = buildLiveRtspUrl(activeSettings, subtypeOverride),
                        filename = filename,
                        sourceMode = "RTSP Live",
                        durationSec = durationSec,
                        aiTierUsed = aiTierUsed,
                        summary = summary.ifBlank { "Auto mode: Local LAN RTSP (0 MB cloud quota)." },
                        suspicious = suspicious
                    )
                } catch (rtspError: Exception) {
                    if (rtspError is CancellationException) throw rtspError
                    if (activeSettings.appId.isBlank() || activeSettings.appSecret.isBlank() || activeSettings.deviceId.isBlank()) {
                        throw IllegalStateException(
                            "Local RTSP failed (${rtspError.localizedMessage}) and Cloud API credentials are not configured.",
                            rtspError
                        )
                    }
                    captureFromCloudHls(
                        settings = activeSettings,
                        filename = filename,
                        durationSec = durationSec,
                        aiTierUsed = aiTierUsed,
                        summary = summary.ifBlank {
                            "Auto mode fallback to Cloud HLS after RTSP error: ${rtspError.localizedMessage}"
                        },
                        suspicious = suspicious
                    )
                }
            }
        }
    }

    suspend fun captureSdPlaybackSegment(
        settings: CameraSettings,
        startTimeParam: String,
        endTimeParam: String,
        estimatedDurationSec: Int
    ): CaptureOutcome {
        validateRtspSettings(settings)
        val url = buildPlaybackRtspUrl(settings, startTimeParam, endTimeParam)
        val safeStamp = startTimeParam.replace("_", "-").let { raw ->
            if (raw.length >= 19) "${raw.substring(0, 10)}_${raw.substring(11)}" else raw
        }
        val filename = "${settings.sdFilePrefix}_$safeStamp.mp4"
        return captureFromRtsp(
            settings = settings,
            rtspUrl = url,
            filename = filename,
            sourceMode = "RTSP SD Playback",
            durationSec = estimatedDurationSec.coerceIn(5, 600),
            aiTierUsed = "None",
            summary = "SD card playback $startTimeParam to $endTimeParam",
            suspicious = false,
            applyClipping = estimatedDurationSec in 5..600
        )
    }

    suspend fun captureEvidenceClipRtsp(
        settings: CameraSettings,
        durationSec: Int,
        aiTierUsed: String,
        summary: String
    ): CaptureOutcome {
        validateRtspSettings(settings)
        val ts = LocalDateTime.now().format(FILE_TS_FORMATTER)
        val filename = "${settings.intruderFilePrefix}_$ts.mp4"
        val primaryUrl = buildLiveRtspUrl(settings, subtypeOverride = 0)
        return try {
            captureFromRtsp(
                settings = settings,
                rtspUrl = primaryUrl,
                filename = filename,
                sourceMode = "AI Guard Evidence",
                durationSec = durationSec.coerceIn(5, 30),
                aiTierUsed = aiTierUsed,
                summary = summary,
                suspicious = true
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val subUrl = buildLiveRtspUrl(settings, subtypeOverride = 1)
            captureFromRtsp(
                settings = settings,
                rtspUrl = subUrl,
                filename = filename,
                sourceMode = "AI Guard Evidence",
                durationSec = durationSec.coerceIn(5, 30),
                aiTierUsed = aiTierUsed,
                summary = summary,
                suspicious = true
            )
        }
    }

    private suspend fun captureFromRtsp(
        settings: CameraSettings,
        rtspUrl: String,
        filename: String,
        sourceMode: String,
        durationSec: Int,
        aiTierUsed: String,
        summary: String,
        suspicious: Boolean,
        applyClipping: Boolean = true
    ): CaptureOutcome {
        validateRtspSettings(settings)
        val tempFile = File(context.cacheDir, "tmp_$filename")
        if (tempFile.exists()) tempFile.delete()
        try {
            exportStreamToMp4(
                streamUrl = rtspUrl,
                isRtsp = true,
                forceRtpTcp = settings.forceRtpTcp,
                rtspTimeoutMs = settings.rtspTimeoutSec * 1000L,
                durationSec = durationSec,
                outputFile = tempFile,
                applyClipping = applyClipping
            )
            val saved = mediaStoreClipSaver.saveMp4ToDcim(tempFile, filename, settings.dcimSubfolder)
            val clipId = clipHistoryRepository.recordClip(
                ClipHistoryEntity(
                    filename = filename,
                    mediaStoreUri = saved.uriString,
                    sourceMode = sourceMode,
                    aiTierUsed = aiTierUsed,
                    sizeBytes = saved.sizeBytes,
                    durationSec = durationSec,
                    summary = summary,
                    suspicious = suspicious
                )
            )
            return maybeAutoUploadToPhotos(
                CaptureOutcome(
                    clipId = clipId,
                    filename = filename,
                    mediaStoreUri = saved.uriString,
                    sourceMode = sourceMode,
                    sizeBytes = saved.sizeBytes,
                    durationSec = durationSec
                )
            )
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private suspend fun captureFromCloudHls(
        settings: CameraSettings,
        filename: String,
        durationSec: Int,
        aiTierUsed: String,
        summary: String,
        suspicious: Boolean
    ): CaptureOutcome {
        val hlsUrl = imouOpenApiClient.getLiveHlsUrl(settings)
        val tempFile = File(context.cacheDir, "tmp_$filename")
        if (tempFile.exists()) tempFile.delete()
        try {
            exportStreamToMp4(
                streamUrl = hlsUrl,
                isRtsp = false,
                forceRtpTcp = settings.forceRtpTcp,
                rtspTimeoutMs = settings.rtspTimeoutSec * 1000L,
                durationSec = durationSec,
                outputFile = tempFile,
                applyClipping = true
            )
            val saved = mediaStoreClipSaver.saveMp4ToDcim(tempFile, filename, settings.dcimSubfolder)
            val estimatedTransferMb = (saved.sizeBytes * 1.12) / (1024.0 * 1024.0)
            settingsRepository.addCloudMbUsed(estimatedTransferMb)

            val clipId = clipHistoryRepository.recordClip(
                ClipHistoryEntity(
                    filename = filename,
                    mediaStoreUri = saved.uriString,
                    sourceMode = "Cloud HLS",
                    aiTierUsed = aiTierUsed,
                    sizeBytes = saved.sizeBytes,
                    durationSec = durationSec,
                    summary = summary,
                    suspicious = suspicious
                )
            )
            return maybeAutoUploadToPhotos(
                CaptureOutcome(
                    clipId = clipId,
                    filename = filename,
                    mediaStoreUri = saved.uriString,
                    sourceMode = "Cloud HLS",
                    sizeBytes = saved.sizeBytes,
                    durationSec = durationSec
                )
            )
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private suspend fun maybeAutoUploadToPhotos(outcome: CaptureOutcome): CaptureOutcome {
        val syncCfg = settingsRepository.getPhotosSyncConfigOnce()
        if (!syncCfg.autoUploadEnabled) return outcome
        return try {
            val result = googlePhotosClient.uploadClipById(outcome.clipId)
            outcome.copy(
                photosUploaded = true,
                localDeleted = result.localDeleteResult is LocalDeleteResult.Deleted
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Auto-upload to Google Photos skipped/failed: ${e.message}")
            outcome
        }
    }

    private fun validateRtspSettings(settings: CameraSettings) {
        if (settings.cameraIp.isBlank()) {
            throw IllegalArgumentException("Camera IP address is empty. Configure it in Settings.")
        }
        if (settings.safetyCode.isBlank()) {
            throw IllegalArgumentException("Camera Safety Code / Password is empty. Configure it in Settings.")
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun exportStreamToMp4(
        streamUrl: String,
        isRtsp: Boolean,
        forceRtpTcp: Boolean,
        rtspTimeoutMs: Long,
        durationSec: Int,
        outputFile: File,
        applyClipping: Boolean
    ) {
        val timeoutMs = (durationSec * 1000L) + 25_000L
        withTimeout(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val mediaSourceFactory: MediaSource.Factory = if (isRtsp) {
                        RtspMediaSource.Factory()
                            .setForceUseRtpTcp(forceRtpTcp)
                            .setTimeoutMs(rtspTimeoutMs)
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

                    val assetLoaderFactory = ExoPlayerAssetLoader.Factory(
                        context,
                        DefaultDecoderFactory.Builder(context).build(),
                        Clock.DEFAULT,
                        mediaSourceFactory
                    )
                    val transformer = Transformer.Builder(context)
                        .setLooper(Looper.getMainLooper())
                        .setAssetLoaderFactory(assetLoaderFactory)
                        .build()

                    val listener = object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            if (cont.isActive) cont.resumeWithException(exportException)
                        }
                    }
                    transformer.addListener(listener)

                    val mediaItemBuilder = MediaItem.Builder().setUri(Uri.parse(streamUrl))
                    if (applyClipping) {
                        mediaItemBuilder.setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(0L)
                                .setEndPositionMs(durationSec * 1000L)
                                .build()
                        )
                    }
                    val editedMediaItem = EditedMediaItem.Builder(mediaItemBuilder.build()).build()

                    cont.invokeOnCancellation {
                        runCatching { transformer.cancel() }
                    }

                    transformer.start(editedMediaItem, outputFile.absolutePath)
                }
            }
        }
    }
}
