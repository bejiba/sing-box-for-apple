import Foundation
import Libbox

public struct DNSCacheRecord: Identifiable, Hashable {
    public var id: String { domain }
    public let domain: String
    public let targets: [String]
    public let outbound: String
    public let rule: String
    public let queryCount: Int
    public let lastSeen: Date
}

public class CommandClient: ObservableObject {
    public enum ConnectionType {
        case status
        case groups
        case log
        case clashMode
        case connections
    }

    private let connectionType: ConnectionType
    private let logMaxLines: Int
    private let initialStateFilter: ConnectionStateFilter?
    private var commandClient: Libbox.CommandClient?
    private var connectTask: Task<Void, Error>?

    @Published public var isConnected: Bool
    @Published public var status: StatusMessage?
    @Published public var groups: [Libbox.OutboundGroup]?
    @Published public var logList: [String]
    @Published public var clashModeList: [String]
    @Published public var clashMode: String

    @Published public var connectionStateFilter = ConnectionStateFilter.all
    @Published public var connectionSort = ConnectionSort.byDate
    @Published public var connections: [Libbox.Connection]?
    @Published public var activeConnectionCount: Int = 0
    @Published public var proxyUplinkSpeed: Int64 = 0
    @Published public var proxyDownlinkSpeed: Int64 = 0
    @Published public var dnsCacheRecords: [DNSCacheRecord] = []
    public var rawConnections: Connections?
    private var dnsCacheMap: [String: DNSCacheRecord] = [:]
    private let maxDNSCacheEntries = 500
    private var hasInitialProxySpeedBaseline = false
    private var lastProxyConnectionTotals: [String: (uplinkTotal: Int64, downlinkTotal: Int64)] = [:]
    private var lastProxySampleDate: Date?

    public init(
        _ connectionType: ConnectionType,
        logMaxLines: Int = 300,
        initialStateFilter: ConnectionStateFilter? = nil
    ) {
        self.connectionType = connectionType
        self.logMaxLines = logMaxLines
        self.initialStateFilter = initialStateFilter
        logList = []
        clashModeList = []
        clashMode = ""
        isConnected = false
        if let initialStateFilter {
            connectionStateFilter = initialStateFilter
        }
    }

    public func connect() {
        if isConnected {
            return
        }
        if let connectTask {
            connectTask.cancel()
        }
        connectTask = Task {
            await connect0()
        }
    }

    public func disconnect(clearState: Bool = false) {
        if let connectTask {
            connectTask.cancel()
            self.connectTask = nil
        }
        if let commandClient {
            try? commandClient.disconnect()
            self.commandClient = nil
        }
        isConnected = false
        if connectionType == .status {
            if clearState {
                status = nil
            }
        } else if connectionType == .connections {
            if clearState {
                activeConnectionCount = 0
                rawConnections?.close()
                rawConnections = nil
                connections = nil
            }
            resetProxySpeedTracking(clearSpeed: clearState)
        }
    }

    private func resetProxySpeedTracking(clearSpeed: Bool = true) {
        hasInitialProxySpeedBaseline = false
        lastProxyConnectionTotals.removeAll()
        lastProxySampleDate = nil
        if clearSpeed {
            proxyUplinkSpeed = 0
            proxyDownlinkSpeed = 0
        }
    }

    public func clearObservedDNSCache() {
        dnsCacheMap.removeAll()
        dnsCacheRecords = []
    }

    public func filterConnectionsNow() {
        guard let message = rawConnections else {
            return
        }
        connections = filterConnections(message)
    }

