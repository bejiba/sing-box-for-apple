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
 * `trojan://`, `hysteria://`, `hysteria2://`, `hy2://`, `anytls://`, `tuic://`, `socks://`,
 * `socks5://`, `socks4://`, `socks4a://`, `http://`, `https://`, `ssh://`, `naive+https://`,
 * `naive+quic://`, `wg://`, `wireguard://`) and WireGuard `.conf` blocks into standard
 * sing-box outbound/endpoint JSONObjects.
 */
object NodeURIParser {
    val endpointTypes: Set<String> = setOf("wireguard")

    data class ParseBatchResult(
        val outbounds: List<JSONObject> = emptyList(),
        val errors: List<String> = emptyList(),
    ) {
        val endpoints: List<JSONObject>
            get() = outbounds.filter { it.optString("type", "").lowercase() in endpointTypes }
    }

    fun parseMultiple(input: String): ParseBatchResult {
        val lowerInput = input.lowercase()
        if ("[interface]" in lowerInput && "[peer]" in lowerInput) {
            return runCatching {
                ParseBatchResult(outbounds = listOf(parseWireGuardConfig(input)))
            }.getOrElse { e ->
                ParseBatchResult(errors = listOf("WireGuard config: ${e.message ?: "Parse error"}"))
            }
        }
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
            lower.startsWith("hysteria://") || lower.startsWith("hy://") -> parseHysteria(line)
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") -> parseHysteria2(line)
            lower.startsWith("anytls://") -> parseAnyTLS(line)
            lower.startsWith("tuic://") -> parseTUIC(line)
            lower.startsWith("socks://") || lower.startsWith("socks5://") ||
                lower.startsWith("socks4://") || lower.startsWith("socks4a://") -> parseSOCKS(line)
            lower.startsWith("http://") || lower.startsWith("https://") -> parseHTTP(line)
            lower.startsWith("ssh://") -> parseSSH(line)
            lower.startsWith("naive+https://") || lower.startsWith("naive+quic://") -> parseNaive(line)
            lower.startsWith("wg://") || lower.startsWith("wireguard://") -> parseWireGuardURI(line)
            else -> throw IllegalArgumentException(
                "Unsupported URI scheme. Supported: ss, vmess, vless, trojan, hysteria, hysteria2, hy2, anytls, tuic, socks/socks4/socks4a/socks5, http/https, ssh, naive+https/naive+quic, wg/wireguard."
            )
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
            applyECH(
                tls,
                echValue = json.opt("ech"),
                configValue = json.opt("ech_config") ?: json.opt("echConfig"),
                queryServerName = json.opt("ech_query_server_name") ?: json.opt("echQueryServerName"),
            )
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
            applyECHFromQuery(this, query)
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

    private fun parseHysteria(line: String): JSONObject {
        val normalized = if (line.lowercase().startsWith("hy://")) {
            "hysteria://" + line.drop(5)
        } else {
            "hysteria://" + line.drop(11)
        }
        val (beforeFragment, rawFragment) = splitFragment(normalized)
        val (sanitizedUri, authorityPorts) = extractHysteria2AuthorityPortRange(beforeFragment)
        val uri = safeUri(sanitizedUri)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid Hysteria URI.")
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
            val sni = query["peer"]?.nonEmpty() ?: query["sni"]?.nonEmpty()
            if (sni != null) put("server_name", sni)
            if (boolValue(query["insecure"]) || boolValue(query["allowInsecure"])) put("insecure", true)
            query["alpn"]?.nonEmpty()?.let { alpn ->
                val list = alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (list.isNotEmpty()) put("alpn", JSONArray(list))
            }
            applyECHFromQuery(this, query)
        }

        val result = JSONObject().apply {
            put("type", "hysteria")
            put("tag", tag)
            put("server", host)
            put("tls", tls)
        }
        if (parsedServerPorts.isNotEmpty()) {
            result.put("server_ports", JSONArray(parsedServerPorts))
            val hop = query["hop_interval"]?.nonEmpty() ?: query["hop-interval"]?.nonEmpty()
            if (hop != null) {
                result.put("hop_interval", if (hop.all { it.isDigit() }) "${hop}s" else hop)
            }
        } else {
            result.put("server_port", port)
        }
        val auth = query["auth"]?.nonEmpty() ?: query["auth_str"]?.nonEmpty() ?: uri.userInfo?.nonEmpty()
        if (auth != null) result.put("auth_str", auth)
        val obfs = query["obfs"]?.nonEmpty() ?: query["obfsParam"]?.nonEmpty()
        if (obfs != null) result.put("obfs", obfs)
        (query["up"]?.nonEmpty() ?: query["upmbps"]?.nonEmpty())?.let { parseMbpsInt(it) }?.let {
            result.put("up_mbps", it)
        }
        (query["down"]?.nonEmpty() ?: query["downmbps"]?.nonEmpty())?.let { parseMbpsInt(it) }?.let {
            result.put("down_mbps", it)
        }
        return result
    }

