import CryptoKit
import Foundation
import Security

// MARK: - MitM

public struct MitMSettings: Codable, Equatable {
    public var enabled: Bool
    public var hostnames: [String]
    public var caCommonName: String
    public var caFingerprint: String
    public var caCreatedAt: Date?
    public var caCertPEM: String?
    public var caKeyPEM: String?

    public init(
        enabled: Bool = false,
        hostnames: [String] = [],
        caCommonName: String = "sing-box Local CA",
        caFingerprint: String = "",
        caCreatedAt: Date? = nil,
        caCertPEM: String? = nil,
        caKeyPEM: String? = nil
    ) {
        self.enabled = enabled
        self.hostnames = hostnames
        self.caCommonName = caCommonName
        self.caFingerprint = caFingerprint
        self.caCreatedAt = caCreatedAt
        self.caCertPEM = caCertPEM
        self.caKeyPEM = caKeyPEM
    }

    public var hasCertificate: Bool {
        !(caCertPEM ?? "").isEmpty
    }
}

// MARK: - Rewrite

public enum RewriteRuleType: String, Codable, CaseIterable, Identifiable {
    case redirect302 = "302"
    case redirect307 = "307"
    case header = "header"
    case reject = "reject"
    case script = "script"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .redirect302:
            return String(localized: "302 Redirect")
        case .redirect307:
            return String(localized: "307 Redirect")
        case .header:
            return String(localized: "Header")
        case .reject:
            return String(localized: "Reject")
        case .script:
            return String(localized: "Script")
        }
    }
}

public struct RewriteRuleItem: Codable, Identifiable, Equatable {
    public var id: UUID
    public var pattern: String
    public var type: RewriteRuleType
    public var target: String
    public var enabled: Bool
    public var note: String

    public init(
        id: UUID = UUID(),
        pattern: String = "",
        type: RewriteRuleType = .redirect302,
        target: String = "",
        enabled: Bool = true,
        note: String = ""
    ) {
        self.id = id
        self.pattern = pattern
        self.type = type
        self.target = target
        self.enabled = enabled
        self.note = note
    }
}

public struct RewriteHistoryItem: Codable, Identifiable, Equatable {
    public var id: UUID
    public var timestamp: Date
    public var url: String
    public var rulePattern: String
    public var action: String

    public init(
        id: UUID = UUID(),
        timestamp: Date = Date(),
        url: String,
        rulePattern: String,
        action: String
    ) {
        self.id = id
        self.timestamp = timestamp
        self.url = url
        self.rulePattern = rulePattern
        self.action = action
    }
}

// MARK: - Modules

public struct ModuleItem: Codable, Identifiable, Equatable {
    public var id: UUID
    public var name: String
    public var sourceURL: String
    public var description: String
    public var enabled: Bool
    public var updatedAt: Date

    public init(
        id: UUID = UUID(),
        name: String = "",
        sourceURL: String = "",
        description: String = "",
        enabled: Bool = true,
        updatedAt: Date = Date()
    ) {
        self.id = id
        self.name = name
        self.sourceURL = sourceURL
        self.description = description
        self.enabled = enabled
        self.updatedAt = updatedAt
    }
}

// MARK: - External Controller (Clash API)

public struct ExternalControllerConfig: Codable, Equatable {
    public var enabled: Bool
    public var address: String
    public var secret: String
    public var externalUI: String

    public init(
        enabled: Bool = false,
        address: String = "127.0.0.1:9090",
        secret: String = "",
        externalUI: String = ""
    ) {
        self.enabled = enabled
        self.address = address
        self.secret = secret
        self.externalUI = externalUI
    }
}

// MARK: - Visual Config Summary & Editable Items

public struct ProfileVisualSummary: Equatable {
    public var proxiesCount: Int
    public var groupsCount: Int
    public var rulesCount: Int
    public var ruleSetsCount: Int
    public var hostnamesCount: Int
    public var rewritesCount: Int
    public var modulesCount: Int

