import Foundation

public enum SubnetConditionType: String, Codable, CaseIterable, Identifiable, Hashable {
    case ssid = "SSID"
    case bssid = "BSSID"
    case router = "ROUTER"
    case type = "TYPE"

    public var id: String {
        rawValue
    }

    public var displayName: String {
        switch self {
        case .ssid:
            return String(localized: "SSID")
        case .bssid:
            return String(localized: "BSSID")
        case .router:
            return String(localized: "Router IP")
        case .type:
            return String(localized: "Network Type")
        }
    }

    public var requiresLocationPermission: Bool {
        self == .ssid || self == .bssid
    }
}

public enum PhysicalNetworkType: String, Codable, CaseIterable, Identifiable, Hashable {
    case wifi = "WIFI"
    case cellular = "CELLULAR"
    case wired = "WIRED"
    case unknown = "UNKNOWN"

    public var id: String {
        rawValue
    }

    public static var selectableCases: [PhysicalNetworkType] {
        [.wifi, .cellular, .wired]
    }
}

public struct SubnetRuleItem: Codable, Identifiable, Equatable, Hashable {
    public var id: UUID
    public var type: SubnetConditionType
    public var pattern: String
    public var outboundTag: String

    public init(
        id: UUID = UUID(),
        type: SubnetConditionType,
        pattern: String,
        outboundTag: String
    ) {
        self.id = id
        self.type = type
        self.pattern = pattern
        self.outboundTag = outboundTag
    }
}

public struct SubnetGroupConfig: Codable, Identifiable, Equatable, Hashable {
    public var id: String {
        tag
    }

    public var tag: String
    public var rules: [SubnetRuleItem]
    public var defaultOutbound: String
    public var interruptExistConnections: Bool
    public var enabled: Bool

    public init(
        tag: String,
        rules: [SubnetRuleItem] = [],
        defaultOutbound: String = "",
        interruptExistConnections: Bool = true,
        enabled: Bool = true
    ) {
        self.tag = tag
        self.rules = rules
        self.defaultOutbound = defaultOutbound
        self.interruptExistConnections = interruptExistConnections
        self.enabled = enabled
    }

    /// Ordered, deduplicated, non-empty candidate outbounds that MUST be pre-installed
    /// into the native sing-box `selector` outbound before `startOrReloadService` runs.
    public var allCandidateOutbounds: [String] {
        var seen = Set<String>()
        var result: [String] = []
        for candidate in rules.map(\.outboundTag) + [defaultOutbound] {
            let trimmed = candidate.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                continue
            }
            if seen.insert(trimmed).inserted {
                result.append(trimmed)
            }
        }
        return result
    }
}

public struct NetworkEnvironmentSnapshot: Equatable, Hashable, Codable {
    public var type: PhysicalNetworkType
    public var ssid: String?
    public var bssid: String?
    public var router: String?
    public var interfaceName: String?
    public var timestamp: Date

    public init(
        type: PhysicalNetworkType = .unknown,
        ssid: String? = nil,
        bssid: String? = nil,
        router: String? = nil,
        interfaceName: String? = nil,
        timestamp: Date = Date()
    ) {
        self.type = type
        self.ssid = ssid
        self.bssid = bssid.map { SubnetMatcher.normalizeBSSID($0) }
        self.router = router
        self.interfaceName = interfaceName
        self.timestamp = timestamp
    }

    /// Stable key ignoring timestamp, useful for deduplicating identical environment updates.
    public var environmentKey: String {
        "\(type.rawValue)|\(ssid ?? "")|\(bssid ?? "")|\(router ?? "")|\(interfaceName ?? "")"
    }
}

public struct SubnetMatchResult: Equatable {
    public let selectedOutbound: String
    public let matchedRuleIndex: Int?
    public let matchedRule: SubnetRuleItem?

    public init(selectedOutbound: String, matchedRuleIndex: Int?, matchedRule: SubnetRuleItem?) {
        self.selectedOutbound = selectedOutbound
        self.matchedRuleIndex = matchedRuleIndex
        self.matchedRule = matchedRule
    }
}

