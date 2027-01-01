package com.zsheep.box.hotspot

import com.zsheep.box.service.ConnectionItemModel
import com.zsheep.box.service.OutboundGroupItemModel
import com.zsheep.box.service.OutboundGroupModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference

data class ClashApiEndpoint(
    val port: Int,
    val secret: String,
    val host: String = "127.0.0.1",
)

data class ClashApiResult(
    val ok: Boolean,
    val statusCode: Int,
    val body: String = "",
    val detail: String = "",
)

data class ClashConnectionsSnapshot(
    val uploadTotal: Long = 0L,
    val downloadTotal: Long = 0L,
    val memoryBytes: Long = 0L,
    val connections: List<ConnectionItemModel> = emptyList(),
)

data class ClashConfigSnapshot(
    val currentMode: String = "",
    val modes: List<String> = emptyList(),
)

/**
 * Lightweight loopback HTTP/1.1 Clash API client used when ROOT_DIRECT_TPROXY runs
 * in single-core mode (only libsingbox_root.so running, no libbox CommandServer).
 */
object ClashApiClient {
    private const val MAX_BODY_BYTES = 4 * 1024 * 1024
    private const val MAX_LINE_BYTES = 16 * 1024
    private const val MAX_IDLE_SOCKETS = 2
    private const val IDLE_SOCKET_TTL_MS = 15_000L

    private class PooledSocket(
        val host: String,
        val port: Int,
        val socket: Socket,
        val input: BufferedInputStream,
        val lastUsedMs: Long,
    ) {
        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    private val poolLock = Any()
    private val idleSockets = ArrayDeque<PooledSocket>()

    private val activeRef = AtomicReference<ClashApiEndpoint?>(null)
    private val FRACTIONAL_SECONDS_REGEX = Regex("(\\.\\d{3})\\d+")
    private val TZ_OFFSET_REGEX = Regex("([+-]\\d{2}):(\\d{2})$")
    private val ISO_MILLIS_SDF: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }
    private val ISO_SECONDS_SDF: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    fun setActiveEndpoint(port: Int, secret: String, host: String = "127.0.0.1") {
        val cleanHost = host.trim().removePrefix("[").removeSuffix("]").ifEmpty { "127.0.0.1" }
        val prev = activeRef.get()
        if (HotspotInterfaceMatcher.isValidPort(port)) {
            if (prev == null || prev.host != cleanHost || prev.port != port) {
                closeIdleSockets()
            }
            activeRef.set(ClashApiEndpoint(port, secret, cleanHost))
        } else {
            activeRef.set(null)
            closeIdleSockets()
        }
    }

    fun clearActiveEndpoint() {
        activeRef.set(null)
        closeIdleSockets()
    }

    fun activeEndpoint(): ClashApiEndpoint? = activeRef.get()

    fun isActive(): Boolean = activeRef.get() != null

    fun formatHostHeader(host: String, port: Int): String {
        val cleanHost = host.trim().removePrefix("[").removeSuffix("]").ifEmpty { "127.0.0.1" }
        return if (cleanHost.contains(':')) "[$cleanHost]:$port" else "$cleanHost:$port"
    }

    private fun closeIdleSockets() {
        val toClose: List<PooledSocket>
        synchronized(poolLock) {
            toClose = idleSockets.toList()
            idleSockets.clear()
        }
        toClose.forEach { it.closeQuietly() }
    }

