package com.example.imou

import com.example.data.local.SettingsRepository
import com.example.guard.CostEngineeringEngine
import com.example.guard.ImouStreamPlan
import com.example.model.CameraSettings
import com.example.model.SdRecordSegment
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class ImouApiException(message: String, val code: String? = null) : Exception(message)

private data class CachedHlsEntry(
    val url: String,
    val expiresAtEpochMs: Long
)

class ImouOpenApiClient(
    private val settingsRepository: SettingsRepository
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val hlsUrlCache = ConcurrentHashMap<String, CachedHlsEntry>()

    companion object {
        fun computeSignature(time: Long, nonce: String, appSecret: String): String {
            val raw = "time:$time,nonce:$nonce,appSecret:$appSecret"
            val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.lowercase()
        }
    }

    fun clearHlsCache() {
        hlsUrlCache.clear()
    }

    suspend fun fetchAccessToken(settings: CameraSettings, forceRefresh: Boolean = false): String {
        if (settings.appId.isBlank() || settings.appSecret.isBlank()) {
            throw ImouApiException("Imou AppId and AppSecret are required in Settings.")
        }

        val quota = settingsRepository.getQuotaAndAiOnce()
        val now = System.currentTimeMillis()
        if (!forceRefresh && quota.cachedToken.isNotBlank() && quota.tokenExpireEpochMs > now + 60_000L) {
            return quota.cachedToken
        }

        val data = postSigned(
            apiHost = settings.apiHost,
            endpoint = "accessToken",
            appId = settings.appId,
            appSecret = settings.appSecret,
            params = buildJsonObject {}
        )

        val token = data["accessToken"]?.jsonPrimitive?.contentOrNull
            ?: throw ImouApiException("Imou accessToken missing in response.")
        val expireSec = data["expireTime"]?.jsonPrimitive?.longOrNull ?: 259200L
        settingsRepository.saveCloudToken(token, now + (expireSec * 1000L))
        return token
    }

    suspend fun getLiveHlsUrl(settings: CameraSettings): String {
        if (settings.deviceId.isBlank()) {
            throw ImouApiException("Imou Device Serial (deviceId) is required in Settings.")
        }

        val quota = settingsRepository.getQuotaAndAiOnce()
        val streamPlan = when (val plan = CostEngineeringEngine.resolveImouCloudStreamPlan(settings, quota)) {
            is ImouStreamPlan.BlockedByQuota -> throw ImouApiException(plan.reason, code = "QUOTA_CAP")
            is ImouStreamPlan.Allowed -> plan
        }

        val effectiveStreamId = streamPlan.effectiveStreamId
        val cacheKey = "${settings.deviceId.trim()}_${settings.channelId.ifBlank { "0" }}_$effectiveStreamId"
        val cacheTtlMs = settings.hlsUrlCacheMinutes.coerceIn(0, 30) * 60_000L
        val now = System.currentTimeMillis()
        if (cacheTtlMs > 0L) {
            val cached = hlsUrlCache[cacheKey]
            if (cached != null && cached.expiresAtEpochMs > now) {
                return cached.url
            }
        }

        val token = fetchAccessToken(settings)
        val liveParams = buildJsonObject {
            put("token", token)
            put("deviceId", settings.deviceId)
            put("channelId", settings.channelId.ifBlank { "0" })
            put("streamId", effectiveStreamId)
        }

        val data = try {
            postSigned(settings.apiHost, "getLiveStreamInfo", settings.appId, settings.appSecret, liveParams)
        } catch (e: ImouApiException) {
            if (e.code in setOf("LV1001", "OP1009", "SN1001", "20001") ||
                e.message.orEmpty().contains("not bound", ignoreCase = true) ||
                e.message.orEmpty().contains("no live", ignoreCase = true)
            ) {
                postSigned(
                    settings.apiHost,
                    "bindDeviceLive",
                    settings.appId,
                    settings.appSecret,
                    buildJsonObject {
                        put("token", token)
                        put("deviceId", settings.deviceId)
                        put("channelId", settings.channelId.ifBlank { "0" })
                        put("streamId", effectiveStreamId)
                    }
                )
            } else {
                throw e
            }
        }

        val resolvedUrl = extractHlsUrl(data) ?: run {
            val boundData = postSigned(
                settings.apiHost,
                "bindDeviceLive",
                settings.appId,
                settings.appSecret,
                buildJsonObject {
                    put("token", token)
                    put("deviceId", settings.deviceId)
                    put("channelId", settings.channelId.ifBlank { "0" })
                    put("streamId", effectiveStreamId)
                }
            )
            extractHlsUrl(boundData)
        } ?: throw ImouApiException("No HLS (.m3u8) URL returned for streamId=$effectiveStreamId.")

        if (cacheTtlMs > 0L) {
            hlsUrlCache[cacheKey] = CachedHlsEntry(resolvedUrl, now + cacheTtlMs)
        }
        return resolvedUrl
    }

    suspend fun queryLocalRecords(
        settings: CameraSettings,
        beginTime: String,
        endTime: String
    ): List<SdRecordSegment> {
        if (settings.deviceId.isBlank()) {
            throw ImouApiException("Imou Device Serial (deviceId) is required in Settings.")
        }
        val token = fetchAccessToken(settings)
        val data = postSigned(
            apiHost = settings.apiHost,
            endpoint = "queryLocalRecords",
            appId = settings.appId,
            appSecret = settings.appSecret,
            params = buildJsonObject {
                put("token", token)
                put("deviceId", settings.deviceId)
                put("channelId", settings.channelId.ifBlank { "0" })
                put("beginTime", beginTime)
                put("endTime", endTime)
                put("type", "All")
                put("queryRange", "1-50")
            }
        )

        val records = data["records"]?.jsonArray ?: return emptyList()
        return records.mapNotNull { element ->
            val obj = element.jsonObject
            val bTime = obj["beginTime"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val eTime = obj["endTime"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val id = obj["recordId"]?.jsonPrimitive?.contentOrNull ?: "$bTime-$eTime"
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "Normal"
            val fileLength = obj["fileLength"]?.jsonPrimitive?.longOrNull ?: 0L
            SdRecordSegment(
                recordId = id,
                beginTime = bTime,
                endTime = eTime,
                type = type,
                sizeKb = if (fileLength > 0L) fileLength / 1024L else 0L
            )
        }
    }

    private fun extractHlsUrl(data: JsonObject): String? {
        val streams = data["streams"]?.jsonArray ?: return data["hls"]?.jsonPrimitive?.contentOrNull
        for (item in streams) {
            val hls = item.jsonObject["hls"]?.jsonPrimitive?.contentOrNull
            if (!hls.isNullOrBlank()) return hls
        }
        return null
    }

    private suspend fun postSigned(
        apiHost: String,
        endpoint: String,
        appId: String,
        appSecret: String,
        params: JsonObject
    ): JsonObject = withContext(Dispatchers.IO) {
        val time = System.currentTimeMillis() / 1000L
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val sign = computeSignature(time, nonce, appSecret)
        val requestId = UUID.randomUUID().toString()

        val payload = buildJsonObject {
            put("system", buildJsonObject {
                put("ver", "1.0")
                put("sign", sign)
                put("appId", appId)
                put("time", time)
                put("nonce", nonce)
            })
            put("params", params)
            put("id", requestId)
        }

        val cleanHost = apiHost.trim().trimEnd('/')
        val url = "$cleanHost/$endpoint"
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ImouApiException("Imou HTTP ${response.code}: ${bodyStr.take(180)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val result = root["result"]?.jsonObject
                ?: throw ImouApiException("Malformed Imou response: missing 'result'.")
            val code = result["code"]?.jsonPrimitive?.contentOrNull ?: "UNKNOWN"
            val msg = result["msg"]?.jsonPrimitive?.contentOrNull ?: "Unknown Imou API error"
            if (code != "0") {
                throw ImouApiException("Imou API ($code): $msg", code = code)
            }
            result["data"]?.jsonObject ?: buildJsonObject {}
        }
    }
}
