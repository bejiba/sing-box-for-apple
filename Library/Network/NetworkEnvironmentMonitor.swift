import Darwin
import Foundation
import Network
import NetworkExtension
#if canImport(CoreWLAN)
    import CoreWLAN
#endif

/// Reads the physical default gateway directly from the Darwin XNU routing table
/// via `sysctl(CTL_NET, PF_ROUTE, 0, 0, NET_RT_DUMP, 0)`.
///
/// Important: iOS public SDK omits `<net/route.h>`, so the stable XNU ABI constants
/// and `rt_msghdr` prefix layout are declared explicitly below. Every pointer step
/// uses the exact 4-byte `SA_SIZE` alignment macro and strict bounds checks.
public enum DefaultGatewayReader {
    private enum RouteABI {
        static let netRTTempDump: Int32 = 1 // NET_RT_DUMP
        static let rtfGateway: Int32 = 0x2 // RTF_GATEWAY
        static let rtaDst: Int32 = 0x1 // RTA_DST
        static let rtaGateway: Int32 = 0x2 // RTA_GATEWAY
        static let rtaNetmask: Int32 = 0x4 // RTA_NETMASK
        static let rtmHeaderMinSize = 92 // sizeof(struct rt_msghdr) on Darwin 64-bit
    }

    /// Reads the default gateway IP string for the specified physical interface name (e.g. `en0`).
    /// Returns `nil` for virtual `utun` interfaces or when no default gateway exists.
    public static func readGateway(forInterface interfaceName: String?) -> String? {
        guard let interfaceName, !interfaceName.isEmpty else {
            return nil
        }
        if interfaceName.hasPrefix("utun") || interfaceName.hasPrefix("ipsec") || interfaceName.hasPrefix("ppp") {
            return nil
        }
        let targetIndex = if_nametoindex(interfaceName)
        guard targetIndex != 0 else {
            return nil
        }
        return readGatewayTable(targetIndex: targetIndex)[targetIndex]
    }

    /// Reads default gateway IP strings for all physical interfaces in a single `sysctl(NET_RT_DUMP)` pass.
    public static func readAllGateways() -> [String: String] {
        let byIndex = readGatewayTable(targetIndex: nil)
        guard !byIndex.isEmpty else {
            return [:]
        }
        var result: [String: String] = [:]
        result.reserveCapacity(byIndex.count)
        var nameBuf = [CChar](repeating: 0, count: Int(IF_NAMESIZE))
        for (index, gateway) in byIndex {
            guard if_indextoname(index, &nameBuf) != nil else {
                continue
            }
            let name = String(cString: nameBuf)
            if name.isEmpty || name.hasPrefix("utun") || name.hasPrefix("ipsec") || name.hasPrefix("ppp") {
                continue
            }
            result[name] = gateway
        }
        return result
    }

