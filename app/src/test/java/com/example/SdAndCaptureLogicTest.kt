package com.example

import com.example.guard.GuardWindowEvaluator
import com.example.media.ClipCaptureEngine
import com.example.media.LiveStreamMp4Recorder
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardWindowMode
import com.example.model.SdAutoPullConfig
import com.example.work.SdAutoPullWorker
import com.example.work.SdPullWindowPlan
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Broad unit tests covering Auto SD Pull watermark planning, RFC 3986 RTSP URL encoding,
 * error formatting diagnostics, and Guard scheduling windows.
 */
class SdAndCaptureLogicTest {

    @Test
    fun rtspUrlEncoding_encodesSpacesAsPercent20_andMasksPassword() {
        val settings = CameraSettings(
            cameraIp = "192.168.1.99",
            rtspPort = 554,
            rtspUsername = "admin user",
            safetyCode = "A+B C@D/E",
            streamSubtype = 0
        )
        val live = ClipCaptureEngine.buildLiveRtspUrl(settings)
        assertTrue("Spaces must be %20, not +: $live", live.contains("admin%20user:A%2BB%20C%40D%2FE@192.168.1.99:554"))
        assertFalse("Must not contain raw + for space", live.contains("admin+user"))

        val masked = ClipCaptureEngine.buildMaskedRtspUrl(settings)
        assertFalse("Masked URL must never leak safety code", masked.contains("A+B"))
        assertTrue(masked.contains("••••••"))
    }

    @Test
    fun sdAutoPullWindow_handlesManualFirstRunResumeCaughtUpAndLongOutage() {
        val now = 1_700_000_000_000L
        val lagMin = 2
        val segMin = 5
        val targetEnd = now - lagMin * 60_000L

        val base = SdAutoPullConfig(enabled = true, segmentMinutes = segMin, delayLagMinutes = lagMin)

        // Manual run pulls exact last 5m ending at targetEnd
        val manual = SdAutoPullWorker.computeSdPullWindow(base, now, isManual = true) as SdPullWindowPlan.Pull
        assertEquals(targetEnd - segMin * 60_000L, manual.startEpochMs)
        assertEquals(targetEnd, manual.endEpochMs)
        assertEquals(300, manual.durationSec)

        // First periodic run pulls last 5m ending at targetEnd
        val firstRun = SdAutoPullWorker.computeSdPullWindow(base, now, isManual = false) as SdPullWindowPlan.Pull
        assertEquals(targetEnd - segMin * 60_000L, firstRun.startEpochMs)
        assertEquals(targetEnd, firstRun.endEpochMs)

        // Resume after 20m gap clamps cleanly to 5m segment starting exactly at watermark (zero gap/dup)
        val resumed = SdAutoPullWorker.computeSdPullWindow(
            base.copy(lastPulledEndEpochMs = targetEnd - 20 * 60_000L),
            now,
            isManual = false
        ) as SdPullWindowPlan.Pull
        assertEquals(targetEnd - 20 * 60_000L, resumed.startEpochMs)
        assertEquals(targetEnd - 15 * 60_000L, resumed.endEpochMs)
        assertEquals(300, resumed.durationSec)

        // Caught up (< 15s gap) skips cleanly
        val caughtUp = SdAutoPullWorker.computeSdPullWindow(
            base.copy(lastPulledEndEpochMs = targetEnd - 5_000L),
            now,
            isManual = false
        )
        assertTrue(caughtUp is SdPullWindowPlan.CaughtUp)

        // Future watermark skips cleanly
        val futureWatermark = SdAutoPullWorker.computeSdPullWindow(
            base.copy(lastPulledEndEpochMs = targetEnd + 60_000L),
            now,
            isManual = false
        )
        assertTrue(futureWatermark is SdPullWindowPlan.CaughtUp)

        // Long outage (> 24h) resets cleanly to latest segment instead of stalling
        val afterLongOutage = SdAutoPullWorker.computeSdPullWindow(
            base.copy(lastPulledEndEpochMs = targetEnd - 48L * 3600_000L),
            now,
            isManual = false
        ) as SdPullWindowPlan.Pull
        assertEquals(targetEnd - segMin * 60_000L, afterLongOutage.startEpochMs)
        assertEquals(targetEnd, afterLongOutage.endEpochMs)
    }

