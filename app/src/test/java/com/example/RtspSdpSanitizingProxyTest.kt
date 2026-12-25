package com.example

import com.example.media.RtspSdpSanitizingProxy
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end tests of [RtspSdpSanitizingProxy] against a real local TCP mock Imou/Dahua
 * RTSP server exercising Digest auth (with/without qop), Basic auth, missing/incomplete fmtp,
 * audio/metadata stripping, Content-Length recalculation, control URL rewriting, and raw
 * interleaved RTP-over-TCP ($) binary streaming.
 */
class RtspSdpSanitizingProxyTest {

    private val md5HexChars = "0123456789abcdef".toCharArray()

    @Test
    fun stripsAudioWithoutFmtp_rewritesControlAndContentBase_andFixesContentLength() {
        val playbackSdp = """
            v=0
            o=- 1 1 IN IP4 192.168.1.42
            s=Media Server
            c=IN IP4 192.168.1.42
            t=0 0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=1;profile-level-id=640029;sprop-parameter-sets=Z2QAKaw=,aO48sA==
            a=control:rtsp://192.168.1.42:554/cam/playback/trackID=0
            m=audio 0 RTP/AVP 97
            a=rtpmap:97 MPEG4-GENERIC/8000
            a=control:trackID=1
            m=application 0 RTP/AVP 98
            a=rtpmap:98 vnd.onvif.metadata/90000
            a=control:trackID=2
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val server = MockRtspServer(
            authMode = MockAuthMode.DIGEST_QOP,
            username = "admin",
            password = "p@ss w0rd+1",
            responses = mapOf("/cam/playback" to playbackSdp)
        )
        server.start()
        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "p@ss w0rd+1",
            pathAndQuery = "/cam/playback?channel=1&subtype=0&starttime=2026_12_22_00_00_00&endtime=2026_12_22_00_05_00",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0",
            stripNonVideo = true
        )
        try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                val out = client.getOutputStream()
                val inp = client.getInputStream()

                sendRequest(out, "DESCRIBE", proxy.localRtspUrl, listOf("CSeq" to "2", "Accept" to "application/sdp"))
                val resp = readMessage(inp)
                assertNotNull(resp)
                assertTrue("Expected 200 OK, got ${resp!!.startLine}", resp.startLine.contains(" 200 "))
                assertEquals("2", resp.header("CSeq"))

                val bodyText = resp.body.toString(Charsets.UTF_8)
                assertEquals(resp.body.size.toString(), resp.header("Content-Length"))
                assertFalse("m=audio should be stripped", bodyText.contains("m=audio"))
                assertFalse("m=application should be stripped", bodyText.contains("m=application"))
                assertTrue("m=video should stay", bodyText.contains("m=video 0 RTP/AVP 96"))
                assertTrue(
                    "Absolute control URL should point to loopback proxy",
                    bodyText.contains("a=control:rtsp://127.0.0.1:${localUri.port}/cam/playback/trackID=0")
                )
                assertTrue(
                    "Content-Base should point to loopback proxy",
                    resp.header("Content-Base")?.startsWith("rtsp://127.0.0.1:${localUri.port}/") == true
                )
                assertTrue(
                    "Upstream server must have received real Authorization header",
                    server.receivedAuthHeaders.any { it.startsWith("Digest ") && it.contains("qop=auth") }
                )
            }
        } finally {
            proxy.close()
            server.close()
        }
    }

    @Test
    fun borrowsRealH264FmtpFromLiveStream_whenPlaybackVideoTrackOmitsFmtp() {
        val playbackSdp = """
            v=0
            s=Playback
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val liveSdp = """
            v=0
            s=Live
            m=video 0 RTP/AVP 98
            a=rtpmap:98 H264/90000
            a=fmtp:98 packetization-mode=1;profile-level-id=4d0029;sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA==
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val server = MockRtspServer(
            authMode = MockAuthMode.DIGEST_NO_QOP,
            username = "admin",
            password = "SECRET",
            responses = mapOf(
                "/cam/playback" to playbackSdp,
                "/cam/realmonitor" to liveSdp
            )
        )
        server.start()
        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "SECRET",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0",
            stripNonVideo = true
        )
        try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                sendRequest(client.getOutputStream(), "DESCRIBE", proxy.localRtspUrl, listOf("CSeq" to "1", "Accept" to "application/sdp"))
                val resp = readMessage(client.getInputStream())!!
                assertTrue(resp.startLine.contains(" 200 "))
                val sdp = resp.body.toString(Charsets.UTF_8)
                assertTrue(
                    "Expected playback payload type 96 with real sprop-parameter-sets from live stream, got:\n$sdp",
                    sdp.contains("a=fmtp:96 packetization-mode=1;profile-level-id=4d0029;sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA==")
                )
                assertEquals(resp.body.size.toString(), resp.header("Content-Length"))
            }
        } finally {
            proxy.close()
            server.close()
        }
    }

    @Test
    fun enrichesIncompleteH264FmtpMissingSprop_andHandlesH265Borrowing() {
        val playbackH264Incomplete = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=1
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val liveH264Complete = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=1;sprop-parameter-sets=Z0IAH5WoFAFuQA==,aM4xsg==
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val server = MockRtspServer(
            authMode = MockAuthMode.BASIC,
            username = "admin",
            password = "code",
            responses = mapOf(
                "/cam/playback" to playbackH264Incomplete,
                "/cam/realmonitor" to liveH264Complete
            )
        )
        server.start()
        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "code",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0",
            stripNonVideo = true
        )
        try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                sendRequest(client.getOutputStream(), "DESCRIBE", proxy.localRtspUrl, listOf("CSeq" to "1"))
                val sdp = readMessage(client.getInputStream())!!.body.toString(Charsets.UTF_8)
                assertTrue("Expected enriched sprop-parameter-sets:\n$sdp", sdp.contains("sprop-parameter-sets=Z0IAH5WoFAFuQA==,aM4xsg=="))
                assertEquals(
                    "Should replace rather than duplicate fmtp line",
                    1,
                    sdp.lines().count { it.startsWith("a=fmtp:96") }
                )
            }
        } finally {
            proxy.close()
            server.close()
        }

        // H265 missing sprop-sps / sprop-pps
        val playbackH265 = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H265/90000\r\na=control:trackID=0\r\n"
        val liveH265 = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H265/90000\r\na=fmtp:96 sprop-vps=QAEMAQ==;sprop-sps=QgEBAQ==;sprop-pps=RAHA\r\na=control:trackID=0\r\n"
        val hevcServer = MockRtspServer(
            authMode = MockAuthMode.NONE,
            username = "admin",
            password = "",
            responses = mapOf("/cam/playback" to playbackH265, "/cam/realmonitor" to liveH265)
        )
        hevcServer.start()
        val hevcProxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = hevcServer.port,
            username = "admin",
            password = "",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0"
        )
        try {
            hevcProxy.start()
            val localUri = URI(hevcProxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                sendRequest(client.getOutputStream(), "DESCRIBE", hevcProxy.localRtspUrl, listOf("CSeq" to "1"))
                val sdp = readMessage(client.getInputStream())!!.body.toString(Charsets.UTF_8)
                assertTrue(sdp.contains("sprop-vps=QAEMAQ==;sprop-sps=QgEBAQ==;sprop-pps=RAHA"))
            }
        } finally {
            hevcProxy.close()
            hevcServer.close()
        }
    }

    @Test
    fun addsMinimalH264FmtpFallback_whenLiveStreamAlsoOmitsFmtp() {
        val bareSdp = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=control:trackID=0\r\n"
        val server = MockRtspServer(
            authMode = MockAuthMode.NONE,
            username = "admin",
            password = "",
            responses = mapOf("/cam/playback" to bareSdp, "/cam/realmonitor" to bareSdp)
        )
        server.start()
        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0"
        )
        try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                sendRequest(client.getOutputStream(), "DESCRIBE", proxy.localRtspUrl, listOf("CSeq" to "1"))
                val sdp = readMessage(client.getInputStream())!!.body.toString(Charsets.UTF_8)
                assertTrue(sdp.contains("a=fmtp:96 packetization-mode=1"))
            }
        } finally {
            proxy.close()
            server.close()
        }
    }

    @Test
    fun relaysFullRtspSessionAndInterleavedBinaryRtpFramesIntact() {
        val playbackSdp = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=fmtp:96 packetization-mode=1;sprop-parameter-sets=AA==,BB==\r\na=control:trackID=0\r\n"
        // Interleaved RTP frame: '$', channel 0, length 8, followed by 8 arbitrary binary bytes including 0x00, 0x0D, 0x0A, 0xFF
        val binaryRtp = byteArrayOf(
            '$'.code.toByte(), 0x00, 0x00, 0x08,
            0x80.toByte(), 0x60, 0x0D, 0x0A, 0x00, 0xFF.toByte(), 0x12, 0x34
        )
        val server = MockRtspServer(
            authMode = MockAuthMode.DIGEST_QOP,
            username = "admin",
            password = "pw",
            responses = mapOf("/cam/playback" to playbackSdp),
            rtpPayloadAfterPlay = binaryRtp
        )
        server.start()
        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "pw",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0"
        )
        try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                val out = client.getOutputStream()
                val inp = client.getInputStream()

                sendRequest(out, "OPTIONS", proxy.localRtspUrl, listOf("CSeq" to "1"))
                assertTrue(readMessage(inp)!!.startLine.contains(" 200 "))

                sendRequest(out, "DESCRIBE", proxy.localRtspUrl, listOf("CSeq" to "2", "Accept" to "application/sdp"))
                val describe = readMessage(inp)!!
                assertTrue(describe.startLine.contains(" 200 "))
                assertEquals("2", describe.header("CSeq"))

                sendRequest(
                    out,
                    "SETUP",
                    "${proxy.localRtspUrl}/trackID=0",
                    listOf("CSeq" to "3", "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1")
                )
                val setup = readMessage(inp)!!
                assertTrue(setup.startLine.contains(" 200 "))
                assertEquals("123456", setup.header("Session"))

                sendRequest(out, "PLAY", proxy.localRtspUrl, listOf("CSeq" to "4", "Session" to "123456"))
                val play = readMessage(inp)!!
                assertTrue(play.startLine.contains(" 200 "))

                val receivedRtp = ByteArray(binaryRtp.size)
                var offset = 0
                while (offset < receivedRtp.size) {
                    val n = inp.read(receivedRtp, offset, receivedRtp.size - offset)
                    assertTrue("Unexpected EOF reading interleaved RTP", n > 0)
                    offset += n
                }
                assertArrayEquals("Binary RTP-over-TCP frame must pass through unchanged", binaryRtp, receivedRtp)
            }
        } finally {
            proxy.close()
            server.close()
        }
    }

    @Test
    fun media3Parser_acceptsSanitizedH264AndH265Sdps_includingMissingSpropVps() {
        // Real H.264 SPS/PPS pair accepted by Media3 NalUnitUtil.parseSpsNalUnit
        val h264Fmtp = "packetization-mode=1;profile-level-id=4d0029;sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA=="
        val playbackH264 = """
            v=0
            o=- 1 1 IN IP4 192.168.1.42
            s=Playback
            c=IN IP4 192.168.1.42
            t=0 0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:trackID=0
            m=audio 0 RTP/AVP 97
            a=rtpmap:97 MPEG4-GENERIC/8000
            a=control:trackID=1
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val liveH264 = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 $h264Fmtp
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val h264Sdp = runDescribeThroughProxy(playbackH264, liveH264)
        validateWithRealMedia3Parser(h264Sdp)

        // H.265 playback missing ONLY sprop-vps (Media3 1.11.1 throws "missing sprop-vps parameter")
        val playbackH265MissingVps = """
            v=0
            o=- 1 1 IN IP4 192.168.1.42
            s=Playback
            t=0 0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H265/90000
            a=fmtp:96 sprop-sps=QgEBAWAAAAMAsAAAAwAAAwB7oAPAgBDlja5JMmuWcA==;sprop-pps=RAHA8vA8kAA=
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val liveH265Complete = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H265/90000
            a=fmtp:96 sprop-vps=QAEMAf//AWAAAAMAsAAAAwAAAwB7rAk=;sprop-sps=QgEBAWAAAAMAsAAAAwAAAwB7oAPAgBDlja5JMmuWcA==;sprop-pps=RAHA8vA8kAA=
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val h265Sdp = runDescribeThroughProxy(playbackH265MissingVps, liveH265Complete)
        assertTrue("H265 SDP must be enriched with sprop-vps:\n$h265Sdp", h265Sdp.contains("sprop-vps="))
        validateWithRealMedia3Parser(h265Sdp)
    }

    @Test
    fun enrichesEmptySpropValue_andRespectsPayloadTypeBoundary() {
        val playbackEmptySprop = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=1;sprop-parameter-sets=
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val liveGood = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=1;sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA==
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"

        val enriched = runDescribeThroughProxy(playbackEmptySprop, liveGood)
        assertTrue("Empty sprop-parameter-sets must be replaced:\n$enriched", enriched.contains("sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA=="))
        validateWithRealMedia3Parser(enriched)

        // Payload type 9 must not falsely match a=fmtp:96
        val playbackPt9 = """
            v=0
            m=video 0 RTP/AVP 9
            a=rtpmap:9 H264/90000
            a=fmtp:96 packetization-mode=1;sprop-parameter-sets=WRONG==,WRONG==
            a=control:trackID=0
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        val pt9Sdp = runDescribeThroughProxy(playbackPt9, liveGood)
        assertTrue("pt=9 should receive its own a=fmtp:9 line:\n$pt9Sdp", pt9Sdp.contains("a=fmtp:9 packetization-mode=1;sprop-parameter-sets=Z00AKeKQCgC3AQEBAQ==,aO48gA=="))
    }