    private fun acquireSocket(host: String, port: Int, timeoutMs: Int): Pair<PooledSocket, Boolean> {
        val now = System.currentTimeMillis()
        val stale = ArrayList<PooledSocket>()
        var reused: PooledSocket? = null
        synchronized(poolLock) {
            val it = idleSockets.iterator()
            while (it.hasNext()) {
                val candidate = it.next()
                val expired = now - candidate.lastUsedMs > IDLE_SOCKET_TTL_MS || candidate.socket.isClosed || !candidate.socket.isConnected
                if (expired) {
                    it.remove()
                    stale.add(candidate)
                } else if (reused == null && candidate.host == host && candidate.port == port) {
                    it.remove()
                    reused = candidate
                }
            }
        }
        stale.forEach { it.closeQuietly() }
        val picked = reused
        if (picked != null) {
            picked.socket.soTimeout = timeoutMs
            return picked to true
        }
        val sock = Socket()
        try {
            sock.soTimeout = timeoutMs
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(host, port), timeoutMs.coerceAtMost(1000))
            val ins = BufferedInputStream(sock.getInputStream(), 8192)
            return PooledSocket(host, port, sock, ins, now) to false
        } catch (err: Throwable) {
            runCatching { sock.close() }
            throw err
        }
    }

    private fun releaseSocket(conn: PooledSocket, keepAlive: Boolean) {
        if (!keepAlive || conn.socket.isClosed || !conn.socket.isConnected) {
            conn.closeQuietly()
            return
        }
        val active = activeRef.get()
        if (active == null || active.host != conn.host || active.port != conn.port) {
            conn.closeQuietly()
            return
        }
        var evicted: PooledSocket? = null
        synchronized(poolLock) {
            if (idleSockets.size >= MAX_IDLE_SOCKETS) {
                evicted = idleSockets.removeFirst()
            }
            idleSockets.addLast(PooledSocket(conn.host, conn.port, conn.socket, conn.input, System.currentTimeMillis()))
        }
        evicted?.closeQuietly()
    }

    fun request(
        port: Int,
        secret: String,
        method: String,
        path: String,
        jsonBody: String? = null,
        readBody: Boolean = true,
        timeoutMs: Int = 2000,
        host: String = "127.0.0.1",
    ): ClashApiResult = runCatching {
        if (!HotspotInterfaceMatcher.isValidPort(port)) {
            return@runCatching ClashApiResult(false, -1, detail = "invalid port $port")
        }
        val cleanHost = host.trim().removePrefix("[").removeSuffix("]").ifEmpty { "127.0.0.1" }
        val hostHeader = formatHostHeader(cleanHost, port)
        val bodyBytes = jsonBody?.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("$method $path HTTP/1.1\r\n")
            append("Host: $hostHeader\r\n")
            if (secret.isNotEmpty()) {
                append("Authorization: Bearer $secret\r\n")
            }
            if (bodyBytes != null) {
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
            }
            append("Connection: keep-alive\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)

        for (attempt in 1..2) {
            val (conn, reused) = acquireSocket(cleanHost, port, timeoutMs)
            var keepAlive = false
            try {
                val out = conn.socket.getOutputStream()
                out.write(header)
                if (bodyBytes != null) {
                    out.write(bodyBytes)
                }
                out.flush()

                val headerText = readHeaders(conn.input)
                if (headerText == null) {
                    if (reused && attempt == 1) {
                        conn.closeQuietly()
                        continue
                    }
                    return@runCatching ClashApiResult(false, -1, detail = "empty HTTP response")
                }

                val headerLines = headerText.split("\r\n")
                val statusLine = headerLines.firstOrNull().orEmpty()
                val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0

                var contentLength = -1
                var isChunked = false
                var serverWantsClose = statusLine.startsWith("HTTP/1.0", ignoreCase = true)
                for (line in headerLines.drop(1)) {
                    val idx = line.indexOf(':')
                    if (idx <= 0) continue
                    val name = line.substring(0, idx).trim().lowercase(Locale.US)
                    val value = line.substring(idx + 1).trim()
                    if (name == "content-length") {
                        contentLength = value.toIntOrNull() ?: -1
                    } else if (name == "transfer-encoding" && value.lowercase(Locale.US).contains("chunked")) {
                        isChunked = true
                    } else if (name == "connection" && value.lowercase(Locale.US).contains("close")) {
                        serverWantsClose = true
                    }
                }

                val ok = code in 200..299
                if (contentLength > MAX_BODY_BYTES) {
                    return@runCatching ClashApiResult(false, -1, detail = "response body exceeds ${MAX_BODY_BYTES} bytes")
                }

                var fullyConsumed = false
                val rawBody = when {
                    code == 204 || code == 304 -> {
                        fullyConsumed = true
                        ""
                    }
                    !readBody && ok -> {
                        if (contentLength == 0) fullyConsumed = true
                        ""
                    }
                    isChunked -> {
                        val (text, complete) = readChunkedBody(conn.input)
                        fullyConsumed = complete
                        text
                    }
                    contentLength >= 0 -> {
                        val (text, complete) = readFixedBody(conn.input, contentLength)
                        fullyConsumed = complete
                        text
                    }
                    else -> readAllRemaining(conn.input)
                }

                keepAlive = !serverWantsClose && fullyConsumed
                return@runCatching if (ok) {
                    ClashApiResult(true, code, body = rawBody)
                } else {
                    ClashApiResult(false, code, body = rawBody, detail = rawBody.trim().take(200))
                }
            } catch (err: IOException) {
                conn.closeQuietly()
                if (reused && attempt == 1) {
                    continue
                }
                throw err
            } finally {
                releaseSocket(conn, keepAlive)
            }
        }
        ClashApiResult(false, -1, detail = "empty HTTP response")
    }.getOrElse { err ->
        ClashApiResult(false, -1, detail = err.message ?: err.javaClass.simpleName)
    }

    suspend fun getConfigSnapshot(): ClashConfigSnapshot? = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext null
        val res = request(ep.port, ep.secret, "GET", "/configs", host = ep.host)
        if (!res.ok || res.body.isBlank()) return@withContext null
        runCatching {
            val obj = JSONObject(res.body)
            val mode = obj.optString("mode", "")
            val modes = ArrayList<String>()
            obj.optJSONArray("mode-list")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.optString(i, "").trim()
                    if (m.isNotEmpty()) modes.add(m)
                }
            }
            if (modes.isEmpty()) {
                modes.addAll(listOf("Rule", "Global", "Direct"))
            }
            ClashConfigSnapshot(currentMode = mode, modes = modes)
        }.getOrNull()
    }

    suspend fun setClashMode(mode: String): ClashApiResult = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext ClashApiResult(false, -1, detail = "single-core API inactive")
        val trimmed = mode.trim()
        if (trimmed.isEmpty()) return@withContext ClashApiResult(false, -1, detail = "empty mode")
        val res = request(
            port = ep.port,
            secret = ep.secret,
            method = "PATCH",
            path = "/configs",
            jsonBody = JSONObject().put("mode", trimmed).toString(),
            readBody = false,
            host = ep.host,
        )
        if (res.ok) {
            request(ep.port, ep.secret, "DELETE", "/connections", readBody = false, host = ep.host)
        }
        res
    }

    suspend fun getGroups(): List<OutboundGroupModel>? = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext null
        val res = request(ep.port, ep.secret, "GET", "/proxies", timeoutMs = 3000, host = ep.host)
        if (!res.ok || res.body.isBlank()) return@withContext null
        runCatching {
            val root = JSONObject(res.body)
            val proxies = root.optJSONObject("proxies") ?: return@runCatching emptyList()
            val groups = ArrayList<OutboundGroupModel>()
            val keys = proxies.keys()
            while (keys.hasNext()) {
                val tag = keys.next()
                val obj = proxies.optJSONObject(tag) ?: continue
                val allArr = obj.optJSONArray("all") ?: continue
                val type = obj.optString("type", "")
                val selected = obj.optString("now", "")
                val selectable = type.equals("Selector", ignoreCase = true)
                val items = ArrayList<OutboundGroupItemModel>(allArr.length())
                for (i in 0 until allArr.length()) {
                    val memberTag = allArr.optString(i, "")
                    if (memberTag.isEmpty()) continue
                    val memberObj = proxies.optJSONObject(memberTag)
                    val memberType = memberObj?.optString("type", "").orEmpty()
                    val (delayMs, timeMs) = extractLatestDelay(memberObj?.optJSONArray("history"))
                    items.add(
                        OutboundGroupItemModel(
                            tag = memberTag,
                            type = memberType,
                            urlTestTimeMs = timeMs,
                            urlTestDelay = delayMs,
                        ),
                    )
                }
                groups.add(
                    OutboundGroupModel(
                        tag = tag,
                        type = type.lowercase(Locale.US),
                        selected = selected,
                        selectable = selectable,
                        isExpand = true,
                        items = items,
                    ),
                )
            }
            groups
        }.getOrNull()
    }

    suspend fun selectOutbound(groupTag: String, outboundTag: String): ClashApiResult = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext ClashApiResult(false, -1, detail = "single-core API inactive")
        if (groupTag.isBlank() || outboundTag.isBlank()) {
            return@withContext ClashApiResult(false, -1, detail = "blank tag")
        }
        val encodedGroup = encodePathSegment(groupTag)
        val res = request(
            port = ep.port,
            secret = ep.secret,
            method = "PUT",
            path = "/proxies/$encodedGroup",
            jsonBody = JSONObject().put("name", outboundTag).toString(),
            readBody = false,
            host = ep.host,
        )
        if (res.ok) {
            request(ep.port, ep.secret, "DELETE", "/connections", readBody = false, host = ep.host)
        }
        res
    }

    suspend fun urlTestGroup(
        groupTag: String,
        testUrl: String = "https://www.gstatic.com/generate_204",
        timeoutMs: Int = 5000,
    ): Boolean = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext false
        if (groupTag.isBlank()) return@withContext false
        val encodedUrl = URLEncoder.encode(testUrl, "UTF-8")
        val encodedGroup = encodePathSegment(groupTag)
        // First trigger group delay endpoint; if unsupported, probe members concurrently.
        val groupRes = request(
            port = ep.port,
            secret = ep.secret,
            method = "GET",
            path = "/group/$encodedGroup/delay?url=$encodedUrl&timeout=$timeoutMs",
            timeoutMs = timeoutMs + 2000,
            host = ep.host,
        )
        if (groupRes.ok) return@withContext true

        val groups = getGroups() ?: return@withContext false
        val target = groups.firstOrNull { it.tag == groupTag } ?: return@withContext false
        if (target.items.isEmpty()) return@withContext false
        coroutineScope {
            target.items.map { item ->
                async(Dispatchers.IO) {
                    val enc = encodePathSegment(item.tag)
                    request(
                        port = ep.port,
                        secret = ep.secret,
                        method = "GET",
                        path = "/proxies/$enc/delay?url=$encodedUrl&timeout=$timeoutMs",
                        timeoutMs = timeoutMs + 1500,
                        host = ep.host,
                    ).ok
                }
            }.awaitAll().any { it }
        }
    }

    suspend fun getConnections(): ClashConnectionsSnapshot? = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext null
        val res = request(ep.port, ep.secret, "GET", "/connections", timeoutMs = 3000, host = ep.host)
        if (!res.ok || res.body.isBlank()) return@withContext null
        runCatching {
            val root = JSONObject(res.body)
            val uploadTotal = root.optLong("uploadTotal", 0L)
            val downloadTotal = root.optLong("downloadTotal", 0L)
            val memory = root.optLong("memory", 0L)
            val list = ArrayList<ConnectionItemModel>()
            val conns = root.optJSONArray("connections")
            if (conns != null) {
                for (i in 0 until conns.length()) {
                    val c = conns.optJSONObject(i) ?: continue
                    val meta = c.optJSONObject("metadata")
                    val chainsArr = c.optJSONArray("chains")
                    val chains = ArrayList<String>()
                    if (chainsArr != null) {
                        for (j in 0 until chainsArr.length()) {
                            chainsArr.optString(j, "").takeIf { it.isNotEmpty() }?.let { chains.add(it) }
                        }
                    }
                    val host = meta?.optString("host", "").orEmpty()
                    val dstIp = meta?.optString("destinationIP", "").orEmpty()
                    val dstPort = meta?.optString("destinationPort", "").orEmpty()
                    val srcIp = meta?.optString("sourceIP", "").orEmpty()
                    val srcPort = meta?.optString("sourcePort", "").orEmpty()
                    val destination = if (dstIp.isNotEmpty() && dstPort.isNotEmpty()) {
                        "$dstIp:$dstPort"
                    } else if (host.isNotEmpty() && dstPort.isNotEmpty()) {
                        "$host:$dstPort"
                    } else {
                        dstIp.ifEmpty { host }
                    }
                    val source = if (srcIp.isNotEmpty() && srcPort.isNotEmpty()) "$srcIp:$srcPort" else srcIp
                    val displayDest = if (host.isNotEmpty() && dstPort.isNotEmpty()) "$host:$dstPort" else destination
                    val rule = buildString {
                        append(c.optString("rule", ""))
                        val payload = c.optString("rulePayload", "")
                        if (payload.isNotEmpty()) {
                            if (isNotEmpty()) append(' ')
                            append(payload)
                        }
                    }
                    val outbound = chains.firstOrNull().orEmpty()
                    val fromOutbound = if (chains.size > 1) chains.last() else ""
                    val ipVersion = if (dstIp.contains(':')) 6 else if (dstIp.isNotEmpty()) 4 else 0
                    val createdMs = parseIsoTimestampMs(c.optString("start", ""))
                    list.add(
                        ConnectionItemModel(
                            id = c.optString("id", ""),
                            inbound = meta?.optString("inboundName", "").orEmpty(),
                            inboundType = meta?.optString("type", "").orEmpty(),
                            ipVersion = ipVersion,
                            network = meta?.optString("network", "").orEmpty(),
                            source = source,
                            destination = destination,
                            domain = host,
                            displayDestination = displayDest,
                            protocol = meta?.optString("processPath", "").orEmpty().substringAfterLast('/'),
                            user = meta?.optString("uid", "").orEmpty(),
                            fromOutbound = fromOutbound,
                            createdAtMs = createdMs,
                            closedAtMs = null,
                            uploadSpeed = 0L,
                            downloadSpeed = 0L,
                            uploadTotal = c.optLong("upload", 0L),
                            downloadTotal = c.optLong("download", 0L),
                            rule = rule,
                            outbound = outbound,
                            outboundType = outbound,
                            chain = chains,
                        ),
                    )
                }
            }
            ClashConnectionsSnapshot(
                uploadTotal = uploadTotal,
                downloadTotal = downloadTotal,
                memoryBytes = memory,
                connections = list,
            )
        }.getOrNull()
    }

    suspend fun closeConnection(connectionId: String): ClashApiResult = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext ClashApiResult(false, -1, detail = "single-core API inactive")
        val enc = encodePathSegment(connectionId)
        request(ep.port, ep.secret, "DELETE", "/connections/$enc", readBody = false, host = ep.host)
    }

    suspend fun closeAllConnections(): ClashApiResult = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext ClashApiResult(false, -1, detail = "single-core API inactive")
        request(ep.port, ep.secret, "DELETE", "/connections", readBody = false, host = ep.host)
    }

    suspend fun flushDnsCache(): ClashApiResult = withContext(Dispatchers.IO) {
        val ep = activeRef.get() ?: return@withContext ClashApiResult(false, -1, detail = "single-core API inactive")
        request(ep.port, ep.secret, "POST", "/cache/dns/flush", readBody = false, host = ep.host)
    }

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun extractLatestDelay(history: JSONArray?): Pair<Int, Long> {
        if (history == null || history.length() == 0) return 0 to 0L
        val last = history.optJSONObject(history.length() - 1) ?: return 0 to 0L
        val delay = last.optInt("delay", 0)
        val timeMs = parseIsoTimestampMs(last.optString("time", ""))
        return delay to timeMs
    }

    private fun parseIsoTimestampMs(raw: String): Long {
        if (raw.isBlank()) return 0L
        return runCatching {
            // Normalize fractional seconds to milliseconds for SimpleDateFormat on older Android APIs.
            val normalized = raw
                .replace(FRACTIONAL_SECONDS_REGEX, "$1")
                .replace("Z", "+0000")
                .replace(TZ_OFFSET_REGEX, "$1$2")
            val sdf = if (normalized.indexOf('.') >= 0) ISO_MILLIS_SDF.get() else ISO_SECONDS_SDF.get()
            sdf?.parse(normalized)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun readHeaders(ins: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = ins.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            buf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) {
                val all = buf.toString("UTF-8")
                return all.removeSuffix("\r\n\r\n")
            }
            if (buf.size() > 64 * 1024) return buf.toString("UTF-8")
        }
    }

    private fun readLineAscii(ins: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = ins.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) {
                return buf.toString("UTF-8").removeSuffix("\r")
            }
            if (buf.size() >= MAX_LINE_BYTES) {
                throw IOException("HTTP line exceeds $MAX_LINE_BYTES bytes")
            }
            buf.write(b)
        }
    }

    private fun readFixedBody(ins: InputStream, length: Int): Pair<String, Boolean> {
        if (length > MAX_BODY_BYTES) {
            throw IOException("HTTP response body exceeds $MAX_BODY_BYTES bytes")
        }
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = ins.read(out, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return String(out, 0, offset, Charsets.UTF_8) to (offset == length)
    }

    private fun readChunkedBody(ins: InputStream): Pair<String, Boolean> {
        val out = ByteArrayOutputStream()
        var complete = false
        while (true) {
            val sizeLine = readLineAscii(ins)?.trim() ?: break
            val semi = sizeLine.indexOf(';')
            val hex = if (semi >= 0) sizeLine.substring(0, semi).trim() else sizeLine
            val chunkSize = hex.toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                // Consume optional trailer lines until the terminating empty line.
                while (true) {
                    val trailer = readLineAscii(ins) ?: break
                    if (trailer.isEmpty()) {
                        complete = true
                        break
                    }
                }
                break
            }
            if (out.size() + chunkSize > MAX_BODY_BYTES) {
                throw IOException("HTTP chunked response exceeds $MAX_BODY_BYTES bytes")
            }
            var remaining = chunkSize
            val buf = ByteArray(minOf(remaining, 8192))
            while (remaining > 0) {
                val read = ins.read(buf, 0, minOf(remaining, buf.size))
                if (read <= 0) return out.toString("UTF-8") to false
                out.write(buf, 0, read)
                remaining -= read
            }
            // Consume trailing CRLF
            if (readLineAscii(ins) == null) {
                return out.toString("UTF-8") to false
            }
        }
        return out.toString("UTF-8") to complete
    }

    private fun readAllRemaining(ins: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val read = ins.read(buf)
            if (read <= 0) break
            if (out.size() + read > MAX_BODY_BYTES) {
                throw IOException("HTTP response body exceeds $MAX_BODY_BYTES bytes")
            }
            out.write(buf, 0, read)
        }
        return out.toString("UTF-8")
    }
}