    private func filterConnections(_ message: Connections) -> [Libbox.Connection] {
        let state: Int32
        switch connectionStateFilter {
        case .all:
            state = Int32(ConnectionStateAll)
        case .active:
            state = Int32(ConnectionStateActive)
        case .closed:
            state = Int32(ConnectionStateClosed)
        }
        let order: Int32
        switch connectionSort {
        case .byDate:
            order = Int32(ConnectionSortByDate)
        case .byTraffic:
            order = Int32(ConnectionSortByTraffic)
        case .byTrafficTotal:
            order = Int32(ConnectionSortByTrafficTotal)
        }
        let items = message.query(state, order, "", 0).items
        var seenIDs = Set<String>()
        var result: [Libbox.Connection] = []
        result.reserveCapacity(items.count)
        for conn in items {
            let stableID = conn.id.isEmpty
                ? "\(conn.network):\(conn.source):\(conn.destination):\(conn.createdAt)"
                : conn.id
            if seenIDs.insert(stableID).inserted {
                result.append(conn)
            }
        }
        result.sort { lhs, rhs in
            switch connectionSort {
            case .byDate:
                if lhs.createdAt != rhs.createdAt {
                    return lhs.createdAt > rhs.createdAt
                }
            case .byTraffic:
                let lt = lhs.uplink + lhs.downlink
                let rt = rhs.uplink + rhs.downlink
                if lt != rt {
                    return lt > rt
                }
                if lhs.createdAt != rhs.createdAt {
                    return lhs.createdAt > rhs.createdAt
                }
            case .byTrafficTotal:
                let lt = lhs.uplinkTotal + lhs.downlinkTotal
                let rt = rhs.uplinkTotal + rhs.downlinkTotal
                if lt != rt {
                    return lt > rt
                }
                if lhs.createdAt != rhs.createdAt {
                    return lhs.createdAt > rhs.createdAt
                }
            }
            return lhs.id < rhs.id
        }
        return result
    }

    private struct ProxyConnectionSample {
        let id: String
        let uplinkTotal: Int64
        let downlinkTotal: Int64
        let createdAtMs: Int64
    }

    private struct ConnectionObservationSnapshot {
        let activeNonDNSCount: Int
        let activeProxySamples: [ProxyConnectionSample]
        let observedDNS: [(domain: String, target: String, outbound: String, rule: String, timestamp: Date)]
    }

    private func extractObservations(_ message: Connections) -> ConnectionObservationSnapshot {
        let items = message.query(Int32(ConnectionStateAll), Int32(ConnectionSortByDate), "", 0).items
        var activeCount = 0
        var proxySamples: [ProxyConnectionSample] = []
        var dnsItems: [(domain: String, target: String, outbound: String, rule: String, timestamp: Date)] = []
        for conn in items {
            if conn.closedAt == 0 {
                let outboundType = conn.outboundType.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let outboundName = conn.outbound.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if outboundType != "dns" {
                    activeCount += 1
                }
                let isNonProxy = outboundType == "direct"
                    || outboundType == "block"
                    || outboundType == "dns"
                    || (outboundType.isEmpty && (outboundName == "direct" || outboundName == "block" || outboundName == "dns"))
                if !isNonProxy {
                    proxySamples.append(ProxyConnectionSample(
                        id: conn.id,
                        uplinkTotal: max(0, conn.uplinkTotal),
                        downlinkTotal: max(0, conn.downlinkTotal),
                        createdAtMs: conn.createdAt
                    ))
                }
            }
            let domain = conn.domain.trimmingCharacters(in: .whitespacesAndNewlines)
            if !domain.isEmpty {
                let target = Self.extractTargetAddress(from: conn.destination)
                let outbound = conn.outbound.isEmpty ? conn.outboundType : conn.outbound
                let createdAt = conn.createdAt > 0
                    ? Date(timeIntervalSince1970: Double(conn.createdAt) / 1000)
                    : Date()
                dnsItems.append((
                    domain: domain,
                    target: target,
                    outbound: outbound,
                    rule: conn.rule,
                    timestamp: createdAt
                ))
            }
        }
        return ConnectionObservationSnapshot(
            activeNonDNSCount: activeCount,
            activeProxySamples: proxySamples,
            observedDNS: dnsItems
        )
    }

    private func updateProxySpeeds(from samples: [ProxyConnectionSample]) {
        let now = Date()
        var nextTotals: [String: (uplinkTotal: Int64, downlinkTotal: Int64)] = [:]
        nextTotals.reserveCapacity(samples.count)

        guard hasInitialProxySpeedBaseline, let lastDate = lastProxySampleDate else {
            for sample in samples {
                nextTotals[sample.id] = (sample.uplinkTotal, sample.downlinkTotal)
            }
            lastProxyConnectionTotals = nextTotals
            lastProxySampleDate = now
            hasInitialProxySpeedBaseline = true
            proxyUplinkSpeed = 0
            proxyDownlinkSpeed = 0
            return
        }

        let elapsed = max(0.5, now.timeIntervalSince(lastDate))
        let newConnectionCutoff = lastDate.addingTimeInterval(-0.5)
        var deltaUplink: Int64 = 0
        var deltaDownlink: Int64 = 0

        for sample in samples {
            nextTotals[sample.id] = (sample.uplinkTotal, sample.downlinkTotal)
            if let previous = lastProxyConnectionTotals[sample.id] {
                deltaUplink += max(0, sample.uplinkTotal - previous.uplinkTotal)
                deltaDownlink += max(0, sample.downlinkTotal - previous.downlinkTotal)
            } else if sample.createdAtMs > 0 {
                let createdAt = Date(timeIntervalSince1970: Double(sample.createdAtMs) / 1000)
                if createdAt >= newConnectionCutoff {
                    deltaUplink += sample.uplinkTotal
                    deltaDownlink += sample.downlinkTotal
                }
            }
        }

        lastProxyConnectionTotals = nextTotals
        lastProxySampleDate = now
        proxyUplinkSpeed = Int64(Double(deltaUplink) / elapsed)
        proxyDownlinkSpeed = Int64(Double(deltaDownlink) / elapsed)
    }

