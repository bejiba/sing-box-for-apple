import Foundation

/// Bidirectional preprocessor enforcing Scheme A strict JSON compliance:
/// 1. `extractAndNormalize`: strips extended `"type": "subnet"` / `"x_subnet"` / `"rules"`
///    fields on import/save, persists extracted rules to `SubnetPolicyStore`, and emits
///    clean native `"type": "selector"` outbounds.
/// 2. `prepareConfigForKernel`: injects enabled `SubnetGroupConfig` entries from
///    `SubnetPolicyStore` into the outgoing JSON as pure `"type": "selector"` objects
///    containing ONLY the 5 legal sing-box selector fields:
///    `type`, `tag`, `outbounds`, `default`, `interrupt_exist_connections`.
public enum SubnetConfigPreprocessor {
    public static let reloadMessage = "reload_subnet"

    private static let allowedSelectorKeys: Set<String> = [
        "type",
        "tag",
        "outbounds",
        "default",
        "interrupt_exist_connections",
    ]

    public struct ExtractionResult {
        public let sanitizedJSON: String
        public let extractedGroups: [SubnetGroupConfig]
        public let warnings: [String]
    }

    public struct InjectionResult {
        public let kernelJSON: String
        public let injectedTags: [String]
        public let warnings: [String]
    }

    /// Extracts extended subnet definitions from imported/edited profile JSON, saves them
    /// into `SubnetPolicyStore` (unless `persist == false`), and returns sanitized JSON.
    public static func extractAndNormalize(
        rawJSON: String,
        profileID: Int64?,
        store: SubnetPolicyStore = .shared,
        persist: Bool = true
    ) -> ExtractionResult {
        guard let data = rawJSON.data(using: .utf8),
              var root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else {
            return ExtractionResult(sanitizedJSON: rawJSON, extractedGroups: [], warnings: [])
        }

        var extracted: [SubnetGroupConfig] = []
        var warnings: [String] = []
        var didMutate = normalizeLegacyDNS(root: &root, warnings: &warnings)

        var outbounds = (root["outbounds"] as? [[String: Any]]) ?? []

        for index in outbounds.indices {
            var outbound = outbounds[index]
            let rawType = (outbound["type"] as? String)?.lowercased() ?? ""
            let hasXSubnet = outbound["x_subnet"] != nil
            let hasSubnetRules = outbound["subnet_rules"] != nil

            guard rawType == "subnet" || hasXSubnet || hasSubnetRules else {
                continue
            }

            guard let tag = outbound["tag"] as? String, !tag.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                warnings.append("Skipped subnet outbound at index \(index): missing tag.")
                continue
            }

            let config = parseSubnetOutbound(outbound, tag: tag)
            extracted.append(config)

            var selector: [String: Any] = [
                "type": "selector",
                "tag": tag,
            ]

            let existingOutbounds = (outbound["outbounds"] as? [String]) ?? []
            var candidates = config.allCandidateOutbounds
            for existing in existingOutbounds {
                if !candidates.contains(existing) {
                    candidates.append(existing)
                }
            }
            if candidates.isEmpty {
                candidates = ["direct"]
                warnings.append("Subnet group '\(tag)' had no candidate outbounds; defaulted to ['direct'].")
            }
            selector["outbounds"] = candidates

            let defaultTag = config.defaultOutbound.isEmpty ? (candidates.first ?? "") : config.defaultOutbound
            if !defaultTag.isEmpty {
                selector["default"] = defaultTag
            }
            selector["interrupt_exist_connections"] = config.interruptExistConnections

            outbounds[index] = selector
            didMutate = true
        }

        if persist, let profileID, !extracted.isEmpty {
            var existing = store.groups(for: profileID)
            for item in extracted {
                if let idx = existing.firstIndex(where: { $0.tag == item.tag }) {
                    existing[idx] = item
                } else {
                    existing.append(item)
                }
            }
            try? store.saveGroups(existing, for: profileID)
        }

