import Foundation
import Libbox
#if canImport(UIKit)
    import UIKit
#endif

public struct DNSCacheRecord: Identifiable, Hashable {
    public var id: String { domain }
    public let domain: String
    public let targets: [String]
    public let outbound: String
    public let rule: String
    public let queryCount: Int
    public let lastSeen: Date
}

public struct LogLineItem: Identifiable, Equatable, Sendable {
    public let id: UInt64
    public let level: Int32
    public let text: String

    public init(id: UInt64, level: Int32 = 4, text: String) {
        self.id = id
        self.level = level
        self.text = text
    }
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
    private let trackObservedDNS: Bool
    private var commandClient: Libbox.CommandClient?
    private var connectTask: Task<Void, Error>?
    private let processingQueue = DispatchQueue(label: "com.zsheep.box.command-client.processing", qos: .utility)

    @Published public var isConnected: Bool
    @Published public var status: StatusMessage?
    @Published public var groups: [Libbox.OutboundGroup]?
    @Published public var logList: [LogLineItem]
    @Published public var clashModeList: [String]
    @Published public var clashMode: String

    @Published public var connectionStateFilter = ConnectionStateFilter.all {
        didSet {
            let value = connectionStateFilter
            processingQueue.async { [weak self] in
                self?.workerStateFilter = value
            }
        }
    }
    @Published public var connectionSort = ConnectionSort.byDate {
        didSet {
            let value = connectionSort
            processingQueue.async { [weak self] in
                self?.workerSort = value
            }
        }
    }
    @Published public var connections: [Libbox.Connection]?
    @Published public var activeConnectionCount: Int = 0
    @Published public var proxyUplinkSpeed: Int64 = 0
    @Published public var proxyDownlinkSpeed: Int64 = 0
    @Published public var dnsCacheRecords: [DNSCacheRecord] = []
    @Published public var observedDNSDomainCount: Int = 0
    public private(set) var isConnectionsDetailRequested = false
    public private(set) var isDNSCacheDetailRequested = false
    public var hasActiveDetailConsumer: Bool {
        isConnectionsDetailRequested || isDNSCacheDetailRequested
    }

    // State below is accessed strictly on processingQueue.
    private var workerRawConnections: Connections?
    private var workerStateFilter = ConnectionStateFilter.all
    private var workerSort = ConnectionSort.byDate
    private var workerConnectionsDetailActive = false
    private var dnsCacheMap: [String: DNSCacheRecord] = [:]
    private let maxDNSCacheEntries = 500
    private var isDNSCacheDetailActive = false
    private var dnsCacheDirty = false
    private var lastDNSFlushTime: TimeInterval = 0
    private var hasInitialProxySpeedBaseline = false
    private var proxyTotalsCurrent: [String: (uplinkTotal: Int64, downlinkTotal: Int64)] = [:]
    private var proxyTotalsScratch: [String: (uplinkTotal: Int64, downlinkTotal: Int64)] = [:]
    private var lastProxySampleTime: TimeInterval = 0
    private var logRingBuffer: [LogLineItem] = []
    private var nextLogSequence: UInt64 = 1
    private var logGeneration: UInt64 = 0
    private var lastLogFlushTime: TimeInterval = 0
    private var pendingLogFlushWorkItem: DispatchWorkItem?
    private var pendingDisconnectWorkItem: DispatchWorkItem?
    #if canImport(UIKit)
        private var memoryWarningObserver: NSObjectProtocol?
    #endif
    private static let logEmitThrottleInterval: TimeInterval = 0.15

    private static let ansiEscapeRegex: NSRegularExpression? = try? NSRegularExpression(
        pattern: "\u{001B}\\[[0-9;]*[A-Za-z]"
    )

