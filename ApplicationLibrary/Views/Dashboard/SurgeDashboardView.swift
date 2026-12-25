#if os(iOS)
    import Foundation
    import Libbox
    import Library
    import SwiftUI
    import UIKit

    @MainActor
    public struct SurgeDashboardView: View {
        @Environment(\.scenePhase) private var scenePhase
        @EnvironmentObject private var environments: ExtensionEnvironments
        @EnvironmentObject private var profile: ExtensionProfile

        @Binding private var profileList: [ProfilePreview]
        @Binding private var selectedProfileID: Int64
        @Binding private var systemProxyAvailable: Bool
        @Binding private var systemProxyEnabled: Bool

        @StateObject private var statusClient = CommandClient(.status)
        @StateObject private var clashModeClient = CommandClient(.clashMode)

        @State private var activeModeKey: String = "rule"
        @State private var rulesCount: Int = 0
        @State private var mitmSettings = MitMSettings()
        @State private var showProfileSwitcher = false
        @State private var showDNSInfoAlert = false
        @State private var reasserting = false
        @State private var alert: Alert?

        public init(
            profileList: Binding<[ProfilePreview]>,
            selectedProfileID: Binding<Int64>,
            systemProxyAvailable: Binding<Bool>,
            systemProxyEnabled: Binding<Bool>
        ) {
            _profileList = profileList
            _selectedProfileID = selectedProfileID
            _systemProxyAvailable = systemProxyAvailable
            _systemProxyEnabled = systemProxyEnabled
        }

        private var selectedProfileName: String {
            profileList.first(where: { $0.id == selectedProfileID })?.name
                ?? profileList.first?.name
                ?? "sing-box"
        }

        private var isConnected: Bool {
            ApplicationLibrary.inPreview || profile.status.isConnectedStrict
        }

        private var isConnectingOrDisconnecting: Bool {
            profile.status == .connecting || profile.status == .disconnecting || profile.status == .reasserting
        }

        private var cardBackground: Color {
            Color(uiColor: .secondarySystemGroupedBackground)
        }

        private var cardBorder: Color {
            Color.primary.opacity(0.05)
        }

        public var body: some View {
            ScrollView {
                VStack(spacing: 14) {
                    headerBar
                    modeSwitcherRow
                    metricsRow
                    quickStatsCard
                    mitmCard
                    rewriteCard
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 24)
            }
            .background(Color(uiColor: .systemGroupedBackground))
            .navigationBarHidden(true)
            .sheet(isPresented: $showProfileSwitcher, onDismiss: {
                loadProfileMetadata()
            }) {
                ProfileSwitcherSheet(
                    profileList: $profileList,
                    selectedProfileID: $selectedProfileID
                ) { newID in
                    reasserting = true
                    Task {
                        await switchProfile(newID)
                    }
                }
                .environmentObject(environments)
            }
            .alert(isPresented: $showDNSInfoAlert) {
                if isConnected {
                    Alert(
                        title: Text("DNS Cache"),
                        message: Text("Stock sing-box v1.10.0 does not expose DNS cache inspection via IPC. Reload the active profile to flush cached DNS entries?"),
                        primaryButton: .default(Text("Reload")) {
                            Task {
                                do {
                                    try LibboxNewStandaloneCommandClient()?.serviceReload()
                                } catch {
                                    alert = Alert(error)
                                }
                            }
                        },
                        secondaryButton: .cancel(Text("Cancel"))
                    )
                } else {
                    Alert(
                        title: Text("DNS Cache"),
                        message: Text("VPN is not connected."),
                        dismissButton: .default(Text("OK"))
                    )
                }
            }
            .alertBinding($alert)
            .onAppear {
                loadProfileMetadata()
                connectClientsIfNeeded()
            }
            .onDisappear {
                statusClient.disconnect()
                clashModeClient.disconnect()
            }
            .onChangeCompat(of: scenePhase) { newValue in
                if newValue == .active {
                    loadProfileMetadata()
                    connectClientsIfNeeded()
                } else {
                    statusClient.disconnect()
                    clashModeClient.disconnect()
                }
            }
            .onChangeCompat(of: profile.status) { newStatus in
                if newStatus.isConnectedStrict {
                    statusClient.connect()
                    clashModeClient.connect()
                } else if !newStatus.isConnected {
                    statusClient.disconnect()
                    clashModeClient.disconnect()
                }
            }
            .onChangeCompat(of: selectedProfileID) { _ in
                loadProfileMetadata()
            }
            .onReceive(environments.profileUpdate) { _ in
                loadProfileMetadata()
            }
            .onReceive(clashModeClient.$clashMode) { newMode in
                let lower = newMode.lowercased()
                if lower.contains("direct") || lower.contains("直连") {
                    activeModeKey = "direct"
                } else if lower.contains("global") || lower.contains("全局") {
                    activeModeKey = "global"
                } else if lower.contains("rule") || lower.contains("规则") {
                    activeModeKey = "rule"
                }
            }
        }

        // MARK: - Top Header Bar

        private var headerBar: some View {
            HStack(spacing: 10) {
                Button {
                    showProfileSwitcher = true
                } label: {
                    HStack(spacing: 8) {
                        Text(selectedProfileName)
                            .font(.system(size: 24, weight: .regular))
                            .foregroundColor(.primary)
                            .lineLimit(1)
                        Image(systemName: "chevron.down.circle")
                            .font(.system(size: 22, weight: .regular))
                            .foregroundColor(.primary)
                    }
                }
                .buttonStyle(.plain)

                Spacer()

                Button {
                    toggleConnection()
                } label: {
                    Group {
                        if isConnectingOrDisconnecting || reasserting {
                            ProgressView()
                                .progressViewStyle(CircularProgressViewStyle(tint: .white))
                                .scaleEffect(0.85)
                        } else {
                            Text(profile.status.isConnected ? String(localized: "Stop") : String(localized: "Start"))
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundColor(.white)
                        }
                    }
                    .frame(minWidth: 104, minHeight: 36)
                    .background(
                        Capsule()
                            .fill(profile.status.isConnected ? Color(red: 0.21, green: 0.80, blue: 0.35) : Color.accentColor)
                    )
                }
                .buttonStyle(.plain)
                .disabled(environments.emptyProfiles || !profile.status.isSwitchable || reasserting)
            }
            .padding(.vertical, 4)
        }

        // MARK: - Mode Switcher (规则 / 直连 / 全局)

        private var modeSwitcherRow: some View {
            HStack(spacing: 12) {
                modeCard(key: "rule", title: String(localized: "Rule"), icon: "arrow.triangle.branch")
                modeCard(key: "direct", title: String(localized: "Direct"), icon: "arrow.triangle.merge")
                modeCard(key: "global", title: String(localized: "Global"), icon: "arrow.triangle.swap")
            }
        }

        private func modeCard(key: String, title: String, icon: String) -> some View {
            let isSelected = activeModeKey == key
            return Button {
                selectMode(key)
            } label: {
                VStack(spacing: 7) {
                    Image(systemName: icon)
                        .font(.system(size: 23, weight: .semibold))
                    Text(title)
                        .font(.system(size: 15, weight: .medium))
                }
                .foregroundColor(isSelected ? .white : .primary)
                .frame(maxWidth: .infinity, minHeight: 78)
                .background(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .fill(isSelected ? Color(red: 0.0, green: 0.48, blue: 1.0) : cardBackground)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .stroke(isSelected ? Color.clear : cardBorder, lineWidth: 1)
                )
            }
            .buttonStyle(.plain)
        }

        // MARK: - Status & Traffic Row

        private var metricsRow: some View {
            let msg = statusClient.status
            let memoryText = (isConnected && msg != nil) ? LibboxFormatMemoryBytes(msg!.memory) : "0 B"
            let proxyDownloadText = (isConnected && msg != nil) ? LibboxFormatBytes(msg!.downlinkTotal) : "0 B"
            let uplinkText = (isConnected && msg != nil) ? LibboxFormatBytes(msg!.uplinkTotal) : "0 B"
            let downlinkText = (isConnected && msg != nil) ? LibboxFormatBytes(msg!.downlinkTotal) : "0 B"

            return HStack(spacing: 12) {
                metricCard(
                    title: String(localized: "Status"),
                    row1Label: String(localized: "Memory"),
                    row1Value: memoryText,
                    row2Label: String(localized: "Proxy Download"),
                    row2Value: proxyDownloadText
                )
                metricCard(
                    title: String(localized: "Traffic"),
                    row1Label: String(localized: "Uplink"),
                    row1Value: uplinkText,
                    row2Label: String(localized: "Downlink"),
                    row2Value: downlinkText
                )
            }
        }

        private func metricCard(
            title: String,
            row1Label: String,
            row1Value: String,
            row2Label: String,
            row2Value: String
        ) -> some View {
            VStack(alignment: .leading, spacing: 12) {
                Text(title)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundColor(.primary)

                VStack(spacing: 6) {
                    HStack {
                        Text(row1Label)
                            .font(.system(size: 14))
                            .foregroundColor(.secondary)
                        Spacer()
                        Text(row1Value)
                            .font(.system(size: 14, weight: .medium))
                            .foregroundColor(.primary)
                            .monospacedDigit()
                            .lineLimit(1)
                    }
                    HStack {
                        Text(row2Label)
                            .font(.system(size: 14))
                            .foregroundColor(.secondary)
                        Spacer()
                        Text(row2Value)
                            .font(.system(size: 14, weight: .medium))
                            .foregroundColor(.primary)
                            .monospacedDigit()
                            .lineLimit(1)
                    }
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(cardBackground)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(cardBorder, lineWidth: 1)
            )
        }

        // MARK: - 3-Column Quick Stats Bar

        private var quickStatsCard: some View {
            let activeCount = (isConnected && statusClient.status != nil) ? Int(statusClient.status!.connectionsOut) : 0
            return HStack(spacing: 0) {
                NavigationLink {
                    ConnectionListView()
                } label: {
                    quickStatCell(icon: "antenna.radiowaves.left.and.right", value: "\(activeCount)", label: String(localized: "Active Connections"))
                }
                .buttonStyle(.plain)

                Divider()
                    .frame(height: 44)

                NavigationLink {
                    VisualRouteRuleListView(profileID: selectedProfileID)
                } label: {
                    quickStatCell(icon: "a.circle", value: "\(rulesCount)", label: String(localized: "Route Rules"))
                }
                .buttonStyle(.plain)

                Divider()
                    .frame(height: 44)

                Button {
                    showDNSInfoAlert = true
                } label: {
                    quickStatCell(icon: "globe", value: "0", label: String(localized: "DNS Cache"))
                }
                .buttonStyle(.plain)
            }
            .padding(.vertical, 12)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(cardBackground)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(cardBorder, lineWidth: 1)
            )
        }

        private func quickStatCell(icon: String, value: String, label: String) -> some View {
            VStack(spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: icon)
                        .font(.system(size: 19))
                        .foregroundColor(.accentColor)
                    Spacer(minLength: 4)
                    Text(value)
                        .font(.system(size: 16, weight: .medium))
                        .foregroundColor(.primary)
                        .monospacedDigit()
                }
                .padding(.horizontal, 14)

                Text(label)
                    .font(.system(size: 14))
                    .foregroundColor(.primary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }

        // MARK: - MitM Card

        private var mitmCard: some View {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    Image(systemName: "lock.slash.fill")
                        .font(.system(size: 18))
                        .foregroundColor(.accentColor)
                    Text("MitM")
                        .font(.system(size: 16, weight: .medium))
                        .foregroundColor(.primary)
                    Spacer()
                    Toggle("", isOn: Binding(
                        get: { mitmSettings.enabled },
                        set: { newValue in
                            mitmSettings.enabled = newValue
                            do {
                                try SurgeStyleStore.shared.saveMitMSettings(mitmSettings, for: selectedProfileID)
                            } catch {
                                alert = Alert(error)
                            }
                        }
                    ))
                    .labelsHidden()
                }

                Text("Use Man-in-the-Middle (MitM) attack to decrypt HTTPS traffic for inspection and advanced features")
                    .font(.system(size: 14))
                    .foregroundColor(.primary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .fixedSize(horizontal: false, vertical: true)

                HStack(spacing: 8) {
                    Spacer()
                    NavigationLink {
                        MitMCertificateView(profileID: selectedProfileID)
                    } label: {
                        Text("CA Certificate")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundColor(.primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(Color(uiColor: .tertiarySystemFill))
                            .cornerRadius(6)
                    }
                    .buttonStyle(.plain)

                    NavigationLink {
                        MitMHostnamesView(profileID: selectedProfileID)
                    } label: {
                        Text("Hostnames")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundColor(.primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(Color(uiColor: .tertiarySystemFill))
                            .cornerRadius(6)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(16)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(cardBackground)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(cardBorder, lineWidth: 1)
            )
        }

        // MARK: - Rewrite Card

        private var rewriteCard: some View {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    Image(systemName: "pencil.circle")
                        .font(.system(size: 19))
                        .foregroundColor(.accentColor)
                    Text("Rewrite")
                        .font(.system(size: 16, weight: .medium))
                        .foregroundColor(.primary)
                    Spacer()
                }

                Text("Redirect requests, modify request/response headers, or use script extensions")
                    .font(.system(size: 14))
                    .foregroundColor(.primary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .fixedSize(horizontal: false, vertical: true)

                HStack {
                    Spacer()
                    NavigationLink {
                        RewriteHistoryView(profileID: selectedProfileID)
                    } label: {
                        Text("Rewrite Records")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundColor(.primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(Color(uiColor: .tertiarySystemFill))
                            .cornerRadius(6)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(16)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(cardBackground)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(cardBorder, lineWidth: 1)
            )
        }

        // MARK: - Actions

        private func connectClientsIfNeeded() {
            if profile.status.isConnectedStrict {
                statusClient.connect()
                clashModeClient.connect()
            }
        }

        private func toggleConnection() {
            Task {
                do {
                    if profile.status.isConnected {
                        try await profile.stop()
                    } else {
                        try await profile.start()
                        await environments.logClient.connect()
                    }
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                    }
                }
            }
        }

        private func selectMode(_ key: String) {
            activeModeKey = key
            guard isConnected else { return }
            let candidates = clashModeClient.clashModeList
            let resolved: String
            if let match = candidates.first(where: { item in
                let lower = item.lowercased()
                switch key {
                case "direct":
                    return lower.contains("direct") || lower.contains("直连")
                case "global":
                    return lower.contains("global") || lower.contains("全局")
                default:
                    return lower.contains("rule") || lower.contains("规则")
                }
            }) {
                resolved = match
            } else {
                resolved = key
            }
            Task {
                do {
                    try LibboxNewStandaloneCommandClient()?.setClashMode(resolved)
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                    }
                }
            }
        }

        private func switchProfile(_ newProfileID: Int64) async {
            await SharedPreferences.selectedProfileID.set(newProfileID)
            environments.selectedProfileUpdate.send()
            if profile.status.isConnected {
                do {
                    try LibboxNewStandaloneCommandClient()?.serviceReload()
                } catch {
                    alert = Alert(error)
                }
            }
            reasserting = false
        }

        private func loadProfileMetadata() {
            let pid = selectedProfileID
            guard pid >= 0 else { return }
            mitmSettings = SurgeStyleStore.shared.mitmSettings(for: pid)
            Task {
                if let p = try? await ProfileManager.get(pid),
                   let raw = try? p.read()
                {
                    let summary = ConfigJSONHelper.summary(rawJSON: raw, profileID: pid)
                    await MainActor.run {
                        rulesCount = summary.rulesCount
                    }
                }
            }
        }
    }
#endif
