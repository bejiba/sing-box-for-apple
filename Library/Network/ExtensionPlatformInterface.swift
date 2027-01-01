import Darwin
import Foundation
import Libbox
import Network
import NetworkExtension
import UserNotifications
#if canImport(CoreWLAN)
    import CoreWLAN
#endif
#if os(macOS)
    import SystemConfiguration
#endif

public protocol NetworkPathProviding: AnyObject {
    func setPathObserver(_ observer: ((Network.NWPath) -> Void)?)
    func currentPathSnapshot() -> Network.NWPath?
}

public class ExtensionPlatformInterface: PlatformInterface, CommandServerHandler, NetworkPathProviding, @unchecked Sendable {
    private let tunnel: ExtensionProvider
    private let settingsLock = NSLock()
    private var networkSettings: NEPacketTunnelNetworkSettings?

    private func getNetworkSettings() -> NEPacketTunnelNetworkSettings? {
        settingsLock.lock()
        defer { settingsLock.unlock() }
        return networkSettings
    }

    private func setNetworkSettings(_ settings: NEPacketTunnelNetworkSettings?) {
        settingsLock.lock()
        defer { settingsLock.unlock() }
        networkSettings = settings
    }

    init(_ tunnel: ExtensionProvider) {
        self.tunnel = tunnel
    }

    public func openTun(_ options: TunOptions) throws -> Int32 {
        try runBlocking { [self] in
            try await openTun0(options)
        }
    }

    private func openTun0(_ options: TunOptions) async throws -> Int32 {
        let tunPrefs = await SharedPreferences.readTunOpenPreferences()
        let autoRouteUseSubRangesByDefault = tunPrefs.autoRouteUseSubRangesByDefault
        let excludeAPNs = tunPrefs.excludeAPNsRoute

        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "127.0.0.1")
        if options.autoRoute {
            settings.mtu = NSNumber(value: options.mtu)

            let dnsServers = options.dnsServerAddress.filter { !$0.isEmpty }
            if !dnsServers.isEmpty {
                let dnsSettings = NEDNSSettings(servers: dnsServers)
                dnsSettings.matchDomains = [""]
                dnsSettings.matchDomainsNoSearch = true
                settings.dnsSettings = dnsSettings
            }

            let ipv4AddressPrefixes = options.inet4Address
            let ipv4Address = ipv4AddressPrefixes.map(\.address)
            let ipv4Mask = ipv4AddressPrefixes.map(\.mask)

            if !ipv4Address.isEmpty {
                let ipv4Settings = NEIPv4Settings(addresses: ipv4Address, subnetMasks: ipv4Mask)
                var ipv4Routes: [NEIPv4Route] = []
                var ipv4ExcludeRoutes: [NEIPv4Route] = []

                let inet4RouteAddresses = options.inet4RouteAddress
                if !inet4RouteAddresses.isEmpty {
                    for ipv4RoutePrefix in inet4RouteAddresses {
                        ipv4Routes.append(NEIPv4Route(destinationAddress: ipv4RoutePrefix.address, subnetMask: ipv4RoutePrefix.mask))
                    }
                } else if autoRouteUseSubRangesByDefault {
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "1.0.0.0", subnetMask: "255.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "2.0.0.0", subnetMask: "254.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "4.0.0.0", subnetMask: "252.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "8.0.0.0", subnetMask: "248.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "16.0.0.0", subnetMask: "240.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "32.0.0.0", subnetMask: "224.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "64.0.0.0", subnetMask: "192.0.0.0"))
                    ipv4Routes.append(NEIPv4Route(destinationAddress: "128.0.0.0", subnetMask: "128.0.0.0"))
                } else {
                    ipv4Routes.append(NEIPv4Route.default())
                }

