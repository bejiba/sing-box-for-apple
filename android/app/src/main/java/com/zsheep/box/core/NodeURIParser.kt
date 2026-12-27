package com.zsheep.box.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Parses single or newline-separated proxy share URIs (`ss://`, `vmess://`, `vless://`,
 * `trojan://`, `hysteria2://`, `hy2://`) into standard sing-box outbound JSONObjects.
 */
object NodeURIParser {
    data class ParseBatchResult(
        val outbounds: List<JSONObject> = emptyList(),
        val errors: List<String> = emptyList(),
    )

    fun parseMultiple(input: String): ParseBatchResult {
        val lines = input.lineSequence()
            .map { sanitizeLine(it) }
            .filter { it.isNotEmpty() }
            .toList()
        val outbounds = ArrayList<JSONObject>()
        val errors = ArrayList<String>()
        lines.forEachIndexed { idx, line ->
            try {
                outbounds.add(parseSingle(line))
            } catch (e: Throwable) {
                errors.add("Line ${idx + 1}: ${e.message ?: "Parse error"}")
            }
        }
        return ParseBatchResult(outbounds = outbounds, errors = errors)
    }

    fun parseSingle(rawLine: String): JSONObject {
        val line = sanitizeLine(rawLine)
        require(line.isNotEmpty()) { "Empty URI." }
        val lower = line.lowercase()
        return when {
            lower.startsWith("ss://") -> parseShadowsocks(line)
            lower.startsWith("vmess://") -> parseVMess(line)
            lower.startsWith("vless://") -> parseVLESS(line)
            lower.startsWith("trojan://") -> parseTrojan(line)
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") -> parseHysteria2(line)
            else -> throw IllegalArgumentException("Unsupported URI scheme. Supported: ss, vmess, vless, trojan, hysteria2, hy2.")
        }
    }

    private fun parseShadowsocks(line: String): JSONObject {
        val withoutScheme = line.removePrefixIgnoreCase("ss://")
        val (beforeFragment, fragment) = splitFragment(withoutScheme)
        val fragmentTag = fragment?.let { decodePercent(it) }?.nonEmpty()
        val qIdx = beforeFragment.indexOf('?')
        val mainPart = if (qIdx >= 0) beforeFragment.substring(0, qIdx) else beforeFragment
        val queryString = if (qIdx >= 0) beforeFragment.substring(qIdx + 1) else null
        val query = parseQueryParams(queryString)

        val method: String
        val password: String
        val host: String
        val port: Int

        val atIdx = mainPart.lastIndexOf('@')
        if (atIdx >= 0) {
            val userInfo = mainPart.substring(0, atIdx)
            val hostPort = mainPart.substring(atIdx + 1)
            val parsedHostPort = parseHostPort(hostPort)
            host = parsedHostPort.first
            port = parsedHostPort.second

            val decoded = decodeBase64String(userInfo)?.takeIf { ':' in it }
                ?: (decodePercent(userInfo) ?: userInfo)
            val colonIdx = decoded.indexOf(':')
            require(colonIdx >= 0) { "Invalid Shadowsocks userinfo format." }
            method = decoded.substring(0, colonIdx).trim()
            password = decoded.substring(colonIdx + 1)
        } else {
            val trimmedMain = mainPart.trim('/', ' ')
            val decoded = decodeBase64String(trimmedMain)
                ?: throw IllegalArgumentException("Invalid legacy Shadowsocks URI.")
            val decAt = decoded.lastIndexOf('@')
            require(decAt >= 0) { "Invalid legacy Shadowsocks URI." }
            val creds = decoded.substring(0, decAt)
            val hostPort = decoded.substring(decAt + 1)
            val parsedHostPort = parseHostPort(hostPort)
            host = parsedHostPort.first
            port = parsedHostPort.second
            val colonIdx = creds.indexOf(':')
            require(colonIdx >= 0) { "Invalid Shadowsocks credentials." }
            method = creds.substring(0, colonIdx).trim()
            password = creds.substring(colonIdx + 1)
        }

        require(host.isNotEmpty()) { "Shadowsocks URI missing server host." }
        require(method.isNotEmpty()) { "Shadowsocks URI missing encryption method." }
        val tag = fragmentTag ?: query["remarks"]?.nonEmpty() ?: "$host:$port"

        val result = JSONObject().apply {
            put("type", "shadowsocks")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("method", method)
            put("password", password)
        }

        query["plugin"]?.nonEmpty()?.let { pluginRaw ->
            val parts = pluginRaw.split(';', limit = 2)
            val name = parts[0].trim()
            if (name.isNotEmpty()) {
                result.put("plugin", if (name == "simple-obfs") "obfs-local" else name)
                if (parts.size > 1 && parts[1].isNotEmpty()) {
                    result.put("plugin_opts", parts[1])
                }
            }
        }
        return result
    }