    private static func readGatewayTable(targetIndex: UInt32?) -> [UInt32: String] {
        var mib: [Int32] = [CTL_NET, PF_ROUTE, 0, 0, RouteABI.netRTTempDump, 0]
        var length = 0
        var buffer: [UInt8] = []
        var succeeded = false
        for _ in 0 ..< 3 {
            length = 0
            guard sysctl(&mib, UInt32(mib.count), nil, &length, nil, 0) == 0, length > 0 else {
                return [:]
            }
            buffer = [UInt8](repeating: 0, count: length)
            let status = buffer.withUnsafeMutableBytes { rawBuf -> Int32 in
                sysctl(&mib, UInt32(mib.count), rawBuf.baseAddress, &length, nil, 0)
            }
            if status == 0, length > 0 {
                succeeded = true
                break
            }
            if errno != ENOMEM {
                return [:]
            }
        }
        guard succeeded else {
            return [:]
        }

        var ipv4Gateways: [UInt32: String] = [:]
        var ipv6Gateways: [UInt32: String] = [:]

        buffer.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress else {
                return
            }
            let totalBytes = min(length, rawBuf.count)
            var offset = 0

            while offset + RouteABI.rtmHeaderMinSize <= totalBytes {
                let msgPtr = base.advanced(by: offset)
                // struct rt_msghdr prefix layout (Darwin XNU):
                // 0: u_short rtm_msglen
                // 2: u_char  rtm_version
                // 3: u_char  rtm_type
                // 4: u_short rtm_index
                // 8: int     rtm_flags
                // 12: int    rtm_addrs
                let msgLen = Int(readUnaligned(msgPtr, fromByteOffset: 0, as: UInt16.self))
                guard msgLen >= RouteABI.rtmHeaderMinSize, offset + msgLen <= totalBytes else {
                    break
                }
                let rtmIndex = UInt32(readUnaligned(msgPtr, fromByteOffset: 4, as: UInt16.self))
                let rtmFlags = readUnaligned(msgPtr, fromByteOffset: 8, as: Int32.self)
                let rtmAddrs = readUnaligned(msgPtr, fromByteOffset: 12, as: Int32.self)

                let nextOffset = offset + msgLen
                defer { offset = nextOffset }

                if let targetIndex, rtmIndex != targetIndex {
                    continue
                }
                guard rtmIndex != 0 else {
                    continue
                }
                guard (rtmFlags & RouteABI.rtfGateway) != 0 else {
                    continue
                }
                guard (rtmAddrs & (RouteABI.rtaDst | RouteABI.rtaGateway | RouteABI.rtaNetmask)) ==
                    (RouteABI.rtaDst | RouteABI.rtaGateway | RouteABI.rtaNetmask)
                else {
                    continue
                }

                var saOffset = offset + RouteABI.rtmHeaderMinSize
                var dstIsDefault = false
                var maskIsDefault = false
                var dstFamily: sa_family_t = 0
                var gatewayCandidate: String?
                var gatewayFamily: sa_family_t = 0

                for bitIndex in 0 ..< 3 {
                    let bit = Int32(1 << bitIndex)
                    guard (rtmAddrs & bit) != 0 else {
                        continue
                    }
                    guard saOffset + 2 <= nextOffset else {
                        break
                    }
                    let saPtr = base.advanced(by: saOffset)
                    let saLen = Int(readUnaligned(saPtr, fromByteOffset: 0, as: UInt8.self))
                    let saFamily = readUnaligned(saPtr, fromByteOffset: 1, as: UInt8.self)
                    let step = alignedSockAddrSize(saLen)
                    guard saOffset + step <= nextOffset else {
                        break
                    }

                    if bit == RouteABI.rtaDst {
                        dstFamily = saFamily
                        dstIsDefault = isUnspecifiedAddress(ptr: saPtr, length: step, family: saFamily)
                    } else if bit == RouteABI.rtaGateway {
                        gatewayFamily = saFamily
                        gatewayCandidate = formatAddress(ptr: saPtr, length: step, family: saFamily)
                    } else if bit == RouteABI.rtaNetmask {
                        maskIsDefault = isUnspecifiedMask(ptr: saPtr, rawLen: saLen, length: step, family: saFamily)
                    }

                    saOffset += step
                }

                if dstIsDefault && maskIsDefault, let gatewayCandidate, !gatewayCandidate.isEmpty {
                    if dstFamily == sa_family_t(AF_INET) && gatewayFamily == sa_family_t(AF_INET) {
                        ipv4Gateways[rtmIndex] = gatewayCandidate
                    } else if dstFamily == sa_family_t(AF_INET6) && gatewayFamily == sa_family_t(AF_INET6) && ipv6Gateways[rtmIndex] == nil {
                        ipv6Gateways[rtmIndex] = gatewayCandidate
                    }
                }
            }
        }

