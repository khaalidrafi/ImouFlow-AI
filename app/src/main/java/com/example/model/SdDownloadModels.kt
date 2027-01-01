package com.example.model

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
enum class SdDownloadStatus {
    IDLE,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    ERROR
}

@Serializable
data class SdResumableDownload(
    val jobId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val totalDurationSec: Int,
    val completedDurationSec: Int = 0,
    val completedBytes: Long = 0L,
    val completedChunkPaths: List<String> = emptyList(),
    val chunkDurationsSec: List<Int> = emptyList(),
    val dcimSubfolder: String = "ImouClips",
    val sdFilePrefix: String = "SD",
    val preferHd: Boolean = true,
    val isAutoPull: Boolean = false,
    val status: SdDownloadStatus = SdDownloadStatus.PAUSED,
    val stageMessage: String = "Ready to download",
    val errorMessage: String = "",
    val estimatedTotalBytes: Long = 0L,
    val updatedAtEpochMs: Long = 0L
)

data class SdDownloadChunk(
    val index: Int,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val durationSec: Int,
    val startTimeParam: String,
    val endTimeParam: String
)

data class SdDownloadUiState(
    val job: SdResumableDownload? = null,
    val activeChunkElapsedSec: Int = 0,
    val activeChunkBytes: Long = 0L,
    val networkBytesReceived: Long = 0L,
    val bytesPerSec: Long = 0L,
    val stageMessage: String = "",
    val progressPercent: Int = 0,
    val isIndeterminate: Boolean = false,
    val isPausing: Boolean = false,
    val savedFilename: String = "",
    val photosUploaded: Boolean = false
)

object SdDownloadPlanner {
    private const val HD_EST_BYTES_PER_SEC = 250_000L // ~2 Mbps
    private const val SD_EST_BYTES_PER_SEC = 100_000L // ~800 kbps
    const val MIN_REMAINING_SEC_TO_PULL = 2
    const val DEFAULT_MAX_CHUNK_SEC = 60 // 1 min chunks checkpoint progress frequently & survive kills

    private val RTSP_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy_MM_dd_HH_mm_ss", Locale.US)

    fun buildJobId(startTimeParam: String, endTimeParam: String): String =
        "sd_${startTimeParam}__${endTimeParam}"

    fun buildJobId(
        startEpochMs: Long,
        endEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val safeEndMs = if (endEpochMs > startEpochMs) endEpochMs else startEpochMs + 120_000L
        return buildJobId(
            formatRtspTimeParam(startEpochMs, zoneId),
            formatRtspTimeParam(safeEndMs, zoneId)
        )
    }