    private fun parseVMess(line: String): JSONObject {
        val withoutScheme = line.removePrefixIgnoreCase("vmess://")
        val (beforeFragment, rawFragment) = splitFragment(withoutScheme)
        val fragmentTag = rawFragment?.let { decodePercent(it) }?.nonEmpty()
        val qIdx = beforeFragment.indexOf('?')
        val mainPart = if (qIdx >= 0) beforeFragment.substring(0, qIdx) else beforeFragment
        val query = parseQueryParams(if (qIdx >= 0) beforeFragment.substring(qIdx + 1) else null)

        if ('@' in mainPart) {
            return parseVMessURI(beforeFragment, fragmentTag, query)
        }

        val candidate = mainPart.trim('/', ' ')
        val decoded = decodeBase64String(candidate)
            ?: throw IllegalArgumentException("Invalid VMess base64 payload.")
        val trimmed = decoded.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null) return parseVMessJSON(json, fragmentTag, query)
        }
        val atIdx = trimmed.lastIndexOf('@')
        if (atIdx >= 0) {
            return parseShadowrocketVMess(
                creds = trimmed.substring(0, atIdx),
                hostPort = trimmed.substring(atIdx + 1),
                fragmentTag = fragmentTag,
                query = query,
            )
        }
        throw IllegalArgumentException("Invalid VMess payload format.")
    }

    private fun parseVMessJSON(
        json: JSONObject,
        fragmentTag: String?,
        query: Map<String, String>,
    ): JSONObject {
        val host = json.optString("add", "").trim()
        val uuid = json.optString("id", "").trim()
        require(host.isNotEmpty() && uuid.isNotEmpty()) { "VMess payload missing 'add' or 'id'." }

        val port = intValue(json.opt("port")) ?: 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val tag = json.optString("ps", "").nonEmpty()
            ?: fragmentTag
            ?: query["remarks"]?.nonEmpty()
            ?: "$host:$port"
        val security = json.optString("scy", "").nonEmpty()
            ?: json.optString("security", "").nonEmpty()
            ?: "auto"
        val alterId = max(0, intValue(json.opt("aid")) ?: 0)

        val result = JSONObject().apply {
            put("type", "vmess")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("security", security)
            put("alter_id", alterId)
        }
        val pktEnc = json.optString("packetEncoding", "").nonEmpty()
            ?: json.optString("packet_encoding", "").nonEmpty()
        if (pktEnc != null) result.put("packet_encoding", pktEnc)

        val tlsStr = json.optString("tls", "").trim().lowercase()
        val secStr = json.optString("security", "").trim().lowercase()
        val tlsEnabled = boolValue(json.opt("tls")) || tlsStr == "tls" || tlsStr == "reality" || secStr == "tls" || secStr == "reality"
        if (tlsEnabled) {
            val tls = JSONObject().apply { put("enabled", true) }
            val sni = json.optString("sni", "").nonEmpty() ?: json.optString("host", "").nonEmpty()
            if (sni != null) tls.put("server_name", sni)
            val alpnArr = json.optJSONArray("alpn")
            if (alpnArr != null && alpnArr.length() > 0) {
                tls.put("alpn", alpnArr)
            } else {
                json.optString("alpn", "").nonEmpty()?.let { rawAlpn ->
                    val list = rawAlpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (list.isNotEmpty()) tls.put("alpn", JSONArray(list))
                }
            }
            json.optString("fp", "").nonEmpty()?.let { fp ->
                tls.put("utls", JSONObject().apply {
                    put("enabled", true)
                    put("fingerprint", fp)
                })
            }
            if (boolValue(json.opt("allowInsecure")) || boolValue(json.opt("allow_insecure")) ||
                boolValue(json.opt("skip-cert-verify")) || boolValue(json.opt("insecure"))
            ) {
                tls.put("insecure", true)
            }
            if (tlsStr == "reality" || secStr == "reality") {
                val reality = JSONObject().apply { put("enabled", true) }
                json.optString("pbk", "").nonEmpty()?.let { reality.put("public_key", it) }
                json.optString("sid", "").nonEmpty()?.let { reality.put("short_id", it) }
                tls.put("reality", reality)
                if (!tls.has("utls")) {
                    tls.put("utls", JSONObject().apply {
                        put("enabled", true)
                        put("fingerprint", "chrome")
                    })
                }
            }
            result.put("tls", tls)
        }

        val net = json.optString("net", "").trim().lowercase()
        val headerType = json.optString("type", "").trim().lowercase()
        val pathVal = json.optString("path", "")
        val hostVal = json.optString("host", "")
        val serviceName = json.optString("serviceName", "").nonEmpty()
            ?: json.optString("service_name", "").nonEmpty()
            ?: pathVal
        val resolvedNet = if (net == "tcp" && headerType == "http") "http" else net
        buildTransport(resolvedNet, hostVal, pathVal, serviceName)?.let {
            result.put("transport", it)
        }
        return result
    }

    private fun parseShadowrocketVMess(
        creds: String,
        hostPort: String,
        fragmentTag: String?,
        query: Map<String, String>,
    ): JSONObject {
        val (host, port) = parseHostPort(hostPort)
        require(host.isNotEmpty()) { "VMess URI missing server host." }
        val colonIdx = creds.indexOf(':')
        val method: String
        val uuid: String
        if (colonIdx >= 0) {
            method = creds.substring(0, colonIdx).nonEmpty() ?: "auto"
            uuid = creds.substring(colonIdx + 1).trim()
        } else {
            method = query["method"]?.nonEmpty() ?: query["scy"]?.nonEmpty() ?: "auto"
            uuid = creds.trim()
        }
        require(uuid.isNotEmpty()) { "VMess URI missing UUID." }
        val tag = fragmentTag ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        val alterId = max(0, intValue(query["alterId"] ?: query["aid"]) ?: 0)

        val result = JSONObject().apply {
            put("type", "vmess")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("security", method)
            put("alter_id", alterId)
        }
        val secParam = (query["security"] ?: "").lowercase()
        if (boolValue(query["tls"]) || secParam == "tls" || secParam == "reality") {
            result.put("tls", buildTlsFromQuery(query, allowFallbackSniHost = true))
        }
        val obfs = (query["obfs"] ?: query["type"] ?: "").lowercase()
        val obfsHost = extractObfsParamHost(query["obfsParam"]) ?: (query["host"] ?: "")
        val pathVal = query["path"] ?: ""
        val serviceName = query["serviceName"] ?: query["service_name"] ?: pathVal
        buildTransport(obfs, obfsHost, pathVal, serviceName)?.let { result.put("transport", it) }
        return result
    }

    private fun parseVMessURI(
        beforeFragment: String,
        fragmentTag: String?,
        fallbackQuery: Map<String, String>,
    ): JSONObject {
        val uri = safeUri("vmess://$beforeFragment")
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid VMess URI.")
        val rawCred = uri.userInfo ?: ""
        val colonIdx = rawCred.indexOf(':')
        val credMethod = if (colonIdx >= 0) rawCred.substring(0, colonIdx).nonEmpty() else null
        val uuid = (if (colonIdx >= 0) rawCred.substring(colonIdx + 1) else rawCred).trim()
        require(uuid.isNotEmpty()) { "VMess URI missing UUID." }
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = fallbackQuery + parseQueryParams(uri.rawQuery)
        val tag = fragmentTag ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        val security = credMethod ?: query["encryption"]?.nonEmpty() ?: query["scy"]?.nonEmpty() ?: "auto"
        val alterId = max(0, intValue(query["aid"] ?: query["alterId"]) ?: 0)

        val result = JSONObject().apply {
            put("type", "vmess")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("security", security)
            put("alter_id", alterId)
        }
        val secMode = (query["security"] ?: "").lowercase()
        if (secMode == "tls" || secMode == "reality" || boolValue(query["tls"])) {
            result.put("tls", buildTlsFromQuery(query, allowFallbackSniHost = false, forceReality = secMode == "reality"))
        }
        val net = (query["type"] ?: query["obfs"] ?: "").lowercase()
        val headerType = (query["headerType"] ?: "").lowercase()
        val resolvedNet = if (net == "tcp" && headerType == "http") "http" else net
        buildTransport(
            resolvedNet,
            query["host"] ?: "",
            query["path"] ?: "",
            query["serviceName"] ?: query["service_name"] ?: "",
        )?.let { result.put("transport", it) }
        return result
    }

    private fun parseVLESS(line: String): JSONObject {
        val (beforeFragment, rawFragment) = splitFragment(line)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid VLESS URI.")
        val uuid = (uri.userInfo ?: "").trim()
        require(uuid.isNotEmpty()) { "VLESS URI missing UUID." }
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"

        val result = JSONObject().apply {
            put("type", "vless")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
        }
        query["flow"]?.nonEmpty()?.let { result.put("flow", it) }
        val pktEnc = query["packetEncoding"]?.nonEmpty() ?: query["packet_encoding"]?.nonEmpty()
        if (pktEnc != null) result.put("packet_encoding", pktEnc)

        val sec = (query["security"] ?: "").lowercase()
        if (sec == "tls" || sec == "reality" || boolValue(query["tls"])) {
            result.put("tls", buildTlsFromQuery(query, allowFallbackSniHost = false, forceReality = sec == "reality"))
        }
        val net = (query["type"] ?: "").lowercase()
        val headerType = (query["headerType"] ?: "").lowercase()
        val resolvedNet = if (net == "tcp" && headerType == "http") "http" else net
        buildTransport(
            resolvedNet,
            query["host"] ?: "",
            query["path"] ?: "",
            query["serviceName"] ?: query["service_name"] ?: "",
        )?.let { result.put("transport", it) }
        return result
    }

    private fun parseTrojan(line: String): JSONObject {
        val (beforeFragment, rawFragment) = splitFragment(line)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid Trojan URI.")
        val password = uri.userInfo?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Trojan URI missing password.")
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        val isReality = (query["security"] ?: "").lowercase() == "reality"

        val result = JSONObject().apply {
            put("type", "trojan")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("password", password)
            put("tls", buildTlsFromQuery(query, allowFallbackSniHost = false, forceReality = isReality))
        }
        val net = (query["type"] ?: "").lowercase()
        val headerType = (query["headerType"] ?: "").lowercase()
        val resolvedNet = if (net == "tcp" && headerType == "http") "http" else net
        buildTransport(
            resolvedNet,
            query["host"] ?: "",
            query["path"] ?: "",
            query["serviceName"] ?: query["service_name"] ?: "",
        )?.let { result.put("transport", it) }
        return result
    }

    private fun parseHysteria2(line: String): JSONObject {
        val normalized = if (line.lowercase().startsWith("hy2://")) {
            "hysteria2://" + line.drop(6)
        } else {
            "hysteria2://" + line.drop(12)
        }
        val (beforeFragment, rawFragment) = splitFragment(normalized)
        val (sanitizedUri, authorityPorts) = extractHysteria2AuthorityPortRange(beforeFragment)
        val uri = safeUri(sanitizedUri)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid Hysteria2 URI.")
        val password = uri.userInfo ?: ""
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val parsedServerPorts = parseHysteria2ServerPorts(
            queryMPort = query["mport"] ?: query["ports"],
            queryServerPorts = query["server_ports"] ?: query["server-ports"],
            authorityPorts = authorityPorts,
        )
        val fallbackPort = parsedServerPorts.firstOrNull() ?: port.toString()
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty()
            ?: query["remarks"]?.nonEmpty()
            ?: "$host:$fallbackPort"

        val tls = JSONObject().apply {
            put("enabled", true)
            val sni = query["sni"]?.nonEmpty() ?: query["peer"]?.nonEmpty()
            if (sni != null) put("server_name", sni)
            if (boolValue(query["insecure"]) || boolValue(query["allowInsecure"])) put("insecure", true)
            query["alpn"]?.nonEmpty()?.let { alpn ->
                val list = alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (list.isNotEmpty()) put("alpn", JSONArray(list))
            }
        }

        val result = JSONObject().apply {
            put("type", "hysteria2")
            put("tag", tag)
            put("server", host)
            put("password", password)
            put("tls", tls)
        }
        if (parsedServerPorts.isNotEmpty()) {
            result.put("server_ports", JSONArray(parsedServerPorts))
            val hop = query["hop_interval"]?.nonEmpty()
                ?: query["hop-interval"]?.nonEmpty()
                ?: query["hopInterval"]?.nonEmpty()
                ?: query["hop"]?.nonEmpty()
            if (hop != null) {
                result.put("hop_interval", if (hop.all { it.isDigit() }) "${hop}s" else hop)
            }
        } else {
            result.put("server_port", port)
        }
        query["obfs"]?.nonEmpty()?.takeIf { !it.equals("none", ignoreCase = true) }?.let { obfsType ->
            val obfs = JSONObject().apply { put("type", obfsType) }
            val obfsPass = query["obfs-password"]?.nonEmpty() ?: query["obfs_password"]?.nonEmpty()
            if (obfsPass != null) obfs.put("password", obfsPass)
            result.put("obfs", obfs)
        }
        (query["up"]?.nonEmpty() ?: query["upmbps"]?.nonEmpty())?.let { parseMbpsInt(it) }?.let {
            result.put("up_mbps", it)
        }
        (query["down"]?.nonEmpty() ?: query["downmbps"]?.nonEmpty())?.let { parseMbpsInt(it) }?.let {
            result.put("down_mbps", it)
        }
        return result
    }

    private fun extractHysteria2AuthorityPortRange(uri: String): Pair<String, String?> {
        val schemeIdx = uri.indexOf("://")
        if (schemeIdx < 0) return uri to null
        val authStart = schemeIdx + 3
        val rest = uri.substring(authStart)
        val relEnd = rest.indexOfFirst { it == '/' || it == '?' }
        val authEnd = if (relEnd >= 0) authStart + relEnd else uri.length
        val authority = uri.substring(authStart, authEnd)
        val atIdx = authority.lastIndexOf('@')
        val hostPortStart = if (atIdx >= 0) atIdx + 1 else 0
        val hostPort = authority.substring(hostPortStart)
        val searchFrom = if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close >= 0) close + 1 else 0
        } else 0
        val colonIdx = hostPort.indexOf(':', startIndex = searchFrom)
        if (colonIdx < 0) return uri to null
        val portSpec = hostPort.substring(colonIdx + 1)
        if ('-' !in portSpec && ',' !in portSpec && ';' !in portSpec) return uri to null
        val hostOnly = hostPort.substring(0, colonIdx)
        val rebuiltAuthority = authority.substring(0, hostPortStart) + hostOnly + ":443"
        val rebuiltUri = uri.substring(0, authStart) + rebuiltAuthority + uri.substring(authEnd)
        return rebuiltUri to portSpec
    }

    private fun parseHysteria2ServerPorts(
        queryMPort: String?,
        queryServerPorts: String?,
        authorityPorts: String?,
    ): List<String> {
        val raw = queryServerPorts?.nonEmpty() ?: queryMPort?.nonEmpty() ?: authorityPorts?.nonEmpty() ?: return emptyList()
        return raw.split(',', ';', '\n')
            .map { it.trim().replace('-', ':') }
            .filter { it.isNotEmpty() }
    }

    private fun buildTlsFromQuery(
        query: Map<String, String>,
        allowFallbackSniHost: Boolean,
        forceReality: Boolean = false,
    ): JSONObject {
        val tls = JSONObject().apply { put("enabled", true) }
        val sni = query["sni"]?.nonEmpty()
            ?: query["peer"]?.nonEmpty()
            ?: if (allowFallbackSniHost) query["host"]?.nonEmpty() else null
        if (sni != null) tls.put("server_name", sni)
        if (boolValue(query["allowInsecure"]) || boolValue(query["insecure"])) tls.put("insecure", true)
        query["alpn"]?.nonEmpty()?.let { alpn ->
            val list = alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (list.isNotEmpty()) tls.put("alpn", JSONArray(list))
        }
        query["fp"]?.nonEmpty()?.let { fp ->
            tls.put("utls", JSONObject().apply {
                put("enabled", true)
                put("fingerprint", fp)
            })
        }
        if (forceReality) {
            val reality = JSONObject().apply { put("enabled", true) }
            query["pbk"]?.nonEmpty()?.let { reality.put("public_key", it) }
            query["sid"]?.nonEmpty()?.let { reality.put("short_id", it) }
            tls.put("reality", reality)
            if (!tls.has("utls")) {
                tls.put("utls", JSONObject().apply {
                    put("enabled", true)
                    put("fingerprint", "chrome")
                })
            }
        }
        return tls
    }

    private fun buildTransport(type: String, host: String, path: String, serviceName: String): JSONObject? =
        when (type) {
            "ws", "websocket" -> JSONObject().apply {
                put("type", "ws")
                if (path.isNotEmpty()) put("path", path)
                if (host.isNotEmpty()) put("headers", JSONObject().put("Host", host))
            }
            "grpc" -> JSONObject().apply {
                put("type", "grpc")
                if (serviceName.isNotEmpty()) put("service_name", serviceName)
            }
            "http", "h2" -> JSONObject().apply {
                put("type", "http")
                if (path.isNotEmpty()) put("path", path)
                if (host.isNotEmpty()) {
                    put("host", JSONArray(host.split(',').map { it.trim() }))
                }
            }
            "httpupgrade" -> JSONObject().apply {
                put("type", "httpupgrade")
                if (path.isNotEmpty()) put("path", path)
                if (host.isNotEmpty()) put("host", host)
            }
            "quic" -> JSONObject().put("type", "quic")
            else -> null
        }

    private fun sanitizeLine(raw: String): String {
        val invisible = setOf('\u200B', '\u200C', '\u200D', '\uFEFF', '\u200E', '\u200F', '\u202A', '\u202B', '\u202C')
        return raw.filterNot { it in invisible }.replace('\u00A0', ' ').trim()
    }

    private fun safeUri(raw: String): URI =
        runCatching { URI(raw) }.getOrElse {
            URI(raw.replace(" ", "%20"))
        }

    private fun splitFragment(text: String): Pair<String, String?> {
        val idx = text.indexOf('#')
        return if (idx < 0) text to null else text.substring(0, idx) to text.substring(idx + 1)
    }

    private fun parseHostPort(hostPort: String): Pair<String, Int> {
        val cleaned = hostPort.trim('/', ' ')
        if (cleaned.startsWith("[")) {
            val close = cleaned.indexOf(']')
            require(close >= 0) { "Invalid IPv6 host format." }
            val host = cleaned.substring(1, close)
            val rest = cleaned.substring(close + 1)
            if (rest.startsWith(":")) {
                val port = rest.drop(1).toIntOrNull() ?: throw IllegalArgumentException("Invalid port.")
                require(port in 1..65535) { "Server port must be between 1 and 65535." }
                return host to port
            }
            return host to 443
        }
        val colonIdx = cleaned.lastIndexOf(':')
        require(colonIdx >= 0) { "Missing or invalid server port." }
        val port = cleaned.substring(colonIdx + 1).toIntOrNull()
            ?: throw IllegalArgumentException("Missing or invalid server port.")
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        return cleaned.substring(0, colonIdx) to port
    }

    private fun extractObfsParamHost(rawParam: String?): String? {
        val trimmed = rawParam?.nonEmpty() ?: return null
        if (trimmed.startsWith("{")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null) {
                return json.optString("Host", "").nonEmpty() ?: json.optString("host", "").nonEmpty()
            }
        }
        return trimmed
    }

    private fun parseQueryParams(queryString: String?): Map<String, String> {
        if (queryString.isNullOrEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in queryString.split('&')) {
            val parts = pair.split('=', limit = 2)
            val k = decodePercent(parts[0]) ?: continue
            val v = if (parts.size > 1) (decodePercent(parts[1]) ?: parts[1]) else ""
            map[k] = v
        }
        return map
    }

    private fun decodePercent(raw: String): String? =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull()

    private fun decodeBase64String(raw: String): String? {
        fun tryDecode(s: String): String? {
            var b64 = s.filterNot { it.isWhitespace() }.replace('-', '+').replace('_', '/')
            val rem = b64.length % 4
            if (rem > 0) b64 += "=".repeat(4 - rem)
            return runCatching {
                String(Base64.getDecoder().decode(b64), Charsets.UTF_8)
            }.getOrNull()
        }
        return tryDecode(raw) ?: decodePercent(raw)?.takeIf { it != raw }?.let { tryDecode(it) }
    }

    private fun parseMbpsInt(raw: String): Int? {
        val m = Regex("""^(\d+(?:\.\d+)?)""").find(raw.trim()) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        if (v <= 0) return null
        return max(1, v.roundToInt())
    }

    private fun intValue(any: Any?): Int? = when (any) {
        is Number -> any.toInt()
        is String -> any.trim().toIntOrNull()
        else -> null
    }

    private fun boolValue(any: Any?): Boolean = when (any) {
        is Boolean -> any
        is Number -> any.toInt() != 0
        is String -> any.trim().lowercase().let { it == "1" || it == "true" || it == "yes" }
        else -> false
    }

    private fun String.removePrefixIgnoreCase(prefix: String): String =
        if (startsWith(prefix, ignoreCase = true)) substring(prefix.length) else this

    private fun String.nonEmpty(): String? = trim().takeIf { it.isNotEmpty() }
}
