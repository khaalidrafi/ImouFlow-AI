package com.example.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.IntentSender
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.example.ImouClipSyncApp
import com.example.data.local.ClipHistoryEntity
import com.example.guard.AiGuardForegroundService
import com.example.guard.GuardRuntimeBus
import com.example.guard.GuardWindowEvaluator
import com.example.media.ClipCaptureEngine
import com.example.media.LocalDeleteResult
import com.example.model.CameraSettings
import com.example.model.GuardConfig
import com.example.model.GuardRuntimeStatus
import com.example.model.GuardWindowMode
import com.example.model.PhotosSyncConfig
import com.example.model.QuotaAndAiState
import com.example.model.RoutingMode
import com.example.model.SdAutoPullConfig
import com.example.model.SdDownloadPlanner
import com.example.model.SdDownloadStatus
import com.example.model.SdDownloadUiState
import com.example.model.SdRecordSegment
import com.example.model.SdResumableDownload
import com.example.photos.PhotosConsentRequiredException
import com.example.work.CaptureWorker
import com.example.work.SdAutoPullWorker
import com.example.work.SdPullWindowPlan
import java.io.File
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ActionFeedbackState {
    data object Idle : ActionFeedbackState
    data class Working(val message: String) : ActionFeedbackState
    data class Success(val message: String) : ActionFeedbackState
    data class Error(val message: String) : ActionFeedbackState
}

sealed interface SdQueryState {
    data object Idle : SdQueryState
    data object Loading : SdQueryState
    data class Success(val segments: List<SdRecordSegment>) : SdQueryState
    data class Error(val message: String) : SdQueryState
}

sealed interface LivePreviewState {
    data object Inactive : LivePreviewState
    data object Connecting : LivePreviewState
    data class Active(val streamUrl: String, val isRtsp: Boolean, val label: String) : LivePreviewState
    data class Error(val message: String) : LivePreviewState
}

