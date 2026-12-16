package com.example.guard

import android.graphics.Bitmap
import android.util.Log
import com.example.data.local.SettingsRepository
import com.example.model.AiTier
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

data class AiAnalysisResult(
    val personDetected: Boolean,
    val suspicious: Boolean,
    val summary: String,
    val tierUsed: AiTier
)

class HybridAiAnalyzer(
    private val settingsRepository: SettingsRepository
) {
    companion object {
        private const val TAG = "HybridAiAnalyzer"
        private const val PRIMARY_TIMEOUT_MS = 12_000L
        private const val FALLBACK_CLOUD_TIMEOUT_MS = 10_000L
        private const val TIER1_RATE_LIMIT_COOLDOWN_MS = 10 * 60_000L // 10 minutes before probing Tier 1 again
        private const val TIER1_NETWORK_COOLDOWN_MS = 90_000L         // 90 seconds on transient error
        private const val POSE_CONFIDENCE_THRESHOLD = 0.6f
    }

    private val detectionSchema = Schema.obj(
        properties = mapOf(
            "person_detected" to Schema.boolean(description = "True if any human or silhouette is visible."),
            "suspicious" to Schema.boolean(description = "True if an intruder, prowler, or unauthorized person activity is seen."),
            "summary" to Schema.string(description = "Concise one-sentence security observation.")
        )
    )

    private fun buildModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = detectionSchema
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryCloudModel by lazy {
        buildModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackCloudModel by lazy {
        buildModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private val poseDetector: PoseDetector by lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
                .build()
        )
    }

    suspend fun analyzeFrame(bitmap: Bitmap, cloudAiFirst: Boolean): AiAnalysisResult {
        val quotaState = settingsRepository.getQuotaAndAiOnce()
        val now = System.currentTimeMillis()
        val tier1Available = cloudAiFirst && now >= quotaState.tier1CooldownUntilMs

        if (tier1Available) {
            try {
                return analyzeWithCloudGemini(bitmap)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val cooldownMs = if (isRateLimitOrQuotaError(e)) {
                    TIER1_RATE_LIMIT_COOLDOWN_MS
                } else {
                    TIER1_NETWORK_COOLDOWN_MS
                }
                Log.w(TAG, "Tier 1 Cloud Multimodal failed (${e.message}); switching to ML Kit Pose fallback for ${cooldownMs / 1000}s")
                settingsRepository.setTier1CooldownUntil(now + cooldownMs)
            }
        }

        return analyzeWithMlKitPose(bitmap)
    }

    private suspend fun analyzeWithCloudGemini(bitmap: Bitmap): AiAnalysisResult {
        val prompt = content {
            image(bitmap)
            text(
                "You are an anti-theft security camera analyzer monitoring a home/property frame. " +
                    "Inspect the image for any person or suspicious activity (intrusion, loitering, tampering). " +
                    "Return JSON with person_detected, suspicious, and a short summary."
            )
        }

        settingsRepository.incrementAiCallsToday()

        var usedTier = AiTier.GEMINI_CLOUD
        val jsonText = try {
            withTimeout(PRIMARY_TIMEOUT_MS) {
                val buf = StringBuilder()
                primaryCloudModel.generateContentStream(prompt).collect { chunk ->
                    buf.append(chunk.text.orEmpty())
                }
                buf.toString()
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            usedTier = AiTier.GEMINI_FALLBACK_CLOUD
            withTimeout(FALLBACK_CLOUD_TIMEOUT_MS) {
                val buf = StringBuilder()
                fallbackCloudModel.generateContentStream(prompt).collect { chunk ->
                    buf.append(chunk.text.orEmpty())
                }
                buf.toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientOrQuota(e)) throw e
            // If primary hit 429/transient, try fast fallback once before dropping to Tier 2 ML Kit
            usedTier = AiTier.GEMINI_FALLBACK_CLOUD
            withTimeout(FALLBACK_CLOUD_TIMEOUT_MS) {
                val buf = StringBuilder()
                fallbackCloudModel.generateContentStream(prompt).collect { chunk ->
                    buf.append(chunk.text.orEmpty())
                }
                buf.toString()
            }
        }

        if (jsonText.isBlank()) {
            throw IllegalStateException("Gemini returned empty JSON.")
        }

        val obj = JSONObject(jsonText)
        val personDetected = obj.optBoolean("person_detected", false)
        val suspicious = obj.optBoolean("suspicious", personDetected)
        val summary = obj.optString("summary", if (personDetected) "Person detected in frame." else "Clear.")

        return AiAnalysisResult(
            personDetected = personDetected,
            suspicious = suspicious,
            summary = summary,
            tierUsed = usedTier
        )
    }

    private suspend fun analyzeWithMlKitPose(bitmap: Bitmap): AiAnalysisResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        val pose = suspendCancellableCoroutine { cont ->
            poseDetector.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { exc ->
                    if (cont.isActive) cont.resumeWithException(exc)
                }
        }

        val keyTypes = listOf(
            PoseLandmark.NOSE,
            PoseLandmark.LEFT_SHOULDER,
            PoseLandmark.RIGHT_SHOULDER,
            PoseLandmark.LEFT_ELBOW,
            PoseLandmark.RIGHT_ELBOW,
            PoseLandmark.LEFT_HIP,
            PoseLandmark.RIGHT_HIP,
            PoseLandmark.LEFT_KNEE,
            PoseLandmark.RIGHT_KNEE
        )

        var confidentCount = 0
        var maxConfidence = 0f
        for (type in keyTypes) {
            val landmark = pose.getPoseLandmark(type) ?: continue
            if (landmark.inFrameLikelihood >= POSE_CONFIDENCE_THRESHOLD) {
                confidentCount++
                if (landmark.inFrameLikelihood > maxConfidence) {
                    maxConfidence = landmark.inFrameLikelihood
                }
            }
        }

        val detected = confidentCount >= 2
        val pct = (maxConfidence * 100f).toInt().coerceIn(0, 100)
        val summary = if (detected) {
            "On-device ML Kit detected person ($confidentCount landmarks >= 60%, peak $pct%)."
        } else {
            "On-device ML Kit scan clear (no human pose >= 60%)."
        }

        return AiAnalysisResult(
            personDetected = detected,
            suspicious = detected,
            summary = summary,
            tierUsed = AiTier.MLKIT_ON_DEVICE
        )
    }

    private fun isRateLimitOrQuotaError(e: Exception): Boolean {
        if (e is QuotaExceededException) return true
        val msg = e.message.orEmpty().lowercase()
        return "429" in msg || "quota" in msg || "resource_exhausted" in msg || "rate limit" in msg
    }

    private fun isTransientOrQuota(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException || e is ServerException) {
            return true
        }
        val msg = e.message.orEmpty().lowercase()
        return "429" in msg || "503" in msg || "timeout" in msg || "quota" in msg
    }

    fun close() {
        runCatching { poseDetector.close() }
    }
}
