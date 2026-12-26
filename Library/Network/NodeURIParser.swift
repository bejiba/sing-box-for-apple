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
