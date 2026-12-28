package com.example.media

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Local loopback RTSP/TCP proxy that sanitizes SDP responses from Imou/Dahua cameras
 * for AndroidX Media3 ExoPlayer.
 *
 * Fixes `ERROR_CODE_IO_UNSPECIFIED: missing attribute fmtp` on `/cam/playback` by:
 * 1. Handling RTSP Digest/Basic authentication against the real camera URI.
 * 2. Stripping non-video tracks (`m=audio`, `m=application`, `m=metadata`) when [stripNonVideo] is true.
 * 3. Injecting the real camera's `a=fmtp` parameter line (fetched from `/cam/realmonitor`)
 *    if the playback SDP omits `a=fmtp` on its `m=video` track.
 * 4. Relaying subsequent `SETUP`, `PLAY`, `TEARDOWN`, and interleaved RTP-over-TCP frames raw.
 */
class RtspSdpSanitizingProxy(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
    private val pathAndQuery: String,
    private val fallbackFmtpPathAndQuery: String?,
    private val connectTimeoutMs: Int = 10_000,
    private val stripNonVideo: Boolean = true,
    private val onTelemetry: ((stage: String, bytesFromCamera: Long) -> Unit)? = null
) : Closeable {

    companion object {
        private const val TAG = "RtspSdpProxy"
        private const val MAX_HEADER_BYTES = 32 * 1024
        private val MD5_HEX_CHARS = "0123456789abcdef".toCharArray()
    }

    private val closed = AtomicBoolean(false)
    private val serverSocket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val localPort: Int = serverSocket.localPort
    private var acceptThread: Thread? = null
    @Volatile private var activeClient: Socket? = null
    @Volatile private var activeUpstream: Socket? = null

    val localRtspUrl: String
        get() = "rtsp://127.0.0.1:$localPort$pathAndQuery"

    private var authState: RtspAuthState? = null
    private val nonceCounter = AtomicInteger(1)
    private val bytesFromCamera = AtomicLong(0L)
    @Volatile private var lastTelemetryMs = 0L
    @Volatile private var lastTelemetryBytes = 0L

    val totalBytesFromCamera: Long
        get() = bytesFromCamera.get()

    private fun reportStage(stage: String, force: Boolean = true) {
        val cb = onTelemetry ?: return
        val now = System.currentTimeMillis()
        val currentBytes = bytesFromCamera.get()
        if (force || now - lastTelemetryMs >= 300L || currentBytes - lastTelemetryBytes >= 16 * 1024L) {
            lastTelemetryMs = now
            lastTelemetryBytes = currentBytes
            runCatching { cb(stage, currentBytes) }
        }
    }

    fun start() {
        acceptThread = Thread({
            try {
                serverSocket.soTimeout = 0
                val client = serverSocket.accept()
                if (closed.get()) {
                    runCatching { client.close() }
                    return@Thread
                }
                activeClient = client
                handleClient(client)
            } catch (e: IOException) {
                if (!closed.get()) {
                    safeLogWarn("Proxy accept error: ${e.message}")
                }
            }
        }, "RtspSdpProxyAccept").apply {
            isDaemon = true
            start()
        }
    }

    private fun safeLogInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    private fun safeLogWarn(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket.close() }
        runCatching { activeClient?.close() }
        runCatching { activeUpstream?.close() }
        activeClient = null
        activeUpstream = null
    }

    private fun handleClient(client: Socket) {
        val upstream = Socket()
        activeUpstream = upstream
        try {
            client.tcpNoDelay = true
            upstream.tcpNoDelay = true
            upstream.soTimeout = maxOf(connectTimeoutMs, 15_000)
            reportStage("Connecting to camera $host:$port...")
            upstream.connect(InetSocketAddress(host, port), connectTimeoutMs)

            val clientIn = client.getInputStream()
            val clientOut = client.getOutputStream()
            val upIn = upstream.getInputStream()
            val upOut = upstream.getOutputStream()

            while (!closed.get()) {
                val req = readRtspMessage(clientIn) ?: break
                val firstLineParts = req.startLine.split(" ")
                if (firstLineParts.size < 3) break
                val method = firstLineParts[0].uppercase(Locale.US)
                val clientReqUri = firstLineParts[1]
                val version = firstLineParts[2]
                val realReqUri = rewriteToUpstreamUri(clientReqUri)

                // Strip client's Authorization/Host so proxy owns authentication against real camera URI
                val cleanedReqHeaders = req.headers.filterNot { (k, _) ->
                    k.equals("Authorization", ignoreCase = true) ||
                        k.equals("Host", ignoreCase = true)
                }.toMutableList()
                cleanedReqHeaders.add("Host" to "$host:$port")

                when (method) {
                    "DESCRIBE" -> reportStage("Negotiating stream (DESCRIBE)...")
                    "SETUP" -> reportStage("Setting up TCP video track...")
                    "PLAY" -> reportStage("Starting SD playback (PLAY)...")
                }

                var response = sendAuthenticatedRequest(
                    method = method,
                    realUri = realReqUri,
                    version = version,
                    baseHeaders = cleanedReqHeaders,
                    body = req.body,
                    upIn = upIn,
                    upOut = upOut
                )

                if (method == "DESCRIBE" && response.startLine.contains(" 200 ")) {
                    val sdpText = response.body.toString(Charsets.UTF_8)
                    val patchedSdp = sanitizeSdp(sdpText)
                    val patchedBytes = patchedSdp.toByteArray(Charsets.UTF_8)
                    response = response.copy(
                        headers = rewriteDescribeResponseHeaders(response.headers, patchedBytes.size),
                        body = patchedBytes
                    )
                } else {
                    response = response.copy(
                        headers = rewriteGeneralResponseHeaders(response.headers)
                    )
                }

                writeRtspMessage(clientOut, response.startLine, response.headers, response.body)

                // Once PLAY succeeds, switch to raw bidirectional byte relay for interleaved RTP-over-TCP
                if (method == "PLAY" && response.startLine.contains(" 200 ")) {
                    upstream.soTimeout = 0
                    reportStage("Receiving SD video stream...")
                    relayRaw(clientIn, clientOut, upIn, upOut)
                    break
                }
                if (method == "TEARDOWN") {
                    break
                }
            }
        } catch (e: IOException) {
            if (!closed.get()) {
                safeLogWarn("Proxy session ended: ${e.message}")
            }
        } finally {
            close()
        }
    }

    private fun sendAuthenticatedRequest(
        method: String,
        realUri: String,
        version: String,
        baseHeaders: List<Pair<String, String>>,
        body: ByteArray,
        upIn: InputStream,
        upOut: OutputStream
    ): RtspMessage {
        val headersWithAuth = baseHeaders.toMutableList()
        authState?.buildHeader(method, realUri, nonceCounter)?.let {
            headersWithAuth.add("Authorization" to it)
        }
        writeRtspMessage(upOut, "$method $realUri $version", headersWithAuth, body)
        var resp = readRtspMessage(upIn)
            ?: throw IOException("Camera closed RTSP connection during $method.")

        if (resp.startLine.contains(" 401 ")) {
            val challenges = resp.headers
                .filter { it.first.equals("WWW-Authenticate", ignoreCase = true) }
                .map { it.second }
            val newAuth = parseBestAuthChallenge(challenges)
            if (newAuth != null) {
                authState = newAuth
                val retryHeaders = baseHeaders.toMutableList()
                // Increment CSeq so cameras that strictly reject reused CSeq accept the authenticated retry
                val cseqIdx = retryHeaders.indexOfFirst { it.first.equals("CSeq", ignoreCase = true) }
                val bumpedCSeq = if (cseqIdx >= 0) {
                    val prev = retryHeaders[cseqIdx].second.trim().toIntOrNull() ?: 1
                    retryHeaders[cseqIdx] = "CSeq" to (prev + 1).toString()
                    prev
                } else {
                    null
                }
                retryHeaders.add("Authorization" to newAuth.buildHeader(method, realUri, nonceCounter))
                writeRtspMessage(upOut, "$method $realUri $version", retryHeaders, body)
                resp = readRtspMessage(upIn)
                    ?: throw IOException("Camera closed RTSP connection after auth retry on $method.")
                if (bumpedCSeq != null) {
                    val restoredHeaders = resp.headers.map { (k, v) ->
                        if (k.equals("CSeq", ignoreCase = true)) k to bumpedCSeq.toString() else k to v
                    }
                    resp = resp.copy(headers = restoredHeaders)
                }
            }
        }
        return resp
    }

    private fun sanitizeSdp(rawSdp: String): String {
        val lines = rawSdp.replace("\r\n", "\n").replace("\r", "\n").split("\n")
            .filter { it.isNotEmpty() }

        val sessionLines = mutableListOf<String>()
        val mediaSections = mutableListOf<MutableList<String>>()
        var current: MutableList<String>? = null

        for (line in lines) {
            if (line.startsWith("m=")) {
                current = mutableListOf(line)
                mediaSections.add(current)
            } else if (current == null) {
                sessionLines.add(line)
            } else {
                current.add(line)
            }
        }

        // Rewrite any absolute camera control URLs in session section to loopback proxy
        val patchedSession = sessionLines.map { rewriteControlLine(it) }

        val keptSections = if (stripNonVideo) {
            mediaSections.filter { sec -> sec.firstOrNull()?.startsWith("m=video") == true }
                .ifEmpty { mediaSections }
        } else {
            mediaSections
        }

        val patchedMedia = keptSections.map { section ->
            val patchedLines = section.map { rewriteControlLine(it) }.toMutableList()
            val isVideo = patchedLines.firstOrNull()?.startsWith("m=video") == true
            val rtpmapLine = patchedLines.firstOrNull { it.startsWith("a=rtpmap:") }
            if (rtpmapLine != null) {
                val payloadType = rtpmapLine.removePrefix("a=rtpmap:").substringBefore(" ").trim()
                val encodingInfo = rtpmapLine.substringAfter(" ", "").trim()
                val encodingName = encodingInfo.substringBefore("/").uppercase(Locale.US)
                val fmtpPrefix = "a=fmtp:$payloadType "
                val existingFmtpIdx = patchedLines.indexOfFirst {
                    it.startsWith(fmtpPrefix, ignoreCase = true)
                }
                val existingFmtpParams = if (existingFmtpIdx >= 0) {
                    patchedLines[existingFmtpIdx].substring(fmtpPrefix.length).trim()
                } else {
                    ""
                }
                val needsSpropEnrichment = isVideo && !hasCompleteVideoFmtp(encodingName, existingFmtpParams)

                if ((existingFmtpIdx < 0 || needsSpropEnrichment) && isVideo) {
                    reportStage("Fetching video codec params from live stream...")
                    val borrowedFmtp = fetchFallbackVideoFmtp(payloadType, encodingName)
                    if (borrowedFmtp != null) {
                        if (existingFmtpIdx >= 0) {
                            patchedLines[existingFmtpIdx] = borrowedFmtp
                        } else {
                            val insertIdx = patchedLines.indexOfFirst { it.startsWith("a=rtpmap:", ignoreCase = true) } + 1
                            patchedLines.add(insertIdx, borrowedFmtp)
                        }
                        safeLogInfo("Injected real camera fmtp for $encodingName (pt=$payloadType)")
                    } else if (existingFmtpIdx < 0 && encodingName == "H264") {
                        val insertIdx = patchedLines.indexOfFirst { it.startsWith("a=rtpmap:", ignoreCase = true) } + 1
                        patchedLines.add(insertIdx, "a=fmtp:$payloadType packetization-mode=1")
                        safeLogWarn("Added minimal H264 fmtp fallback (pt=$payloadType)")
                    } else if (existingFmtpIdx < 0) {
                        safeLogWarn("Video track $encodingName (pt=$payloadType) still missing fmtp")
                    }
                } else if (existingFmtpIdx < 0 && !isVideo) {
                    // Non-video track kept (stripNonVideo=false): avoid Media3 crash on missing fmtp
                    val insertIdx = patchedLines.indexOfFirst { it.startsWith("a=rtpmap:", ignoreCase = true) } + 1
                    patchedLines.add(insertIdx, "a=fmtp:$payloadType mode=AAC-hbr")
                }
            }
            patchedLines
        }

        val allLines = buildList {
            addAll(patchedSession)
            patchedMedia.forEach { addAll(it) }
        }
        return allLines.joinToString("\r\n", postfix = "\r\n")
    }

    private fun fetchFallbackVideoFmtp(targetPayloadType: String, targetEncoding: String): String? {
        val livePath = fallbackFmtpPathAndQuery ?: return null
        val savedAuth = authState
        return try {
            Socket().use { s ->
                s.tcpNoDelay = true
                s.soTimeout = 5_000
                s.connect(InetSocketAddress(host, port), 5_000)
                val upIn = s.getInputStream()
                val upOut = s.getOutputStream()
                val liveUri = "rtsp://$host:$port$livePath"
                val baseHeaders = listOf(
                    "CSeq" to "1",
                    "Accept" to "application/sdp",
                    "Host" to "$host:$port",
                    "User-Agent" to "ImouAIPolice/1.0"
                )
                val resp = sendAuthenticatedRequest(
                    method = "DESCRIBE",
                    realUri = liveUri,
                    version = "RTSP/1.0",
                    baseHeaders = baseHeaders,
                    body = ByteArray(0),
                    upIn = upIn,
                    upOut = upOut
                )
                if (!resp.startLine.contains(" 200 ")) return null
                extractMatchingVideoFmtp(
                    sdp = resp.body.toString(Charsets.UTF_8),
                    targetPayloadType = targetPayloadType,
                    targetEncoding = targetEncoding
                )
            }
        } catch (err: Exception) {
            safeLogWarn("Failed to borrow fmtp from live stream: ${err.message}")
            null
        } finally {
            // Preserve the primary playback socket's own auth nonce/state
            authState = savedAuth
        }
    }

    private fun hasCompleteVideoFmtp(encodingName: String, paramsText: String): Boolean {
        if (paramsText.isBlank()) return false
        val params = paramsText.split(";").mapNotNull { entry ->
            val eq = entry.indexOf('=')
            if (eq <= 0) null else entry.substring(0, eq).trim().lowercase(Locale.US) to entry.substring(eq + 1).trim()
        }.toMap()
        return when (encodingName.uppercase(Locale.US)) {
            "H264" -> {
                val sprop = params["sprop-parameter-sets"] ?: return false
                val parts = sprop.split(",")
                parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()
            }
            "H265", "HEVC" -> {
                !params["sprop-vps"].isNullOrBlank() &&
                    !params["sprop-sps"].isNullOrBlank() &&
                    !params["sprop-pps"].isNullOrBlank()
            }
            else -> true
        }
    }

    private fun extractMatchingVideoFmtp(
        sdp: String,
        targetPayloadType: String,
        targetEncoding: String
    ): String? {
        val lines = sdp.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        var inVideo = false
        var matchedPt: String? = null
        var completeFallback: String? = null
        var anyVideoFmtp: String? = null

        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("m=")) {
                inVideo = line.startsWith("m=video")
                matchedPt = null
            } else if (inVideo) {
                if (line.startsWith("a=rtpmap:")) {
                    val afterPrefix = line.removePrefix("a=rtpmap:")
                    val pt = afterPrefix.substringBefore(" ").trim()
                    val enc = afterPrefix.substringAfter(" ", "").substringBefore("/").uppercase(Locale.US)
                    if (enc == targetEncoding) matchedPt = pt
                } else if (line.startsWith("a=fmtp:")) {
                    val afterPrefix = line.removePrefix("a=fmtp:")
                    val pt = afterPrefix.substringBefore(" ").trim()
                    val params = afterPrefix.substringAfter(" ", "").trim()
                    if (params.isNotEmpty()) {
                        val rewritten = "a=fmtp:$targetPayloadType $params"
                        val isComplete = hasCompleteVideoFmtp(targetEncoding, params)
                        if (pt == matchedPt && isComplete) {
                            return rewritten
                        }
                        if (isComplete && completeFallback == null) {
                            completeFallback = rewritten
                        }
                        if (anyVideoFmtp == null) {
                            anyVideoFmtp = rewritten
                        }
                    }
                }
            }
        }
        return completeFallback ?: anyVideoFmtp
    }

    private fun rewriteToUpstreamUri(clientUri: String): String {
        val trimmed = clientUri.trim()
        if (!trimmed.startsWith("rtsp://", ignoreCase = true)) return trimmed
        return runCatching {
            val parsed = URI(trimmed)
            val pq = buildString {
                append(parsed.rawPath ?: "/")
                if (!parsed.rawQuery.isNullOrEmpty()) {
                    append('?').append(parsed.rawQuery)
                }
            }
            "rtsp://$host:$port$pq"
        }.getOrDefault(trimmed.replace("127.0.0.1:$localPort", "$host:$port"))
    }

    private fun rewriteToLocalUri(upstreamUri: String): String {
        val trimmed = upstreamUri.trim()
        if (!trimmed.startsWith("rtsp://", ignoreCase = true)) return trimmed
        return runCatching {
            val parsed = URI(trimmed)
            val pq = buildString {
                append(parsed.rawPath ?: "/")
                if (!parsed.rawQuery.isNullOrEmpty()) {
                    append('?').append(parsed.rawQuery)
                }
            }
            "rtsp://127.0.0.1:$localPort$pq"
        }.getOrDefault(trimmed)
    }

    private fun rewriteControlLine(line: String): String {
        if (!line.startsWith("a=control:", ignoreCase = true)) return line
        val value = line.substringAfter(":").trim()
        return if (value.startsWith("rtsp://", ignoreCase = true)) {
            "a=control:${rewriteToLocalUri(value)}"
        } else {
            line
        }
    }

    private fun rewriteDescribeResponseHeaders(
        headers: List<Pair<String, String>>,
        newContentLength: Int
    ): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var sawLength = false
        for ((k, v) in headers) {
            when {
                k.equals("Content-Length", ignoreCase = true) -> {
                    out.add("Content-Length" to newContentLength.toString())
                    sawLength = true
                }
                k.equals("Content-Base", ignoreCase = true) ||
                    k.equals("Content-Location", ignoreCase = true) -> {
                    out.add(k to rewriteToLocalUri(v))
                }
                else -> out.add(k to v)
            }
        }
        if (!sawLength) {
            out.add("Content-Length" to newContentLength.toString())
        }
        return out
    }

    private fun rewriteGeneralResponseHeaders(
        headers: List<Pair<String, String>>
    ): List<Pair<String, String>> = headers.map { (k, v) ->
        if (k.equals("Content-Base", ignoreCase = true) ||
            k.equals("Content-Location", ignoreCase = true)
        ) {
            k to rewriteToLocalUri(v)
        } else {
            k to v
        }
    }

    private fun relayRaw(
        clientIn: InputStream,
        clientOut: OutputStream,
        upIn: InputStream,
        upOut: OutputStream
    ) {
        val upstreamToClient = Thread({
            copyStreamQuietly(upIn, clientOut, countIncoming = true)
            close()
        }, "RtspProxyDown").apply {
            isDaemon = true
            start()
        }
        copyStreamQuietly(clientIn, upOut, countIncoming = false)
        close()
        runCatching { upstreamToClient.join(500L) }
    }

    private fun copyStreamQuietly(
        input: InputStream,
        output: OutputStream,
        countIncoming: Boolean
    ) {
        val buf = ByteArray(16 * 1024)
        var reportedFirstBytes = false
        try {
            while (!closed.get()) {
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                output.flush()
                if (countIncoming && n > 0) {
                    bytesFromCamera.addAndGet(n.toLong())
                    val force = !reportedFirstBytes
                    reportedFirstBytes = true
                    reportStage("Receiving SD video stream...", force = force)
                }
            }
        } catch (_: IOException) {
            // Normal on teardown/disconnect
        } finally {
            if (countIncoming && bytesFromCamera.get() > 0L) {
                reportStage("Receiving SD video stream...", force = true)
            }
        }
    }

    private fun readRtspMessage(input: InputStream): RtspMessage? {
        val headerBuf = ByteArrayOutputStream(512)
        var state = 0
        while (headerBuf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) {
                return if (headerBuf.size() == 0) null else null
            }
            headerBuf.write(b)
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
        if (state != 4) return null

        val headerText = headerBuf.toString(Charsets.ISO_8859_1.name())
        val rawLines = headerText.split("\r\n").filter { it.isNotEmpty() }
        if (rawLines.isEmpty()) return null
        val startLine = rawLines.first()
        val headers = rawLines.drop(1).mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
        val contentLength = headers
            .firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }
            ?.second?.toIntOrNull()?.coerceIn(0, 1024 * 1024) ?: 0
        val body = if (contentLength > 0) readFully(input, contentLength) else ByteArray(0)
        return RtspMessage(startLine, headers, body)
    }

    private fun readFully(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(out, read, length - read)
            if (n < 0) break
            read += n
        }
        return if (read == length) out else out.copyOf(read)
    }

    private fun writeRtspMessage(
        output: OutputStream,
        startLine: String,
        headers: List<Pair<String, String>>,
        body: ByteArray
    ) {
        val sb = StringBuilder()
        sb.append(startLine).append("\r\n")
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun parseBestAuthChallenge(challenges: List<String>): RtspAuthState? {
        challenges.firstOrNull { it.startsWith("Digest ", ignoreCase = true) }?.let { raw ->
            val params = parseAuthParams(raw.substringAfter(" ", ""))
            val realm = params["realm"] ?: return@let
            val nonce = params["nonce"] ?: return@let
            return RtspAuthState.Digest(
                username = username,
                password = password,
                realm = realm,
                nonce = nonce,
                qop = params["qop"],
                opaque = params["opaque"]
            )
        }
        if (challenges.any { it.startsWith("Basic", ignoreCase = true) }) {
            return RtspAuthState.Basic(username, password)
        }
        return null
    }

    private fun parseAuthParams(raw: String): Map<String, String> {
        val regex = Regex("""([a-zA-Z0-9_-]+)=("([^"]*)"|([^,\s]+))""")
        val out = mutableMapOf<String, String>()
        for (match in regex.findAll(raw)) {
            val key = match.groupValues[1].lowercase(Locale.US)
            val value = match.groupValues[3].ifEmpty { match.groupValues[4] }
            out[key] = value
        }
        return out
    }

    private data class RtspMessage(
        val startLine: String,
        val headers: List<Pair<String, String>>,
        val body: ByteArray
    )

    private sealed class RtspAuthState {
        abstract fun buildHeader(method: String, uri: String, nc: AtomicInteger): String

        class Basic(private val user: String, private val pass: String) : RtspAuthState() {
            override fun buildHeader(method: String, uri: String, nc: AtomicInteger): String {
                val token = Base64.getEncoder().encodeToString("$user:$pass".toByteArray(Charsets.UTF_8))
                return "Basic $token"
            }
        }

        class Digest(
            private val username: String,
            private val password: String,
            private val realm: String,
            private val nonce: String,
            private val qop: String?,
            private val opaque: String?
        ) : RtspAuthState() {
            override fun buildHeader(method: String, uri: String, nc: AtomicInteger): String {
                val ha1 = md5Hex("$username:$realm:$password")
                val ha2 = md5Hex("$method:$uri")
                val useAuthQop = qop?.split(",")?.map { it.trim().lowercase(Locale.US) }?.contains("auth") == true
                return if (useAuthQop) {
                    val ncHex = String.format(Locale.US, "%08x", nc.getAndIncrement())
                    val cnonce = md5Hex("${System.nanoTime()}:$ncHex").take(16)
                    val response = md5Hex("$ha1:$nonce:$ncHex:$cnonce:auth:$ha2")
                    buildString {
                        append("Digest username=\"").append(username)
                        append("\", realm=\"").append(realm)
                        append("\", nonce=\"").append(nonce)
                        append("\", uri=\"").append(uri)
                        append("\", response=\"").append(response)
                        append("\", qop=auth, nc=").append(ncHex)
                        append(", cnonce=\"").append(cnonce).append("\"")
                        if (!opaque.isNullOrEmpty()) append(", opaque=\"").append(opaque).append("\"")
                    }
                } else {
                    val response = md5Hex("$ha1:$nonce:$ha2")
                    buildString {
                        append("Digest username=\"").append(username)
                        append("\", realm=\"").append(realm)
                        append("\", nonce=\"").append(nonce)
                        append("\", uri=\"").append(uri)
                        append("\", response=\"").append(response).append("\"")
                        if (!opaque.isNullOrEmpty()) append(", opaque=\"").append(opaque).append("\"")
                    }
                }
            }
        }

        protected fun md5Hex(input: String): String {
            val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = MD5_HEX_CHARS[v ushr 4]
                chars[i * 2 + 1] = MD5_HEX_CHARS[v and 0x0F]
            }
            return String(chars)
        }
    }
}
