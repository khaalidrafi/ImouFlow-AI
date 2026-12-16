package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardWindowMode
import com.example.model.QuotaAndAiState
import com.example.model.RoutingMode
import com.example.model.ScheduleInterval
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appSettingsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "imou_clip_sync_prefs")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val CAMERA_IP = stringPreferencesKey("camera_ip")
        val RTSP_PORT = intPreferencesKey("rtsp_port")
        val SAFETY_CODE = stringPreferencesKey("safety_code")
        val STREAM_SUBTYPE = intPreferencesKey("stream_subtype")
        val CLIP_DURATION_SEC = intPreferencesKey("clip_duration_sec")
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val SCHEDULE_INTERVAL = stringPreferencesKey("schedule_interval")
        val API_HOST = stringPreferencesKey("api_host")
        val APP_ID = stringPreferencesKey("app_id")
        val APP_SECRET = stringPreferencesKey("app_secret")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val CHANNEL_ID = stringPreferencesKey("channel_id")
        val CLOUD_STREAM_ID = intPreferencesKey("cloud_stream_id")

        val GUARD_ARMED = booleanPreferencesKey("guard_armed")
        val GUARD_WINDOW_MODE = stringPreferencesKey("guard_window_mode")
        val GUARD_START_MIN = intPreferencesKey("guard_start_min")
        val GUARD_END_MIN = intPreferencesKey("guard_end_min")
        val GUARD_COUNTDOWN_MIN = intPreferencesKey("guard_countdown_min")
        val GUARD_UNTIL_MIN = intPreferencesKey("guard_until_min")
        val GUARD_ACTIVE_UNTIL_MS = longPreferencesKey("guard_active_until_ms")
        val GUARD_SAMPLE_INTERVAL_MS = longPreferencesKey("guard_sample_interval_ms")
        val GUARD_COOLDOWN_SEC = intPreferencesKey("guard_cooldown_sec")
        val GUARD_ALARM_ENABLED = booleanPreferencesKey("guard_alarm_enabled")
        val GUARD_CLOUD_AI_FIRST = booleanPreferencesKey("guard_cloud_ai_first")

        val QUOTA_MONTH_KEY = stringPreferencesKey("quota_month_key")
        val QUOTA_MB_USED = doublePreferencesKey("quota_mb_used")
        val CLOUD_TOKEN = stringPreferencesKey("cloud_token")
        val CLOUD_TOKEN_EXPIRE_MS = longPreferencesKey("cloud_token_expire_ms")
        val AI_DATE_KEY = stringPreferencesKey("ai_date_key")
        val AI_CALLS_TODAY = intPreferencesKey("ai_calls_today")
        val TIER1_COOLDOWN_UNTIL_MS = longPreferencesKey("tier1_cooldown_until_ms")
    }

    val cameraSettings: Flow<CameraSettings> = context.appSettingsDataStore.data.map { prefs ->
        CameraSettings(
            cameraIp = prefs[Keys.CAMERA_IP] ?: "192.168.1.100",
            rtspPort = prefs[Keys.RTSP_PORT] ?: 554,
            safetyCode = prefs[Keys.SAFETY_CODE] ?: "",
            streamSubtype = prefs[Keys.STREAM_SUBTYPE] ?: 0,
            clipDurationSec = (prefs[Keys.CLIP_DURATION_SEC] ?: 15).coerceIn(5, 30),
            routingMode = prefs[Keys.ROUTING_MODE]?.let {
                runCatching { RoutingMode.valueOf(it) }.getOrNull()
            } ?: RoutingMode.AUTO,
            scheduleInterval = prefs[Keys.SCHEDULE_INTERVAL]?.let {
                runCatching { ScheduleInterval.valueOf(it) }.getOrNull()
            } ?: ScheduleInterval.OFF,
            apiHost = prefs[Keys.API_HOST] ?: "https://openapi-sg.easy4ip.com/openapi",
            appId = prefs[Keys.APP_ID] ?: "",
            appSecret = prefs[Keys.APP_SECRET] ?: "",
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
            channelId = prefs[Keys.CHANNEL_ID] ?: "0",
            cloudStreamId = prefs[Keys.CLOUD_STREAM_ID] ?: 1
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
            countdownMinutes = (prefs[Keys.GUARD_COUNTDOWN_MIN] ?: 60).coerceIn(5, 720),
            untilMinuteOfDay = prefs[Keys.GUARD_UNTIL_MIN] ?: (7 * 60),
            activeUntilEpochMs = prefs[Keys.GUARD_ACTIVE_UNTIL_MS] ?: 0L,
            sampleIntervalMs = (prefs[Keys.GUARD_SAMPLE_INTERVAL_MS] ?: 1500L).coerceIn(1000L, 5000L),
            cooldownSec = (prefs[Keys.GUARD_COOLDOWN_SEC] ?: 60).coerceIn(15, 300),
            alarmEnabled = prefs[Keys.GUARD_ALARM_ENABLED] ?: true,
            cloudAiFirst = prefs[Keys.GUARD_CLOUD_AI_FIRST] ?: true
        )
    }

    val quotaAndAiState: Flow<QuotaAndAiState> = context.appSettingsDataStore.data.map { prefs ->
        val currentMonth = YearMonth.now().toString()
        val storedMonth = prefs[Keys.QUOTA_MONTH_KEY] ?: currentMonth
        val currentDay = LocalDate.now().toString()
        val storedDay = prefs[Keys.AI_DATE_KEY] ?: currentDay

        QuotaAndAiState(
            monthKey = currentMonth,
            cloudMbUsed = if (storedMonth == currentMonth) (prefs[Keys.QUOTA_MB_USED] ?: 0.0) else 0.0,
            cachedToken = prefs[Keys.CLOUD_TOKEN] ?: "",
            tokenExpireEpochMs = prefs[Keys.CLOUD_TOKEN_EXPIRE_MS] ?: 0L,
            aiDateKey = currentDay,
            aiCallsToday = if (storedDay == currentDay) (prefs[Keys.AI_CALLS_TODAY] ?: 0) else 0,
            tier1CooldownUntilMs = prefs[Keys.TIER1_COOLDOWN_UNTIL_MS] ?: 0L
        )
    }

    suspend fun getCameraSettingsOnce(): CameraSettings = cameraSettings.first()
    suspend fun getGuardConfigOnce(): GuardConfig = guardConfig.first()
    suspend fun getQuotaAndAiOnce(): QuotaAndAiState = quotaAndAiState.first()

    suspend fun updateCameraSettings(transform: (CameraSettings) -> CameraSettings) {
        val current = getCameraSettingsOnce()
        val updated = transform(current)
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.CAMERA_IP] = updated.cameraIp.trim()
            prefs[Keys.RTSP_PORT] = updated.rtspPort.coerceIn(1, 65535)
            prefs[Keys.SAFETY_CODE] = updated.safetyCode
            prefs[Keys.STREAM_SUBTYPE] = updated.streamSubtype.coerceIn(0, 1)
            prefs[Keys.CLIP_DURATION_SEC] = updated.clipDurationSec.coerceIn(5, 30)
            prefs[Keys.ROUTING_MODE] = updated.routingMode.name
            prefs[Keys.SCHEDULE_INTERVAL] = updated.scheduleInterval.name
            prefs[Keys.API_HOST] = updated.apiHost.trim().trimEnd('/')
            prefs[Keys.APP_ID] = updated.appId.trim()
            prefs[Keys.APP_SECRET] = updated.appSecret.trim()
            prefs[Keys.DEVICE_ID] = updated.deviceId.trim()
            prefs[Keys.CHANNEL_ID] = updated.channelId.trim().ifEmpty { "0" }
            prefs[Keys.CLOUD_STREAM_ID] = updated.cloudStreamId.coerceIn(0, 1)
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
            prefs[Keys.GUARD_COUNTDOWN_MIN] = updated.countdownMinutes
            prefs[Keys.GUARD_UNTIL_MIN] = updated.untilMinuteOfDay
            prefs[Keys.GUARD_ACTIVE_UNTIL_MS] = updated.activeUntilEpochMs
            prefs[Keys.GUARD_SAMPLE_INTERVAL_MS] = updated.sampleIntervalMs
            prefs[Keys.GUARD_COOLDOWN_SEC] = updated.cooldownSec
            prefs[Keys.GUARD_ALARM_ENABLED] = updated.alarmEnabled
            prefs[Keys.GUARD_CLOUD_AI_FIRST] = updated.cloudAiFirst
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

    suspend fun incrementAiCallsToday() {
        val currentDay = LocalDate.now().toString()
        context.appSettingsDataStore.edit { prefs ->
            val storedDay = prefs[Keys.AI_DATE_KEY] ?: currentDay
            val prev = if (storedDay == currentDay) (prefs[Keys.AI_CALLS_TODAY] ?: 0) else 0
            prefs[Keys.AI_DATE_KEY] = currentDay
            prefs[Keys.AI_CALLS_TODAY] = prev + 1
        }
    }

    suspend fun setTier1CooldownUntil(epochMs: Long) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[Keys.TIER1_COOLDOWN_UNTIL_MS] = epochMs
        }
    }
}
