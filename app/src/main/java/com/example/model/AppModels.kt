package com.example.model

import kotlinx.serialization.Serializable

enum class RoutingMode(val label: String, val description: String) {
    AUTO("Auto", "Local RTSP first (0 MB quota), fallback to Cloud API"),
    RTSP_ONLY("RTSP Only", "Local LAN RTSP only (0 MB cloud quota)"),
    CLOUD_API_ONLY("Cloud API Only", "Imou Open Platform HLS stream")
}

enum class ScheduleInterval(val label: String, val minutes: Long) {
    OFF("Off", 0L),
    MIN_15("15 min", 15L),
    MIN_30("30 min", 30L),
    HOUR_1("1 hour", 60L),
    HOUR_6("6 hours", 360L)
}

enum class GuardWindowMode(val label: String) {
    DAILY_WINDOW("Daily Window"),
    COUNTDOWN("Countdown"),
    UNTIL_CLOCK_TIME("Until Time"),
    CONTINUOUS_24_7("24/7 Continuous")
}

enum class AiTier(val badgeLabel: String) {
    GEMINI_CLOUD("Cloud Multimodal: Gemini 4 Hydrogen"),
    GEMINI_FALLBACK_CLOUD("Cloud Multimodal: Gemini Flash"),
    MLKIT_ON_DEVICE("On-Device Fallback: ML Kit"),
    STANDBY("Standby")
}

enum class GuardMonitorState(val label: String) {
    STOPPED("Disarmed"),
    STANDBY_OUTSIDE_WINDOW("Standby (Outside Window)"),
    CONNECTING("Connecting RTSP Sub-stream"),
    MONITORING("Active Monitoring"),
    RECONNECTING("Reconnecting (Backoff)"),
    ALERT_TRIGGERED("Intruder Alert!")
}

@Serializable
data class CameraSettings(
    val cameraIp: String = "192.168.1.100",
    val rtspPort: Int = 554,
    val safetyCode: String = "",
    val streamSubtype: Int = 0, // 0 = HD Main, 1 = SD Sub
    val clipDurationSec: Int = 15,
    val routingMode: RoutingMode = RoutingMode.AUTO,
    val scheduleInterval: ScheduleInterval = ScheduleInterval.OFF,
    val apiHost: String = "https://openapi-sg.easy4ip.com/openapi",
    val appId: String = "",
    val appSecret: String = "",
    val deviceId: String = "",
    val channelId: String = "0",
    val cloudStreamId: Int = 1 // 1 = SD default, 0 = HD
)

@Serializable
data class GuardConfig(
    val armed: Boolean = false,
    val windowMode: GuardWindowMode = GuardWindowMode.DAILY_WINDOW,
    val startMinuteOfDay: Int = 23 * 60, // 23:00
    val endMinuteOfDay: Int = 6 * 60,    // 06:00 (cross-midnight)
    val countdownMinutes: Int = 60,
    val untilMinuteOfDay: Int = 7 * 60,  // 07:00
    val activeUntilEpochMs: Long = 0L,
    val sampleIntervalMs: Long = 1500L,
    val cooldownSec: Int = 60,
    val alarmEnabled: Boolean = true,
    val cloudAiFirst: Boolean = true
)

@Serializable
data class QuotaAndAiState(
    val monthKey: String = "",
    val cloudMbUsed: Double = 0.0,
    val cloudMonthlyLimitMb: Double = 2048.0,
    val cachedToken: String = "",
    val tokenExpireEpochMs: Long = 0L,
    val aiDateKey: String = "",
    val aiCallsToday: Int = 0,
    val tier1CooldownUntilMs: Long = 0L
)

@Serializable
data class SdRecordSegment(
    val recordId: String,
    val beginTime: String,
    val endTime: String,
    val type: String,
    val sizeKb: Long = 0L
)

data class GuardRuntimeStatus(
    val monitorState: GuardMonitorState = GuardMonitorState.STOPPED,
    val activeAiTier: AiTier = AiTier.STANDBY,
    val lastSummary: String = "Guard is disarmed.",
    val lastCheckTimestampMs: Long = 0L,
    val framesAnalyzedSession: Int = 0,
    val reconnectAttempt: Int = 0,
    val isAlarmRinging: Boolean = false,
    val remainingCooldownSec: Int = 0,
    val windowStatusDetail: String = ""
)