    @Test
    fun sdAutoPullWindow_supportsDurationsBeyondTenMinutes() {
        val now = 1_700_000_000_000L
        val lagMin = 2
        val targetEnd = now - lagMin * 60_000L

        for (segMin in listOf(30, 60, 120, 1440)) {
            val cfg = SdAutoPullConfig(enabled = true, segmentMinutes = segMin, delayLagMinutes = lagMin)
            val expectedSec = segMin * 60
            val manual = SdAutoPullWorker.computeSdPullWindow(cfg, now, isManual = true) as SdPullWindowPlan.Pull
            assertEquals("Manual $segMin m duration", expectedSec, manual.durationSec)
            assertEquals(targetEnd - segMin * 60_000L, manual.startEpochMs)
            assertEquals(targetEnd, manual.endEpochMs)

            val periodic = SdAutoPullWorker.computeSdPullWindow(cfg, now, isManual = false) as SdPullWindowPlan.Pull
            assertEquals("Periodic $segMin m duration", expectedSec, periodic.durationSec)
            assertEquals(targetEnd - segMin * 60_000L, periodic.startEpochMs)
            assertEquals(targetEnd, periodic.endEpochMs)
        }

        // Resuming a 60m auto pull after a 3-hour gap pulls the next full 60m slice from the watermark
        val sixtyCfg = SdAutoPullConfig(
            enabled = true,
            segmentMinutes = 60,
            delayLagMinutes = lagMin,
            lastPulledEndEpochMs = targetEnd - 3L * 3600_000L
        )
        val resumed = SdAutoPullWorker.computeSdPullWindow(sixtyCfg, now, isManual = false) as SdPullWindowPlan.Pull
        assertEquals(targetEnd - 3L * 3600_000L, resumed.startEpochMs)
        assertEquals(targetEnd - 2L * 3600_000L, resumed.endEpochMs)
        assertEquals(3600, resumed.durationSec)

        // Lookback window scales with segment duration so a 24h segment with a 30h gap resumes instead of resetting
        val dayCfg = SdAutoPullConfig(
            enabled = true,
            segmentMinutes = 1440,
            delayLagMinutes = lagMin,
            lastPulledEndEpochMs = targetEnd - 30L * 3600_000L
        )
        val dayResumed = SdAutoPullWorker.computeSdPullWindow(dayCfg, now, isManual = false) as SdPullWindowPlan.Pull
        assertEquals(targetEnd - 30L * 3600_000L, dayResumed.startEpochMs)
        assertEquals(targetEnd - 6L * 3600_000L, dayResumed.endEpochMs)
        assertEquals(86_400, dayResumed.durationSec)
    }

    @Test
    fun formatErrorDetails_mapsCommonRtspFailuresToHelpfulHints() {
        assertTrue(LiveStreamMp4Recorder.formatErrorDetails("ERR", "401 Unauthorized", true).contains("Safety Code"))
        assertTrue(LiveStreamMp4Recorder.formatErrorDetails("ERR", "404 Not Found", true).contains("time range"))
        assertTrue(LiveStreamMp4Recorder.formatErrorDetails("ERR", "454 Session Not Found", true).contains("RTP over TCP"))
        assertTrue(LiveStreamMp4Recorder.formatErrorDetails("ERROR_CODE_IO_UNSPECIFIED", "missing attribute fmtp", true).contains("SDP proxy"))
        assertTrue(LiveStreamMp4Recorder.formatErrorDetails("ERR", "SocketTimeoutException timed out", true).contains("same LAN"))
        assertTrue(LiveStreamMp4Recorder.formatErrorDetails("ERR", "Connection refused", true).contains("port 554"))
    }

    @Test
    fun guardWindowEvaluator_coversAllModesAndExpiry() {
        val zone = ZoneId.systemDefault()
        val noon = LocalDateTime.of(2026, 12, 22, 12, 0).atZone(zone).toInstant().toEpochMilli()

        // Disarmed is always inactive
        assertFalse(GuardWindowEvaluator.evaluate(GuardConfig(armed = false), noon).isActiveNow)

        // 24/7 continuous
        assertTrue(
            GuardWindowEvaluator.evaluate(
                GuardConfig(armed = true, windowMode = GuardWindowMode.CONTINUOUS_24_7),
                noon
            ).isActiveNow
        )

        // Same-day window 09:00..17:00
        val sameDay = GuardConfig(
            armed = true,
            windowMode = GuardWindowMode.DAILY_WINDOW,
            startMinuteOfDay = 9 * 60,
            endMinuteOfDay = 17 * 60
        )
        assertTrue(GuardWindowEvaluator.evaluate(sameDay, noon).isActiveNow)
        assertFalse(
            GuardWindowEvaluator.evaluate(
                sameDay,
                LocalDateTime.of(2026, 12, 22, 18, 0).atZone(zone).toInstant().toEpochMilli()
            ).isActiveNow
        )

        // Countdown active vs expired
        val activeTimer = GuardWindowEvaluator.evaluate(
            GuardConfig(armed = true, windowMode = GuardWindowMode.COUNTDOWN, activeUntilEpochMs = noon + 60_000L),
            noon
        )
        assertTrue(activeTimer.isActiveNow)
        assertFalse(activeTimer.isExpiredOneShot)

        val expiredTimer = GuardWindowEvaluator.evaluate(
            GuardConfig(armed = true, windowMode = GuardWindowMode.COUNTDOWN, activeUntilEpochMs = noon - 1_000L),
            noon
        )
        assertFalse(expiredTimer.isActiveNow)
        assertTrue(expiredTimer.isExpiredOneShot)

        // Until clock time rolls over to next day when already past
        val tomorrowTarget = GuardWindowEvaluator.computeUntilEpochMs(11 * 60, noon)
        assertTrue("Expected target in future", tomorrowTarget > noon)
    }
}
