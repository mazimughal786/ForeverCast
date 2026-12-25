package com.forevercast.app.streaming

import com.forevercast.app.model.StreamDeliveryMode
import com.forevercast.app.model.StreamServerStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Describes a media stream registered on [LocalMediaServer] for the DLNA receiver to fetch over HTTP.
 */
sealed class StreamSourceSpec(
    val title: String,
    val mode: StreamDeliveryMode,
    val mimeType: String,
    val isLive: Boolean
) {
    /** Seekable local MPEG-TS or direct MP4 source (e.g. Android ContentResolver URI or File). */
    class LocalDirect(
        title: String,
        mode: StreamDeliveryMode,
        mimeType: String,
        val totalSizeBytes: Long,
        val openStream: () -> InputStream
    ) : StreamSourceSpec(title, mode, mimeType, isLive = false)

    /** Local MP4 source remuxed live into a continuous `video/mp2t` stream. */
    class LocalMp4ToTs(
        title: String,
        val openSeekable: () -> SeekableSource
    ) : StreamSourceSpec(title, StreamDeliveryMode.MP4_REMUX_TO_TS, MpegTsAnalyzer.MIME_MPEG_TS, isLive = false)

    /** Remote HLS media playlist (.m3u8) remuxed into continuous `video/mp2t`. */
    class RemoteHlsToTs(
        title: String,
        val playlistUrl: String,
        isLive: Boolean
    ) : StreamSourceSpec(title, StreamDeliveryMode.HLS_REMUX_TO_TS, MpegTsAnalyzer.MIME_MPEG_TS, isLive = isLive)

    /** Remote direct progressive video URL proxied over plain HTTP (bridges HTTPS for older STBs). */
    class RemoteProxy(
        title: String,
        mode: StreamDeliveryMode,
        mimeType: String,
        val remoteUrl: String
    ) : StreamSourceSpec(title, mode, mimeType, isLive = false)
}

/**
 * Lightweight pure-Kotlin HTTP/1.1 streaming server tailored for DLNA receivers (Forever Premium X).
 *
 * Uses raw `Connection: close` responses for live/remuxed MPEG-TS streams to avoid HTTP chunked
 * transfer quirks in embedded satellite receiver HTTP clients, and supports `Range` requests
 * (`206 Partial Content`) for seekable local and remote direct files.
 */