    private fun parseAnyTLS(line: String): JSONObject {
        val (beforeFragment, rawFragment) = splitFragment(line)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid AnyTLS URI.")
        val password = uri.userInfo?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("AnyTLS URI missing password.")
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"

        val result = JSONObject().apply {
            put("type", "anytls")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("password", password)
            put("tls", buildTlsFromQuery(query, allowFallbackSniHost = false))
        }
        query["idle_session_check_interval"]?.nonEmpty()?.let {
            result.put("idle_session_check_interval", if (it.all(Char::isDigit)) "${it}s" else it)
        }
        query["idle_session_timeout"]?.nonEmpty()?.let {
            result.put("idle_session_timeout", if (it.all(Char::isDigit)) "${it}s" else it)
        }
        intValue(query["min_idle_session"])?.takeIf { it >= 0 }?.let { result.put("min_idle_session", it) }
        query["client_metadata"]?.nonEmpty()?.let { result.put("client_metadata", it) }
        return result
    }

    private fun parseTUIC(line: String): JSONObject {
        val (beforeFragment, rawFragment) = splitFragment(line)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid TUIC URI.")
        val userInfo = uri.userInfo ?: ""
        val colonIdx = userInfo.indexOf(':')
        val uuid = (if (colonIdx >= 0) userInfo.substring(0, colonIdx) else userInfo).trim()
        val password = if (colonIdx >= 0) userInfo.substring(colonIdx + 1) else ""
        require(uuid.isNotEmpty()) { "TUIC URI missing UUID." }
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"

        val tls = buildTlsFromQuery(query, allowFallbackSniHost = false)
        if (boolValue(query["disable_sni"])) {
            tls.put("disable_sni", true)
            tls.remove("server_name")
        }

        val result = JSONObject().apply {
            put("type", "tuic")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("uuid", uuid)
            put("password", password)
            put("tls", tls)
        }
        (query["congestion_control"]?.nonEmpty() ?: query["congestion-control"]?.nonEmpty())?.let {
            result.put("congestion_control", it.lowercase())
        }
        (query["udp_relay_mode"]?.nonEmpty() ?: query["udp-relay-mode"]?.nonEmpty())?.let {
            result.put("udp_relay_mode", it.lowercase())
        }
        if (boolValue(query["udp_over_stream"]) || boolValue(query["udp-over-stream"])) {
            result.put("udp_over_stream", true)
        }
        if (boolValue(query["zero_rtt_handshake"]) || boolValue(query["reduce_rtt"])) {
            result.put("zero_rtt_handshake", true)
        }
        query["heartbeat"]?.nonEmpty()?.let {
            result.put("heartbeat", if (it.all(Char::isDigit)) "${it}s" else it)
        }
        return result
    }

