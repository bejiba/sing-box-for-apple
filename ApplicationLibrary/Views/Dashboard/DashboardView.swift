import Libbox
import Library
import NetworkExtension
import SwiftUI

@MainActor
public struct DashboardView: View {
    #if os(macOS)
        @Environment(\.controlActiveState) private var controlActiveState
        @State private var isLoading = true
        @State private var systemExtensionInstalled = true
    #endif

    public init() {}
    public var body: some View {
        viewBuilder {
            #if os(macOS)
                if Variant.useSystemExtension {
                    viewBuilder {
                        if !systemExtensionInstalled {
                            FormView {
                                InstallSystemExtensionButton {
                                    await reload()
                                }
                            }
                        } else {
                            DashboardView0()
                        }
                    }.onAppear {
                        Task {
                            await reload()
                        }
                    }
                } else {
                    DashboardView0()
                }
            #else
                DashboardView0()
            #endif
        }
        #if os(macOS)
        .onChangeCompat(of: controlActiveState) { newValue in
            if newValue != .inactive {
                if Variant.useSystemExtension {
                    if !isLoading {
                        Task {
                            await reload()
                        }
                    }
                }
            }
        }
        #endif
    }

    #if os(macOS)
        private nonisolated func reload() async {
            let systemExtensionInstalled = await SystemExtension.isInstalled()
            await MainActor.run {
                self.systemExtensionInstalled = systemExtensionInstalled
                isLoading = false
            }
        }
    #endif

    struct DashboardView0: View {
        @EnvironmentObject private var environments: ExtensionEnvironments

        var body: some View {
            if ApplicationLibrary.inPreview {
                ActiveDashboardView()
            } else if environments.extensionProfileLoading {
                ProgressView()
            } else if let profile = environments.extensionProfile {
                DashboardView1().environmentObject(profile)
            } else {
                FormView {
                    InstallProfileButton {
                        await environments.reload()
                    }
                }
            }
        }
    }

    struct DashboardView1: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        @EnvironmentObject private var profile: ExtensionProfile
        @State private var alert: Alert?
        @State private var previousStatus: NEVPNStatus = .invalid

        var body: some View {
            VStack {
                ActiveDashboardView()
            }
            .alertBinding($alert)
            .onAppear {
                previousStatus = profile.status
            }
            .onChangeCompat(of: profile.status) { newValue in
                let oldStatus = previousStatus
                previousStatus = newValue
                if newValue == .disconnecting || newValue == .connected {
                    Task {
                        await checkServiceError()
                    }
                } else if newValue == .disconnected && (oldStatus == .connected || oldStatus == .reasserting) {
                    Task {
                        await handleDisconnectNotice()
                    }
                }
            }
        }

        private nonisolated func checkServiceError() async {
            var error: NSError?
            let message = LibboxReadServiceError(&error)
            if error != nil {
                return
            }
            guard let messageValue = message?.value, !messageValue.isEmpty else {
                return
            }
            await MainActor.run {
                alert = Alert(title: Text("Service Error"), message: Text(messageValue))
            }
        }

        private nonisolated func handleDisconnectNotice() async {
            var error: NSError?
            let serviceError = LibboxReadServiceError(&error)
            if error == nil, let messageValue = serviceError?.value, !messageValue.isEmpty {
                await MainActor.run {
                    alert = Alert(title: Text("Service Error"), message: Text(messageValue))
                }
                return
            }
            let showNotice = await SharedPreferences.showDisconnectMessage.get()
            let wasManual = profile.lastStopWasManual
            if showNotice && !wasManual {
                await MainActor.run {
                    alert = Alert(
                        title: Text("VPN Disconnected"),
                        message: Text("The VPN tunnel has disconnected."),
                        dismissButton: .default(Text("OK"))
                    )
                }
            }
        }
    }
}
