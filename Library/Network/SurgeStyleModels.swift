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

    public init(tag: String, type: String, server: String, serverPort: Int, rawObject: [String: Any]) {
        self.tag = tag
        self.type = type
        self.server = server
        self.serverPort = serverPort
        self.rawObject = rawObject
    }

    public static func == (lhs: VisualOutboundItem, rhs: VisualOutboundItem) -> Bool {
        lhs.tag == rhs.tag
            && lhs.type == rhs.type
            && lhs.server == rhs.server
            && lhs.serverPort == rhs.serverPort
            && canonicalData(lhs.rawObject) == canonicalData(rhs.rawObject)
    }

    private static func canonicalData(_ dict: [String: Any]) -> Data? {
        guard JSONSerialization.isValidJSONObject(dict) else { return nil }
        return try? JSONSerialization.data(withJSONObject: dict, options: [.sortedKeys])
    }
}

public struct GroupEditorMetadata: Codable, Equatable {
    public var icon: String
    public var includeRegex: String
    public var excludeRegex: String
    public var useAllProxies: Bool
    public var selectedGroupTags: [String]
    public var selectedProxyTags: [String]
    public var tolerance: Int

    public init(
        icon: String = "",
        includeRegex: String = "",
        excludeRegex: String = "",
        useAllProxies: Bool = false,
        selectedGroupTags: [String] = [],
        selectedProxyTags: [String] = [],
        tolerance: Int = 50
    ) {
        self.icon = icon
        self.includeRegex = includeRegex
        self.excludeRegex = excludeRegex
        self.useAllProxies = useAllProxies
        self.selectedGroupTags = selectedGroupTags
        self.selectedProxyTags = selectedProxyTags
        self.tolerance = tolerance
    }
}

public enum GroupOutboundFilterHelper {
    public static func validateRegex(_ pattern: String) throws {
        let trimmed = pattern.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        _ = try NSRegularExpression(pattern: trimmed)
    }

    public static func filter(
        tags: [String],
        includeRegex: String,
        excludeRegex: String
    ) throws -> [String] {
        let includePattern = includeRegex.trimmingCharacters(in: .whitespacesAndNewlines)
        let excludePattern = excludeRegex.trimmingCharacters(in: .whitespacesAndNewlines)

        let includeExpr = includePattern.isEmpty ? nil : try NSRegularExpression(pattern: includePattern)
        let excludeExpr = excludePattern.isEmpty ? nil : try NSRegularExpression(pattern: excludePattern)

        return tags.filter { tag in
            let range = NSRange(tag.startIndex ..< tag.endIndex, in: tag)
            if let includeExpr, includeExpr.firstMatch(in: tag, range: range) == nil {
                return false
            }
            if let excludeExpr, excludeExpr.firstMatch(in: tag, range: range) != nil {
                return false
            }
            return true
        }
    }

    public static func resolveOutbounds(
        metadata: GroupEditorMetadata,
        allProxyTags: [String],
        currentGroupTag: String
    ) throws -> [String] {
        let candidateProxies = metadata.useAllProxies ? allProxyTags : metadata.selectedProxyTags
        let filteredProxies = try filter(
            tags: candidateProxies,
            includeRegex: metadata.includeRegex,
            excludeRegex: metadata.excludeRegex
        )

        var seen = Set<String>()
        var result: [String] = []
        for tag in metadata.selectedGroupTags + filteredProxies {
            let trimmed = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, trimmed != currentGroupTag else { continue }
            if seen.insert(trimmed).inserted {
                result.append(trimmed)
            }
        }
        return result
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
    public var tolerance: Int
    public var interruptExistConnections: Bool
    public var isSubnetGroup: Bool
    public var rawObject: [String: Any]

    public init(
        tag: String,
        type: String,
        outbounds: [String],
        defaultOutbound: String = "",
        url: String = "",
        interval: String = "",
        tolerance: Int = 50,
        interruptExistConnections: Bool = false,
        isSubnetGroup: Bool = false,
        rawObject: [String: Any] = [:]
    ) {
        self.tag = tag
        self.type = type
        self.outbounds = outbounds
        self.defaultOutbound = defaultOutbound
        self.url = url
        self.interval = interval
        self.tolerance = tolerance
        self.interruptExistConnections = interruptExistConnections
        self.isSubnetGroup = isSubnetGroup
        self.rawObject = rawObject
    }

    public static func == (lhs: VisualGroupItem, rhs: VisualGroupItem) -> Bool {
        lhs.tag == rhs.tag &&
            lhs.type == rhs.type &&
            lhs.outbounds == rhs.outbounds &&
            lhs.defaultOutbound == rhs.defaultOutbound &&
            lhs.url == rhs.url &&
            lhs.interval == rhs.interval &&
            lhs.tolerance == rhs.tolerance &&
            lhs.interruptExistConnections == rhs.interruptExistConnections &&
            lhs.isSubnetGroup == rhs.isSubnetGroup
    }
}

public struct RouteRuleConditionDraft: Identifiable, Equatable {
    public var id: UUID
    public var key: String
    public var values: [String]
    public var boolValue: Bool

