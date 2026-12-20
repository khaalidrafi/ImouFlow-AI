package com.example.model

import kotlinx.serialization.Serializable

enum class RoutingMode(val label: String, val description: String) {
    AUTO("Auto", "Local RTSP first (0 MB quota), fallback to Cloud API"),
    RTSP_ONLY("RTSP Only", "Local LAN RTSP only (0 MB cloud quota)"),
    CLOUD_API_ONLY("Cloud API Only", "Imou Open Platform HLS stream")
}

enum class GuardWindowMode(val label: String) {
    DAILY_WINDOW("Daily Window"),
    COUNTDOWN("Countdown"),
    UNTIL_CLOCK_TIME("Until Time"),
    CONTINUOUS_24_7("24/7 Continuous")
}

enum class AiCostMode(val label: String, val description: String) {
    ML_KIT_GATE_CLOUD_VERIFY(
        "Cost-Smart (ML Kit -> Cloud)",
        "Pixel motion gate + free on-device ML Kit first; only calls Cloud Gemini when a person or big motion spike triggers."
    ),
    ON_DEVICE_ONLY(
        "Zero Cloud Cost (ML Kit Only)",
        "100% free on-device motion gate + ML Kit Pose Detection; 0 Cloud Gemini API calls."
    ),
    CLOUD_ALWAYS(
        "Cloud First (Active Frames)",
        "Calls Cloud Gemini on every active frame past the motion gate (subject to daily cap)."
    )
}

enum class AiTier(val badgeLabel: String) {
    MOTION_SKIPPED("Motion Gate: Static ($0)"),
    MLKIT_ON_DEVICE("On-Device: ML Kit ($0)"),
    GEMINI_CLOUD("Cloud Verify: Gemini"),
    GEMINI_FALLBACK_CLOUD("Cloud Fallback: Flash-Lite"),
    STANDBY("Standby")
}

enum class GuardMonitorState(val label: String) {
    STOPPED("Disarmed"),
    STANDBY_OUTSIDE_WINDOW("Standby (Outside Window)"),
    CONNECTING("Connecting RTSP"),
    MONITORING("Active Monitoring"),
    RECONNECTING("Reconnecting (Backoff)"),
    ALERT_TRIGGERED("Intruder Alert!")
}

@Serializable
data class CameraSettings(
    val cameraIp: String = "192.168.1.100",
    val rtspPort: Int = 554,
    val rtspUsername: String = "admin",
    val safetyCode: String = "",
    val streamSubtype: Int = 0, // 0 = HD Main, 1 = SD Sub
    val forceRtpTcp: Boolean = true,
    val rtspTimeoutSec: Int = 12,
    val clipDurationSec: Int = 15,
    val dcimSubfolder: String = "ImouClips",
    val liveFilePrefix: String = "LIVE",
    val autoFilePrefix: String = "AUTO",
    val sdFilePrefix: String = "SD",
    val intruderFilePrefix: String = "INTRUDER",
    val routingMode: RoutingMode = RoutingMode.AUTO,
    val scheduleIntervalMinutes: Long = 0L, // 0 = Off, >= 15 = custom minutes
    val scheduleWifiOnly: Boolean = false,
    val apiHost: String = "https://openapi-sg.easy4ip.com/openapi",
    val appId: String = "",
    val appSecret: String = "",
    val deviceId: String = "",
    val channelId: String = "0",
    val cloudStreamId: Int = 1, // 1 = SD default, 0 = HD
    val cloudMonthlyLimitMb: Double = 2048.0,
    val enforceCloudQuotaCap: Boolean = true,
    val autoDowngradeSdAtPct: Int = 80,
    val hlsUrlCacheMinutes: Int = 5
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
    val guardRtspSubtype: Int = 1,       // 1 = SD sub-stream default (0 MB quota)
    val sampleIntervalMs: Long = 1500L,
    val cooldownSec: Int = 60,
    val alarmEnabled: Boolean = true,
    val alarmDurationSec: Int = 10,
    val alarmVolumePercent: Int = 85,
    val vibrateEnabled: Boolean = true,
    val autoRecordEvidence: Boolean = true,
    val evidenceDurationSec: Int = 15,
    val maxReconnectBackoffSec: Int = 30,
    val aiCostMode: AiCostMode = AiCostMode.ML_KIT_GATE_CLOUD_VERIFY,
    val motionGateEnabled: Boolean = true,
    val motionThresholdPct: Float = 2.5f,
    val staticHeartbeatSec: Int = 60,
    val maxCloudCallsPerDay: Int = 150,
    val minCloudVerifyIntervalSec: Int = 15,
    val cloudImageMaxDimPx: Int = 512,
    val primaryCloudModel: String = "gemini-3.5-flash-lite",
    val customAiPrompt: String =
        "Inspect this security frame for any person or suspicious activity (intrusion, loitering, tampering). Ignore pets, insects, and shadows.",
    val tier1CooldownMinutes: Int = 10,
    val mlKitConfidenceThreshold: Float = 0.60f,
    val mlKitMinLandmarks: Int = 2
)

@Serializable
data class PhotosSyncConfig(
    val autoUploadEnabled: Boolean = false,
    val deleteLocalAfterUpload: Boolean = false,
    val albumTitle: String = "Imou AI Police Clips",
    val cachedAlbumId: String = "",
    val cachedAlbumTitle: String = "",
    val uploadWifiOnly: Boolean = false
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
    val aiCallsSavedToday: Int = 0,
    val motionSkippedToday: Int = 0,
    val mlKitClearedToday: Int = 0,
    val lastCloudVerifyEpochMs: Long = 0L,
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

@Serializable
data class SdAutoPullConfig(
    val enabled: Boolean = false,
    val intervalMinutes: Long = 60L,
    val segmentMinutes: Int = 5,
    val delayLagMinutes: Int = 2,
    val wifiOnly: Boolean = true,
    val lastPulledEndEpochMs: Long = 0L,
    val lastRunTimestampMs: Long = 0L,
    val lastRunSummary: String = "",
    val lastRunSuccess: Boolean = true
)

data class GuardRuntimeStatus(
    val monitorState: GuardMonitorState = GuardMonitorState.STOPPED,
    val activeAiTier: AiTier = AiTier.STANDBY,
    val lastSummary: String = "Guard is disarmed.",
    val lastCheckTimestampMs: Long = 0L,
    val framesAnalyzedSession: Int = 0,
    val framesSkippedStaticSession: Int = 0,
    val framesClearedLocalSession: Int = 0,
    val cloudCallsSession: Int = 0,
    val lastMotionPct: Float = 0f,
    val reconnectAttempt: Int = 0,
    val isAlarmRinging: Boolean = false,
    val remainingCooldownSec: Int = 0,
    val windowStatusDetail: String = ""
)
