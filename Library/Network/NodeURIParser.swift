import Foundation

/// Parses single or newline-separated proxy share URIs (`ss://`, `vmess://`, `vless://`,
/// `trojan://`, `hysteria2://`, `hy2://`) into standard sing-box outbound `[String: Any]` dictionaries.
public enum NodeURIParser {
    public struct ParseBatchResult {
        public let outbounds: [[String: Any]]
        public let errors: [String]

        public init(outbounds: [[String: Any]] = [], errors: [String] = []) {
            self.outbounds = outbounds
            self.errors = errors
        }
    }

    public static func parseMultiple(_ input: String) -> ParseBatchResult {
        let lines = input
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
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
        let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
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
        } else if lower.hasPrefix("hysteria2://") || lower.hasPrefix("hy2://") {
            return try parseHysteria2(line)
        } else {
            throw parserError("Unsupported URI scheme. Supported: ss, vmess, vless, trojan, hysteria2, hy2.")
        }
    }

    // MARK: - Shadowsocks (ss://)

    private static func parseShadowsocks(_ line: String) throws -> [String: Any] {
        let withoutScheme = String(line.dropFirst("ss://".count))
        let (beforeFragment, fragment) = splitFragment(withoutScheme)
        let tag = fragment.flatMap { decodedPercent($0) }?.nonEmpty

        // Split query if any
        let mainPart: String
        let queryString: String?
        if let qIdx = beforeFragment.firstIndex(of: "?") {
            mainPart = String(beforeFragment[..<qIdx])
            queryString = String(beforeFragment[beforeFragment.index(after: qIdx)...])
        } else {
            mainPart = beforeFragment
            queryString = nil
        }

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
            method = String(decodedUserInfo[..<colonIdx])
            password = String(decodedUserInfo[decodedUserInfo.index(after: colonIdx)...])
        } else {
            // Legacy: ss://base64(method:password@host:port)
            guard let decoded = decodeBase64String(mainPart),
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
            method = String(creds[..<colonIdx])
            password = String(creds[creds.index(after: colonIdx)...])
        }

        var result: [String: Any] = [
            "type": "shadowsocks",
            "tag": tag ?? "\(host):\(port)",
            "server": host,
            "server_port": port,
            "method": method,
            "password": password,
        ]

        let query = parseQueryParams(queryString)
        if let pluginRaw = query["plugin"], !pluginRaw.isEmpty {
            let parts = pluginRaw.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false)
            let pluginName = String(parts[0])
            result["plugin"] = pluginName == "simple-obfs" ? "obfs-local" : pluginName
            if parts.count > 1, !parts[1].isEmpty {
                result["plugin_opts"] = String(parts[1])
            }
        }
        return result
    }

    // MARK: - VMess (vmess:// base64 JSON)

    private static func parseVMess(_ line: String) throws -> [String: Any] {
        let payload = String(line.dropFirst("vmess://".count))
        guard let decoded = decodeBase64String(payload),
              let data = decoded.data(using: .utf8),
              let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else {
            throw parserError("Invalid VMess base64 JSON payload.")
        }

        guard let host = (json["add"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !host.isEmpty,
              let uuid = (json["id"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !uuid.isEmpty
        else {
            throw parserError("VMess payload missing 'add' or 'id'.")
        }

        let port = intValue(json["port"]) ?? 443
        let ps = (json["ps"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let tag = (ps?.isEmpty == false) ? ps! : "\(host):\(port)"
        let security = ((json["scy"] as? String) ?? (json["security"] as? String) ?? "auto").nonEmpty ?? "auto"
        let alterID = intValue(json["aid"]) ?? 0

        var result: [String: Any] = [
            "type": "vmess",
            "tag": tag,
            "server": host,
            "server_port": port,
            "uuid": uuid,
            "security": security,
            "alter_id": alterID,
        ]

        let tlsFlag = (json["tls"] as? String)?.lowercased() ?? ""
        if tlsFlag == "tls" || tlsFlag == "1" || tlsFlag == "true" {
            var tls: [String: Any] = ["enabled": true]
            let sni = ((json["sni"] as? String)?.nonEmpty) ?? ((json["host"] as? String)?.nonEmpty)
            if let sni { tls["server_name"] = sni }
            if let alpn = (json["alpn"] as? String)?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            }
            if let fp = (json["fp"] as? String)?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            if boolValue(json["allowInsecure"]) || boolValue(json["skip-cert-verify"]) {
                tls["insecure"] = true
            }
            result["tls"] = tls
        }

        let net = ((json["net"] as? String) ?? "").lowercased()
        let pathVal = (json["path"] as? String) ?? ""
        let hostVal = (json["host"] as? String) ?? ""
        if let transport = buildTransport(type: net, host: hostVal, path: pathVal, serviceName: pathVal) {
            result["transport"] = transport
        }
        return result
    }

    // MARK: - VLESS (vless://)

    private static func parseVLESS(_ line: String) throws -> [String: Any] {
        let (beforeFragment, rawFragment) = splitFragment(line)
        guard let components = URLComponents(string: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid VLESS URI.")
        }
        let uuid = (components.user ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !uuid.isEmpty else {
            throw parserError("VLESS URI missing UUID.")
        }
        let port = components.port ?? 443
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? "\(host):\(port)"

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
        if security == "tls" || security == "reality" {
            var tls: [String: Any] = ["enabled": true]
            if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
                tls["server_name"] = sni
            }
            if boolValue(query["allowInsecure"]) || boolValue(query["insecure"]) {
                tls["insecure"] = true
            }
            if let alpn = query["alpn"]?.nonEmpty {
                tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            }
            if let fp = query["fp"]?.nonEmpty {
                tls["utls"] = ["enabled": true, "fingerprint": fp]
            }
            if security == "reality" {
                var reality: [String: Any] = ["enabled": true]
                if let pbk = query["pbk"]?.nonEmpty { reality["public_key"] = pbk }
                if let sid = query["sid"]?.nonEmpty { reality["short_id"] = sid }
                tls["reality"] = reality
            }
            result["tls"] = tls
        }

        let net = (query["type"] ?? "").lowercased()
        if let transport = buildTransport(
            type: net,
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
        guard let components = URLComponents(string: beforeFragment),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid Trojan URI.")
        }
        let password = decodedPercent(components.user ?? "") ?? (components.user ?? "")
        guard !password.isEmpty else {
            throw parserError("Trojan URI missing password.")
        }
        let port = components.port ?? 443
        let query = queryDict(components)
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? "\(host):\(port)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["allowInsecure"]) || boolValue(query["insecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
        }
        if let fp = query["fp"]?.nonEmpty {
            tls["utls"] = ["enabled": true, "fingerprint": fp]
        }

        var result: [String: Any] = [
            "type": "trojan",
            "tag": tag,
            "server": host,
            "server_port": port,
            "password": password,
            "tls": tls,
        ]

        let net = (query["type"] ?? "").lowercased()
        if let transport = buildTransport(
            type: net,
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
            normalizedLine = line
        }
        let (beforeFragment, rawFragment) = splitFragment(normalizedLine)
        let (sanitizedURI, authorityPorts) = extractHysteria2AuthorityPortRange(beforeFragment)
        guard let components = URLComponents(string: sanitizedURI),
              let host = components.host, !host.isEmpty
        else {
            throw parserError("Invalid Hysteria2 URI.")
        }
        let password = decodedPercent(components.user ?? "") ?? (components.user ?? "")
        let port = components.port ?? 443
        let query = queryDict(components)
        let parsedServerPorts = parseHysteria2ServerPorts(
            queryMPort: query["mport"],
            queryServerPorts: query["server_ports"] ?? query["server-ports"],
            authorityPorts: authorityPorts
        )
        let tagFallbackPort = parsedServerPorts.first ?? "\(port)"
        let tag = (rawFragment.flatMap { decodedPercent($0) }?.nonEmpty) ?? "\(host):\(tagFallbackPort)"

        var tls: [String: Any] = ["enabled": true]
        if let sni = query["sni"]?.nonEmpty ?? query["peer"]?.nonEmpty {
            tls["server_name"] = sni
        }
        if boolValue(query["insecure"]) || boolValue(query["allowInsecure"]) {
            tls["insecure"] = true
        }
        if let alpn = query["alpn"]?.nonEmpty {
            tls["alpn"] = alpn.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
        }

        var result: [String: Any] = [
            "type": "hysteria2",
            "tag": tag,
            "server": host,
            "password": password,
            "tls": tls,
        ]
        if !parsedServerPorts.isEmpty {
            result["server_ports"] = parsedServerPorts
            if let hopInterval = query["hop_interval"]?.nonEmpty ?? query["hop-interval"]?.nonEmpty {
                result["hop_interval"] = hopInterval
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
        if let up = query["up"]?.nonEmpty ?? query["upmbps"]?.nonEmpty, let upInt = Int(up.filter(\.isNumber)) {
            result["up_mbps"] = upInt
        }
        if let down = query["down"]?.nonEmpty ?? query["downmbps"]?.nonEmpty, let downInt = Int(down.filter(\.isNumber)) {
            result["down_mbps"] = downInt
        }
        return result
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
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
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
                return (host, port)
            }
            return (host, 443)
        }
        guard let colonIdx = cleaned.lastIndex(of: ":"),
              let port = Int(cleaned[cleaned.index(after: colonIdx)...])
        else {
            throw parserError("Missing or invalid server port.")
        }
        let host = String(cleaned[..<colonIdx])
        return (host, port)
    }

    private static func decodeBase64String(_ raw: String) -> String? {
        var b64 = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let remainder = b64.count % 4
        if remainder > 0 {
            b64 += String(repeating: "=", count: 4 - remainder)
        }
        guard let data = Data(base64Encoded: b64) else {
            return nil
        }
        return String(data: data, encoding: .utf8)
    }

    private static func decodedPercent(_ raw: String) -> String? {
        raw.replacingOccurrences(of: "+", with: " ").removingPercentEncoding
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
        if let s = (any as? String)?.lowercased() {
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