    private fun runDescribeThroughProxy(playbackSdp: String, liveSdp: String): String {
        val server = MockRtspServer(
            authMode = MockAuthMode.DIGEST_QOP,
            username = "admin",
            password = "pw",
            responses = mapOf(
                "/cam/playback" to playbackSdp,
                "/cam/realmonitor" to liveSdp
            )
        )
        server.start()
        val proxy = RtspSdpSanitizingProxy(
            host = "127.0.0.1",
            port = server.port,
            username = "admin",
            password = "pw",
            pathAndQuery = "/cam/playback?channel=1&subtype=0",
            fallbackFmtpPathAndQuery = "/cam/realmonitor?channel=1&subtype=0",
            stripNonVideo = true
        )
        return try {
            proxy.start()
            val localUri = URI(proxy.localRtspUrl)
            Socket("127.0.0.1", localUri.port).use { client ->
                client.soTimeout = 5_000
                sendRequest(client.getOutputStream(), "DESCRIBE", proxy.localRtspUrl, listOf("CSeq" to "1", "Accept" to "application/sdp"))
                val resp = readMessage(client.getInputStream())!!
                assertTrue("Expected 200 OK, got ${resp.startLine}", resp.startLine.contains(" 200 "))
                resp.body.toString(Charsets.UTF_8)
            }
        } finally {
            proxy.close()
            server.close()
        }
    }

