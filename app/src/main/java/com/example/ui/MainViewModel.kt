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
import com.example.media.SdDownloadBus
import com.example.media.SdDownloadForegroundService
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

    val sdDownloadUiState: StateFlow<SdDownloadUiState> = SdDownloadBus.state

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
            // If foreground service is already driving live state, don't overwrite it with disk snapshot
            if (SdDownloadBus.state.value.job?.status == SdDownloadStatus.DOWNLOADING) return@launch
            val saved = sdDownloadStore.load() ?: return@launch
            if (saved.status == SdDownloadStatus.IDLE) return@launch
            val pct = SdDownloadPlanner.computeProgressPercent(
                completedDurationSec = saved.completedDurationSec,
                activeChunkElapsedSec = 0,
                totalDurationSec = saved.totalDurationSec,
                isCompleted = saved.status == SdDownloadStatus.COMPLETED
            )
            SdDownloadBus.update(
                SdDownloadUiState(
                    job = saved,
                    stageMessage = saved.stageMessage,
                    progressPercent = pct,
                    isIndeterminate = false,
                    isPausing = false
                )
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
        if (SdDownloadBus.state.value.job?.status == SdDownloadStatus.DOWNLOADING) return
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

            val existing = SdDownloadBus.state.value.job
                ?: withContext(Dispatchers.IO) { sdDownloadStore.load() }
            if (!forceRestart &&
                existing != null &&
                existing.jobId == requestedJobId &&
                existing.status != SdDownloadStatus.COMPLETED &&
                existing.completedDurationSec > 0
            ) {
                SdDownloadForegroundService.startOrResume(getApplication())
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
            ).copy(status = SdDownloadStatus.PAUSED)
            withContext(Dispatchers.IO) { sdDownloadStore.save(job) }
            SdDownloadForegroundService.startOrResume(getApplication())
        }
    }

    fun resumeSdDownload() {
        val existing = SdDownloadBus.state.value.job ?: return
        if (existing.status == SdDownloadStatus.COMPLETED) return
        if (existing.status == SdDownloadStatus.DOWNLOADING && !SdDownloadBus.state.value.isPausing) return
        SdDownloadForegroundService.startOrResume(getApplication())
    }

    fun pauseSdDownload() {
        SdDownloadForegroundService.requestPause(getApplication())
    }

    fun forceStopSdDownload() {
        SdDownloadForegroundService.requestForceStop(getApplication())
    }

    fun discardSdDownload() {
        _sdDownloadFeedback.value = ActionFeedbackState.Idle
        _sdAutoPullFeedback.value = ActionFeedbackState.Idle
        SdDownloadForegroundService.requestDiscard(getApplication())
    }

    fun dismissCompletedSdDownload() {
        SdDownloadBus.clear()
        _sdDownloadFeedback.value = ActionFeedbackState.Idle
        viewModelScope.launch(Dispatchers.IO) {
            sdDownloadStore.clearAll()
        }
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
        val existing = SdDownloadBus.state.value.job
        if (existing != null &&
            existing.isAutoPull &&
            existing.status != SdDownloadStatus.COMPLETED &&
            existing.completedDurationSec > 0
        ) {
            resumeSdDownload()
            return
        }
        if (SdDownloadBus.state.value.job?.status == SdDownloadStatus.DOWNLOADING) return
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
                ).copy(status = SdDownloadStatus.PAUSED)
                withContext(Dispatchers.IO) { sdDownloadStore.save(job) }
                SdDownloadForegroundService.startOrResume(getApplication())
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