    public init(
        proxiesCount: Int = 0,
        groupsCount: Int = 0,
        rulesCount: Int = 0,
        ruleSetsCount: Int = 0,
        hostnamesCount: Int = 0,
        rewritesCount: Int = 0,
        modulesCount: Int = 0
    ) {
        self.proxiesCount = proxiesCount
        self.groupsCount = groupsCount
        self.rulesCount = rulesCount
        self.ruleSetsCount = ruleSetsCount
        self.hostnamesCount = hostnamesCount
        self.rewritesCount = rewritesCount
        self.modulesCount = modulesCount
    }
}

public struct VisualOutboundItem: Identifiable, Equatable {
    public var id: String { tag }
    public var tag: String
    public var type: String
    public var server: String
    public var serverPort: Int
    public var rawObject: [String: Any]

    public static func == (lhs: VisualOutboundItem, rhs: VisualOutboundItem) -> Bool {
        lhs.tag == rhs.tag && lhs.type == rhs.type && lhs.server == rhs.server && lhs.serverPort == rhs.serverPort
    }
}

public struct VisualGroupItem: Identifiable, Equatable {
    public var id: String { tag }
    public var tag: String
    public var type: String
    public var outbounds: [String]
    public var defaultOutbound: String
    public var url: String
    public var interval: String
    public var isSubnetGroup: Bool
}

public struct VisualRouteRuleItem: Identifiable, Equatable {
    public var id: Int { index }
    public var index: Int
    public var summaryTitle: String
    public var summarySubtitle: String
    public var outbound: String
    public var rawJSON: String
}

public struct VisualRuleSetItem: Identifiable, Equatable {
    public var id: String { tag }
    public var tag: String
    public var type: String
    public var format: String
    public var pathOrURL: String
    public var downloadDetour: String
    public var updateInterval: String
}

// MARK: - Profile Extension Metadata Store

private struct ProfileAdvancedBundle: Codable {
    var mitm: MitMSettings = MitMSettings()
    var rewriteRules: [RewriteRuleItem] = []
    var rewriteHistory: [RewriteHistoryItem] = []
    var modules: [ModuleItem] = []
}

private struct AdvancedRootFile: Codable {
    var profiles: [String: ProfileAdvancedBundle] = [:]
    var globalMitM: MitMSettings = MitMSettings()
}

public final class SurgeStyleStore {
    public static let shared = SurgeStyleStore()

    private let lock = NSLock()
    private let fileName = "advanced_features.json"
    private let encoder: JSONEncoder = {
        let enc = JSONEncoder()
        enc.outputFormatting = [.prettyPrinted, .sortedKeys]
        enc.dateEncodingStrategy = .iso8601
        return enc
    }()

    private let decoder: JSONDecoder = {
        let dec = JSONDecoder()
        dec.dateDecodingStrategy = .iso8601
        return dec
    }()

    private var fileURL: URL {
        FilePath.sharedDirectory.appendingPathComponent(fileName)
    }

    private init() {}

    // MARK: Persistence

    private func loadRootLocked() -> AdvancedRootFile {
        guard let data = try? Data(contentsOf: fileURL),
              let root = try? decoder.decode(AdvancedRootFile.self, from: data)
        else {
            return AdvancedRootFile()
        }
        return root
    }

    private func saveRootLocked(_ root: AdvancedRootFile) throws {
        try FileManager.default.createDirectory(at: FilePath.sharedDirectory, withIntermediateDirectories: true)
        let data = try encoder.encode(root)
        try data.write(to: fileURL, options: .atomic)
    }

    private func key(for profileID: Int64) -> String {
        String(profileID)
    }

    // MARK: MitM