    public init(id: UUID = UUID(), key: String = "rule_set", values: [String] = [], boolValue: Bool = true) {
        self.id = id
        self.key = key
        self.values = values
        self.boolValue = boolValue
    }
}

public enum RouteRuleConditionCatalog {
    public static let supportedKeys: [String] = [
        "rule_set",
        "domain",
        "domain_suffix",
        "domain_keyword",
        "domain_regex",
        "ip_cidr",
        "source_ip_cidr",
        "port",
        "source_port",
        "process_name",
        "protocol",
        "network",
        "clash_mode",
        "ip_is_private",
        "source_ip_is_private",
        "rule_set_ip_cidr_match_source",
    ]

    public static let booleanKeys: Set<String> = [
        "ip_is_private",
        "source_ip_is_private",
        "rule_set_ip_cidr_match_source",
        "rule_set_ipcidr_match_source",
        "rule_set_ip_cidr_accept_empty",
    ]
    public static let integerArrayKeys: Set<String> = ["port", "source_port"]
    public static let integerScalarKeys: Set<String> = ["ip_version"]
    public static let scalarStringKeys: Set<String> = ["clash_mode", "network"]
}

public struct VisualRouteRuleItem: Identifiable, Equatable {
    public var id: Int { index }
    public var index: Int
    public var summaryTitle: String
    public var summarySubtitle: String
    public var badgeText: String
    public var outbound: String
    public var rawJSON: String
    public var rawObject: [String: Any]

    public init(
        index: Int,
        summaryTitle: String,
        summarySubtitle: String,
        badgeText: String,
        outbound: String,
        rawJSON: String,
        rawObject: [String: Any] = [:]
    ) {
        self.index = index
        self.summaryTitle = summaryTitle
        self.summarySubtitle = summarySubtitle
        self.badgeText = badgeText
        self.outbound = outbound
        self.rawJSON = rawJSON
        self.rawObject = rawObject
    }

    public static func == (lhs: VisualRouteRuleItem, rhs: VisualRouteRuleItem) -> Bool {
        lhs.index == rhs.index &&
            lhs.summaryTitle == rhs.summaryTitle &&
            lhs.summarySubtitle == rhs.summarySubtitle &&
            lhs.badgeText == rhs.badgeText &&
            lhs.outbound == rhs.outbound &&
            lhs.rawJSON == rhs.rawJSON
    }
}

public struct VisualRuleSetItem: Identifiable, Equatable {
    public var id: String { tag }
    public var tag: String
    public var type: String
    public var format: String
    public var pathOrURL: String
    public var downloadDetour: String
    public var updateInterval: String
    public var rawObject: [String: Any]

    public init(
        tag: String,
        type: String,
        format: String,
        pathOrURL: String,
        downloadDetour: String = "",
        updateInterval: String = "",
        rawObject: [String: Any] = [:]
    ) {
        self.tag = tag
        self.type = type
        self.format = format
        self.pathOrURL = pathOrURL
        self.downloadDetour = downloadDetour
        self.updateInterval = updateInterval
        self.rawObject = rawObject
    }

    public static func == (lhs: VisualRuleSetItem, rhs: VisualRuleSetItem) -> Bool {
        lhs.tag == rhs.tag &&
            lhs.type == rhs.type &&
            lhs.format == rhs.format &&
            lhs.pathOrURL == rhs.pathOrURL &&
            lhs.downloadDetour == rhs.downloadDetour &&
            lhs.updateInterval == rhs.updateInterval
    }
}

// MARK: - Profile Extension Metadata Store

private struct ProfileAdvancedBundle: Codable {
    var mitm: MitMSettings = MitMSettings()
    var rewriteRules: [RewriteRuleItem] = []
    var rewriteHistory: [RewriteHistoryItem] = []
    var modules: [ModuleItem] = []
    var groupMetadata: [String: GroupEditorMetadata] = [:]
}

private struct AdvancedRootFile: Codable {
    var profiles: [String: ProfileAdvancedBundle] = [:]
    var globalMitM: MitMSettings = MitMSettings()
}

private enum MitMKeychainStorage {
    private static let service = "com.zsheep.box.mitm"
    private static let account = "global-ca-key-pem"

