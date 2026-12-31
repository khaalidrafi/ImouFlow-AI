package com.example.data.local

import com.example.model.SdDownloadStatus
import com.example.model.SdResumableDownload
import java.io.File
import kotlinx.serialization.json.Json

/**
 * Atomic JSON file store for an in-progress or paused SD card download job.
 * Stored under app `filesDir/sd_downloads/` so partial chunks survive app exits and OS cache trims.
 */
class SdDownloadStore(private val baseDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val jobFile: File
        get() = File(baseDir, "active_job.json")

    private val lock = Any()

    fun getJobDir(jobId: String): File {
        val safeId = jobId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(baseDir, safeId).also { if (!it.exists()) it.mkdirs() }
    }

    fun load(): SdResumableDownload? = synchronized(lock) {
        if (!jobFile.exists()) return null
        val decoded = runCatching {
            json.decodeFromString<SdResumableDownload>(jobFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null

        // Verify referenced chunk files still exist and recalculate bytes & duration honestly
        val hasMatchingDurations = decoded.chunkDurationsSec.size == decoded.completedChunkPaths.size
        val validPairs = decoded.completedChunkPaths.mapIndexedNotNull { idx, path ->
            val f = File(path)
            if (f.exists() && f.length() > 0L) {
                val dur = if (hasMatchingDurations) decoded.chunkDurationsSec[idx].coerceAtLeast(0) else null
                path to dur
            } else {
                null
            }
        }
        val validChunks = validPairs.map { it.first }
        val validDurations = if (hasMatchingDurations) validPairs.mapNotNull { it.second } else emptyList()
        val validBytes = validChunks.sumOf { File(it).length() }
        val normalizedStatus = if (decoded.status == SdDownloadStatus.DOWNLOADING) {
            // If process died while DOWNLOADING, recover cleanly as PAUSED so user can resume
            SdDownloadStatus.PAUSED
        } else {
            decoded.status
        }
        val adjustedDuration = when {
            normalizedStatus == SdDownloadStatus.COMPLETED -> decoded.completedDurationSec
            validChunks.isEmpty() -> 0
            hasMatchingDurations -> validDurations.sum().coerceIn(0, decoded.totalDurationSec)
            else -> decoded.completedDurationSec
        }
        val adjustedStage = if (decoded.status == SdDownloadStatus.DOWNLOADING) {
            if (adjustedDuration > 0) "Paused on last exit — tap Resume to continue."
            else "Paused before video started — tap Resume to retry."
        } else {
            decoded.stageMessage
        }

        decoded.copy(
            completedChunkPaths = validChunks,
            chunkDurationsSec = validDurations,
            completedBytes = if (normalizedStatus == SdDownloadStatus.COMPLETED && validChunks.isEmpty()) {
                decoded.completedBytes
            } else {
                validBytes
            },
            completedDurationSec = adjustedDuration,
            status = normalizedStatus,
            stageMessage = adjustedStage
        )
    }

    fun save(job: SdResumableDownload) = synchronized(lock) {
        if (!baseDir.exists()) baseDir.mkdirs()
        val tmpFile = File(baseDir, "active_job.json.tmp")
        tmpFile.writeText(json.encodeToString(job), Charsets.UTF_8)
        if (!tmpFile.renameTo(jobFile)) {
            jobFile.writeText(tmpFile.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    fun clearJobFiles(job: SdResumableDownload) = synchronized(lock) {
        runCatching {
            val dir = getJobDir(job.jobId)
            dir.deleteRecursively()
        }
        job.completedChunkPaths.forEach { runCatching { File(it).delete() } }
    }

    fun clearAll() = synchronized(lock) {
        runCatching {
            val existing = load()
            if (existing != null) clearJobFiles(existing)
        }
        runCatching { jobFile.delete() }
        runCatching { File(baseDir, "active_job.json.tmp").delete() }
    }
}
