import Foundation
import Libbox
import Network
import NetworkExtension
import UserNotifications
#if canImport(CoreWLAN)
    import CoreWLAN
#endif

public class ExtensionPlatformInterface: PlatformInterface, CommandServerHandler, @unchecked Sendable {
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
        let autoRouteUseSubRangesByDefault = await SharedPreferences.autoRouteUseSubRangesByDefault.get()
        let excludeAPNs = await SharedPreferences.excludeAPNsRoute.get()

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
                if await SharedPreferences.excludeDefaultRoute.get(), !ipv4Routes.isEmpty {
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
            if await SharedPreferences.systemProxyEnabled.get() {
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
    private let nwMonitorLock = NSLock()
    private let nwMonitorQueue = DispatchQueue(label: "com.zsheep.box.default-interface-monitor", qos: .utility)
    private var initialPathSemaphore: DispatchSemaphore? = nil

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
            if isCurrent {
                self.latestPath = path
            }
            self.nwMonitorLock.unlock()
            guard isCurrent else {
                return
            }

            self.onUpdateDefaultInterface(listener, path, myInterface: myInterface)
            let hasPhysicalInterface = path.status != .unsatisfied &&
                Self.selectDefaultInterface(from: path, myInterface: myInterface) != nil
            if hasPhysicalInterface {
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
            return NetworkInterface(
                index: Int32(it.index),
                mtu: 0,
                name: it.name,
                addresses: [],
                flags: 0,
                type: type,
                dnsServer: [],
                dnsSearchDomain: [],
                gateway: [],
                metered: false
            )
        }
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
