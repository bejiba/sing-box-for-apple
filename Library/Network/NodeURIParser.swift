import Foundation

/// Parses single or newline-separated proxy share URIs (`ss://`, `vmess://`, `vless://`,
/// `trojan://`, `hysteria://`, `hysteria2://`, `hy2://`, `anytls://`, `tuic://`, `socks://`,
/// `socks5://`, `socks4://`, `socks4a://`, `http://`, `https://`, `ssh://`, `naive+https://`,
/// `naive+quic://`, `wg://`, `wireguard://`) and WireGuard `.conf` blocks into standard
/// sing-box outbound/endpoint `[String: Any]` dictionaries.
public enum NodeURIParser {
    public static let endpointTypes: Set<String> = ["wireguard"]

    public struct ParseBatchResult {
        public let outbounds: [[String: Any]]
        public let errors: [String]

        public var endpoints: [[String: Any]] {
            outbounds.filter { NodeURIParser.endpointTypes.contains((($0["type"] as? String) ?? "").lowercased()) }
        }

        public init(outbounds: [[String: Any]] = [], errors: [String] = []) {
            self.outbounds = outbounds
            self.errors = errors
        }
    }

    public static func parseMultiple(_ input: String) -> ParseBatchResult {
        let lowerInput = input.lowercased()
        if lowerInput.contains("[interface]") && lowerInput.contains("[peer]") {
            do {
                let wg = try parseWireGuardConfig(input)
                return ParseBatchResult(outbounds: [wg], errors: [])
            } catch {
                return ParseBatchResult(outbounds: [], errors: ["WireGuard config: \(error.localizedDescription)"])
            }
        }

        let lines = input
            .components(separatedBy: .newlines)
            .map { sanitizeLine($0) }
            .filter { !$0.isEmpty }

        var outbounds: [[String: Any]] = []
        var errors: [String] = []

        for (index, line) in lines.enumerated() {
            do {
                let item = try parseSingle(line)
                outbounds.append(item)
            } catch {
                errors.append("Line \(index + 1): \(error.localizedDescription)")
            }
        }
        return ParseBatchResult(outbounds: outbounds, errors: errors)
    }

