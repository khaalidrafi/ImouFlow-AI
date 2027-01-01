package com.example.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.ImouClipSyncApp
import com.example.model.SdAutoPullConfig
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

sealed interface SdPullWindowPlan {
    data class CaughtUp(val previousEndEpochMs: Long) : SdPullWindowPlan
    data class Pull(val startEpochMs: Long, val endEpochMs: Long, val durationSec: Int) : SdPullWindowPlan
}

/**
 * Periodically (or manually) pulls the newest recorded SD card window over local LAN RTSP
 * with 0 MB Imou Cloud quota, tracking a watermark so ranges are not duplicated.
 */
class SdAutoPullWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val KEY_TRIGGER_TYPE = "sd_trigger_type"
        const val KEY_FILENAME = "sd_filename"
        const val KEY_SUMMARY = "sd_summary"
        const val KEY_PHOTOS_UPLOADED = "sd_photos_uploaded"
        const val KEY_ERROR_MSG = "sd_error_msg"
        private const val TAG = "SdAutoPullWorker"
        const val MIN_GAP_MS = 15_000L
        private val RTSP_TIME_FMT = DateTimeFormatter.ofPattern("yyyy_MM_dd_HH_mm_ss", Locale.US)
        private val DISPLAY_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

        fun computeSdPullWindow(
            config: SdAutoPullConfig,
            nowMs: Long,
            isManual: Boolean
        ): SdPullWindowPlan {
            val segmentMs = config.segmentMinutes.coerceAtLeast(1).toLong() * 60_000L
            val lagMs = config.delayLagMinutes.coerceIn(1, 15).toLong() * 60_000L
            val targetEndMs = nowMs - lagMs

            val windowStartMs: Long
            val windowEndMs: Long
            if (isManual) {
                windowEndMs = targetEndMs
                windowStartMs = targetEndMs - segmentMs
            } else {
                val previousEnd = config.lastPulledEndEpochMs
                if (previousEnd in 1 until targetEndMs && (targetEndMs - previousEnd) < MIN_GAP_MS) {
                    return SdPullWindowPlan.CaughtUp(previousEnd)
                }
                if (previousEnd >= targetEndMs) {
                    return SdPullWindowPlan.CaughtUp(previousEnd)
                }
                val lookbackMs = maxOf(24L * 3600_000L, segmentMs * 2L)
                windowStartMs = if (previousEnd in (targetEndMs - lookbackMs) until targetEndMs) {
                    previousEnd
                } else {
                    targetEndMs - segmentMs
                }
                windowEndMs = minOf(targetEndMs, windowStartMs + segmentMs)
            }

            val durationSec = ((windowEndMs - windowStartMs) / 1000L).toInt().coerceAtLeast(5)
            return SdPullWindowPlan.Pull(windowStartMs, windowEndMs, durationSec)
        }
    }

    override suspend fun doWork(): Result {
        val app = applicationContext as? ImouClipSyncApp
            ?: return Result.failure(workDataOf(KEY_ERROR_MSG to "Application context unavailable."))
        val triggerType = inputData.getString(KEY_TRIGGER_TYPE) ?: "periodic"
        val isManual = triggerType == "manual"
        val settingsRepo = app.container.settingsRepository
        val captureEngine = app.container.clipCaptureEngine
        val store = app.container.sdDownloadStore

        val cfg = settingsRepo.getSdAutoPullConfigOnce()
        val cameraSettings = settingsRepo.getCameraSettingsOnce()
        val nowMs = System.currentTimeMillis()

        if (!isManual && !cfg.enabled) {
            return Result.success(workDataOf(KEY_SUMMARY to "Auto SD pull disabled."))
        }

        // Resume any existing incomplete auto-pull job instead of losing chunks
        val existing = store.load()
        val activeResumable = if (existing != null &&
            existing.isAutoPull &&
            existing.status != com.example.model.SdDownloadStatus.COMPLETED &&
            existing.status != com.example.model.SdDownloadStatus.IDLE &&
            existing.completedDurationSec > 0
        ) {
            existing
        } else {
            val plan = computeSdPullWindow(cfg, nowMs, isManual)
            if (plan is SdPullWindowPlan.CaughtUp) {
                val msg = "Already caught up through ${formatClock(plan.previousEndEpochMs)}."
                settingsRepo.updateSdAutoPullConfig {
                    it.copy(lastRunTimestampMs = nowMs, lastRunSummary = msg, lastRunSuccess = true)
                }
                return Result.success(workDataOf(KEY_SUMMARY to msg))
            }
            val pull = plan as SdPullWindowPlan.Pull
            store.clearAll()
            com.example.model.SdDownloadPlanner.createJob(
                startEpochMs = pull.startEpochMs,
                endEpochMs = pull.endEpochMs,
                dcimSubfolder = cameraSettings.dcimSubfolder,
                sdFilePrefix = cameraSettings.sdFilePrefix,
                preferHd = (cameraSettings.streamSubtype == 0),
                isAutoPull = true
            ).also { store.save(it) }
        }

        val zone = ZoneId.systemDefault()
        val startDt = LocalDateTime.ofInstant(Instant.ofEpochMilli(activeResumable.startEpochMs), zone)
        val endDt = LocalDateTime.ofInstant(Instant.ofEpochMilli(activeResumable.endEpochMs), zone)
        val rangeLabel = "${startDt.format(DISPLAY_TIME_FMT)}–${endDt.format(DISPLAY_TIME_FMT)}"

        var job = activeResumable.copy(status = com.example.model.SdDownloadStatus.DOWNLOADING)
        store.save(job)
        val stopSignal = java.util.concurrent.atomic.AtomicBoolean(false)
        val resourceRef = java.util.concurrent.atomic.AtomicReference<java.io.Closeable?>(null)

        return try {
            while (true) {
                val chunk = com.example.model.SdDownloadPlanner.computeNextChunk(job, zoneId = zone) ?: break
                val jobDir = store.getJobDir(job.jobId)
                val chunkFile = java.io.File(jobDir, String.format(Locale.US, "chunk_%03d.mp4", chunk.index))
                val res = captureEngine.captureSdPlaybackChunkToFile(
                    settings = cameraSettings,
                    startTimeParam = chunk.startTimeParam,
                    endTimeParam = chunk.endTimeParam,
                    chunkDurationSec = chunk.durationSec,
                    outputChunkFile = chunkFile,
                    preferHd = job.preferHd,
                    stopGracefullySignal = stopSignal,
                    activeResourceRef = resourceRef,
                    onProgress = { _, _, _, _ -> },
                    onPartialChunkSaved = { partial ->
                        job = com.example.model.SdDownloadPlanner.appendCompletedChunk(job, chunkFile.absolutePath, partial.sizeBytes, partial.elapsedSec)
                    },
                    onSubtypeFallback = { newPreferHd -> job = job.copy(preferHd = newPreferHd) }
                )
                if (res.framesWritten > 0 && res.elapsedSec >= 1 && chunkFile.exists() && chunkFile.length() > 0L) {
                    job = com.example.model.SdDownloadPlanner.appendCompletedChunk(job, chunkFile.absolutePath, res.sizeBytes, res.elapsedSec)
                    store.save(job)
                }
            }

            val outputFilename = com.example.model.SdDownloadPlanner.buildOutputFilename(job.sdFilePrefix, job.startEpochMs, zone)
            val outcome = captureEngine.finalizeSdDownloadChunks(
                settings = cameraSettings,
                chunkFiles = job.completedChunkPaths.map { java.io.File(it) },
                outputFilename = outputFilename,
                totalDurationSec = job.totalDurationSec,
                startLabel = com.example.model.SdDownloadPlanner.formatRtspTimeParam(job.startEpochMs, zone),
                endLabel = com.example.model.SdDownloadPlanner.formatRtspTimeParam(job.endEpochMs, zone),
                dcimSubfolder = job.dcimSubfolder
            )
            store.clearJobFiles(job)
            store.save(
                job.copy(
                    completedDurationSec = job.totalDurationSec,
                    completedBytes = outcome.sizeBytes,
                    completedChunkPaths = emptyList(),
                    chunkDurationsSec = emptyList(),
                    status = com.example.model.SdDownloadStatus.COMPLETED,
                    stageMessage = "Download complete."
                )
            )
            val syncNote = if (outcome.photosUploaded) " • Synced to Photos" else ""
            val summary = "Pulled $rangeLabel (${outcome.filename})$syncNote"
            settingsRepo.updateSdAutoPullConfig {
                it.copy(
                    lastPulledEndEpochMs = maxOf(it.lastPulledEndEpochMs, job.endEpochMs),
                    lastRunTimestampMs = System.currentTimeMillis(),
                    lastRunSummary = summary,
                    lastRunSuccess = true
                )
            }
            Result.success(
                workDataOf(
                    KEY_FILENAME to outcome.filename,
                    KEY_SUMMARY to summary,
                    KEY_PHOTOS_UPLOADED to outcome.photosUploaded
                )
            )
        } catch (e: CancellationException) {
            stopSignal.set(true)
            runCatching { resourceRef.get()?.close() }
            store.save(
                job.copy(
                    status = com.example.model.SdDownloadStatus.PAUSED,
                    stageMessage = if (job.completedDurationSec > 0) {
                        "Paused at ${com.example.model.SdDownloadPlanner.formatDuration(job.completedDurationSec)} — will resume."
                    } else {
                        "Paused before video started."
                    },
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
            throw e
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Auto SD card pull failed."
            Log.e(TAG, "SdAutoPullWorker failed ($triggerType, $rangeLabel)", e)
            store.save(
                job.copy(
                    status = com.example.model.SdDownloadStatus.ERROR,
                    stageMessage = if (job.completedDurationSec > 0) {
                        "Interrupted at ${com.example.model.SdDownloadPlanner.formatDuration(job.completedDurationSec)} — progress saved."
                    } else {
                        "Download interrupted before video started."
                    },
                    errorMessage = msg,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
            settingsRepo.updateSdAutoPullConfig {
                it.copy(
                    lastRunTimestampMs = System.currentTimeMillis(),
                    lastRunSummary = "Failed ($rangeLabel): $msg",
                    lastRunSuccess = false
                )
            }
            val lower = msg.lowercase()
            val nonRetryable = "401" in lower || "unauthorized" in lower || "empty" in lower
            if (!isManual && !nonRetryable && runAttemptCount < 2) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR_MSG to msg))
            }
        }
    }

    private fun formatClock(epochMs: Long): String {
        val dt = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault())
        return dt.format(DISPLAY_TIME_FMT)
    }
}