private data class PendingPhotosUploadRequest(
    val clipId: Long,
    val deleteLocalAfter: Boolean?
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as ImouClipSyncApp).container
    private val settingsRepo = container.settingsRepository
    private val historyRepo = container.clipHistoryRepository
    private val captureEngine = container.clipCaptureEngine
    private val imouApi = container.imouOpenApiClient
    private val scheduler = container.captureScheduler
    private val photosClient = container.googlePhotosClient
    private val mediaSaver = container.mediaStoreClipSaver
    private val sdDownloadStore = container.sdDownloadStore

    val cameraSettings: StateFlow<CameraSettings> = settingsRepo.cameraSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CameraSettings())

    val guardConfig: StateFlow<GuardConfig> = settingsRepo.guardConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GuardConfig())

    val photosSyncConfig: StateFlow<PhotosSyncConfig> = settingsRepo.photosSyncConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PhotosSyncConfig())

    val quotaAndAiState: StateFlow<QuotaAndAiState> = settingsRepo.quotaAndAiState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QuotaAndAiState())

    val sdAutoPullConfig: StateFlow<SdAutoPullConfig> = settingsRepo.sdAutoPullConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SdAutoPullConfig())

    val guardRuntimeStatus: StateFlow<GuardRuntimeStatus> = GuardRuntimeBus.status

    val clipHistory: StateFlow<List<ClipHistoryEntity>> = historyRepo.clips
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _captureFeedback = MutableStateFlow<ActionFeedbackState>(ActionFeedbackState.Idle)
    val captureFeedback: StateFlow<ActionFeedbackState> = _captureFeedback.asStateFlow()

    private val _sdQueryState = MutableStateFlow<SdQueryState>(SdQueryState.Idle)
    val sdQueryState: StateFlow<SdQueryState> = _sdQueryState.asStateFlow()

    private val _sdDownloadFeedback = MutableStateFlow<ActionFeedbackState>(ActionFeedbackState.Idle)
    val sdDownloadFeedback: StateFlow<ActionFeedbackState> = _sdDownloadFeedback.asStateFlow()

    private val _sdDownloadUiState = MutableStateFlow(SdDownloadUiState())
    val sdDownloadUiState: StateFlow<SdDownloadUiState> = _sdDownloadUiState.asStateFlow()

    private val _sdAutoPullFeedback = MutableStateFlow<ActionFeedbackState>(ActionFeedbackState.Idle)
    val sdAutoPullFeedback: StateFlow<ActionFeedbackState> = _sdAutoPullFeedback.asStateFlow()

    private val _settingsTestFeedback = MutableStateFlow<ActionFeedbackState>(ActionFeedbackState.Idle)
    val settingsTestFeedback: StateFlow<ActionFeedbackState> = _settingsTestFeedback.asStateFlow()

    private val _rtspTestFeedback = MutableStateFlow<ActionFeedbackState>(ActionFeedbackState.Idle)
    val rtspTestFeedback: StateFlow<ActionFeedbackState> = _rtspTestFeedback.asStateFlow()

    private val _photosFeedback = MutableStateFlow<ActionFeedbackState>(ActionFeedbackState.Idle)
    val photosFeedback: StateFlow<ActionFeedbackState> = _photosFeedback.asStateFlow()

    private val _photosAuthorized = MutableStateFlow(false)
    val photosAuthorized: StateFlow<Boolean> = _photosAuthorized.asStateFlow()

    private val _pendingPhotosConsentSender = MutableStateFlow<IntentSender?>(null)
    val pendingPhotosConsentSender: StateFlow<IntentSender?> = _pendingPhotosConsentSender.asStateFlow()

    private val _pendingLocalDeleteSender = MutableStateFlow<IntentSender?>(null)
    val pendingLocalDeleteSender: StateFlow<IntentSender?> = _pendingLocalDeleteSender.asStateFlow()

    private val _livePreviewState = MutableStateFlow<LivePreviewState>(LivePreviewState.Inactive)
    val livePreviewState: StateFlow<LivePreviewState> = _livePreviewState.asStateFlow()

    private var captureWorkObserverJob: Job? = null
    private var sdAutoPullObserverJob: Job? = null
    private var sdDownloadJob: Job? = null
    private var sdPauseSignal = AtomicBoolean(false)
    private var sdDiscardSignal = AtomicBoolean(false)
    private var pendingResumeAfterPause = AtomicBoolean(false)
    private var pendingUploadRequest: PendingPhotosUploadRequest? = null
    private var pendingDeleteClipId: Long? = null

    init {
        checkPhotosAuthStatus()
        restoreSavedSdDownload()
    }

    fun triggerCaptureNow() {
        val currentFolder = cameraSettings.value.dcimSubfolder
        val workId = scheduler.triggerCaptureNow()
        _captureFeedback.value = ActionFeedbackState.Working("Capturing clip to DCIM/$currentFolder...")
        captureWorkObserverJob?.cancel()
        captureWorkObserverJob = viewModelScope.launch {
            scheduler.observeWorkInfo(workId).collect { info ->
                when (info?.state) {
                    WorkInfo.State.SUCCEEDED -> {
                        val file = info.outputData.getString(CaptureWorker.KEY_FILENAME) ?: "clip.mp4"
                        val mode = info.outputData.getString(CaptureWorker.KEY_SOURCE_MODE) ?: "Capture"
                        val photosUploaded = info.outputData.getBoolean(CaptureWorker.KEY_PHOTOS_UPLOADED, false)
                        val localDeleted = info.outputData.getBoolean(CaptureWorker.KEY_LOCAL_DELETED, false)
                        val suffix = when {
                            photosUploaded && localDeleted -> " • Uploaded to Photos & local deleted"
                            photosUploaded -> " • Uploaded to Google Photos"
                            else -> " in DCIM/$currentFolder"
                        }
                        _captureFeedback.value = ActionFeedbackState.Success("Saved $file ($mode)$suffix")
                    }
                    WorkInfo.State.FAILED -> {
                        val err = info.outputData.getString(CaptureWorker.KEY_ERROR_MSG) ?: "Capture failed."
                        _captureFeedback.value = ActionFeedbackState.Error(err)
                    }
                    WorkInfo.State.CANCELLED -> {
                        _captureFeedback.value = ActionFeedbackState.Idle
                    }
                    else -> Unit
                }
            }
        }
    }

    fun clearCaptureFeedback() {
        _captureFeedback.value = ActionFeedbackState.Idle
    }

    fun updateClipDuration(seconds: Int) {
        viewModelScope.launch {
            settingsRepo.updateCameraSettings { it.copy(clipDurationSec = seconds.coerceIn(5, 120)) }
        }
    }

    fun updateRoutingMode(mode: RoutingMode) {
        viewModelScope.launch {
            settingsRepo.updateCameraSettings { it.copy(routingMode = mode) }
        }
    }

    fun updateSchedule(intervalMinutes: Long, wifiOnly: Boolean) {
        viewModelScope.launch {
            val normalized = if (intervalMinutes <= 0L) 0L else intervalMinutes.coerceAtLeast(15L)
            settingsRepo.updateCameraSettings {
                it.copy(scheduleIntervalMinutes = normalized, scheduleWifiOnly = wifiOnly)
            }
            scheduler.applySchedule(normalized, wifiOnly)
        }
    }

    fun updateCameraSettings(transform: (CameraSettings) -> CameraSettings) {
        viewModelScope.launch {
            settingsRepo.updateCameraSettings(transform)
        }
    }

    fun updatePhotosSyncConfig(transform: (PhotosSyncConfig) -> PhotosSyncConfig) {
        viewModelScope.launch {
            settingsRepo.updatePhotosSyncConfig(transform)
        }
    }

    fun checkPhotosAuthStatus() {
        viewModelScope.launch {
            _photosAuthorized.value = photosClient.isAuthorizedSilently()
        }
    }

    fun authorizeGooglePhotos() {
        viewModelScope.launch {
            _photosFeedback.value = ActionFeedbackState.Working("Checking Google Photos API authorization...")
            try {
                photosClient.requestAccessToken()
                _photosAuthorized.value = true
                _photosFeedback.value = ActionFeedbackState.Success("Google Photos API authorized and ready.")
            } catch (consent: PhotosConsentRequiredException) {
                pendingUploadRequest = null
                _pendingPhotosConsentSender.value = consent.intentSender
                _photosFeedback.value = ActionFeedbackState.Working("Waiting for Google Photos OAuth consent...")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _photosAuthorized.value = false
                _photosFeedback.value = ActionFeedbackState.Error(
                    e.localizedMessage ?: "Google Photos authorization failed."
                )
            }
        }
    }

    fun consumePhotosConsentSender() {
        _pendingPhotosConsentSender.value = null
    }

    fun onPhotosConsentResult(resultCode: Int, data: Intent?) {
        _pendingPhotosConsentSender.value = null
        if (resultCode != Activity.RESULT_OK || data == null) {
            pendingUploadRequest = null
            _photosAuthorized.value = false
            _photosFeedback.value = ActionFeedbackState.Error(
                photosClient.diagnoseConsentFailure(resultCode, data)
            )
            return
        }
        viewModelScope.launch {
            try {
                val token = photosClient.extractTokenFromIntent(data)
                _photosAuthorized.value = true
                val pending = pendingUploadRequest
                pendingUploadRequest = null
                if (pending != null) {
                    uploadClipToPhotos(
                        clipId = pending.clipId,
                        deleteLocalAfter = pending.deleteLocalAfter,
                        tokenOverride = token
                    )
                } else {
                    _photosFeedback.value = ActionFeedbackState.Success("Google Photos API authorized!")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _photosAuthorized.value = false
                _photosFeedback.value = ActionFeedbackState.Error(
                    photosClient.diagnoseConsentFailure(resultCode, data)
                )
            }
        }
    }

    fun dismissPhotosConsent() {
        _pendingPhotosConsentSender.value = null
        pendingUploadRequest = null
    }

    fun uploadClipToPhotos(
        clipId: Long,
        deleteLocalAfter: Boolean? = null,
        tokenOverride: String? = null
    ) {
        viewModelScope.launch {
            _photosFeedback.value = ActionFeedbackState.Working("Uploading clip to Google Photos...")
            try {
                val outcome = photosClient.uploadClipById(
                    clipId = clipId,
                    forceDeleteLocalAfter = deleteLocalAfter,
                    tokenOverride = tokenOverride
                )
                _photosAuthorized.value = true
                when (val deleteRes = outcome.localDeleteResult) {
                    null -> {
                        _photosFeedback.value = ActionFeedbackState.Success(
                            "Uploaded to Google Photos (kept local copy)."
                        )
                    }
                    LocalDeleteResult.Deleted -> {
                        _photosFeedback.value = ActionFeedbackState.Success(
                            "Uploaded to Google Photos and deleted local file."
                        )
                    }
                    is LocalDeleteResult.RequiresConfirmation -> {
                        pendingDeleteClipId = clipId
                        _pendingLocalDeleteSender.value = deleteRes.intentSender
                        _photosFeedback.value = ActionFeedbackState.Working(
                            "Uploaded to Google Photos. Confirm local MediaStore deletion..."
                        )
                    }
                    is LocalDeleteResult.Failed -> {
                        _photosFeedback.value = ActionFeedbackState.Error(
                            "Uploaded to Google Photos, but local delete failed: ${deleteRes.reason}"
                        )
                    }
                }
            } catch (consent: PhotosConsentRequiredException) {
                pendingUploadRequest = PendingPhotosUploadRequest(clipId, deleteLocalAfter)
                _pendingPhotosConsentSender.value = consent.intentSender
                _photosFeedback.value = ActionFeedbackState.Working("Grant Google Photos permission to upload...")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "Photos upload failed", e)
                _photosFeedback.value = ActionFeedbackState.Error(
                    e.localizedMessage ?: "Google Photos upload failed."
                )
            }
        }
    }

    fun deleteLocalClipFile(clipId: Long) {
        viewModelScope.launch {
            val clip = historyRepo.getClipById(clipId) ?: return@launch
            if (clip.localDeleted) return@launch
            _photosFeedback.value = ActionFeedbackState.Working("Deleting local file ${clip.filename}...")
            when (val res = mediaSaver.deleteLocalMedia(clip.mediaStoreUri)) {
                LocalDeleteResult.Deleted -> {
                    historyRepo.markLocalDeleted(clipId, true)
                    _photosFeedback.value = ActionFeedbackState.Success("Deleted local file ${clip.filename}.")
                }
                is LocalDeleteResult.RequiresConfirmation -> {
                    pendingDeleteClipId = clipId
                    _pendingLocalDeleteSender.value = res.intentSender
                }
                is LocalDeleteResult.Failed -> {
                    _photosFeedback.value = ActionFeedbackState.Error(res.reason)
                }
            }
        }
    }

    fun onLocalDeleteConfirmed(resultOk: Boolean) {
        _pendingLocalDeleteSender.value = null
        val clipId = pendingDeleteClipId
        pendingDeleteClipId = null
        if (resultOk && clipId != null) {
            viewModelScope.launch {
                historyRepo.markLocalDeleted(clipId, true)
                _photosFeedback.value = ActionFeedbackState.Success("Local MediaStore file deleted.")
            }
        } else if (!resultOk) {
            _photosFeedback.value = ActionFeedbackState.Error("Local file deletion was cancelled.")
        }
    }

    fun startLivePreview() {
        viewModelScope.launch {
            _livePreviewState.value = LivePreviewState.Connecting
            try {
                val settings = settingsRepo.getCameraSettingsOnce()
                when (settings.routingMode) {
                    RoutingMode.RTSP_ONLY -> {
                        requireRtspConfigured(settings)
                        val url = ClipCaptureEngine.buildLiveRtspUrl(settings)
                        _livePreviewState.value = LivePreviewState.Active(url, true, "RTSP TCP (0 MB Quota)")
                    }
                    RoutingMode.CLOUD_API_ONLY -> {
                        val hls = imouApi.getLiveHlsUrl(settings)
                        _livePreviewState.value = LivePreviewState.Active(hls, false, "Imou Cloud HLS")
                    }
                    RoutingMode.AUTO -> {
                        if (settings.cameraIp.isNotBlank() && settings.safetyCode.isNotBlank()) {
                            val reachable = probeTcpPort(settings.cameraIp, settings.rtspPort)
                            if (reachable) {
                                val url = ClipCaptureEngine.buildLiveRtspUrl(settings)
                                _livePreviewState.value = LivePreviewState.Active(url, true, "Auto -> RTSP TCP")
                                return@launch
                            }
                        }
                        if (settings.appId.isNotBlank() && settings.appSecret.isNotBlank() && settings.deviceId.isNotBlank()) {
                            val hls = imouApi.getLiveHlsUrl(settings)
                            _livePreviewState.value = LivePreviewState.Active(hls, false, "Auto -> Cloud HLS")
                        } else {
                            _livePreviewState.value = LivePreviewState.Error(
                                "Camera RTSP unreachable and Cloud API credentials not configured."
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _livePreviewState.value = LivePreviewState.Error(e.localizedMessage ?: "Preview failed")
            }
        }
    }

    fun stopLivePreview() {
        _livePreviewState.value = LivePreviewState.Inactive
    }

    private fun restoreSavedSdDownload() {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = sdDownloadStore.load() ?: return@launch
            if (saved.status == SdDownloadStatus.IDLE) return@launch
            val pct = SdDownloadPlanner.computeProgressPercent(
                completedDurationSec = saved.completedDurationSec,
                activeChunkElapsedSec = 0,
                totalDurationSec = saved.totalDurationSec,
                isCompleted = saved.status == SdDownloadStatus.COMPLETED
            )
            _sdDownloadUiState.value = SdDownloadUiState(
                job = saved,
                stageMessage = saved.stageMessage,
                progressPercent = pct,
                isIndeterminate = false
            )
        }
    }

    fun downloadSdSegment(
        date: LocalDate,
        startHour: Int,
        startMin: Int,
        endHour: Int,
        endMin: Int,
        forceRestart: Boolean = false
    ) {
        if (sdDownloadJob?.isActive == true) return
        viewModelScope.launch {
            val settings = settingsRepo.getCameraSettingsOnce()
            val zone = ZoneId.systemDefault()
            val startDt = LocalDateTime.of(date, LocalTime.of(startHour, startMin, 0))
            var endDt = LocalDateTime.of(date, LocalTime.of(endHour, endMin, 0))
            if (!endDt.isAfter(startDt)) {
                endDt = endDt.plusDays(1)
            }
            val startMs = startDt.atZone(zone).toInstant().toEpochMilli()
            val endMs = endDt.atZone(zone).toInstant().toEpochMilli()
            val requestedJobId = SdDownloadPlanner.buildJobId(startMs, endMs, zone)

            val existing = _sdDownloadUiState.value.job
                ?: withContext(Dispatchers.IO) { sdDownloadStore.load() }
            if (!forceRestart &&
                existing != null &&
                existing.jobId == requestedJobId &&
                existing.status != SdDownloadStatus.COMPLETED &&
                existing.completedDurationSec > 0
            ) {
                val resumed = existing.copy(
                    status = SdDownloadStatus.DOWNLOADING,
                    stageMessage = "Resuming from ${SdDownloadPlanner.formatDuration(existing.completedDurationSec)}...",
                    errorMessage = "",
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                runSdDownloadLoop(resumed)
                return@launch
            }

            withContext(Dispatchers.IO) { sdDownloadStore.clearAll() }
            val job = SdDownloadPlanner.createJob(
                startEpochMs = startMs,
                endEpochMs = endMs,
                dcimSubfolder = settings.dcimSubfolder,
                sdFilePrefix = settings.sdFilePrefix,
                preferHd = (settings.streamSubtype == 0),
                isAutoPull = false,
                zoneId = zone
            )
            withContext(Dispatchers.IO) { sdDownloadStore.save(job) }
            runSdDownloadLoop(job)
        }
    }

    fun resumeSdDownload() {
        val currentState = _sdDownloadUiState.value
        val existing = currentState.job ?: return
        if (existing.status == SdDownloadStatus.COMPLETED) return
        if (sdDownloadJob?.isActive == true) {
            if (currentState.isPausing) {
                pendingResumeAfterPause.set(true)
                _sdDownloadUiState.value = currentState.copy(
                    stageMessage = "Resuming right after current part finishes saving..."
                )
            }
            return
        }
        val resumed = existing.copy(
            status = SdDownloadStatus.DOWNLOADING,
            stageMessage = if (existing.completedDurationSec > 0) {
                "Resuming from ${SdDownloadPlanner.formatDuration(existing.completedDurationSec)}..."
            } else {
                "Connecting to camera RTSP..."
            },
            errorMessage = "",
            updatedAtEpochMs = System.currentTimeMillis()
        )
        runSdDownloadLoop(resumed)
    }

    fun pauseSdDownload(reasonMessage: String = "Paused — tap Resume to continue.") {
        pendingResumeAfterPause.set(false)
        val current = _sdDownloadUiState.value.job ?: return
        if (current.status != SdDownloadStatus.DOWNLOADING) return
        sdPauseSignal.set(true)
        _sdDownloadUiState.value = _sdDownloadUiState.value.copy(
            isPausing = true,
            stageMessage = if (_sdDownloadUiState.value.activeChunkElapsedSec > 0) {
                "Saving downloaded part before pausing..."
            } else {
                reasonMessage
            }
        )
    }

    fun pauseSdDownloadForBackground() {
        pendingResumeAfterPause.set(false)
        val current = _sdDownloadUiState.value.job ?: return
        if (current.status != SdDownloadStatus.DOWNLOADING) return
        pauseSdDownload("Paused when you left the app — tap Resume to continue.")
    }

    fun discardSdDownload() {
        pendingResumeAfterPause.set(false)
        sdDiscardSignal.set(true)
        sdPauseSignal.set(true)
        val existingJob = sdDownloadJob
        sdDownloadJob = null
        val jobToClear = _sdDownloadUiState.value.job
        _sdDownloadUiState.value = SdDownloadUiState()
        _sdDownloadFeedback.value = ActionFeedbackState.Idle
        _sdAutoPullFeedback.value = ActionFeedbackState.Idle
        viewModelScope.launch(Dispatchers.IO) {
            existingJob?.cancel()
            if (jobToClear != null) {
                sdDownloadStore.clearJobFiles(jobToClear)
            }
            sdDownloadStore.clearAll()
        }
    }

    fun dismissCompletedSdDownload() {
        _sdDownloadUiState.value = SdDownloadUiState()
        _sdDownloadFeedback.value = ActionFeedbackState.Idle
        viewModelScope.launch(Dispatchers.IO) {
            sdDownloadStore.clearAll()
        }
    }

    private fun commitChunkIfValid(
        job: SdResumableDownload,
        chunkFile: File,
        result: com.example.media.RecordingResult
    ): SdResumableDownload {
        if (result.framesWritten <= 0 || result.elapsedSec < 1) return job
        if (!chunkFile.exists() || chunkFile.length() <= 0L) return job
        if (chunkFile.absolutePath in job.completedChunkPaths) return job

        val newChunks = job.completedChunkPaths + chunkFile.absolutePath
        val newDurations = if (job.chunkDurationsSec.size == job.completedChunkPaths.size) {
            job.chunkDurationsSec + result.elapsedSec
        } else {
            emptyList()
        }
        val newDuration = (job.completedDurationSec + result.elapsedSec)
            .coerceAtMost(job.totalDurationSec)
        val newBytes = job.completedBytes + result.sizeBytes
        val newEstimate = SdDownloadPlanner.estimateTotalBytes(
            totalDurationSec = job.totalDurationSec,
            observedBytes = newBytes,
            observedSec = newDuration,
            preferHd = job.preferHd
        )
        return job.copy(
            completedChunkPaths = newChunks,
            chunkDurationsSec = newDurations,
            completedDurationSec = newDuration,
            completedBytes = newBytes,
            estimatedTotalBytes = newEstimate,
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    private fun runSdDownloadLoop(initialJob: SdResumableDownload) {
        sdPauseSignal = AtomicBoolean(false)
        sdDiscardSignal = AtomicBoolean(false)
        pendingResumeAfterPause.set(false)
        val pauseToken = sdPauseSignal
        val discardToken = sdDiscardSignal
        var activeJob = initialJob

        _sdDownloadFeedback.value = ActionFeedbackState.Idle
        _sdDownloadUiState.value = SdDownloadUiState(
            job = activeJob,
            stageMessage = activeJob.stageMessage,
            progressPercent = SdDownloadPlanner.computeProgressPercent(
                activeJob.completedDurationSec, 0, activeJob.totalDurationSec
            ),
            isIndeterminate = activeJob.completedDurationSec == 0
        )

        sdDownloadJob = viewModelScope.launch {
            try {
                val settings = settingsRepo.getCameraSettingsOnce()
                val zone = ZoneId.systemDefault()
                withContext(Dispatchers.IO) { sdDownloadStore.save(activeJob) }

                while (true) {
                    if (pauseToken.get()) {
                        activeJob = activeJob.copy(
                            status = SdDownloadStatus.PAUSED,
                            stageMessage = if (activeJob.completedDurationSec > 0) {
                                "Paused — tap Resume to continue."
                            } else {
                                "Paused before video started — tap Resume to retry."
                            },
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                        withContext(Dispatchers.IO) { sdDownloadStore.save(activeJob) }
                        _sdDownloadUiState.value = _sdDownloadUiState.value.copy(
                            job = activeJob,
                            activeChunkElapsedSec = 0,
                            activeChunkBytes = 0L,
                            bytesPerSec = 0L,
                            stageMessage = activeJob.stageMessage,
                            isIndeterminate = false,
                            progressPercent = SdDownloadPlanner.computeProgressPercent(
                                activeJob.completedDurationSec, 0, activeJob.totalDurationSec
                            )
                        )
                        return@launch
                    }

                    val chunk = SdDownloadPlanner.computeNextChunk(activeJob, zoneId = zone) ?: break
                    val jobDir = withContext(Dispatchers.IO) { sdDownloadStore.getJobDir(activeJob.jobId) }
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
                        onProgress = { stage, elapsedSec, chunkBytes, networkBytes ->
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
                            _sdDownloadUiState.value = SdDownloadUiState(
                                job = activeJob.copy(estimatedTotalBytes = updatedEstimate),
                                activeChunkElapsedSec = elapsedSec,
                                activeChunkBytes = chunkBytes,
                                networkBytesReceived = networkBytes,
                                bytesPerSec = smoothedRate,
                                stageMessage = if (pauseToken.get()) "Saving downloaded part before pausing..." else stage,
                                progressPercent = updatedPct,
                                isIndeterminate = (chunkBytes == 0L && elapsedSec == 0 && activeJob.completedDurationSec == 0),
                                isPausing = pauseToken.get()
                            )
                        },
                        onPartialChunkSaved = { partialResult ->
                            if (!discardToken.get()) {
                                activeJob = commitChunkIfValid(activeJob, chunkFile, partialResult)
                            }
                        },
                        onSubtypeFallback = { newPreferHd ->
                            activeJob = activeJob.copy(preferHd = newPreferHd)
                        }
                    )

                    val updatedJob = commitChunkIfValid(activeJob, chunkFile, result)
                    if (updatedJob !== activeJob) {
                        activeJob = updatedJob
                        withContext(Dispatchers.IO) { sdDownloadStore.save(activeJob) }
                    }

                    if (result.wasPausedEarly || pauseToken.get()) {
                        val pausedMsg = if (activeJob.completedDurationSec > 0) {
                            "Paused at ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} — tap Resume to continue."
                        } else {
                            val detail = result.diagnosticMessage.ifBlank { "Keep the app open until the bar starts moving." }
                            "Paused before 1st second was saved — $detail"
                        }
                        activeJob = activeJob.copy(
                            status = SdDownloadStatus.PAUSED,
                            stageMessage = pausedMsg,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                        withContext(Dispatchers.IO) { sdDownloadStore.save(activeJob) }
                        _sdDownloadUiState.value = SdDownloadUiState(
                            job = activeJob,
                            stageMessage = activeJob.stageMessage,
                            progressPercent = SdDownloadPlanner.computeProgressPercent(
                                activeJob.completedDurationSec, 0, activeJob.totalDurationSec
                            ),
                            isIndeterminate = false,
                            isPausing = false
                        )
                        sdDownloadJob = null
                        if (pendingResumeAfterPause.compareAndSet(true, false) && !discardToken.get()) {
                            resumeSdDownload()
                        }
                        return@launch
                    }
                }

                // All chunks complete — merge losslessly and save to DCIM MediaStore
                _sdDownloadUiState.value = _sdDownloadUiState.value.copy(
                    stageMessage = "Finalizing MP4 & saving to DCIM/${activeJob.dcimSubfolder}...",
                    progressPercent = 99,
                    isIndeterminate = false,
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
                    _sdAutoPullFeedback.value = ActionFeedbackState.Success(summary)
                }

                withContext(Dispatchers.IO) {
                    sdDownloadStore.clearJobFiles(activeJob)
                }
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
                withContext(Dispatchers.IO) { sdDownloadStore.save(finishedJob) }
                _sdDownloadUiState.value = SdDownloadUiState(
                    job = finishedJob,
                    stageMessage = finishedJob.stageMessage,
                    progressPercent = 100,
                    isIndeterminate = false,
                    isPausing = false,
                    savedFilename = outcome.filename,
                    photosUploaded = outcome.photosUploaded
                )
            } catch (e: CancellationException) {
                if (!discardToken.get()) {
                    activeJob = activeJob.copy(
                        status = SdDownloadStatus.PAUSED,
                        stageMessage = if (activeJob.completedDurationSec > 0) {
                            "Paused at ${SdDownloadPlanner.formatDuration(activeJob.completedDurationSec)} — tap Resume to continue."
                        } else {
                            "Paused — tap Resume to continue."
                        },
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                    runCatching { sdDownloadStore.save(activeJob) }
                }
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "SD playback download failed", e)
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
                withContext(Dispatchers.IO) { sdDownloadStore.save(activeJob) }
                if (activeJob.isAutoPull) {
                    settingsRepo.updateSdAutoPullConfig {
                        it.copy(
                            lastRunTimestampMs = System.currentTimeMillis(),
                            lastRunSummary = savedNote,
                            lastRunSuccess = false
                        )
                    }
                    _sdAutoPullFeedback.value = ActionFeedbackState.Error(errMsg)
                }
                _sdDownloadUiState.value = SdDownloadUiState(
                    job = activeJob,
                    stageMessage = activeJob.stageMessage,
                    progressPercent = SdDownloadPlanner.computeProgressPercent(
                        activeJob.completedDurationSec, 0, activeJob.totalDurationSec
                    ),
                    isIndeterminate = false,
                    isPausing = false
                )
            } finally {
                if (sdDownloadJob?.isActive == false) {
                    sdDownloadJob = null
                }
            }
        }
    }

    override fun onCleared() {
        sdPauseSignal.set(true)
        super.onCleared()
    }

    fun queryCloudSdRecords(
        date: LocalDate,
        startHour: Int,
        startMin: Int,
        endHour: Int,
        endMin: Int
    ) {
        viewModelScope.launch {
            _sdQueryState.value = SdQueryState.Loading
            try {
                val settings = settingsRepo.getCameraSettingsOnce()
                val startDt = LocalDateTime.of(date, LocalTime.of(startHour, startMin, 0))
                var endDt = LocalDateTime.of(date, LocalTime.of(endHour, endMin, 0))
                if (!endDt.isAfter(startDt)) {
                    endDt = endDt.plusDays(1)
                }
                val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
                val records = imouApi.queryLocalRecords(
                    settings = settings,
                    beginTime = startDt.format(fmt),
                    endTime = endDt.format(fmt)
                )
                _sdQueryState.value = SdQueryState.Success(records)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _sdQueryState.value = SdQueryState.Error(e.localizedMessage ?: "Cloud record query failed")
            }
        }
    }

    fun updateSdAutoPullConfig(transform: (SdAutoPullConfig) -> SdAutoPullConfig) {
        viewModelScope.launch {
            val previous = settingsRepo.getSdAutoPullConfigOnce()
            settingsRepo.updateSdAutoPullConfig(transform)
            val updated = settingsRepo.getSdAutoPullConfigOnce()
            if (previous.enabled != updated.enabled ||
                previous.intervalMinutes != updated.intervalMinutes ||
                previous.wifiOnly != updated.wifiOnly
            ) {
                scheduler.applySdAutoPullSchedule(updated)
            }
        }
    }

    fun triggerSdAutoPullNow() {
        val existing = _sdDownloadUiState.value.job
        if (existing != null &&
            existing.isAutoPull &&
            existing.status != SdDownloadStatus.COMPLETED &&
            existing.completedDurationSec > 0
        ) {
            resumeSdDownload()
            return
        }
        if (sdDownloadJob?.isActive == true) return
        viewModelScope.launch {
            val cfg = settingsRepo.getSdAutoPullConfigOnce()
            val settings = settingsRepo.getCameraSettingsOnce()
            val plan = SdAutoPullWorker.computeSdPullWindow(
                config = cfg,
                nowMs = System.currentTimeMillis(),
                isManual = true
            )
            if (plan is SdPullWindowPlan.Pull) {
                _sdAutoPullFeedback.value = ActionFeedbackState.Idle
                withContext(Dispatchers.IO) { sdDownloadStore.clearAll() }
                val job = SdDownloadPlanner.createJob(
                    startEpochMs = plan.startEpochMs,
                    endEpochMs = plan.endEpochMs,
                    dcimSubfolder = settings.dcimSubfolder,
                    sdFilePrefix = settings.sdFilePrefix,
                    preferHd = (settings.streamSubtype == 0),
                    isAutoPull = true
                )
                withContext(Dispatchers.IO) { sdDownloadStore.save(job) }
                runSdDownloadLoop(job)
            }
        }
    }

    fun updateGuardConfig(transform: (GuardConfig) -> GuardConfig) {
        viewModelScope.launch {
            settingsRepo.updateGuardConfig(transform)
        }
    }

    fun armGuard() {
        viewModelScope.launch {
            val current = settingsRepo.getGuardConfigOnce()
            val now = System.currentTimeMillis()
            val targetMs = when (current.windowMode) {
                GuardWindowMode.COUNTDOWN -> now + (current.countdownMinutes * 60_000L)
                GuardWindowMode.UNTIL_CLOCK_TIME -> GuardWindowEvaluator.computeUntilEpochMs(current.untilMinuteOfDay, now)
                else -> 0L
            }
            settingsRepo.updateGuardConfig {
                it.copy(armed = true, activeUntilEpochMs = targetMs)
            }
            AiGuardForegroundService.start(getApplication())
        }
    }

    fun stopGuardNow() {
        viewModelScope.launch {
            settingsRepo.updateGuardConfig { it.copy(armed = false, activeUntilEpochMs = 0L) }
            AiGuardForegroundService.stop(getApplication())
        }
    }

    fun silenceAlarm() {
        AiGuardForegroundService.silenceAlarm(getApplication())
    }

    fun saveCameraSettings(updated: CameraSettings) {
        viewModelScope.launch {
            settingsRepo.updateCameraSettings { updated }
            imouApi.clearHlsCache()
            scheduler.applySchedule(updated.scheduleIntervalMinutes, updated.scheduleWifiOnly)
            _settingsTestFeedback.value = ActionFeedbackState.Success("All configuration settings saved.")
        }
    }

    fun testRtspConnection(settings: CameraSettings) {
        viewModelScope.launch {
            val host = settings.cameraIp.trim()
            val port = settings.rtspPort
            val timeoutSec = settings.rtspTimeoutSec.coerceIn(3, 15)
            _rtspTestFeedback.value = ActionFeedbackState.Working(
                "Saving settings & probing TCP $host:$port (up to ${timeoutSec}s)..."
            )
            try {
                requireRtspConfigured(settings)
                settingsRepo.updateCameraSettings { settings }
                imouApi.clearHlsCache()
                scheduler.applySchedule(settings.scheduleIntervalMinutes, settings.scheduleWifiOnly)

                val probe = probeTcpPortDetailed(host, port, timeoutSec * 1000)
                _rtspTestFeedback.value = if (probe.isSuccess) {
                    val ms = probe.getOrThrow()
                    ActionFeedbackState.Success(
                        "Saved & reachable! TCP handshake to $host:$port succeeded in ${ms}ms. Ready for live stream & guard."
                    )
                } else {
                    val reason = when (val err = probe.exceptionOrNull()) {
                        is UnknownHostException ->
                            "Could not resolve host '$host'. Check the camera IP address."
                        is SocketTimeoutException ->
                            "Timed out after ${timeoutSec}s reaching $host:$port. Ensure phone & camera are on the same Wi-Fi/LAN."
                        is ConnectException ->
                            "Connection refused at $host:$port. Confirm RTSP is enabled on the camera and port is correct."
                        else ->
                            err?.localizedMessage ?: "Unable to connect to $host:$port."
                    }
                    ActionFeedbackState.Error("Saved settings, but RTSP socket test failed: $reason")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _rtspTestFeedback.value = ActionFeedbackState.Error(
                    e.localizedMessage ?: "RTSP test failed."
                )
            }
        }
    }

    fun testCloudApiAuth(settings: CameraSettings) {
        viewModelScope.launch {
            _settingsTestFeedback.value = ActionFeedbackState.Working("Authenticating with Imou Open Platform...")
            try {
                settingsRepo.updateCameraSettings { settings }
                val token = imouApi.fetchAccessToken(settings, forceRefresh = true)
                _settingsTestFeedback.value = ActionFeedbackState.Success(
                    "Imou accessToken verified (${token.take(10)}...)."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _settingsTestFeedback.value = ActionFeedbackState.Error(e.localizedMessage ?: "Imou API auth failed")
            }
        }
    }

    fun resetMonthlyQuota() {
        viewModelScope.launch {
            settingsRepo.resetCloudQuota()
            imouApi.clearHlsCache()
            _settingsTestFeedback.value = ActionFeedbackState.Success("Monthly Cloud MB quota counter reset to 0 MB.")
        }
    }

    fun resetTier1Cooldown() {
        viewModelScope.launch {
            settingsRepo.setTier1CooldownUntil(0L)
            _settingsTestFeedback.value = ActionFeedbackState.Success("Cloud Gemini Tier 1 re-enabled.")
        }
    }

    fun deleteClipRecord(id: Long) {
        viewModelScope.launch {
            historyRepo.deleteClip(id)
        }
    }

    private fun requireRtspConfigured(settings: CameraSettings) {
        if (settings.cameraIp.isBlank() || settings.safetyCode.isBlank()) {
            throw IllegalArgumentException("Camera IP and Safety Code are required.")
        }
    }

    private suspend fun probeTcpPort(host: String, port: Int): Boolean =
        probeTcpPortDetailed(host, port, 3_000).isSuccess

    private suspend fun probeTcpPortDetailed(
        host: String,
        port: Int,
        timeoutMs: Int
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val startNs = System.nanoTime()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host.trim(), port), timeoutMs)
            }
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.2f MB", mb)
    } else {
        String.format(Locale.US, "%d KB", (bytes / 1024L).coerceAtLeast(1L))
    }
}
