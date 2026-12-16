package com.example

import com.example.guard.GuardWindowEvaluator
import com.example.imou.ImouOpenApiClient
import com.example.media.ClipCaptureEngine
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardWindowMode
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
            startMinuteOfDay = 23 * 60, // 23:00
            endMinuteOfDay = 6 * 60     // 06:00
        )
        val zone = ZoneId.systemDefault()
        val at2330 = LocalDateTime.of(2026, 12, 15, 23, 30).atZone(zone).toInstant().toEpochMilli()
        val at0215 = LocalDateTime.of(2026, 12, 16, 2, 15).atZone(zone).toInstant().toEpochMilli()
        val at1400 = LocalDateTime.of(2026, 12, 16, 14, 0).atZone(zone).toInstant().toEpochMilli()

        assertTrue(GuardWindowEvaluator.evaluate(cfg, at2330).isActiveNow)
        assertTrue(GuardWindowEvaluator.evaluate(cfg, at0215).isActiveNow)
        assertFalse(GuardWindowEvaluator.evaluate(cfg, at1400).isActiveNow)
    }
}