    public func mitmSettings(for profileID: Int64) -> MitMSettings {
        lock.lock()
        defer { lock.unlock() }
        let root = loadRootLocked()
        var settings = root.profiles[key(for: profileID)]?.mitm ?? MitMSettings()
        if !settings.hasCertificate && root.globalMitM.hasCertificate {
            settings.caCommonName = root.globalMitM.caCommonName
            settings.caFingerprint = root.globalMitM.caFingerprint
            settings.caCreatedAt = root.globalMitM.caCreatedAt
            settings.caCertPEM = root.globalMitM.caCertPEM
            settings.caKeyPEM = root.globalMitM.caKeyPEM
        }
        return settings
    }

    public func saveMitMSettings(_ settings: MitMSettings, for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        bundle.mitm = settings
        root.profiles[k] = bundle
        root.globalMitM.caCommonName = settings.caCommonName
        root.globalMitM.caFingerprint = settings.caFingerprint
        root.globalMitM.caCreatedAt = settings.caCreatedAt
        root.globalMitM.caCertPEM = settings.caCertPEM
        root.globalMitM.caKeyPEM = settings.caKeyPEM
        try saveRootLocked(root)
    }

    public func saveHostnames(_ hostnames: [String], for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        bundle.mitm.hostnames = hostnames
        root.profiles[k] = bundle
        try saveRootLocked(root)
    }

    // MARK: Rewrite Rules

    public func rewriteRules(for profileID: Int64) -> [RewriteRuleItem] {
        lock.lock()
        defer { lock.unlock() }
        return loadRootLocked().profiles[key(for: profileID)]?.rewriteRules ?? []
    }

    public func saveRewriteRules(_ rules: [RewriteRuleItem], for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        bundle.rewriteRules = rules
        root.profiles[k] = bundle
        try saveRootLocked(root)
    }

    // MARK: Rewrite History

    public func rewriteHistory(for profileID: Int64) -> [RewriteHistoryItem] {
        lock.lock()
        defer { lock.unlock() }
        return loadRootLocked().profiles[key(for: profileID)]?.rewriteHistory ?? []
    }

    public func clearRewriteHistory(for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        bundle.rewriteHistory = []
        root.profiles[k] = bundle
        try saveRootLocked(root)
    }

    // MARK: Modules

    public func modules(for profileID: Int64) -> [ModuleItem] {
        lock.lock()
        defer { lock.unlock() }
        return loadRootLocked().profiles[key(for: profileID)]?.modules ?? []
    }

    public func saveModules(_ modules: [ModuleItem], for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        bundle.modules = modules
        root.profiles[k] = bundle
        try saveRootLocked(root)
    }

    public func deleteData(for profileID: Int64) {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        root.profiles.removeValue(forKey: key(for: profileID))
        try? saveRootLocked(root)
    }
}

// MARK: - Profile JSON Visual Config Helper

public enum ConfigJSONHelper {
    private static let groupTypes: Set<String> = ["selector", "urltest"]
    private static let builtinOutboundTypes: Set<String> = ["direct", "block", "dns"]

    public static func parseRoot(_ rawJSON: String) -> [String: Any]? {
        guard let data = rawJSON.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else {
            return nil
        }
        return obj
    }

