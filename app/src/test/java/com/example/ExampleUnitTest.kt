package com.example

import com.example.guard.CloudEscalationDecision
import com.example.guard.CostEngineeringEngine
import com.example.guard.GuardWindowEvaluator
import com.example.guard.ImouStreamPlan
import com.example.imou.ImouOpenApiClient
import com.example.media.ClipCaptureEngine
import com.example.model.AiCostMode
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardWindowMode
import com.example.model.QuotaAndAiState
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun imouSignature_matchesExpectedMd5Lowercase() {
        val sign = ImouOpenApiClient.computeSignature(
            time = 1700000000L,
            nonce = "abc123",
            appSecret = "mysecret"
        )
        assertEquals(32, sign.length)
        assertEquals(sign.lowercase(), sign)
        val expected = java.security.MessageDigest.getInstance("MD5")
            .digest("time:1700000000,nonce:abc123,appSecret:mysecret".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, sign)
    }

    @Test
    fun rtspUrlBuilders_formatLiveAndPlaybackCorrectly() {
        val settings = CameraSettings(
            cameraIp = "192.168.1.42",
            rtspPort = 554,
            safetyCode = "L2A3B4C5",
            streamSubtype = 0
        )
        assertEquals(
            "rtsp://admin:L2A3B4C5@192.168.1.42:554/cam/realmonitor?channel=1&subtype=0",
            ClipCaptureEngine.buildLiveRtspUrl(settings)
        )
        assertEquals(
            "rtsp://admin:L2A3B4C5@192.168.1.42:554/cam/playback?channel=1&subtype=1&starttime=2026_12_15_23_00_00&endtime=2026_12_15_23_05_00",
            ClipCaptureEngine.buildPlaybackRtspUrl(
                settings = settings,
                startTimeParam = "2026_12_15_23_00_00",
                endTimeParam = "2026_12_15_23_05_00",
                subtypeOverride = 1
            )
        )
    }

    @Test
    fun guardWindowEvaluator_handlesCrossMidnightWindow() {
        val cfg = GuardConfig(
            armed = true,
            windowMode = GuardWindowMode.DAILY_WINDOW,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 6 * 60
        )
        val zone = ZoneId.systemDefault()
        val at2330 = LocalDateTime.of(2026, 12, 15, 23, 30).atZone(zone).toInstant().toEpochMilli()
        val at0215 = LocalDateTime.of(2026, 12, 16, 2, 15).atZone(zone).toInstant().toEpochMilli()
        val at1400 = LocalDateTime.of(2026, 12, 16, 14, 0).atZone(zone).toInstant().toEpochMilli()

        assertTrue(GuardWindowEvaluator.evaluate(cfg, at2330).isActiveNow)
        assertTrue(GuardWindowEvaluator.evaluate(cfg, at0215).isActiveNow)
        assertFalse(GuardWindowEvaluator.evaluate(cfg, at1400).isActiveNow)
    }

    @Test
    fun motionGate_skipsStaticFramesUntilHeartbeatOrMotionSpike() {
        val base = ByteArray(100) { 80 }
        val nearIdentical = ByteArray(100) { 82 }
        val changed = ByteArray(100) { i -> if (i < 15) 140.toByte() else 80.toByte() }

        val staticPct = CostEngineeringEngine.computeChangedPixelPercent(base, nearIdentical)
        assertEquals(0f, staticPct, 0.01f)
        assertFalse(
            CostEngineeringEngine.shouldRunInferenceForMotion(
                motionPct = staticPct,
                thresholdPct = 2.5f,
                nowMs = 10_000L,
                lastActiveScanMs = 5_000L,
                heartbeatSec = 60
            )
        )
        assertTrue(
            CostEngineeringEngine.shouldRunInferenceForMotion(
                motionPct = staticPct,
                thresholdPct = 2.5f,
                nowMs = 70_000L,
                lastActiveScanMs = 5_000L,
                heartbeatSec = 60
            )
        )

        val changedPct = CostEngineeringEngine.computeChangedPixelPercent(base, changed)
        assertEquals(15f, changedPct, 0.01f)
        assertTrue(
            CostEngineeringEngine.shouldRunInferenceForMotion(
                motionPct = changedPct,
                thresholdPct = 2.5f,
                nowMs = 6_000L,
                lastActiveScanMs = 5_000L,
                heartbeatSec = 60
            )
        )
    }

    @Test
    fun cloudEscalationPolicy_skipsCloudWhenMlKitClearOrBudgetReached() {
        val cfg = GuardConfig(
            aiCostMode = AiCostMode.ML_KIT_GATE_CLOUD_VERIFY,
            maxCloudCallsPerDay = 100,
            minCloudVerifyIntervalSec = 15
        )
        val okQuota = QuotaAndAiState(aiCallsToday = 10, lastCloudVerifyEpochMs = 0L)

        // ML Kit clear & low motion -> skip Cloud API ($0)
        val clearDecision = CostEngineeringEngine.evaluateCloudEscalation(
            guardConfig = cfg,
            quotaState = okQuota,
            mlKitCandidateDetected = false,
            motionPct = 3.0f,
            nowMs = 50_000L
        )
        assertTrue(clearDecision is CloudEscalationDecision.SkipCloudUseLocal)

        // ML Kit candidate -> escalate to Cloud verification
        val escalateDecision = CostEngineeringEngine.evaluateCloudEscalation(
            guardConfig = cfg,
            quotaState = okQuota,
            mlKitCandidateDetected = true,
            motionPct = 3.0f,
            nowMs = 50_000L
        )
        assertTrue(escalateDecision is CloudEscalationDecision.CallCloudGemini)

        // Within min interval cooldown -> debounce Cloud API even on candidate
        val debouncedDecision = CostEngineeringEngine.evaluateCloudEscalation(
            guardConfig = cfg,
            quotaState = okQuota.copy(lastCloudVerifyEpochMs = 45_000L),
            mlKitCandidateDetected = true,
            motionPct = 3.0f,
            nowMs = 50_000L
        )
        assertTrue(debouncedDecision is CloudEscalationDecision.SkipCloudUseLocal)

        // Daily cap exhausted -> skip Cloud API cleanly
        val cappedDecision = CostEngineeringEngine.evaluateCloudEscalation(
            guardConfig = cfg,
            quotaState = okQuota.copy(aiCallsToday = 100),
            mlKitCandidateDetected = true,
            motionPct = 30.0f,
            nowMs = 100_000L
        )
        assertTrue(cappedDecision is CloudEscalationDecision.SkipCloudUseLocal)
    }

    @Test
    fun imouStreamPlan_autoDowngradesHdToSdAndBlocksAtHardCap() {
        val settings = CameraSettings(
            cloudStreamId = 0, // HD preferred
            cloudMonthlyLimitMb = 1000.0,
            autoDowngradeSdAtPct = 80,
            enforceCloudQuotaCap = true
        )

        val underThreshold = CostEngineeringEngine.resolveImouCloudStreamPlan(
            settings = settings,
            quotaState = QuotaAndAiState(cloudMbUsed = 500.0)
        )
        assertEquals(ImouStreamPlan.Allowed(effectiveStreamId = 0, downgradedToSd = false, usagePct = 50.0), underThreshold)

        val aboveThreshold = CostEngineeringEngine.resolveImouCloudStreamPlan(
            settings = settings,
            quotaState = QuotaAndAiState(cloudMbUsed = 850.0)
        )
        assertEquals(ImouStreamPlan.Allowed(effectiveStreamId = 1, downgradedToSd = true, usagePct = 85.0), aboveThreshold)

        val blocked = CostEngineeringEngine.resolveImouCloudStreamPlan(
            settings = settings,
            quotaState = QuotaAndAiState(cloudMbUsed = 1005.0)
        )
        assertTrue(blocked is ImouStreamPlan.BlockedByQuota)
    }
}
