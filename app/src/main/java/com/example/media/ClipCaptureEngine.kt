package com.example.media

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

        private fun encodeRtspComponent(raw: String): String =
            URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

        fun buildLiveRtspUrl(settings: CameraSettings, subtypeOverride: Int? = null): String {
            val encodedUser = encodeRtspComponent(settings.rtspUsername.ifBlank { "admin" })
            val encodedPass = encodeRtspComponent(settings.safetyCode)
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
            val encodedUser = encodeRtspComponent(settings.rtspUsername.ifBlank { "admin" })
            val encodedPass = encodeRtspComponent(settings.safetyCode)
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
        val safeStamp = startTimeParam.replace("_", "-").let { raw ->
            if (raw.length >= 19) "${raw.substring(0, 10)}_${raw.substring(11)}" else raw
        }
        val filename = "${settings.sdFilePrefix}_$safeStamp.mp4"
        // Imou/Dahua cameras record the main stream (subtype=0) to SD card and often omit `a=fmtp`
        // in `/cam/playback` SDP; route through the local SDP-sanitizing proxy (borrowing real fmtp
        // from `/cam/realmonitor` if needed), falling back to subtype=1 if subtype=0 fails.
        val mainPlaybackPath = "/cam/playback?channel=1&subtype=0&starttime=$startTimeParam&endtime=$endTimeParam"
        val mainLivePath = "/cam/realmonitor?channel=1&subtype=0"
        return try {
            captureFromRtsp(
                settings = settings,
                rtspUrl = buildPlaybackRtspUrl(settings, startTimeParam, endTimeParam, subtypeOverride = 0),
                filename = filename,
                sourceMode = "RTSP SD Playback",
                durationSec = estimatedDurationSec.coerceIn(5, 600),
                aiTierUsed = "None",
                summary = "SD card playback $startTimeParam to $endTimeParam",
                suspicious = false,
                preferHd = true,
                proxyPathAndQuery = mainPlaybackPath,
                fallbackFmtpPathAndQuery = mainLivePath
            )
        } catch (e: CancellationException) {
            throw e
        } catch (firstError: Exception) {
            val lower = firstError.message.orEmpty().lowercase()
            if ("401" in lower || "unauthorized" in lower || "timeout" in lower || "refused" in lower) {
                throw firstError
            }
            val subPlaybackPath = "/cam/playback?channel=1&subtype=1&starttime=$startTimeParam&endtime=$endTimeParam"
            val subLivePath = "/cam/realmonitor?channel=1&subtype=1"
            captureFromRtsp(
                settings = settings,
                rtspUrl = buildPlaybackRtspUrl(settings, startTimeParam, endTimeParam, subtypeOverride = 1),
                filename = filename,
                sourceMode = "RTSP SD Playback",
                durationSec = estimatedDurationSec.coerceIn(5, 600),
                aiTierUsed = "None",
                summary = "SD card playback (SD sub) $startTimeParam to $endTimeParam",
                suspicious = false,
                preferHd = false,
                proxyPathAndQuery = subPlaybackPath,
                fallbackFmtpPathAndQuery = subLivePath
            )
        }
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
        preferHd: Boolean = (settings.streamSubtype == 0),
        proxyPathAndQuery: String? = null,
        fallbackFmtpPathAndQuery: String? = null
    ): CaptureOutcome {
        validateRtspSettings(settings)
        val tempFile = File(context.cacheDir, "tmp_$filename")
        if (tempFile.exists()) tempFile.delete()
        try {
            if (proxyPathAndQuery != null) {
                recordViaSanitizingProxy(
                    settings = settings,
                    pathAndQuery = proxyPathAndQuery,
                    fallbackFmtpPathAndQuery = fallbackFmtpPathAndQuery,
                    durationSec = durationSec,
                    outputFile = tempFile,
                    preferHd = preferHd
                )
            } else {
                try {
                    exportStreamToMp4(
                        streamUrl = rtspUrl,
                        isRtsp = true,
                        forceRtpTcp = settings.forceRtpTcp,
                        rtspTimeoutMs = settings.rtspTimeoutSec * 1000L,
                        durationSec = durationSec,
                        outputFile = tempFile,
                        preferHd = preferHd
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (directError: Exception) {
                    if (!directError.message.orEmpty().contains("fmtp", ignoreCase = true)) {
                        throw directError
                    }
                    Log.w(TAG, "Direct RTSP failed with fmtp error; retrying via SDP sanitizing proxy")
                    val subtype = if (preferHd) 0 else 1
                    recordViaSanitizingProxy(
                        settings = settings,
                        pathAndQuery = "/cam/realmonitor?channel=1&subtype=$subtype",
                        fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=${if (subtype == 0) 1 else 0}",
                        durationSec = durationSec,
                        outputFile = tempFile,
                        preferHd = preferHd
                    )
                }
            }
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

    /**
     * Pulls one SD playback chunk into [outputChunkFile] via the SDP-sanitizing proxy, reporting
     * real-time RTSP stage, network bytes received, elapsed seconds, and MP4 bytes written.
     * Supports graceful pause via [stopGracefullySignal] so the chunk remains a valid MP4.
     */
    suspend fun captureSdPlaybackChunkToFile(
        settings: CameraSettings,
        startTimeParam: String,
        endTimeParam: String,
        chunkDurationSec: Int,
        outputChunkFile: File,
        preferHd: Boolean,
        stopGracefullySignal: java.util.concurrent.atomic.AtomicBoolean,
        activeResourceRef: java.util.concurrent.atomic.AtomicReference<java.io.Closeable?>? = null,
        onProgress: (stage: String, elapsedSec: Int, chunkBytes: Long, networkBytes: Long) -> Unit,
        onPartialChunkSaved: ((RecordingResult) -> Unit)? = null,
        onSubtypeFallback: ((newPreferHd: Boolean) -> Unit)? = null
    ): RecordingResult {
        validateRtspSettings(settings)
        val clampedSec = chunkDurationSec.coerceIn(5, 600)
        val latestNetworkBytes = java.util.concurrent.atomic.AtomicLong(0L)
        val latestElapsedSec = java.util.concurrent.atomic.AtomicInteger(0)
        val latestChunkBytes = java.util.concurrent.atomic.AtomicLong(0L)
        val partialSaved = java.util.concurrent.atomic.AtomicBoolean(false)
        val wrappedPartial: ((RecordingResult) -> Unit)? = onPartialChunkSaved?.let { cb ->
            { res ->
                partialSaved.set(true)
                cb(res)
            }
        }

        suspend fun runWithSubtype(subtype: Int, useHd: Boolean): RecordingResult {
            val playbackPath = "/cam/playback?channel=1&subtype=$subtype&starttime=$startTimeParam&endtime=$endTimeParam"
            val livePath = "/cam/realmonitor?channel=1&subtype=$subtype"
            return LiveStreamMp4Recorder.recordToMp4WithSession(
                context = context,
                isRtsp = true,
                forceRtpTcp = true,
                rtspTimeoutMs = settings.rtspTimeoutSec.coerceIn(5, 30) * 1000L,
                durationSec = clampedSec,
                preferHd = useHd,
                outputFile = outputChunkFile,
                stopGracefullySignal = stopGracefullySignal,
                activeResourceRef = activeResourceRef,
                onProgress = { stage, elapsedSec, bytesWritten ->
                    latestElapsedSec.set(elapsedSec)
                    latestChunkBytes.set(bytesWritten)
                    onProgress(stage, elapsedSec, bytesWritten, latestNetworkBytes.get())
                },
                onPartialChunkSaved = wrappedPartial,
                sessionFactory = { attemptHd ->
                    val proxy = withContext(Dispatchers.IO) {
                        RtspSdpSanitizingProxy(
                            host = settings.cameraIp.trim(),
                            port = settings.rtspPort,
                            username = settings.rtspUsername.ifBlank { "admin" },
                            password = settings.safetyCode,
                            pathAndQuery = playbackPath,
                            fallbackFmtpPathAndQuery = livePath,
                            connectTimeoutMs = settings.rtspTimeoutSec.coerceIn(5, 30) * 1000,
                            stripNonVideo = true,
                            onTelemetry = { stage, netBytes ->
                                latestNetworkBytes.set(netBytes)
                                onProgress(stage, latestElapsedSec.get(), latestChunkBytes.get(), netBytes)
                            }
                        ).also { it.start() }
                    }
                    proxy.localRtspUrl to proxy
                }
            )
        }

        val initialSubtype = if (preferHd) 0 else 1
        return try {
            runWithSubtype(subtype = initialSubtype, useHd = preferHd)
        } catch (e: CancellationException) {
            throw e
        } catch (firstError: Exception) {
            if (stopGracefullySignal.get() || initialSubtype == 1 || partialSaved.get()) throw firstError
            val lower = firstError.message.orEmpty().lowercase()
            if ("401" in lower || "unauthorized" in lower || "refused" in lower) {
                throw firstError
            }
            onProgress("Main stream failed; retrying SD sub-stream...", 0, 0L, latestNetworkBytes.get())
            if (outputChunkFile.exists()) outputChunkFile.delete()
            onSubtypeFallback?.invoke(false)
            runWithSubtype(subtype = 1, useHd = false)
        }
    }

    /**
     * Merges finalized SD chunk files (1 or more) losslessly, saves to DCIM MediaStore, logs
     * history, and optionally uploads to Google Photos.
     */
    suspend fun finalizeSdDownloadChunks(
        settings: CameraSettings,
        chunkFiles: List<File>,
        outputFilename: String,
        totalDurationSec: Int,
        startLabel: String,
        endLabel: String,
        dcimSubfolder: String
    ): CaptureOutcome {
        val mergedTemp = File(context.cacheDir, "merged_$outputFilename")
        if (mergedTemp.exists()) mergedTemp.delete()
        return try {
            withContext(Dispatchers.IO) {
                Mp4ChunkMerger.mergeChunks(chunkFiles, mergedTemp)
            }
            val saved = mediaStoreClipSaver.saveMp4ToDcim(mergedTemp, outputFilename, dcimSubfolder)
            val clipId = clipHistoryRepository.recordClip(
                ClipHistoryEntity(
                    filename = outputFilename,
                    mediaStoreUri = saved.uriString,
                    sourceMode = "RTSP SD Playback",
                    aiTierUsed = "None",
                    sizeBytes = saved.sizeBytes,
                    durationSec = totalDurationSec,
                    summary = "SD card playback $startLabel to $endLabel (${chunkFiles.size} part${if (chunkFiles.size == 1) "" else "s"})",
                    suspicious = false
                )
            )
            maybeAutoUploadToPhotos(
                CaptureOutcome(
                    clipId = clipId,
                    filename = outputFilename,
                    mediaStoreUri = saved.uriString,
                    sourceMode = "RTSP SD Playback",
                    sizeBytes = saved.sizeBytes,
                    durationSec = totalDurationSec
                )
            )
        } finally {
            if (mergedTemp.exists()) mergedTemp.delete()
        }
    }

    private suspend fun recordViaSanitizingProxy(
        settings: CameraSettings,
        pathAndQuery: String,
        fallbackFmtpPathAndQuery: String?,
        durationSec: Int,
        outputFile: File,
        preferHd: Boolean
    ) {
        LiveStreamMp4Recorder.recordToMp4WithSession(
            context = context,
            isRtsp = true,
            // Always force RTP over TCP through the loopback proxy socket
            forceRtpTcp = true,
            rtspTimeoutMs = settings.rtspTimeoutSec.coerceIn(5, 30) * 1000L,
            durationSec = durationSec,
            preferHd = preferHd,
            outputFile = outputFile,
            sessionFactory = {
                val proxy = withContext(Dispatchers.IO) {
                    RtspSdpSanitizingProxy(
                        host = settings.cameraIp.trim(),
                        port = settings.rtspPort,
                        username = settings.rtspUsername.ifBlank { "admin" },
                        password = settings.safetyCode,
                        pathAndQuery = pathAndQuery,
                        fallbackFmtpPathAndQuery = fallbackFmtpPathAndQuery,
                        connectTimeoutMs = settings.rtspTimeoutSec.coerceIn(5, 30) * 1000,
                        stripNonVideo = true
                    ).also { it.start() }
                }
                proxy.localRtspUrl to proxy
            }
        )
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
                preferHd = (settings.cloudStreamId == 0)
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
        preferHd: Boolean
    ) {
        LiveStreamMp4Recorder.recordToMp4(
            context = context,
            streamUrl = streamUrl,
            isRtsp = isRtsp,
            forceRtpTcp = forceRtpTcp,
            rtspTimeoutMs = rtspTimeoutMs,
            durationSec = durationSec,
            preferHd = preferHd,
            outputFile = outputFile
        )
    }
}
