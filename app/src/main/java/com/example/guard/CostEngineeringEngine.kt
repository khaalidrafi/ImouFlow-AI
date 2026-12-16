package com.example.guard

import android.graphics.Bitmap
import android.graphics.Color
import com.example.model.AiCostMode
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.QuotaAndAiState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

sealed interface CloudEscalationDecision {
    data class CallCloudGemini(val reason: String) : CloudEscalationDecision
    data class SkipCloudUseLocal(val reason: String, val countedAsSaved: Boolean) : CloudEscalationDecision
}

sealed interface ImouStreamPlan {
    data class Allowed(
        val effectiveStreamId: Int,
        val downgradedToSd: Boolean,
        val usagePct: Double
    ) : ImouStreamPlan

    data class BlockedByQuota(val reason: String) : ImouStreamPlan
}

object CostEngineeringEngine {
    const val MOTION_GRID_W = 64
    const val MOTION_GRID_H = 36

    /**
     * Downsamples an input bitmap into a compact 64x36 grayscale luma array for O(1) memory,
     * sub-millisecond frame difference detection before invoking ML Kit or Cloud APIs.
     */
    fun extractLumaSample(bitmap: Bitmap): ByteArray {
        val scaled = if (bitmap.width == MOTION_GRID_W && bitmap.height == MOTION_GRID_H) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, MOTION_GRID_W, MOTION_GRID_H, false)
        }
        val total = MOTION_GRID_W * MOTION_GRID_H
        val pixels = IntArray(total)
        scaled.getPixels(pixels, 0, MOTION_GRID_W, 0, 0, MOTION_GRID_W, MOTION_GRID_H)
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        val luma = ByteArray(total)
        for (i in 0 until total) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val y = ((r * 77 + g * 150 + b * 29) shr 8).coerceIn(0, 255)
            luma[i] = y.toByte()
        }
        return luma
    }

    /**
     * Computes percentage (0f..100f) of grid cells whose luminance changed by >= [lumaDeltaThreshold].
     */
    fun computeChangedPixelPercent(
        previousLuma: ByteArray?,
        currentLuma: ByteArray,
        lumaDeltaThreshold: Int = 18
    ): Float {
        if (previousLuma == null || previousLuma.size != currentLuma.size || currentLuma.isEmpty()) {
            return 100f
        }
        var changed = 0
        for (i in currentLuma.indices) {
            val prev = previousLuma[i].toInt() and 0xFF
            val curr = currentLuma[i].toInt() and 0xFF
            if (abs(curr - prev) >= lumaDeltaThreshold) {
                changed++
            }
        }
        return (changed * 100f) / currentLuma.size.toFloat()
    }

    fun shouldRunInferenceForMotion(
        motionPct: Float,
        thresholdPct: Float,
        nowMs: Long,
        lastActiveScanMs: Long,
        heartbeatSec: Int
    ): Boolean {
        if (motionPct >= thresholdPct) return true
        if (heartbeatSec > 0 && lastActiveScanMs > 0L) {
            return (nowMs - lastActiveScanMs) >= heartbeatSec * 1000L
        }
        return lastActiveScanMs == 0L
    }

    fun evaluateCloudEscalation(
        guardConfig: GuardConfig,
        quotaState: QuotaAndAiState,
        mlKitCandidateDetected: Boolean,
        motionPct: Float,
        nowMs: Long
    ): CloudEscalationDecision {
        if (guardConfig.aiCostMode == AiCostMode.ON_DEVICE_ONLY) {
            return CloudEscalationDecision.SkipCloudUseLocal(
                reason = "Zero Cloud Cost mode active (ML Kit only).",
                countedAsSaved = true
            )
        }

        if (quotaState.aiCallsToday >= guardConfig.maxCloudCallsPerDay) {
            return CloudEscalationDecision.SkipCloudUseLocal(
                reason = "Daily Cloud AI budget reached (${quotaState.aiCallsToday}/${guardConfig.maxCloudCallsPerDay}); using ML Kit.",
                countedAsSaved = true
            )
        }

        if (nowMs < quotaState.tier1CooldownUntilMs) {
            val remMin = max(1L, (quotaState.tier1CooldownUntilMs - nowMs) / 60_000L)
            return CloudEscalationDecision.SkipCloudUseLocal(
                reason = "Cloud API rate-limit cooldown (${remMin}m left); using ML Kit.",
                countedAsSaved = true
            )
        }

        val minIntervalMs = guardConfig.minCloudVerifyIntervalSec.coerceAtLeast(0) * 1000L
        if (minIntervalMs > 0L && quotaState.lastCloudVerifyEpochMs > 0L &&
            (nowMs - quotaState.lastCloudVerifyEpochMs) < minIntervalMs
        ) {
            val waitSec = max(1L, (minIntervalMs - (nowMs - quotaState.lastCloudVerifyEpochMs)) / 1000L)
            return CloudEscalationDecision.SkipCloudUseLocal(
                reason = "Cloud verification debounced (${waitSec}s cooldown); ML Kit active.",
                countedAsSaved = true
            )
        }

        if (guardConfig.aiCostMode == AiCostMode.CLOUD_ALWAYS) {
            return CloudEscalationDecision.CallCloudGemini("Cloud Always mode on active frame")
        }

        // ML_KIT_GATE_CLOUD_VERIFY: escalate only if ML Kit flags a possible human OR massive scene change
        val largeMotionSpikeThreshold = (guardConfig.motionThresholdPct * 3.0f).coerceAtLeast(8.0f)
        return when {
            mlKitCandidateDetected -> {
                CloudEscalationDecision.CallCloudGemini("ML Kit flagged person candidate — Cloud Gemini verifying")
            }
            motionPct >= largeMotionSpikeThreshold -> {
                CloudEscalationDecision.CallCloudGemini(
                    "Large motion spike (${"%.1f".format(motionPct)}%) — Cloud Gemini checking occluded intrusion"
                )
            }
            else -> {
                CloudEscalationDecision.SkipCloudUseLocal(
                    reason = "ML Kit cleared frame locally (0 Cloud tokens used).",
                    countedAsSaved = true
                )
            }
        }
    }

    fun downsampleForCloud(bitmap: Bitmap, maxDimPx: Int): Bitmap {
        val targetMax = maxDimPx.coerceIn(256, 1280)
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= targetMax) return bitmap
        val scale = targetMax.toFloat() / longest.toFloat()
        val newW = (w * scale).roundToInt().coerceAtLeast(1)
        val newH = (h * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    fun resolveImouCloudStreamPlan(
        settings: CameraSettings,
        quotaState: QuotaAndAiState
    ): ImouStreamPlan {
        val limit = settings.cloudMonthlyLimitMb.coerceAtLeast(1.0)
        val used = quotaState.cloudMbUsed.coerceAtLeast(0.0)
        val usagePct = (used / limit) * 100.0

        if (settings.enforceCloudQuotaCap && used >= limit) {
            return ImouStreamPlan.BlockedByQuota(
                "Imou Cloud monthly quota exhausted (${"%.1f".format(used)}/${"%.0f".format(limit)} MB). Switch to RTSP or raise cap in Settings."
            )
        }

        val shouldDowngradeToSd = settings.cloudStreamId == 0 && usagePct >= settings.autoDowngradeSdAtPct
        val effectiveStreamId = if (shouldDowngradeToSd) 1 else settings.cloudStreamId
        return ImouStreamPlan.Allowed(
            effectiveStreamId = effectiveStreamId,
            downgradedToSd = shouldDowngradeToSd,
            usagePct = usagePct
        )
    }
}
