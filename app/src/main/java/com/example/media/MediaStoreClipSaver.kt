package com.example.media

import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SavedMediaResult(
    val uriString: String,
    val sizeBytes: Long
)

sealed interface LocalDeleteResult {
    data object Deleted : LocalDeleteResult
    data class RequiresConfirmation(val intentSender: IntentSender) : LocalDeleteResult
    data class Failed(val reason: String) : LocalDeleteResult
}

class MediaStoreClipSaver(private val context: Context) {

    suspend fun saveMp4ToDcim(
        sourceFile: File,
        displayName: String,
        dcimSubfolder: String = "ImouClips"
    ): SavedMediaResult = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw IOException("Captured MP4 file is missing or empty.")
        }

        val resolver = context.contentResolver
        val safeName = if (displayName.endsWith(".mp4", ignoreCase = true)) {
            displayName
        } else {
            "$displayName.mp4"
        }
        val cleanSubfolder = dcimSubfolder.trim().replace(Regex("[^A-Za-z0-9_-]"), "")
            .ifBlank { "ImouClips" }

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/$cleanSubfolder")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val legacyDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                    cleanSubfolder
                )
                if (!legacyDir.exists()) legacyDir.mkdirs()
                val destFile = File(legacyDir, safeName)
                put(MediaStore.Video.Media.DATA, destFile.absolutePath)
            }
        }

        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Failed to create MediaStore entry in DCIM/$cleanSubfolder.")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(out)
                }
                out.flush()
            } ?: throw IOException("Failed to open MediaStore output stream.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publishValues, null, null)
            }

            SavedMediaResult(
                uriString = uri.toString(),
                sizeBytes = sourceFile.length()
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    suspend fun deleteLocalMedia(uriString: String): LocalDeleteResult = withContext(Dispatchers.IO) {
        if (uriString.isBlank()) return@withContext LocalDeleteResult.Failed("Invalid MediaStore URI.")
        val uri = Uri.parse(uriString)
        val resolver = context.contentResolver
        return@withContext try {
            val rows = resolver.delete(uri, null, null)
            if (rows > 0) {
                LocalDeleteResult.Deleted
            } else {
                LocalDeleteResult.Deleted // Already removed externally
            }
        } catch (securityException: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                securityException is RecoverableSecurityException
            ) {
                LocalDeleteResult.RequiresConfirmation(
                    securityException.userAction.actionIntent.intentSender
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = MediaStore.createDeleteRequest(resolver, listOf(uri))
                LocalDeleteResult.RequiresConfirmation(pending.intentSender)
            } else {
                LocalDeleteResult.Failed(securityException.localizedMessage ?: "Permission denied deleting file.")
            }
        } catch (e: Exception) {
            LocalDeleteResult.Failed(e.localizedMessage ?: "Failed to delete local media.")
        }
    }
}