    private static func extractTargetAddress(from destination: String) -> String {
        let trimmed = destination.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        if trimmed.hasPrefix("["), let closeIdx = trimmed.firstIndex(of: "]") {
            return String(trimmed[trimmed.index(after: trimmed.startIndex) ..< closeIdx])
        }
        if let lastColon = trimmed.lastIndex(of: ":") {
            let suffix = trimmed[trimmed.index(after: lastColon)...]
            if suffix.allSatisfy(\.isNumber) {
                return String(trimmed[..<lastColon])
            }
        }
        return trimmed
    }

    private func mergeObservedDNS(_ items: [(domain: String, target: String, outbound: String, rule: String, timestamp: Date)]) {
        guard !items.isEmpty else { return }
        for item in items {
            let key = item.domain.lowercased()
            if let existing = dnsCacheMap[key] {
                var targets = existing.targets
                if !item.target.isEmpty && !targets.contains(item.target) {
                    targets.insert(item.target, at: 0)
                    if targets.count > 6 {
                        targets = Array(targets.prefix(6))
                    }
                }
                let latestDate = max(existing.lastSeen, item.timestamp)
                let isNewObservation = item.timestamp > existing.lastSeen
                dnsCacheMap[key] = DNSCacheRecord(
                    domain: existing.domain,
                    targets: targets,
                    outbound: item.outbound.isEmpty ? existing.outbound : item.outbound,
                    rule: item.rule.isEmpty ? existing.rule : item.rule,
                    queryCount: existing.queryCount + (isNewObservation ? 1 : 0),
                    lastSeen: latestDate
                )
            } else {
                let targets = item.target.isEmpty ? [] : [item.target]
                dnsCacheMap[key] = DNSCacheRecord(
                    domain: item.domain,
                    targets: targets,
                    outbound: item.outbound,
                    rule: item.rule,
                    queryCount: 1,
                    lastSeen: item.timestamp
                )
            }
        }
        if dnsCacheMap.count > maxDNSCacheEntries {
            let sortedKeys = dnsCacheMap
                .sorted { $0.value.lastSeen > $1.value.lastSeen }
                .prefix(maxDNSCacheEntries)
                .map(\.key)
            let keepSet = Set(sortedKeys)
            dnsCacheMap = dnsCacheMap.filter { keepSet.contains($0.key) }
        }
        dnsCacheRecords = dnsCacheMap.values.sorted { $0.lastSeen > $1.lastSeen }
    }

    private func initializeConnectionFilterState() async {
        if initialStateFilter == nil {
            connectionStateFilter = await .init(rawValue: SharedPreferences.connectionStateFilter.get()) ?? .all
        }
        connectionSort = await .init(rawValue: SharedPreferences.connectionSort.get()) ?? .byDate
    }

    private nonisolated func connect0() async {
        if connectionType == .connections {
            await initializeConnectionFilterState()
        }

        let command: Int32
        switch connectionType {
        case .status:
            command = CommandStatus
        case .groups:
            command = CommandGroup
        case .log:
            command = CommandLog
        case .clashMode:
            command = CommandClashMode
        case .connections:
            command = CommandConnections
        }
        let clientOptions = CommandClientOptions(commands: [command], statusInterval: Int64(2 * NSEC_PER_SEC))
        guard let client = newCommandClient(clientHandler(self), clientOptions) else {
            return
        }
        do {
            for i in 0 ..< 10 {
                try await Task.sleep(nanoseconds: UInt64(Double(100 + (i * 50)) * Double(NSEC_PER_MSEC)))
                try Task.checkCancellation()
                do {
                    try client.connect()
                    await MainActor.run {
                        commandClient = client
                    }
                    return
                } catch {}
                try Task.checkCancellation()
            }
        } catch {
            try? client.disconnect()
        }
    }

