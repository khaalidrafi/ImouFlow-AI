package com.example.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Losslessly concatenates multiple finalized MP4 video chunks (created when a user pauses and
 * resumes an SD card pull) into a single playable MP4 using MediaExtractor + MediaMuxer with
 * zero re-encoding.
 */
object Mp4ChunkMerger {

    fun mergeChunks(chunkFiles: List<File>, outputFile: File) {
        val valid = chunkFiles.filter { it.exists() && it.length() > 0L }
        if (valid.isEmpty()) {
            throw IOException("No valid video chunks available to merge.")
        }
        if (valid.size == 1) {
            if (outputFile.exists()) outputFile.delete()
            valid.first().copyTo(outputFile, overwrite = true)
            return
        }
        if (outputFile.exists()) outputFile.delete()

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var outVideoTrack = -1
        var globalPtsOffsetUs = 0L
        var totalSamplesWritten = 0
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            // Allocate enough buffer for HD H.264/H.265 IDR frames
            val buffer = ByteBuffer.allocate(1024 * 1024)

            for (chunk in valid) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(chunk.absolutePath)
                    val videoTrackIdx = findVideoTrack(extractor)
                    if (videoTrackIdx < 0) continue

                    val format = extractor.getTrackFormat(videoTrackIdx)
                    if (!muxerStarted) {
                        outVideoTrack = muxer.addTrack(format)
                        muxer.start()
                        muxerStarted = true
                    }

                    extractor.selectTrack(videoTrackIdx)
                    var chunkFirstPtsUs = -1L
                    var chunkLastPtsUs = 0L
                    var lastDeltaUs = 66_667L // ~15 fps default gap between chunks

                    while (true) {
                        buffer.clear()
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val rawPtsUs = extractor.sampleTime.coerceAtLeast(0L)
                        if (chunkFirstPtsUs < 0L) chunkFirstPtsUs = rawPtsUs
                        val relPtsUs = (rawPtsUs - chunkFirstPtsUs).coerceAtLeast(0L)
                        if (relPtsUs > chunkLastPtsUs) {
                            val delta = relPtsUs - chunkLastPtsUs
                            if (delta in 1L..500_000L) lastDeltaUs = delta
                            chunkLastPtsUs = relPtsUs
                        }

                        bufferInfo.offset = 0
                        bufferInfo.size = sampleSize
                        bufferInfo.presentationTimeUs = globalPtsOffsetUs + relPtsUs
                        bufferInfo.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }

                        muxer.writeSampleData(outVideoTrack, buffer, bufferInfo)
                        totalSamplesWritten++
                        extractor.advance()
                    }
                    globalPtsOffsetUs += chunkLastPtsUs + lastDeltaUs
                } finally {
                    runCatching { extractor.release() }
                }
            }
        } finally {
            runCatching {
                if (muxerStarted && totalSamplesWritten > 0) muxer.stop()
            }
            runCatching { muxer.release() }
        }

        if (totalSamplesWritten == 0 || !outputFile.exists() || outputFile.length() == 0L) {
            if (outputFile.exists()) outputFile.delete()
            throw IOException("Failed to merge paused MP4 chunks into a playable file.")
        }
    }

    private fun findVideoTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("video/")) return i
        }
        return -1
    }
}
