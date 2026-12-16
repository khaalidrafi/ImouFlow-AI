package com.example.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.ImouClipSyncApp

class CaptureWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val KEY_TRIGGER_TYPE = "trigger_type"
        const val KEY_FILENAME = "filename"
        const val KEY_SOURCE_MODE = "source_mode"
        const val KEY_ERROR_MSG = "error_msg"
        private const val TAG = "CaptureWorker"
    }

    override suspend fun doWork(): Result {
        val app = applicationContext as? ImouClipSyncApp
            ?: return Result.failure(workDataOf(KEY_ERROR_MSG to "Application context unavailable."))
        val triggerType = inputData.getString(KEY_TRIGGER_TYPE) ?: "periodic"

        return try {
            val outcome = app.container.clipCaptureEngine.captureLiveClip(
                filenamePrefix = if (triggerType == "manual") "CAP" else "AUTO",
                summary = if (triggerType == "manual") {
                    "Manual instant capture"
                } else {
                    "Scheduled WorkManager auto-download"
                }
            )
            Result.success(
                workDataOf(
                    KEY_FILENAME to outcome.filename,
                    KEY_SOURCE_MODE to outcome.sourceMode
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "CaptureWorker failed ($triggerType)", e)
            val msg = e.localizedMessage ?: "Clip capture failed"
            if (triggerType == "periodic" && runAttemptCount < 2) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR_MSG to msg))
            }
        }
    }
}
