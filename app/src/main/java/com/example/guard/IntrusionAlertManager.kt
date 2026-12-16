package com.example.guard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class IntrusionAlertManager(private val context: Context) {

    companion object {
        const val CHANNEL_GUARD_SERVICE = "imou_guard_service_channel"
        const val CHANNEL_INTRUSION_ALERT = "imou_intrusion_alert_channel"
        const val NOTIFICATION_ID_ALERT = 4202
        private const val TAG = "IntrusionAlertManager"
    }

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var mediaPlayer: MediaPlayer? = null
    private var autoStopJob: Job? = null

    init {
        ensureNotificationChannels()
    }

    fun ensureNotificationChannels() {
        val serviceChannel = NotificationChannel(
            CHANNEL_GUARD_SERVICE,
            "AI Guard Monitoring",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent status notification while AI Guard is armed."
        }

        val alertChannel = NotificationChannel(
            CHANNEL_INTRUSION_ALERT,
            "Intruder Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "High-priority alerts when AI Guard detects a suspicious person."
            enableVibration(true)
        }

        notificationManager.createNotificationChannel(serviceChannel)
        notificationManager.createNotificationChannel(alertChannel)
    }

    fun triggerAlert(
        summary: String,
        tierLabel: String,
        playAlarm: Boolean,
        alarmDurationSec: Int,
        alarmVolumePercent: Int,
        vibrateEnabled: Boolean,
        evidenceRecorded: Boolean,
        scope: CoroutineScope,
        onAlarmStateChanged: (Boolean) -> Unit
    ) {
        postAlertNotification(summary, tierLabel, evidenceRecorded)
        if (vibrateEnabled) {
            vibratePulse()
        }
        if (playAlarm) {
            startAlarmSound(alarmDurationSec, alarmVolumePercent, scope, onAlarmStateChanged)
        }
    }

    private fun postAlertNotification(
        summary: String,
        tierLabel: String,
        evidenceRecorded: Boolean
    ) {
        val openIntent = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val silenceIntent = PendingIntent.getService(
            context,
            11,
            Intent(context, AiGuardForegroundService::class.java).apply {
                action = AiGuardForegroundService.ACTION_SILENCE_ALARM
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val extraLine = if (evidenceRecorded) "\nCapturing MP4 evidence clip." else ""
        val notification = NotificationCompat.Builder(context, CHANNEL_INTRUSION_ALERT)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Intruder Alert • $tierLabel")
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$summary$extraLine"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(0, "Silence Alarm", silenceIntent)
            .build()

        runCatching {
            notificationManager.notify(NOTIFICATION_ID_ALERT, notification)
        }.onFailure {
            Log.w(TAG, "Unable to post alert notification: ${it.message}")
        }
    }

    private fun startAlarmSound(
        durationSec: Int,
        volumePercent: Int,
        scope: CoroutineScope,
        onAlarmStateChanged: (Boolean) -> Unit
    ) {
        stopAlarmSound(onAlarmStateChanged)
        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        if (alarmUri == null) return

        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val targetVol = ((maxVol * volumePercent.coerceIn(10, 100)) / 100f).toInt().coerceAtLeast(1)
            runCatching {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
            }

            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, alarmUri)
                isLooping = true
                prepare()
                start()
            }
            mediaPlayer = player
            onAlarmStateChanged(true)

            autoStopJob = scope.launch(Dispatchers.Main) {
                delay(durationSec.coerceIn(3, 30) * 1000L)
                stopAlarmSound(onAlarmStateChanged)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play alarm audio", e)
            onAlarmStateChanged(false)
        }
    }

    fun stopAlarmSound(onAlarmStateChanged: (Boolean) -> Unit = {}) {
        autoStopJob?.cancel()
        autoStopJob = null
        mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
        mediaPlayer = null
        onAlarmStateChanged(false)
    }

    private fun vibratePulse() {
        val pattern = longArrayOf(0, 350, 150, 350, 150, 500)
        val effect = VibrationEffect.createWaveform(pattern, -1)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(effect)
            }
        }
    }
}