        var combined = ipv6Gateways
        for (index, gateway) in ipv4Gateways {
            combined[index] = gateway
        }
        return combined
    }

    /// Exact Darwin XNU 4-byte `SA_SIZE` alignment macro:
    /// `len > 0 ? (1 + ((len - 1) | (sizeof(uint32_t) - 1))) : sizeof(uint32_t)`
    private static func alignedSockAddrSize(_ saLen: Int) -> Int {
        let align = MemoryLayout<UInt32>.size
        if saLen == 0 {
            return align
        }
        return 1 + ((saLen - 1) | (align - 1))
    }

    private static func readUnaligned<T: FixedWidthInteger>(_ ptr: UnsafeRawPointer, fromByteOffset offset: Int, as _: T.Type) -> T {
        var value: T = 0
        withUnsafeMutableBytes(of: &value) { buffer in
            if let dst = buffer.baseAddress {
                memcpy(dst, ptr.advanced(by: offset), MemoryLayout<T>.size)
            }
        }
        return value
    }

    private static func isUnspecifiedAddress(ptr: UnsafeRawPointer, length: Int, family: UInt8) -> Bool {
        if family == UInt8(AF_INET) {
            guard length >= 8 else { return false }
            let addr = readUnaligned(ptr, fromByteOffset: 4, as: UInt32.self)
            return addr == 0
        } else if family == UInt8(AF_INET6) {
            guard length >= 24 else { return false }
            for i in 8 ..< 24 {
                if readUnaligned(ptr, fromByteOffset: i, as: UInt8.self) != 0 {
                    return false
                }
            }
            return true
        }
        return false
    }

    private static func isUnspecifiedMask(ptr: UnsafeRawPointer, rawLen: Int, length: Int, family: UInt8) -> Bool {
        // Darwin commonly encodes a /0 default netmask as sa_len == 0.
        if rawLen == 0 {
            return true
        }
        if family == 0 || family == UInt8(AF_INET) {
            let maxCheck = min(rawLen, length)
            for i in 4 ..< maxCheck {
                if readUnaligned(ptr, fromByteOffset: i, as: UInt8.self) != 0 {
                    return false
                }
            }
            return true
        } else if family == UInt8(AF_INET6) {
            let maxCheck = min(rawLen, length)
            for i in 8 ..< maxCheck {
                if readUnaligned(ptr, fromByteOffset: i, as: UInt8.self) != 0 {
                    return false
                }
            }
            return true
        }
        return false
    }

    private static func formatAddress(ptr: UnsafeRawPointer, length: Int, family: UInt8) -> String? {
        if family == UInt8(AF_INET) {
            guard length >= 8 else { return nil }
            var addr = in_addr()
            memcpy(&addr, ptr.advanced(by: 4), MemoryLayout<in_addr>.size)
            var buffer = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            guard inet_ntop(AF_INET, &addr, &buffer, socklen_t(INET_ADDRSTRLEN)) != nil else {
                return nil
            }
            return String(cString: buffer)
        } else if family == UInt8(AF_INET6) {
            guard length >= 24 else { return nil }
            var addr6 = in6_addr()
            memcpy(&addr6, ptr.advanced(by: 8), MemoryLayout<in6_addr>.size)
            var buffer = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
            guard inet_ntop(AF_INET6, &addr6, &buffer, socklen_t(INET6_ADDRSTRLEN)) != nil else {
                return nil
            }
            return String(cString: buffer)
        }
        return nil
    }
}

/// Lightweight single-instance network environment monitor designed for iOS's strict
/// 50MB PacketTunnelProvider memory budget. Reuses one `NWPathMonitor` and one serial
/// `DispatchQueue` with a configurable debounce (default 400ms).
public final class NetworkEnvironmentMonitor {
    public typealias SnapshotHandler = (NetworkEnvironmentSnapshot) -> Void