    private fun parseSOCKS(line: String): JSONObject {
        val lower = line.lowercase()
        val (version, schemeLen) = when {
            lower.startsWith("socks4a://") -> "4a" to 10
            lower.startsWith("socks4://") -> "4" to 9
            lower.startsWith("socks5://") -> "5" to 9
            else -> "5" to 8
        }
        val rest = line.drop(schemeLen)
        val (beforeFragment, rawFragment) = splitFragment(rest)
        val fragmentTag = rawFragment?.let { decodePercent(it) }?.nonEmpty()
        val qIdx = beforeFragment.indexOf('?')
        val mainPart = if (qIdx >= 0) beforeFragment.substring(0, qIdx) else beforeFragment
        val query = parseQueryParams(if (qIdx >= 0) beforeFragment.substring(qIdx + 1) else null)

        var username = ""
        var password = ""
        val host: String
        val port: Int
        val atIdx = mainPart.lastIndexOf('@')
        if (atIdx >= 0) {
            val credsRaw = mainPart.substring(0, atIdx)
            val parsed = parseHostPort(mainPart.substring(atIdx + 1))
            host = parsed.first
            port = parsed.second
            val decoded = if (':' !in credsRaw) {
                decodeBase64String(credsRaw)?.takeIf { ':' in it } ?: (decodePercent(credsRaw) ?: credsRaw)
            } else {
                decodePercent(credsRaw) ?: credsRaw
            }
            val cIdx = decoded.indexOf(':')
            if (cIdx >= 0) {
                username = decoded.substring(0, cIdx)
                password = decoded.substring(cIdx + 1)
            } else {
                username = decoded
            }
        } else {
            val trimmedMain = mainPart.trim('/', ' ')
            val b64 = decodeBase64String(trimmedMain)
            val decAt = b64?.lastIndexOf('@') ?: -1
            if (b64 != null && decAt >= 0) {
                val creds = b64.substring(0, decAt)
                val parsed = parseHostPort(b64.substring(decAt + 1))
                host = parsed.first
                port = parsed.second
                val cIdx = creds.indexOf(':')
                if (cIdx >= 0) {
                    username = creds.substring(0, cIdx)
                    password = creds.substring(cIdx + 1)
                } else {
                    username = creds
                }
            } else {
                val parsed = parseHostPort(trimmedMain)
                host = parsed.first
                port = parsed.second
            }
        }
        require(host.isNotEmpty()) { "SOCKS URI missing server host." }
        val tag = fragmentTag ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        return JSONObject().apply {
            put("type", "socks")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("version", query["version"]?.nonEmpty() ?: version)
            if (username.isNotEmpty()) put("username", username)
            if (password.isNotEmpty()) put("password", password)
            if (boolValue(query["uot"]) || boolValue(query["udp_over_tcp"])) put("udp_over_tcp", true)
        }
    }

    private fun parseHTTP(line: String): JSONObject {
        val isTls = line.lowercase().startsWith("https://")
        val (beforeFragment, rawFragment) = splitFragment(line)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid HTTP proxy URI.")
        val port = if (uri.port > 0) uri.port else if (isTls) 443 else 80
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        val userInfo = uri.userInfo ?: ""
        val colonIdx = userInfo.indexOf(':')
        val username = if (colonIdx >= 0) userInfo.substring(0, colonIdx) else userInfo
        val password = if (colonIdx >= 0) userInfo.substring(colonIdx + 1) else ""

        return JSONObject().apply {
            put("type", "http")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            if (username.isNotEmpty()) put("username", username)
            if (password.isNotEmpty()) put("password", password)
            val p = uri.rawPath?.nonEmpty() ?: query["path"]?.nonEmpty()
            if (p != null && p != "/") put("path", p)
            if (isTls || boolValue(query["tls"])) {
                put("tls", buildTlsFromQuery(query, allowFallbackSniHost = false))
            }
        }
    }

    private fun parseSSH(line: String): JSONObject {
        val (beforeFragment, rawFragment) = splitFragment(line)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid SSH URI.")
        val port = if (uri.port > 0) uri.port else 22
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        val userInfo = uri.userInfo ?: ""
        val colonIdx = userInfo.indexOf(':')
        val user = if (colonIdx >= 0) userInfo.substring(0, colonIdx) else userInfo
        val password = if (colonIdx >= 0) userInfo.substring(colonIdx + 1) else ""

        return JSONObject().apply {
            put("type", "ssh")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            if (user.isNotEmpty()) put("user", user)
            if (password.isNotEmpty()) put("password", password)
            query["private_key"]?.nonEmpty()?.let { put("private_key", it) }
            query["private_key_passphrase"]?.nonEmpty()?.let { put("private_key_passphrase", it) }
            query["host_key"]?.nonEmpty()?.let { hk ->
                val list = hk.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (list.isNotEmpty()) put("host_key", JSONArray(list))
            }
            query["client_version"]?.nonEmpty()?.let { put("client_version", it) }
        }
    }

