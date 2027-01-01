import Foundation
import Libbox
import NetworkExtension

open class ExtensionProvider: NEPacketTunnelProvider {
    public var username: String? = nil
    private var commandServer: CommandServer?
    private var serviceStarted = false
    private var systemProxyAvailable = false
    private var systemProxyEnabled = false
    private var platformInterface: ExtensionPlatformInterface?
    private var subnetCoordinator: SubnetPolicyCoordinator?
    private var activeProfileID: Int64?

    override open func startTunnel(options _: [String: NSObject]?) async throws {
        FilePath.clearServiceError()

        let configuredLogLines = await SharedPreferences.maxLogLines.get()
        #if os(macOS)
            let cappedLogLines = max(1, min(configuredLogLines, 2000))
        #else
            let cappedLogLines = max(1, min(configuredLogLines, 500))
        #endif
        let ignoreMemoryLimit = await SharedPreferences.ignoreMemoryLimit.get()

        #if DEBUG
            let isDebug = true
        #else
            let isDebug = false
        #endif
        #if os(tvOS)
            let crashReportSource = "SFT-Extension"
            let oomMemoryLimit = ignoreMemoryLimit ? 0 : Int64(50 * 1024 * 1024)
        #elseif os(macOS)
            let crashReportSource = "SFM-Extension"
            let oomMemoryLimit = ignoreMemoryLimit ? 0 : Int64(512 * 1024 * 1024)
        #else
            let crashReportSource = "SFI-Extension"
            // Leave 0 on iOS so setup() applies DefaultAppleNetworkExtensionMemoryLimit + SetGCPercent(50).
            let oomMemoryLimit: Int64 = 0
        #endif
        let setupOptions = SetupOptions(
            basePath: FilePath.sharedDirectory.relativePath,
            workingPath: FilePath.workingDirectory.relativePath,
            tempPath: FilePath.cacheDirectory.relativePath,
            fixAndroidStack: false,
            commandServerListenPort: 0,
            commandServerSecret: "",
            logMaxLines: Int(cappedLogLines),
            debug: isDebug,
            crashReportSource: crashReportSource,
            appVersion: Bundle.main.versionNumber,
            appMarketingVersion: Bundle.main.version,
            oomKillerEnabled: !ignoreMemoryLimit,
            oomKillerDisabled: ignoreMemoryLimit,
            oomMemoryLimit: oomMemoryLimit,
            powerReportEnabled: false,
            platformMetadata: "{}"
        )
        do {
            try setup(setupOptions)
        } catch {
            writeFatalError("(packet-tunnel) error: setup service: \(error.localizedDescription)")
            return
        }

        if platformInterface == nil {
            platformInterface = ExtensionPlatformInterface(self)
        }
        guard let platformInterface else {
            writeFatalError("(packet-tunnel): failed to create platform interface")
            return
        }
        let server: CommandServer
        do {
            guard let createdServer = try newCommandServer(platformInterface, platformInterface) else {
                writeFatalError("(packet-tunnel): failed to create command server: nil result")
                return
            }
            server = createdServer
        } catch {
            writeFatalError("(packet-tunnel): failed to create command server: \(error.localizedDescription)")
            return
        }
        commandServer = server
        do {
            try server.start()
        } catch {
            writeFatalError("(packet-tunnel): log server start error: \(error.localizedDescription)")
            return
        }
        writeMessage("(packet-tunnel): Here I stand")
        await startService()
    }

    func writeMessage(_ message: String, level: Int32 = 4) {
        if let commandServer {
            commandServer.writeMessage(level, message)
        } else {
            NSLog("%@", message)
        }
    }

    public func writeFatalError(_ message: String) {
        #if DEBUG
            NSLog("%@", message)
        #endif
        writeMessage(message, level: 2)
        commandServer?.setError(message)
        FilePath.writeServiceError(message)
        cancelTunnelWithError(NSError(domain: message, code: 0))
    }