    private let queue = DispatchQueue(label: "com.zsheep.box.subnet.monitor", qos: .utility)
    private let debounceInterval: TimeInterval
    private weak var externalPathProvider: (any NetworkPathProviding)?
    private var monitor: NWPathMonitor?
    private var pendingWorkItem: DispatchWorkItem?
    private var evaluationTask: Task<Void, Never>?
    private var evaluationGeneration: UInt64 = 0
    private var onChange: SnapshotHandler?
    private var lastPath: Network.NWPath?
    private var isStarted = false

    public init(debounceMilliseconds: Int = 400, externalPathProvider: (any NetworkPathProviding)? = nil) {
        debounceInterval = Double(max(debounceMilliseconds, 100)) / 1000.0
        self.externalPathProvider = externalPathProvider
    }

    deinit {
        pendingWorkItem?.cancel()
        pendingWorkItem = nil
        evaluationTask?.cancel()
        evaluationTask = nil
        externalPathProvider?.setPathObserver(nil)
        monitor?.cancel()
        monitor = nil
        onChange = nil
        isStarted = false
    }

    public func start(onChange: @escaping SnapshotHandler) {
        queue.async { [weak self] in
            guard let self else { return }
            self.onChange = onChange
            guard !self.isStarted else { return }
            self.isStarted = true

            if let provider = self.externalPathProvider {
                provider.setPathObserver { [weak self] path in
                    self?.queue.async { [weak self] in
                        guard let self, self.isStarted else { return }
                        self.lastPath = path
                        self.scheduleEvaluation(for: path)
                    }
                }
                if let snapshot = provider.currentPathSnapshot() {
                    self.lastPath = snapshot
                    self.scheduleEvaluation(for: snapshot)
                }
                return
            }

            let pathMonitor = NWPathMonitor()
            pathMonitor.pathUpdateHandler = { [weak self] path in
                guard let self else { return }
                self.lastPath = path
                self.scheduleEvaluation(for: path)
            }
            self.monitor = pathMonitor
            pathMonitor.start(queue: self.queue)
        }
    }