    private fun parseNaive(line: String): JSONObject {
        val isQuic = line.lowercase().startsWith("naive+quic://")
        val prefixLen = if (isQuic) 13 else 14
        val normalized = "https://" + line.drop(prefixLen)
        val (beforeFragment, rawFragment) = splitFragment(normalized)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid NaiveProxy URI.")
        val port = if (uri.port > 0) uri.port else 443
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"
        val userInfo = uri.userInfo ?: ""
        val colonIdx = userInfo.indexOf(':')
        val username = if (colonIdx >= 0) userInfo.substring(0, colonIdx) else userInfo
        val password = if (colonIdx >= 0) userInfo.substring(colonIdx + 1) else ""

        return JSONObject().apply {
            put("type", "naive")
            put("tag", tag)
            put("server", host)
            put("server_port", port)
            put("tls", buildTlsFromQuery(query, allowFallbackSniHost = false))
            if (username.isNotEmpty()) put("username", username)
            if (password.isNotEmpty()) put("password", password)
            if (isQuic) {
                put("quic", true)
                (query["quic_congestion_control"]?.nonEmpty() ?: query["congestion_control"]?.nonEmpty())?.let {
                    put("quic_congestion_control", it.lowercase())
                }
            }
            intValue(query["insecure_concurrency"] ?: query["insecure-concurrency"])?.takeIf { it > 0 }?.let {
                put("insecure_concurrency", it)
            }
            if (boolValue(query["uot"]) || boolValue(query["udp_over_tcp"])) put("udp_over_tcp", true)
            query["padding"]?.nonEmpty()?.let {
                put("extra_headers", JSONObject().put("Padding", it))
            }
        }
    }

    private fun parseWireGuardURI(line: String): JSONObject {
        val prefixLen = if (line.lowercase().startsWith("wireguard://")) 12 else 5
        val normalized = "wireguard://" + line.drop(prefixLen)
        val (beforeFragment, rawFragment) = splitFragment(normalized)
        val uri = safeUri(beforeFragment)
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Invalid WireGuard URI.")
        val port = if (uri.port > 0) uri.port else 51820
        require(port in 1..65535) { "Server port must be between 1 and 65535." }
        val query = parseQueryParams(uri.rawQuery)
        val privateKey = (uri.userInfo ?: "").trim()
        require(privateKey.isNotEmpty()) { "WireGuard URI missing private key." }
        val publicKey = query["publickey"]?.nonEmpty()
            ?: query["public_key"]?.nonEmpty()
            ?: query["peer_public_key"]?.nonEmpty()
            ?: throw IllegalArgumentException("WireGuard URI missing publickey.")
        val addresses = (query["address"] ?: query["ip"] ?: "")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        require(addresses.isNotEmpty()) { "WireGuard URI missing local interface address." }
        val tag = rawFragment?.let { decodePercent(it) }?.nonEmpty() ?: query["remarks"]?.nonEmpty() ?: "$host:$port"

        val peer = JSONObject().apply {
            put("address", host)
            put("port", port)
            put("public_key", publicKey)
            val allowed = (query["allowed_ips"] ?: query["allowedips"] ?: "0.0.0.0/0,::/0")
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            put("allowed_ips", JSONArray(allowed))
            (query["presharedkey"]?.nonEmpty() ?: query["pre_shared_key"]?.nonEmpty())?.let {
                put("pre_shared_key", it)
            }
            intValue(query["keepalive"] ?: query["persistent_keepalive_interval"])?.takeIf { it > 0 }?.let {
                put("persistent_keepalive_interval", it)
            }
            query["reserved"]?.nonEmpty()?.let { raw ->
                val bytes = raw.split(',').mapNotNull { it.trim().toIntOrNull() }
                if (bytes.size == 3) put("reserved", JSONArray(bytes))
            }
        }

        return JSONObject().apply {
            put("type", "wireguard")
            put("tag", tag)
            put("address", JSONArray(addresses))
            put("private_key", privateKey)
            put("peers", JSONArray().put(peer))
            intValue(query["mtu"])?.takeIf { it >= 576 }?.let { put("mtu", it) }
            intValue(query["listen_port"])?.takeIf { it in 1..65535 }?.let { put("listen_port", it) }
        }
    }