                for ipv4RoutePrefix in options.inet4RouteExcludeAddress {
                    ipv4ExcludeRoutes.append(NEIPv4Route(destinationAddress: ipv4RoutePrefix.address, subnetMask: ipv4RoutePrefix.mask))
                }
                if tunPrefs.excludeDefaultRoute, !ipv4Routes.isEmpty {
                    if !ipv4ExcludeRoutes.contains(where: { it in
                        it.destinationAddress == "0.0.0.0" && it.destinationSubnetMask == "255.255.255.254"
                    }) {
                        ipv4ExcludeRoutes.append(NEIPv4Route(destinationAddress: "0.0.0.0", subnetMask: "255.255.255.254"))
                    }
                }
                if excludeAPNs, !ipv4Routes.isEmpty {
                    if !ipv4ExcludeRoutes.contains(where: { it in
                        it.destinationAddress == "17.0.0.0" && it.destinationSubnetMask == "255.0.0.0"
                    }) {
                        ipv4ExcludeRoutes.append(NEIPv4Route(destinationAddress: "17.0.0.0", subnetMask: "255.0.0.0"))
                    }
                }

                ipv4Settings.includedRoutes = ipv4Routes
                ipv4Settings.excludedRoutes = ipv4ExcludeRoutes
                settings.ipv4Settings = ipv4Settings
            }

            let ipv6AddressPrefixes = options.inet6Address
            let ipv6Address = ipv6AddressPrefixes.map(\.address)
            let ipv6Prefixes = ipv6AddressPrefixes.map { NSNumber(value: $0.prefix) }
            if !ipv6Address.isEmpty {
                let ipv6Settings = NEIPv6Settings(addresses: ipv6Address, networkPrefixLengths: ipv6Prefixes)
                var ipv6Routes: [NEIPv6Route] = []
                var ipv6ExcludeRoutes: [NEIPv6Route] = []

                let inet6RouteAddresses = options.inet6RouteAddress
                if !inet6RouteAddresses.isEmpty {
                    for ipv6RoutePrefix in inet6RouteAddresses {
                        ipv6Routes.append(NEIPv6Route(destinationAddress: ipv6RoutePrefix.address, networkPrefixLength: NSNumber(value: ipv6RoutePrefix.prefix)))
                    }
                } else if autoRouteUseSubRangesByDefault {
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "100::", networkPrefixLength: 8))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "200::", networkPrefixLength: 7))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "400::", networkPrefixLength: 6))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "800::", networkPrefixLength: 5))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "1000::", networkPrefixLength: 4))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "2000::", networkPrefixLength: 3))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "4000::", networkPrefixLength: 2))
                    ipv6Routes.append(NEIPv6Route(destinationAddress: "8000::", networkPrefixLength: 1))
                } else {
                    ipv6Routes.append(NEIPv6Route.default())
                }

                for ipv6RoutePrefix in options.inet6RouteExcludeAddress {
                    ipv6ExcludeRoutes.append(NEIPv6Route(destinationAddress: ipv6RoutePrefix.address, networkPrefixLength: NSNumber(value: ipv6RoutePrefix.prefix)))
                }

                ipv6Settings.includedRoutes = ipv6Routes
                ipv6Settings.excludedRoutes = ipv6ExcludeRoutes
                settings.ipv6Settings = ipv6Settings
            }
        }

        if options.httpProxyEnabled {
            let proxySettings = NEProxySettings()
            let proxyServer = NEProxyServer(address: options.httpProxyServer, port: Int(options.httpProxyServerPort))
            proxySettings.httpServer = proxyServer
            proxySettings.httpsServer = proxyServer
            if tunPrefs.systemProxyEnabled {
                proxySettings.httpEnabled = true
                proxySettings.httpsEnabled = true
            }
            var bypassDomains = options.httpProxyBypassDomain
            if excludeAPNs {
                if !bypassDomains.contains(where: { it in
                    it == "push.apple.com"
                }) {
                    bypassDomains.append("push.apple.com")
                }
            }
            if !bypassDomains.isEmpty {
                proxySettings.exceptionList = bypassDomains
            }
            let matchDomains = options.httpProxyMatchDomain
            if !matchDomains.isEmpty {
                proxySettings.matchDomains = matchDomains
            }
            settings.proxySettings = proxySettings
        }

        setNetworkSettings(settings)
        try await tunnel.setTunnelNetworkSettings(settings)

        if let tunFd = tunnel.packetFlow.value(forKeyPath: "socket.fileDescriptor") as? Int32 {
            return tunFd
        }

        let tunFdFromLoop = getTunnelFileDescriptor()
        if tunFdFromLoop != -1 {
            return tunFdFromLoop
        } else {
            throw NSError(domain: "missing file descriptor", code: 0)
        }
    }

    public func localDNSTransport() -> (any LocalDNSTransport)? {
        nil
    }

    public func usePlatformAutoDetectInterfaceControl() -> Bool {
        false
    }

    public func autoDetectInterfaceControl(_: Int32) throws {}

    public func findConnectionOwner(_: Int32, _: String, _: Int32, _: String, _: Int32) throws -> ConnectionOwner {
        throw NSError(domain: "not implemented", code: 0)
    }

    public func underAppStore() -> Bool {
        false
    }

    public func startNeighborMonitor(_: NeighborUpdateListenerRef?) throws {}

    public func closeNeighborMonitor(_: NeighborUpdateListenerRef?) throws {}

    public func registerMyInterface(_ name: String) {
        nwMonitorLock.lock()
        myInterfaceName = name
        nwMonitorLock.unlock()
    }

    public func usePlatformShell() -> Bool {
        false
    }

    public func checkPlatformShell() throws {
        throw NSError(domain: "not supported", code: 0)
    }

    public func openShellSession(_: PlatformUser, _: String, _: [String], _: String, _: Int32, _: Int32) throws -> (any ShellSession)? {
        throw NSError(domain: "not supported", code: 0)
    }

    public func lookupUser(_: String) throws -> PlatformUser {
        throw NSError(domain: "not supported", code: 0)
    }

    public func lookupSFTPServer() throws -> String {
        throw NSError(domain: "not supported", code: 0)
    }

    public func readSystemSSHHostKey() throws -> String {
        throw NSError(domain: "not supported", code: 0)
    }

    public func deviceHostname() -> String {
        ""
    }

    public func usePlatformBridge() -> Bool {
        false
    }

    public func createBridge(_: BridgeOptions) throws -> (any BridgeSession)? {
        throw NSError(domain: "not supported", code: 0)
    }

    public func usePlatformAutoRedirect() -> Bool {
        false
    }

    public func createAutoRedirect(_: Data, _: AutoRedirectHandlerRef?) throws -> (any AutoRedirectSession)? {
        throw NSError(domain: "not supported", code: 0)
    }

    private var nwMonitor: NWPathMonitor? = nil
    private var latestPath: Network.NWPath? = nil
    private var myInterfaceName: String? = nil
    private var externalPathObserver: ((Network.NWPath) -> Void)? = nil
    private let nwMonitorLock = NSLock()
    private let nwMonitorQueue = DispatchQueue(label: "com.zsheep.box.default-interface-monitor", qos: .utility)
    private var initialPathSemaphore: DispatchSemaphore? = nil

    public func setPathObserver(_ observer: ((Network.NWPath) -> Void)?) {
        nwMonitorLock.lock()
        externalPathObserver = observer
        let cached = latestPath
        nwMonitorLock.unlock()
        if let observer, let cached {
            nwMonitorQueue.async {
                observer(cached)
            }
        }
    }

    public func currentPathSnapshot() -> Network.NWPath? {
        nwMonitorLock.lock()
        defer { nwMonitorLock.unlock() }
        return latestPath
    }

    public func startDefaultInterfaceMonitor(_ listener: InterfaceUpdateListenerRef?) throws {
        guard let listener else {
            return
        }
        let monitor = NWPathMonitor()
        let semaphore = DispatchSemaphore(value: 0)
        let signalLock = NSLock()
        var didSignal = false

        nwMonitorLock.lock()
        nwMonitor?.cancel()
        nwMonitor = monitor
        latestPath = nil
        initialPathSemaphore = semaphore
        nwMonitorLock.unlock()

        monitor.pathUpdateHandler = { [weak self, weak monitor] path in
            guard let self, let monitor else {
                return
            }
            self.nwMonitorLock.lock()
            let isCurrent = (self.nwMonitor === monitor)
            let myInterface = self.myInterfaceName
            let observer = isCurrent ? self.externalPathObserver : nil
            if isCurrent {
                self.latestPath = path
            }
            self.nwMonitorLock.unlock()
            guard isCurrent else {
                return
            }

            self.onUpdateDefaultInterface(listener, path, myInterface: myInterface)
            observer?(path)
            let hasPhysicalInterface = path.status != .unsatisfied &&
                Self.selectDefaultInterface(from: path, myInterface: myInterface) != nil
            if hasPhysicalInterface || path.status == .unsatisfied {
                signalLock.lock()
                let shouldSignal = !didSignal
                didSignal = true
                signalLock.unlock()
                if shouldSignal {
                    semaphore.signal()
                }
            }
        }
        monitor.start(queue: nwMonitorQueue)
        _ = semaphore.wait(timeout: .now() + .seconds(2))

        nwMonitorLock.lock()
        if initialPathSemaphore === semaphore {
            initialPathSemaphore = nil
        }
        nwMonitorLock.unlock()
    }

    private static func isPhysicalInterface(_ interface: Network.NWInterface, myInterface: String? = nil) -> Bool {
        if interface.type == .loopback {
            return false
        }
        #if os(iOS) || os(tvOS)
            if interface.type == .other {
                return false
            }
        #endif
        let name = interface.name
        if let myInterface, !myInterface.isEmpty, name == myInterface {
            return false
        }
        if name.hasPrefix("utun") || name.hasPrefix("ipsec") || name.hasPrefix("ppp") || name.hasPrefix("lo") || name.hasPrefix("awdl") || name.hasPrefix("llw") {
            return false
        }
        return true
    }

    private static func selectDefaultInterface(from path: Network.NWPath, myInterface: String?) -> Network.NWInterface? {
        let candidates = path.availableInterfaces.filter { isPhysicalInterface($0, myInterface: myInterface) }
        guard !candidates.isEmpty else {
            return nil
        }
        if path.usesInterfaceType(.wiredEthernet),
           let wired = candidates.first(where: { $0.type == .wiredEthernet })
        {
            return wired
        }
        if path.usesInterfaceType(.wifi),
           let wifi = candidates.first(where: { $0.type == .wifi })
        {
            return wifi
        }
        if path.usesInterfaceType(.cellular),
           let cellular = candidates.first(where: { $0.type == .cellular })
        {
            return cellular
        }
        if let wired = candidates.first(where: { $0.type == .wiredEthernet }) {
            return wired
        }
        if let wifi = candidates.first(where: { $0.type == .wifi }) {
            return wifi
        }
        if let cellular = candidates.first(where: { $0.type == .cellular }) {
            return cellular
        }
        return candidates.first
    }

    private func onUpdateDefaultInterface(_ listener: InterfaceUpdateListenerRef, _ path: Network.NWPath, myInterface: String?) {
        guard path.status != .unsatisfied,
              let defaultInterface = Self.selectDefaultInterface(from: path, myInterface: myInterface)
        else {
            listener.updateDefaultInterface("", -1, false, false)
            return
        }
        listener.updateDefaultInterface(defaultInterface.name, Int32(defaultInterface.index), path.isExpensive, path.isConstrained)
    }

    public func closeDefaultInterfaceMonitor(_: InterfaceUpdateListenerRef?) throws {
        nwMonitorLock.lock()
        let monitor = nwMonitor
        let semaphore = initialPathSemaphore
        nwMonitor = nil
        latestPath = nil
        initialPathSemaphore = nil
        nwMonitorLock.unlock()

        monitor?.cancel()
        semaphore?.signal()
    }

    public func getInterfaces() throws -> [NetworkInterface] {
        nwMonitorLock.lock()
        let monitor = nwMonitor
        let cachedPath = latestPath
        let myInterface = myInterfaceName
        nwMonitorLock.unlock()
        guard let nwMonitor = monitor else {
            throw NSError(domain: "NWMonitor not started", code: 0)
        }
        let path = cachedPath ?? nwMonitor.currentPath
        if path.status == .unsatisfied {
            return []
        }
        let sourceInterfaces = path.availableInterfaces.filter { Self.isPhysicalInterface($0, myInterface: myInterface) }
        guard !sourceInterfaces.isEmpty else {
            return []
        }
        let kernelInterfaces = Self.readKernelInterfaceMap()
        let defaultGateways = DefaultGatewayReader.readAllGateways()
        let defaultInterfaceName = Self.selectDefaultInterface(from: path, myInterface: myInterface)?.name
        let systemDNS = Self.readSystemDNSConfig()

        return sourceInterfaces.map { it in
            let type: Int32
            switch it.type {
            case .wifi:
                type = InterfaceTypeWIFI
            case .cellular:
                type = InterfaceTypeCellular
            case .wiredEthernet:
                type = InterfaceTypeEthernet
            default:
                type = InterfaceTypeOther
            }
            let kernel = kernelInterfaces[it.name]
            let gatewayList: [String]
            if let gw = defaultGateways[it.name], !gw.isEmpty {
                gatewayList = [gw]
            } else {
                gatewayList = []
            }
            let isDefault = (it.name == defaultInterfaceName)
            let isMetered = (it.type == .cellular) || (path.isExpensive && isDefault)
            return NetworkInterface(
                index: Int32(it.index),
                mtu: kernel?.mtu ?? 0,
                name: it.name,
                addresses: kernel?.addresses ?? [],
                flags: kernel?.flags ?? 0,
                type: type,
                dnsServer: isDefault ? systemDNS.servers : [],
                dnsSearchDomain: isDefault ? systemDNS.searchDomains : [],
                gateway: gatewayList,
                metered: isMetered
            )
        }
    }

    private struct KernelInterfaceInfo {
        var mtu: Int32 = 0
        var flags: Int32 = 0
        var addresses: [String] = []
    }

    private static func readKernelInterfaceMap() -> [String: KernelInterfaceInfo] {
        var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPtr) == 0, let firstAddr = ifaddrPtr else {
            return [:]
        }
        defer {
            freeifaddrs(firstAddr)
        }

        var result: [String: KernelInterfaceInfo] = [:]
        var cursor: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = cursor {
            cursor = current.pointee.ifa_next
            let name = String(cString: current.pointee.ifa_name)
            var info = result[name] ?? KernelInterfaceInfo()
            info.flags |= Int32(bitPattern: current.pointee.ifa_flags)

            if let addrPtr = current.pointee.ifa_addr {
                let family = addrPtr.pointee.sa_family
                if family == UInt8(AF_LINK) {
                    // Darwin struct if_data / if_data64 stores 32-bit ifi_mtu at byte offset 8.
                    if let dataPtr = current.pointee.ifa_data {
                        var rawMTU: UInt32 = 0
                        withUnsafeMutableBytes(of: &rawMTU) { buf in
                            if let dst = buf.baseAddress {
                                memcpy(dst, dataPtr.advanced(by: 8), MemoryLayout<UInt32>.size)
                            }
                        }
                        if rawMTU > 0, rawMTU <= 65535 {
                            info.mtu = Int32(rawMTU)
                        }
                    }
                } else if family == UInt8(AF_INET) {
                    if let cidr = formatIPv4CIDR(addrPtr: UnsafeRawPointer(addrPtr), maskPtr: current.pointee.ifa_netmask.map { UnsafeRawPointer($0) }),
                       !info.addresses.contains(cidr)
                    {
                        info.addresses.append(cidr)
                    }
                } else if family == UInt8(AF_INET6) {
                    if let cidr = formatIPv6CIDR(addrPtr: UnsafeRawPointer(addrPtr), maskPtr: current.pointee.ifa_netmask.map { UnsafeRawPointer($0) }),
                       !info.addresses.contains(cidr)
                    {
                        info.addresses.append(cidr)
                    }
                }
            }
            result[name] = info
        }
        return result
    }

    private static func formatIPv4CIDR(addrPtr: UnsafeRawPointer, maskPtr: UnsafeRawPointer?) -> String? {
        let addrLen = Int(addrPtr.load(as: UInt8.self))
        guard addrLen >= 8 else { return nil }
        var inAddr = in_addr()
        memcpy(&inAddr, addrPtr.advanced(by: 4), MemoryLayout<in_addr>.size)
        guard inAddr.s_addr != 0 else { return nil }
        var buffer = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
        guard inet_ntop(AF_INET, &inAddr, &buffer, socklen_t(INET_ADDRSTRLEN)) != nil else {
            return nil
        }
        let ip = String(cString: buffer)
        let prefix: Int
        if let maskPtr {
            let maskLen = Int(maskPtr.load(as: UInt8.self))
            var maskBytes = [UInt8](repeating: 0, count: 4)
            let copyCount = min(max(0, maskLen - 4), 4)
            if copyCount > 0 {
                maskBytes.withUnsafeMutableBytes { dst in
                    if let base = dst.baseAddress {
                        memcpy(base, maskPtr.advanced(by: 4), copyCount)
                    }
                }
                prefix = leadingOneBits(maskBytes)
            } else {
                prefix = 32
            }
        } else {
            prefix = 32
        }
        return "\(ip)/\(prefix)"
    }

    private static func formatIPv6CIDR(addrPtr: UnsafeRawPointer, maskPtr: UnsafeRawPointer?) -> String? {
        let addrLen = Int(addrPtr.load(as: UInt8.self))
        guard addrLen >= 24 else { return nil }
        var in6Addr = in6_addr()
        memcpy(&in6Addr, addrPtr.advanced(by: 8), MemoryLayout<in6_addr>.size)
        var addrBytes = [UInt8](repeating: 0, count: 16)
        withUnsafeBytes(of: &in6Addr) { src in
            addrBytes.withUnsafeMutableBytes { dst in
                if let s = src.baseAddress, let d = dst.baseAddress {
                    memcpy(d, s, 16)
                }
            }
        }
        guard addrBytes.contains(where: { $0 != 0 }) else { return nil }
        var buffer = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
        guard inet_ntop(AF_INET6, &in6Addr, &buffer, socklen_t(INET6_ADDRSTRLEN)) != nil else {
            return nil
        }
        let ip = String(cString: buffer)
        let prefix: Int
        if let maskPtr {
            let maskLen = Int(maskPtr.load(as: UInt8.self))
            var maskBytes = [UInt8](repeating: 0, count: 16)
            let copyCount = min(max(0, maskLen - 8), 16)
            if copyCount > 0 {
                maskBytes.withUnsafeMutableBytes { dst in
                    if let base = dst.baseAddress {
                        memcpy(base, maskPtr.advanced(by: 8), copyCount)
                    }
                }
                prefix = leadingOneBits(maskBytes)
            } else {
                prefix = 128
            }
        } else {
            prefix = 128
        }
        return "\(ip)/\(prefix)"
    }

    private static func leadingOneBits(_ bytes: [UInt8]) -> Int {
        var bits = 0
        for byte in bytes {
            if byte == 0xFF {
                bits += 8
            } else {
                var b = byte
                while (b & 0x80) != 0 {
                    bits += 1
                    b <<= 1
                }
                break
            }
        }
        return bits
    }

    private static func readSystemDNSConfig() -> (servers: [String], searchDomains: [String]) {
        #if os(macOS)
            guard let store = SCDynamicStoreCreate(nil, "com.zsheep.box.dns" as CFString, nil, nil),
                  let dict = SCDynamicStoreCopyValue(store, "State:/Network/Global/DNS" as CFString) as? [String: Any]
            else {
                return ([], [])
            }
            let servers = (dict["ServerAddresses"] as? [String])?.filter { !$0.isEmpty } ?? []
            let searchDomains = (dict["SearchDomains"] as? [String])?.filter { !$0.isEmpty } ?? []
            return (servers, searchDomains)
        #else
            return ([], [])
        #endif
    }

    public func underNetworkExtension() -> Bool {
        true
    }

    public func includeAllNetworks() -> Bool {
        #if !os(tvOS)
            return SharedPreferences.includeAllNetworks.getBlocking()
        #else
            return false
        #endif
    }

    public func clearDNSCache() {
        runBlocking { [self] in
            await clearDNSCacheAsync()
        }
    }

    public func clearDNSCacheAsync() async {
        guard let networkSettings = getNetworkSettings() else {
            return
        }
        tunnel.reasserting = true
        defer {
            tunnel.reasserting = false
        }
        do {
            try await tunnel.setTunnelNetworkSettings(nil)
            try await tunnel.setTunnelNetworkSettings(networkSettings)
        } catch {
            tunnel.writeMessage("(packet-tunnel) error: clear DNS cache: \(error.localizedDescription)")
        }
    }

    public func readWIFIState() -> WIFIState {
        #if os(iOS)
            let semaphore = DispatchSemaphore(value: 0)
            let lock = NSLock()
            var fetched: NEHotspotNetwork?
            var didFinish = false
            Task.detached {
                let network = await NEHotspotNetwork.fetchCurrent()
                lock.lock()
                if !didFinish {
                    didFinish = true
                    fetched = network
                }
                lock.unlock()
                semaphore.signal()
            }
            _ = semaphore.wait(timeout: .now() + .seconds(1))
            lock.lock()
            let network = fetched
            lock.unlock()
            guard let network else {
                return WIFIState(ssid: "", bssid: "")
            }
            return WIFIState(ssid: network.ssid, bssid: network.bssid)
        #elseif os(macOS)
            guard let interface = CWWiFiClient.shared().interface() else {
                return WIFIState(ssid: "", bssid: "")
            }
            guard let ssid = interface.ssid() else {
                return WIFIState(ssid: "", bssid: "")
            }
            guard let bssid = interface.bssid() else {
                return WIFIState(ssid: "", bssid: "")
            }
            return WIFIState(ssid: ssid, bssid: bssid)
        #else
            return WIFIState(ssid: "", bssid: "")
        #endif
    }

    public func serviceStop() throws {
        runBlocking { [self] in
            tunnel.stopServiceByCommand()
        }
    }

    public func serviceReload() throws {
        runBlocking { [self] in
            await tunnel.reloadService()
        }
    }

    public func getSystemProxyStatus() throws -> SystemProxyStatus {
        guard let proxySettings = getNetworkSettings()?.proxySettings, proxySettings.httpServer != nil else {
            return SystemProxyStatus(available: false, enabled: false)
        }
        return SystemProxyStatus(available: true, enabled: proxySettings.httpEnabled)
    }

    public func triggerNativeCrash() throws {
        fatalError("native crash triggered by command server")
    }

    public func writeDebugMessage(_ message: String) {
        guard !message.isEmpty else {
            return
        }
        NSLog("%@", message)
    }

    public func connectSSHAgent() throws -> Int32 {
        throw NSError(domain: "not supported", code: 0)
    }

    public func setSystemProxyEnabled(_ isEnabled: Bool) throws {
        guard let networkSettings = getNetworkSettings() else {
            return
        }
        guard let proxySettings = networkSettings.proxySettings else {
            return
        }
        if proxySettings.httpServer == nil {
            return
        }
        if proxySettings.httpEnabled == isEnabled {
            return
        }
        proxySettings.httpEnabled = isEnabled
        proxySettings.httpsEnabled = isEnabled
        networkSettings.proxySettings = proxySettings
        setNetworkSettings(networkSettings)
        try runBlocking {
            try await self.tunnel.setTunnelNetworkSettings(networkSettings)
        }
    }

    func reset() {
        setNetworkSettings(nil)
        nwMonitorLock.lock()
        myInterfaceName = nil
        externalPathObserver = nil
        nwMonitorLock.unlock()
    }

    public func sendNotification(_ notification: Libbox.Notification) throws {
        #if !os(tvOS)
            let center = UNUserNotificationCenter.current()
            let content = UNMutableNotificationContent()

            content.title = notification.title
            content.subtitle = notification.subtitle
            content.body = notification.body
            if !notification.openURL.isEmpty {
                content.userInfo["OPEN_URL"] = notification.openURL
                content.categoryIdentifier = "OPEN_URL"
            }
            content.interruptionLevel = .active
            let request = UNNotificationRequest(identifier: notification.identifier, content: content, trigger: nil)
            try runBlocking {
                let settings = await center.notificationSettings()
                switch settings.authorizationStatus {
                case .authorized, .provisional:
                    try await center.add(request)
                #if os(iOS)
                case .ephemeral:
                    try await center.add(request)
                #endif
                default:
                    break
                }
            }
        #endif
    }

    public func cancelNotification(_ identifier: String, _ typeID: Int32) throws {
        #if !os(tvOS)
            guard !identifier.isEmpty else {
                return
            }
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [identifier])
            UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: [identifier])
        #endif
    }
}