    private static var baseQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    static func loadKeyPEM() -> String? {
        var query = baseQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data else {
            return nil
        }
        return String(data: data, encoding: .utf8)
    }

    static func saveKeyPEM(_ keyPEM: String) -> OSStatus {
        guard let data = keyPEM.data(using: .utf8) else {
            return errSecParam
        }
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let updateStatus = SecItemUpdate(baseQuery as CFDictionary, attributes as CFDictionary)
        if updateStatus == errSecSuccess {
            return errSecSuccess
        }
        if updateStatus == errSecItemNotFound {
            var addQuery = baseQuery
            for (k, v) in attributes {
                addQuery[k] = v
            }
            return SecItemAdd(addQuery as CFDictionary, nil)
        }
        return updateStatus
    }

    static func deleteKeyPEM() {
        SecItemDelete(baseQuery as CFDictionary)
    }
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

    private var cachedRoot: AdvancedRootFile?
    private var cachedExists = false
    private var cachedModDate: Date?
    private var cachedFileSize: Int64 = -1

    private var fileURL: URL {
        FilePath.sharedDirectory.appendingPathComponent(fileName)
    }

    private init() {}

    // MARK: Persistence

    private func currentFileMetadata() -> (exists: Bool, modDate: Date?, fileSize: Int64) {
        let path = fileURL.path
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: path) else {
            return (false, nil, -1)
        }
        let modDate = attrs[.modificationDate] as? Date
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? -1
        return (true, modDate, size)
    }

    private func loadRootLocked() -> AdvancedRootFile {
        let meta = currentFileMetadata()
        if let cachedRoot,
           cachedExists == meta.exists,
           cachedModDate == meta.modDate,
           cachedFileSize == meta.fileSize
        {
            return cachedRoot
        }
        if !meta.exists {
            let empty = AdvancedRootFile()
            cachedRoot = empty
            cachedExists = false
            cachedModDate = nil
            cachedFileSize = -1
            return empty
        }
        var loadedData: Data?
        var coordinatorError: NSError?
        let coordinator = NSFileCoordinator()
        coordinator.coordinate(readingItemAt: fileURL, options: [], error: &coordinatorError) { url in
            loadedData = try? Data(contentsOf: url)
        }
        guard let data = loadedData ?? (try? Data(contentsOf: fileURL)),
              let root = try? decoder.decode(AdvancedRootFile.self, from: data)
        else {
            let fallback = AdvancedRootFile()
            cachedRoot = fallback
            cachedExists = meta.exists
            cachedModDate = meta.modDate
            cachedFileSize = meta.fileSize
            return fallback
        }
        cachedRoot = root
        cachedExists = meta.exists
        cachedModDate = meta.modDate
        cachedFileSize = meta.fileSize
        return root
    }

    private func saveRootLocked(_ root: AdvancedRootFile) throws {
        try FileManager.default.createDirectory(at: FilePath.sharedDirectory, withIntermediateDirectories: true)
        var sanitized = root
        sanitized.globalMitM.caKeyPEM = nil
        for key in sanitized.profiles.keys {
            sanitized.profiles[key]?.mitm.caKeyPEM = nil
        }
        let data = try encoder.encode(sanitized)
        var coordinatorError: NSError?
        var writeError: Error?
        let coordinator = NSFileCoordinator()
        coordinator.coordinate(writingItemAt: fileURL, options: .forReplacing, error: &coordinatorError) { url in
            do {
                try data.write(to: url, options: .atomic)
                var mutableURL = url
                var values = URLResourceValues()
                values.isExcludedFromBackup = true
                try? mutableURL.setResourceValues(values)
            } catch {
                writeError = error
            }
        }
        if let writeError {
            cachedRoot = nil
            throw writeError
        }
        if let coordinatorError {
            cachedRoot = nil
            throw coordinatorError
        }
        let meta = currentFileMetadata()
        cachedRoot = sanitized
        cachedExists = meta.exists
        cachedModDate = meta.modDate
        cachedFileSize = meta.fileSize
    }