    private fun validateWithRealMedia3Parser(sdp: String) {
        val parserClass = Class.forName("androidx.media3.exoplayer.rtsp.SessionDescriptionParser")
        val parseMethod = parserClass.getDeclaredMethod("parse", String::class.java).apply { isAccessible = true }
        val sessionDesc = parseMethod.invoke(null, sdp)
        assertNotNull("Media3 SessionDescriptionParser returned null", sessionDesc)

        val mediaListField = sessionDesc.javaClass.getDeclaredField("mediaDescriptionList").apply { isAccessible = true }
        val mediaList = mediaListField.get(sessionDesc) as List<*>
        assertEquals("Expected exactly 1 sanitized video track", 1, mediaList.size)

        val mediaDesc = mediaList.first()!!
        val attrsField = mediaDesc.javaClass.getDeclaredField("attributes").apply { isAccessible = true }
        val attrs = attrsField.get(mediaDesc) as Map<*, *>
        assertTrue("Media3 requires a=control on video track", attrs.containsKey("control"))

        val getFmtpMap = mediaDesc.javaClass.getDeclaredMethod("getFmtpParametersAsMap").apply { isAccessible = true }
        val fmtpMap = getFmtpMap.invoke(mediaDesc) as Map<*, *>
        assertTrue("Media3 requires non-empty fmtp map on video track", fmtpMap.isNotEmpty())

        // Verify all sprop NAL units are valid Base64 before invoking Media3's track builder
        val decoder = Base64.getDecoder()
        (fmtpMap["sprop-parameter-sets"] as? String)?.split(",")?.forEach { nal ->
            assertTrue("Decoded H264 sprop NAL must be non-empty", decoder.decode(nal.trim()).isNotEmpty())
        }
        listOf("sprop-vps", "sprop-sps", "sprop-pps").forEach { key ->
            (fmtpMap[key] as? String)?.let { nal ->
                assertTrue("Decoded H265 $key NAL must be non-empty", decoder.decode(nal.trim()).isNotEmpty())
            }
        }

        val trackClass = Class.forName("androidx.media3.exoplayer.rtsp.RtspMediaTrack")
        val mediaDescClass = Class.forName("androidx.media3.exoplayer.rtsp.MediaDescription")
        val genPayload = trackClass.getDeclaredMethod("generatePayloadFormat", mediaDescClass).apply { isAccessible = true }
        try {
            val payloadFormat = genPayload.invoke(null, mediaDesc)
            assertNotNull("Media3 RtspMediaTrack.generatePayloadFormat returned null", payloadFormat)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            val cause = e.targetException
            // In plain JVM tests android.util.Base64.decode is unmocked; every Media3 precondition check
            // (fmtp, control, sprop, sprop-vps/sps/pps) runs BEFORE Base64.decode and fails with IllegalArgumentException.
            val isJvmBase64Stub = cause is RuntimeException &&
                cause.message?.contains("android.util.Base64 not mocked") == true
            if (!isJvmBase64Stub) {
                throw AssertionError("Media3 RtspMediaTrack rejected sanitized SDP: ${cause?.message}", cause)
            }
        }
    }

