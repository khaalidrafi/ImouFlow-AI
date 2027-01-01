package com.example

import com.example.data.local.SdDownloadStore
import com.example.media.RtspSdpSanitizingProxy
import com.example.model.SdDownloadPlanner
import com.example.model.SdDownloadStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Realistic end-to-end tests for resumable SD card downloads:
 * - Multi-chunk 1-hour planning with zero gap / overlap
 * - Pause mid-download -> simulated app exit / process kill -> reload -> exact resume offset
 * - Corrupted JSON store and missing chunk file recovery
 * - Dynamic byte estimation, percentage clamping, size/speed/duration formatting
 * - Real TCP proxy telemetry (stage progression, live received byte count, clean mid-stream pause)
 */
class SdResumableDownloadTest {

    private val zone = ZoneId.of("UTC")

    @Test
    fun oneHourDownload_splitsIntoSeamlessChunksAndReaches100PercentOnlyWhenDone() {
        val startMs = LocalDateTime.of(2026, 12, 27, 8, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val endMs = startMs + 3600_000L // 1 hour

        var job = SdDownloadPlanner.createJob(
            startEpochMs = startMs,
            endEpochMs = endMs,
            dcimSubfolder = "ImouClips",
            sdFilePrefix = "SD",
            preferHd = true,
            zoneId = zone
        )
        assertEquals(3600, job.totalDurationSec)
        assertEquals(0, SdDownloadPlanner.computeProgressPercent(0, 0, job.totalDurationSec))

        val seenChunks = mutableListOf<Pair<String, String>>()
        var lastEndMs = startMs
        var chunks = 0

        while (true) {
            val next = SdDownloadPlanner.computeNextChunk(job, maxChunkSec = 300, zoneId = zone) ?: break
            assertEquals("Chunks must be strictly contiguous with no gap or overlap", lastEndMs, next.startEpochMs)
            assertEquals(chunks, next.index)
            seenChunks.add(next.startTimeParam to next.endTimeParam)
            lastEndMs = next.endEpochMs

            // Progress mid-chunk stays strictly below 100%
            val midPct = SdDownloadPlanner.computeProgressPercent(job.completedDurationSec, next.durationSec / 2, job.totalDurationSec)
            assertTrue("Mid-chunk progress must be 0..99, got $midPct", midPct in 0..99)

            job = job.copy(
                completedDurationSec = job.completedDurationSec + next.durationSec,
                completedChunkPaths = job.completedChunkPaths + "/fake/chunk_$chunks.mp4",
                completedBytes = job.completedBytes + 1_000_000L
            )
            chunks++
        }

        assertEquals(12, chunks)
        assertEquals(endMs, lastEndMs)
        assertEquals("2026_12_27_08_00_00", seenChunks.first().first)
        assertEquals("2026_12_27_09_00_00", seenChunks.last().second)
        // Before finalization, capped at 99%
        assertEquals(99, SdDownloadPlanner.computeProgressPercent(3600, 0, 3600, isCompleted = false))
        // After finalization, 100%
        assertEquals(100, SdDownloadPlanner.computeProgressPercent(3600, 0, 3600, isCompleted = true))
    }

    @Test
    fun defaultChunkSize_checkpointsEveryMinuteAndMatchesJobId() {
        val startMs = LocalDateTime.of(2026, 12, 27, 10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val endMs = startMs + 120_000L // 2 minutes
        val job = SdDownloadPlanner.createJob(startMs, endMs, "ImouClips", "SD", zoneId = zone)

        assertEquals(SdDownloadPlanner.buildJobId(startMs, endMs, zone), job.jobId)
        val firstChunk = SdDownloadPlanner.computeNextChunk(job, zoneId = zone)!!
        assertEquals(60, firstChunk.durationSec)
        assertEquals("2026_12_27_10_00_00", firstChunk.startTimeParam)
        assertEquals("2026_12_27_10_01_00", firstChunk.endTimeParam)

        // Simulate partial error after 23s of chunk 0: next chunk must resume at :23, not :00
        val erroredJob = job.copy(
            completedDurationSec = 23,
            completedChunkPaths = listOf("/fake/chunk_000.mp4"),
            chunkDurationsSec = listOf(23),
            status = SdDownloadStatus.ERROR,
            errorMessage = "454 Session Not Found"
        )
        val resumeChunk = SdDownloadPlanner.computeNextChunk(erroredJob, zoneId = zone)!!
        assertEquals(1, resumeChunk.index)
        assertEquals(60, resumeChunk.durationSec)
        assertEquals("2026_12_27_10_00_23", resumeChunk.startTimeParam)
        assertEquals("2026_12_27_10_01_23", resumeChunk.endTimeParam)
    }

    @Test
    fun computeRecordedSeconds_neverFakesZeroFrameProgressAndPreservesFlatPtsFrames() {
        // 0 frames must ALWAYS report 0s even if wall clock ran for 30s
        assertEquals(0, com.example.media.LiveStreamMp4Recorder.computeRecordedSeconds(0L, 0, 30_000L, 60))
        // Valid encoded PTS wins over inflated wall clock (buffering stall)
        assertEquals(12, com.example.media.LiveStreamMp4Recorder.computeRecordedSeconds(12_400_000L, 180, 35_000L, 60))
        // Broken/flat PTS with 45 frames (~3s at 15fps) must NOT drop to 0s and delete the MP4
        assertEquals(3, com.example.media.LiveStreamMp4Recorder.computeRecordedSeconds(45L, 45, 5_000L, 60))
        // Brief burst (8 frames, 1.2s wall) keeps 1s conservatively
        assertEquals(1, com.example.media.LiveStreamMp4Recorder.computeRecordedSeconds(8L, 8, 1_200L, 60))
        // Tiny sub-second fragment (<5 frames, <1s) stays 0s
        assertEquals(0, com.example.media.LiveStreamMp4Recorder.computeRecordedSeconds(300_000L, 3, 400L, 60))
    }

    @Test
    fun pauseAndSimulatedProcessKill_recoversExactBytesAndResumesFromSavedOffset() {
        val tempDir = Files.createTempDirectory("sd_store_test").toFile()
        try {
            val store1 = SdDownloadStore(tempDir)
            val startMs = LocalDateTime.of(2026, 12, 27, 14, 0, 0).atZone(zone).toInstant().toEpochMilli()
            val endMs = startMs + 120_000L // 2 min

            val initial = SdDownloadPlanner.createJob(startMs, endMs, "ImouClips", "SD", preferHd = true, zoneId = zone)
            val jobDir = store1.getJobDir(initial.jobId)
            val chunk0 = File(jobDir, "chunk_000.mp4")
            val chunk0Bytes = ByteArray(256 * 1024) { 0x42 } // 256 KB
            chunk0.writeBytes(chunk0Bytes)

            // Simulate app killed while status was still DOWNLOADING after 37s
            val inFlight = initial.copy(
                completedDurationSec = 37,
                completedBytes = chunk0.length(),
                completedChunkPaths = listOf(chunk0.absolutePath),
                chunkDurationsSec = listOf(37),
                status = SdDownloadStatus.DOWNLOADING
            )
            store1.save(inFlight)

            // Reopen with brand-new store instance (simulates cold restart after exit)
            val store2 = SdDownloadStore(tempDir)
            val recovered = store2.load()
            assertNotNull(recovered)
            assertEquals("Active DOWNLOADING must recover as PAUSED", SdDownloadStatus.PAUSED, recovered!!.status)
            assertEquals(37, recovered.completedDurationSec)
            assertEquals(chunk0Bytes.size.toLong(), recovered.completedBytes)
            assertEquals(1, recovered.completedChunkPaths.size)
            assertEquals(listOf(37), recovered.chunkDurationsSec)
            assertEquals(30, SdDownloadPlanner.computeProgressPercent(recovered.completedDurationSec, 0, recovered.totalDurationSec))

            val resumeChunk = SdDownloadPlanner.computeNextChunk(recovered, maxChunkSec = 300, zoneId = zone)!!
            assertEquals(1, resumeChunk.index)
            assertEquals(83, resumeChunk.durationSec)
            assertEquals("2026_12_27_14_00_37", resumeChunk.startTimeParam)
            assertEquals("2026_12_27_14_02_00", resumeChunk.endTimeParam)

            // Now simulate discarding -> everything cleaned up
            store2.clearAll()
            assertNull(store2.load())
            assertFalse("Job directory must be deleted on discard", jobDir.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun missingOneOfMultipleChunksAndLegacyJson_recalculateDurationAccurately() {
        val tempDir = Files.createTempDirectory("sd_partial_test").toFile()
        try {
            val store = SdDownloadStore(tempDir)
            val startMs = 1_700_000_000_000L
            val job = SdDownloadPlanner.createJob(startMs, startMs + 180_000L, "ImouClips", "SD", zoneId = zone)
            val jobDir = store.getJobDir(job.jobId)
            val chunk0 = File(jobDir, "chunk_000.mp4").apply { writeBytes(ByteArray(1024) { 1 }) }
            val chunk1Missing = File(jobDir, "chunk_001.mp4") // never created

            store.save(
                job.copy(
                    completedDurationSec = 90,
                    completedBytes = 5000L,
                    completedChunkPaths = listOf(chunk0.absolutePath, chunk1Missing.absolutePath),
                    chunkDurationsSec = listOf(60, 30),
                    status = SdDownloadStatus.PAUSED
                )
            )
            val reloaded = store.load()!!
            assertEquals("Must recompute duration from surviving chunk only", 60, reloaded.completedDurationSec)
            assertEquals(1024L, reloaded.completedBytes)
            assertEquals(listOf(chunk0.absolutePath), reloaded.completedChunkPaths)
            assertEquals(listOf(60), reloaded.chunkDurationsSec)

            // Legacy JSON without chunkDurationsSec or isAutoPull must still decode cleanly
            val legacyJson = """
                {
                  "jobId": "${job.jobId}",
                  "startEpochMs": $startMs,
                  "endEpochMs": ${startMs + 180_000L},
                  "totalDurationSec": 180,
                  "completedDurationSec": 60,
                  "completedBytes": 1024,
                  "completedChunkPaths": ["${chunk0.absolutePath.replace("\\", "\\\\")}"],
                  "status": "PAUSED"
                }
            """.trimIndent()
            File(tempDir, "active_job.json").writeText(legacyJson, Charsets.UTF_8)
            val legacyLoaded = store.load()!!
            assertEquals(60, legacyLoaded.completedDurationSec)
            assertFalse(legacyLoaded.isAutoPull)
            assertTrue(legacyLoaded.chunkDurationsSec.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun missingChunkFileAndCorruptJson_recoverSafelyWithoutCrash() {
        val tempDir = Files.createTempDirectory("sd_corrupt_test").toFile()
        try {
            val store = SdDownloadStore(tempDir)
            val startMs = 1_700_000_000_000L
            val job = SdDownloadPlanner.createJob(startMs, startMs + 120_000L, "ImouClips", "SD", zoneId = zone)
            val missingFile = File(store.getJobDir(job.jobId), "chunk_000.mp4") // intentionally never created

            store.save(
                job.copy(
                    completedDurationSec = 45,
                    completedBytes = 999_999L,
                    completedChunkPaths = listOf(missingFile.absolutePath),
                    status = SdDownloadStatus.PAUSED
                )
            )
            val reloaded = store.load()!!
            assertEquals("Vanished chunk must reset duration to 0", 0, reloaded.completedDurationSec)
            assertEquals("Vanished chunk must reset bytes to 0", 0L, reloaded.completedBytes)
            assertTrue(reloaded.completedChunkPaths.isEmpty())

            // Corrupt active_job.json must return null cleanly
            File(tempDir, "active_job.json").writeText("{not valid json!!!", Charsets.UTF_8)
            assertNull(store.load())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sizeEstimateAndFormatting_handlesDynamicRateClampingAndHours() {
        assertEquals("00:00", SdDownloadPlanner.formatDuration(0))
        assertEquals("02:05", SdDownloadPlanner.formatDuration(125))
        assertEquals("1:00:05", SdDownloadPlanner.formatDuration(3605))

        val hdInitial = SdDownloadPlanner.estimateTotalBytes(totalDurationSec = 120, observedBytes = 0L, observedSec = 0, preferHd = true)
        val sdInitial = SdDownloadPlanner.estimateTotalBytes(totalDurationSec = 120, observedBytes = 0L, observedSec = 0, preferHd = false)
        assertTrue("HD estimate should exceed SD estimate", hdInitial > sdInitial)

        // Observed 2 MB in 10s -> 200 KB/s * 100s = 20 MB
        val observed = SdDownloadPlanner.estimateTotalBytes(totalDurationSec = 100, observedBytes = 2_000_000L, observedSec = 10, preferHd = true)
        assertEquals(20_000_000L, observed)

        // Never reports total smaller than downloaded
        val report = SdDownloadPlanner.formatSizeReport(downloadedBytes = 10L * 1024 * 1024, estimatedTotalBytes = 5L * 1024 * 1024, bytesPerSec = 250L * 1024)
        assertTrue("Size report must clamp estimate >= downloaded: $report", report.contains("10.00 MB / ~10.00 MB"))
        assertTrue("Size report must show speed: $report", report.contains("250 KB/s"))

        val completedReport = SdDownloadPlanner.formatSizeReport(downloadedBytes = 8L * 1024 * 1024, estimatedTotalBytes = 10L * 1024 * 1024, bytesPerSec = 250L * 1024, isCompleted = true)
        assertEquals("8.00 MB", completedReport)
        assertEquals("SD_2026-12-27_08-05-00.mp4", SdDownloadPlanner.buildOutputFilename("SD", LocalDateTime.of(2026, 12, 27, 8, 5, 0).atZone(zone).toInstant().toEpochMilli(), zone))
    }

    @Test
    fun appendCompletedChunk_updatesProgressIdempotentlyAndHandlesLegacyJobs() {
        val startMs = LocalDateTime.of(2026, 12, 27, 12, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val endMs = startMs + 180_000L // 3 min
        val initial = SdDownloadPlanner.createJob(startMs, endMs, "ImouClips", "SD", preferHd = true, zoneId = zone)

        // Normal append updates paths, durations, bytes, and dynamic estimate
        val afterFirst = SdDownloadPlanner.appendCompletedChunk(
            job = initial,
            chunkPath = "/tmp/chunk_000.mp4",
            chunkBytes = 6_000_000L,
            chunkElapsedSec = 60,
            nowEpochMs = 1_000L
        )
        assertEquals(listOf("/tmp/chunk_000.mp4"), afterFirst.completedChunkPaths)
        assertEquals(listOf(60), afterFirst.chunkDurationsSec)
        assertEquals(60, afterFirst.completedDurationSec)
        assertEquals(6_000_000L, afterFirst.completedBytes)
        assertEquals(18_000_000L, afterFirst.estimatedTotalBytes)
        assertEquals(1_000L, afterFirst.updatedAtEpochMs)

        // Duplicate chunk path is ignored idempotently
        val duplicate = SdDownloadPlanner.appendCompletedChunk(
            job = afterFirst,
            chunkPath = "/tmp/chunk_000.mp4",
            chunkBytes = 6_000_000L,
            chunkElapsedSec = 60,
            nowEpochMs = 2_000L
        )
        assertEquals(afterFirst, duplicate)

        // Invalid chunks (<1s or <=0 bytes) are skipped
        assertEquals(
            afterFirst,
            SdDownloadPlanner.appendCompletedChunk(afterFirst, "/tmp/tiny.mp4", 500_000L, 0, 3_000L)
        )
        assertEquals(
            afterFirst,
            SdDownloadPlanner.appendCompletedChunk(afterFirst, "/tmp/empty.mp4", 0L, 30, 3_000L)
        )

        // Legacy job with non-empty paths but empty chunkDurationsSec stays empty instead of misaligning indices
        val legacyJob = afterFirst.copy(chunkDurationsSec = emptyList())
        val afterLegacyAppend = SdDownloadPlanner.appendCompletedChunk(
            job = legacyJob,
            chunkPath = "/tmp/chunk_001.mp4",
            chunkBytes = 4_000_000L,
            chunkElapsedSec = 60,
            nowEpochMs = 4_000L
        )
        assertEquals(listOf("/tmp/chunk_000.mp4", "/tmp/chunk_001.mp4"), afterLegacyAppend.completedChunkPaths)
        assertTrue(afterLegacyAppend.chunkDurationsSec.isEmpty())
        assertEquals(120, afterLegacyAppend.completedDurationSec)
        assertEquals(10_000_000L, afterLegacyAppend.completedBytes)
        assertEquals(14_999_940L, afterLegacyAppend.estimatedTotalBytes)

        // Completed duration clamps cleanly at totalDurationSec
        val clamped = SdDownloadPlanner.appendCompletedChunk(
            job = afterLegacyAppend,
            chunkPath = "/tmp/chunk_002.mp4",
            chunkBytes = 5_000_000L,
            chunkElapsedSec = 75,
            nowEpochMs = 5_000L
        )
        assertEquals(180, clamped.completedDurationSec)
    }

    @Test
    fun formatSegmentMinutes_formatsMinutesAndHoursClearly() {
        assertEquals("1m", SdDownloadPlanner.formatSegmentMinutes(0))
        assertEquals("1m", SdDownloadPlanner.formatSegmentMinutes(1))
        assertEquals("5m", SdDownloadPlanner.formatSegmentMinutes(5))
        assertEquals("30m", SdDownloadPlanner.formatSegmentMinutes(30))
        assertEquals("1h", SdDownloadPlanner.formatSegmentMinutes(60))
        assertEquals("1h 30m", SdDownloadPlanner.formatSegmentMinutes(90))
        assertEquals("2h", SdDownloadPlanner.formatSegmentMinutes(120))
        assertEquals("24h", SdDownloadPlanner.formatSegmentMinutes(1440))
    }

    @Test
    fun longAutoPull_plansAllChunksContiguouslyWithoutTenMinuteCap() {
        val startMs = LocalDateTime.of(2026, 12, 27, 6, 0, 0).atZone(zone).toInstant().toEpochMilli()

        for ((minutes, expectedChunks) in listOf(30 to 30, 120 to 120)) {
            val endMs = startMs + minutes * 60_000L
            var job = SdDownloadPlanner.createJob(
                startEpochMs = startMs,
                endEpochMs = endMs,
                dcimSubfolder = "ImouClips",
                sdFilePrefix = "SD",
                preferHd = true,
                isAutoPull = true,
                zoneId = zone
            )
            var count = 0
            var cursorMs = startMs
            while (true) {
                val chunk = SdDownloadPlanner.computeNextChunk(job, zoneId = zone) ?: break
                assertEquals(cursorMs, chunk.startEpochMs)
                assertEquals(60, chunk.durationSec)
                cursorMs = chunk.endEpochMs
                job = SdDownloadPlanner.appendCompletedChunk(
                    job = job,
                    chunkPath = "/fake/auto_${minutes}_$count.mp4",
                    chunkBytes = 1_500_000L,
                    chunkElapsedSec = chunk.durationSec
                )
                count++
            }
            assertEquals("Expected $expectedChunks chunks for ${minutes}m auto pull", expectedChunks, count)
            assertEquals(endMs, cursorMs)
            assertEquals(minutes * 60, job.completedDurationSec)
            assertEquals(expectedChunks, job.chunkDurationsSec.size)
        }
    }

    @Test
    fun proxyReportsLiveStagesAndReceivedBytes_andClosesCleanlyOnMidStreamPause() {
        val playbackSdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val liveSdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=1;sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA==
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        // Stream 64 KB of interleaved RTP-over-TCP packets (simulating real HD SD playback burst)
        val packetPayloadSize = 1024
        val packetsToSend = 64
        val server = StreamingMockServer(playbackSdp, liveSdp, packetPayloadSize, packetsToSend)
        server.start()

        val stages = CopyOnWriteArrayList<String>()
        val maxBytesSeen = AtomicLong(0L)

        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "pw",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0",
            stripNonVideo = true,
            onTelemetry = { stage, bytes ->
                stages.add(stage)
                maxBytesSeen.accumulateAndGet(bytes, ::maxOf)
            }
        )
        try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                val out = client.getOutputStream()
                val inp = client.getInputStream()

                sendRtsp(out, "DESCRIBE", proxy.localRtspUrl, "1")
                assertTrue(readRtsp(inp)!!.contains("200 OK"))

                sendRtsp(out, "SETUP", "${proxy.localRtspUrl}/trackID=0", "2", extra = listOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"))
                assertTrue(readRtsp(inp)!!.contains("200 OK"))

                sendRtsp(out, "PLAY", proxy.localRtspUrl, "3", extra = listOf("Session" to "999"))
                assertTrue(readRtsp(inp)!!.contains("200 OK"))

                // Read half the stream then simulate user Pause / exiting app
                val expectedBytes = (packetsToSend * (4 + packetPayloadSize)) / 2
                val buf = ByteArray(4096)
                var readTotal = 0
                while (readTotal < expectedBytes) {
                    val n = inp.read(buf)
                    assertTrue("Expected RTP stream bytes", n > 0)
                    readTotal += n
                }
                // Closing proxy simulates graceful pause mid-stream — must return promptly without hanging
                proxy.close()
            }

            // Wait briefly for the daemon relay thread's finally-block telemetry flush on slower CI runners
            val deadline = System.currentTimeMillis() + 2_000L
            while (maxBytesSeen.get() < 32 * 1024L && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }

            assertTrue("Expected DESCRIBE stage, saw: $stages", stages.any { it.contains("DESCRIBE") })
            assertTrue("Expected fmtp fetch stage, saw: $stages", stages.any { it.contains("codec params") })
            assertTrue("Expected SETUP stage, saw: $stages", stages.any { it.contains("TCP video track") })
            assertTrue("Expected PLAY stage, saw: $stages", stages.any { it.contains("PLAY") })
            assertTrue("Expected live streaming stage, saw: $stages", stages.any { it.contains("Receiving SD video stream") })
            assertTrue("Expected proxy byte counter >= 32 KB, saw: ${proxy.totalBytesFromCamera}", proxy.totalBytesFromCamera >= 32 * 1024L)
            assertTrue("Expected >= 32 KB received telemetry, saw: ${maxBytesSeen.get()}", maxBytesSeen.get() >= 32 * 1024L)
        } finally {
            proxy.close()
            server.close()
        }
    }

    private fun sendRtsp(out: OutputStream, method: String, uri: String, cseq: String, extra: List<Pair<String, String>> = emptyList()) {
        val sb = StringBuilder("$method $uri RTSP/1.0\r\nCSeq: $cseq\r\n")
        extra.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun readRtsp(inp: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = inp.read()
            if (b < 0) return null
            buf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        val headers = buf.toString(Charsets.ISO_8859_1.name())
        val contentLen = Regex("""Content-Length:\s*(\d+)""", RegexOption.IGNORE_CASE)
            .find(headers)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (contentLen > 0) {
            val body = ByteArray(contentLen)
            var got = 0
            while (got < contentLen) {
                val n = inp.read(body, got, contentLen - got)
                if (n < 0) break
                got += n
            }
            return headers + body.toString(Charsets.UTF_8)
        }
        return headers
    }

    private class StreamingMockServer(
        private val playbackSdp: String,
        private val liveSdp: String,
        private val packetPayloadSize: Int,
        private val packetsToSend: Int
    ) : AutoCloseable {
        private val ss = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port: Int = ss.localPort
        private val pool = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)

        fun start() {
            pool.execute {
                while (running.get()) {
                    val s = runCatching { ss.accept() }.getOrNull() ?: break
                    pool.execute { handle(s) }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.use { s ->
                val inp = s.getInputStream()
                val out = s.getOutputStream()
                while (running.get()) {
                    val req = readHeadersOnly(inp) ?: break
                    val first = req.substringBefore("\r\n")
                    val method = first.substringBefore(" ")
                    val uri = first.substringAfter(" ").substringBefore(" ")
                    val cseq = Regex("""CSeq:\s*(\d+)""", RegexOption.IGNORE_CASE).find(req)?.groupValues?.get(1) ?: "1"
                    when (method) {
                        "DESCRIBE" -> {
                            val body = (if (uri.contains("/realmonitor")) liveSdp else playbackSdp).toByteArray(Charsets.UTF_8)
                            out.write("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nContent-Type: application/sdp\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.write(body)
                            out.flush()
                        }
                        "SETUP" -> {
                            out.write("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nSession: 999\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                        }
                        "PLAY" -> {
                            out.write("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nSession: 999\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                            val frame = ByteArray(4 + packetPayloadSize).apply {
                                this[0] = '$'.code.toByte()
                                this[1] = 0
                                this[2] = ((packetPayloadSize shr 8) and 0xFF).toByte()
                                this[3] = (packetPayloadSize and 0xFF).toByte()
                            }
                            repeat(packetsToSend) {
                                if (!running.get()) return
                                out.write(frame)
                            }
                            out.flush()
                            runCatching { Thread.sleep(200) }
                        }
                        else -> {
                            out.write("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                        }
                    }
                }
            }
        }

        private fun readHeadersOnly(inp: InputStream): String? {
            val buf = ByteArrayOutputStream()
            var state = 0
            while (true) {
                val b = inp.read()
                if (b < 0) return null
                buf.write(b)
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> 4
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (state == 4) break
            }
            return buf.toString(Charsets.ISO_8859_1.name())
        }

        override fun close() {
            running.set(false)
            runCatching { ss.close() }
            pool.shutdownNow()
        }
    }
}