    private func key(for profileID: Int64) -> String {
        String(profileID)
    }

    // MARK: MitM

    public func mitmSettings(for profileID: Int64) -> MitMSettings {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        var settings = root.profiles[key(for: profileID)]?.mitm ?? MitMSettings()
        let legacyKey = settings.caKeyPEM ?? root.globalMitM.caKeyPEM
        if !settings.hasCertificate && root.globalMitM.hasCertificate {
            settings.caCommonName = root.globalMitM.caCommonName
            settings.caFingerprint = root.globalMitM.caFingerprint
            settings.caCreatedAt = root.globalMitM.caCreatedAt
            settings.caCertPEM = root.globalMitM.caCertPEM
        }
        if settings.hasCertificate {
            if let keychainKey = MitMKeychainStorage.loadKeyPEM(), !keychainKey.isEmpty {
                settings.caKeyPEM = keychainKey
            } else if let legacyKey, !legacyKey.isEmpty {
                if MitMKeychainStorage.saveKeyPEM(legacyKey) == errSecSuccess {
                    root.globalMitM.caKeyPEM = nil
                    for k in root.profiles.keys {
                        root.profiles[k]?.mitm.caKeyPEM = nil
                    }
                    try? saveRootLocked(root)
                }
                settings.caKeyPEM = legacyKey
            }
        } else {
            settings.caKeyPEM = nil
        }
        return settings
    }

