import Foundation
import Libbox

/// Lossless JSON document store for editing sing-box profiles without dropping
/// unknown keys or unrendered top-level/nested sections (`dns`, `experimental`,
/// `inbounds`, `route`, `tls`, `reality`, etc.).
@MainActor
public final class ConfigEditorStore: ObservableObject {
    public static let groupTypes: Set<String> = ["selector", "urltest"]
    public static let builtinOutboundTypes: Set<String> = ["direct", "block", "dns"]
    public static let endpointTypes: Set<String> = ["wireguard"]

    public let profileID: Int64

    @Published public private(set) var profile: Profile?
    @Published public var rootObject: [String: Any] = [:]
    @Published public private(set) var isLoaded = false
    @Published public var isDirty = false

    private var pendingOutboundRenames: [(from: String, to: String)] = []
    private var pendingOutboundRemovals: [String] = []

    public init(profileID: Int64) {
        self.profileID = profileID
    }

    // MARK: - Formatting & Parsing

    public nonisolated static func parse(_ rawJSON: String) throws -> [String: Any] {
        let trimmed = rawJSON.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return [:]
        }
        guard let data = trimmed.data(using: .utf8) else {
            throw NSError(domain: "ConfigEditorStore", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not valid UTF-8.")])
        }
        let parsed = try JSONSerialization.jsonObject(with: data, options: [])
        guard let dict = parsed as? [String: Any] else {
            throw NSError(domain: "ConfigEditorStore", code: 2, userInfo: [NSLocalizedDescriptionKey: String(localized: "Root JSON value must be an object.")])
        }
        return dict
    }

