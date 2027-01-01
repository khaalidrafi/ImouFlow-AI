package com.example.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.ImouClipSyncApp
import com.example.MainActivity
import com.example.R
import com.example.model.SdDownloadPlanner
import com.example.model.SdDownloadStatus
import com.example.model.SdDownloadUiState
import com.example.model.SdResumableDownload
import java.io.Closeable
import java.io.File
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared state bus between [SdDownloadForegroundService] and the Compose UI.
 */
object SdDownloadBus {
    private val _state = MutableStateFlow(SdDownloadUiState())
    val state: StateFlow<SdDownloadUiState> = _state.asStateFlow()

    fun update(newState: SdDownloadUiState) {
        _state.value = newState
    }

    fun clear() {
        _state.value = SdDownloadUiState()
    }
}

/**
 * Foreground service that runs resumable chunked SD card RTSP downloads in the background,
 * keeping a live progress notification with Pause / Stop Now / Resume actions.
 *
 * Includes a bounded pause watchdog (3.5s) and immediate proxy socket abort so Pause/Stop
 * can never hang on "Saving downloaded part before pausing...".
 */
class SdDownloadForegroundService : Service() {

    companion object {
        private const val TAG = "SdDownloadService"
        const val CHANNEL_ID = "imou_sd_downloads"
        private const val NOTIFICATION_ID = 4301
        const val ACTION_START_OR_RESUME = "com.example.sd.START_OR_RESUME"
        const val ACTION_PAUSE = "com.example.sd.PAUSE"
        const val ACTION_FORCE_STOP = "com.example.sd.FORCE_STOP"
        const val ACTION_DISCARD = "com.example.sd.DISCARD"
        private const val PAUSE_WATCHDOG_MS = 3_500L

        fun startOrResume(context: Context) {
            val intent = Intent(context, SdDownloadForegroundService::class.java).apply {
                action = ACTION_START_OR_RESUME
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun requestPause(context: Context) {
            val intent = Intent(context, SdDownloadForegroundService::class.java).apply {
                action = ACTION_PAUSE
            }
            runCatching { context.startService(intent) }
        }

        fun requestForceStop(context: Context) {
            val intent = Intent(context, SdDownloadForegroundService::class.java).apply {
                action = ACTION_FORCE_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun requestDiscard(context: Context) {
            val intent = Intent(context, SdDownloadForegroundService::class.java).apply {
                action = ACTION_DISCARD
            }
            runCatching { context.startService(intent) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null
    private var pauseWatchdogJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var pauseSignal = AtomicBoolean(false)
    private var discardSignal = AtomicBoolean(false)
    private val activeResourceRef = AtomicReference<Closeable?>(null)
    private var activeJobSnapshot: SdResumableDownload? = null
    private var lastNotificationMs = 0L

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> handlePauseRequest()
            ACTION_FORCE_STOP -> handleForceStop(discard = false)
            ACTION_DISCARD -> handleForceStop(discard = true)
            else -> handleStartOrResume()
        }
        return START_NOT_STICKY
    }

    private fun handleStartOrResume() {
        val app = applicationContext as ImouClipSyncApp
        val store = app.container.sdDownloadStore

        if (downloadJob?.isActive == true) {
            return
        }

        serviceScope.launch {
            val saved = withContext(Dispatchers.IO) { store.load() }
            if (saved == null || saved.status == SdDownloadStatus.COMPLETED || saved.status == SdDownloadStatus.IDLE) {
                stopForegroundCleanly()
                return@launch
            }
            val startJob = saved.copy(
                status = SdDownloadStatus.DOWNLOADING,
                stageMessage = if (saved.completedDurationSec > 0) {
                    "Resuming from ${SdDownloadPlanner.formatDuration(saved.completedDurationSec)}..."
                } else {
                    "Connecting to camera RTSP..."
                },
                errorMessage = "",
                updatedAtEpochMs = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { store.save(startJob) }
            activeJobSnapshot = startJob
            promoteForeground(
                title = "SD Card Download",
                text = startJob.stageMessage,
                percent = SdDownloadPlanner.computeProgressPercent(
                    startJob.completedDurationSec, 0, startJob.totalDurationSec
                ),
                indeterminate = startJob.completedDurationSec == 0,
                isPausing = false
            )
            acquireWakeLock()
            runDownloadLoop(startJob)
        }
    }

    private fun handlePauseRequest() {
        val current = SdDownloadBus.state.value
        val job = activeJobSnapshot ?: current.job ?: run {
            stopForegroundCleanly()
            return
        }
        if (downloadJob?.isActive != true) {
            persistPausedState(job, "Paused — tap Resume to continue.")
            stopForegroundCleanly()
            return
        }
        pauseSignal.set(true)
        // If no video frames have arrived yet, abort the socket right away so pausing is instant
        if (current.activeChunkBytes == 0L && current.activeChunkElapsedSec == 0) {
            closeActiveSocketAsync()
        }
        val stage = if (current.activeChunkBytes > 0L) {
            "Saving downloaded part before pausing..."
        } else {
            "Pausing..."
        }
        SdDownloadBus.update(
            current.copy(
                stageMessage = stage,
                isPausing = true
            )
        )
        promoteForeground(
            title = "Pausing SD Download",
            text = stage,
            percent = current.progressPercent,
            indeterminate = false,
            isPausing = true
        )

        pauseWatchdogJob?.cancel()
        pauseWatchdogJob = serviceScope.launch {
            delay(PAUSE_WATCHDOG_MS)
            if (downloadJob?.isActive == true) {
                Log.w(TAG, "Pause timed out after ${PAUSE_WATCHDOG_MS}ms; forcing clean stop.")
                handleForceStop(discard = false)
            }
        }
    }

    private fun handleForceStop(discard: Boolean) {
        pauseWatchdogJob?.cancel()
        pauseWatchdogJob = null
        pauseSignal.set(true)
        if (discard) discardSignal.set(true)
        closeActiveSocketAsync()

        val oldJob = downloadJob
        downloadJob = null
        oldJob?.cancel()

        val app = applicationContext as ImouClipSyncApp
        val store = app.container.sdDownloadStore
        val jobSnapshot = activeJobSnapshot ?: SdDownloadBus.state.value.job

        if (discard) {
            activeJobSnapshot = null
            SdDownloadBus.clear()
            serviceScope.launch(Dispatchers.IO) {
                if (jobSnapshot != null) store.clearJobFiles(jobSnapshot)
                store.clearAll()
            }
            stopForegroundCleanly()
        } else {
            if (jobSnapshot != null) {
                val msg = if (jobSnapshot.completedDurationSec > 0) {
                    "Paused at ${SdDownloadPlanner.formatDuration(jobSnapshot.completedDurationSec)} — tap Resume to continue."
                } else {
                    "Stopped before 1st second was saved — tap Resume to start again."
                }
                persistPausedState(jobSnapshot, msg)
            }
            stopForegroundCleanly()
        }
    }

    private fun persistPausedState(job: SdResumableDownload, message: String) {
        val pausedJob = job.copy(
            status = SdDownloadStatus.PAUSED,
            stageMessage = message,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        activeJobSnapshot = pausedJob
        val app = applicationContext as ImouClipSyncApp
        serviceScope.launch(Dispatchers.IO) {
            app.container.sdDownloadStore.save(pausedJob)
        }
        SdDownloadBus.update(
            SdDownloadUiState(
                job = pausedJob,
                stageMessage = pausedJob.stageMessage,
                progressPercent = SdDownloadPlanner.computeProgressPercent(
                    pausedJob.completedDurationSec, 0, pausedJob.totalDurationSec
                ),
                isIndeterminate = false,
                isPausing = false
            )
        )
    }

    private fun runDownloadLoop(initialJob: SdResumableDownload) {
        pauseSignal = AtomicBoolean(false)
        discardSignal = AtomicBoolean(false)
        val pauseToken = pauseSignal
        val discardToken = discardSignal
        var activeJob = initialJob

        SdDownloadBus.update(
            SdDownloadUiState(
                job = activeJob,
                stageMessage = activeJob.stageMessage,
                progressPercent = SdDownloadPlanner.computeProgressPercent(
                    activeJob.completedDurationSec, 0, activeJob.totalDurationSec
                ),
                isIndeterminate = activeJob.completedDurationSec == 0,
                isPausing = false
            )
        )

        val app = applicationContext as ImouClipSyncApp
        val settingsRepo = app.container.settingsRepository
        val captureEngine = app.container.clipCaptureEngine
        val store = app.container.sdDownloadStore

        downloadJob = serviceScope.launch {
            try {
                val settings = settingsRepo.getCameraSettingsOnce()
                val zone = ZoneId.systemDefault()

                while (true) {
                    if (pauseToken.get() || discardToken.get()) {
                        if (!discardToken.get()) {
                            val msg = if (activeJob.completedDurationSec > 0) {
                                "Paused at ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} — tap Resume to continue."
                            } else {
                                "Paused before 1st second was saved — tap Resume to start again."
                            }
                            persistPausedState(activeJob, msg)
                        }
                        return@launch
                    }

                    val chunk = SdDownloadPlanner.computeNextChunk(activeJob, zoneId = zone) ?: break
                    val jobDir = withContext(Dispatchers.IO) { store.getJobDir(activeJob.jobId) }
                    val chunkFile = File(jobDir, String.format(Locale.US, "chunk_%03d.mp4", chunk.index))
                    var lastSampleTimeMs = System.currentTimeMillis()
                    var lastSampleBytes = 0L
                    var smoothedRate = 0L

                    val result = captureEngine.captureSdPlaybackChunkToFile(
                        settings = settings,
                        startTimeParam = chunk.startTimeParam,
                        endTimeParam = chunk.endTimeParam,
                        chunkDurationSec = chunk.durationSec,
                        outputChunkFile = chunkFile,
                        preferHd = activeJob.preferHd,
                        stopGracefullySignal = pauseToken,
                        activeResourceRef = activeResourceRef,
                        onProgress = { stage, elapsedSec, chunkBytes, networkBytes ->
                            if (discardToken.get()) return@captureSdPlaybackChunkToFile
                            val nowMs = System.currentTimeMillis()
                            val dtMs = nowMs - lastSampleTimeMs
                            if (dtMs >= 500L && chunkBytes > lastSampleBytes) {
                                val instantRate = ((chunkBytes - lastSampleBytes) * 1000L) / dtMs
                                smoothedRate = if (smoothedRate == 0L) instantRate else ((smoothedRate * 3 + instantRate) / 4)
                                lastSampleBytes = chunkBytes
                                lastSampleTimeMs = nowMs
                            }
                            val obsBytes = activeJob.completedBytes + chunkBytes
                            val obsSec = activeJob.completedDurationSec + elapsedSec
                            val updatedEstimate = SdDownloadPlanner.estimateTotalBytes(
                                totalDurationSec = activeJob.totalDurationSec,
                                observedBytes = obsBytes,
                                observedSec = obsSec,
                                preferHd = activeJob.preferHd
                            )
                            val updatedPct = SdDownloadPlanner.computeProgressPercent(
                                completedDurationSec = activeJob.completedDurationSec,
                                activeChunkElapsedSec = elapsedSec,
                                totalDurationSec = activeJob.totalDurationSec
                            )
                            val liveStage = if (pauseToken.get()) {
                                if (chunkBytes > 0L) "Saving downloaded part before pausing..." else "Pausing..."
                            } else {
                                stage
                            }
                            val uiState = SdDownloadUiState(
                                job = activeJob.copy(estimatedTotalBytes = updatedEstimate),
                                activeChunkElapsedSec = elapsedSec,
                                activeChunkBytes = chunkBytes,
                                networkBytesReceived = networkBytes,
                                bytesPerSec = smoothedRate,
                                stageMessage = liveStage,
                                progressPercent = updatedPct,
                                isIndeterminate = (chunkBytes == 0L && elapsedSec == 0 && activeJob.completedDurationSec == 0),
                                isPausing = pauseToken.get()
                            )
                            SdDownloadBus.update(uiState)
                            if (nowMs - lastNotificationMs >= 900L || pauseToken.get()) {
                                lastNotificationMs = nowMs
                                val sizeText = SdDownloadPlanner.formatSizeReport(
                                    downloadedBytes = obsBytes,
                                    estimatedTotalBytes = updatedEstimate,
                                    bytesPerSec = if (pauseToken.get()) 0L else smoothedRate
                                )
                                promoteForeground(
                                    title = if (pauseToken.get()) "Pausing SD Download" else "Downloading SD • $updatedPct%",
                                    text = "$sizeText — $liveStage",
                                    percent = updatedPct,
                                    indeterminate = uiState.isIndeterminate,
                                    isPausing = pauseToken.get()
                                )
                            }
                        },
                        onPartialChunkSaved = { partial ->
                            if (!discardToken.get()) {
                                activeJob = SdDownloadPlanner.appendCompletedChunk(
                                    job = activeJob,
                                    chunkPath = chunkFile.absolutePath,
                                    chunkBytes = partial.sizeBytes,
                                    chunkElapsedSec = partial.elapsedSec
                                )
                                activeJobSnapshot = activeJob
                            }
                        },
                        onSubtypeFallback = { newPreferHd ->
                            activeJob = activeJob.copy(preferHd = newPreferHd)
                            activeJobSnapshot = activeJob
                        }
                    )

                    if (discardToken.get()) return@launch

                    val committed = if (result.framesWritten > 0 && result.elapsedSec >= 1 && chunkFile.exists() && chunkFile.length() > 0L) {
                        SdDownloadPlanner.appendCompletedChunk(
                            job = activeJob,
                            chunkPath = chunkFile.absolutePath,
                            chunkBytes = result.sizeBytes,
                            chunkElapsedSec = result.elapsedSec
                        )
                    } else {
                        activeJob
                    }
                    if (committed !== activeJob) {
                        activeJob = committed
                        activeJobSnapshot = activeJob
                        withContext(Dispatchers.IO) { store.save(activeJob) }
                    }

                    if (result.wasPausedEarly || pauseToken.get()) {
                        val pausedMsg = if (activeJob.completedDurationSec > 0) {
                            "Paused at ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} — tap Resume to continue."
                        } else {
                            val detail = result.diagnosticMessage.ifBlank { "Keep the app open until the bar starts moving." }
                            "Paused before 1st second was saved — $detail"
                        }
                        persistPausedState(activeJob, pausedMsg)
                        return@launch
                    }
                }

                // All chunks complete — merge losslessly and save to DCIM MediaStore
                SdDownloadBus.update(
                    SdDownloadBus.state.value.copy(
                        stageMessage = "Finalizing MP4 & saving to DCIM/${activeJob.dcimSubfolder}...",
                        progressPercent = 99,
                        isIndeterminate = false,
                        isPausing = false
                    )
                )
                promoteForeground(
                    title = "Finalizing SD Video (99%)",
                    text = "Saving to DCIM/${activeJob.dcimSubfolder}...",
                    percent = 99,
                    indeterminate = false,
                    isPausing = false
                )

                val outputFilename = SdDownloadPlanner.buildOutputFilename(
                    prefix = activeJob.sdFilePrefix,
                    startEpochMs = activeJob.startEpochMs,
                    zoneId = zone
                )
                val outcome = captureEngine.finalizeSdDownloadChunks(
                    settings = settings,
                    chunkFiles = activeJob.completedChunkPaths.map { File(it) },
                    outputFilename = outputFilename,
                    totalDurationSec = activeJob.totalDurationSec,
                    startLabel = SdDownloadPlanner.formatRtspTimeParam(activeJob.startEpochMs, zone),
                    endLabel = SdDownloadPlanner.formatRtspTimeParam(activeJob.endEpochMs, zone),
                    dcimSubfolder = activeJob.dcimSubfolder
                )

                if (activeJob.isAutoPull) {
                    val syncNote = if (outcome.photosUploaded) " • Synced to Photos" else ""
                    val summary = "Pulled ${outcome.filename}$syncNote"
                    settingsRepo.updateSdAutoPullConfig {
                        it.copy(
                            lastPulledEndEpochMs = maxOf(it.lastPulledEndEpochMs, activeJob.endEpochMs),
                            lastRunTimestampMs = System.currentTimeMillis(),
                            lastRunSummary = summary,
                            lastRunSuccess = true
                        )
                    }
                }

                withContext(Dispatchers.IO) { store.clearJobFiles(activeJob) }
                val finishedJob = activeJob.copy(
                    completedDurationSec = activeJob.totalDurationSec,
                    completedBytes = outcome.sizeBytes,
                    completedChunkPaths = emptyList(),
                    chunkDurationsSec = emptyList(),
                    status = SdDownloadStatus.COMPLETED,
                    stageMessage = "Download complete.",
                    errorMessage = "",
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                activeJobSnapshot = finishedJob
                withContext(Dispatchers.IO) { store.save(finishedJob) }
                SdDownloadBus.update(
                    SdDownloadUiState(
                        job = finishedJob,
                        stageMessage = finishedJob.stageMessage,
                        progressPercent = 100,
                        isIndeterminate = false,
                        isPausing = false,
                        savedFilename = outcome.filename,
                        photosUploaded = outcome.photosUploaded
                    )
                )
            } catch (e: CancellationException) {
                if (!discardToken.get()) {
                    val msg = if (activeJob.completedDurationSec > 0) {
                        "Paused at ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} — tap Resume to continue."
                    } else {
                        "Stopped before 1st second was saved — tap Resume to start again."
                    }
                    activeJob = activeJob.copy(
                        status = SdDownloadStatus.PAUSED,
                        stageMessage = msg,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                    activeJobSnapshot = activeJob
                    runCatching { store.save(activeJob) }
                    SdDownloadBus.update(
                        SdDownloadUiState(
                            job = activeJob,
                            stageMessage = msg,
                            progressPercent = SdDownloadPlanner.computeProgressPercent(
                                activeJob.completedDurationSec, 0, activeJob.totalDurationSec
                            ),
                            isIndeterminate = false,
                            isPausing = false
                        )
                    )
                }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Background SD playback download failed", e)
                val errMsg = e.localizedMessage ?: "SD download failed."
                val savedNote = if (activeJob.completedDurationSec > 0) {
                    "Interrupted at ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} — progress saved. Tap Resume to continue."
                } else {
                    "Download interrupted before video started — tap Retry."
                }
                activeJob = activeJob.copy(
                    status = SdDownloadStatus.ERROR,
                    stageMessage = savedNote,
                    errorMessage = errMsg,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                activeJobSnapshot = activeJob
                withContext(Dispatchers.IO) { store.save(activeJob) }
                if (activeJob.isAutoPull) {
                    settingsRepo.updateSdAutoPullConfig {
                        it.copy(
                            lastRunTimestampMs = System.currentTimeMillis(),
                            lastRunSummary = savedNote,
                            lastRunSuccess = false
                        )
                    }
                }
                SdDownloadBus.update(
                    SdDownloadUiState(
                        job = activeJob,
                        stageMessage = activeJob.stageMessage,
                        progressPercent = SdDownloadPlanner.computeProgressPercent(
                            activeJob.completedDurationSec, 0, activeJob.totalDurationSec
                        ),
                        isIndeterminate = false,
                        isPausing = false
                    )
                )
            } finally {
                pauseWatchdogJob?.cancel()
                pauseWatchdogJob = null
                if (downloadJob?.isActive == false) {
                    downloadJob = null
                }
                stopForegroundCleanly()
            }
        }
    }

    private fun closeActiveSocketAsync() {
        val resource = activeResourceRef.getAndSet(null) ?: return
        Thread({
            runCatching { resource.close() }
        }, "SdProxyClose").apply {
            isDaemon = true
            start()
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ImouAIPolice:SdDownload")
            }
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(2 * 60 * 60 * 1000L) // Safety ceiling: 2 hours per session
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    private fun stopForegroundCleanly() {
        releaseWakeLock()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "SD Card Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows progress for background camera SD card downloads"
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun promoteForeground(
        title: String,
        text: String,
        percent: Int,
        indeterminate: Boolean,
        isPausing: Boolean
    ) {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val actionIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, SdDownloadForegroundService::class.java).apply {
                action = if (isPausing) ACTION_FORCE_STOP else ACTION_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent.coerceIn(0, 100), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, if (isPausing) "Stop Now" else "Pause", actionIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        pauseWatchdogJob?.cancel()
        pauseSignal.set(true)
        closeActiveSocketAsync()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
