package com.example.guard

import android.graphics.Bitmap
import android.util.Log
import com.example.data.local.SettingsRepository
import com.example.model.AiCostMode
import com.example.model.AiTier
import com.example.model.GuardConfig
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
    val tierUsed: AiTier,
    val motionPct: Float = 0f,
    val savedCloudCall: Boolean = false
)

private data class MlKitScan(
    val confidentCount: Int,
    val maxConfidence: Float,
    val personDetected: Boolean,
    val candidateDetected: Boolean,
    val summary: String
)

class HybridAiAnalyzer(
    private val settingsRepository: SettingsRepository
) {
    companion object {
        private const val TAG = "HybridAiAnalyzer"
        private const val PRIMARY_TIMEOUT_MS = 18_000L
        private const val FALLBACK_CLOUD_TIMEOUT_MS = 22_000L
        private const val TIER1_NETWORK_COOLDOWN_MS = 90_000L
    }

    private val detectionSchema = Schema.obj(
        properties = mapOf(
            "person_detected" to Schema.boolean(description = "True if any human or silhouette is visible."),
            "suspicious" to Schema.boolean(description = "True if an intruder or suspicious activity matching watch rules is seen."),
            "summary" to Schema.string(description = "Concise one-sentence security observation.")
        )
    )

    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()
    private var previousLumaSample: ByteArray? = null
    private var lastActiveScanEpochMs: Long = 0L

    fun resetSessionMotionBaseline() {
        previousLumaSample = null
        lastActiveScanEpochMs = 0L
    }

    private fun getOrCreateModel(modelName: String): GenerativeModel {
        val sanitized = when (modelName) {
            "gemini-helium", "gemini-3.8-flash", "gemini-3.5-flash-lite" -> modelName
            "gemini-4-hydrogen" -> "gemini-helium"
            else -> "gemini-3.5-flash-lite"
        }
        val level = if (sanitized == "gemini-3.5-flash-lite") {
            ThinkingLevel.MINIMAL
        } else {
            ThinkingLevel.LOW
        }
        return modelCache.getOrPut(sanitized) {
            Firebase.ai.generativeModel(
                modelName = sanitized,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = detectionSchema
                    maxOutputTokens = 4096
                    thinkingConfig = thinkingConfig {
                        thinkingLevel = level
                    }
                }
            )
        }
    }

    private val poseDetector: PoseDetector by lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
                .build()
        )
    }

    suspend fun analyzeFrame(bitmap: Bitmap, guardConfig: GuardConfig): AiAnalysisResult {
        val now = System.currentTimeMillis()
        val currentLuma = CostEngineeringEngine.extractLumaSample(bitmap)
        val motionPct = CostEngineeringEngine.computeChangedPixelPercent(previousLumaSample, currentLuma)
        previousLumaSample = currentLuma

        if (guardConfig.motionGateEnabled) {
            val shouldScan = CostEngineeringEngine.shouldRunInferenceForMotion(
                motionPct = motionPct,
                thresholdPct = guardConfig.motionThresholdPct,
                nowMs = now,
                lastActiveScanMs = lastActiveScanEpochMs,
                heartbeatSec = guardConfig.staticHeartbeatSec
            )
            if (!shouldScan) {
                settingsRepository.recordLocalCostSaving(skippedByMotion = true, clearedByMlKit = false)
                val pctStr = String.format(Locale.US, "%.1f", motionPct)
                return AiAnalysisResult(
                    personDetected = false,
                    suspicious = false,
                    summary = "Motion Gate: static scene ($pctStr% delta) — skipped AI ($0).",
                    tierUsed = AiTier.MOTION_SKIPPED,
                    motionPct = motionPct,
                    savedCloudCall = true
                )
            }
        }

        lastActiveScanEpochMs = now
        val quotaState = settingsRepository.getQuotaAndAiOnce()

        // In CLOUD_ALWAYS mode, still honor daily cap, rate-limit cooldown, and min interval via policy
        if (guardConfig.aiCostMode == AiCostMode.CLOUD_ALWAYS) {
            val cloudDecision = CostEngineeringEngine.evaluateCloudEscalation(
                guardConfig = guardConfig,
                quotaState = quotaState,
                mlKitCandidateDetected = false,
                motionPct = motionPct,
                nowMs = now
            )
            if (cloudDecision is CloudEscalationDecision.CallCloudGemini) {
                try {
                    return analyzeWithCloudGemini(bitmap, guardConfig, motionPct)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val cooldownMs = if (isRateLimitOrQuotaError(e)) {
                        guardConfig.tier1CooldownMinutes.coerceIn(1, 60) * 60_000L
                    } else {
                        TIER1_NETWORK_COOLDOWN_MS
                    }
                    Log.w(TAG, "Cloud AI failed (${e.message}); falling back to ML Kit for ${cooldownMs / 1000}s")
                    settingsRepository.setTier1CooldownUntil(now + cooldownMs)
                }
            }
        }

        // Cost-engineered path: Run free on-device ML Kit Pose Detection first ($0)
        val mlKitScan = runMlKitPoseScan(
            bitmap = bitmap,
            confidenceThreshold = guardConfig.mlKitConfidenceThreshold,
            minLandmarks = guardConfig.mlKitMinLandmarks
        )

        val escalation = CostEngineeringEngine.evaluateCloudEscalation(
            guardConfig = guardConfig,
            quotaState = quotaState,
            mlKitCandidateDetected = mlKitScan.candidateDetected,
            motionPct = motionPct,
            nowMs = now
        )

        return when (escalation) {
            is CloudEscalationDecision.SkipCloudUseLocal -> {
                if (escalation.countedAsSaved) {
                    settingsRepository.recordLocalCostSaving(skippedByMotion = false, clearedByMlKit = true)
                }
                AiAnalysisResult(
                    personDetected = mlKitScan.personDetected,
                    suspicious = mlKitScan.personDetected,
                    summary = "${mlKitScan.summary} • ${escalation.reason}",
                    tierUsed = AiTier.MLKIT_ON_DEVICE,
                    motionPct = motionPct,
                    savedCloudCall = escalation.countedAsSaved
                )
            }
            is CloudEscalationDecision.CallCloudGemini -> {
                try {
                    val cloudResult = analyzeWithCloudGemini(bitmap, guardConfig, motionPct)
                    cloudResult.copy(
                        summary = if (!cloudResult.suspicious && mlKitScan.candidateDetected) {
                            "${cloudResult.summary} (Cloud filtered ML Kit candidate)"
                        } else {
                            cloudResult.summary
                        }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val cooldownMs = if (isRateLimitOrQuotaError(e)) {
                        guardConfig.tier1CooldownMinutes.coerceIn(1, 60) * 60_000L
                    } else {
                        TIER1_NETWORK_COOLDOWN_MS
                    }
                    Log.w(TAG, "Cloud verification failed (${e.message}); keeping ML Kit result")
                    settingsRepository.setTier1CooldownUntil(now + cooldownMs)
                    AiAnalysisResult(
                        personDetected = mlKitScan.personDetected,
                        suspicious = mlKitScan.personDetected,
                        summary = "${mlKitScan.summary} (Cloud fallback failed; using on-device result)",
                        tierUsed = AiTier.MLKIT_ON_DEVICE,
                        motionPct = motionPct,
                        savedCloudCall = false
                    )
                }
            }
        }
    }

    private suspend fun analyzeWithCloudGemini(
        bitmap: Bitmap,
        guardConfig: GuardConfig,
        motionPct: Float
    ): AiAnalysisResult {
        val watchPrompt = guardConfig.customAiPrompt.ifBlank {
            "Inspect this security frame for any person or suspicious activity (intrusion, loitering, tampering)."
        }
        val scaledBitmap = CostEngineeringEngine.downsampleForCloud(bitmap, guardConfig.cloudImageMaxDimPx)
        try {
            val prompt = content {
                image(scaledBitmap)
                text(
                    "You are an anti-theft security camera analyzer. Follow these watch rules: $watchPrompt " +
                        "Return concise JSON with person_detected, suspicious, and summary."
                )
            }

            settingsRepository.incrementAiCallsToday()

            val primary = getOrCreateModel(guardConfig.primaryCloudModel)
            val fallback = getOrCreateModel("gemini-3.5-flash-lite")
            var usedTier = AiTier.GEMINI_CLOUD

            val jsonText = try {
                withTimeout(PRIMARY_TIMEOUT_MS) {
                    val buf = StringBuilder()
                    primary.generateContentStream(prompt).collect { chunk ->
                        buf.append(chunk.text.orEmpty())
                    }
                    buf.toString()
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                usedTier = AiTier.GEMINI_FALLBACK_CLOUD
                withTimeout(FALLBACK_CLOUD_TIMEOUT_MS) {
                    val buf = StringBuilder()
                    fallback.generateContentStream(prompt).collect { chunk ->
                        buf.append(chunk.text.orEmpty())
                    }
                    buf.toString()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientOrQuota(e) || guardConfig.primaryCloudModel == "gemini-3.5-flash-lite") {
                    throw e
                }
                usedTier = AiTier.GEMINI_FALLBACK_CLOUD
                withTimeout(FALLBACK_CLOUD_TIMEOUT_MS) {
                    val buf = StringBuilder()
                    fallback.generateContentStream(prompt).collect { chunk ->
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
                tierUsed = usedTier,
                motionPct = motionPct,
                savedCloudCall = false
            )
        } finally {
            if (scaledBitmap !== bitmap) {
                scaledBitmap.recycle()
            }
        }
    }

    private suspend fun runMlKitPoseScan(
        bitmap: Bitmap,
        confidenceThreshold: Float,
        minLandmarks: Int
    ): MlKitScan {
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
        var candidateCount = 0
        var maxConfidence = 0f
        val candidateThreshold = (confidenceThreshold * 0.78f).coerceAtLeast(0.35f)

        for (type in keyTypes) {
            val landmark = pose.getPoseLandmark(type) ?: continue
            val likelihood = landmark.inFrameLikelihood
            if (likelihood > maxConfidence) maxConfidence = likelihood
            if (likelihood >= confidenceThreshold) confidentCount++
            if (likelihood >= candidateThreshold) candidateCount++
        }

        val detected = confidentCount >= minLandmarks
        val candidateDetected = detected || candidateCount >= maxOf(1, minLandmarks - 1)
        val pct = (maxConfidence * 100f).toInt().coerceIn(0, 100)
        val threshPct = (confidenceThreshold * 100f).toInt()
        val summary = if (detected) {
            "ML Kit detected person ($confidentCount landmarks >= $threshPct%, peak $pct%)"
        } else {
            "ML Kit clear ($confidentCount/$minLandmarks landmarks >= $threshPct%)"
        }

        return MlKitScan(
            confidentCount = confidentCount,
            maxConfidence = maxConfidence,
            personDetected = detected,
            candidateDetected = candidateDetected,
            summary = summary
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