    private enum class MockAuthMode { NONE, BASIC, DIGEST_NO_QOP, DIGEST_QOP }

    private inner class MockRtspServer(
        private val authMode: MockAuthMode,
        private val username: String,
        private val password: String,
        private val responses: Map<String, String>,
        private val rtpPayloadAfterPlay: ByteArray = ByteArray(0)
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int = serverSocket.localPort
        private val pool = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)
        val receivedAuthHeaders = CopyOnWriteArrayList<String>()

        fun start() {
            pool.execute {
                while (running.get()) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    pool.execute { handle(socket) }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.use { s ->
                s.soTimeout = 5_000
                val inp = s.getInputStream()
                val out = s.getOutputStream()
                val nonce = "nonce_${System.nanoTime()}"

                while (running.get()) {
                    val req = runCatching { readMessage(inp) }.getOrNull() ?: break
                    val parts = req.startLine.split(" ")
                    if (parts.size < 3) break
                    val method = parts[0]
                    val uri = parts[1]
                    val cseq = req.header("CSeq") ?: "1"
                    val authHeader = req.header("Authorization")

                    if (authHeader != null) receivedAuthHeaders.add(authHeader)

                    val authorized = when (authMode) {
                        MockAuthMode.NONE -> true
                        MockAuthMode.BASIC -> {
                            val expected = "Basic " + Base64.getEncoder()
                                .encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
                            authHeader == expected
                        }
                        MockAuthMode.DIGEST_NO_QOP, MockAuthMode.DIGEST_QOP -> {
                            verifyDigest(authHeader, method, uri, nonce, authMode == MockAuthMode.DIGEST_QOP)
                        }
                    }

                    if (!authorized) {
                        val challenge = when (authMode) {
                            MockAuthMode.BASIC -> "Basic realm=\"ImouCam\""
                            MockAuthMode.DIGEST_NO_QOP -> "Digest realm=\"ImouCam\", nonce=\"$nonce\""
                            MockAuthMode.DIGEST_QOP -> "Digest realm=\"ImouCam\", nonce=\"$nonce\", qop=\"auth\""
                            MockAuthMode.NONE -> ""
                        }
                        writeMessage(
                            out,
                            "RTSP/1.0 401 Unauthorized",
                            listOf("CSeq" to cseq, "WWW-Authenticate" to challenge),
                            ByteArray(0)
                        )
                        continue
                    }

                    when (method) {
                        "OPTIONS" -> writeMessage(
                            out,
                            "RTSP/1.0 200 OK",
                            listOf("CSeq" to cseq, "Public" to "OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN"),
                            ByteArray(0)
                        )
                        "DESCRIBE" -> {
                            val pathKey = responses.keys.firstOrNull { uri.contains(it) }
                            val sdp = pathKey?.let { responses[it] }
                            if (sdp == null) {
                                writeMessage(out, "RTSP/1.0 404 Not Found", listOf("CSeq" to cseq), ByteArray(0))
                            } else {
                                val bytes = sdp.toByteArray(Charsets.UTF_8)
                                writeMessage(
                                    out,
                                    "RTSP/1.0 200 OK",
                                    listOf(
                                        "CSeq" to cseq,
                                        "Content-Type" to "application/sdp",
                                        "Content-Base" to "$uri/",
                                        "Content-Length" to bytes.size.toString()
                                    ),
                                    bytes
                                )
                            }
                        }
                        "SETUP" -> writeMessage(
                            out,
                            "RTSP/1.0 200 OK",
                            listOf(
                                "CSeq" to cseq,
                                "Session" to "123456",
                                "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"
                            ),
                            ByteArray(0)
                        )
                        "PLAY" -> {
                            writeMessage(
                                out,
                                "RTSP/1.0 200 OK",
                                listOf("CSeq" to cseq, "Session" to "123456"),
                                ByteArray(0)
                            )
                            if (rtpPayloadAfterPlay.isNotEmpty()) {
                                out.write(rtpPayloadAfterPlay)
                                out.flush()
                            }
                        }
                        else -> writeMessage(out, "RTSP/1.0 200 OK", listOf("CSeq" to cseq), ByteArray(0))
                    }
                }
            }
        }

        private fun verifyDigest(header: String?, method: String, uri: String, nonce: String, requireQop: Boolean): Boolean {
            if (header == null || !header.startsWith("Digest ")) return false
            val params = Regex("""([a-zA-Z0-9_-]+)=("([^"]*)"|([^,\s]+))""")
                .findAll(header.substringAfter(" "))
                .associate { it.groupValues[1].lowercase() to it.groupValues[3].ifEmpty { it.groupValues[4] } }
            if (params["username"] != username || params["nonce"] != nonce || params["uri"] != uri) return false
            val ha1 = md5("$username:ImouCam:$password")
            val ha2 = md5("$method:$uri")
            val expected = if (requireQop) {
                val nc = params["nc"] ?: return false
                val cnonce = params["cnonce"] ?: return false
                md5("$ha1:$nonce:$nc:$cnonce:auth:$ha2")
            } else {
                md5("$ha1:$nonce:$ha2")
            }
            return params["response"] == expected
        }

        private fun md5(input: String): String {
            val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = md5HexChars[v ushr 4]
                chars[i * 2 + 1] = md5HexChars[v and 0x0F]
            }
            return String(chars)
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            pool.shutdownNow()
        }
    }

    private data class RawMsg(val startLine: String, val headers: List<Pair<String, String>>, val body: ByteArray) {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }

    private fun sendRequest(out: OutputStream, method: String, uri: String, headers: List<Pair<String, String>>) {
        writeMessage(out, "$method $uri RTSP/1.0", headers, ByteArray(0))
    }

    private fun writeMessage(out: OutputStream, startLine: String, headers: List<Pair<String, String>>, body: ByteArray) {
        val sb = StringBuilder().append(startLine).append("\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun readMessage(inp: InputStream): RawMsg? {
        val buf = ByteArrayOutputStream(512)
        var state = 0
        while (buf.size() < 32_768) {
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
        val lines = buf.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
        val len = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = inp.read(body, got, len - got)
            if (n < 0) break
            got += n
        }
        return RawMsg(lines.first(), headers, if (got == len) body else body.copyOf(got))
    }
}