    public func saveMitMSettings(_ settings: MitMSettings, for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        var storedSettings = settings

        if let keyPEM = settings.caKeyPEM, !keyPEM.isEmpty {
            let status = MitMKeychainStorage.saveKeyPEM(keyPEM)
            guard status == errSecSuccess else {
                throw NSError(
                    domain: "SurgeStyleStore",
                    code: Int(status),
                    userInfo: [NSLocalizedDescriptionKey: "Failed to save CA private key to Keychain (OSStatus \(status))."]
                )
            }
            storedSettings.caKeyPEM = nil
        } else if !settings.hasCertificate && settings.caFingerprint.isEmpty {
            MitMKeychainStorage.deleteKeyPEM()
            storedSettings.caKeyPEM = nil
        }

        bundle.mitm = storedSettings
        root.profiles[k] = bundle

        if storedSettings.hasCertificate || (settings.caFingerprint.isEmpty && settings.caCertPEM == nil && settings.caKeyPEM == nil) {
            root.globalMitM.caCommonName = storedSettings.caCommonName
            root.globalMitM.caFingerprint = storedSettings.caFingerprint
            root.globalMitM.caCreatedAt = storedSettings.caCreatedAt
            root.globalMitM.caCertPEM = storedSettings.caCertPEM
            root.globalMitM.caKeyPEM = nil
        }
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

    // MARK: Policy Group Editor Metadata (Client-Only)

    public func groupMetadata(for profileID: Int64) -> [String: GroupEditorMetadata] {
        lock.lock()
        defer { lock.unlock() }
        return loadRootLocked().profiles[key(for: profileID)]?.groupMetadata ?? [:]
    }

    public func metadata(forGroup tag: String, profileID: Int64) -> GroupEditorMetadata? {
        lock.lock()
        defer { lock.unlock() }
        return loadRootLocked().profiles[key(for: profileID)]?.groupMetadata[tag]
    }

    public func saveGroupMetadata(
        _ metadata: GroupEditorMetadata,
        forGroup tag: String,
        originalTag: String?,
        profileID: Int64
    ) throws {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        var bundle = root.profiles[k] ?? ProfileAdvancedBundle()
        if let originalTag, originalTag != tag {
            bundle.groupMetadata.removeValue(forKey: originalTag)
        }
        bundle.groupMetadata[tag] = metadata
        root.profiles[k] = bundle
        try saveRootLocked(root)
    }

    public func deleteGroupMetadata(forGroup tag: String, profileID: Int64) {
        lock.lock()
        defer { lock.unlock() }
        var root = loadRootLocked()
        let k = key(for: profileID)
        guard var bundle = root.profiles[k] else { return }
        bundle.groupMetadata.removeValue(forKey: tag)
        root.profiles[k] = bundle
        try? saveRootLocked(root)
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
        var options: JSONSerialization.WritingOptions = [.prettyPrinted, .sortedKeys]
        if #available(iOS 13.0, macOS 10.15, tvOS 13.0, *) {
            options.insert(.withoutEscapingSlashes)
        }
        let data = try JSONSerialization.data(withJSONObject: root, options: options)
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
        for group in SubnetPolicyStore.shared.enabledGroups(for: profileID) where !tags.contains(group.tag) {
            tags.append(group.tag)
        }
        return tags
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
                    tolerance: (dict["tolerance"] as? Int) ?? 50,
                    interruptExistConnections: (dict["interrupt_exist_connections"] as? Bool) ?? false,
                    isSubnetGroup: false,
                    rawObject: dict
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
                tolerance: 50,
                interruptExistConnections: sg.interruptExistConnections,
                isSubnetGroup: true,
                rawObject: [:]
            ))
        }
        return result
    }

    // MARK: Route Rules

    public static func routeRules(from rawJSON: String) -> [VisualRouteRuleItem] {
        guard let root = parseRoot(rawJSON),
              let route = root["route"] as? [String: Any],
              let rules = route["rules"] as? [[String: Any]]
        else { return [] }
        return rules.enumerated().map { index, rule in
            let outbound = (rule["outbound"] as? String) ?? (rule["action"] as? String) ?? "-"
            let conditions = extractRuleConditions(from: rule)
            let title = describeRuleTitle(rule, conditions: conditions)
            let badge = describeRuleBadge(rule, conditions: conditions)
            let subtitle = describeRuleSubtitle(rule)
            let raw = (try? serializeRoot(rule)) ?? "{}"
            return VisualRouteRuleItem(
                index: index,
                summaryTitle: title,
                summarySubtitle: subtitle,
                badgeText: badge,
                outbound: outbound,
                rawJSON: raw,
                rawObject: rule
            )
        }
    }

    public static func routeFinal(from rawJSON: String) -> String {
        guard let root = parseRoot(rawJSON),
              let route = root["route"] as? [String: Any],
              let finalTag = route["final"] as? String
        else { return "" }
        return finalTag
    }

    private static let ruleStructuralKeys: Set<String> = [
        "outbound",
        "action",
        "invert",
        "outboundTag",
        "type",
        "mode",
        "rules",
        "method",
        "no_drop",
        "timeout",
        "override_address",
        "override_port",
        "network_strategy",
        "fallback_delay",
        "udp_disable_domain_unmapping",
        "udp_connect",
        "udp_timeout",
        "tls_fragment",
        "tls_fragment_fallback_delay",
        "tls_record_fragment",
        "sniffer",
        "strategy",
        "disable_cache",
        "rewrite_ttl",
        "client_subnet",
        "server",
    ]

    public static func extractRuleConditions(from rule: [String: Any]) -> [RouteRuleConditionDraft] {
        var result: [RouteRuleConditionDraft] = []
        var orderedKeys: [String] = RouteRuleConditionCatalog.supportedKeys.filter { rule[$0] != nil }
        for k in rule.keys.sorted() where !ruleStructuralKeys.contains(k) && !orderedKeys.contains(k) {
            orderedKeys.append(k)
        }

        for key in orderedKeys {
            guard let rawVal = rule[key] else { continue }
            let isCFBool: Bool
            if let num = rawVal as? NSNumber {
                isCFBool = CFGetTypeID(num) == CFBooleanGetTypeID()
            } else {
                isCFBool = false
            }
            if RouteRuleConditionCatalog.booleanKeys.contains(key) || isCFBool {
                let b = (rawVal as? Bool) ?? false
                result.append(RouteRuleConditionDraft(key: key, values: b ? ["true"] : ["false"], boolValue: b))
            } else if let strList = rawVal as? [String] {
                result.append(RouteRuleConditionDraft(key: key, values: strList))
            } else if let intList = rawVal as? [Int] {
                result.append(RouteRuleConditionDraft(key: key, values: intList.map(String.init)))
            } else if let str = rawVal as? String {
                result.append(RouteRuleConditionDraft(key: key, values: str.isEmpty ? [] : [str]))
            } else if let num = rawVal as? NSNumber {
                result.append(RouteRuleConditionDraft(key: key, values: [num.stringValue]))
            }
        }
        return result
    }

    public static func buildRuleObject(
        base: [String: Any],
        conditions: [RouteRuleConditionDraft],
        outboundTag: String
    ) -> [String: Any] {
        var obj = base
        let managedKeys = Set(RouteRuleConditionCatalog.supportedKeys)
        for key in managedKeys {
            obj.removeValue(forKey: key)
        }
        // Also remove any previously extracted non-catalog condition keys so deleting them in UI actually removes them.
        for key in Array(obj.keys) where !ruleStructuralKeys.contains(key) {
            obj.removeValue(forKey: key)
        }

        for cond in conditions {
            let key = cond.key.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !key.isEmpty else { continue }
            if RouteRuleConditionCatalog.booleanKeys.contains(key) {
                obj[key] = cond.boolValue
            } else if RouteRuleConditionCatalog.integerScalarKeys.contains(key) {
                if let first = cond.values.first?.trimmingCharacters(in: .whitespacesAndNewlines),
                   let intVal = Int(first)
                {
                    obj[key] = intVal
                }
            } else if RouteRuleConditionCatalog.integerArrayKeys.contains(key) {
                let ints = cond.values.compactMap { Int($0.trimmingCharacters(in: .whitespacesAndNewlines)) }
                if !ints.isEmpty {
                    obj[key] = ints
                }
            } else if RouteRuleConditionCatalog.scalarStringKeys.contains(key) {
                if let first = cond.values.first, !first.isEmpty {
                    if cond.values.count == 1 {
                        obj[key] = first
                    } else if key == "clash_mode" {
                        obj[key] = first
                    } else {
                        obj[key] = cond.values
                    }
                }
            } else if !cond.values.isEmpty {
                obj[key] = cond.values
            }
        }

        let trimmedOutbound = outboundTag.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedOutbound.isEmpty {
            if obj["action"] == nil {
                obj.removeValue(forKey: "outbound")
            }
        } else if let existingAction = (obj["action"] as? String),
                  existingAction != "route",
                  trimmedOutbound == existingAction
        {
            // Keep non-route action rules (e.g. sniff, hijack-dns, reject) intact.
            obj.removeValue(forKey: "outbound")
        } else {
            obj.removeValue(forKey: "action")
            obj["outbound"] = trimmedOutbound
        }
        return obj
    }

    private static func describeRuleBadge(_ rule: [String: Any], conditions: [RouteRuleConditionDraft]) -> String {
        if let first = conditions.first {
            return first.key.uppercased()
        }
        let keys = rule.keys.filter { $0 != "outbound" && $0 != "action" }.sorted()
        return keys.first?.uppercased() ?? "RULE"
    }

    private static func describeRuleTitle(_ rule: [String: Any], conditions: [RouteRuleConditionDraft]) -> String {
        if let first = conditions.first {
            if RouteRuleConditionCatalog.booleanKeys.contains(first.key) {
                return first.boolValue ? "\(first.key): true" : "\(first.key): false"
            }
            if !first.values.isEmpty {
                return first.values.joined(separator: ",")
            }
            return first.key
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
            return VisualRuleSetItem(
                tag: tag,
                type: type,
                format: format,
                pathOrURL: pathOrURL,
                downloadDetour: detour,
                updateInterval: interval,
                rawObject: dict
            )
        }
    }

    public static func upsertRuleSet(_ item: VisualRuleSetItem, originalTag: String?, in rawJSON: String) throws -> String {
        guard var root = parseRoot(rawJSON) else {
            throw NSError(domain: "ConfigJSONHelper", code: 2, userInfo: [NSLocalizedDescriptionKey: "Invalid profile JSON."])
        }
        var route = (root["route"] as? [String: Any]) ?? [:]
        var list = (route["rule_set"] as? [[String: Any]]) ?? []
        var obj = item.rawObject
        obj["tag"] = item.tag
        obj["type"] = item.type
        obj["format"] = item.format
        if item.type == "local" {
            obj["path"] = item.pathOrURL
            obj.removeValue(forKey: "url")
            obj.removeValue(forKey: "download_detour")
            obj.removeValue(forKey: "update_interval")
        } else {
            obj["url"] = item.pathOrURL
            obj.removeValue(forKey: "path")
            if item.downloadDetour.isEmpty {
                obj.removeValue(forKey: "download_detour")
            } else {
                obj["download_detour"] = item.downloadDetour
            }
            if item.updateInterval.isEmpty {
                obj.removeValue(forKey: "update_interval")
            } else {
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
            clashAPI.removeValue(forKey: "external_ui")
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