    private func startService() async {
        guard let commandServer else {
            writeFatalError("(packet-tunnel) error: command server is not initialized")
            return
        }
        let profile: Profile?
        do {
            profile = try await ProfileManager.get(Int64(SharedPreferences.selectedProfileID.get()))
        } catch {
            writeFatalError("(packet-tunnel) error: read selected profile: \(error.localizedDescription)")
            return
        }
        guard let profile else {
            writeFatalError("(packet-tunnel) error: missing selected profile")
            return
        }
        let configContent: String
        do {
            configContent = try profile.read()
        } catch {
            writeFatalError("(packet-tunnel) error: read config file \(profile.path): \(error.localizedDescription)")
            return
        }
        let profileID = profile.mustID
        let prepared = SubnetConfigPreprocessor.prepareConfigForKernel(
            rawJSON: configContent,
            profileID: profileID
        )
        for warning in prepared.warnings {
            writeMessage("(subnet) warning: \(warning)", level: 3)
        }
        let overrideOptions = OverrideOptions(autoRedirect: false, includePackage: [], excludePackage: [])
        do {
            try commandServer.startOrReloadService(prepared.kernelJSON, overrideOptions)
        } catch {
            writeFatalError("(packet-tunnel) error: start service: \(error.localizedDescription)")
            return
        }
        serviceStarted = true
        activeProfileID = profileID
        subnetCoordinator?.stop()
        let coordinator = SubnetPolicyCoordinator(
            profileID: profileID,
            pathProvider: platformInterface,
            logger: { [weak self] message in
                self?.writeMessage(message)
            }
        )
        subnetCoordinator = coordinator
        coordinator.start()
        #if os(macOS)
            await SharedPreferences.startedByUser.set(true)
        #endif
    }

    private func stopService() {
        subnetCoordinator?.stop()
        subnetCoordinator = nil
        activeProfileID = nil
        if let commandServer, serviceStarted {
            do {
                try commandServer.closeService()
            } catch {
                writeMessage("(packet-tunnel) error: stop service: \(error.localizedDescription)", level: 2)
            }
            serviceStarted = false
        }
        if let platformInterface {
            platformInterface.reset()
        }
    }

    func reloadService() async {
        writeMessage("(packet-tunnel) reloading service")
        reasserting = true
        defer {
            reasserting = false
        }
        stopService()
        await startService()
    }

    func stopServiceByCommand() {
        stopService()
        cancelTunnelWithError(nil)
    }

    override open func stopTunnel(with reason: NEProviderStopReason) async {
        writeMessage("(packet-tunnel) stopping, reason: \(reason)")
        stopService()
        if let server = commandServer {
            try? await Task.sleep(nanoseconds: 100 * NSEC_PER_MSEC)
            server.close()
            commandServer = nil
        }
        #if os(macOS)
            if reason == .userInitiated {
                await SharedPreferences.startedByUser.set(false)
            }
        #endif
    }

    public static let flushDNSCacheMessage = "flush_dns_cache"

    override open func handleAppMessage(_ messageData: Data) async -> Data? {
        if let command = String(data: messageData, encoding: .utf8) {
            if command == SubnetConfigPreprocessor.reloadMessage {
                guard let coordinator = subnetCoordinator else {
                    if let activeProfileID {
                        let newCoordinator = SubnetPolicyCoordinator(
                            profileID: activeProfileID,
                            pathProvider: platformInterface,
                            logger: { [weak self] message in
                                self?.writeMessage(message)
                            }
                        )
                        subnetCoordinator = newCoordinator
                        newCoordinator.start()
                        return "reloaded".data(using: .utf8)
                    }
                    return "inactive".data(using: .utf8)
                }
                let status = await coordinator.reloadAndApply()
                return status.data(using: .utf8)
            }
            if command == Self.flushDNSCacheMessage {
                await platformInterface?.clearDNSCacheAsync()
                writeMessage("(packet-tunnel) system DNS cache flushed")
                return "flushed".data(using: .utf8)
            }
        }
        return messageData
    }

    override open func sleep() async {
        commandServer?.pause()
    }

    override open func wake() {
        commandServer?.wake()
    }
}
