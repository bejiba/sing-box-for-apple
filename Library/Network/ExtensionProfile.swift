import Foundation
import Libbox
import NetworkExtension

public class ExtensionProfile: ObservableObject {
    private let manager: NEVPNManager
    private var connection: NEVPNConnection
    private var observer: Any?

    @Published public var status: NEVPNStatus
    public private(set) var lastStopWasManual = false

    public init(_ manager: NEVPNManager) {
        self.manager = manager
        connection = manager.connection
        status = manager.connection.status
    }

    public func register() {
        observer = NotificationCenter.default.addObserver(
            forName: NSNotification.Name.NEVPNStatusDidChange,
            object: manager.connection,
            queue: .main
        ) { [weak self] notification in
            guard let self else {
                return
            }
            self.connection = notification.object as! NEVPNConnection
            self.status = self.connection.status
        }
    }

    private func unregister() {
        if let observer {
            NotificationCenter.default.removeObserver(observer)
        }
    }

    private func setAlwaysOnDemandRules() {
        let interfaceRule = NEOnDemandRuleConnect()
        interfaceRule.interfaceTypeMatch = .any
        let probeRule = NEOnDemandRuleConnect()
        probeRule.probeURL = URL(string: "http://captive.apple.com")
        manager.onDemandRules = [interfaceRule, probeRule]
    }

    public func applyOnDemandConfiguration() async throws {
        try await manager.loadFromPreferences()
        let alwaysOn = await SharedPreferences.alwaysOn.get()
        let onDemandEnabled = await SharedPreferences.onDemandEnabled.get()
        let disconnectOnSleep = await SharedPreferences.disconnectOnSleep.get()
        let rulesJSON = await SharedPreferences.onDemandRulesJSON.get()

        manager.protocolConfiguration?.disconnectOnSleep = disconnectOnSleep

        if alwaysOn {
            manager.isOnDemandEnabled = true
            setAlwaysOnDemandRules()
        } else {
            let decoded = OnDemandRuleItem.decodeRules(from: rulesJSON) ?? OnDemandRuleItem.defaultRules
            let neRules = decoded.map { $0.toNERule() }
            manager.onDemandRules = neRules
            manager.isOnDemandEnabled = onDemandEnabled && !neRules.isEmpty
        }

        try await manager.saveToPreferences()
    }

    public func readCurrentRulesFromManager() async -> [OnDemandRuleItem]? {
        try? await manager.loadFromPreferences()
        guard let neRules = manager.onDemandRules, !neRules.isEmpty else {
            return nil
        }
        return neRules.map { OnDemandRuleItem.from($0) }
    }

    public func updateAlwaysOn(_ newState: Bool) async throws {
        await SharedPreferences.alwaysOn.set(newState)
        try await applyOnDemandConfiguration()
    }

    public func start() async throws {
        lastStopWasManual = false
        await fetchProfile()
        manager.isEnabled = true
        let alwaysOn = await SharedPreferences.alwaysOn.get()
        let onDemandEnabled = await SharedPreferences.onDemandEnabled.get()
        let disconnectOnSleep = await SharedPreferences.disconnectOnSleep.get()
        let rulesJSON = await SharedPreferences.onDemandRulesJSON.get()

        manager.protocolConfiguration?.disconnectOnSleep = disconnectOnSleep
        if alwaysOn {
            manager.isOnDemandEnabled = true
            setAlwaysOnDemandRules()
        } else if onDemandEnabled {
            let decoded = OnDemandRuleItem.decodeRules(from: rulesJSON) ?? OnDemandRuleItem.defaultRules
            manager.onDemandRules = decoded.map { $0.toNERule() }
            manager.isOnDemandEnabled = !decoded.isEmpty
        } else {
            manager.isOnDemandEnabled = false
        }
        #if !os(tvOS)
            if let protocolConfiguration = manager.protocolConfiguration {
                let includeAllNetworks = await SharedPreferences.includeAllNetworks.get()
                protocolConfiguration.includeAllNetworks = includeAllNetworks
                if #available(iOS 16.4, macOS 13.3, *) {
                    protocolConfiguration.excludeCellularServices = !includeAllNetworks
                }
            }
        #endif
        try await manager.saveToPreferences()
        #if os(macOS)
            if Variant.useSystemExtension {
                try manager.connection.startVPNTunnel(options: [
                    "username": NSString(string: NSUserName()),
                ])
                return
            }
        #endif
        try manager.connection.startVPNTunnel()
    }

    public func fetchProfile() async {
        do {
            if let profile = try await ProfileManager.get(Int64(SharedPreferences.selectedProfileID.get())) {
                if profile.type == .icloud {
                    _ = try profile.read()
                }
            }
        } catch {}
    }

    public func stop() async throws {
        lastStopWasManual = true
        if manager.isOnDemandEnabled {
            manager.isOnDemandEnabled = false
            try await manager.saveToPreferences()
        }
        do {
            try LibboxNewStandaloneCommandClient()!.serviceClose()
        } catch {}
        manager.connection.stopVPNTunnel()
    }

    public func sendProviderMessage(_ messageData: Data) async throws -> Data? {
        guard let session = connection as? NETunnelProviderSession else {
            return nil
        }
        return try await withCheckedThrowingContinuation { continuation in
            do {
                try session.sendProviderMessage(messageData) { response in
                    continuation.resume(returning: response)
                }
            } catch {
                continuation.resume(throwing: error)
            }
        }
    }

    @discardableResult
    public func reloadSubnetPolicies() async -> String? {
        guard status.isConnectedStrict,
              let data = SubnetConfigPreprocessor.reloadMessage.data(using: .utf8)
        else {
            return nil
        }
        do {
            guard let response = try await sendProviderMessage(data) else {
                return nil
            }
            return String(data: response, encoding: .utf8)
        } catch {
            return nil
        }
    }

    public func restart() async throws {
        try await stop()
        try await Task.sleep(nanoseconds: 600 * NSEC_PER_MSEC)
        try await start()
    }

    public static func load() async throws -> ExtensionProfile? {
        let managers = try await NETunnelProviderManager.loadAllFromPreferences()
        if managers.isEmpty {
            return nil
        }
        let profile = ExtensionProfile(managers[0])
        return profile
    }

    public static func install() async throws {
        let manager = NETunnelProviderManager()
        manager.localizedDescription = Variant.applicationName
        let tunnelProtocol = NETunnelProviderProtocol()
        if Variant.useSystemExtension {
            tunnelProtocol.providerBundleIdentifier = "\(FilePath.packageName).system"
        } else {
            tunnelProtocol.providerBundleIdentifier = "\(FilePath.packageName).extension"
        }
        tunnelProtocol.serverAddress = "sing-box"
        manager.protocolConfiguration = tunnelProtocol
        manager.isEnabled = true
        try await manager.saveToPreferences()
    }
}