    public static func serializeRoot(_ root: [String: Any]) throws -> String {
        let data = try JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])
        guard let text = String(data: data, encoding: .utf8) else {
            throw NSError(domain: "ConfigJSONHelper", code: 1, userInfo: [NSLocalizedDescriptionKey: "Failed to encode JSON as UTF-8."])
        }
        return text
    }

    public static func summary(rawJSON: String, profileID: Int64) -> ProfileVisualSummary {
        let root = parseRoot(rawJSON) ?? [:]
        let outbounds = (root["outbounds"] as? [[String: Any]]) ?? []
        let proxiesCount = outbounds.filter {
            let type = ($0["type"] as? String)?.lowercased() ?? ""
            return !groupTypes.contains(type) && !builtinOutboundTypes.contains(type)
        }.count
        let jsonGroupTags = Set(outbounds.compactMap { dict -> String? in
            let type = (dict["type"] as? String)?.lowercased() ?? ""
            guard groupTypes.contains(type) else { return nil }
            return dict["tag"] as? String
        })
        let subnetTags = SubnetPolicyStore.shared.enabledGroupTags(for: profileID)
        let groupsCount = jsonGroupTags.union(subnetTags).count

        let route = root["route"] as? [String: Any]
        let rulesCount = ((route?["rules"] as? [[String: Any]]) ?? []).count
        let ruleSetsCount = ((route?["rule_set"] as? [[String: Any]]) ?? []).count

        let mitm = SurgeStyleStore.shared.mitmSettings(for: profileID)
        let rewritesCount = SurgeStyleStore.shared.rewriteRules(for: profileID).count
        let modulesCount = SurgeStyleStore.shared.modules(for: profileID).count

        return ProfileVisualSummary(
            proxiesCount: proxiesCount,
            groupsCount: groupsCount,
            rulesCount: rulesCount,
            ruleSetsCount: ruleSetsCount,
            hostnamesCount: mitm.hostnames.count,
            rewritesCount: rewritesCount,
            modulesCount: modulesCount
        )
    }

    // MARK: Proxies

    public static func proxies(from rawJSON: String) -> [VisualOutboundItem] {
        guard let root = parseRoot(rawJSON),
              let outbounds = root["outbounds"] as? [[String: Any]]
        else { return [] }
        return outbounds.compactMap { dict in
            let type = (dict["type"] as? String) ?? ""
            let lower = type.lowercased()
            if groupTypes.contains(lower) || builtinOutboundTypes.contains(lower) {
                return nil
            }
            guard let tag = dict["tag"] as? String, !tag.isEmpty else {
                return nil
            }
            let server = (dict["server"] as? String) ?? ""
            let port = (dict["server_port"] as? Int) ?? 0
            return VisualOutboundItem(tag: tag, type: type, server: server, serverPort: port, rawObject: dict)
        }
    }

    public static func allOutboundTags(from rawJSON: String, profileID: Int64) -> [String] {
        var tags = SubnetConfigPreprocessor.availableOutboundTags(from: rawJSON)
        for group in SubnetPolicyStore.shared.groups(for: profileID) where !tags.contains(group.tag) {
            tags.append(group.tag)
        }
        return tags
    }

    public static func upsertOutboundJSON(_ outboundJSON: String, originalTag: String?, in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        guard let newObj = parseRoot(outboundJSON),
              let newTag = (newObj["tag"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !newTag.isEmpty
        else {
            throw NSError(domain: "ConfigJSONHelper", code: 3, userInfo: [NSLocalizedDescriptionKey: "Outbound JSON must be an object with a non-empty 'tag'."])
        }
        var outbounds = (root["outbounds"] as? [[String: Any]]) ?? []
        if let originalTag, let idx = outbounds.firstIndex(where: { ($0["tag"] as? String) == originalTag }) {
            outbounds[idx] = newObj
        } else if let idx = outbounds.firstIndex(where: { ($0["tag"] as? String) == newTag }) {
            outbounds[idx] = newObj
        } else {
            outbounds.append(newObj)
        }
        root["outbounds"] = outbounds
        return try serializeRoot(root)
    }

    public static func deleteOutbound(tag: String, in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        var outbounds = (root["outbounds"] as? [[String: Any]]) ?? []
        outbounds.removeAll { ($0["tag"] as? String) == tag }
        root["outbounds"] = outbounds
        return try serializeRoot(root)
    }

    // MARK: Groups

    public static func groups(from rawJSON: String, profileID: Int64) -> [VisualGroupItem] {
        let subnetGroups = SubnetPolicyStore.shared.groups(for: profileID)
        let subnetTags = Set(subnetGroups.map(\.tag))
        var result: [VisualGroupItem] = []

        if let root = parseRoot(rawJSON),
           let outbounds = root["outbounds"] as? [[String: Any]]
        {
            for dict in outbounds {
                let type = (dict["type"] as? String)?.lowercased() ?? ""
                guard groupTypes.contains(type), let tag = dict["tag"] as? String else { continue }
                if subnetTags.contains(tag) { continue }
                result.append(VisualGroupItem(
                    tag: tag,
                    type: type,
                    outbounds: (dict["outbounds"] as? [String]) ?? [],
                    defaultOutbound: (dict["default"] as? String) ?? "",
                    url: (dict["url"] as? String) ?? "",
                    interval: (dict["interval"] as? String) ?? "",
                    isSubnetGroup: false
                ))
            }
        }

        for sg in subnetGroups {
            result.append(VisualGroupItem(
                tag: sg.tag,
                type: "subnet",
                outbounds: sg.allCandidateOutbounds,
                defaultOutbound: sg.defaultOutbound,
                url: "",
                interval: "",
                isSubnetGroup: true
            ))
        }
        return result
    }

    public static func upsertPolicyGroup(_ group: VisualGroupItem, originalTag: String?, in rawJSON: String) throws -> String {
        var obj: [String: Any] = [
            "type": group.type,
            "tag": group.tag,
            "outbounds": group.outbounds,
        ]
        if group.type == "selector" && !group.defaultOutbound.isEmpty {
            obj["default"] = group.defaultOutbound
        }
        if group.type == "urltest" {
            if !group.url.isEmpty {
                obj["url"] = group.url
            }
            if !group.interval.isEmpty {
                obj["interval"] = group.interval
            }
        }
        let encoded = try serializeRoot(obj)
        return try upsertOutboundJSON(encoded, originalTag: originalTag, in: rawJSON)
    }

    // MARK: Route Rules

    public static func routeRules(from rawJSON: String) -> [VisualRouteRuleItem] {
        guard let root = parseRoot(rawJSON),
              let route = root["route"] as? [String: Any],
              let rules = route["rules"] as? [[String: Any]]
        else { return [] }
        return rules.enumerated().map { index, rule in
            let outbound = (rule["outbound"] as? String) ?? (rule["action"] as? String) ?? "-"
            let title = describeRuleTitle(rule)
            let subtitle = describeRuleSubtitle(rule)
            let raw = (try? serializeRoot(rule)) ?? "{}"
            return VisualRouteRuleItem(index: index, summaryTitle: title, summarySubtitle: subtitle, outbound: outbound, rawJSON: raw)
        }
    }

    private static func describeRuleTitle(_ rule: [String: Any]) -> String {
        if let ruleSet = rule["rule_set"] as? [String], !ruleSet.isEmpty {
            return "rule_set: \(ruleSet.joined(separator: ", "))"
        }
        if let ruleSet = rule["rule_set"] as? String, !ruleSet.isEmpty {
            return "rule_set: \(ruleSet)"
        }
        if let domainSuffix = rule["domain_suffix"] as? [String], !domainSuffix.isEmpty {
            return "domain_suffix: \(domainSuffix.prefix(2).joined(separator: ", "))"
        }
        if let domain = rule["domain"] as? [String], !domain.isEmpty {
            return "domain: \(domain.prefix(2).joined(separator: ", "))"
        }
        if let keyword = rule["domain_keyword"] as? [String], !keyword.isEmpty {
            return "domain_keyword: \(keyword.prefix(2).joined(separator: ", "))"
        }
        if let cidr = rule["ip_cidr"] as? [String], !cidr.isEmpty {
            return "ip_cidr: \(cidr.prefix(2).joined(separator: ", "))"
        }
        if let proto = rule["protocol"] as? String {
            return "protocol: \(proto)"
        }
        if let protos = rule["protocol"] as? [String], !protos.isEmpty {
            return "protocol: \(protos.joined(separator: ", "))"
        }
        if let mode = rule["clash_mode"] as? String {
            return "clash_mode: \(mode)"
        }
        if (rule["ip_is_private"] as? Bool) == true {
            return "ip_is_private"
        }
        let keys = rule.keys.filter { $0 != "outbound" && $0 != "action" }.sorted()
        return keys.isEmpty ? String(localized: "Match Rule") : keys.joined(separator: ", ")
    }

    private static func describeRuleSubtitle(_ rule: [String: Any]) -> String {
        var parts: [String] = []
        if let net = rule["network"] as? String {
            parts.append(net.uppercased())
        }
        if let inbound = rule["inbound"] as? [String], !inbound.isEmpty {
            parts.append("in: \(inbound.joined(separator: ","))")
        }
        if let ports = rule["port"] as? [Int], !ports.isEmpty {
            parts.append("port: \(ports.map(String.init).joined(separator: ","))")
        }
        return parts.joined(separator: " · ")
    }

    public static func saveRouteRulesJSON(_ ruleJSONList: [String], in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        var parsedRules: [[String: Any]] = []
        for text in ruleJSONList {
            guard let obj = parseRoot(text) else {
                throw NSError(domain: "ConfigJSONHelper", code: 4, userInfo: [NSLocalizedDescriptionKey: "One or more route rules contain invalid JSON."])
            }
            parsedRules.append(obj)
        }
        var route = (root["route"] as? [String: Any]) ?? [:]
        route["rules"] = parsedRules
        root["route"] = route
        return try serializeRoot(root)
    }

    // MARK: Rule Sets

    public static func ruleSets(from rawJSON: String) -> [VisualRuleSetItem] {
        guard let root = parseRoot(rawJSON),
              let route = root["route"] as? [String: Any],
              let list = route["rule_set"] as? [[String: Any]]
        else { return [] }
        return list.compactMap { dict in
            guard let tag = dict["tag"] as? String, !tag.isEmpty else { return nil }
            let type = (dict["type"] as? String) ?? "remote"
            let format = (dict["format"] as? String) ?? "binary"
            let pathOrURL = (dict["url"] as? String) ?? (dict["path"] as? String) ?? ""
            let detour = (dict["download_detour"] as? String) ?? ""
            let interval = (dict["update_interval"] as? String) ?? ""
            return VisualRuleSetItem(tag: tag, type: type, format: format, pathOrURL: pathOrURL, downloadDetour: detour, updateInterval: interval)
        }
    }

    public static func upsertRuleSet(_ item: VisualRuleSetItem, originalTag: String?, in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        var route = (root["route"] as? [String: Any]) ?? [:]
        var list = (route["rule_set"] as? [[String: Any]]) ?? []
        var obj: [String: Any] = [
            "tag": item.tag,
            "type": item.type,
            "format": item.format,
        ]
        if item.type == "local" {
            obj["path"] = item.pathOrURL
        } else {
            obj["url"] = item.pathOrURL
            if !item.downloadDetour.isEmpty {
                obj["download_detour"] = item.downloadDetour
            }
            if !item.updateInterval.isEmpty {
                obj["update_interval"] = item.updateInterval
            }
        }
        if let originalTag, let idx = list.firstIndex(where: { ($0["tag"] as? String) == originalTag }) {
            list[idx] = obj
        } else if let idx = list.firstIndex(where: { ($0["tag"] as? String) == item.tag }) {
            list[idx] = obj
        } else {
            list.append(obj)
        }
        route["rule_set"] = list
        root["route"] = route
        return try serializeRoot(root)
    }

    public static func deleteRuleSet(tag: String, in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        var route = (root["route"] as? [String: Any]) ?? [:]
        var list = (route["rule_set"] as? [[String: Any]]) ?? []
        list.removeAll { ($0["tag"] as? String) == tag }
        route["rule_set"] = list
        root["route"] = route
        return try serializeRoot(root)
    }

    // MARK: External Controller (experimental.clash_api)

    public static func externalController(from rawJSON: String) -> ExternalControllerConfig {
        guard let root = parseRoot(rawJSON),
              let exp = root["experimental"] as? [String: Any],
              let clashAPI = exp["clash_api"] as? [String: Any]
        else {
            return ExternalControllerConfig()
        }
        let addr = (clashAPI["external_controller"] as? String) ?? ""
        let secret = (clashAPI["secret"] as? String) ?? ""
        let ui = (clashAPI["external_ui"] as? String) ?? ""
        return ExternalControllerConfig(
            enabled: !addr.isEmpty,
            address: addr.isEmpty ? "127.0.0.1:9090" : addr,
            secret: secret,
            externalUI: ui
        )
    }

    public static func saveExternalController(_ config: ExternalControllerConfig, in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        var exp = (root["experimental"] as? [String: Any]) ?? [:]
        var clashAPI = (exp["clash_api"] as? [String: Any]) ?? [:]
        if config.enabled {
            let trimmed = config.address.trimmingCharacters(in: .whitespacesAndNewlines)
            clashAPI["external_controller"] = trimmed.isEmpty ? "127.0.0.1:9090" : trimmed
            let secret = config.secret.trimmingCharacters(in: .whitespacesAndNewlines)
            if secret.isEmpty {
                clashAPI.removeValue(forKey: "secret")
            } else {
                clashAPI["secret"] = secret
            }
            let ui = config.externalUI.trimmingCharacters(in: .whitespacesAndNewlines)
            if ui.isEmpty {
                clashAPI.removeValue(forKey: "external_ui")
            } else {
                clashAPI["external_ui"] = ui
            }
        } else {
            clashAPI.removeValue(forKey: "external_controller")
            clashAPI.removeValue(forKey: "secret")
        }
        if clashAPI.isEmpty {
            exp.removeValue(forKey: "clash_api")
        } else {
            exp["clash_api"] = clashAPI
        }
        if exp.isEmpty {
            root.removeValue(forKey: "experimental")
        } else {
            root["experimental"] = exp
        }
        return try serializeRoot(root)
    }
}

// MARK: - Self-Signed Local CA Generator (DER X.509 via Security.framework)

public enum MitMCACertificateGenerator {
    public struct GeneratedCA {
        public let certPEM: String
        public let keyPEM: String
        public let fingerprint: String
        public let createdAt: Date
    }

    public static func generate(commonName: String = "sing-box Local CA") throws -> GeneratedCA {
        let attributes: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
            kSecAttrKeySizeInBits as String: 2048,
        ]
        var error: Unmanaged<CFError>?
        guard let privateKey = SecKeyCreateRandomKey(attributes as CFDictionary, &error),
              let publicKey = SecKeyCopyPublicKey(privateKey),
              let pubDER = SecKeyCopyExternalRepresentation(publicKey, &error) as Data?,
              let privDER = SecKeyCopyExternalRepresentation(privateKey, &error) as Data?
        else {
            throw error?.takeRetainedValue() ?? NSError(domain: "MitMCA", code: 1, userInfo: [NSLocalizedDescriptionKey: "Failed to generate RSA key pair."])
        }

        let now = Date()
        let notAfter = Calendar.current.date(byAdding: .year, value: 10, to: now) ?? now.addingTimeInterval(315_360_000)

        var serialBytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, serialBytes.count, &serialBytes)
        serialBytes[0] &= 0x7F
        serialBytes[0] |= 0x01

        let spki = derSequence(derAlgorithmIDRSA() + derBitString(pubDER))
        let name = derSequence(derSet(derSequence(derOID([0x55, 0x04, 0x03]) + derUTF8String(commonName))))
        let validity = derSequence(derUTCTime(now) + derUTCTime(notAfter))
        let basicConstraints = derSequence(derOID([0x55, 0x1D, 0x13]) + derBoolean(true) + derOctetString(derSequence(derBoolean(true))))
        let keyUsage = derSequence(derOID([0x55, 0x1D, 0x0F]) + derBoolean(true) + derOctetString(derBitString(Data([0x06]), unusedBits: 1)))
        let extensions = derExplicitTag(0xA3, derSequence(basicConstraints + keyUsage))

        let tbsCert = derSequence(
            derExplicitTag(0xA0, derInteger(Data([0x02]))) + // v3
            derInteger(Data(serialBytes)) +
            derAlgorithmIDSHA256WithRSA() +
            name +
            validity +
            name +
            spki +
            extensions
        )

        guard let signature = SecKeyCreateSignature(privateKey, .rsaSignatureMessagePKCS1v15SHA256, tbsCert as CFData, &error) as Data? else {
            throw error?.takeRetainedValue() ?? NSError(domain: "MitMCA", code: 2, userInfo: [NSLocalizedDescriptionKey: "Failed to sign certificate."])
        }

        let certDER = derSequence(tbsCert + derAlgorithmIDSHA256WithRSA() + derBitString(signature))
        let certPEM = wrapPEM(certDER, label: "CERTIFICATE")
        let keyPEM = wrapPEM(privDER, label: "RSA PRIVATE KEY")
        let fingerprint = sha256Hex(certDER)

        return GeneratedCA(certPEM: certPEM, keyPEM: keyPEM, fingerprint: fingerprint, createdAt: now)
    }

    public static func exportCertificateFile(certPEM: String, name: String = "sing-box-ca") throws -> URL {
        let dir = FilePath.cacheDirectory.appendingPathComponent("share", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent("\(name).cer")
        try certPEM.write(to: url, atomically: true, encoding: .utf8)
        return url
    }

    private static func wrapPEM(_ data: Data, label: String) -> String {
        let b64 = data.base64EncodedString(options: [.lineLength64Characters, .endLineWithLineFeed])
        return "-----BEGIN \(label)-----\n\(b64)\n-----END \(label)-----\n"
    }

    private static func sha256Hex(_ data: Data) -> String {
        let digest = SHA256.hash(data: data)
        return digest.map { String(format: "%02X", $0) }.joined(separator: ":")
    }

    private static func derLength(_ count: Int) -> Data {
        if count < 0x80 {
            return Data([UInt8(count)])
        }
        var temp = count
        var lenBytes: [UInt8] = []
        while temp > 0 {
            lenBytes.insert(UInt8(temp & 0xFF), at: 0)
            temp >>= 8
        }
        return Data([0x80 | UInt8(lenBytes.count)] + lenBytes)
    }

    private static func derTLV(_ tag: UInt8, _ content: Data) -> Data {
        Data([tag]) + derLength(content.count) + content
    }

    private static func derSequence(_ content: Data) -> Data { derTLV(0x30, content) }
    private static func derSet(_ content: Data) -> Data { derTLV(0x31, content) }
    private static func derOctetString(_ content: Data) -> Data { derTLV(0x04, content) }
    private static func derOID(_ bytes: [UInt8]) -> Data { derTLV(0x06, Data(bytes)) }
    private static func derUTF8String(_ text: String) -> Data { derTLV(0x0C, Data(text.utf8)) }
    private static func derBoolean(_ value: Bool) -> Data { derTLV(0x01, Data([value ? 0xFF : 0x00])) }
    private static func derExplicitTag(_ tag: UInt8, _ content: Data) -> Data { derTLV(tag, content) }
    private static func derBitString(_ content: Data, unusedBits: UInt8 = 0) -> Data {
        derTLV(0x03, Data([unusedBits]) + content)
    }

    private static func derInteger(_ raw: Data) -> Data {
        var bytes = [UInt8](raw)
        while bytes.count > 1 && bytes.first == 0 && (bytes[1] & 0x80) == 0 {
            bytes.removeFirst()
        }
        if let first = bytes.first, (first & 0x80) != 0 {
            bytes.insert(0x00, at: 0)
        }
        return derTLV(0x02, Data(bytes))
    }

    private static func derUTCTime(_ date: Date) -> Data {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyMMddHHmmss'Z'"
        return derTLV(0x17, Data(formatter.string(from: date).utf8))
    }

    private static func derAlgorithmIDRSA() -> Data {
        derSequence(derOID([0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01]) + Data([0x05, 0x00]))
    }

    private static func derAlgorithmIDSHA256WithRSA() -> Data {
        derSequence(derOID([0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B]) + Data([0x05, 0x00]))
    }
}