class LocalMediaServer(
    private val preferredPort: Int = 8888,
    private val hostIpProvider: () -> String?
) : Closeable {

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val streams = ConcurrentHashMap<String, StreamSourceSpec>()
    private val activeClients = AtomicInteger(0)
    private val totalBytesServed = AtomicLong(0L)
    private val hlsRemuxer = HlsToMpegTsRemuxer()
    @Volatile
    private var currentToken: String? = null

    private val _status = MutableStateFlow(StreamServerStatus())
    val status: StateFlow<StreamServerStatus> = _status.asStateFlow()

    val port: Int get() = serverSocket?.localPort ?: 0

    @Synchronized
    fun start(): Int {
        if (running.get() && serverSocket?.isClosed == false) {
            return port
        }
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", preferredPort))
            }
        } catch (_: IOException) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", 0))
            }
        }
        serverSocket = socket
        running.set(true)
        val boundPort = socket.localPort
        _status.update {
            it.copy(
                isRunning = true,
                hostIp = hostIpProvider(),
                port = boundPort,
                lastError = null
            )
        }

        executor.execute { acceptLoop(socket) }
        return boundPort
    }

    /**
     * Registers a stream and returns the full LAN HTTP URL to send via DLNA `SetAVTransportURI`.
     * Replaces previous active stream entries to keep memory minimal.
     */
    fun registerStream(spec: StreamSourceSpec): String {
        val boundPort = start()
        val host = hostIpProvider()
            ?: throw IOException("No local Wi-Fi IPv4 address found. Connect phone and receiver to the same Wi-Fi.")
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        streams.clear()
        streams[token] = spec
        currentToken = token
        totalBytesServed.set(0L)

        val ext = if (spec.mimeType == MpegTsAnalyzer.MIME_MPEG_TS) "ts" else "mp4"
        val url = "http://$host:$boundPort/stream/$token.$ext"
        _status.update {
            it.copy(
                isRunning = true,
                hostIp = host,
                port = boundPort,
                activeStreamUrl = url,
                activeMimeType = spec.mimeType,
                activeMode = spec.mode,
                bytesServed = 0L,
                lastError = null
            )
        }
        return url
    }

    fun clearActiveStream() {
        currentToken = null
        streams.clear()
        _status.update {
            it.copy(
                activeStreamUrl = null,
                activeMimeType = null,
                activeMode = null
            )
        }
    }

    override fun close() {
        running.set(false)
        currentToken = null
        streams.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _status.update {
            it.copy(
                isRunning = false,
                activeStreamUrl = null,
                activeClients = 0
            )
        }
        runCatching { executor.shutdownNow() }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                if (!running.get()) break
                continue
            }
            executor.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        activeClients.incrementAndGet()
        updateClientCount()
        try {
            client.soTimeout = 15_000
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream(), 32 * 1024)

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (rawPath == "/health") {
                val json = """{"status":"ok","port":$port,"clients":${activeClients.get()}}"""
                writeSimpleResponse(output, 200, "OK", "application/json", json.toByteArray())
                return
            }

            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(output, 405, "Method Not Allowed", "text/plain", "Method Not Allowed".toByteArray())
                return
            }

            val token = rawPath.removePrefix("/stream/").substringBefore('.')
            val spec = streams[token]
            if (spec == null) {
                writeSimpleResponse(output, 404, "Not Found", "text/plain", "Stream not found".toByteArray())
                return
            }

            val isHead = method == "HEAD"
            val rangeHeader = headers["range"]
            val stillValid = { running.get() && currentToken == token && !client.isClosed }

            when (spec) {
                is StreamSourceSpec.LocalDirect -> serveLocalDirect(output, spec, rangeHeader, isHead, stillValid)
                is StreamSourceSpec.LocalMp4ToTs -> serveLocalMp4ToTs(output, spec, isHead, stillValid)
                is StreamSourceSpec.RemoteHlsToTs -> serveRemoteHlsToTs(output, spec, isHead, stillValid)
                is StreamSourceSpec.RemoteProxy -> serveRemoteProxy(output, spec, rangeHeader, isHead, stillValid)
            }
        } catch (e: IOException) {
            // Normal when receiver stops or seeks (closes socket); only log unexpected non-pipe errors
            val msg = e.message.orEmpty()
            if (!msg.contains("Broken pipe", ignoreCase = true) &&
                !msg.contains("Connection reset", ignoreCase = true) &&
                !msg.contains("Socket closed", ignoreCase = true)
            ) {
                _status.update { it.copy(lastError = msg.ifBlank { "Streaming error" }) }
            }
        } finally {
            runCatching { client.close() }
            activeClients.decrementAndGet()
            updateClientCount()
        }
    }

    private fun serveLocalDirect(
        output: OutputStream,
        spec: StreamSourceSpec.LocalDirect,
        rangeHeader: String?,
        isHead: Boolean,
        stillValid: () -> Boolean
    ) {
        val total = spec.totalSizeBytes
        val range = if (total > 0L && rangeHeader != null) parseRange(rangeHeader, total) else null

        if (range != null) {
            val (start, end) = range
            val contentLen = end - start + 1
            writeHeaders(
                output = output,
                statusCode = 206,
                statusText = "Partial Content",
                mimeType = spec.mimeType,
                contentLength = contentLen,
                contentRange = "bytes $start-$end/$total",
                acceptRanges = true,
                isSeekable = true
            )
            if (isHead) return
            spec.openStream().use { raw ->
                skipFully(raw, start)
                copyLimited(raw, output, contentLen, stillValid)
            }
        } else {
            writeHeaders(
                output = output,
                statusCode = 200,
                statusText = "OK",
                mimeType = spec.mimeType,
                contentLength = total.takeIf { it > 0L },
                acceptRanges = total > 0L,
                isSeekable = total > 0L
            )
            if (isHead) return
            spec.openStream().use { raw ->
                copyAll(raw, output, stillValid)
            }
        }
    }

    private fun serveLocalMp4ToTs(
        output: OutputStream,
        spec: StreamSourceSpec.LocalMp4ToTs,
        isHead: Boolean,
        stillValid: () -> Boolean
    ) {
        writeHeaders(
            output = output,
            statusCode = 200,
            statusText = "OK",
            mimeType = MpegTsAnalyzer.MIME_MPEG_TS,
            contentLength = null,
            acceptRanges = false,
            isSeekable = false
        )
        if (isHead) return

        spec.openSeekable().use { seekable ->
            Mp4ToMpegTsRemuxer.remuxToMpegTs(
                source = seekable,
                output = output,
                shouldContinue = stillValid,
                onBytesWritten = { addBytes(it) }
            )
        }
    }

    private fun serveRemoteHlsToTs(
        output: OutputStream,
        spec: StreamSourceSpec.RemoteHlsToTs,
        isHead: Boolean,
        stillValid: () -> Boolean
    ) {
        writeHeaders(
            output = output,
            statusCode = 200,
            statusText = "OK",
            mimeType = MpegTsAnalyzer.MIME_MPEG_TS,
            contentLength = null,
            acceptRanges = false,
            isSeekable = false
        )
        if (isHead) return

        hlsRemuxer.streamTo(
            mediaPlaylistUrl = spec.playlistUrl,
            output = output,
            shouldContinue = stillValid,
            onBytesWritten = { addBytes(it) },
            onStatusError = { err -> _status.update { it.copy(lastError = err) } }
        )
    }

    private fun serveRemoteProxy(
        output: OutputStream,
        spec: StreamSourceSpec.RemoteProxy,
        rangeHeader: String?,
        isHead: Boolean,
        stillValid: () -> Boolean
    ) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(spec.remoteUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = if (isHead) "HEAD" else "GET"
                connectTimeout = 7000
                readTimeout = 15000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", HlsToMpegTsRemuxer.DEFAULT_USER_AGENT)
                if (!rangeHeader.isNullOrBlank()) {
                    setRequestProperty("Range", rangeHeader)
                }
            }
            val code = conn.responseCode
            if (code !in 200..299 && code != 206) {
                val msg = "Upstream HTTP $code"
                _status.update { it.copy(lastError = msg) }
                writeSimpleResponse(output, 502, "Bad Gateway", "text/plain", msg.toByteArray())
                return
            }
            val contentLength = conn.contentLengthLong.takeIf { it > 0L }
            val contentRange = conn.getHeaderField("Content-Range")
            val acceptRanges = conn.getHeaderField("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
            writeHeaders(
                output = output,
                statusCode = if (code == 206) 206 else 200,
                statusText = if (code == 206) "Partial Content" else "OK",
                mimeType = spec.mimeType,
                contentLength = contentLength,
                contentRange = contentRange,
                acceptRanges = acceptRanges || contentLength != null,
                isSeekable = contentLength != null
            )
            if (isHead) return
            conn.inputStream.use { input ->
                copyAll(input, output, stillValid)
            }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun writeHeaders(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        mimeType: String,
        contentLength: Long?,
        contentRange: String? = null,
        acceptRanges: Boolean,
        isSeekable: Boolean
    ) {
        val opFlag = if (isSeekable) "01" else "00"
        val sb = StringBuilder().apply {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $mimeType\r\n")
            if (contentLength != null) {
                append("Content-Length: $contentLength\r\n")
            }
            if (contentRange != null) {
                append("Content-Range: $contentRange\r\n")
            }
            append("Accept-Ranges: ${if (acceptRanges) "bytes" else "none"}\r\n")
            append("transferMode.dlna.org: Streaming\r\n")
            append("contentFeatures.dlna.org: DLNA.ORG_OP=$opFlag;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun writeSimpleResponse(
        output: OutputStream,
        code: Int,
        text: String,
        mimeType: String,
        body: ByteArray
    ) {
        val headers = buildString {
            append("HTTP/1.1 $code $text\r\n")
            append("Content-Type: $mimeType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun copyAll(input: InputStream, output: OutputStream, stillValid: () -> Boolean) {
        val buf = ByteArray(32 * 1024)
        while (stillValid()) {
            val read = input.read(buf)
            if (read <= 0) break
            output.write(buf, 0, read)
            addBytes(read.toLong())
        }
        output.flush()
    }

    private fun copyLimited(
        input: InputStream,
        output: OutputStream,
        bytesToCopy: Long,
        stillValid: () -> Boolean
    ) {
        val buf = ByteArray(32 * 1024)
        var remaining = bytesToCopy
        while (remaining > 0 && stillValid()) {
            val want = buf.size.toLong().coerceAtMost(remaining).toInt()
            val read = input.read(buf, 0, want)
            if (read <= 0) break
            output.write(buf, 0, read)
            remaining -= read
            addBytes(read.toLong())
        }
        output.flush()
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        val trash = ByteArray(8192)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val read = input.read(trash, 0, trash.size.toLong().coerceAtMost(remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }

    private fun addBytes(delta: Long) {
        val total = totalBytesServed.addAndGet(delta)
        // Throttle StateFlow updates lightly
        if (total % (256 * 1024L) < delta) {
            _status.update { it.copy(bytesServed = total) }
        }
    }

    private fun updateClientCount() {
        _status.update { it.copy(activeClients = activeClients.get().coerceAtLeast(0)) }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (out.size() < 8192) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString(Charsets.US_ASCII.name())
            }
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, Charsets.US_ASCII)
            }
            out.write(b)
            prev = b
        }
        return out.toString(Charsets.US_ASCII.name())
    }

    internal fun parseRange(header: String, totalLength: Long): Pair<Long, Long>? {
        val value = header.trim()
        if (!value.startsWith("bytes=", ignoreCase = true)) return null
        val spec = value.substringAfter('=').substringBefore(',').trim()
        val parts = spec.split('-', limit = 2)
        if (parts.size != 2) return null
        return try {
            val startStr = parts[0].trim()
            val endStr = parts[1].trim()
            if (startStr.isEmpty() && endStr.isNotEmpty()) {
                val suffix = endStr.toLong()
                val start = (totalLength - suffix).coerceAtLeast(0L)
                start to (totalLength - 1L)
            } else {
                val start = startStr.toLong().coerceAtLeast(0L)
                val end = if (endStr.isEmpty()) totalLength - 1L else endStr.toLong().coerceAtMost(totalLength - 1L)
                if (start > end || start >= totalLength) null else start to end
            }
        } catch (_: NumberFormatException) {
            null
        }
    }
}
