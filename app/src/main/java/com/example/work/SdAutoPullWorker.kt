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
            val segmentMs = config.segmentMinutes.coerceIn(1, 10) * 60_000L
            val lagMs = config.delayLagMinutes.coerceIn(1, 15) * 60_000L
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
                windowStartMs = if (previousEnd in (targetEndMs - 24L * 3600_000L) until targetEndMs) {
                    previousEnd
                } else {
                    targetEndMs - segmentMs
                }
                windowEndMs = minOf(targetEndMs, windowStartMs + segmentMs)
            }

            val durationSec = ((windowEndMs - windowStartMs) / 1000L).toInt().coerceIn(5, 600)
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

        val cfg = settingsRepo.getSdAutoPullConfigOnce()
        val cameraSettings = settingsRepo.getCameraSettingsOnce()
        val nowMs = System.currentTimeMillis()

        if (!isManual && !cfg.enabled) {
            return Result.success(workDataOf(KEY_SUMMARY to "Auto SD pull disabled."))
        }

        val plan = computeSdPullWindow(cfg, nowMs, isManual)
        if (plan is SdPullWindowPlan.CaughtUp) {
            val msg = "Already caught up through ${formatClock(plan.previousEndEpochMs)}."
            settingsRepo.updateSdAutoPullConfig {
                it.copy(lastRunTimestampMs = nowMs, lastRunSummary = msg, lastRunSuccess = true)
            }
            return Result.success(workDataOf(KEY_SUMMARY to msg))
        }

        val pull = plan as SdPullWindowPlan.Pull
        val windowStartMs = pull.startEpochMs
        val windowEndMs = pull.endEpochMs
        val durationSec = pull.durationSec
        val zone = ZoneId.systemDefault()
        val startDt = LocalDateTime.ofInstant(Instant.ofEpochMilli(windowStartMs), zone)
        val endDt = LocalDateTime.ofInstant(Instant.ofEpochMilli(windowEndMs), zone)
        val startParam = startDt.format(RTSP_TIME_FMT)
        val endParam = endDt.format(RTSP_TIME_FMT)
        val rangeLabel = "${startDt.format(DISPLAY_TIME_FMT)}–${endDt.format(DISPLAY_TIME_FMT)}"

        return try {
            val outcome = captureEngine.captureSdPlaybackSegment(
                settings = cameraSettings,
                startTimeParam = startParam,
                endTimeParam = endParam,
                estimatedDurationSec = durationSec
            )
            val syncNote = if (outcome.photosUploaded) " • Synced to Photos" else ""
            val summary = "Pulled $rangeLabel (${outcome.filename})$syncNote"
            settingsRepo.updateSdAutoPullConfig {
                it.copy(
                    lastPulledEndEpochMs = maxOf(it.lastPulledEndEpochMs, windowEndMs),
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
            throw e
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Auto SD card pull failed."
            Log.e(TAG, "SdAutoPullWorker failed ($triggerType, $rangeLabel)", e)
            settingsRepo.updateSdAutoPullConfig {
                it.copy(
                    lastRunTimestampMs = System.currentTimeMillis(),
                    lastRunSummary = "Failed ($rangeLabel): $msg",
                    lastRunSuccess = false
                )
            }
            val lower = msg.lowercase()
            val nonRetryable = "401" in lower || "unauthorized" in lower || "empty" in lower
            if (!isManual && !nonRetryable && runAttemptCount < 1) {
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