    public nonisolated static func serialize(_ object: [String: Any]) throws -> String {
        guard JSONSerialization.isValidJSONObject(object) else {
            throw NSError(domain: "ConfigEditorStore", code: 3, userInfo: [NSLocalizedDescriptionKey: String(localized: "Invalid JSON structure.")])
        }
        var options: JSONSerialization.WritingOptions = [.prettyPrinted, .sortedKeys]
        if #available(iOS 13.0, macOS 10.15, tvOS 13.0, *) {
            options.insert(.withoutEscapingSlashes)
        }
        let data = try JSONSerialization.data(withJSONObject: object, options: options)
        guard let text = String(data: data, encoding: .utf8) else {
            throw NSError(domain: "ConfigEditorStore", code: 4, userInfo: [NSLocalizedDescriptionKey: String(localized: "Failed to encode JSON as UTF-8.")])
        }
        return text
    }

    public nonisolated static func validateKernelConfig(_ rawJSON: String, profileID: Int64?) throws {
        let prepared: String
        if let profileID {
            prepared = SubnetConfigPreprocessor.prepareConfigForKernel(
                rawJSON: rawJSON,
                profileID: profileID
            ).kernelJSON
        } else {
            prepared = rawJSON
        }
        var error: NSError?
        LibboxCheckConfig(prepared, &error)
        if let error {
            throw error
        }
    }

    public nonisolated static func reloadRunningServiceIfNeeded(profileID: Int64) async {
        let selectedID = await SharedPreferences.selectedProfileID.get()
        guard selectedID == profileID else { return }
        await Task.detached(priority: .utility) {
            try? LibboxNewStandaloneCommandClient()?.serviceReload()
        }.value
    }

    // MARK: - Load & Save

    public func load() async throws {
        guard let fetched = try await ProfileManager.get(profileID) else {
            throw NSError(domain: "ConfigEditorStore", code: 5, userInfo: [NSLocalizedDescriptionKey: String(localized: "Profile not found.")])
        }
        let raw = try fetched.read()
        let parsed = try Self.parse(raw)
        profile = fetched
        rootObject = parsed
        isLoaded = true
        isDirty = false
        pendingOutboundRenames.removeAll()
        pendingOutboundRemovals.removeAll()
    }

    public func formattedJSON() throws -> String {
        try Self.serialize(rootObject)
    }

    public func replaceRoot(withJSON rawJSON: String) throws -> String {
        let parsed = try Self.parse(rawJSON)
        let formatted = try Self.serialize(parsed)
        let extracted = SubnetConfigPreprocessor.extractAndNormalize(
            rawJSON: formatted,
            profileID: profileID,
            persist: false
        )
        let normalizedParsed = try Self.parse(extracted.sanitizedJSON)
        rootObject = normalizedParsed
        isDirty = true
        return try Self.serialize(normalizedParsed)
    }

    public func save(validateKernel: Bool = false) async throws {
        guard isLoaded else {
            throw NSError(domain: "ConfigEditorStore", code: 7, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
        }

        let targetProfile: Profile
        if let existing = profile {
            targetProfile = existing
        } else if let fetched = try await ProfileManager.get(profileID) {
            targetProfile = fetched
            profile = fetched
        } else {
            throw NSError(domain: "ConfigEditorStore", code: 5, userInfo: [NSLocalizedDescriptionKey: String(localized: "Profile not found.")])
        }

        let formatted = try Self.serialize(rootObject)
        let extracted = SubnetConfigPreprocessor.extractAndNormalize(
            rawJSON: formatted,
            profileID: profileID,
            persist: false
        )
        let finalObject = try Self.parse(extracted.sanitizedJSON)
        let finalJSON = extracted.sanitizedJSON

        let hasPendingSubnetChanges = !pendingOutboundRenames.isEmpty || !pendingOutboundRemovals.isEmpty
        let shouldSnapshotSubnet = hasPendingSubnetChanges || !extracted.extractedGroups.isEmpty
        let previousSubnetGroups = shouldSnapshotSubnet ? SubnetPolicyStore.shared.groups(for: profileID) : []
        let previousDiskJSON = try? targetProfile.read()
        var didWriteDisk = false

        if hasPendingSubnetChanges {
            for op in pendingOutboundRenames {
                try SubnetPolicyStore.shared.renameOutboundReferences(from: op.from, to: op.to, for: profileID)
            }
            for tag in pendingOutboundRemovals {
                try SubnetPolicyStore.shared.removeOutboundReferences(tag: tag, for: profileID)
            }
        }

        do {
            if validateKernel {
                try Self.validateKernelConfig(finalJSON, profileID: profileID)
            }

            if !extracted.extractedGroups.isEmpty {
                for group in extracted.extractedGroups {
                    try SubnetPolicyStore.shared.upsertGroup(group, for: profileID)
                }
            }

            try targetProfile.write(finalJSON)
            didWriteDisk = true
            targetProfile.lastUpdated = Date()
            try await ProfileManager.update(targetProfile)
            rootObject = finalObject
            isDirty = false
            pendingOutboundRenames.removeAll()
            pendingOutboundRemovals.removeAll()
        } catch {
            if didWriteDisk, let previousDiskJSON {
                try? targetProfile.write(previousDiskJSON)
            }
            if shouldSnapshotSubnet {
                try? SubnetPolicyStore.shared.saveGroups(previousSubnetGroups, for: profileID)
            }
            throw error
        }
    }

    public func discardPendingOutboundChanges() {
        pendingOutboundRenames.removeAll()
        pendingOutboundRemovals.removeAll()
    }

    // MARK: - Outbounds (Lossless)

    public var outbounds: [[String: Any]] {
        get { (rootObject["outbounds"] as? [[String: Any]]) ?? [] }
        set {
            rootObject["outbounds"] = newValue
            isDirty = true
        }
    }

    public var endpoints: [[String: Any]] {
        get { (rootObject["endpoints"] as? [[String: Any]]) ?? [] }
        set {
            if newValue.isEmpty {
                rootObject.removeValue(forKey: "endpoints")
            } else {
                rootObject["endpoints"] = newValue
            }
            isDirty = true
        }
    }

    public var proxyOutbounds: [[String: Any]] {
        let regular = outbounds.filter { dict in
            let type = ((dict["type"] as? String) ?? "").lowercased()
            return !Self.groupTypes.contains(type) && !Self.builtinOutboundTypes.contains(type)
        }
        let wgEndpoints = endpoints.filter { dict in
            let type = ((dict["type"] as? String) ?? "").lowercased()
            return Self.endpointTypes.contains(type)
        }
        return regular + wgEndpoints
    }

    public var groupOutbounds: [[String: Any]] {
        outbounds.filter { dict in
            let type = ((dict["type"] as? String) ?? "").lowercased()
            return Self.groupTypes.contains(type)
        }
    }

    public var allOutboundTags: [String] {
        var seen = Set<String>()
        var result: [String] = []
        for dict in outbounds {
            if let tag = dict["tag"] as? String, !tag.isEmpty, seen.insert(tag).inserted {
                result.append(tag)
            }
        }
        for dict in endpoints {
            if let tag = dict["tag"] as? String, !tag.isEmpty, seen.insert(tag).inserted {
                result.append(tag)
            }
        }
        for sg in SubnetPolicyStore.shared.enabledGroups(for: profileID) where !sg.tag.isEmpty {
            if seen.insert(sg.tag).inserted {
                result.append(sg.tag)
            }
        }
        return result
    }

    /// Replaces ONLY proxy outbounds (and wireguard endpoints) while keeping policy groups, built-ins, and other endpoints intact.
    public func replaceProxyOutbounds(_ newProxies: [[String: Any]]) {
        var preservedGroups: [[String: Any]] = []
        var preservedBuiltins: [[String: Any]] = []
        for dict in outbounds {
            let type = ((dict["type"] as? String) ?? "").lowercased()
            if Self.groupTypes.contains(type) {
                preservedGroups.append(dict)
            } else if Self.builtinOutboundTypes.contains(type) {
                preservedBuiltins.append(dict)
            }
        }
        let regularProxies = newProxies.filter { !Self.endpointTypes.contains((($0["type"] as? String) ?? "").lowercased()) }
        let wgEndpoints = newProxies.filter { Self.endpointTypes.contains((($0["type"] as? String) ?? "").lowercased()) }
        let otherEndpoints = endpoints.filter { !Self.endpointTypes.contains((($0["type"] as? String) ?? "").lowercased()) }
        outbounds = preservedGroups + regularProxies + preservedBuiltins
        endpoints = wgEndpoints + otherEndpoints
    }

    /// Replaces ONLY selector / urltest outbounds while keeping all proxy nodes and built-in outbounds intact.
    public func replaceGroupOutbounds(_ newGroups: [[String: Any]]) {
        var preservedProxies: [[String: Any]] = []
        var preservedBuiltins: [[String: Any]] = []
        for dict in outbounds {
            let type = ((dict["type"] as? String) ?? "").lowercased()
            if Self.groupTypes.contains(type) {
                continue
            } else if Self.builtinOutboundTypes.contains(type) {
                preservedBuiltins.append(dict)
            } else {
                preservedProxies.append(dict)
            }
        }
        outbounds = newGroups + preservedProxies + preservedBuiltins
    }

    public func upsertOutbound(_ object: [String: Any], originalTag: String?) throws {
        guard let newTag = (object["tag"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !newTag.isEmpty else {
            throw NSError(domain: "ConfigEditorStore", code: 6, userInfo: [NSLocalizedDescriptionKey: String(localized: "Tag cannot be empty.")])
        }
        var sanitizedObject = object
        sanitizedObject["tag"] = newTag
        let newType = ((sanitizedObject["type"] as? String) ?? "").lowercased()
        let isEndpoint = Self.endpointTypes.contains(newType)

        let subnetTags = Set(SubnetPolicyStore.shared.groups(for: profileID).map(\.tag))
        var currentOutbounds = outbounds
        var currentEndpoints = endpoints
        let existingOutIdx = originalTag.flatMap { orig in currentOutbounds.firstIndex(where: { ($0["tag"] as? String) == orig }) }
        let existingEpIdx = originalTag.flatMap { orig in currentEndpoints.firstIndex(where: { ($0["tag"] as? String) == orig }) }

        let tagTakenElsewhere = (originalTag != newTag) && (
            currentOutbounds.enumerated().contains(where: { $0.offset != existingOutIdx && ($0.element["tag"] as? String) == newTag }) ||
            currentEndpoints.enumerated().contains(where: { $0.offset != existingEpIdx && ($0.element["tag"] as? String) == newTag }) ||
            subnetTags.contains(newTag)
        )
        let tagTakenNew = originalTag == nil && (
            currentOutbounds.contains(where: { ($0["tag"] as? String) == newTag }) ||
            currentEndpoints.contains(where: { ($0["tag"] as? String) == newTag }) ||
            subnetTags.contains(newTag)
        )
        if tagTakenElsewhere || tagTakenNew {
            throw NSError(domain: "ConfigEditorStore", code: 8, userInfo: [NSLocalizedDescriptionKey: String(format: NSLocalizedString("Tag \"%@\" already exists.", comment: ""), newTag)])
        }

        if let idx = existingEpIdx {
            if isEndpoint {
                currentEndpoints[idx] = sanitizedObject
            } else {
                currentEndpoints.remove(at: idx)
                if Self.groupTypes.contains(newType) {
                    let insertIdx = currentOutbounds.lastIndex(where: {
                        Self.groupTypes.contains((($0["type"] as? String) ?? "").lowercased())
                    }).map { $0 + 1 } ?? 0
                    currentOutbounds.insert(sanitizedObject, at: insertIdx)
                } else if let builtinIdx = currentOutbounds.firstIndex(where: {
                    Self.builtinOutboundTypes.contains((($0["type"] as? String) ?? "").lowercased())
                }) {
                    currentOutbounds.insert(sanitizedObject, at: builtinIdx)
                } else {
                    currentOutbounds.append(sanitizedObject)
                }
            }
            outbounds = currentOutbounds
            endpoints = currentEndpoints
            if let originalTag, originalTag != newTag {
                renameReferences(from: originalTag, to: newTag)
            }
            return
        }

        if let idx = existingOutIdx {
            if isEndpoint {
                currentOutbounds.remove(at: idx)
                currentEndpoints.append(sanitizedObject)
            } else {
                currentOutbounds[idx] = sanitizedObject
            }
            outbounds = currentOutbounds
            endpoints = currentEndpoints
            if let originalTag, originalTag != newTag {
                renameReferences(from: originalTag, to: newTag)
            }
            return
        }

        if isEndpoint {
            currentEndpoints.append(sanitizedObject)
            endpoints = currentEndpoints
        } else if Self.groupTypes.contains(newType) {
            let insertIdx = currentOutbounds.lastIndex(where: {
                Self.groupTypes.contains((($0["type"] as? String) ?? "").lowercased())
            }).map { $0 + 1 } ?? 0
            currentOutbounds.insert(sanitizedObject, at: insertIdx)
            outbounds = currentOutbounds
        } else if let builtinIdx = currentOutbounds.firstIndex(where: {
            Self.builtinOutboundTypes.contains((($0["type"] as? String) ?? "").lowercased())
        }) {
            currentOutbounds.insert(sanitizedObject, at: builtinIdx)
            outbounds = currentOutbounds
        } else {
            currentOutbounds.append(sanitizedObject)
            outbounds = currentOutbounds
        }
    }

    public func appendProxies(_ newProxies: [[String: Any]]) {
        var existingTags = Set(allOutboundTags)
        var current = proxyOutbounds
        for var item in newProxies {
            let baseTag = ((item["tag"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? "proxy"
            var candidate = baseTag
            var suffix = 2
            while existingTags.contains(candidate) {
                candidate = "\(baseTag)-\(suffix)"
                suffix += 1
            }
            existingTags.insert(candidate)
            item["tag"] = candidate
            current.append(item)
        }
        replaceProxyOutbounds(current)
    }

    // MARK: - Reference Tracking, Renaming & Dangling Cleanup

    private func countOutboundReferences(inRules rules: [[String: Any]], tag: String) -> Int {
        var count = 0
        for rule in rules {
            if (rule["outbound"] as? String) == tag {
                count += 1
            } else if let list = rule["outbound"] as? [String], list.contains(tag) {
                count += 1
            }
            if let nested = rule["rules"] as? [[String: Any]] {
                count += countOutboundReferences(inRules: nested, tag: tag)
            }
        }
        return count
    }

    private func renameOutboundReferences(inRules rules: [[String: Any]], from oldTag: String, to newTag: String) -> (rules: [[String: Any]], changed: Bool) {
        var updated = rules
        var changed = false
        for i in updated.indices {
            if (updated[i]["outbound"] as? String) == oldTag {
                updated[i]["outbound"] = newTag
                changed = true
            } else if var list = updated[i]["outbound"] as? [String] {
                var listChanged = false
                for j in list.indices where list[j] == oldTag {
                    list[j] = newTag
                    listChanged = true
                }
                if listChanged {
                    updated[i]["outbound"] = list
                    changed = true
                }
            }
            if let nested = updated[i]["rules"] as? [[String: Any]] {
                let res = renameOutboundReferences(inRules: nested, from: oldTag, to: newTag)
                if res.changed {
                    updated[i]["rules"] = res.rules
                    changed = true
                }
            }
        }
        return (updated, changed)
    }

    private func removeOutboundReferences(inRules rules: [[String: Any]], tag: String) -> (rules: [[String: Any]], changed: Bool) {
        var updated = rules
        var changed = false
        for i in updated.indices {
            if (updated[i]["outbound"] as? String) == tag {
                updated[i].removeValue(forKey: "outbound")
                changed = true
            } else if var list = updated[i]["outbound"] as? [String] {
                let before = list.count
                list.removeAll { $0 == tag }
                if list.count != before {
                    if list.isEmpty {
                        updated[i].removeValue(forKey: "outbound")
                    } else {
                        updated[i]["outbound"] = list
                    }
                    changed = true
                }
            }
            if let nested = updated[i]["rules"] as? [[String: Any]] {
                let res = removeOutboundReferences(inRules: nested, tag: tag)
                if res.changed {
                    updated[i]["rules"] = res.rules
                    changed = true
                }
            }
        }
        return (updated, changed)
    }

    public func references(toTag tag: String) -> [String] {
        var hits: [String] = []
        for dict in outbounds {
            let ownerTag = (dict["tag"] as? String) ?? ""
            if ownerTag == tag { continue }
            let list = (dict["outbounds"] as? [String]) ?? []
            let def = dict["default"] as? String
            if list.contains(tag) || def == tag {
                hits.append(String(format: NSLocalizedString("Group \"%@\"", comment: ""), ownerTag))
            }
            if (dict["detour"] as? String) == tag {
                hits.append(String(format: NSLocalizedString("Outbound \"%@\" detour", comment: ""), ownerTag))
            }
        }
        for dict in endpoints {
            let ownerTag = (dict["tag"] as? String) ?? ""
            if ownerTag == tag { continue }
            if (dict["detour"] as? String) == tag {
                hits.append(String(format: NSLocalizedString("Endpoint \"%@\" detour", comment: ""), ownerTag))
            }
        }
        for sg in SubnetPolicyStore.shared.groups(for: profileID) {
            if sg.tag == tag { continue }
            if sg.defaultOutbound == tag || sg.rules.contains(where: { $0.outboundTag == tag }) {
                hits.append(String(format: NSLocalizedString("Subnet \"%@\"", comment: ""), sg.tag))
            }
        }
        if let route = rootObject["route"] as? [String: Any] {
            if (route["final"] as? String) == tag {
                hits.append("route.final")
            }
            if let ruleSets = route["rule_set"] as? [[String: Any]] {
                for rs in ruleSets where (rs["download_detour"] as? String) == tag {
                    let rsTag = (rs["tag"] as? String) ?? ""
                    hits.append(String(format: NSLocalizedString("Rule Set \"%@\"", comment: ""), rsTag))
                }
            }
            if let rules = route["rules"] as? [[String: Any]] {
                let count = countOutboundReferences(inRules: rules, tag: tag)
                if count > 0 {
                    hits.append(String(format: NSLocalizedString("%d Route Rule(s)", comment: ""), count))
                }
            }
        }
        if let dns = rootObject["dns"] as? [String: Any] {
            if let servers = dns["servers"] as? [[String: Any]] {
                for srv in servers where (srv["detour"] as? String) == tag {
                    let sTag = (srv["tag"] as? String) ?? ""
                    hits.append(String(format: NSLocalizedString("DNS \"%@\"", comment: ""), sTag))
                }
            }
            if let dnsRules = dns["rules"] as? [[String: Any]] {
                let count = countOutboundReferences(inRules: dnsRules, tag: tag)
                if count > 0 {
                    hits.append(String(format: NSLocalizedString("%d DNS Rule(s)", comment: ""), count))
                }
            }
        }
        return hits
    }

    public func renameReferences(from oldTag: String, to newTag: String) {
        guard !oldTag.isEmpty, oldTag != newTag else { return }
        var current = outbounds
        for i in current.indices {
            if var list = current[i]["outbounds"] as? [String] {
                var changed = false
                for j in list.indices where list[j] == oldTag {
                    list[j] = newTag
                    changed = true
                }
                if changed { current[i]["outbounds"] = list }
            }
            if (current[i]["default"] as? String) == oldTag {
                current[i]["default"] = newTag
            }
            if (current[i]["detour"] as? String) == oldTag {
                current[i]["detour"] = newTag
            }
        }
        outbounds = current
        var currentEndpoints = endpoints
        for i in currentEndpoints.indices where (currentEndpoints[i]["detour"] as? String) == oldTag {
            currentEndpoints[i]["detour"] = newTag
        }
        endpoints = currentEndpoints

        if var route = rootObject["route"] as? [String: Any] {
            var routeChanged = false
            if (route["final"] as? String) == oldTag {
                route["final"] = newTag
                routeChanged = true
            }
            if var ruleSets = route["rule_set"] as? [[String: Any]] {
                var rsChanged = false
                for i in ruleSets.indices where (ruleSets[i]["download_detour"] as? String) == oldTag {
                    ruleSets[i]["download_detour"] = newTag
                    rsChanged = true
                }
                if rsChanged {
                    route["rule_set"] = ruleSets
                    routeChanged = true
                }
            }
            if let rules = route["rules"] as? [[String: Any]] {
                let res = renameOutboundReferences(inRules: rules, from: oldTag, to: newTag)
                if res.changed {
                    route["rules"] = res.rules
                    routeChanged = true
                }
            }
            if routeChanged {
                rootObject["route"] = route
            }
        }

        if var dns = rootObject["dns"] as? [String: Any] {
            var dnsChanged = false
            if var servers = dns["servers"] as? [[String: Any]] {
                var srvChanged = false
                for i in servers.indices where (servers[i]["detour"] as? String) == oldTag {
                    servers[i]["detour"] = newTag
                    srvChanged = true
                }
                if srvChanged {
                    dns["servers"] = servers
                    dnsChanged = true
                }
            }
            if let dnsRules = dns["rules"] as? [[String: Any]] {
                let res = renameOutboundReferences(inRules: dnsRules, from: oldTag, to: newTag)
                if res.changed {
                    dns["rules"] = res.rules
                    dnsChanged = true
                }
            }
            if dnsChanged {
                rootObject["dns"] = dns
            }
        }

        pendingOutboundRenames.append((from: oldTag, to: newTag))
        isDirty = true
    }

    public func removeOutboundAndCleanReferences(tag: String) {
        var current = outbounds
        current.removeAll { ($0["tag"] as? String) == tag }
        for i in current.indices {
            if var list = current[i]["outbounds"] as? [String] {
                list.removeAll { $0 == tag }
                current[i]["outbounds"] = list
            }
            if (current[i]["default"] as? String) == tag {
                if let first = (current[i]["outbounds"] as? [String])?.first {
                    current[i]["default"] = first
                } else {
                    current[i].removeValue(forKey: "default")
                }
            }
            if (current[i]["detour"] as? String) == tag {
                current[i].removeValue(forKey: "detour")
            }
        }
        outbounds = current
        var currentEndpoints = endpoints
        currentEndpoints.removeAll { ($0["tag"] as? String) == tag }
        for i in currentEndpoints.indices where (currentEndpoints[i]["detour"] as? String) == tag {
            currentEndpoints[i].removeValue(forKey: "detour")
        }
        endpoints = currentEndpoints

        if var route = rootObject["route"] as? [String: Any] {
            var routeChanged = false
            if (route["final"] as? String) == tag {
                route.removeValue(forKey: "final")
                routeChanged = true
            }
            if var ruleSets = route["rule_set"] as? [[String: Any]] {
                var rsChanged = false
                for i in ruleSets.indices where (ruleSets[i]["download_detour"] as? String) == tag {
                    ruleSets[i].removeValue(forKey: "download_detour")
                    rsChanged = true
                }
                if rsChanged {
                    route["rule_set"] = ruleSets
                    routeChanged = true
                }
            }
            if let rules = route["rules"] as? [[String: Any]] {
                let res = removeOutboundReferences(inRules: rules, tag: tag)
                if res.changed {
                    route["rules"] = res.rules
                    routeChanged = true
                }
            }
            if routeChanged {
                if route.isEmpty {
                    rootObject.removeValue(forKey: "route")
                } else {
                    rootObject["route"] = route
                }
            }
        }

        if var dns = rootObject["dns"] as? [String: Any] {
            var dnsChanged = false
            if var servers = dns["servers"] as? [[String: Any]] {
                var srvChanged = false
                for i in servers.indices where (servers[i]["detour"] as? String) == tag {
                    servers[i].removeValue(forKey: "detour")
                    srvChanged = true
                }
                if srvChanged {
                    dns["servers"] = servers
                    dnsChanged = true
                }
            }
            if let dnsRules = dns["rules"] as? [[String: Any]] {
                let res = removeOutboundReferences(inRules: dnsRules, tag: tag)
                if res.changed {
                    dns["rules"] = res.rules
                    dnsChanged = true
                }
            }
            if dnsChanged {
                if dns.isEmpty {
                    rootObject.removeValue(forKey: "dns")
                } else {
                    rootObject["dns"] = dns
                }
            }
        }

        pendingOutboundRemovals.append(tag)
        isDirty = true
    }

    // MARK: - Rule Set Reference Tracking, Renaming & Cleanup

    private func countRuleSetReferences(inRules rules: [[String: Any]], tag: String) -> Int {
        var count = 0
        for rule in rules {
            if let list = rule["rule_set"] as? [String], list.contains(tag) {
                count += 1
            } else if (rule["rule_set"] as? String) == tag {
                count += 1
            }
            if let nested = rule["rules"] as? [[String: Any]] {
                count += countRuleSetReferences(inRules: nested, tag: tag)
            }
        }
        return count
    }

    private func renameRuleSetReferences(inRules rules: [[String: Any]], from oldTag: String, to newTag: String) -> (rules: [[String: Any]], changed: Bool) {
        var updated = rules
        var changed = false
        for i in updated.indices {
            if var list = updated[i]["rule_set"] as? [String] {
                var listChanged = false
                for j in list.indices where list[j] == oldTag {
                    list[j] = newTag
                    listChanged = true
                }
                if listChanged {
                    updated[i]["rule_set"] = list
                    changed = true
                }
            } else if (updated[i]["rule_set"] as? String) == oldTag {
                updated[i]["rule_set"] = newTag
                changed = true
            }
            if let nested = updated[i]["rules"] as? [[String: Any]] {
                let res = renameRuleSetReferences(inRules: nested, from: oldTag, to: newTag)
                if res.changed {
                    updated[i]["rules"] = res.rules
                    changed = true
                }
            }
        }
        return (updated, changed)
    }

    private func removeRuleSetReferences(inRules rules: [[String: Any]], tag: String) -> (rules: [[String: Any]], changed: Bool) {
        var updated = rules
        var changed = false
        for i in updated.indices {
            if var list = updated[i]["rule_set"] as? [String] {
                let before = list.count
                list.removeAll { $0 == tag }
                if list.count != before {
                    if list.isEmpty {
                        updated[i].removeValue(forKey: "rule_set")
                    } else {
                        updated[i]["rule_set"] = list
                    }
                    changed = true
                }
            } else if (updated[i]["rule_set"] as? String) == tag {
                updated[i].removeValue(forKey: "rule_set")
                changed = true
            }
            if let nested = updated[i]["rules"] as? [[String: Any]] {
                let res = removeRuleSetReferences(inRules: nested, tag: tag)
                if res.changed {
                    updated[i]["rules"] = res.rules
                    changed = true
                }
            }
        }
        return (updated, changed)
    }

    public func references(toRuleSet tag: String) -> [String] {
        var hits: [String] = []
        if let route = rootObject["route"] as? [String: Any],
           let rules = route["rules"] as? [[String: Any]]
        {
            let count = countRuleSetReferences(inRules: rules, tag: tag)
            if count > 0 {
                hits.append(String(format: NSLocalizedString("%d Route Rule(s)", comment: ""), count))
            }
        }
        if let dns = rootObject["dns"] as? [String: Any],
           let rules = dns["rules"] as? [[String: Any]]
        {
            let count = countRuleSetReferences(inRules: rules, tag: tag)
            if count > 0 {
                hits.append(String(format: NSLocalizedString("%d DNS Rule(s)", comment: ""), count))
            }
        }
        return hits
    }

    public func renameRuleSetReferences(from oldTag: String, to newTag: String) {
        guard !oldTag.isEmpty, oldTag != newTag else { return }
        if var route = rootObject["route"] as? [String: Any],
           let rules = route["rules"] as? [[String: Any]]
        {
            let res = renameRuleSetReferences(inRules: rules, from: oldTag, to: newTag)
            if res.changed {
                route["rules"] = res.rules
                rootObject["route"] = route
                isDirty = true
            }
        }
        if var dns = rootObject["dns"] as? [String: Any],
           let rules = dns["rules"] as? [[String: Any]]
        {
            let res = renameRuleSetReferences(inRules: rules, from: oldTag, to: newTag)
            if res.changed {
                dns["rules"] = res.rules
                rootObject["dns"] = dns
                isDirty = true
            }
        }
    }

    public func removeRuleSetReferences(tag: String) {
        if var route = rootObject["route"] as? [String: Any],
           let rules = route["rules"] as? [[String: Any]]
        {
            let res = removeRuleSetReferences(inRules: rules, tag: tag)
            if res.changed {
                route["rules"] = res.rules
                rootObject["route"] = route
                isDirty = true
            }
        }
        if var dns = rootObject["dns"] as? [String: Any],
           let rules = dns["rules"] as? [[String: Any]]
        {
            let res = removeRuleSetReferences(inRules: rules, tag: tag)
            if res.changed {
                dns["rules"] = res.rules
                rootObject["dns"] = dns
                isDirty = true
            }
        }
    }

    // MARK: - Rule Sets (route.rule_set)

    public var ruleSets: [[String: Any]] {
        get {
            let route = rootObject["route"] as? [String: Any]
            return (route?["rule_set"] as? [[String: Any]]) ?? []
        }
        set {
            var route = (rootObject["route"] as? [String: Any]) ?? [:]
            if newValue.isEmpty {
                route.removeValue(forKey: "rule_set")
            } else {
                route["rule_set"] = newValue
            }
            if route.isEmpty {
                rootObject.removeValue(forKey: "route")
            } else {
                rootObject["route"] = route
            }
            isDirty = true
        }
    }

    // MARK: - Route Rules (route.rules & route.final)

    public var routeRules: [[String: Any]] {
        get {
            let route = rootObject["route"] as? [String: Any]
            return (route?["rules"] as? [[String: Any]]) ?? []
        }
        set {
            var route = (rootObject["route"] as? [String: Any]) ?? [:]
            if newValue.isEmpty {
                route.removeValue(forKey: "rules")
            } else {
                route["rules"] = newValue
            }
            if route.isEmpty {
                rootObject.removeValue(forKey: "route")
            } else {
                rootObject["route"] = route
            }
            isDirty = true
        }
    }

    public var routeFinal: String {
        get {
            let route = rootObject["route"] as? [String: Any]
            return (route?["final"] as? String) ?? ""
        }
        set {
            var route = (rootObject["route"] as? [String: Any]) ?? [:]
            let trimmed = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                route.removeValue(forKey: "final")
            } else {
                route["final"] = trimmed
            }
            if route.isEmpty {
                rootObject.removeValue(forKey: "route")
            } else {
                rootObject["route"] = route
            }
            isDirty = true
        }
    }

    /// Resolves built-in policy choices (`DIRECT` / `REJECT`) to valid sing-box v1.14.12 outbounds,
    /// auto-creating missing `direct` / `block` built-in outbound definitions so the kernel never errors.
    public func resolveOutboundTag(forPolicyChoice choice: String) -> String {
        let upper = choice.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if upper == "DIRECT" {
            if let existing = outbounds.first(where: { (($0["type"] as? String) ?? "").lowercased() == "direct" }),
               let tag = existing["tag"] as? String, !tag.isEmpty
            {
                return tag
            }
            var list = outbounds
            list.append(["type": "direct", "tag": "direct"])
            outbounds = list
            return "direct"
        }
        if upper == "REJECT" {
            if let existing = outbounds.first(where: { (($0["type"] as? String) ?? "").lowercased() == "block" }),
               let tag = existing["tag"] as? String, !tag.isEmpty
            {
                return tag
            }
            var list = outbounds
            list.append(["type": "block", "tag": "block"])
            outbounds = list
            return "block"
        }
        return choice
    }

    /// Maps an outbound tag from `route.rules` / `route.final` back to built-in UI display label (`DIRECT` / `REJECT`) when applicable.
    public func displayPolicyName(forOutboundTag tag: String) -> String {
        if let match = outbounds.first(where: { ($0["tag"] as? String) == tag }),
           let type = (match["type"] as? String)?.lowercased()
        {
            if type == "direct" { return "DIRECT" }
            if type == "block" { return "REJECT" }
            return tag
        }
        let lower = tag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower == "direct" { return "DIRECT" }
        if lower == "block" || lower == "reject" { return "REJECT" }
        return tag
    }

    // MARK: - Log Level (log.level)

    public var logLevel: String {
        get {
            let log = rootObject["log"] as? [String: Any]
            return (log?["level"] as? String) ?? "error"
        }
        set {
            var log = (rootObject["log"] as? [String: Any]) ?? [:]
            let trimmed = newValue.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if trimmed.isEmpty {
                log.removeValue(forKey: "level")
            } else {
                log["level"] = trimmed
            }
            if log.isEmpty {
                rootObject.removeValue(forKey: "log")
            } else {
                rootObject["log"] = log
            }
            isDirty = true
        }
    }
}