        guard didMutate else {
            return ExtractionResult(sanitizedJSON: rawJSON, extractedGroups: extracted, warnings: warnings)
        }

        if root["outbounds"] != nil || !outbounds.isEmpty {
            root["outbounds"] = outbounds
        }
        guard let output = serializeJSON(root) else {
            return ExtractionResult(sanitizedJSON: rawJSON, extractedGroups: extracted, warnings: warnings + ["Failed to re-serialize sanitized JSON."])
        }
        return ExtractionResult(sanitizedJSON: output, extractedGroups: extracted, warnings: warnings)
    }

    /// Prepares the exact JSON passed to `startOrReloadService`.
    /// Strips any stray non-standard subnet fields AND injects all enabled
    /// `SubnetGroupConfig` definitions from `SubnetPolicyStore` as strict native `selector`s.
    public static func prepareConfigForKernel(
        rawJSON: String,
        profileID: Int64,
        store: SubnetPolicyStore = .shared
    ) -> InjectionResult {
        // First strip any embedded non-standard subnet keys without overwriting user edits.
        let stripped = extractAndNormalize(rawJSON: rawJSON, profileID: nil, store: store, persist: false)
        var warnings = stripped.warnings

        guard let data = stripped.sanitizedJSON.data(using: .utf8),
              var root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else {
            return InjectionResult(kernelJSON: stripped.sanitizedJSON, injectedTags: [], warnings: warnings)
        }

        let enabledGroups = store.enabledGroups(for: profileID)
        var outbounds = (root["outbounds"] as? [[String: Any]]) ?? []

        let endpoints = (root["endpoints"] as? [[String: Any]]) ?? []

        // Collect all valid outbound and endpoint tags present in the configuration (including
        // the subnet selector tags themselves, since selector A may point to selector B).
        var validTags = Set(outbounds.compactMap { $0["tag"] as? String })
        for endpoint in endpoints {
            if let tag = endpoint["tag"] as? String, !tag.isEmpty {
                validTags.insert(tag)
            }
        }
        for group in enabledGroups {
            validTags.insert(group.tag)
        }

        var injectedTags: [String] = []
        var didMutate = stripped.sanitizedJSON != rawJSON

        for group in enabledGroups {
            let cleanTag = group.tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !cleanTag.isEmpty else {
                continue
            }

            // Keep only candidate tags that genuinely exist in the config (no self-reference).
            var filteredCandidates: [String] = []
            var missingTags: [String] = []
            for candidate in group.allCandidateOutbounds {
                if candidate == cleanTag {
                    missingTags.append("\(candidate) (self-reference)")
                    continue
                }
                if validTags.contains(candidate) {
                    filteredCandidates.append(candidate)
                } else {
                    missingTags.append(candidate)
                }
            }

            if !missingTags.isEmpty {
                warnings.append("Subnet '\(cleanTag)' ignored missing outbound(s): \(missingTags.joined(separator: ", "))")
            }

            if filteredCandidates.isEmpty {
                if let fallback = findSafeFallbackTag(outbounds: outbounds, excluding: cleanTag) {
                    filteredCandidates = [fallback]
                    warnings.append("Subnet '\(cleanTag)' had no valid candidates; fell back to '\(fallback)'.")
                } else {
                    warnings.append("Subnet '\(cleanTag)' skipped: no valid outbounds available in config.")
                    continue
                }
            }

            let resolvedDefault: String
            let preferredDefault = group.defaultOutbound.trimmingCharacters(in: .whitespacesAndNewlines)
            if filteredCandidates.contains(preferredDefault) {
                resolvedDefault = preferredDefault
            } else {
                resolvedDefault = filteredCandidates[0]
            }

            // Emit STRICT 5-key native sing-box selector object.
            let selectorObject: [String: Any] = [
                "type": "selector",
                "tag": cleanTag,
                "outbounds": filteredCandidates,
                "default": resolvedDefault,
                "interrupt_exist_connections": group.interruptExistConnections,
            ]

            // Defensive assertion ensuring no unknown keys can ever reach Libbox.
            assert(Set(selectorObject.keys).isSubset(of: allowedSelectorKeys))

            if let existingIndex = outbounds.firstIndex(where: { ($0["tag"] as? String) == cleanTag }) {
                outbounds[existingIndex] = selectorObject
            } else {
                outbounds.append(selectorObject)
            }

            injectedTags.append(cleanTag)
            didMutate = true
        }

        if let inbounds = root["inbounds"] as? [[String: Any]] {
            for inbound in inbounds {
                guard (inbound["type"] as? String)?.lowercased() == "tun" else {
                    continue
                }
                if let stack = inbound["stack"] as? String {
                    let normalizedStack = stack.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                    if normalizedStack == "gvisor" || normalizedStack == "mixed" {
                        warnings.append("TUN stack=\(normalizedStack) is unavailable without with_gvisor; sing-box falls back to the built-in go stack (stack option is deprecated in v1.15).")
                    }
                }
                #if os(iOS) || os(tvOS)
                    if let mtu = inbound["mtu"] as? Int, mtu > 4064 {
                        warnings.append("TUN mtu=\(mtu) exceeds Network Extension default 4064; this increases buffer pool memory and may reduce throughput.")
                    }
                #endif
            }
        }

        guard didMutate else {
            return InjectionResult(kernelJSON: stripped.sanitizedJSON, injectedTags: injectedTags, warnings: warnings)
        }

        root["outbounds"] = outbounds
        guard let output = serializeJSON(root) else {
            return InjectionResult(
                kernelJSON: stripped.sanitizedJSON,
                injectedTags: [],
                warnings: warnings + ["Failed to serialize kernel JSON."]
            )
        }
        return InjectionResult(kernelJSON: output, injectedTags: injectedTags, warnings: warnings)
    }

    /// Reads all valid outbound and endpoint tags from a profile JSON (for populating editor pickers).
    public static func availableOutboundTags(from rawJSON: String, excluding tagToExclude: String? = nil) -> [String] {
        guard let data = rawJSON.data(using: .utf8),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else {
            return []
        }
        let outbounds = (root["outbounds"] as? [[String: Any]]) ?? []
        let endpoints = (root["endpoints"] as? [[String: Any]]) ?? []
        var seen = Set<String>()
        var result: [String] = []
        for item in outbounds + endpoints {
            guard let tag = item["tag"] as? String, !tag.isEmpty else {
                continue
            }
            if tag == tagToExclude {
                continue
            }
            if seen.insert(tag).inserted {
                result.append(tag)
            }
        }
        return result
    }

    private static func parseSubnetOutbound(_ outbound: [String: Any], tag: String) -> SubnetGroupConfig {
        let meta = outbound["x_subnet"] as? [String: Any]
        let rawRules = (meta?["rules"] as? [[String: Any]])
            ?? (outbound["subnet_rules"] as? [[String: Any]])
            ?? (outbound["rules"] as? [[String: Any]])
            ?? []

        var rules: [SubnetRuleItem] = []
        for rawRule in rawRules {
            guard let typeString = (rawRule["type"] as? String)?.uppercased(),
                  let conditionType = SubnetConditionType(rawValue: typeString),
                  let pattern = rawRule["pattern"] as? String,
                  let target = (rawRule["outbound"] as? String) ?? (rawRule["outboundTag"] as? String)
            else {
                continue
            }
            rules.append(SubnetRuleItem(type: conditionType, pattern: pattern, outboundTag: target))
        }

        let defaultOutbound = (meta?["default"] as? String)
            ?? (outbound["default"] as? String)
            ?? rules.first?.outboundTag
            ?? ""

        let interrupt = (meta?["interrupt_exist_connections"] as? Bool)
            ?? (outbound["interrupt_exist_connections"] as? Bool)
            ?? true

        let enabled = (meta?["enabled"] as? Bool) ?? true

        return SubnetGroupConfig(
            tag: tag,
            rules: rules,
            defaultOutbound: defaultOutbound,
            interruptExistConnections: interrupt,
            enabled: enabled
        )
    }

    private static func findSafeFallbackTag(outbounds: [[String: Any]], excluding excludedTag: String) -> String? {
        if let direct = outbounds.first(where: { ($0["type"] as? String) == "direct" && ($0["tag"] as? String) != excludedTag }),
           let tag = direct["tag"] as? String, !tag.isEmpty {
            return tag
        }
        return outbounds.compactMap { $0["tag"] as? String }.first { !$0.isEmpty && $0 != excludedTag }
    }

    private static func normalizeLegacyDNS(root: inout [String: Any], warnings: inout [String]) -> Bool {
        guard var dns = root["dns"] as? [String: Any],
              let servers = dns["servers"] as? [[String: Any]]
        else {
            return false
        }

        var mutated = false
        var emptyDirectTags = Set<String>()
        if let outbounds = root["outbounds"] as? [[String: Any]] {
            for ob in outbounds {
                guard ((ob["type"] as? String) ?? "").lowercased() == "direct",
                      let tag = (ob["tag"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                      !tag.isEmpty
                else {
                    continue
                }
                if ob.keys.allSatisfy({ $0 == "type" || $0 == "tag" }) {
                    emptyDirectTags.insert(tag)
                }
            }
        }

        let legacyFakeIP = dns["fakeip"] as? [String: Any]
        var rcodeTags: [String: String] = [:]
        var migratedServers: [[String: Any]] = []
        var convertedCount = 0

        for var server in servers {
            var serverMutated = false
            let existingType = ((server["type"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let rawAddress = ((server["address"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)

            if let resolver = server["address_resolver"] as? String {
                let trimmed = resolver.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty, server["domain_resolver"] == nil {
                    server["domain_resolver"] = trimmed
                }
                server.removeValue(forKey: "address_resolver")
                serverMutated = true
            }
            if let strategy = server["address_strategy"] as? String {
                let trimmed = strategy.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty, server["domain_strategy"] == nil {
                    server["domain_strategy"] = trimmed
                }
                server.removeValue(forKey: "address_strategy")
                serverMutated = true
            }

            if !rawAddress.isEmpty, existingType.isEmpty {
                let lowerAddr = rawAddress.lowercased()
                if lowerAddr == "local" || lowerAddr == "system" {
                    server["type"] = "local"
                    server.removeValue(forKey: "address")
                    server.removeValue(forKey: "server")
                    server.removeValue(forKey: "server_port")
                    server.removeValue(forKey: "path")
                    serverMutated = true
                    convertedCount += 1
                } else if lowerAddr == "fakeip" {
                    server["type"] = "fakeip"
                    if let v4 = legacyFakeIP?["inet4_range"] as? String, !v4.isEmpty {
                        server["inet4_range"] = v4
                    }
                    if let v6 = legacyFakeIP?["inet6_range"] as? String, !v6.isEmpty {
                        server["inet6_range"] = v6
                    }
                    server.removeValue(forKey: "address")
                    server.removeValue(forKey: "strategy")
                    server.removeValue(forKey: "detour")
                    server.removeValue(forKey: "client_subnet")
                    server.removeValue(forKey: "domain_resolver")
                    server.removeValue(forKey: "domain_strategy")
                    serverMutated = true
                    convertedCount += 1
                } else if lowerAddr.hasPrefix("rcode://") {
                    let codeKey = String(lowerAddr.dropFirst("rcode://".count)).trimmingCharacters(in: .whitespacesAndNewlines)
                    let mapped: String
                    switch codeKey {
                    case "success": mapped = "NOERROR"
                    case "format_error": mapped = "FORMERR"
                    case "server_failure": mapped = "SERVFAIL"
                    case "name_error": mapped = "NXDOMAIN"
                    case "not_implemented": mapped = "NOTIMP"
                    case "refused": mapped = "REFUSED"
                    default: mapped = codeKey.uppercased()
                    }
                    if let tag = (server["tag"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !tag.isEmpty {
                        rcodeTags[tag] = mapped
                    }
                    mutated = true
                    convertedCount += 1
                    continue
                } else if lowerAddr.hasPrefix("dhcp://") {
                    server["type"] = "dhcp"
                    let iface = String(rawAddress.dropFirst("dhcp://".count)).trimmingCharacters(in: .whitespacesAndNewlines)
                    if !iface.isEmpty, iface.lowercased() != "auto" {
                        server["interface"] = iface
                    }
                    server.removeValue(forKey: "address")
                    serverMutated = true
                    convertedCount += 1
                } else if let parsed = parseLegacyDNSAddress(rawAddress) {
                    server["type"] = parsed.type
                    server["server"] = parsed.host
                    if let port = parsed.port, port > 0 {
                        server["server_port"] = port
                    }
                    if let path = parsed.path, !path.isEmpty, parsed.type == "https" || parsed.type == "h3" {
                        server["path"] = path
                    }
                    server.removeValue(forKey: "address")
                    serverMutated = true
                    convertedCount += 1
                }
            }

            let finalType = ((server["type"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if let detour = (server["detour"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
               !detour.isEmpty,
               emptyDirectTags.contains(detour)
            {
                server.removeValue(forKey: "detour")
                serverMutated = true
            }
            if finalType == "fakeip" {
                for key in ["detour", "strategy", "client_subnet"] where server[key] != nil {
                    server.removeValue(forKey: key)
                    serverMutated = true
                }
            }

            if serverMutated { mutated = true }
            migratedServers.append(server)
        }

        if !rcodeTags.isEmpty {
            if var rules = dns["rules"] as? [[String: Any]] {
                for idx in rules.indices {
                    let target = ((rules[idx]["server"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    if let rcode = rcodeTags[target], rules[idx]["action"] == nil {
                        rules[idx].removeValue(forKey: "server")
                        rules[idx]["action"] = "predefined"
                        rules[idx]["rcode"] = rcode
                        mutated = true
                    }
                }
                dns["rules"] = rules
            }
            if let finalServer = (dns["final"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
               rcodeTags[finalServer] != nil
            {
                dns.removeValue(forKey: "final")
                mutated = true
            }
        }

        if legacyFakeIP != nil, migratedServers.contains(where: { (($0["type"] as? String) ?? "").lowercased() == "fakeip" }) {
            dns.removeValue(forKey: "fakeip")
            mutated = true
        }

        if mutated {
            dns["servers"] = migratedServers
            root["dns"] = dns
            if convertedCount > 0 {
                warnings.append("Migrated \(convertedCount) legacy DNS server(s) to sing-box v1.15 format.")
            }
        }
        return mutated
    }

    private static func parseLegacyDNSAddress(_ raw: String) -> (type: String, host: String, port: Int?, path: String?)? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let withScheme = trimmed.contains("://") ? trimmed : "udp://\(trimmed)"
        guard let components = URLComponents(string: withScheme),
              let scheme = components.scheme?.lowercased(),
              ["udp", "tcp", "tls", "quic", "https", "h3"].contains(scheme),
              var host = components.host
        else {
            return nil
        }
        if host.hasPrefix("[") && host.hasSuffix("]") {
            host = String(host.dropFirst().dropLast())
        }
        host = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty else { return nil }
        let port = components.port.flatMap { $0 > 0 ? $0 : nil }
        let path = components.path.isEmpty || components.path == "/" ? nil : components.path
        return (scheme, host, port, path)
    }

    private static func serializeJSON(_ object: [String: Any]) -> String? {
        guard JSONSerialization.isValidJSONObject(object),
              let data = try? JSONSerialization.data(withJSONObject: object, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])
        else {
            return nil
        }
        return String(data: data, encoding: .utf8)
    }
}