    public static func parseSingle(_ rawLine: String) throws -> [String: Any] {
        let line = sanitizeLine(rawLine)
        guard !line.isEmpty else {
            throw parserError("Empty URI.")
        }
        let lower = line.lowercased()
        if lower.hasPrefix("ss://") {
            return try parseShadowsocks(line)
        } else if lower.hasPrefix("vmess://") {
            return try parseVMess(line)
        } else if lower.hasPrefix("vless://") {
            return try parseVLESS(line)
        } else if lower.hasPrefix("trojan://") {
            return try parseTrojan(line)
        } else if lower.hasPrefix("hysteria://") || lower.hasPrefix("hy://") {
            return try parseHysteria(line)
        } else if lower.hasPrefix("hysteria2://") || lower.hasPrefix("hy2://") {
            return try parseHysteria2(line)
        } else if lower.hasPrefix("anytls://") {
            return try parseAnyTLS(line)
        } else if lower.hasPrefix("tuic://") {
            return try parseTUIC(line)
        } else if lower.hasPrefix("socks://") || lower.hasPrefix("socks5://") || lower.hasPrefix("socks4://") || lower.hasPrefix("socks4a://") {
            return try parseSOCKS(line)
        } else if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
            return try parseHTTP(line)
        } else if lower.hasPrefix("ssh://") {
            return try parseSSH(line)
        } else if lower.hasPrefix("naive+https://") || lower.hasPrefix("naive+quic://") {
            return try parseNaive(line)
        } else if lower.hasPrefix("wg://") || lower.hasPrefix("wireguard://") {
            return try parseWireGuardURI(line)
        } else {
            throw parserError("Unsupported URI scheme. Supported: ss, vmess, vless, trojan, hysteria, hysteria2, hy2, anytls, tuic, socks/socks4/socks4a/socks5, http/https, ssh, naive+https/naive+quic, wg/wireguard.")
        }
    }

    // MARK: - Shadowsocks (ss://)

    private static func parseShadowsocks(_ line: String) throws -> [String: Any] {
        let withoutScheme = String(line.dropFirst("ss://".count))
        let (beforeFragment, fragment) = splitFragment(withoutScheme)
        let fragmentTag = fragment.flatMap { decodedPercent($0) }?.nonEmpty

        let mainPart: String
        let queryString: String?
        if let qIdx = beforeFragment.firstIndex(of: "?") {
            mainPart = String(beforeFragment[..<qIdx])
            queryString = String(beforeFragment[beforeFragment.index(after: qIdx)...])
        } else {
            mainPart = beforeFragment
            queryString = nil
        }
        let query = parseQueryParams(queryString)

        let method: String
        let password: String
        let host: String
        let port: Int

        if let atIdx = mainPart.lastIndex(of: "@") {
            // SIP002: userinfo@host:port
            let userInfo = String(mainPart[..<atIdx])
            let hostPort = String(mainPart[mainPart.index(after: atIdx)...])
            (host, port) = try parseHostPort(hostPort)

            let decodedUserInfo: String
            if let decoded = decodeBase64String(userInfo), decoded.contains(":") {
                decodedUserInfo = decoded
            } else {
                decodedUserInfo = decodedPercent(userInfo) ?? userInfo
            }
            guard let colonIdx = decodedUserInfo.firstIndex(of: ":") else {
                throw parserError("Invalid Shadowsocks userinfo format.")
            }
            method = String(decodedUserInfo[..<colonIdx]).trimmingCharacters(in: .whitespacesAndNewlines)
            password = String(decodedUserInfo[decodedUserInfo.index(after: colonIdx)...])
        } else {
            // Legacy: ss://base64(method:password@host:port)
            let trimmedMain = mainPart.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
            guard let decoded = decodeBase64String(trimmedMain),
                  let atIdx = decoded.lastIndex(of: "@")
            else {
                throw parserError("Invalid legacy Shadowsocks URI.")
            }
            let creds = String(decoded[..<atIdx])
            let hostPort = String(decoded[decoded.index(after: atIdx)...])
            (host, port) = try parseHostPort(hostPort)
            guard let colonIdx = creds.firstIndex(of: ":") else {
                throw parserError("Invalid Shadowsocks credentials.")
            }
            method = String(creds[..<colonIdx]).trimmingCharacters(in: .whitespacesAndNewlines)
            password = String(creds[creds.index(after: colonIdx)...])
        }

        guard !host.isEmpty else {
            throw parserError("Shadowsocks URI missing server host.")
        }
        guard !method.isEmpty else {
            throw parserError("Shadowsocks URI missing encryption method.")
        }

        let tag = fragmentTag ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"
        var result: [String: Any] = [
            "type": "shadowsocks",
            "tag": tag,
            "server": host,
            "server_port": port,
            "method": method,
            "password": password,
        ]

        if let pluginRaw = query["plugin"], !pluginRaw.isEmpty {
            let parts = pluginRaw.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false)
            let pluginName = String(parts[0]).trimmingCharacters(in: .whitespacesAndNewlines)
            if !pluginName.isEmpty {
                result["plugin"] = pluginName == "simple-obfs" ? "obfs-local" : pluginName
                if parts.count > 1, !parts[1].isEmpty {
                    result["plugin_opts"] = String(parts[1])
                }
            }
        }
        return result
    }

    // MARK: - VMess (vmess:// base64 JSON, Shadowrocket base64, or V2Ray AEAD URI)

    private static func parseVMess(_ line: String) throws -> [String: Any] {
        let withoutScheme = String(line.dropFirst("vmess://".count))
        let (beforeFragment, rawFragment) = splitFragment(withoutScheme)
        let fragmentTag = rawFragment.flatMap { decodedPercent($0) }?.nonEmpty

        let mainPart: String
        let queryString: String?
        if let qIdx = beforeFragment.firstIndex(of: "?") {
            mainPart = String(beforeFragment[..<qIdx])
            queryString = String(beforeFragment[beforeFragment.index(after: qIdx)...])
        } else {
            mainPart = beforeFragment
            queryString = nil
        }
        let query = parseQueryParams(queryString)

        // Format 1: Standard Xray / V2Ray AEAD URI: vmess://uuid@host:port?params#tag
        if mainPart.contains("@") {
            return try parseVMessURI(beforeFragment: beforeFragment, fragmentTag: fragmentTag, query: query)
        }

        // Format 2 & 3: Base64 payload (either JSON object or Shadowrocket method:uuid@host:port)
        let base64Candidate = mainPart.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        guard let decoded = decodeBase64String(base64Candidate) else {
            throw parserError("Invalid VMess base64 payload.")
        }

        let trimmedDecoded = decoded.trimmingCharacters(in: .whitespacesAndNewlines)
        if let openBrace = trimmedDecoded.firstIndex(of: "{"),
           let closeBrace = trimmedDecoded.lastIndex(of: "}"),
           openBrace < closeBrace,
           let data = String(trimmedDecoded[openBrace ... closeBrace]).data(using: .utf8),
           let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        {
            return try parseVMessJSON(json, fragmentTag: fragmentTag, query: query)
        }

        if let atIdx = trimmedDecoded.lastIndex(of: "@") {
            let creds = String(trimmedDecoded[..<atIdx])
            let hostPort = String(trimmedDecoded[trimmedDecoded.index(after: atIdx)...])
            return try parseShadowrocketVMess(
                creds: creds,
                hostPort: hostPort,
                fragmentTag: fragmentTag,
                query: query
            )
        }

        throw parserError("Invalid VMess payload format.")
    }

    private static func parseVMessJSON(
        _ json: [String: Any],
        fragmentTag: String?,
        query: [String: String]
    ) throws -> [String: Any] {
        guard let host = (json["add"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !host.isEmpty,
              let uuid = (json["id"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !uuid.isEmpty
        else {
            throw parserError("VMess payload missing 'add' or 'id'.")
        }

        let port = intValue(json["port"]) ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let ps = (json["ps"] as? String)?.nonEmpty
        let tag = ps ?? fragmentTag ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"
        let security = ((json["scy"] as? String)?.nonEmpty ?? (json["security"] as? String)?.nonEmpty) ?? "auto"
        let alterID = max(0, intValue(json["aid"]) ?? 0)

        var result: [String: Any] = [
            "type": "vmess",
            "tag": tag,
            "server": host,
            "server_port": port,
            "uuid": uuid,
            "security": security,
            "alter_id": alterID,
        ]
        if let packetEncoding = (json["packetEncoding"] as? String)?.nonEmpty ?? (json["packet_encoding"] as? String)?.nonEmpty {
            result["packet_encoding"] = packetEncoding
        }

        let tlsString = (json["tls"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        let secString = (json["security"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        let tlsEnabled = boolValue(json["tls"]) || tlsString == "tls" || tlsString == "reality" || secString == "tls" || secString == "reality"
        if tlsEnabled {
            var tls: [String: Any] = ["enabled": true]
            let sni = (json["sni"] as? String)?.nonEmpty ?? (json["host"] as? String)?.nonEmpty
            if let sni {
                tls["server_name"] = sni
            }
            if let alpnArray = json["alpn"] as? [String] {
                let cleaned = alpnArray.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                if !cleaned.isEmpty { tls["alpn"] = cleaned }
            } else if let alpn = (json["alpn"] as? String)?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            }
            if let fp = (json["fp"] as? String)?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            if boolValue(json["allowInsecure"]) || boolValue(json["allow_insecure"]) || boolValue(json["skip-cert-verify"]) || boolValue(json["insecure"]) {
                tls["insecure"] = true
            }
            if tlsString == "reality" || secString == "reality" {
                var reality: [String: Any] = ["enabled": true]
                if let pbk = (json["pbk"] as? String)?.nonEmpty { reality["public_key"] = pbk }
                if let sid = (json["sid"] as? String)?.nonEmpty { reality["short_id"] = sid }
                tls["reality"] = reality
                if tls["utls"] == nil {
                    tls["utls"] = ["enabled": true, "fingerprint": "chrome"]
                }
            }
            applyECH(to: &tls, echValue: json["ech"], configValue: json["ech_config"] ?? json["echConfig"], queryServerName: json["ech_query_server_name"] ?? json["echQueryServerName"])
            result["tls"] = tls
        }

        let net = ((json["net"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let headerType = ((json["type"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let pathVal = (json["path"] as? String) ?? ""
        let hostVal = (json["host"] as? String) ?? ""
        let serviceName = (json["serviceName"] as? String)?.nonEmpty ?? (json["service_name"] as? String)?.nonEmpty ?? pathVal
        let resolvedNet = (net == "tcp" && headerType == "http") ? "http" : net
        if let transport = buildTransport(type: resolvedNet, host: hostVal, path: pathVal, serviceName: serviceName) {
            result["transport"] = transport
        }
        return result
    }

    private static func parseShadowrocketVMess(
        creds: String,
        hostPort: String,
        fragmentTag: String?,
        query: [String: String]
    ) throws -> [String: Any] {
        let (host, port) = try parseHostPort(hostPort)
        guard !host.isEmpty else {
            throw parserError("VMess URI missing server host.")
        }
        let method: String
        let uuid: String
        if let colonIdx = creds.firstIndex(of: ":") {
            method = String(creds[..<colonIdx]).nonEmpty ?? "auto"
            uuid = String(creds[creds.index(after: colonIdx)...]).trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            method = query["method"]?.nonEmpty ?? query["scy"]?.nonEmpty ?? "auto"
            uuid = creds.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard !uuid.isEmpty else {
            throw parserError("VMess URI missing UUID.")
        }

        let tag = fragmentTag ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"
        let alterID = max(0, intValue(query["alterId"] ?? query["aid"]) ?? 0)
        var result: [String: Any] = [
            "type": "vmess",
            "tag": tag,
            "server": host,
            "server_port": port,
            "uuid": uuid,
            "security": method,
            "alter_id": alterID,
        ]
        if let packetEncoding = query["packetEncoding"]?.nonEmpty ?? query["packet_encoding"]?.nonEmpty {
            result["packet_encoding"] = packetEncoding
        }

        let securityParam = (query["security"] ?? "").lowercased()
        let tlsEnabled = boolValue(query["tls"]) || securityParam == "tls" || securityParam == "reality"
        if tlsEnabled {
            var tls: [String: Any] = ["enabled": true]
            if let sni = query["peer"]?.nonEmpty ?? query["sni"]?.nonEmpty ?? query["host"]?.nonEmpty {
                tls["server_name"] = sni
            }
            if boolValue(query["allowInsecure"]) || boolValue(query["insecure"]) {
                tls["insecure"] = true
            }
            if let alpn = query["alpn"]?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            }
            if let fp = query["fp"]?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            applyECHFromQuery(&tls, query: query)
            result["tls"] = tls
        }

        let obfs = (query["obfs"] ?? query["type"] ?? "").lowercased()
        let obfsHost = extractObfsParamHost(query["obfsParam"]) ?? (query["host"] ?? "")
        let pathVal = query["path"] ?? ""
        let serviceName = query["serviceName"] ?? query["service_name"] ?? pathVal
        if let transport = buildTransport(type: obfs, host: obfsHost, path: pathVal, serviceName: serviceName) {
            result["transport"] = transport
        }
        return result
    }

    private static func parseVMessURI(
        beforeFragment: String,
        fragmentTag: String?,
        query fallbackQuery: [String: String]
    ) throws -> [String: Any] {
        guard let components = safeURLComponents(from: "vmess://" + beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid VMess URI.")
        }
        let rawCred = extractAuthorityCredential(components)
        let uuid: String
        let credMethod: String?
        if let colonIdx = rawCred.firstIndex(of: ":") {
            credMethod = String(rawCred[..<colonIdx]).nonEmpty
            uuid = String(rawCred[rawCred.index(after: colonIdx)...]).trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            credMethod = nil
            uuid = rawCred.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard !uuid.isEmpty else {
            throw parserError("VMess URI missing UUID.")
        }
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = mergeQuery(fallbackQuery, with: queryDict(components))
        let tag = fragmentTag ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"
        let security = credMethod ?? query["encryption"]?.nonEmpty ?? query["scy"]?.nonEmpty ?? "auto"
        let alterID = max(0, intValue(query["aid"] ?? query["alterId"]) ?? 0)

        var result: [String: Any] = [
            "type": "vmess",
            "tag": tag,
            "server": host,
            "server_port": port,
            "uuid": uuid,
            "security": security,
            "alter_id": alterID,
        ]
        if let packetEncoding = query["packetEncoding"]?.nonEmpty ?? query["packet_encoding"]?.nonEmpty {
            result["packet_encoding"] = packetEncoding
        }

        let secMode = (query["security"] ?? "").lowercased()
        let tlsEnabled = secMode == "tls" || secMode == "reality" || boolValue(query["tls"])
        if tlsEnabled {
            var tls: [String: Any] = ["enabled": true]
            if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
                tls["server_name"] = sni
            }
            if boolValue(query["allowInsecure"]) || boolValue(query["insecure"]) {
                tls["insecure"] = true
            }
            if let alpn = query["alpn"]?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            }
            if let fp = query["fp"]?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            if secMode == "reality" {
                var reality: [String: Any] = ["enabled": true]
                if let pbk = query["pbk"]?.nonEmpty { reality["public_key"] = pbk }
                if let sid = query["sid"]?.nonEmpty { reality["short_id"] = sid }
                tls["reality"] = reality
                if tls["utls"] == nil {
                    tls["utls"] = ["enabled": true, "fingerprint": "chrome"]
                }
            }
            applyECHFromQuery(&tls, query: query)
            result["tls"] = tls
        }

        let net = (query["type"] ?? query["obfs"] ?? "").lowercased()
        let headerType = (query["headerType"] ?? "").lowercased()
        let resolvedNet = (net == "tcp" && headerType == "http") ? "http" : net
        if let transport = buildTransport(
            type: resolvedNet,
            host: query["host"] ?? "",
            path: query["path"] ?? "",
            serviceName: query["serviceName"] ?? query["service_name"] ?? ""
        ) {
            result["transport"] = transport
        }
        return result
    }

    // MARK: - VLESS (vless://)

    private static func parseVLESS(_ line: String) throws -> [String: Any] {
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid VLESS URI.")
        }
        let uuid = extractAuthorityCredential(components).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !uuid.isEmpty else {
            throw parserError("VLESS URI missing UUID.")
        }
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var result: [String: Any] = [
            "type": "vless",
            "tag": tag,
            "server": host,
            "server_port": port,
            "uuid": uuid,
        ]

        if let flow = query["flow"]?.nonEmpty {
            result["flow"] = flow
        }
        if let packetEncoding = query["packetEncoding"]?.nonEmpty ?? query["packet_encoding"]?.nonEmpty {
            result["packet_encoding"] = packetEncoding
        }

        let security = (query["security"] ?? "").lowercased()
        if security == "tls" || security == "reality" || boolValue(query["tls"]) {
            var tls: [String: Any] = ["enabled": true]
            if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
                tls["server_name"] = sni
            }
            if boolValue(query["allowInsecure"]) || boolValue(query["insecure"]) {
                tls["insecure"] = true
            }
            if let alpn = query["alpn"]?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            }
            if let fp = query["fp"]?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            if security == "reality" {
                var reality: [String: Any] = ["enabled": true]
                if let pbk = query["pbk"]?.nonEmpty { reality["public_key"] = pbk }
                if let sid = query["sid"]?.nonEmpty { reality["short_id"] = sid }
                tls["reality"] = reality
                if tls["utls"] == nil {
                    tls["utls"] = ["enabled": true, "fingerprint": "chrome"]
                }
            }
            applyECHFromQuery(&tls, query: query)
            result["tls"] = tls
        }

        let net = (query["type"] ?? "").lowercased()
        let headerType = (query["headerType"] ?? "").lowercased()
        let resolvedNet = (net == "tcp" && headerType == "http") ? "http" : net
        if let transport = buildTransport(
            type: resolvedNet,
            host: query["host"] ?? "",
            path: query["path"] ?? "",
            serviceName: query["serviceName"] ?? query["service_name"] ?? ""
        ) {
            result["transport"] = transport
        }
        return result
    }

    // MARK: - Trojan (trojan://)

    private static func parseTrojan(_ line: String) throws -> [String: Any] {
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid Trojan URI.")
        }
        let password = extractAuthorityCredential(components)
        guard !password.isEmpty else {
            throw parserError("Trojan URI missing password.")
        }
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["allowInsecure"]) || boolValue(query["insecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        if let fp = query["fp"]?.nonEmpty {
            tls["utls"] = ["enabled": true, "fingerprint": fp]
        }
        if (query["security"] ?? "").lowercased() == "reality" {
            var reality: [String: Any] = ["enabled": true]
            if let pbk = query["pbk"]?.nonEmpty { reality["public_key"] = pbk }
            if let sid = query["sid"]?.nonEmpty { reality["short_id"] = sid }
            tls["reality"] = reality
            if tls["utls"] == nil {
                tls["utls"] = ["enabled": true, "fingerprint": "chrome"]
            }
        }

        applyECHFromQuery(&tls, query: query)

        var result: [String: Any] = [
            "type": "trojan",
            "tag": tag,
            "server": host,
            "server_port": port,
            "password": password,
            "tls": tls,
        ]

        let net = (query["type"] ?? "").lowercased()
        let headerType = (query["headerType"] ?? "").lowercased()
        let resolvedNet = (net == "tcp" && headerType == "http") ? "http" : net
        if let transport = buildTransport(
            type: resolvedNet,
            host: query["host"] ?? "",
            path: query["path"] ?? "",
            serviceName: query["serviceName"] ?? query["service_name"] ?? ""
        ) {
            result["transport"] = transport
        }
        return result
    }

    // MARK: - Hysteria2 (hysteria2:// / hy2://)

    private static func parseHysteria2(_ line: String) throws -> [String: Any] {
        let normalizedLine: String
        if line.lowercased().hasPrefix("hy2://") {
            normalizedLine = "hysteria2://" + line.dropFirst("hy2://".count)
        } else {
            normalizedLine = "hysteria2://" + line.dropFirst("hysteria2://".count)
        }
        let (beforeFragment, rawFragment) = splitFragment(normalizedLine)
        let (sanitizedURI, authorityPorts) = extractHysteria2AuthorityPortRange(beforeFragment)
        guard let components = safeURLComponents(from: sanitizedURI),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid Hysteria2 URI.")
        }
        let password = extractAuthorityCredential(components)
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let parsedServerPorts = parseHysteria2ServerPorts(
            queryMPort: query["mport"],
            queryServerPorts: query["server_ports"] ?? query["server-ports"],
            authorityPorts: authorityPorts
        )
        let tagFallbackPort = parsedServerPorts.first ?? "\(port)"
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(tagFallbackPort)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        applyECHFromQuery(&tls, query: query)

        var result: [String: Any] = [
            "type": "hysteria2",
            "tag": tag,
            "server": host,
            "password": password,
            "tls": tls,
        ]
        if !parsedServerPorts.isEmpty {
            result["server_ports"] = parsedServerPorts
            if let rawHop = query["hop_interval"]?.nonEmpty ?? query["hop-interval"]?.nonEmpty {
                result["hop_interval"] = normalizeDurationString(rawHop)
            }
        } else {
            result["server_port"] = port
        }

        if let obfsType = query["obfs"]?.nonEmpty, obfsType.lowercased() != "none" {
            var obfs: [String: Any] = ["type": obfsType]
            if let obfsPassword = query["obfs-password"]?.nonEmpty ?? query["obfs_password"]?.nonEmpty {
                obfs["password"] = obfsPassword
            }
            result["obfs"] = obfs
        }
        if let up = query["up"]?.nonEmpty ?? query["upmbps"]?.nonEmpty, let upInt = parseMbpsInt(up) {
            result["up_mbps"] = upInt
        }
        if let down = query["down"]?.nonEmpty ?? query["downmbps"]?.nonEmpty, let downInt = parseMbpsInt(down) {
            result["down_mbps"] = downInt
        }
        return result
    }

    // MARK: - Hysteria v1 (hysteria:// / hy://)

    private static func parseHysteria(_ line: String) throws -> [String: Any] {
        let lower = line.lowercased()
        let normalizedLine: String
        if lower.hasPrefix("hy://") {
            normalizedLine = "hysteria://" + line.dropFirst("hy://".count)
        } else {
            normalizedLine = "hysteria://" + line.dropFirst("hysteria://".count)
        }
        let (beforeFragment, rawFragment) = splitFragment(normalizedLine)
        let (sanitizedURI, authorityPorts) = extractHysteria2AuthorityPortRange(beforeFragment)
        guard let components = safeURLComponents(from: sanitizedURI),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid Hysteria URI.")
        }
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let parsedServerPorts = parseHysteria2ServerPorts(
            queryMPort: query["mport"] ?? query["ports"],
            queryServerPorts: query["server_ports"] ?? query["server-ports"],
            authorityPorts: authorityPorts
        )
        let tagFallbackPort = parsedServerPorts.first ?? "\(port)"
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(tagFallbackPort)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["peer"]?.nonEmpty ?? query["sni"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        applyECHFromQuery(&tls, query: query)

        var result: [String: Any] = [
            "type": "hysteria",
            "tag": tag,
            "server": host,
            "tls": tls,
        ]
        if !parsedServerPorts.isEmpty {
            result["server_ports"] = parsedServerPorts
            if let rawHop = query["hop_interval"]?.nonEmpty ?? query["hop-interval"]?.nonEmpty {
                result["hop_interval"] = normalizeDurationString(rawHop)
            }
        } else {
            result["server_port"] = port
        }
        if let auth = query["auth"]?.nonEmpty ?? query["auth_str"]?.nonEmpty ?? extractAuthorityCredential(components).nonEmpty {
            result["auth_str"] = auth
        }
        if let obfs = query["obfs"]?.nonEmpty ?? query["obfsParam"]?.nonEmpty {
            result["obfs"] = obfs
        }
        if let up = query["up"]?.nonEmpty ?? query["upmbps"]?.nonEmpty, let upInt = parseMbpsInt(up) {
            result["up_mbps"] = upInt
        }
        if let down = query["down"]?.nonEmpty ?? query["downmbps"]?.nonEmpty, let downInt = parseMbpsInt(down) {
            result["down_mbps"] = downInt
        }
        return result
    }

    // MARK: - AnyTLS (anytls://)

    private static func parseAnyTLS(_ line: String) throws -> [String: Any] {
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid AnyTLS URI.")
        }
        let password = extractAuthorityCredential(components)
        guard !password.isEmpty else {
            throw parserError("AnyTLS URI missing password.")
        }
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) || boolValue(query["allow_insecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        if let fp = query["fp"]?.nonEmpty {
            tls["utls"] = ["enabled": true, "fingerprint": fp]
        }
        applyECHFromQuery(&tls, query: query)

        var result: [String: Any] = [
            "type": "anytls",
            "tag": tag,
            "server": host,
            "server_port": port,
            "password": password,
            "tls": tls,
        ]
        if let v = query["idle_session_check_interval"]?.nonEmpty { result["idle_session_check_interval"] = normalizeDurationString(v) }
        if let v = query["idle_session_timeout"]?.nonEmpty { result["idle_session_timeout"] = normalizeDurationString(v) }
        if let v = intValue(query["min_idle_session"]), v >= 0 { result["min_idle_session"] = v }
        if let v = query["client_metadata"]?.nonEmpty { result["client_metadata"] = v }
        return result
    }

    // MARK: - TUIC (tuic://)

    private static func parseTUIC(_ line: String) throws -> [String: Any] {
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid TUIC URI.")
        }
        let uuid = (components.user ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !uuid.isEmpty else {
            throw parserError("TUIC URI missing UUID.")
        }
        let password = components.password ?? ""
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var tls: [String: Any] = ["enabled": true]
        if boolValue(query["disable_sni"]) {
            tls["disable_sni"] = true
        } else if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) || boolValue(query["allow_insecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        if let fp = query["fp"]?.nonEmpty {
            tls["utls"] = ["enabled": true, "fingerprint": fp]
        }
        applyECHFromQuery(&tls, query: query)

        var result: [String: Any] = [
            "type": "tuic",
            "tag": tag,
            "server": host,
            "server_port": port,
            "uuid": uuid,
            "password": password,
            "tls": tls,
        ]
        if let cc = query["congestion_control"]?.nonEmpty ?? query["congestion-control"]?.nonEmpty {
            result["congestion_control"] = cc.lowercased()
        }
        if let mode = query["udp_relay_mode"]?.nonEmpty ?? query["udp-relay-mode"]?.nonEmpty {
            result["udp_relay_mode"] = mode.lowercased()
        }
        if boolValue(query["udp_over_stream"]) || boolValue(query["udp-over-stream"]) {
            result["udp_over_stream"] = true
        }
        if boolValue(query["zero_rtt_handshake"]) || boolValue(query["reduce_rtt"]) {
            result["zero_rtt_handshake"] = true
        }
        if let hb = query["heartbeat"]?.nonEmpty {
            result["heartbeat"] = normalizeDurationString(hb)
        }
        return result
    }

    // MARK: - SOCKS (socks:// / socks5:// / socks4:// / socks4a://)

    private static func parseSOCKS(_ line: String) throws -> [String: Any] {
        let lower = line.lowercased()
        let version: String
        let schemeLen: Int
        if lower.hasPrefix("socks4a://") {
            version = "4a"; schemeLen = "socks4a://".count
        } else if lower.hasPrefix("socks4://") {
            version = "4"; schemeLen = "socks4://".count
        } else if lower.hasPrefix("socks5://") {
            version = "5"; schemeLen = "socks5://".count
        } else {
            version = "5"; schemeLen = "socks://".count
        }
        let rest = String(line.dropFirst(schemeLen))
        let (beforeFragment, rawFragment) = splitFragment(rest)
        let fragmentTag = rawFragment.flatMap { decodedPercent($0) }?.nonEmpty
        let mainPart: String
        let queryString: String?
        if let qIdx = beforeFragment.firstIndex(of: "?") {
            mainPart = String(beforeFragment[..<qIdx])
            queryString = String(beforeFragment[beforeFragment.index(after: qIdx)...])
        } else {
            mainPart = beforeFragment
            queryString = nil
        }
        let query = parseQueryParams(queryString)

        let host: String
        let port: Int
        var username = ""
        var password = ""
        if let atIdx = mainPart.lastIndex(of: "@") {
            let credsRaw = String(mainPart[..<atIdx])
            let hostPort = String(mainPart[mainPart.index(after: atIdx)...])
            (host, port) = try parseHostPort(hostPort)
            let decodedCreds: String
            if !credsRaw.contains(":"), let b64 = decodeBase64String(credsRaw), b64.contains(":") {
                decodedCreds = b64
            } else {
                decodedCreds = decodedPercent(credsRaw) ?? credsRaw
            }
            if let colonIdx = decodedCreds.firstIndex(of: ":") {
                username = String(decodedCreds[..<colonIdx])
                password = String(decodedCreds[decodedCreds.index(after: colonIdx)...])
            } else {
                username = decodedCreds
            }
        } else {
            let trimmedMain = mainPart.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
            if let decoded = decodeBase64String(trimmedMain), let atIdx = decoded.lastIndex(of: "@") {
                let creds = String(decoded[..<atIdx])
                let hostPort = String(decoded[decoded.index(after: atIdx)...])
                (host, port) = try parseHostPort(hostPort)
                if let colonIdx = creds.firstIndex(of: ":") {
                    username = String(creds[..<colonIdx])
                    password = String(creds[creds.index(after: colonIdx)...])
                } else {
                    username = creds
                }
            } else {
                (host, port) = try parseHostPort(trimmedMain)
            }
        }
        guard !host.isEmpty else {
            throw parserError("SOCKS URI missing server host.")
        }
        let tag = fragmentTag ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"
        var result: [String: Any] = [
            "type": "socks",
            "tag": tag,
            "server": host,
            "server_port": port,
            "version": query["version"]?.nonEmpty ?? version,
        ]
        if !username.isEmpty { result["username"] = username }
        if !password.isEmpty { result["password"] = password }
        if boolValue(query["uot"]) || boolValue(query["udp_over_tcp"]) {
            result["udp_over_tcp"] = true
        }
        return result
    }

    // MARK: - HTTP / HTTPS (http:// / https://)

    private static func parseHTTP(_ line: String) throws -> [String: Any] {
        let isTLS = line.lowercased().hasPrefix("https://")
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid HTTP proxy URI.")
        }
        let port = components.port ?? (isTLS ? 443 : 80)
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var result: [String: Any] = [
            "type": "http",
            "tag": tag,
            "server": host,
            "server_port": port,
        ]
        if let user = components.user?.nonEmpty { result["username"] = user }
        if let pass = components.password?.nonEmpty { result["password"] = pass }
        let pathVal = components.path.nonEmpty ?? query["path"]?.nonEmpty
        if let pathVal, pathVal != "/" {
            result["path"] = pathVal
        }
        if isTLS || boolValue(query["tls"]) {
            var tls: [String: Any] = ["enabled": true]
            if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
                tls["server_name"] = sni
            }
            if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) {
                tls["insecure"] = true
            }
            if let alpn = query["alpn"]?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            }
            if let fp = query["fp"]?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            applyECHFromQuery(&tls, query: query)
            result["tls"] = tls
        }
        return result
    }

    // MARK: - SSH (ssh://)

    private static func parseSSH(_ line: String) throws -> [String: Any] {
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid SSH URI.")
        }
        let port = components.port ?? 22
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var result: [String: Any] = [
            "type": "ssh",
            "tag": tag,
            "server": host,
            "server_port": port,
        ]
        if let user = components.user?.nonEmpty { result["user"] = user }
        if let pass = components.password?.nonEmpty { result["password"] = pass }
        if let pk = query["private_key"]?.nonEmpty { result["private_key"] = pk }
        if let pp = query["private_key_passphrase"]?.nonEmpty { result["private_key_passphrase"] = pp }
        if let hk = query["host_key"]?.nonEmpty {
            result["host_key"] = hk.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        if let cv = query["client_version"]?.nonEmpty { result["client_version"] = cv }
        return result
    }

    // MARK: - NaiveProxy (naive+https:// / naive+quic://)

    private static func parseNaive(_ line: String) throws -> [String: Any] {
        let lower = line.lowercased()
        let isQUIC = lower.hasPrefix("naive+quic://")
        let prefixLen = isQUIC ? "naive+quic://".count : "naive+https://".count
        let normalized = "https://" + line.dropFirst(prefixLen)
        let (beforeFragment, rawFragment) = splitFragment(normalized)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid NaiveProxy URI.")
        }
        let port = components.port ?? 443
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        applyECHFromQuery(&tls, query: query)

        var result: [String: Any] = [
            "type": "naive",
            "tag": tag,
            "server": host,
            "server_port": port,
            "tls": tls,
        ]
        if let user = components.user?.nonEmpty { result["username"] = user }
        if let pass = components.password?.nonEmpty { result["password"] = pass }
        if isQUIC {
            result["quic"] = true
            if let cc = query["quic_congestion_control"]?.nonEmpty ?? query["congestion_control"]?.nonEmpty {
                result["quic_congestion_control"] = cc.lowercased()
            }
        }
        if let ic = intValue(query["insecure_concurrency"] ?? query["insecure-concurrency"]), ic > 0 {
            result["insecure_concurrency"] = ic
        }
        if boolValue(query["uot"]) || boolValue(query["udp_over_tcp"]) {
            result["udp_over_tcp"] = true
        }
        if let padding = query["padding"]?.nonEmpty {
            result["extra_headers"] = ["Padding": padding]
        }
        return result
    }

    // MARK: - WireGuard Endpoint (wg:// / wireguard:// & .conf)

    private static func parseWireGuardURI(_ line: String) throws -> [String: Any] {
        let lower = line.lowercased()
        let prefixLen = lower.hasPrefix("wireguard://") ? "wireguard://".count : "wg://".count
        let normalized = "wireguard://" + line.dropFirst(prefixLen)
        let (beforeFragment, rawFragment) = splitFragment(normalized)
        guard let components = safeURLComponents(from: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid WireGuard URI.")
        }
        let port = components.port ?? 51820
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let query = queryDict(components)
        let privateKey = extractAuthorityCredential(components).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !privateKey.isEmpty else {
            throw parserError("WireGuard URI missing private key.")
        }
        let publicKey = query["publickey"]?.nonEmpty ?? query["public_key"]?.nonEmpty ?? query["peer_public_key"]?.nonEmpty
        guard let publicKey else {
            throw parserError("WireGuard URI missing publickey.")
        }
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? query["remarks"]?.nonEmpty ?? "\(host):\(port)"
        let addresses = (query["address"] ?? query["ip"] ?? "")
            .split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !addresses.isEmpty else {
            throw parserError("WireGuard URI missing local interface address.")
        }

        var peer: [String: Any] = [
            "address": host,
            "port": port,
            "public_key": publicKey,
            "allowed_ips": (query["allowed_ips"] ?? query["allowedips"] ?? "0.0.0.0/0,::/0")
                .split(separator: ",")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty },
        ]
        if let psk = query["presharedkey"]?.nonEmpty ?? query["pre_shared_key"]?.nonEmpty {
            peer["pre_shared_key"] = psk
        }
        if let ka = intValue(query["keepalive"] ?? query["persistent_keepalive_interval"]), ka > 0 {
            peer["persistent_keepalive_interval"] = ka
        }
        if let res = query["reserved"]?.nonEmpty {
            let bytes = res.split(separator: ",").compactMap { Int($0.trimmingCharacters(in: .whitespaces)) }
            if bytes.count == 3 {
                peer["reserved"] = bytes
            }
        }

        var endpoint: [String: Any] = [
            "type": "wireguard",
            "tag": tag,
            "address": addresses,
            "private_key": privateKey,
            "peers": [peer],
        ]
        if let mtu = intValue(query["mtu"]), mtu >= 576 {
            endpoint["mtu"] = mtu
        }
        if let listenPort = intValue(query["listen_port"]), (1 ... 65535).contains(listenPort) {
            endpoint["listen_port"] = listenPort
        }
        return endpoint
    }

    private static func parseWireGuardConfig(_ raw: String) throws -> [String: Any] {
        var section = ""
        var iface: [String: String] = [:]
        var peers: [[String: String]] = []
        var currentPeer: [String: String]?
        var commentName: String?

        for rawLine in raw.components(separatedBy: .newlines) {
            let line = sanitizeLine(rawLine)
            if line.isEmpty { continue }
            if line.hasPrefix("#") || line.hasPrefix(";") {
                let note = line.dropFirst().trimmingCharacters(in: .whitespacesAndNewlines)
                if commentName == nil, !note.isEmpty { commentName = note }
                continue
            }
            let lower = line.lowercased()
            if lower == "[interface]" {
                if let p = currentPeer { peers.append(p); currentPeer = nil }
                section = "interface"
                continue
            } else if lower == "[peer]" {
                if let p = currentPeer { peers.append(p) }
                currentPeer = [:]
                section = "peer"
                continue
            }
            guard let eqIdx = line.firstIndex(of: "=") else { continue }
            let key = String(line[..<eqIdx]).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let val = String(line[line.index(after: eqIdx)...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if section == "interface" {
                iface[key] = val
            } else if section == "peer" {
                currentPeer?[key] = val
            }
        }
        if let p = currentPeer { peers.append(p) }

        guard let privateKey = iface["privatekey"]?.nonEmpty else {
            throw parserError("Missing [Interface] PrivateKey.")
        }
        let addresses = (iface["address"] ?? "")
            .split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !addresses.isEmpty else {
            throw parserError("Missing [Interface] Address.")
        }
        guard !peers.isEmpty else {
            throw parserError("Missing [Peer] section.")
        }

        var peerObjects: [[String: Any]] = []
        var firstHost = "wireguard"
        var firstPort = 51820
        for peer in peers {
            guard let pub = peer["publickey"]?.nonEmpty,
                  let ep = peer["endpoint"]?.nonEmpty
            else {
                throw parserError("[Peer] requires PublicKey and Endpoint.")
            }
            let (host, port) = try parseHostPort(ep)
            if peerObjects.isEmpty {
                firstHost = host
                firstPort = port
            }
            let allowedIPs = (peer["allowedips"] ?? "0.0.0.0/0,::/0")
                .split(separator: ",")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            var peerObj: [String: Any] = [
                "address": host,
                "port": port,
                "public_key": pub,
                "allowed_ips": allowedIPs,
            ]
            if let psk = peer["presharedkey"]?.nonEmpty { peerObj["pre_shared_key"] = psk }
            if let ka = intValue(peer["persistentkeepalive"]), ka > 0 {
                peerObj["persistent_keepalive_interval"] = ka
            }
            if let res = peer["reserved"]?.nonEmpty {
                let bytes = res.split(separator: ",").compactMap { Int($0.trimmingCharacters(in: .whitespaces)) }
                if bytes.count == 3 { peerObj["reserved"] = bytes }
            }
            peerObjects.append(peerObj)
        }

        var endpoint: [String: Any] = [
            "type": "wireguard",
            "tag": commentName?.nonEmpty ?? "wg-\(firstHost):\(firstPort)",
            "address": addresses,
            "private_key": privateKey,
            "peers": peerObjects,
        ]
        if let mtu = intValue(iface["mtu"]), mtu >= 576 {
            endpoint["mtu"] = mtu
        }
        if let listenPort = intValue(iface["listenport"]), (1 ... 65535).contains(listenPort) {
            endpoint["listen_port"] = listenPort
        }
        return endpoint
    }

    private static func applyECHFromQuery(_ tls: inout [String: Any], query: [String: String]) {
        applyECH(
            to: &tls,
            echValue: query["ech"],
            configValue: query["ech_config"] ?? query["ech-config"],
            queryServerName: query["ech_query_server_name"] ?? query["ech-query-server-name"] ?? query["ech_sni"]
        )
    }

    private static func applyECH(to tls: inout [String: Any], echValue: Any?, configValue: Any?, queryServerName: Any?) {
        let echStr = (echValue as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let echBool = boolValue(echValue)
        var configLines: [String] = []
        if let arr = configValue as? [String] {
            configLines = arr.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        } else if let str = (configValue as? String)?.nonEmpty {
            configLines = str.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        } else if !echStr.isEmpty && !["1", "0", "true", "false", "yes", "no"].contains(echStr.lowercased()) {
            configLines = echStr.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        }
        let qsn = (queryServerName as? String)?.nonEmpty
        guard echBool || !configLines.isEmpty || qsn != nil else { return }
        var ech: [String: Any] = ["enabled": true]
        if !configLines.isEmpty { ech["config"] = configLines }
        if let qsn { ech["query_server_name"] = qsn }
        tls["ech"] = ech
    }

    private static func extractHysteria2AuthorityPortRange(_ uri: String) -> (String, String?) {
        guard let schemeRange = uri.range(of: "://") else {
            return (uri, nil)
        }
        let authorityStart = schemeRange.upperBound
        let rest = uri[authorityStart...]
        let authorityEnd = rest.firstIndex(where: { $0 == "/" || $0 == "?" }) ?? uri.endIndex
        let authority = String(uri[authorityStart ..< authorityEnd])
        let hostPortStart: String.Index
        if let atIdx = authority.lastIndex(of: "@") {
            hostPortStart = authority.index(after: atIdx)
        } else {
            hostPortStart = authority.startIndex
        }
        let hostPort = String(authority[hostPortStart...])
        let searchStart: String.Index
        if hostPort.hasPrefix("["), let closeIdx = hostPort.firstIndex(of: "]") {
            searchStart = hostPort.index(after: closeIdx)
        } else {
            searchStart = hostPort.startIndex
        }
        guard let colonIdx = hostPort[searchStart...].lastIndex(of: ":") else {
            return (uri, nil)
        }
        let portSpec = String(hostPort[hostPort.index(after: colonIdx)...])
        guard portSpec.contains("-") || portSpec.contains(",") else {
            return (uri, nil)
        }
        let hostOnly = String(hostPort[..<colonIdx])
        let rebuiltAuthority = String(authority[..<hostPortStart]) + hostOnly + ":443"
        let rebuiltURI = String(uri[..<authorityStart]) + rebuiltAuthority + String(uri[authorityEnd...])
        return (rebuiltURI, portSpec)
    }

    private static func parseHysteria2ServerPorts(
        queryMPort: String?,
        queryServerPorts: String?,
        authorityPorts: String?
    ) -> [String] {
        if let raw = queryServerPorts?.nonEmpty {
            return raw
                .components(separatedBy: CharacterSet(charactersIn: ",;\n"))
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "-", with: ":") }
                .filter { !$0.isEmpty }
        }
        guard let raw = queryMPort?.nonEmpty ?? authorityPorts?.nonEmpty else {
            return []
        }
        return raw
            .components(separatedBy: CharacterSet(charactersIn: ",;\n"))
            .map { token -> String in
                let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
                return trimmed.replacingOccurrences(of: "-", with: ":")
            }
            .filter { !$0.isEmpty }
    }

    // MARK: - Helpers

    private static func sanitizeLine(_ raw: String) -> String {
        let invisibleScalars: Set<Unicode.Scalar> = [
            "\u{200B}", "\u{200C}", "\u{200D}", "\u{FEFF}",
            "\u{200E}", "\u{200F}", "\u{202A}", "\u{202B}", "\u{202C}",
        ]
        var cleaned = String(raw.unicodeScalars.filter { !invisibleScalars.contains($0) })
        cleaned = cleaned.replacingOccurrences(of: "\u{00A0}", with: " ")
        return cleaned.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func safeURLComponents(from raw: String) -> URLComponents? {
        if let direct = URLComponents(string: raw) {
            return direct
        }
        let head: String
        let rawQuery: String?
        if let qIdx = raw.firstIndex(of: "?") {
            head = String(raw[..<qIdx])
            rawQuery = String(raw[raw.index(after: qIdx)...])
        } else {
            head = raw
            rawQuery = nil
        }
        let safeHead = head.replacingOccurrences(of: " ", with: "%20")
        var components = URLComponents(string: safeHead)
        if components == nil,
           let encodedHead = head.addingPercentEncoding(withAllowedCharacters: .urlFragmentAllowed)
        {
            components = URLComponents(string: encodedHead)
        }
        guard var resolved = components else {
            return nil
        }
        if let rawQuery, !rawQuery.isEmpty {
            let parsed = parseQueryParams(rawQuery)
            resolved.queryItems = parsed.map { URLQueryItem(name: $0.key, value: $0.value) }
        }
        return resolved
    }

    private static func extractAuthorityCredential(_ components: URLComponents) -> String {
        let user = components.user ?? ""
        if let password = components.password, !password.isEmpty {
            return user.isEmpty ? password : "\(user):\(password)"
        }
        return user
    }

    private static func extractObfsParamHost(_ rawParam: String?) -> String? {
        guard let trimmed = rawParam?.nonEmpty else { return nil }
        if trimmed.hasPrefix("{"),
           let data = trimmed.data(using: .utf8),
           let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        {
            return (json["Host"] as? String)?.nonEmpty ?? (json["host"] as? String)?.nonEmpty
        }
        return trimmed
    }

    private static func normalizeDurationString(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty && trimmed.allSatisfy(\.isNumber) {
            return "\(trimmed)s"
        }
        return trimmed
    }

    private static func mergeQuery(_ base: [String: String], with overlay: [String: String]) -> [String: String] {
        var merged = base
        for (k, v) in overlay {
            merged[k] = v
        }
        return merged
    }

    private static func buildTransport(type: String, host: String, path: String, serviceName: String) -> [String: Any]? {
        switch type {
        case "ws", "websocket":
            var t: [String: Any] = ["type": "ws"]
            if !path.isEmpty { t["path"] = path }
            if !host.isEmpty { t["headers"] = ["Host": host] }
            return t
        case "grpc":
            var t: [String: Any] = ["type": "grpc"]
            if !serviceName.isEmpty { t["service_name"] = serviceName }
            return t
        case "http", "h2":
            var t: [String: Any] = ["type": "http"]
            if !path.isEmpty { t["path"] = path }
            if !host.isEmpty {
                t["host"] = host.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            }
            return t
        case "httpupgrade":
            var t: [String: Any] = ["type": "httpupgrade"]
            if !path.isEmpty { t["path"] = path }
            if !host.isEmpty { t["host"] = host }
            return t
        case "quic":
            return ["type": "quic"]
        default:
            return nil
        }
    }

    private static func splitFragment(_ text: String) -> (String, String?) {
        guard let idx = text.firstIndex(of: "#") else {
            return (text, nil)
        }
        return (String(text[..<idx]), String(text[text.index(after: idx)...]))
    }

    private static func parseHostPort(_ hostPort: String) throws -> (String, Int) {
        let cleaned = hostPort.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        if cleaned.hasPrefix("[") {
            guard let closeIdx = cleaned.firstIndex(of: "]") else {
                throw parserError("Invalid IPv6 host format.")
            }
            let host = String(cleaned[cleaned.index(after: cleaned.startIndex) ..< closeIdx])
            let rest = cleaned[cleaned.index(after: closeIdx)...]
            if rest.hasPrefix(":"), let port = Int(rest.dropFirst()) {
                guard (1 ... 65535).contains(port) else {
                    throw parserError("Server port must be between 1 and 65535.")
                }
                return (host, port)
            }
            return (host, 443)
        }
        guard let colonIdx = cleaned.lastIndex(of: ":"),
              let port = Int(cleaned[cleaned.index(after: colonIdx)...])
        else {
            throw parserError("Missing or invalid server port.")
        }
        guard (1 ... 65535).contains(port) else {
            throw parserError("Server port must be between 1 and 65535.")
        }
        let host = String(cleaned[..<colonIdx])
        return (host, port)
    }

    private static func decodeBase64String(_ raw: String) -> String? {
        func decode(_ candidate: String) -> String? {
            var b64 = candidate
                .components(separatedBy: .whitespacesAndNewlines)
                .joined()
                .replacingOccurrences(of: "-", with: "+")
                .replacingOccurrences(of: "_", with: "/")
            let remainder = b64.count % 4
            if remainder > 0 {
                b64 += String(repeating: "=", count: 4 - remainder)
            }
            guard let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters) else {
                return nil
            }
            return String(data: data, encoding: .utf8)
        }

        if let direct = decode(raw) {
            return direct
        }
        if let unescaped = raw.removingPercentEncoding, unescaped != raw {
            return decode(unescaped)
        }
        return nil
    }

    private static func parseMbpsInt(_ raw: String) -> Int? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let range = trimmed.range(of: #"^\d+(?:\.\d+)?"#, options: .regularExpression),
              let value = Double(trimmed[range]),
              value > 0
        else {
            return nil
        }
        return max(1, Int(value.rounded()))
    }

    private static func decodedPercent(_ raw: String) -> String? {
        raw.removingPercentEncoding
    }

    private static func parseQueryParams(_ queryString: String?) -> [String: String] {
        guard let queryString, !queryString.isEmpty else { return [:] }
        var dict: [String: String] = [:]
        for pair in queryString.split(separator: "&") {
            let parts = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            guard let key = decodedPercent(String(parts[0])) else { continue }
            let val = parts.count > 1 ? (decodedPercent(String(parts[1])) ?? String(parts[1])) : ""
            dict[key] = val
        }
        return dict
    }

    private static func queryDict(_ components: URLComponents) -> [String: String] {
        var dict: [String: String] = [:]
        for item in components.queryItems ?? [] {
            dict[item.name] = item.value ?? ""
        }
        return dict
    }

    private static func intValue(_ any: Any?) -> Int? {
        if let n = any as? Int { return n }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String { return Int(s.trimmingCharacters(in: .whitespacesAndNewlines)) }
        return nil
    }

    private static func boolValue(_ any: Any?) -> Bool {
        if let b = any as? Bool { return b }
        if let i = any as? Int { return i != 0 }
        if let s = (any as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            return s == "1" || s == "true" || s == "yes"
        }
        return false
    }

    private static func parserError(_ message: String) -> NSError {
        NSError(domain: "NodeURIParser", code: 1, userInfo: [NSLocalizedDescriptionKey: message])
    }
}

private extension String {
    var nonEmpty: String? {
        let trimmed = trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}
