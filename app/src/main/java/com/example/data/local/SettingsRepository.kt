package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AiCostMode
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardWindowMode
import com.example.model.PhotosSyncConfig
import com.example.model.QuotaAndAiState
import com.example.model.RoutingMode
import com.example.model.SdAutoPullConfig
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appSettingsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "imou_clip_sync_prefs")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val CAMERA_IP = stringPreferencesKey("camera_ip")
        val RTSP_PORT = intPreferencesKey("rtsp_port")
        val RTSP_USERNAME = stringPreferencesKey("rtsp_username")
        val SAFETY_CODE = stringPreferencesKey("safety_code")
        val STREAM_SUBTYPE = intPreferencesKey("stream_subtype")
        val FORCE_RTP_TCP = booleanPreferencesKey("force_rtp_tcp")
        val RTSP_TIMEOUT_SEC = intPreferencesKey("rtsp_timeout_sec")
        val CLIP_DURATION_SEC = intPreferencesKey("clip_duration_sec")
        val DCIM_SUBFOLDER = stringPreferencesKey("dcim_subfolder")
        val LIVE_FILE_PREFIX = stringPreferencesKey("live_file_prefix")
        val AUTO_FILE_PREFIX = stringPreferencesKey("auto_file_prefix")
        val SD_FILE_PREFIX = stringPreferencesKey("sd_file_prefix")
        val INTRUDER_FILE_PREFIX = stringPreferencesKey("intruder_file_prefix")
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val SCHEDULE_INTERVAL_MIN = longPreferencesKey("schedule_interval_min")
        val SCHEDULE_WIFI_ONLY = booleanPreferencesKey("schedule_wifi_only")
        val API_HOST = stringPreferencesKey("api_host")
        val APP_ID = stringPreferencesKey("app_id")
        val APP_SECRET = stringPreferencesKey("app_secret")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val CHANNEL_ID = stringPreferencesKey("channel_id")
        val CLOUD_STREAM_ID = intPreferencesKey("cloud_stream_id")
        val CLOUD_MONTHLY_LIMIT_MB = doublePreferencesKey("cloud_monthly_limit_mb")
        val ENFORCE_CLOUD_QUOTA_CAP = booleanPreferencesKey("enforce_cloud_quota_cap")
        val AUTO_DOWNGRADE_SD_AT_PCT = intPreferencesKey("auto_downgrade_sd_at_pct")
        val HLS_URL_CACHE_MINUTES = intPreferencesKey("hls_url_cache_minutes")

        val GUARD_ARMED = booleanPreferencesKey("guard_armed")
        val GUARD_WINDOW_MODE = stringPreferencesKey("guard_window_mode")
        val GUARD_START_MIN = intPreferencesKey("guard_start_min")
        val GUARD_END_MIN = intPreferencesKey("guard_end_min")
        val GUARD_COUNTDOWN_MIN = intPreferencesKey("guard_countdown_min")
        val GUARD_UNTIL_MIN = intPreferencesKey("guard_until_min")
        val GUARD_ACTIVE_UNTIL_MS = longPreferencesKey("guard_active_until_ms")
        val GUARD_RTSP_SUBTYPE = intPreferencesKey("guard_rtsp_subtype")
        val GUARD_SAMPLE_INTERVAL_MS = longPreferencesKey("guard_sample_interval_ms")
        val GUARD_COOLDOWN_SEC = intPreferencesKey("guard_cooldown_sec")
        val GUARD_ALARM_ENABLED = booleanPreferencesKey("guard_alarm_enabled")
        val GUARD_ALARM_DURATION_SEC = intPreferencesKey("guard_alarm_duration_sec")
        val GUARD_ALARM_VOLUME_PCT = intPreferencesKey("guard_alarm_volume_pct")
        val GUARD_VIBRATE_ENABLED = booleanPreferencesKey("guard_vibrate_enabled")
        val GUARD_AUTO_RECORD_EVIDENCE = booleanPreferencesKey("guard_auto_record_evidence")
        val GUARD_EVIDENCE_DURATION_SEC = intPreferencesKey("guard_evidence_duration_sec")
        val GUARD_MAX_BACKOFF_SEC = intPreferencesKey("guard_max_backoff_sec")
        val GUARD_AI_COST_MODE = stringPreferencesKey("guard_ai_cost_mode")
        val GUARD_MOTION_GATE_ENABLED = booleanPreferencesKey("guard_motion_gate_enabled")
        val GUARD_MOTION_THRESHOLD_PCT = floatPreferencesKey("guard_motion_threshold_pct")
        val GUARD_STATIC_HEARTBEAT_SEC = intPreferencesKey("guard_static_heartbeat_sec")
        val GUARD_MAX_CLOUD_CALLS_DAY = intPreferencesKey("guard_max_cloud_calls_day")
        val GUARD_MIN_CLOUD_VERIFY_SEC = intPreferencesKey("guard_min_cloud_verify_sec")
        val GUARD_CLOUD_IMAGE_MAX_DIM = intPreferencesKey("guard_cloud_image_max_dim")
        val GUARD_PRIMARY_MODEL = stringPreferencesKey("guard_primary_model")
        val GUARD_CUSTOM_PROMPT = stringPreferencesKey("guard_custom_prompt")
        val GUARD_TIER1_COOLDOWN_MIN = intPreferencesKey("guard_tier1_cooldown_min")
        val GUARD_MLKIT_CONFIDENCE = floatPreferencesKey("guard_mlkit_confidence")
        val GUARD_MLKIT_MIN_LANDMARKS = intPreferencesKey("guard_mlkit_min_landmarks")

        val PHOTOS_AUTO_UPLOAD = booleanPreferencesKey("photos_auto_upload")
        val PHOTOS_DELETE_LOCAL = booleanPreferencesKey("photos_delete_local")
        val PHOTOS_ALBUM_TITLE = stringPreferencesKey("photos_album_title")
        val PHOTOS_CACHED_ALBUM_ID = stringPreferencesKey("photos_cached_album_id")
        val PHOTOS_CACHED_ALBUM_TITLE = stringPreferencesKey("photos_cached_album_title")
        val PHOTOS_UPLOAD_WIFI_ONLY = booleanPreferencesKey("photos_upload_wifi_only")

        val QUOTA_MONTH_KEY = stringPreferencesKey("quota_month_key")
        val QUOTA_MB_USED = doublePreferencesKey("quota_mb_used")
        val CLOUD_TOKEN = stringPreferencesKey("cloud_token")
        val CLOUD_TOKEN_EXPIRE_MS = longPreferencesKey("cloud_token_expire_ms")
        val AI_DATE_KEY = stringPreferencesKey("ai_date_key")
        val AI_CALLS_TODAY = intPreferencesKey("ai_calls_today")
        val AI_CALLS_SAVED_TODAY = intPreferencesKey("ai_calls_saved_today")
        val MOTION_SKIPPED_TODAY = intPreferencesKey("motion_skipped_today")
        val MLKIT_CLEARED_TODAY = intPreferencesKey("mlkit_cleared_today")
        val LAST_CLOUD_VERIFY_MS = longPreferencesKey("last_cloud_verify_ms")
        val TIER1_COOLDOWN_UNTIL_MS = longPreferencesKey("tier1_cooldown_until_ms")

        val SD_AUTO_ENABLED = booleanPreferencesKey("sd_auto_enabled")
        val SD_AUTO_INTERVAL_MIN = longPreferencesKey("sd_auto_interval_min")
        val SD_AUTO_SEGMENT_MIN = intPreferencesKey("sd_auto_segment_min")
        val SD_AUTO_DELAY_LAG_MIN = intPreferencesKey("sd_auto_delay_lag_min")
        val SD_AUTO_WIFI_ONLY = booleanPreferencesKey("sd_auto_wifi_only")
        val SD_AUTO_LAST_PULLED_END_MS = longPreferencesKey("sd_auto_last_pulled_end_ms")
        val SD_AUTO_LAST_RUN_MS = longPreferencesKey("sd_auto_last_run_ms")
        val SD_AUTO_LAST_SUMMARY = stringPreferencesKey("sd_auto_last_summary")
        val SD_AUTO_LAST_SUCCESS = booleanPreferencesKey("sd_auto_last_success")
    }

    val cameraSettings: Flow<CameraSettings> = context.appSettingsDataStore.data.map { prefs ->
        CameraSettings(
            cameraIp = prefs[Keys.CAMERA_IP] ?: "192.168.1.100",
            rtspPort = prefs[Keys.RTSP_PORT] ?: 554,
            rtspUsername = prefs[Keys.RTSP_USERNAME] ?: "admin",
            safetyCode = prefs[Keys.SAFETY_CODE] ?: "",
            streamSubtype = prefs[Keys.STREAM_SUBTYPE] ?: 0,
            forceRtpTcp = prefs[Keys.FORCE_RTP_TCP] ?: true,
            rtspTimeoutSec = (prefs[Keys.RTSP_TIMEOUT_SEC] ?: 12).coerceIn(5, 30),
            clipDurationSec = (prefs[Keys.CLIP_DURATION_SEC] ?: 15).coerceIn(5, 120),
            dcimSubfolder = prefs[Keys.DCIM_SUBFOLDER]?.takeIf { it.isNotBlank() } ?: "ImouClips",
            liveFilePrefix = prefs[Keys.LIVE_FILE_PREFIX]?.takeIf { it.isNotBlank() } ?: "LIVE",
            autoFilePrefix = prefs[Keys.AUTO_FILE_PREFIX]?.takeIf { it.isNotBlank() } ?: "AUTO",
            sdFilePrefix = prefs[Keys.SD_FILE_PREFIX]?.takeIf { it.isNotBlank() } ?: "SD",
            intruderFilePrefix = prefs[Keys.INTRUDER_FILE_PREFIX]?.takeIf { it.isNotBlank() } ?: "INTRUDER",
            routingMode = prefs[Keys.ROUTING_MODE]?.let {
                runCatching { RoutingMode.valueOf(it) }.getOrNull()
            } ?: RoutingMode.AUTO,
            scheduleIntervalMinutes = prefs[Keys.SCHEDULE_INTERVAL_MIN] ?: 0L,
            scheduleWifiOnly = prefs[Keys.SCHEDULE_WIFI_ONLY] ?: false,
            apiHost = prefs[Keys.API_HOST] ?: "https://openapi-sg.easy4ip.com/openapi",
            appId = prefs[Keys.APP_ID] ?: "",
            appSecret = prefs[Keys.APP_SECRET] ?: "",
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
            channelId = prefs[Keys.CHANNEL_ID] ?: "0",
            cloudStreamId = prefs[Keys.CLOUD_STREAM_ID] ?: 1,
            cloudMonthlyLimitMb = (prefs[Keys.CLOUD_MONTHLY_LIMIT_MB] ?: 2048.0).coerceIn(100.0, 100_000.0),
            enforceCloudQuotaCap = prefs[Keys.ENFORCE_CLOUD_QUOTA_CAP] ?: true,
            autoDowngradeSdAtPct = (prefs[Keys.AUTO_DOWNGRADE_SD_AT_PCT] ?: 80).coerceIn(25, 100),
            hlsUrlCacheMinutes = (prefs[Keys.HLS_URL_CACHE_MINUTES] ?: 5).coerceIn(0, 30)
        )
    }

    val guardConfig: Flow<GuardConfig> = context.appSettingsDataStore.data.map { prefs ->
        GuardConfig(
            armed = prefs[Keys.GUARD_ARMED] ?: false,
            windowMode = prefs[Keys.GUARD_WINDOW_MODE]?.let {
                runCatching { GuardWindowMode.valueOf(it) }.getOrNull()
            } ?: GuardWindowMode.DAILY_WINDOW,
            startMinuteOfDay = prefs[Keys.GUARD_START_MIN] ?: (23 * 60),
            endMinuteOfDay = prefs[Keys.GUARD_END_MIN] ?: (6 * 60),
            countdownMinutes = (prefs[Keys.GUARD_COUNTDOWN_MIN] ?: 60).coerceIn(1, 1440),
            untilMinuteOfDay = prefs[Keys.GUARD_UNTIL_MIN] ?: (7 * 60),
            activeUntilEpochMs = prefs[Keys.GUARD_ACTIVE_UNTIL_MS] ?: 0L,
            guardRtspSubtype = (prefs[Keys.GUARD_RTSP_SUBTYPE] ?: 1).coerceIn(0, 1),
            sampleIntervalMs = (prefs[Keys.GUARD_SAMPLE_INTERVAL_MS] ?: 1500L).coerceIn(1000L, 10_000L),
            cooldownSec = (prefs[Keys.GUARD_COOLDOWN_SEC] ?: 60).coerceIn(10, 300),
            alarmEnabled = prefs[Keys.GUARD_ALARM_ENABLED] ?: true,
            alarmDurationSec = (prefs[Keys.GUARD_ALARM_DURATION_SEC] ?: 10).coerceIn(3, 30),
            alarmVolumePercent = (prefs[Keys.GUARD_ALARM_VOLUME_PCT] ?: 85).coerceIn(10, 100),
            vibrateEnabled = prefs[Keys.GUARD_VIBRATE_ENABLED] ?: true,
            autoRecordEvidence = prefs[Keys.GUARD_AUTO_RECORD_EVIDENCE] ?: true,
            evidenceDurationSec = (prefs[Keys.GUARD_EVIDENCE_DURATION_SEC] ?: 15).coerceIn(5, 30),
            maxReconnectBackoffSec = (prefs[Keys.GUARD_MAX_BACKOFF_SEC] ?: 30).coerceIn(10, 120),
            aiCostMode = prefs[Keys.GUARD_AI_COST_MODE]?.let {
                runCatching { AiCostMode.valueOf(it) }.getOrNull()
            } ?: AiCostMode.ML_KIT_GATE_CLOUD_VERIFY,
            motionGateEnabled = prefs[Keys.GUARD_MOTION_GATE_ENABLED] ?: true,
            motionThresholdPct = (prefs[Keys.GUARD_MOTION_THRESHOLD_PCT] ?: 2.5f).coerceIn(0.5f, 15.0f),
            staticHeartbeatSec = (prefs[Keys.GUARD_STATIC_HEARTBEAT_SEC] ?: 60).coerceIn(0, 300),
            maxCloudCallsPerDay = (prefs[Keys.GUARD_MAX_CLOUD_CALLS_DAY] ?: 150).coerceIn(10, 5000),
            minCloudVerifyIntervalSec = (prefs[Keys.GUARD_MIN_CLOUD_VERIFY_SEC] ?: 15).coerceIn(0, 180),
            cloudImageMaxDimPx = (prefs[Keys.GUARD_CLOUD_IMAGE_MAX_DIM] ?: 512).coerceIn(256, 1280),
            primaryCloudModel = when (val saved = prefs[Keys.GUARD_PRIMARY_MODEL]) {
                "gemini-4-hydrogen" -> "gemini-helium"
                null, "" -> "gemini-3.5-flash-lite"
                else -> saved
            },
            customAiPrompt = prefs[Keys.GUARD_CUSTOM_PROMPT]
                ?: "Inspect this security frame for any person or suspicious activity (intrusion, loitering, tampering). Ignore pets, insects, and shadows.",
            tier1CooldownMinutes = (prefs[Keys.GUARD_TIER1_COOLDOWN_MIN] ?: 10).coerceIn(1, 60),
            mlKitConfidenceThreshold = (prefs[Keys.GUARD_MLKIT_CONFIDENCE] ?: 0.60f).coerceIn(0.40f, 0.90f),
            mlKitMinLandmarks = (prefs[Keys.GUARD_MLKIT_MIN_LANDMARKS] ?: 2).coerceIn(1, 6)
        )
    }

    val photosSyncConfig: Flow<PhotosSyncConfig> = context.appSettingsDataStore.data.map { prefs ->
        PhotosSyncConfig(
            autoUploadEnabled = prefs[Keys.PHOTOS_AUTO_UPLOAD] ?: false,
            deleteLocalAfterUpload = prefs[Keys.PHOTOS_DELETE_LOCAL] ?: false,
            albumTitle = prefs[Keys.PHOTOS_ALBUM_TITLE] ?: "Imou AI Police Clips",
            cachedAlbumId = prefs[Keys.PHOTOS_CACHED_ALBUM_ID] ?: "",
            cachedAlbumTitle = prefs[Keys.PHOTOS_CACHED_ALBUM_TITLE] ?: "",
            uploadWifiOnly = prefs[Keys.PHOTOS_UPLOAD_WIFI_ONLY] ?: false
        )
    }

    val quotaAndAiState: Flow<QuotaAndAiState> = combine(
        context.appSettingsDataStore.data,
        cameraSettings
    ) { prefs, cam ->
        val currentMonth = YearMonth.now().toString()
        val storedMonth = prefs[Keys.QUOTA_MONTH_KEY] ?: currentMonth
        val currentDay = LocalDate.now().toString()
        val storedDay = prefs[Keys.AI_DATE_KEY] ?: currentDay
        val sameDay = storedDay == currentDay

        QuotaAndAiState(
            monthKey = currentMonth,
            cloudMbUsed = if (storedMonth == currentMonth) (prefs[Keys.QUOTA_MB_USED] ?: 0.0) else 0.0,
            cloudMonthlyLimitMb = cam.cloudMonthlyLimitMb,
            cachedToken = prefs[Keys.CLOUD_TOKEN] ?: "",
            tokenExpireEpochMs = prefs[Keys.CLOUD_TOKEN_EXPIRE_MS] ?: 0L,
            aiDateKey = currentDay,
            aiCallsToday = if (sameDay) (prefs[Keys.AI_CALLS_TODAY] ?: 0) else 0,
            aiCallsSavedToday = if (sameDay) (prefs[Keys.AI_CALLS_SAVED_TODAY] ?: 0) else 0,
            motionSkippedToday = if (sameDay) (prefs[Keys.MOTION_SKIPPED_TODAY] ?: 0) else 0,
            mlKitClearedToday = if (sameDay) (prefs[Keys.MLKIT_CLEARED_TODAY] ?: 0) else 0,
            lastCloudVerifyEpochMs = prefs[Keys.LAST_CLOUD_VERIFY_MS] ?: 0L,
            tier1CooldownUntilMs = prefs[Keys.TIER1_COOLDOWN_UNTIL_MS] ?: 0L
        )
    }

    val sdAutoPullConfig: Flow<SdAutoPullConfig> = context.appSettingsDataStore.data.map { prefs ->
        SdAutoPullConfig(
            enabled = prefs[Keys.SD_AUTO_ENABLED] ?: false,
            intervalMinutes = (prefs[Keys.SD_AUTO_INTERVAL_MIN] ?: 60L).coerceAtLeast(15L),
            segmentMinutes = (prefs[Keys.SD_AUTO_SEGMENT_MIN] ?: 5).coerceAtLeast(1),
            delayLagMinutes = (prefs[Keys.SD_AUTO_DELAY_LAG_MIN] ?: 2).coerceIn(1, 15),
            wifiOnly = prefs[Keys.SD_AUTO_WIFI_ONLY] ?: true,
            lastPulledEndEpochMs = prefs[Keys.SD_AUTO_LAST_PULLED_END_MS] ?: 0L,
            lastRunTimestampMs = prefs[Keys.SD_AUTO_LAST_RUN_MS] ?: 0L,
            lastRunSummary = prefs[Keys.SD_AUTO_LAST_SUMMARY] ?: "",
            lastRunSuccess = prefs[Keys.SD_AUTO_LAST_SUCCESS] ?: true
        )
    }

    suspend fun getCameraSettingsOnce(): CameraSettings = cameraSettings.first()
    suspend fun getGuardConfigOnce(): GuardConfig = guardConfig.first()
    suspend fun getPhotosSyncConfigOnce(): PhotosSyncConfig = photosSyncConfig.first()
    suspend fun getQuotaAndAiOnce(): QuotaAndAiState = quotaAndAiState.first()
    suspend fun getSdAutoPullConfigOnce(): SdAutoPullConfig = sdAutoPullConfig.first()

    suspend fun updateCameraSettings(transform: (CameraSettings) -> CameraSettings) {
        val current = getCameraSettingsOnce()
        val updated = transform(current)
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.CAMERA_IP] = updated.cameraIp.trim()
            prefs[Keys.RTSP_PORT] = updated.rtspPort.coerceIn(1, 65535)
            prefs[Keys.RTSP_USERNAME] = updated.rtspUsername.trim().ifBlank { "admin" }
            prefs[Keys.SAFETY_CODE] = updated.safetyCode
            prefs[Keys.STREAM_SUBTYPE] = updated.streamSubtype.coerceIn(0, 1)
            prefs[Keys.FORCE_RTP_TCP] = updated.forceRtpTcp
            prefs[Keys.RTSP_TIMEOUT_SEC] = updated.rtspTimeoutSec.coerceIn(5, 30)
            prefs[Keys.CLIP_DURATION_SEC] = updated.clipDurationSec.coerceIn(5, 120)
            prefs[Keys.DCIM_SUBFOLDER] = sanitizePathSegment(updated.dcimSubfolder, "ImouClips")
            prefs[Keys.LIVE_FILE_PREFIX] = sanitizePrefix(updated.liveFilePrefix, "LIVE")
            prefs[Keys.AUTO_FILE_PREFIX] = sanitizePrefix(updated.autoFilePrefix, "AUTO")
            prefs[Keys.SD_FILE_PREFIX] = sanitizePrefix(updated.sdFilePrefix, "SD")
            prefs[Keys.INTRUDER_FILE_PREFIX] = sanitizePrefix(updated.intruderFilePrefix, "INTRUDER")
            prefs[Keys.ROUTING_MODE] = updated.routingMode.name
            prefs[Keys.SCHEDULE_INTERVAL_MIN] = if (updated.scheduleIntervalMinutes <= 0L) {
                0L
            } else {
                updated.scheduleIntervalMinutes.coerceAtLeast(15L)
            }
            prefs[Keys.SCHEDULE_WIFI_ONLY] = updated.scheduleWifiOnly
            prefs[Keys.API_HOST] = updated.apiHost.trim().trimEnd('/')
            prefs[Keys.APP_ID] = updated.appId.trim()
            prefs[Keys.APP_SECRET] = updated.appSecret.trim()
            prefs[Keys.DEVICE_ID] = updated.deviceId.trim()
            prefs[Keys.CHANNEL_ID] = updated.channelId.trim().ifEmpty { "0" }
            prefs[Keys.CLOUD_STREAM_ID] = updated.cloudStreamId.coerceIn(0, 1)
            prefs[Keys.CLOUD_MONTHLY_LIMIT_MB] = updated.cloudMonthlyLimitMb.coerceIn(100.0, 100_000.0)
            prefs[Keys.ENFORCE_CLOUD_QUOTA_CAP] = updated.enforceCloudQuotaCap
            prefs[Keys.AUTO_DOWNGRADE_SD_AT_PCT] = updated.autoDowngradeSdAtPct.coerceIn(25, 100)
            prefs[Keys.HLS_URL_CACHE_MINUTES] = updated.hlsUrlCacheMinutes.coerceIn(0, 30)
        }
    }

    suspend fun updateGuardConfig(transform: (GuardConfig) -> GuardConfig) {
        val current = getGuardConfigOnce()
        val updated = transform(current)
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.GUARD_ARMED] = updated.armed
            prefs[Keys.GUARD_WINDOW_MODE] = updated.windowMode.name
            prefs[Keys.GUARD_START_MIN] = updated.startMinuteOfDay
            prefs[Keys.GUARD_END_MIN] = updated.endMinuteOfDay
            prefs[Keys.GUARD_COUNTDOWN_MIN] = updated.countdownMinutes.coerceIn(1, 1440)
            prefs[Keys.GUARD_UNTIL_MIN] = updated.untilMinuteOfDay
            prefs[Keys.GUARD_ACTIVE_UNTIL_MS] = updated.activeUntilEpochMs
            prefs[Keys.GUARD_RTSP_SUBTYPE] = updated.guardRtspSubtype.coerceIn(0, 1)
            prefs[Keys.GUARD_SAMPLE_INTERVAL_MS] = updated.sampleIntervalMs.coerceIn(1000L, 10_000L)
            prefs[Keys.GUARD_COOLDOWN_SEC] = updated.cooldownSec.coerceIn(10, 300)
            prefs[Keys.GUARD_ALARM_ENABLED] = updated.alarmEnabled
            prefs[Keys.GUARD_ALARM_DURATION_SEC] = updated.alarmDurationSec.coerceIn(3, 30)
            prefs[Keys.GUARD_ALARM_VOLUME_PCT] = updated.alarmVolumePercent.coerceIn(10, 100)
            prefs[Keys.GUARD_VIBRATE_ENABLED] = updated.vibrateEnabled
            prefs[Keys.GUARD_AUTO_RECORD_EVIDENCE] = updated.autoRecordEvidence
            prefs[Keys.GUARD_EVIDENCE_DURATION_SEC] = updated.evidenceDurationSec.coerceIn(5, 30)
            prefs[Keys.GUARD_MAX_BACKOFF_SEC] = updated.maxReconnectBackoffSec.coerceIn(10, 120)
            prefs[Keys.GUARD_AI_COST_MODE] = updated.aiCostMode.name
            prefs[Keys.GUARD_MOTION_GATE_ENABLED] = updated.motionGateEnabled
            prefs[Keys.GUARD_MOTION_THRESHOLD_PCT] = updated.motionThresholdPct.coerceIn(0.5f, 15.0f)
            prefs[Keys.GUARD_STATIC_HEARTBEAT_SEC] = updated.staticHeartbeatSec.coerceIn(0, 300)
            prefs[Keys.GUARD_MAX_CLOUD_CALLS_DAY] = updated.maxCloudCallsPerDay.coerceIn(10, 5000)
            prefs[Keys.GUARD_MIN_CLOUD_VERIFY_SEC] = updated.minCloudVerifyIntervalSec.coerceIn(0, 180)
            prefs[Keys.GUARD_CLOUD_IMAGE_MAX_DIM] = updated.cloudImageMaxDimPx.coerceIn(256, 1280)
            prefs[Keys.GUARD_PRIMARY_MODEL] = if (updated.primaryCloudModel == "gemini-4-hydrogen") {
                "gemini-helium"
            } else {
                updated.primaryCloudModel
            }
            prefs[Keys.GUARD_CUSTOM_PROMPT] = updated.customAiPrompt.trim()
            prefs[Keys.GUARD_TIER1_COOLDOWN_MIN] = updated.tier1CooldownMinutes.coerceIn(1, 60)
            prefs[Keys.GUARD_MLKIT_CONFIDENCE] = updated.mlKitConfidenceThreshold.coerceIn(0.40f, 0.90f)
            prefs[Keys.GUARD_MLKIT_MIN_LANDMARKS] = updated.mlKitMinLandmarks.coerceIn(1, 6)
        }
    }

    suspend fun updatePhotosSyncConfig(transform: (PhotosSyncConfig) -> PhotosSyncConfig) {
        val current = getPhotosSyncConfigOnce()
        val updated = transform(current)
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.PHOTOS_AUTO_UPLOAD] = updated.autoUploadEnabled
            prefs[Keys.PHOTOS_DELETE_LOCAL] = updated.deleteLocalAfterUpload
            prefs[Keys.PHOTOS_ALBUM_TITLE] = updated.albumTitle.trim()
            prefs[Keys.PHOTOS_CACHED_ALBUM_ID] = updated.cachedAlbumId
            prefs[Keys.PHOTOS_CACHED_ALBUM_TITLE] = updated.cachedAlbumTitle
            prefs[Keys.PHOTOS_UPLOAD_WIFI_ONLY] = updated.uploadWifiOnly
        }
    }

    suspend fun updateSdAutoPullConfig(transform: (SdAutoPullConfig) -> SdAutoPullConfig) {
        val current = getSdAutoPullConfigOnce()
        val updated = transform(current)
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.SD_AUTO_ENABLED] = updated.enabled
            prefs[Keys.SD_AUTO_INTERVAL_MIN] = updated.intervalMinutes.coerceAtLeast(15L)
            prefs[Keys.SD_AUTO_SEGMENT_MIN] = updated.segmentMinutes.coerceAtLeast(1)
            prefs[Keys.SD_AUTO_DELAY_LAG_MIN] = updated.delayLagMinutes.coerceIn(1, 15)
            prefs[Keys.SD_AUTO_WIFI_ONLY] = updated.wifiOnly
            prefs[Keys.SD_AUTO_LAST_PULLED_END_MS] = updated.lastPulledEndEpochMs
            prefs[Keys.SD_AUTO_LAST_RUN_MS] = updated.lastRunTimestampMs
            prefs[Keys.SD_AUTO_LAST_SUMMARY] = updated.lastRunSummary
            prefs[Keys.SD_AUTO_LAST_SUCCESS] = updated.lastRunSuccess
        }
    }

    suspend fun addCloudMbUsed(deltaMb: Double) {
        if (deltaMb <= 0.0) return
        val currentMonth = YearMonth.now().toString()
        context.appSettingsDataStore.edit { prefs ->
            val storedMonth = prefs[Keys.QUOTA_MONTH_KEY] ?: currentMonth
            val prev = if (storedMonth == currentMonth) (prefs[Keys.QUOTA_MB_USED] ?: 0.0) else 0.0
            prefs[Keys.QUOTA_MONTH_KEY] = currentMonth
            prefs[Keys.QUOTA_MB_USED] = prev + deltaMb
        }
    }

    suspend fun resetCloudQuota() {
        val currentMonth = YearMonth.now().toString()
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.QUOTA_MONTH_KEY] = currentMonth
            prefs[Keys.QUOTA_MB_USED] = 0.0
        }
    }

    suspend fun saveCloudToken(token: String, expireAtEpochMs: Long) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.CLOUD_TOKEN] = token
            prefs[Keys.CLOUD_TOKEN_EXPIRE_MS] = expireAtEpochMs
        }
    }

    suspend fun incrementAiCallsToday(timestampMs: Long = System.currentTimeMillis()) {
        val currentDay = LocalDate.now().toString()
        context.appSettingsDataStore.edit { prefs ->
            val storedDay = prefs[Keys.AI_DATE_KEY] ?: currentDay
            val sameDay = storedDay == currentDay
            val prevCalls = if (sameDay) (prefs[Keys.AI_CALLS_TODAY] ?: 0) else 0
            prefs[Keys.AI_DATE_KEY] = currentDay
            prefs[Keys.AI_CALLS_TODAY] = prevCalls + 1
            prefs[Keys.LAST_CLOUD_VERIFY_MS] = timestampMs
            if (!sameDay) {
                prefs[Keys.AI_CALLS_SAVED_TODAY] = 0
                prefs[Keys.MOTION_SKIPPED_TODAY] = 0
                prefs[Keys.MLKIT_CLEARED_TODAY] = 0
            }
        }
    }

    suspend fun recordLocalCostSaving(skippedByMotion: Boolean, clearedByMlKit: Boolean) {
        val currentDay = LocalDate.now().toString()
        context.appSettingsDataStore.edit { prefs ->
            val storedDay = prefs[Keys.AI_DATE_KEY] ?: currentDay
            val sameDay = storedDay == currentDay
            val prevSaved = if (sameDay) (prefs[Keys.AI_CALLS_SAVED_TODAY] ?: 0) else 0
            val prevMotion = if (sameDay) (prefs[Keys.MOTION_SKIPPED_TODAY] ?: 0) else 0
            val prevMlKit = if (sameDay) (prefs[Keys.MLKIT_CLEARED_TODAY] ?: 0) else 0
            if (!sameDay) {
                prefs[Keys.AI_CALLS_TODAY] = 0
            }
            prefs[Keys.AI_DATE_KEY] = currentDay
            prefs[Keys.AI_CALLS_SAVED_TODAY] = prevSaved + 1
            if (skippedByMotion) prefs[Keys.MOTION_SKIPPED_TODAY] = prevMotion + 1
            if (clearedByMlKit) prefs[Keys.MLKIT_CLEARED_TODAY] = prevMlKit + 1
        }
    }

    suspend fun setTier1CooldownUntil(epochMs: Long) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.TIER1_COOLDOWN_UNTIL_MS] = epochMs
        }
    }

    private fun sanitizePathSegment(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_-]"), "")
        return cleaned.ifBlank { fallback }
    }

    private fun sanitizePrefix(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_-]"), "")
        return cleaned.ifBlank { fallback }
    }
}