public enum SubnetMatcher {
    /// Evaluates rules strictly top-to-bottom; the first matching rule wins.
    /// Falls back to `group.defaultOutbound` if no rule matches.
    public static func evaluate(
        group: SubnetGroupConfig,
        snapshot: NetworkEnvironmentSnapshot
    ) -> SubnetMatchResult {
        for (index, rule) in group.rules.enumerated() {
            let target = rule.outboundTag.trimmingCharacters(in: .whitespacesAndNewlines)
            if target.isEmpty {
                continue
            }
            if matches(rule: rule, snapshot: snapshot) {
                return SubnetMatchResult(
                    selectedOutbound: target,
                    matchedRuleIndex: index,
                    matchedRule: rule
                )
            }
        }
        return SubnetMatchResult(
            selectedOutbound: group.defaultOutbound.trimmingCharacters(in: .whitespacesAndNewlines),
            matchedRuleIndex: nil,
            matchedRule: nil
        )
    }

    public static func matches(
        rule: SubnetRuleItem,
        snapshot: NetworkEnvironmentSnapshot
    ) -> Bool {
        let pattern = rule.pattern.trimmingCharacters(in: .whitespacesAndNewlines)
        if pattern.isEmpty {
            return false
        }

        switch rule.type {
        case .ssid:
            guard let ssid = snapshot.ssid, !ssid.isEmpty else {
                return false
            }
            return wildcardMatch(pattern: pattern, value: ssid, caseInsensitive: false)

        case .bssid:
            guard let rawBSSID = snapshot.bssid, !rawBSSID.isEmpty else {
                return false
            }
            let normalizedValue = normalizeBSSID(rawBSSID)
            let normalizedPattern = normalizeBSSIDPattern(pattern)
            return wildcardMatch(pattern: normalizedPattern, value: normalizedValue, caseInsensitive: true)

        case .router:
            guard let router = snapshot.router, !router.isEmpty else {
                return false
            }
            let normalizedRouter = router.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let normalizedPattern = pattern.lowercased()
            return wildcardMatch(pattern: normalizedPattern, value: normalizedRouter, caseInsensitive: true)

        case .type:
            let expected = pattern.uppercased()
            if expected == "ETHERNET" || expected == "LAN" {
                return snapshot.type == .wired
            }
            if expected == "4G" || expected == "5G" || expected == "WWAN" {
                return snapshot.type == .cellular
            }
            return snapshot.type.rawValue == expected
        }
    }

    /// Normalizes a MAC address / BSSID by lowercasing, replacing `-` with `:`,
    /// and zero-padding each 1-character hex octet (e.g. `0:1a:2b:3:c:d` -> `00:1a:2b:03:0c:0d`).
    public static func normalizeBSSID(_ raw: String) -> String {
        let cleaned = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "-", with: ":")
            .lowercased()
        let parts = cleaned.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 6 else {
            return cleaned
        }
        return parts.map { part in
            if part.count == 1 {
                return "0\(part)"
            }
            return String(part)
        }.joined(separator: ":")
    }

    /// Normalizes a BSSID pattern while preserving `*` and `?` wildcards.
    public static func normalizeBSSIDPattern(_ raw: String) -> String {
        let cleaned = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "-", with: ":")
            .lowercased()
        let parts = cleaned.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 6 else {
            return cleaned
        }
        return parts.map { part in
            if part.contains("*") || part.contains("?") {
                return String(part)
            }
            if part.count == 1 {
                return "0\(part)"
            }
            return String(part)
        }.joined(separator: ":")
    }

    /// Iterative glob matcher supporting `*` (0+ chars) and `?` (single char).
    /// O(n*m) worst-case, zero regex compilation overhead, safe inside iOS 50MB extension.
    public static func wildcardMatch(
        pattern rawPattern: String,
        value rawValue: String,
        caseInsensitive: Bool
    ) -> Bool {
        let p = Array(caseInsensitive ? rawPattern.lowercased() : rawPattern)
        let v = Array(caseInsensitive ? rawValue.lowercased() : rawValue)
        var pIdx = 0
        var vIdx = 0
        var starIdx: Int?
        var matchIdx = 0

        while vIdx < v.count {
            if pIdx < p.count && (p[pIdx] == "?" || p[pIdx] == v[vIdx]) {
                pIdx += 1
                vIdx += 1
            } else if pIdx < p.count && p[pIdx] == "*" {
                starIdx = pIdx
                matchIdx = vIdx
                pIdx += 1
            } else if let sIdx = starIdx {
                pIdx = sIdx + 1
                matchIdx += 1
                vIdx = matchIdx
            } else {
                return false
            }
        }

        while pIdx < p.count && p[pIdx] == "*" {
            pIdx += 1
        }

        return pIdx == p.count
    }
}
