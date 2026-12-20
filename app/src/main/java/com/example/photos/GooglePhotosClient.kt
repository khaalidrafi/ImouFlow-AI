package com.example.photos

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.data.local.ClipHistoryRepository
import com.example.data.local.SettingsRepository
import com.example.media.LocalDeleteResult
import com.example.media.MediaStoreClipSaver
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source

class PhotosConsentRequiredException(val intentSender: IntentSender) :
    Exception("Google Photos authorization requires user consent.")

class PhotosApiException(message: String) : Exception(message)

data class PhotosUploadOutcome(
    val mediaItemId: String,
    val productUrl: String,
    val localDeleteResult: LocalDeleteResult?
)

class GooglePhotosClient(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val clipHistoryRepository: ClipHistoryRepository,
    private val mediaStoreClipSaver: MediaStoreClipSaver
) {
    companion object {
        private const val TAG = "GooglePhotosClient"
        const val SCOPE_PHOTOS_APPEND = "https://www.googleapis.com/auth/photoslibrary.appendonly"
        private const val UPLOADS_ENDPOINT = "https://photoslibrary.googleapis.com/v1/uploads"
        private const val ALBUMS_ENDPOINT = "https://photoslibrary.googleapis.com/v1/albums"
        private const val BATCH_CREATE_ENDPOINT = "https://photoslibrary.googleapis.com/v1/mediaItems:batchCreate"
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun buildAuthorizationRequest(): AuthorizationRequest {
        return AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE_PHOTOS_APPEND)))
            .build()
    }

    fun extractTokenFromIntent(data: Intent?): String {
        val result = Identity.getAuthorizationClient(context)
            .getAuthorizationResultFromIntent(data)
        return result.accessToken
            ?: throw PhotosApiException("Google Photos OAuth did not return an access token.")
    }

    fun diagnoseConsentFailure(resultCode: Int, data: Intent?): String {
        if (data != null) {
            try {
                Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            } catch (e: ApiException) {
                val statusName = CommonStatusCodes.getStatusCodeString(e.statusCode)
                Log.w(TAG, "Photos OAuth failed: resultCode=$resultCode, status=${e.statusCode} ($statusName)", e)
                return when (e.statusCode) {
                    CommonStatusCodes.DEVELOPER_ERROR ->
                        "Google Photos OAuth error 10 (DEVELOPER_ERROR): APK signing SHA-1 or package name doesn't match the OAuth client."
                    12500 ->
                        "Google Photos OAuth error 12500 (SIGN_IN_FAILED): Verify this Google account is added as a Test User and Photos Library API is enabled."
                    12501 ->
                        "Google Photos authorization cancelled (code 12501). If you selected an account and it closed immediately, check the APK's SHA-1 fingerprint and OAuth Test User list."
                    CommonStatusCodes.NETWORK_ERROR ->
                        "Google Photos OAuth network error (${e.statusCode}). Check internet connectivity and try again."
                    CommonStatusCodes.API_NOT_CONNECTED ->
                        "Google Photos API unavailable (code ${e.statusCode}). Ensure Google Play services is updated and Photos Library API is enabled."
                    else ->
                        "Google Photos OAuth failed (code ${e.statusCode}: $statusName). Check APK SHA-1, OAuth Test Users, and Photos Library API."
                }
            } catch (e: Exception) {
                Log.w(TAG, "Photos OAuth unexpected error: resultCode=$resultCode", e)
                return "Google Photos authorization failed (result $resultCode): ${e.localizedMessage ?: e.javaClass.simpleName}"
            }
        }

        val codeLabel = when (resultCode) {
            Activity.RESULT_CANCELED -> "RESULT_CANCELED (0)"
            Activity.RESULT_OK -> "RESULT_OK (-1)"
            else -> "code $resultCode"
        }
        Log.w(TAG, "Photos OAuth returned no intent data ($codeLabel)")
        return "Google Photos authorization did not complete ($codeLabel). If it closed right after picking your account, check: (1) APK signing SHA-1 matches the OAuth client, (2) your account is an OAuth Test User, and (3) Google Photos Library API is enabled."
    }

    suspend fun requestAccessToken(): String = suspendCancellableCoroutine { cont ->
        Identity.getAuthorizationClient(context)
            .authorize(buildAuthorizationRequest())
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val sender = result.pendingIntent?.intentSender
                    if (sender != null) {
                        if (cont.isActive) cont.resumeWithException(PhotosConsentRequiredException(sender))
                    } else {
                        if (cont.isActive) cont.resumeWithException(PhotosApiException("Missing OAuth consent PendingIntent."))
                    }
                } else {
                    val token = result.accessToken
                    if (!token.isNullOrBlank()) {
                        if (cont.isActive) cont.resume(token)
                    } else {
                        if (cont.isActive) cont.resumeWithException(PhotosApiException("Empty OAuth access token."))
                    }
                }
            }
            .addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }
    }

    suspend fun isAuthorizedSilently(): Boolean {
        return try {
            requestAccessToken().isNotBlank()
        } catch (_: Exception) {
            false
        }
    }

    suspend fun uploadClipById(
        clipId: Long,
        forceDeleteLocalAfter: Boolean? = null,
        tokenOverride: String? = null
    ): PhotosUploadOutcome = withContext(Dispatchers.IO) {
        val clip = clipHistoryRepository.getClipById(clipId)
            ?: throw PhotosApiException("Clip record #$clipId not found.")
        if (clip.localDeleted) {
            throw PhotosApiException("Local file was already deleted from device.")
        }

        val syncCfg = settingsRepository.getPhotosSyncConfigOnce()
        if (syncCfg.uploadWifiOnly && !isUnmeteredNetwork()) {
            throw PhotosApiException("Wi-Fi only upload is enabled; waiting for unmetered Wi-Fi.")
        }

        val accessToken = tokenOverride ?: requestAccessToken()
        val uri = Uri.parse(clip.mediaStoreUri)
        val uploadToken = uploadRawBytes(uri, accessToken)

        val albumId = if (syncCfg.albumTitle.isNotBlank()) {
            ensureAlbum(accessToken, syncCfg.albumTitle, syncCfg.cachedAlbumId, syncCfg.cachedAlbumTitle)
        } else {
            ""
        }

        val (mediaId, productUrl) = batchCreateMediaItem(
            accessToken = accessToken,
            uploadToken = uploadToken,
            filename = clip.filename,
            description = buildString {
                append("Imou AI Police • ")
                append(clip.sourceMode)
                if (clip.summary.isNotBlank()) {
                    append(" • ")
                    append(clip.summary)
                }
            }.take(900),
            albumId = albumId
        )

        val shouldDelete = forceDeleteLocalAfter ?: syncCfg.deleteLocalAfterUpload
        val deleteResult = if (shouldDelete) {
            mediaStoreClipSaver.deleteLocalMedia(clip.mediaStoreUri)
        } else {
            null
        }
        val deletedOk = deleteResult is LocalDeleteResult.Deleted

        clipHistoryRepository.markPhotosUploaded(
            id = clip.id,
            mediaId = mediaId,
            productUrl = productUrl,
            localDeleted = deletedOk
        )

        PhotosUploadOutcome(
            mediaItemId = mediaId,
            productUrl = productUrl,
            localDeleteResult = deleteResult
        )
    }

    private fun uploadRawBytes(uri: Uri, accessToken: String): String {
        val resolver = context.contentResolver
        val fileSize = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getLong(idx) else -1L
        } ?: -1L

        val streamingBody = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = fileSize
            override fun writeTo(sink: BufferedSink) {
                val input = resolver.openInputStream(uri)
                    ?: throw IOException("Unable to open local MP4 stream for Google Photos upload.")
                input.use { stream ->
                    stream.source().use { source ->
                        sink.writeAll(source)
                    }
                }
            }
        }

        val request = Request.Builder()
            .url(UPLOADS_ENDPOINT)
            .addHeader("Authorization", "Bearer $accessToken")
            .addHeader("Content-type", "application/octet-stream")
            .addHeader("X-Goog-Upload-Content-Type", "video/mp4")
            .addHeader("X-Goog-Upload-Protocol", "raw")
            .post(streamingBody)
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) {
                throw PhotosApiException("Google Photos upload failed (HTTP ${response.code}): ${body.take(180)}")
            }
            return body.trim()
        }
    }

    private suspend fun ensureAlbum(
        accessToken: String,
        albumTitle: String,
        cachedId: String,
        cachedTitle: String
    ): String {
        if (cachedId.isNotBlank() && cachedTitle == albumTitle) {
            return cachedId
        }
        val payload = buildJsonObject {
            put("album", buildJsonObject {
                put("title", albumTitle)
            })
        }
        val request = Request.Builder()
            .url(ALBUMS_ENDPOINT)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                // Non-fatal: fall back to library root if album creation is rejected
                return ""
            }
            val albumId = json.parseToJsonElement(body).jsonObject["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (albumId.isNotBlank()) {
                settingsRepository.updatePhotosSyncConfig {
                    it.copy(cachedAlbumId = albumId, cachedAlbumTitle = albumTitle)
                }
            }
            return albumId
        }
    }

    private fun batchCreateMediaItem(
        accessToken: String,
        uploadToken: String,
        filename: String,
        description: String,
        albumId: String
    ): Pair<String, String> {
        val payload = buildJsonObject {
            if (albumId.isNotBlank()) {
                put("albumId", albumId)
            }
            put("newMediaItems", buildJsonArray {
                add(buildJsonObject {
                    put("description", description)
                    put("simpleMediaItem", buildJsonObject {
                        put("fileName", filename)
                        put("uploadToken", uploadToken)
                    })
                })
            })
        }

        val request = Request.Builder()
            .url(BATCH_CREATE_ENDPOINT)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw PhotosApiException("Google Photos batchCreate failed (HTTP ${response.code}): ${body.take(200)}")
            }
            val root = json.parseToJsonElement(body).jsonObject
            val results = root["newMediaItemResults"]?.jsonArray
                ?: throw PhotosApiException("Missing newMediaItemResults in Google Photos response.")
            val first = results.firstOrNull()?.jsonObject
                ?: throw PhotosApiException("Empty newMediaItemResults in Google Photos response.")
            val status = first["status"]?.jsonObject
            val statusCode = status?.get("code")?.jsonPrimitive?.intOrNull ?: 0
            if (statusCode != 0) {
                val msg = status?.get("message")?.jsonPrimitive?.contentOrNull ?: "Code $statusCode"
                throw PhotosApiException("Google Photos rejected media item: $msg")
            }
            val item = first["mediaItem"]?.jsonObject
            val id = item?.get("id")?.jsonPrimitive?.contentOrNull ?: ""
            val url = item?.get("productUrl")?.jsonPrimitive?.contentOrNull ?: ""
            return id to url
        }
    }

    private fun isUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