    private fun parseWireGuardConfig(raw: String): JSONObject {
        var section = ""
        val iface = LinkedHashMap<String, String>()
        val peers = ArrayList<LinkedHashMap<String, String>>()
        var currentPeer: LinkedHashMap<String, String>? = null
        var commentName: String? = null

        for (rawLine in raw.lineSequence()) {
            val line = sanitizeLine(rawLine)
            if (line.isEmpty()) continue
            if (line.startsWith("#") || line.startsWith(";")) {
                val note = line.drop(1).trim()
                if (commentName == null && note.isNotEmpty()) commentName = note
                continue
            }
            val lower = line.lowercase()
            if (lower == "[interface]") {
                currentPeer?.let { peers.add(it) }
                currentPeer = null
                section = "interface"
                continue
            } else if (lower == "[peer]") {
                currentPeer?.let { peers.add(it) }
                currentPeer = LinkedHashMap()
                section = "peer"
                continue
            }
            val eqIdx = line.indexOf('=')
            if (eqIdx < 0) continue
            val key = line.substring(0, eqIdx).trim().lowercase()
            val value = line.substring(eqIdx + 1).trim()
            if (section == "interface") {
                iface[key] = value
            } else if (section == "peer") {
                currentPeer?.put(key, value)
            }
        }
        currentPeer?.let { peers.add(it) }

        val privateKey = iface["privatekey"]?.nonEmpty()
            ?: throw IllegalArgumentException("Missing [Interface] PrivateKey.")
        val addresses = (iface["address"] ?: "")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        require(addresses.isNotEmpty()) { "Missing [Interface] Address." }
        require(peers.isNotEmpty()) { "Missing [Peer] section." }

        val peerArray = JSONArray()
        var firstHost = "wireguard"
        var firstPort = 51820
        peers.forEachIndexed { idx, p ->
            val pub = p["publickey"]?.nonEmpty()
                ?: throw IllegalArgumentException("[Peer] requires PublicKey.")
            val ep = p["endpoint"]?.nonEmpty()
                ?: throw IllegalArgumentException("[Peer] requires Endpoint.")
            val (host, port) = parseHostPort(ep)
            if (idx == 0) {
                firstHost = host
                firstPort = port
            }
            val allowed = (p["allowedips"] ?: "0.0.0.0/0,::/0")
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            peerArray.put(
                JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("public_key", pub)
                    put("allowed_ips", JSONArray(allowed))
                    p["presharedkey"]?.nonEmpty()?.let { put("pre_shared_key", it) }
                    intValue(p["persistentkeepalive"])?.takeIf { it > 0 }?.let {
                        put("persistent_keepalive_interval", it)
                    }
                    p["reserved"]?.nonEmpty()?.let { raw ->
                        val bytes = raw.split(',').mapNotNull { it.trim().toIntOrNull() }
                        if (bytes.size == 3) put("reserved", JSONArray(bytes))
                    }
                }
            )
        }

        return JSONObject().apply {
            put("type", "wireguard")
            put("tag", commentName?.nonEmpty() ?: "wg-$firstHost:$firstPort")
            put("address", JSONArray(addresses))
            put("private_key", privateKey)
            put("peers", peerArray)
            intValue(iface["mtu"])?.takeIf { it >= 576 }?.let { put("mtu", it) }
            intValue(iface["listenport"])?.takeIf { it in 1..65535 }?.let { put("listen_port", it) }
        }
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
        applyECHFromQuery(tls, query)
        return tls
    }

    private fun applyECHFromQuery(tls: JSONObject, query: Map<String, String>) {
        applyECH(
            tls,
            echValue = query["ech"],
            configValue = query["ech_config"] ?: query["ech-config"],
            queryServerName = query["ech_query_server_name"] ?: query["ech-query-server-name"] ?: query["ech_sni"],
        )
    }

    private fun applyECH(tls: JSONObject, echValue: Any?, configValue: Any?, queryServerName: Any?) {
        val echStr = (echValue as? String)?.trim().orEmpty()
        val echBool = boolValue(echValue)
        val configLines: List<String> = when (configValue) {
            is JSONArray -> (0 until configValue.length()).mapNotNull { configValue.optString(it).nonEmpty() }
            is String -> configValue.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            else -> if (echStr.isNotEmpty() && echStr.lowercase() !in setOf("1", "0", "true", "false", "yes", "no")) {
                echStr.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            } else emptyList()
        }
        val qsn = (queryServerName as? String)?.nonEmpty()
        if (!echBool && configLines.isEmpty() && qsn == null) return
        val ech = JSONObject().apply {
            put("enabled", true)
            if (configLines.isNotEmpty()) put("config", JSONArray(configLines))
            if (qsn != null) put("query_server_name", qsn)
        }
        tls.put("ech", ech)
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