    fun createJob(
        startEpochMs: Long,
        endEpochMs: Long,
        dcimSubfolder: String,
        sdFilePrefix: String,
        preferHd: Boolean = true,
        isAutoPull: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SdResumableDownload {
        val safeEndMs = if (endEpochMs > startEpochMs) endEpochMs else startEpochMs + 120_000L
        val totalSec = ((safeEndMs - startEpochMs) / 1000L).toInt().coerceAtLeast(5)
        val startStamp = formatRtspTimeParam(startEpochMs, zoneId)
        val endStamp = formatRtspTimeParam(safeEndMs, zoneId)
        val estBytes = estimateTotalBytes(totalSec, 0L, 0, preferHd)
        return SdResumableDownload(
            jobId = buildJobId(startStamp, endStamp),
            startEpochMs = startEpochMs,
            endEpochMs = safeEndMs,
            totalDurationSec = totalSec,
            completedDurationSec = 0,
            completedBytes = 0L,
            completedChunkPaths = emptyList(),
            chunkDurationsSec = emptyList(),
            dcimSubfolder = dcimSubfolder.ifBlank { "ImouClips" },
            sdFilePrefix = sdFilePrefix.ifBlank { "SD" },
            preferHd = preferHd,
            isAutoPull = isAutoPull,
            status = SdDownloadStatus.DOWNLOADING,
            stageMessage = "Connecting to camera RTSP...",
            estimatedTotalBytes = estBytes,
            updatedAtEpochMs = nowEpochMs
        )
    }

    fun computeNextChunk(
        job: SdResumableDownload,
        maxChunkSec: Int = DEFAULT_MAX_CHUNK_SEC,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SdDownloadChunk? {
        val remainingSec = (job.totalDurationSec - job.completedDurationSec)
        if (remainingSec < MIN_REMAINING_SEC_TO_PULL) return null
        val chunkSec = remainingSec.coerceAtMost(maxChunkSec.coerceAtLeast(5))
        val chunkStartMs = job.startEpochMs + (job.completedDurationSec * 1000L)
        val chunkEndMs = (chunkStartMs + chunkSec * 1000L).coerceAtMost(job.endEpochMs)
        return SdDownloadChunk(
            index = job.completedChunkPaths.size,
            startEpochMs = chunkStartMs,
            endEpochMs = chunkEndMs,
            durationSec = chunkSec,
            startTimeParam = formatRtspTimeParam(chunkStartMs, zoneId),
            endTimeParam = formatRtspTimeParam(chunkEndMs, zoneId)
        )
    }

    fun computeProgressPercent(
        completedDurationSec: Int,
        activeChunkElapsedSec: Int,
        totalDurationSec: Int,
        isCompleted: Boolean = false
    ): Int {
        if (isCompleted) return 100
        if (totalDurationSec <= 0) return 0
        val totalElapsed = (completedDurationSec.coerceAtLeast(0) + activeChunkElapsedSec.coerceAtLeast(0))
            .coerceAtMost(totalDurationSec)
        val pct = ((totalElapsed.toDouble() / totalDurationSec.toDouble()) * 100.0).toInt()
        return pct.coerceIn(0, 99)
    }

    fun estimateTotalBytes(
        totalDurationSec: Int,
        observedBytes: Long,
        observedSec: Int,
        preferHd: Boolean
    ): Long {
        if (totalDurationSec <= 0) return 0L
        val rate = if (observedSec >= 3 && observedBytes > 0L) {
            (observedBytes.toDouble() / observedSec.toDouble()).toLong().coerceAtLeast(16_000L)
        } else if (preferHd) {
            HD_EST_BYTES_PER_SEC
        } else {
            SD_EST_BYTES_PER_SEC
        }
        return (rate * totalDurationSec.toLong()).coerceAtLeast(observedBytes)
    }

    fun formatRtspTimeParam(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId).format(RTSP_TIME_FORMATTER)

    fun buildOutputFilename(
        prefix: String,
        startEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val raw = formatRtspTimeParam(startEpochMs, zoneId).replace("_", "-")
        val safeStamp = if (raw.length >= 19) "${raw.substring(0, 10)}_${raw.substring(11)}" else raw
        return "${prefix.ifBlank { "SD" }}_$safeStamp.mp4"
    }

    fun formatDuration(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val hrs = safe / 3600
        val mins = (safe % 3600) / 60
        val secs = safe % 60
        return if (hrs > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.2f MB", mb)
        } else {
            String.format(Locale.US, "%d KB", (bytes / 1024L).coerceAtLeast(1L))
        }
    }

    fun appendCompletedChunk(
        job: SdResumableDownload,
        chunkPath: String,
        chunkBytes: Long,
        chunkElapsedSec: Int,
        nowEpochMs: Long = System.currentTimeMillis()
    ): SdResumableDownload {
        if (chunkElapsedSec < 1 || chunkBytes <= 0L || chunkPath in job.completedChunkPaths) {
            return job
        }
        val newChunks = job.completedChunkPaths + chunkPath
        val newDurations = if (job.chunkDurationsSec.size == job.completedChunkPaths.size) {
            job.chunkDurationsSec + chunkElapsedSec
        } else {
            emptyList()
        }
        val newDuration = (job.completedDurationSec + chunkElapsedSec)
            .coerceAtMost(job.totalDurationSec)
        val newBytes = job.completedBytes + chunkBytes
        val newEstimate = estimateTotalBytes(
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
            updatedAtEpochMs = nowEpochMs
        )
    }

    fun formatSegmentMinutes(minutes: Int): String {
        val safe = minutes.coerceAtLeast(1)
        val hrs = safe / 60
        val rem = safe % 60
        return when {
            hrs > 0 && rem == 0 -> "${hrs}h"
            hrs > 0 -> "${hrs}h ${rem}m"
            else -> "${safe}m"
        }
    }

    fun formatSizeReport(
        downloadedBytes: Long,
        estimatedTotalBytes: Long,
        bytesPerSec: Long = 0L,
        isCompleted: Boolean = false
    ): String {
        val base = if (isCompleted || estimatedTotalBytes <= 0L) {
            formatSize(downloadedBytes)
        } else {
            "${formatSize(downloadedBytes)} / ~${formatSize(maxOf(downloadedBytes, estimatedTotalBytes))}"
        }
        return if (bytesPerSec > 0L && !isCompleted) {
            "$base • ${formatSize(bytesPerSec)}/s"
        } else {
            base
        }
    }
}