    private final class clientHandler: CommandClientHandler, @unchecked Sendable {
        private weak var commandClient: CommandClient?

        init(_ commandClient: CommandClient) {
            self.commandClient = commandClient
        }

        func connected() {
            DispatchQueue.main.async { [weak self] in
                guard let commandClient = self?.commandClient else { return }
                if commandClient.connectionType == .log {
                    commandClient.logList = []
                } else if commandClient.connectionType == .connections {
                    commandClient.rawConnections?.close()
                    commandClient.rawConnections = newConnections()
                    commandClient.resetProxySpeedTracking(clearSpeed: false)
                }
                commandClient.isConnected = true
            }
        }

        func disconnected(_ message: String) {
            DispatchQueue.main.async { [weak self] in
                guard let commandClient = self?.commandClient else { return }
                commandClient.isConnected = false
                if commandClient.connectionType == .status {
                    commandClient.status = nil
                } else if commandClient.connectionType == .connections {
                    commandClient.activeConnectionCount = 0
                    commandClient.resetProxySpeedTracking()
                }
            }
            if !message.isEmpty {
                NSLog("client disconnected: \(message)")
            }
        }

        func setDefaultLogLevel(_: Int32) {}

        func clearLogs() {
            DispatchQueue.main.async { [weak self] in
                self?.commandClient?.logList.removeAll()
            }
        }

        func writeLogs(_ messageList: [Libbox.LogEntry]) {
            let incoming = messageList.compactMap { $0.message.isEmpty ? nil : $0.message }
            guard !incoming.isEmpty else {
                return
            }
            DispatchQueue.main.async { [weak self] in
                guard let commandClient = self?.commandClient else { return }
                commandClient.logList.append(contentsOf: incoming)
                let maxLines = max(0, commandClient.logMaxLines)
                let overflow = commandClient.logList.count - maxLines
                if overflow > 0 {
                    commandClient.logList.removeFirst(overflow)
                }
            }
        }

        func writeStatus(_ message: StatusMessage) {
            DispatchQueue.main.async { [weak self] in
                self?.commandClient?.status = message
            }
        }

        func writeGroups(_ groups: [Libbox.OutboundGroup]) {
            DispatchQueue.main.async { [weak self] in
                self?.commandClient?.groups = groups
            }
        }

        func writeOutbounds(_: [Libbox.OutboundGroupItem]) {}

        func initializeClashMode(_ modeList: [String], _ currentMode: String) {
            DispatchQueue.main.async { [weak self] in
                guard let commandClient = self?.commandClient else { return }
                commandClient.clashModeList = modeList
                commandClient.clashMode = currentMode
            }
        }

        func updateClashMode(_ newMode: String) {
            DispatchQueue.main.async { [weak self] in
                self?.commandClient?.clashMode = newMode
            }
        }

        func writeConnectionEvents(_ events: ConnectionEvents?) {
            guard let events else {
                return
            }
            DispatchQueue.main.async { [weak self] in
                guard let commandClient = self?.commandClient else { return }
                guard let container = commandClient.rawConnections ?? newConnections() else {
                    return
                }
                container.applyEvents(events)
                let observations = commandClient.extractObservations(container)
                let connections = commandClient.filterConnections(container)
                commandClient.rawConnections = container
                commandClient.activeConnectionCount = observations.activeNonDNSCount
                commandClient.updateProxySpeeds(from: observations.activeProxySamples)
                commandClient.mergeObservedDNS(observations.observedDNS)
                commandClient.connections = connections
            }
        }
    }
}

public enum ConnectionStateFilter: Int, CaseIterable, Identifiable {
    public var id: Self {
        self
    }

    case all
    case active
    case closed
}

public extension ConnectionStateFilter {
    var name: String {
        switch self {
        case .all:
            return NSLocalizedString("All", comment: "")
        case .active:
            return NSLocalizedString("Active", comment: "")
        case .closed:
            return NSLocalizedString("Closed", comment: "")
        }
    }
}

public enum ConnectionSort: Int, CaseIterable, Identifiable {
    public var id: Self {
        self
    }

    case byDate
    case byTraffic
    case byTrafficTotal
}

public extension ConnectionSort {
    var name: String {
        switch self {
        case .byDate:
            return NSLocalizedString("Date", comment: "")
        case .byTraffic:
            return NSLocalizedString("Traffic", comment: "")
        case .byTrafficTotal:
            return NSLocalizedString("Traffic Total", comment: "")
        }
    }
}