    public init(
        _ connectionType: ConnectionType,
        logMaxLines: Int = 200,
        initialStateFilter: ConnectionStateFilter? = nil,
        trackObservedDNS: Bool = false,
        connectionsDetailActive: Bool = false
    ) {
        self.connectionType = connectionType
        self.logMaxLines = max(1, logMaxLines)
        workerConnectionsDetailActive = connectionsDetailActive
        self.initialStateFilter = initialStateFilter
        self.trackObservedDNS = trackObservedDNS
        logList = []
        clashModeList = []
        clashMode = ""
        isConnected = false
        if let initialStateFilter {
            connectionStateFilter = initialStateFilter
            workerStateFilter = initialStateFilter
        }
        #if canImport(UIKit)
            memoryWarningObserver = NotificationCenter.default.addObserver(
                forName: UIApplication.didReceiveMemoryWarningNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                self?.handleMemoryWarning()
            }
        #endif
    }

    deinit {
        #if canImport(UIKit)
            if let memoryWarningObserver {
                NotificationCenter.default.removeObserver(memoryWarningObserver)
            }
        #endif
    }

    #if canImport(UIKit)
        private func handleMemoryWarning() {
            if connectionType == .log {
                clearLocalLogs()
            } else if connectionType == .connections {
                clearObservedDNSCache()
                if !isConnectionsDetailRequested {
                    processingQueue.async { [weak self] in
                        self?.workerRawConnections = nil
                    }
                    connections = nil
                }
            }
        }
    #endif

