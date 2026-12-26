import Foundation
import Libbox
import NetworkExtension

open class ExtensionProvider: NEPacketTunnelProvider {
    public var username: String? = nil
    private var commandServer: LibboxCommandServer?
    private var boxService: LibboxBoxService?
    private var systemProxyAvailable = false
    private var systemProxyEnabled = false
    private var platformInterface: ExtensionPlatformInterface?
    private var subnetCoordinator: SubnetPolicyCoordinator?
    private var activeProfileID: Int64?

    override open func startTunnel(options _: [String: NSObject]?) async throws {
        LibboxClearServiceError()

        let setupOptions = LibboxSetupOptions()
        setupOptions.basePath = FilePath.sharedDirectory.relativePath
        setupOptions.workingPath = FilePath.workingDirectory.relativePath
        setupOptions.tempPath = FilePath.cacheDirectory.relativePath
        var error: NSError?
        #if os(tvOS)
            setupOptions.isTVOS = true
        #endif
        if let username {
            setupOptions.username = username
        }
        LibboxSetup(setupOptions, &error)
        if let error {
            writeFatalError("(packet-tunnel) error: setup service: \(error.localizedDescription)")
            return
        }

        error = nil
        LibboxRedirectStderr(FilePath.cacheDirectory.appendingPathComponent("stderr.log").relativePath, &error)
        if let error {
            writeFatalError("(packet-tunnel) redirect stderr error: \(error.localizedDescription)")
            return
        }

        await LibboxSetMemoryLimit(!SharedPreferences.ignoreMemoryLimit.get())

        if platformInterface == nil {
            platformInterface = ExtensionPlatformInterface(self)
        }
        let configuredLogLines = await SharedPreferences.maxLogLines.get()
        let cappedLogLines = max(1, min(configuredLogLines, 500))
        guard let server = LibboxNewCommandServer(platformInterface, Int32(cappedLogLines)) else {
            writeFatalError("(packet-tunnel): failed to create command server")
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

    func writeMessage(_ message: String) {
        if let commandServer {
            commandServer.writeMessage(message)
        } else {
            NSLog(message)
        }
    }

    public func writeFatalError(_ message: String) {
        #if DEBUG
            NSLog(message)
        #endif
        writeMessage(message)
        var error: NSError?
        LibboxWriteServiceError(message, &error)
        cancelTunnelWithError(NSError(domain: message, code: 0))
    }

    private func startService() async {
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
            writeMessage("(subnet) warning: \(warning)")
        }
        var error: NSError?
        let service = LibboxNewService(prepared.kernelJSON, platformInterface, &error)
        if let error {
            writeFatalError("(packet-tunnel) error: create service: \(error.localizedDescription)")
            return
        }
        guard let service else {
            return
        }
        commandServer?.setService(service)
        do {
            try service.start()
        } catch {
            commandServer?.setService(nil)
            writeFatalError("(packet-tunnel) error: start service: \(error.localizedDescription)")
            return
        }
        boxService = service
        activeProfileID = profileID
        subnetCoordinator?.stop()
        let coordinator = SubnetPolicyCoordinator(
            profileID: profileID,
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
        if let service = boxService {
            do {
                try service.close()
            } catch {
                writeMessage("(packet-tunnel) error: stop service: \(error.localizedDescription)")
            }
            boxService = nil
            commandServer?.setService(nil)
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
        commandServer?.resetLog()
        await startService()
    }

    func postServiceClose() {
        boxService = nil
    }

    override open func stopTunnel(with reason: NEProviderStopReason) async {
        writeMessage("(packet-tunnel) stopping, reason: \(reason)")
        stopService()
        if let server = commandServer {
            try? await Task.sleep(nanoseconds: 100 * NSEC_PER_MSEC)
            try? server.close()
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
        if let boxService {
            boxService.pause()
        }
    }

    override open func wake() {
        if let boxService {
            boxService.wake()
        }
    }
}
