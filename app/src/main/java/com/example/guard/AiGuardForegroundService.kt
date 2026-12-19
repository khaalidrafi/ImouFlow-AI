package com.example.guard

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.example.ImouClipSyncApp
import com.example.MainActivity
import com.example.R
import com.example.media.ClipCaptureEngine
import com.example.model.AiTier
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardMonitorState
import com.example.model.GuardRuntimeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object GuardRuntimeBus {
    private val _status = MutableStateFlow(GuardRuntimeStatus())
    val status: StateFlow<GuardRuntimeStatus> = _status.asStateFlow()

    fun update(transform: (GuardRuntimeStatus) -> GuardRuntimeStatus) {
        _status.update(transform)
    }

    fun reset() {
        _status.value = GuardRuntimeStatus()
    }
}

class AiGuardForegroundService : Service() {

    companion object {
        const val ACTION_START_GUARD = "com.example.guard.START"
        const val ACTION_STOP_GUARD = "com.example.guard.STOP"
        const val ACTION_SILENCE_ALARM = "com.example.guard.SILENCE_ALARM"
        private const val NOTIFICATION_ID_FOREGROUND = 4201
        private const val TAG = "AiGuardService"

        fun start(context: Context) {
            val intent = Intent(context, AiGuardForegroundService::class.java).apply {
                action = ACTION_START_GUARD
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, AiGuardForegroundService::class.java).apply {
                action = ACTION_STOP_GUARD
            }
            context.startService(intent)
        }

        fun silenceAlarm(context: Context) {
            val intent = Intent(context, AiGuardForegroundService::class.java).apply {
                action = ACTION_SILENCE_ALARM
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorLoopJob: Job? = null
    private var exoPlayer: ExoPlayer? = null
    private var frameGrabber: EglFrameGrabber? = null
    private lateinit var alertManager: IntrusionAlertManager
    private lateinit var aiAnalyzer: HybridAiAnalyzer

    private var reconnectAttempt = 0
    private var lastAlertEpochMs = 0L
    private var evidenceCaptureInFlight = false
    private var activeStreamSubtype: Int = 1

    override fun onCreate() {
        super.onCreate()
        val app = applicationContext as ImouClipSyncApp
        alertManager = IntrusionAlertManager(this)
        aiAnalyzer = HybridAiAnalyzer(app.container.settingsRepository)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_GUARD -> {
                stopGuardCleanly()
                return START_NOT_STICKY
            }
            ACTION_SILENCE_ALARM -> {
                alertManager.stopAlarmSound { ringing ->
                    GuardRuntimeBus.update { it.copy(isAlarmRinging = ringing) }
                }
                return START_STICKY
            }
            else -> {
                promoteToForeground("Arming AI Guard...")
                if (monitorLoopJob?.isActive != true) {
                    aiAnalyzer.resetSessionMotionBaseline()
                    startMonitorLoop()
                }
            }
        }
        return START_STICKY
    }

    private fun promoteToForeground(statusText: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, AiGuardForegroundService::class.java).apply { action = ACTION_STOP_GUARD },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, IntrusionAlertManager.CHANNEL_GUARD_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Imou AI Police • Guard")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop Now", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID_FOREGROUND,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID_FOREGROUND, notification)
        }
    }

    private fun startMonitorLoop() {
        val app = applicationContext as ImouClipSyncApp
        val settingsRepo = app.container.settingsRepository
        val captureEngine = app.container.clipCaptureEngine

        monitorLoopJob = serviceScope.launch {
            while (isActive) {
                val guardConfig = settingsRepo.getGuardConfigOnce()
                val cameraSettings = settingsRepo.getCameraSettingsOnce()
                val eval = GuardWindowEvaluator.evaluate(guardConfig)

                if (!guardConfig.armed || eval.isExpiredOneShot) {
                    if (eval.isExpiredOneShot && guardConfig.armed) {
                        settingsRepo.updateGuardConfig { it.copy(armed = false) }
                    }
                    stopGuardCleanly()
                    break
                }

                val now = System.currentTimeMillis()
                val cooldownRemaining = ((guardConfig.cooldownSec * 1000L - (now - lastAlertEpochMs)) / 1000L)
                    .toInt()
                    .coerceAtLeast(0)

                if (!eval.isActiveNow) {
                    releaseStream()
                    aiAnalyzer.resetSessionMotionBaseline()
                    GuardRuntimeBus.update {
                        it.copy(
                            monitorState = GuardMonitorState.STANDBY_OUTSIDE_WINDOW,
                            activeAiTier = AiTier.STANDBY,
                            windowStatusDetail = eval.statusDetail,
                            remainingCooldownSec = cooldownRemaining
                        )
                    }
                    promoteToForeground(eval.statusDetail)
                    delay(5_000L)
                    continue
                }

                if (cameraSettings.cameraIp.isBlank() || cameraSettings.safetyCode.isBlank()) {
                    releaseStream()
                    GuardRuntimeBus.update {
                        it.copy(
                            monitorState = GuardMonitorState.RECONNECTING,
                            lastSummary = "Configure Camera IP and Safety Code in Settings.",
                            windowStatusDetail = eval.statusDetail
                        )
                    }
                    delay(3_000L)
                    continue
                }

                if (exoPlayer == null || activeStreamSubtype != guardConfig.guardRtspSubtype) {
                    ensureRtspStreamStarted(cameraSettings, guardConfig)
                    delay(1_200L)
                }

                val playerState = exoPlayer?.playbackState ?: Player.STATE_IDLE
                if (playerState != Player.STATE_READY) {
                    GuardRuntimeBus.update {
                        it.copy(
                            monitorState = if (reconnectAttempt > 0) {
                                GuardMonitorState.RECONNECTING
                            } else {
                                GuardMonitorState.CONNECTING
                            },
                            reconnectAttempt = reconnectAttempt,
                            windowStatusDetail = eval.statusDetail,
                            remainingCooldownSec = cooldownRemaining
                        )
                    }
                    delay(1_000L)
                    continue
                }

                val bitmap = withContext(Dispatchers.Default) {
                    frameGrabber?.grabLatestBitmap()
                }
                if (bitmap != null) {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            aiAnalyzer.analyzeFrame(bitmap, guardConfig)
                        }
                        val checkTime = System.currentTimeMillis()
                        val cdRemain = ((guardConfig.cooldownSec * 1000L - (checkTime - lastAlertEpochMs)) / 1000L)
                            .toInt()
                            .coerceAtLeast(0)

                        val isCloudCall = result.tierUsed == AiTier.GEMINI_CLOUD ||
                            result.tierUsed == AiTier.GEMINI_FALLBACK_CLOUD
                        val isMotionSkipped = result.tierUsed == AiTier.MOTION_SKIPPED
                        val isMlKitCleared = result.tierUsed == AiTier.MLKIT_ON_DEVICE && !result.suspicious

                        GuardRuntimeBus.update {
                            it.copy(
                                monitorState = if (result.suspicious) {
                                    GuardMonitorState.ALERT_TRIGGERED
                                } else {
                                    GuardMonitorState.MONITORING
                                },
                                activeAiTier = result.tierUsed,
                                lastSummary = result.summary,
                                lastCheckTimestampMs = checkTime,
                                framesAnalyzedSession = it.framesAnalyzedSession + 1,
                                framesSkippedStaticSession = it.framesSkippedStaticSession + if (isMotionSkipped) 1 else 0,
                                framesClearedLocalSession = it.framesClearedLocalSession + if (isMlKitCleared) 1 else 0,
                                cloudCallsSession = it.cloudCallsSession + if (isCloudCall) 1 else 0,
                                lastMotionPct = result.motionPct,
                                reconnectAttempt = 0,
                                remainingCooldownSec = cdRemain,
                                windowStatusDetail = eval.statusDetail
                            )
                        }
                        promoteToForeground("${result.tierUsed.badgeLabel} • ${eval.statusDetail}")

                        if ((result.suspicious || result.personDetected) && cdRemain == 0) {
                            lastAlertEpochMs = checkTime
                            alertManager.triggerAlert(
                                summary = result.summary,
                                tierLabel = result.tierUsed.badgeLabel,
                                playAlarm = guardConfig.alarmEnabled,
                                alarmDurationSec = guardConfig.alarmDurationSec,
                                alarmVolumePercent = guardConfig.alarmVolumePercent,
                                vibrateEnabled = guardConfig.vibrateEnabled,
                                evidenceRecorded = guardConfig.autoRecordEvidence,
                                scope = serviceScope
                            ) { ringing ->
                                GuardRuntimeBus.update { it.copy(isAlarmRinging = ringing) }
                            }

                            if (guardConfig.autoRecordEvidence && !evidenceCaptureInFlight) {
                                evidenceCaptureInFlight = true
                                launch(Dispatchers.IO) {
                                    try {
                                        captureEngine.captureEvidenceClipRtsp(
                                            settings = cameraSettings,
                                            durationSec = guardConfig.evidenceDurationSec,
                                            aiTierUsed = result.tierUsed.badgeLabel,
                                            summary = result.summary
                                        )
                                    } catch (e: Exception) {
                                        if (e !is CancellationException) {
                                            Log.e(TAG, "Evidence clip capture failed", e)
                                        }
                                    } finally {
                                        evidenceCaptureInFlight = false
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Frame analysis error", e)
                    } finally {
                        bitmap.recycle()
                    }
                } else {
                    GuardRuntimeBus.update {
                        it.copy(
                            monitorState = GuardMonitorState.MONITORING,
                            windowStatusDetail = eval.statusDetail,
                            remainingCooldownSec = cooldownRemaining
                        )
                    }
                }

                delay(guardConfig.sampleIntervalMs)
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun ensureRtspStreamStarted(
        cameraSettings: CameraSettings,
        guardConfig: GuardConfig
    ) {
        releaseStream()
        activeStreamSubtype = guardConfig.guardRtspSubtype
        val rtspUrl = ClipCaptureEngine.buildLiveRtspUrl(cameraSettings, subtypeOverride = activeStreamSubtype)
        val grabber = EglFrameGrabber(width = 640, height = 360).also { frameGrabber = it }
        val surface = grabber.getOrCreateSurface()

        val rtspFactory = RtspMediaSource.Factory()
            .setForceUseRtpTcp(cameraSettings.forceRtpTcp)
            .setTimeoutMs(cameraSettings.rtspTimeoutSec * 1000L)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(rtspFactory)
            .build()

        player.setVideoSurface(surface)
        player.volume = 0f
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    reconnectAttempt = 0
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "RTSP guard stream drop: ${error.errorCodeName} (${error.message})")
                reconnectAttempt++
                val maxBackoffMs = guardConfig.maxReconnectBackoffSec * 1000L
                val backoffMs = (2_000L * (1L shl (reconnectAttempt - 1).coerceAtMost(5)))
                    .coerceAtMost(maxBackoffMs)
                GuardRuntimeBus.update {
                    it.copy(
                        monitorState = GuardMonitorState.RECONNECTING,
                        reconnectAttempt = reconnectAttempt,
                        lastSummary = "RTSP dropped; reconnecting in ${backoffMs / 1000}s..."
                    )
                }
                releaseStream()
                serviceScope.launch {
                    delay(backoffMs)
                    val cfg = (applicationContext as ImouClipSyncApp).container.settingsRepository.getGuardConfigOnce()
                    val cam = (applicationContext as ImouClipSyncApp).container.settingsRepository.getCameraSettingsOnce()
                    if (cfg.armed && GuardWindowEvaluator.evaluate(cfg).isActiveNow && exoPlayer == null) {
                        ensureRtspStreamStarted(cam, cfg)
                    }
                }
            }
        })

        player.setMediaItem(MediaItem.fromUri(rtspUrl))
        player.prepare()
        player.playWhenReady = true
        exoPlayer = player
    }

    private fun releaseStream() {
        exoPlayer?.let { p ->
            runCatching {
                p.stop()
                p.clearVideoSurface()
                p.release()
            }
        }
        exoPlayer = null
        frameGrabber?.release()
        frameGrabber = null
    }

    private fun stopGuardCleanly() {
        monitorLoopJob?.cancel()
        monitorLoopJob = null
        alertManager.stopAlarmSound()
        releaseStream()
        aiAnalyzer.resetSessionMotionBaseline()
        GuardRuntimeBus.reset()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        monitorLoopJob?.cancel()
        alertManager.stopAlarmSound()
        releaseStream()
        aiAnalyzer.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
