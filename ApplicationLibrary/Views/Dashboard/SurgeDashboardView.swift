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

        @Binding private var profileList: [Library.ProfilePreview]
        @Binding private var selectedProfileID: Int64
        @Binding private var systemProxyAvailable: Bool
        @Binding private var systemProxyEnabled: Bool

        @StateObject private var statusClient = Library.CommandClient(.status)
        @StateObject private var clashModeClient = Library.CommandClient(.clashMode)
        @StateObject private var connectionsClient = Library.CommandClient(.connections, initialStateFilter: .active, trackObservedDNS: true)

        @State private var activeModeKey: String = "rule"
        @State private var rulesCount: Int = 0
        @State private var cachedSummaryProfileID: Int64 = -1
        @State private var mitmSettings = MitMSettings()
        @State private var showProfileSwitcher = false
        @State private var reasserting = false
        @State private var alert: Alert?

        public init(
            profileList: Binding<[Library.ProfilePreview]>,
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
            .alertBinding($alert)
            .onAppear {
                loadProfileMetadata()
                connectClientsIfNeeded()
            }
            .onDisappear {
                statusClient.disconnect()
                clashModeClient.disconnect()
                connectionsClient.scheduleDisconnectIfIdle()
            }
            .onChangeCompat(of: scenePhase) { newValue in
                if newValue == .active {
                    loadProfileMetadata()
                    connectClientsIfNeeded()
                } else if newValue == .background {
                    statusClient.disconnect()
                    clashModeClient.disconnect()
                    connectionsClient.disconnect()
                }
            }
            .onChangeCompat(of: profile.status) { newStatus in
                if newStatus.isConnectedStrict {
                    statusClient.connect()
                    clashModeClient.connect()
                    connectionsClient.connect()
                } else if !newStatus.isConnected {
                    statusClient.disconnect(clearState: true)
                    clashModeClient.disconnect(clearState: true)
                    connectionsClient.disconnect(clearState: true)
                    connectionsClient.clearObservedDNSCache()
                    environments.logClient.disconnect(clearState: false)
                }
            }
            .onChangeCompat(of: selectedProfileID) { _ in
                loadProfileMetadata(forceSummary: true)
            }
            .onReceive(environments.profileUpdate) { _ in
                loadProfileMetadata(forceSummary: true)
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

        // MARK: - Status, Speed & Traffic Row

        private var metricsRow: some View {
            let msg = isConnected ? statusClient.status : nil
            let hasTraffic = msg?.trafficAvailable ?? false
            let memoryText = msg.map { formatMemoryBytes($0.memory) } ?? "0 B"
            let goroutinesText = msg.map { "\($0.goroutines)" } ?? "0"
            let proxyUploadSpeedText = isConnected ? "\(formatBytes(connectionsClient.proxyUplinkSpeed))/s" : "0 B/s"
            let proxyDownloadSpeedText = isConnected ? "\(formatBytes(connectionsClient.proxyDownlinkSpeed))/s" : "0 B/s"
            let uplinkText = (hasTraffic ? msg.map { formatBytes($0.uplinkTotal) } : nil) ?? "0 B"
            let downlinkText = (hasTraffic ? msg.map { formatBytes($0.downlinkTotal) } : nil) ?? "0 B"

            return HStack(spacing: 8) {
                metricCard(
                    title: String(localized: "Status"),
                    row1Label: String(localized: "Memory"),
                    row1Value: memoryText,
                    row2Label: String(localized: "Goroutine"),
                    row2Value: goroutinesText
                )
                metricCard(
                    title: String(localized: "Traffic"),
                    row1Label: String(localized: "Uplink"),
                    row1Value: proxyUploadSpeedText,
                    row2Label: String(localized: "Downlink"),
                    row2Value: proxyDownloadSpeedText
                )
                metricCard(
                    title: String(localized: "Traffic Total"),
                    row1Label: String(localized: "Uplink"),
                    row1Value: uplinkText,
                    row2Label: String(localized: "Downlink"),
                    row2Value: downlinkText
                )
            }
            .fixedSize(horizontal: false, vertical: true)
        }

        private func metricCard(
            title: String,
            row1Label: String,
            row1Value: String,
            row2Label: String,
            row2Value: String
        ) -> some View {
            VStack(alignment: .leading, spacing: 10) {
                Text(title)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundColor(.primary)
                    .lineLimit(1)

                VStack(spacing: 6) {
                    HStack(spacing: 4) {
                        Text(row1Label)
                            .font(.system(size: 11.5))
                            .foregroundColor(.secondary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                        Spacer(minLength: 2)
                        Text(row1Value)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(.primary)
                            .monospacedDigit()
                            .lineLimit(1)
                            .minimumScaleFactor(0.65)
                    }
                    HStack(spacing: 4) {
                        Text(row2Label)
                            .font(.system(size: 11.5))
                            .foregroundColor(.secondary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                        Spacer(minLength: 2)
                        Text(row2Value)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(.primary)
                            .monospacedDigit()
                            .lineLimit(1)
                            .minimumScaleFactor(0.65)
                    }
                }
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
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
            let activeCount: Int = {
                guard isConnected else { return 0 }
                if connectionsClient.isConnected {
                    return connectionsClient.activeConnectionCount
                }
                return Int(statusClient.status?.connectionsOut ?? 0)
            }()
            let dnsCount = isConnected ? connectionsClient.observedDNSDomainCount : 0
            return HStack(spacing: 0) {
                NavigationLink {
                    ConnectionListView(initialStateFilter: .active, sharedClient: connectionsClient)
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

                NavigationLink {
                    DNSCacheView(connectionsClient: connectionsClient, isConnected: isConnected)
                } label: {
                    quickStatCell(icon: "globe", value: "\(dnsCount)", label: String(localized: "DNS Cache"))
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
                connectionsClient.connect()
            }
        }

        private func toggleConnection() {
            Task {
                do {
                    if profile.status.isConnected {
                        try await profile.stop()
                    } else {
                        try await profile.start()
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
                    try newStandaloneCommandClient()?.setClashMode(resolved)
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
                    try newStandaloneCommandClient()?.serviceReload()
                } catch {
                    alert = Alert(error)
                }
            }
            reasserting = false
        }

        private func loadProfileMetadata(forceSummary: Bool = false) {
            let pid = selectedProfileID
            guard pid >= 0 else { return }
            mitmSettings = SurgeStyleStore.shared.mitmSettings(for: pid)
            guard forceSummary || cachedSummaryProfileID != pid else { return }
            cachedSummaryProfileID = pid
            Task {
                if let p = try? await ProfileManager.get(pid),
                   let raw = try? p.read()
                {
                    let summary = ConfigJSONHelper.summary(rawJSON: raw, profileID: pid)
                    await MainActor.run {
                        if selectedProfileID == pid {
                            rulesCount = summary.rulesCount
                        }
                    }
                }
            }
        }
    }

    // MARK: - DNS Cache View

    @MainActor
    private struct DNSCacheView: View {
        @Environment(\.scenePhase) private var scenePhase
        @EnvironmentObject private var profile: ExtensionProfile
        @ObservedObject var connectionsClient: Library.CommandClient
        let isConnected: Bool

        @State private var searchText = ""
        @State private var isFlushing = false
        @State private var statusBanner: String?
        @State private var alert: Alert?

        private var filteredRecords: [DNSCacheRecord] {
            let trimmed = searchText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !trimmed.isEmpty else {
                return connectionsClient.dnsCacheRecords
            }
            return connectionsClient.dnsCacheRecords.filter { record in
                record.domain.lowercased().contains(trimmed)
                    || record.targets.contains(where: { $0.lowercased().contains(trimmed) })
                    || record.outbound.lowercased().contains(trimmed)
                    || record.rule.lowercased().contains(trimmed)
            }
        }

        var body: some View {
            Form {
                Section {
                    Button {
                        Task {
                            await flushSystemDNS()
                        }
                    } label: {
                        HStack {
                            Label("Flush System DNS Cache", systemImage: "arrow.triangle.2.circlepath")
                            Spacer()
                            if isFlushing {
                                ProgressView()
                            }
                        }
                    }
                    .disabled(!isConnected || isFlushing)

                    Button(role: .destructive) {
                        Task {
                            await reloadCoreDNS()
                        }
                    } label: {
                        Label("Reload Core & Clear All", systemImage: "trash")
                    }
                    .disabled(!isConnected || isFlushing)

                    if let statusBanner {
                        Text(statusBanner)
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                } header: {
                    Text("Actions")
                } footer: {
                    Text("Flushing system DNS refreshes Apple tunnel DNS immediately. Reloading the core clears sing-box internal DNS cache and resets tracked entries.")
                }

                Section {
                    if !isConnected {
                        Text("VPN is not connected.")
                            .foregroundColor(.secondary)
                    } else if filteredRecords.isEmpty {
                        Text("No DNS cache records yet.")
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(filteredRecords) { record in
                            VStack(alignment: .leading, spacing: 4) {
                                HStack {
                                    Text(record.domain)
                                        .font(.system(.subheadline, design: .monospaced).weight(.medium))
                                        .foregroundColor(.primary)
                                        .lineLimit(2)
                                    Spacer()
                                    Text("\(record.queryCount)")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundColor(.secondary)
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 2)
                                        .background(Color(uiColor: .tertiarySystemFill))
                                        .cornerRadius(4)
                                }

                                if !record.targets.isEmpty {
                                    Text(record.targets.joined(separator: ", "))
                                        .font(.system(.caption, design: .monospaced))
                                        .foregroundColor(.accentColor)
                                        .lineLimit(2)
                                }

                                HStack {
                                    if !record.outbound.isEmpty {
                                        Text(record.outbound)
                                            .font(.caption2)
                                            .foregroundColor(.secondary)
                                    }
                                    if !record.rule.isEmpty {
                                        Text("· \(record.rule)")
                                            .font(.caption2)
                                            .foregroundColor(.secondary)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                    Text(record.lastSeen, style: .time)
                                        .font(.caption2)
                                        .foregroundColor(.secondary)
                                }
                            }
                            .padding(.vertical, 2)
                            .contextMenu {
                                Button {
                                    UIPasteboard.general.string = record.domain
                                } label: {
                                    Label("Copy Domain", systemImage: "doc.on.doc")
                                }
                                if !record.targets.isEmpty {
                                    Button {
                                        UIPasteboard.general.string = record.targets.joined(separator: "\n")
                                    } label: {
                                        Label("Copy IP", systemImage: "number")
                                    }
                                }
                            }
                        }
                    }
                } header: {
                    Text(String(format: NSLocalizedString("Observed DNS Resolutions (%d)", comment: ""), filteredRecords.count))
                }
            }
            .searchable(text: $searchText, prompt: Text("Search domain or IP"))
            .navigationTitle("DNS Cache")
            .navigationBarTitleDisplayMode(.inline)
            .alertBinding($alert)
            .onAppear {
                if scenePhase != .background {
                    connectionsClient.setDNSCacheDetailActive(true)
                    if isConnected, !connectionsClient.isConnected {
                        connectionsClient.connect()
                    }
                }
            }
            .onDisappear {
                connectionsClient.setDNSCacheDetailActive(false)
            }
            .onChangeCompat(of: scenePhase) { newPhase in
                if newPhase == .active {
                    connectionsClient.setDNSCacheDetailActive(true)
                    if isConnected, !connectionsClient.isConnected {
                        connectionsClient.connect()
                    }
                } else if newPhase == .background {
                    connectionsClient.setDNSCacheDetailActive(false)
                }
            }
        }

        private func flushSystemDNS() async {
            isFlushing = true
            defer { isFlushing = false }
            do {
                try await profile.flushDNSCache()
                statusBanner = String(localized: "System DNS cache flushed.")
            } catch {
                alert = Alert(error)
            }
        }

        private func reloadCoreDNS() async {
            isFlushing = true
            defer { isFlushing = false }
            do {
                try newStandaloneCommandClient()?.serviceReload()
                connectionsClient.clearObservedDNSCache()
                statusBanner = String(localized: "Core reloaded and DNS cache cleared.")
            } catch {
                alert = Alert(error)
            }
        }
    }
#endif