    public func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.pendingWorkItem?.cancel()
            self.pendingWorkItem = nil
            self.evaluationGeneration &+= 1
            self.evaluationTask?.cancel()
            self.evaluationTask = nil
            self.externalPathProvider?.setPathObserver(nil)
            self.monitor?.cancel()
            self.monitor = nil
            self.onChange = nil
            self.isStarted = false
        }
    }

    /// Actively probes the current network environment without waiting for a path change event.
    public func probeCurrentSnapshot() async -> NetworkEnvironmentSnapshot {
        let currentPath: Network.NWPath? = await withCheckedContinuation { continuation in
            queue.async { [weak self] in
                if let cached = self?.lastPath ?? self?.externalPathProvider?.currentPathSnapshot() {
                    self?.lastPath = cached
                    continuation.resume(returning: cached)
                    return
                }
                let probe = NWPathMonitor()
                let probeQueue = DispatchQueue(label: "com.zsheep.box.subnet.probe", qos: .utility)
                let resumeLock = NSLock()
                var resumed = false
                let finish: (Network.NWPath?) -> Void = { path in
                    resumeLock.lock()
                    guard !resumed else {
                        resumeLock.unlock()
                        return
                    }
                    resumed = true
                    resumeLock.unlock()
                    probe.cancel()
                    continuation.resume(returning: path)
                }
                probe.pathUpdateHandler = { path in
                    finish(path)
                }
                probe.start(queue: probeQueue)
                probeQueue.asyncAfter(deadline: .now() + .seconds(2)) {
                    finish(nil)
                }
            }
        }
        guard let currentPath else {
            return NetworkEnvironmentSnapshot(type: .unknown, ssid: nil, bssid: nil, router: nil, interfaceName: nil)
        }
        return await buildSnapshot(from: currentPath)
    }

    private func scheduleEvaluation(for path: Network.NWPath) {
        pendingWorkItem?.cancel()
        evaluationGeneration &+= 1
        let expectedGen = evaluationGeneration
        evaluationTask?.cancel()
        evaluationTask = nil
        let workItem = DispatchWorkItem { [weak self] in
            guard let self, self.isStarted, self.evaluationGeneration == expectedGen else { return }
            let task = Task { [weak self] in
                guard let self, !Task.isCancelled else { return }
                let snapshot = await self.buildSnapshot(from: path)
                guard !Task.isCancelled else { return }
                self.queue.async { [weak self] in
                    guard let self, self.isStarted, self.evaluationGeneration == expectedGen else { return }
                    self.evaluationTask = nil
                    self.onChange?(snapshot)
                }
            }
            self.evaluationTask = task
        }
        pendingWorkItem = workItem
        queue.asyncAfter(deadline: .now() + debounceInterval, execute: workItem)
    }

    private func buildSnapshot(from path: Network.NWPath) async -> NetworkEnvironmentSnapshot {
        let (physicalType, interfaceName) = Self.resolvePhysicalInterface(from: path)

        var ssid: String?
        var bssid: String?
        if physicalType == .wifi {
            let wifi = await Self.fetchCurrentWiFi()
            ssid = wifi?.ssid
            bssid = wifi?.bssid
        }

        let router = DefaultGatewayReader.readGateway(forInterface: interfaceName)
        return NetworkEnvironmentSnapshot(
            type: physicalType,
            ssid: ssid,
            bssid: bssid,
            router: router,
            interfaceName: interfaceName
        )
    }

    /// Determines the active physical network type while explicitly ignoring `utun` / virtual VPN interfaces.
    public static func resolvePhysicalInterface(from path: Network.NWPath) -> (PhysicalNetworkType, String?) {
        let physicalInterfaces = path.availableInterfaces.filter { interface in
            let name = interface.name
            if name.hasPrefix("utun") || name.hasPrefix("ipsec") || name.hasPrefix("ppp") || name.hasPrefix("lo") {
                return false
            }
            return interface.type == .wifi || interface.type == .wiredEthernet || interface.type == .cellular
        }

        if path.usesInterfaceType(.wiredEthernet),
           let wired = physicalInterfaces.first(where: { $0.type == .wiredEthernet })
        {
            return (.wired, wired.name)
        }
        if path.usesInterfaceType(.wifi),
           let wifi = physicalInterfaces.first(where: { $0.type == .wifi })
        {
            return (.wifi, wifi.name)
        }
        if path.usesInterfaceType(.cellular),
           let cellular = physicalInterfaces.first(where: { $0.type == .cellular })
        {
            return (.cellular, cellular.name)
        }

        if let wired = physicalInterfaces.first(where: { $0.type == .wiredEthernet }) {
            return (.wired, wired.name)
        }
        if let wifi = physicalInterfaces.first(where: { $0.type == .wifi }) {
            return (.wifi, wifi.name)
        }
        if let cellular = physicalInterfaces.first(where: { $0.type == .cellular }) {
            return (.cellular, cellular.name)
        }

        if path.usesInterfaceType(.wiredEthernet) {
            return (.wired, nil)
        }
        if path.usesInterfaceType(.wifi) {
            return (.wifi, nil)
        }
        if path.usesInterfaceType(.cellular) {
            return (.cellular, nil)
        }
        return (.unknown, nil)
    }

    private static func fetchCurrentWiFi() async -> (ssid: String, bssid: String)? {
        #if os(iOS)
            guard let network = await NEHotspotNetwork.fetchCurrent() else {
                return nil
            }
            return (network.ssid, SubnetMatcher.normalizeBSSID(network.bssid))
        #elseif os(macOS)
            guard let interface = CWWiFiClient.shared().interface() else {
                return nil
            }
            let ssid = interface.ssid() ?? ""
            let bssid = interface.bssid().map { SubnetMatcher.normalizeBSSID($0) } ?? ""
            if ssid.isEmpty && bssid.isEmpty {
                return nil
            }
            return (ssid, bssid)
        #else
            return nil
        #endif
    }
}
