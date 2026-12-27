package com.example

import android.content.Context
import com.example.data.local.ClipDatabase
import com.example.data.local.ClipHistoryRepository
import com.example.data.local.SdDownloadStore
import com.example.data.local.SettingsRepository
import com.example.imou.ImouOpenApiClient
import com.example.media.ClipCaptureEngine
import com.example.media.MediaStoreClipSaver
import com.example.photos.GooglePhotosClient
import com.example.work.CaptureScheduler
import java.io.File

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(appContext)
    }

    private val clipDatabase: ClipDatabase by lazy {
        ClipDatabase.getInstance(appContext)
    }

    val clipHistoryRepository: ClipHistoryRepository by lazy {
        ClipHistoryRepository(clipDatabase.clipHistoryDao())
    }

    val imouOpenApiClient: ImouOpenApiClient by lazy {
        ImouOpenApiClient(settingsRepository)
    }

    val mediaStoreClipSaver: MediaStoreClipSaver by lazy {
        MediaStoreClipSaver(appContext)
    }

    val googlePhotosClient: GooglePhotosClient by lazy {
        GooglePhotosClient(
            context = appContext,
            settingsRepository = settingsRepository,
            clipHistoryRepository = clipHistoryRepository,
            mediaStoreClipSaver = mediaStoreClipSaver
        )
    }

    val clipCaptureEngine: ClipCaptureEngine by lazy {
        ClipCaptureEngine(
            context = appContext,
            settingsRepository = settingsRepository,
            clipHistoryRepository = clipHistoryRepository,
            mediaStoreClipSaver = mediaStoreClipSaver,
            imouOpenApiClient = imouOpenApiClient,
            googlePhotosClient = googlePhotosClient
        )
    }

    val captureScheduler: CaptureScheduler by lazy {
        CaptureScheduler(appContext)
    }

    val sdDownloadStore: SdDownloadStore by lazy {
        SdDownloadStore(File(appContext.filesDir, "sd_downloads"))
    }
}
