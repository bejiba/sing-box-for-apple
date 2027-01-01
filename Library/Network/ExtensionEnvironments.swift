import Foundation
import SwiftUI

public class ExtensionEnvironments: ObservableObject {
    @Published public var logClient = CommandClient(.log)
    @Published public var extensionProfileLoading = true
    @Published public var extensionProfile: ExtensionProfile?
    @Published public var emptyProfiles = false

    public let profileUpdate = ObjectWillChangePublisher()
    public let selectedProfileUpdate = ObjectWillChangePublisher()
    public let openSettings = ObjectWillChangePublisher()

    public init() {}

    deinit {
        logClient.disconnect()
    }

    public func postReload() {
        Task {
            await reload()
        }
    }

    @MainActor
    public func reload() async {
        if let newProfile = try? await ExtensionProfile.load() {
            if extensionProfile == nil || extensionProfile?.status == .invalid {
                extensionProfile?.unregister()
                newProfile.register()
                extensionProfile = newProfile
                extensionProfileLoading = false
            }
        } else {
            extensionProfile?.unregister()
            extensionProfile = nil
            extensionProfileLoading = false
        }
    }

    private var logRetentionCount = 0

    public func retainLog() {
        logRetentionCount += 1
        connectLog()
    }

    public func releaseLog() {
        logRetentionCount = max(0, logRetentionCount - 1)
        if logRetentionCount == 0 {
            logClient.disconnect(clearState: false)
        }
    }

    public func connectLog() {
        guard logRetentionCount > 0, let profile = extensionProfile else {
            return
        }
        if profile.status.isConnectedStrict, !logClient.isConnected {
            logClient.connect()
        }
    }
}
