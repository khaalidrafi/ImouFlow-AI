package com.example.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.model.SdAutoPullConfig
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow

class CaptureScheduler(context: Context) {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    companion object {
        private const val PERIODIC_WORK_NAME = "imou_periodic_clip_sync"
        private const val MANUAL_WORK_NAME = "imou_manual_clip_capture"
        private const val SD_AUTO_PERIODIC_WORK_NAME = "imou_periodic_sd_auto_pull"
        private const val SD_AUTO_MANUAL_WORK_NAME = "imou_manual_sd_auto_pull"
    }

    fun triggerCaptureNow(): UUID {
        val request = OneTimeWorkRequestBuilder<CaptureWorker>()
            .setInputData(workDataOf(CaptureWorker.KEY_TRIGGER_TYPE to "manual"))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        workManager.enqueueUniqueWork(
            MANUAL_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id
    }

    fun triggerSdAutoPullNow(): UUID {
        val request = OneTimeWorkRequestBuilder<SdAutoPullWorker>()
            .setInputData(workDataOf(SdAutoPullWorker.KEY_TRIGGER_TYPE to "manual"))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        workManager.enqueueUniqueWork(
            SD_AUTO_MANUAL_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id
    }

    fun observeWorkInfo(id: UUID): Flow<WorkInfo?> = workManager.getWorkInfoByIdFlow(id)

    fun observePeriodicWorkInfos(): Flow<List<WorkInfo>> =
        workManager.getWorkInfosForUniqueWorkFlow(PERIODIC_WORK_NAME)

    fun applySchedule(intervalMinutes: Long, wifiOnly: Boolean) {
        if (intervalMinutes <= 0L) {
            workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val clampedMinutes = intervalMinutes.coerceAtLeast(15L)
        val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<CaptureWorker>(
            clampedMinutes,
            TimeUnit.MINUTES
        )
            .setInputData(workDataOf(CaptureWorker.KEY_TRIGGER_TYPE to "periodic"))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build()
            )
            .build()

        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun applySdAutoPullSchedule(config: SdAutoPullConfig) {
        if (!config.enabled) {
            workManager.cancelUniqueWork(SD_AUTO_PERIODIC_WORK_NAME)
            return
        }
        val clampedMinutes = config.intervalMinutes.coerceAtLeast(15L)
        val networkType = if (config.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<SdAutoPullWorker>(
            clampedMinutes,
            TimeUnit.MINUTES
        )
            .setInputData(workDataOf(SdAutoPullWorker.KEY_TRIGGER_TYPE to "periodic"))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build()
            )
            .build()

        workManager.enqueueUniquePeriodicWork(
            SD_AUTO_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }
}