    public func connect() {
        cancelScheduledDisconnect()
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

    public func scheduleDisconnectIfIdle(after delay: TimeInterval = 0.25) {
        cancelScheduledDisconnect()
        guard !hasActiveDetailConsumer else { return }
        let workItem = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.pendingDisconnectWorkItem = nil
            guard !self.hasActiveDetailConsumer else { return }
            self.disconnect(clearState: false)
        }
        pendingDisconnectWorkItem = workItem
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: workItem)
    }

    public func cancelScheduledDisconnect() {
        pendingDisconnectWorkItem?.cancel()
        pendingDisconnectWorkItem = nil
    }

    public func disconnect(clearState: Bool = false) {
        cancelScheduledDisconnect()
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
            processingQueue.async { [weak self] in
                guard let self else { return }
                if clearState {
                    self.workerRawConnections = nil
                }
                self.resetProxySpeedTrackingOnQueue()
            }
            if clearState {
                activeConnectionCount = 0
                connections = nil
                proxyUplinkSpeed = 0
                proxyDownlinkSpeed = 0
            }
        } else if connectionType == .log, clearState {
            processingQueue.async { [weak self] in
                guard let self else { return }
                self.pendingLogFlushWorkItem?.cancel()
                self.pendingLogFlushWorkItem = nil
                self.logGeneration &+= 1
                self.lastLogFlushTime = 0
                self.logRingBuffer.removeAll(keepingCapacity: false)
            }
            logList = []
        }
    }

    private func resetProxySpeedTrackingOnQueue() {
        hasInitialProxySpeedBaseline = false
        proxyTotalsCurrent.removeAll(keepingCapacity: true)
        proxyTotalsScratch.removeAll(keepingCapacity: true)
        lastProxySampleTime = 0
    }

    public func clearLocalLogs() {
        processingQueue.async { [weak self] in
            guard let self else { return }
            self.pendingLogFlushWorkItem?.cancel()
            self.pendingLogFlushWorkItem = nil
            self.logGeneration &+= 1
            self.lastLogFlushTime = 0
            self.logRingBuffer.removeAll(keepingCapacity: true)
            DispatchQueue.main.async { [weak self] in
                self?.logList = []
            }
        }
    }

    public func setConnectionsDetailActive(_ active: Bool) {
        if active {
            cancelScheduledDisconnect()
        }
        isConnectionsDetailRequested = active
        let state = connectionStateFilter
        let sort = connectionSort
        processingQueue.async { [weak self] in
            guard let self else { return }
            self.workerConnectionsDetailActive = active
            self.workerStateFilter = state
            self.workerSort = sort
            guard active, let message = self.workerRawConnections else {
                return
            }
            let items = message.query(Int32(ConnectionStateAll), Int32(ConnectionSortByDate), "", 0).items
            let filtered = Self.buildFilteredConnections(from: items, stateFilter: state, sort: sort)
            DispatchQueue.main.async { [weak self] in
                self?.connections = filtered
            }
        }
    }

    public func setDNSCacheDetailActive(_ active: Bool) {
        if active {
            cancelScheduledDisconnect()
        }
        isDNSCacheDetailRequested = active
        processingQueue.async { [weak self] in
            guard let self else { return }
            self.isDNSCacheDetailActive = active
            guard active else {
                DispatchQueue.main.async { [weak self] in
                    guard let self, !self.isDNSCacheDetailRequested else { return }
                    self.dnsCacheRecords = []
                }
                return
            }
            let sorted = self.dnsCacheMap.values.sorted { $0.lastSeen > $1.lastSeen }
            self.dnsCacheDirty = false
            self.lastDNSFlushTime = CFAbsoluteTimeGetCurrent()
            let count = self.dnsCacheMap.count
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.observedDNSDomainCount = count
                self.dnsCacheRecords = sorted
            }
        }
    }

    public func clearObservedDNSCache() {
        processingQueue.async { [weak self] in
            guard let self else { return }
            self.dnsCacheMap.removeAll(keepingCapacity: false)
            self.dnsCacheDirty = false
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.observedDNSDomainCount = 0
                self.dnsCacheRecords = []
            }
        }
    }

    public func filterConnectionsNow() {
        let state = connectionStateFilter
        let sort = connectionSort
        processingQueue.async { [weak self] in
            guard let self else { return }
            self.workerStateFilter = state
            self.workerSort = sort
            guard self.workerConnectionsDetailActive, let message = self.workerRawConnections else {
                return
            }
            let items = message.query(Int32(ConnectionStateAll), Int32(ConnectionSortByDate), "", 0).items
            let filtered = Self.buildFilteredConnections(from: items, stateFilter: state, sort: sort)
            DispatchQueue.main.async { [weak self] in
                self?.connections = filtered
            }
        }
    }

    private static func buildFilteredConnections(
        from items: [Libbox.Connection],
        stateFilter: ConnectionStateFilter,
        sort: ConnectionSort
    ) -> [Libbox.Connection] {
        var seenIDs = Set<String>()
        seenIDs.reserveCapacity(items.count)
        var result: [Libbox.Connection] = []
        result.reserveCapacity(items.count)

        for conn in items {
            switch stateFilter {
            case .all:
                break
            case .active:
                if conn.closedAt != 0 { continue }
            case .closed:
                if conn.closedAt == 0 { continue }
            }
            let stableID = conn.id.isEmpty
                ? "\(conn.network):\(conn.source):\(conn.destination):\(conn.createdAt)"
                : conn.id
            if seenIDs.insert(stableID).inserted {
                result.append(conn)
            }
        }

        result.sort { lhs, rhs in
            switch sort {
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

    private struct ObservedDNSItem {
        let domain: String
        let target: String
        let outbound: String
        let rule: String
        let timestampSeconds: TimeInterval
    }

    private func processConnectionsOnQueue(_ container: Connections) {
        let items = container.query(Int32(ConnectionStateAll), Int32(ConnectionSortByDate), "", 0).items
        let nowAbs = CFAbsoluteTimeGetCurrent()
        let nowUnix = Date().timeIntervalSince1970
        let shouldTrackDNS = trackObservedDNS
        let shouldBuildList = workerConnectionsDetailActive

        var activeCount = 0
        var proxySamples: [ProxyConnectionSample] = []
        proxySamples.reserveCapacity(items.count)
        var dnsItems: [ObservedDNSItem] = []
        if shouldTrackDNS {
            dnsItems.reserveCapacity(items.count)
        }

        var seenIDs = Set<String>()
        var filtered: [Libbox.Connection]?
        if shouldBuildList {
            seenIDs.reserveCapacity(items.count)
            var list: [Libbox.Connection] = []
            list.reserveCapacity(items.count)
            filtered = list
        }

        let stateFilter = workerStateFilter
        let sort = workerSort

        for conn in items {
            let isClosed = conn.closedAt != 0
            if !isClosed {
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

            if shouldTrackDNS {
                let domain = conn.domain.trimmingCharacters(in: .whitespacesAndNewlines)
                if !domain.isEmpty {
                    let target = Self.extractTargetAddress(from: conn.destination)
                    let outbound = conn.outbound.isEmpty ? conn.outboundType : conn.outbound
                    let ts = conn.createdAt > 0 ? (Double(conn.createdAt) / 1000.0) : nowUnix
                    dnsItems.append(ObservedDNSItem(
                        domain: domain,
                        target: target,
                        outbound: outbound,
                        rule: conn.rule,
                        timestampSeconds: ts
                    ))
                }
            }

            if shouldBuildList {
                let matchesState: Bool
                switch stateFilter {
                case .all:
                    matchesState = true
                case .active:
                    matchesState = !isClosed
                case .closed:
                    matchesState = isClosed
                }
                if matchesState {
                    let stableID = conn.id.isEmpty
                        ? "\(conn.network):\(conn.source):\(conn.destination):\(conn.createdAt)"
                        : conn.id
                    if seenIDs.insert(stableID).inserted {
                        filtered?.append(conn)
                    }
                }
            }
        }

        if var list = filtered {
            list.sort { lhs, rhs in
                switch sort {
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
            filtered = list
        }

        let (upSpeed, downSpeed) = updateProxySpeedsOnQueue(from: proxySamples, nowAbs: nowAbs, nowUnix: nowUnix)

        var emittedDNSCache: [DNSCacheRecord]?
        var emittedDNSCount: Int?
        if shouldTrackDNS {
            if !dnsItems.isEmpty {
                mergeObservedDNSOnQueue(dnsItems)
            }
            emittedDNSCount = dnsCacheMap.count
            if isDNSCacheDetailActive, dnsCacheDirty, nowAbs - lastDNSFlushTime >= 1.5 {
                emittedDNSCache = dnsCacheMap.values.sorted { $0.lastSeen > $1.lastSeen }
                dnsCacheDirty = false
                lastDNSFlushTime = nowAbs
            }
        }

        let emittedConnections = filtered
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.activeConnectionCount = activeCount
            self.proxyUplinkSpeed = upSpeed
            self.proxyDownlinkSpeed = downSpeed
            if let emittedConnections {
                self.connections = emittedConnections
            }
            if let emittedDNSCount, self.observedDNSDomainCount != emittedDNSCount {
                self.observedDNSDomainCount = emittedDNSCount
            }
            if let emittedDNSCache {
                self.dnsCacheRecords = emittedDNSCache
            }
        }
    }

    private func updateProxySpeedsOnQueue(
        from samples: [ProxyConnectionSample],
        nowAbs: TimeInterval,
        nowUnix: TimeInterval
    ) -> (Int64, Int64) {
        proxyTotalsScratch.removeAll(keepingCapacity: true)

        guard hasInitialProxySpeedBaseline, lastProxySampleTime > 0 else {
            for sample in samples {
                proxyTotalsScratch[sample.id] = (sample.uplinkTotal, sample.downlinkTotal)
            }
            swap(&proxyTotalsCurrent, &proxyTotalsScratch)
            proxyTotalsScratch.removeAll(keepingCapacity: true)
            lastProxySampleTime = nowAbs
            hasInitialProxySpeedBaseline = true
            return (0, 0)
        }

        let elapsed = max(0.5, nowAbs - lastProxySampleTime)
        let newConnectionCutoffUnix = nowUnix - elapsed - 0.5
        var deltaUplink: Int64 = 0
        var deltaDownlink: Int64 = 0

        for sample in samples {
            proxyTotalsScratch[sample.id] = (sample.uplinkTotal, sample.downlinkTotal)
            if let previous = proxyTotalsCurrent[sample.id] {
                deltaUplink += max(0, sample.uplinkTotal - previous.uplinkTotal)
                deltaDownlink += max(0, sample.downlinkTotal - previous.downlinkTotal)
            } else if sample.createdAtMs > 0 {
                let createdAtUnix = Double(sample.createdAtMs) / 1000.0
                if createdAtUnix >= newConnectionCutoffUnix {
                    deltaUplink += sample.uplinkTotal
                    deltaDownlink += sample.downlinkTotal
                }
            }
        }

        swap(&proxyTotalsCurrent, &proxyTotalsScratch)
        proxyTotalsScratch.removeAll(keepingCapacity: true)
        lastProxySampleTime = nowAbs
        return (Int64(Double(deltaUplink) / elapsed), Int64(Double(deltaDownlink) / elapsed))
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

    private func mergeObservedDNSOnQueue(_ items: [ObservedDNSItem]) {
        for item in items {
            let key = item.domain.lowercased()
            let itemDate = Date(timeIntervalSince1970: item.timestampSeconds)
            if let existing = dnsCacheMap[key] {
                var targets = existing.targets
                var targetChanged = false
                if !item.target.isEmpty && !targets.contains(item.target) {
                    targets.insert(item.target, at: 0)
                    if targets.count > 6 {
                        targets = Array(targets.prefix(6))
                    }
                    targetChanged = true
                }
                let isNewObservation = itemDate > existing.lastSeen
                let nextOutbound = item.outbound.isEmpty ? existing.outbound : item.outbound
                let nextRule = item.rule.isEmpty ? existing.rule : item.rule
                let outboundChanged = nextOutbound != existing.outbound
                let ruleChanged = nextRule != existing.rule
                if targetChanged || isNewObservation || outboundChanged || ruleChanged {
                    dnsCacheMap[key] = DNSCacheRecord(
                        domain: existing.domain,
                        targets: targets,
                        outbound: nextOutbound,
                        rule: nextRule,
                        queryCount: existing.queryCount + (isNewObservation ? 1 : 0),
                        lastSeen: isNewObservation ? itemDate : existing.lastSeen
                    )
                    dnsCacheDirty = true
                }
            } else {
                let targets = item.target.isEmpty ? [] : [item.target]
                dnsCacheMap[key] = DNSCacheRecord(
                    domain: item.domain,
                    targets: targets,
                    outbound: item.outbound,
                    rule: item.rule,
                    queryCount: 1,
                    lastSeen: itemDate
                )
                dnsCacheDirty = true
            }
        }
        if dnsCacheMap.count > maxDNSCacheEntries {
            let sortedKeys = dnsCacheMap
                .sorted { $0.value.lastSeen > $1.value.lastSeen }
                .prefix(maxDNSCacheEntries)
                .map(\.key)
            let keepSet = Set(sortedKeys)
            dnsCacheMap = dnsCacheMap.filter { keepSet.contains($0.key) }
            dnsCacheDirty = true
        }
    }

    private static func stripANSI(_ raw: String) -> String {
        guard raw.contains("\u{001B}"), let regex = ansiEscapeRegex else {
            return raw
        }
        let range = NSRange(raw.startIndex ..< raw.endIndex, in: raw)
        return regex.stringByReplacingMatches(in: raw, options: [], range: range, withTemplate: "")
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
            guard let commandClient else { return }
            if commandClient.connectionType == .log {
                commandClient.processingQueue.async { [weak commandClient] in
                    guard let commandClient else { return }
                    commandClient.pendingLogFlushWorkItem?.cancel()
                    commandClient.pendingLogFlushWorkItem = nil
                    commandClient.logGeneration &+= 1
                    commandClient.lastLogFlushTime = 0
                    commandClient.logRingBuffer.removeAll(keepingCapacity: true)
                    DispatchQueue.main.async { [weak commandClient] in
                        guard let commandClient else { return }
                        commandClient.logList = []
                        commandClient.isConnected = true
                    }
                }
            } else if commandClient.connectionType == .connections {
                commandClient.processingQueue.async { [weak commandClient] in
                    guard let commandClient else { return }
                    commandClient.workerRawConnections = newConnections()
                    commandClient.resetProxySpeedTrackingOnQueue()
                    DispatchQueue.main.async { [weak commandClient] in
                        guard let commandClient else { return }
                        commandClient.isConnected = true
                    }
                }
            } else {
                DispatchQueue.main.async { [weak commandClient] in
                    commandClient?.isConnected = true
                }
            }
        }

        func disconnected(_ message: String) {
            guard let commandClient else { return }
            if commandClient.connectionType == .connections {
                commandClient.processingQueue.async { [weak commandClient] in
                    guard let commandClient else { return }
                    commandClient.resetProxySpeedTrackingOnQueue()
                }
            }
            DispatchQueue.main.async { [weak commandClient] in
                guard let commandClient else { return }
                commandClient.isConnected = false
                if commandClient.connectionType == .status {
                    commandClient.status = nil
                } else if commandClient.connectionType == .connections {
                    commandClient.activeConnectionCount = 0
                    commandClient.proxyUplinkSpeed = 0
                    commandClient.proxyDownlinkSpeed = 0
                }
            }
            if !message.isEmpty {
                NSLog("client disconnected: \(message)")
            }
        }

        func setDefaultLogLevel(_: Int32) {}

        func clearLogs() {
            commandClient?.clearLocalLogs()
        }

        func writeLogs(_ messageList: [Libbox.LogEntry]) {
            guard let commandClient, !messageList.isEmpty else { return }
            let rawEntries: [(level: Int32, message: String)] = messageList.compactMap { entry in
                guard !entry.message.isEmpty else { return nil }
                return (entry.level, entry.message)
            }
            guard !rawEntries.isEmpty else { return }

            commandClient.processingQueue.async { [weak commandClient] in
                guard let commandClient else { return }
                let maxLines = commandClient.logMaxLines
                for entry in rawEntries {
                    let cleanText = CommandClient.stripANSI(entry.message)
                    let seq = commandClient.nextLogSequence
                    commandClient.nextLogSequence &+= 1
                    commandClient.logRingBuffer.append(
                        LogLineItem(id: seq, level: entry.level, text: cleanText)
                    )
                }
                let overflow = commandClient.logRingBuffer.count - maxLines
                if overflow > 0 {
                    commandClient.logRingBuffer.removeFirst(overflow)
                }
                let now = CFAbsoluteTimeGetCurrent()
                if now - commandClient.lastLogFlushTime >= CommandClient.logEmitThrottleInterval {
                    commandClient.lastLogFlushTime = now
                    commandClient.pendingLogFlushWorkItem?.cancel()
                    commandClient.pendingLogFlushWorkItem = nil
                    let snapshot = commandClient.logRingBuffer
                    DispatchQueue.main.async { [weak commandClient] in
                        commandClient?.logList = snapshot
                    }
                } else if commandClient.pendingLogFlushWorkItem == nil {
                    let expectedGen = commandClient.logGeneration
                    let workItem = DispatchWorkItem { [weak commandClient] in
                        guard let commandClient else { return }
                        commandClient.pendingLogFlushWorkItem = nil
                        guard commandClient.logGeneration == expectedGen else { return }
                        commandClient.lastLogFlushTime = CFAbsoluteTimeGetCurrent()
                        let snapshot = commandClient.logRingBuffer
                        DispatchQueue.main.async { [weak commandClient] in
                            commandClient?.logList = snapshot
                        }
                    }
                    commandClient.pendingLogFlushWorkItem = workItem
                    commandClient.processingQueue.asyncAfter(
                        deadline: .now() + CommandClient.logEmitThrottleInterval,
                        execute: workItem
                    )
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
            guard let commandClient, let events else {
                return
            }
            commandClient.processingQueue.async { [weak commandClient] in
                guard let commandClient else { return }
                guard let container = commandClient.workerRawConnections ?? newConnections() else {
                    return
                }
                container.applyEvents(events)
                commandClient.workerRawConnections = container
                commandClient.processConnectionsOnQueue(container)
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
