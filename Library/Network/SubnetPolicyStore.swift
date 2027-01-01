import Foundation

/// Thread-safe JSON store persisting Subnet policy groups per profileID inside the
/// shared App Group container (`FilePath.sharedDirectory`), so both the main app and
/// the PacketTunnelProvider / SystemExtension read and write the exact same file.
public final class SubnetPolicyStore {
    public static let shared = SubnetPolicyStore()
    public static let storageFileName = "subnet_policies.json"

    private let lock = NSLock()
    private let encoder: JSONEncoder
    private let decoder: JSONDecoder

    public init() {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        self.encoder = encoder
        self.decoder = JSONDecoder()
    }

    private var cachedPayload: [String: [SubnetGroupConfig]]?
    private var cachedExists = false
    private var cachedModDate: Date?
    private var cachedFileSize: Int64 = -1

    private var fileURL: URL {
        FilePath.sharedDirectory.appendingPathComponent(Self.storageFileName)
    }

    private func currentFileMetadata() -> (exists: Bool, modDate: Date?, fileSize: Int64) {
        let path = fileURL.path
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: path) else {
            return (false, nil, -1)
        }
        let modDate = attrs[.modificationDate] as? Date
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? -1
        return (true, modDate, size)
    }

    private func readAllLocked() -> [String: [SubnetGroupConfig]] {
        let meta = currentFileMetadata()
        if let cachedPayload,
           cachedExists == meta.exists,
           cachedModDate == meta.modDate,
           cachedFileSize == meta.fileSize
        {
            return cachedPayload
        }
        if !meta.exists {
            cachedPayload = [:]
            cachedExists = false
            cachedModDate = nil
            cachedFileSize = -1
            return [:]
        }
        let url = fileURL
        var loadedData: Data?
        var coordinatorError: NSError?
        let coordinator = NSFileCoordinator()
        coordinator.coordinate(readingItemAt: url, options: [], error: &coordinatorError) { coordinatedURL in
            guard FileManager.default.fileExists(atPath: coordinatedURL.path) else {
                return
            }
            loadedData = try? Data(contentsOf: coordinatedURL)
        }
        guard let data = loadedData ?? (try? Data(contentsOf: url)),
              let decoded = try? decoder.decode([String: [SubnetGroupConfig]].self, from: data)
        else {
            cachedPayload = [:]
            cachedExists = meta.exists
            cachedModDate = meta.modDate
            cachedFileSize = meta.fileSize
            return [:]
        }
        cachedPayload = decoded
        cachedExists = meta.exists
        cachedModDate = meta.modDate
        cachedFileSize = meta.fileSize
        return decoded
    }

    private func writeAllLocked(_ payload: [String: [SubnetGroupConfig]]) throws {
        let url = fileURL
        let directory = url.deletingLastPathComponent()
        if !FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        let data = try encoder.encode(payload)
        var coordinatorError: NSError?
        var writeError: Error?
        let coordinator = NSFileCoordinator()
        coordinator.coordinate(writingItemAt: url, options: .forReplacing, error: &coordinatorError) { coordinatedURL in
            do {
                try data.write(to: coordinatedURL, options: .atomic)
            } catch {
                writeError = error
            }
        }
        if let writeError {
            cachedPayload = nil
            throw writeError
        }
        if let coordinatorError {
            cachedPayload = nil
            throw coordinatorError
        }
        let meta = currentFileMetadata()
        cachedPayload = payload
        cachedExists = meta.exists
        cachedModDate = meta.modDate
        cachedFileSize = meta.fileSize
    }

    public func groups(for profileID: Int64) -> [SubnetGroupConfig] {
        lock.lock()
        defer { lock.unlock() }
        return readAllLocked()[String(profileID)] ?? []
    }

    public func enabledGroups(for profileID: Int64) -> [SubnetGroupConfig] {
        groups(for: profileID).filter(\.enabled)
    }

    public func enabledGroupTags(for profileID: Int64) -> Set<String> {
        Set(enabledGroups(for: profileID).map(\.tag))
    }

    public func saveGroups(_ groups: [SubnetGroupConfig], for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        let key = String(profileID)
        if groups.isEmpty {
            all.removeValue(forKey: key)
        } else {
            all[key] = groups
        }
        try writeAllLocked(all)
    }

    public func upsertGroup(_ group: SubnetGroupConfig, for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        let key = String(profileID)
        var list = all[key] ?? []
        if let idx = list.firstIndex(where: { $0.tag == group.tag }) {
            list[idx] = group
        } else {
            list.append(group)
        }
        all[key] = list
        try writeAllLocked(all)
    }

    public func deleteGroup(tag: String, for profileID: Int64) throws {
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        let key = String(profileID)
        guard var list = all[key] else {
            return
        }
        list.removeAll { $0.tag == tag }
        if list.isEmpty {
            all.removeValue(forKey: key)
        } else {
            all[key] = list
        }
        try writeAllLocked(all)
    }

    public func deleteAll(for profileID: Int64) {
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        let key = String(profileID)
        guard all.removeValue(forKey: key) != nil else {
            return
        }
        try? writeAllLocked(all)
    }

    public func clone(from sourceProfileID: Int64, to destinationProfileID: Int64) {
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        guard let existing = all[String(sourceProfileID)], !existing.isEmpty else {
            return
        }
        all[String(destinationProfileID)] = existing
        try? writeAllLocked(all)
    }

    public func renameOutboundReferences(from oldTag: String, to newTag: String, for profileID: Int64) throws {
        guard !oldTag.isEmpty, oldTag != newTag else { return }
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        let key = String(profileID)
        guard var list = all[key] else { return }
        var changed = false
        for i in list.indices {
            if list[i].defaultOutbound == oldTag {
                list[i].defaultOutbound = newTag
                changed = true
            }
            for r in list[i].rules.indices where list[i].rules[r].outboundTag == oldTag {
                list[i].rules[r].outboundTag = newTag
                changed = true
            }
        }
        if changed {
            all[key] = list
            try writeAllLocked(all)
        }
    }

    public func removeOutboundReferences(tag: String, for profileID: Int64) throws {
        guard !tag.isEmpty else { return }
        lock.lock()
        defer { lock.unlock() }
        var all = readAllLocked()
        let key = String(profileID)
        guard var list = all[key] else { return }
        var changed = false
        for i in list.indices {
            let beforeCount = list[i].rules.count
            list[i].rules.removeAll { $0.outboundTag == tag }
            if list[i].rules.count != beforeCount {
                changed = true
            }
            if list[i].defaultOutbound == tag {
                list[i].defaultOutbound = list[i].rules.first?.outboundTag ?? ""
                changed = true
            }
        }
        if changed {
            all[key] = list
            try writeAllLocked(all)
        }
    }

    /// Returns true if every candidate outbound tag required by the updated group
    /// was already pre-installed in the previously active selector outbound list.
    /// When false, the tunnel must be restarted so Libbox initializes the new outbounds.
    public static func canHotReload(
        previousCandidates: [String],
        updatedGroup: SubnetGroupConfig
    ) -> Bool {
        let installed = Set(previousCandidates)
        let needed = Set(updatedGroup.allCandidateOutbounds)
        return needed.isSubset(of: installed)
    }

    /// Convenience helper comparing an old group snapshot with the updated group.
    public static func requiresTunnelRestart(
        previousGroup: SubnetGroupConfig?,
        updatedGroup: SubnetGroupConfig
    ) -> Bool {
        guard let previousGroup else {
            return true
        }
        if previousGroup.tag != updatedGroup.tag {
            return true
        }
        if previousGroup.enabled != updatedGroup.enabled {
            return true
        }
        if previousGroup.interruptExistConnections != updatedGroup.interruptExistConnections {
            return true
        }
        return !canHotReload(
            previousCandidates: previousGroup.allCandidateOutbounds,
            updatedGroup: updatedGroup
        )
    }
}
