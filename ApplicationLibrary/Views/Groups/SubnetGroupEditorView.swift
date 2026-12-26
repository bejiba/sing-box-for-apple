#if os(iOS) || os(macOS)
    import CoreLocation
    import Library
    import SwiftUI
    #if os(iOS)
        import UIKit
    #elseif os(macOS)
        import AppKit
    #endif

    public enum SubnetSaveOutcome {
        case hotReloaded
        case savedInactive
        case requiresRestart
    }

    @MainActor
    final class SubnetLocationPermissionHelper: NSObject, ObservableObject, CLLocationManagerDelegate {
        @Published var status: CLAuthorizationStatus
        private let manager: CLLocationManager

        override init() {
            let manager = CLLocationManager()
            self.manager = manager
            self.status = manager.authorizationStatus
            super.init()
            manager.delegate = self
        }

        var isAuthorized: Bool {
            #if os(iOS)
                return status == .authorizedWhenInUse || status == .authorizedAlways
            #elseif os(macOS)
                return status == .authorized || status == .authorizedAlways
            #else
                return false
            #endif
        }

        var isDeniedOrRestricted: Bool {
            status == .denied || status == .restricted
        }

        func requestAuthorization() {
            #if os(iOS)
                manager.requestWhenInUseAuthorization()
            #elseif os(macOS)
                manager.requestAlwaysAuthorization()
            #endif
        }

        func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
            DispatchQueue.main.async {
                self.status = manager.authorizationStatus
            }
        }

        func openSystemSettings() {
            #if os(iOS)
                if let url = URL(string: UIApplication.openSettingsURLString) {
                    UIApplication.shared.open(url)
                }
            #elseif os(macOS)
                if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_LocationServices") {
                    NSWorkspace.shared.open(url)
                }
            #endif
        }
    }

    @MainActor
    public struct SubnetGroupEditorView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        @Environment(\.dismiss) private var dismiss

        private let profileID: Int64
        private let existingGroup: SubnetGroupConfig?
        private let availableOutbounds: [String]
        private let onSaved: (SubnetSaveOutcome) -> Void
        private let onSavedTag: ((String) -> Void)?

        @State private var tag: String
        @State private var enabled: Bool
        @State private var interruptExistConnections: Bool
        @State private var defaultOutbound: String
        @State private var rules: [SubnetRuleItem]

        @State private var liveSnapshot = NetworkEnvironmentSnapshot()
        @State private var previewMonitor = NetworkEnvironmentMonitor(debounceMilliseconds: 250)
        @State private var isProbing = false
        @State private var alert: Alert?
        @StateObject private var locationHelper = SubnetLocationPermissionHelper()

        public init(
            profileID: Int64,
            existingGroup: SubnetGroupConfig?,
            initialTag: String = "Auto-Subnet",
            availableOutbounds: [String],
            onSavedTag: ((String) -> Void)? = nil,
            onSaved: @escaping (SubnetSaveOutcome) -> Void
        ) {
            self.profileID = profileID
            self.existingGroup = existingGroup
            self.availableOutbounds = availableOutbounds
            self.onSavedTag = onSavedTag
            self.onSaved = onSaved

            _tag = State(initialValue: existingGroup?.tag ?? initialTag)
            _enabled = State(initialValue: existingGroup?.enabled ?? true)
            _interruptExistConnections = State(initialValue: existingGroup?.interruptExistConnections ?? true)
            _defaultOutbound = State(initialValue: existingGroup?.defaultOutbound ?? availableOutbounds.first ?? "")
            _rules = State(initialValue: existingGroup?.rules ?? [])
        }

        private var draftGroup: SubnetGroupConfig {
            SubnetGroupConfig(
                tag: tag.trimmingCharacters(in: .whitespacesAndNewlines),
                rules: rules,
                defaultOutbound: defaultOutbound,
                interruptExistConnections: interruptExistConnections,
                enabled: enabled
            )
        }

        private var selectableOutbounds: [String] {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            var list = availableOutbounds.filter { $0 != trimmedTag }
            for rule in rules where !rule.outboundTag.isEmpty && !list.contains(rule.outboundTag) {
                list.append(rule.outboundTag)
            }
            if !defaultOutbound.isEmpty && !list.contains(defaultOutbound) {
                list.append(defaultOutbound)
            }
            return list
        }

        private var needsLocationPermission: Bool {
            rules.contains(where: { $0.type.requiresLocationPermission })
        }

        private var liveMatch: SubnetMatchResult {
            SubnetMatcher.evaluate(group: draftGroup, snapshot: liveSnapshot)
        }

        public var body: some View {
            Form {
                Section("General") {
                    TextField("Group Tag", text: $tag)
                        .disabled(existingGroup != nil)
                    Toggle("Enabled", isOn: $enabled)
                    Toggle("Interrupt Existing Connections", isOn: $interruptExistConnections)
                }

                Section {
                    diagnosticRow(label: String(localized: "TYPE"), value: liveSnapshot.type.rawValue)
                    diagnosticRow(label: String(localized: "SSID"), value: liveSnapshot.ssid ?? "-")
                    diagnosticRow(label: String(localized: "BSSID"), value: liveSnapshot.bssid ?? "-")
                    diagnosticRow(label: String(localized: "ROUTER"), value: liveSnapshot.router ?? "-")
                    HStack {
                        Text("Matched Outbound")
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                        Spacer()
                        VStack(alignment: .trailing, spacing: 2) {
                            Text(liveMatch.selectedOutbound.isEmpty ? "-" : liveMatch.selectedOutbound)
                                .font(.subheadline.weight(.semibold))
                                .foregroundColor(.accentColor)
                            if let idx = liveMatch.matchedRuleIndex {
                                Text("Rule #\(idx + 1)")
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                            } else {
                                Text("Fallback Default")
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                    Button {
                        Task { await refreshSnapshot() }
                    } label: {
                        HStack {
                            if isProbing {
                                ProgressView()
                            } else {
                                Image(systemName: "arrow.clockwise")
                            }
                            Text("Refresh Network Preview")
                        }
                    }
                } header: {
                    Text("Live Network Diagnostics")
                }

                if needsLocationPermission && !locationHelper.isAuthorized {
                    Section {
                        if locationHelper.isDeniedOrRestricted {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Location access is required by Apple to read Wi-Fi SSID and BSSID.")
                                    .font(.footnote)
                                    .foregroundColor(.secondary)
                                Button("Open System Settings") {
                                    locationHelper.openSystemSettings()
                                }
                            }
                        } else {
                            Button {
                                locationHelper.requestAuthorization()
                            } label: {
                                Label("Allow Location Access for Wi-Fi Info", systemImage: "location.fill")
                            }
                        }
                    } header: {
                        Text("Permission Required")
                    }
                }

                Section {
                    if rules.isEmpty {
                        Text("No rules yet. Traffic will always use the default outbound.")
                            .font(.footnote)
                            .foregroundColor(.secondary)
                    } else {
                        ForEach($rules) { $rule in
                            ruleRow(rule: $rule)
                        }
                        .onDelete(perform: deleteRules)
                        .onMove(perform: moveRules)
                    }
                    Button {
                        addRule()
                    } label: {
                        Label("Add Rule", systemImage: "plus.circle")
                    }
                } header: {
                    Text("Rules (Top Match Wins)")
                }

                Section {
                    if selectableOutbounds.isEmpty {
                        TextField("Default Outbound Tag", text: $defaultOutbound)
                    } else {
                        Picker("Default Outbound", selection: $defaultOutbound) {
                            ForEach(selectableOutbounds, id: \.self) { outbound in
                                Text(outbound).tag(outbound)
                            }
                        }
                    }
                } header: {
                    Text("Fallback")
                } footer: {
                    Text("When editing conditions or switching to already pre-installed outbounds, changes hot-reload immediately without restarting VPN.")
                }
            }
            .navigationTitle(existingGroup == nil ? String(localized: "New Subnet Group") : existingGroup!.tag)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if os(iOS)
                    ToolbarItem(placement: .navigationBarLeading) {
                        if existingGroup == nil {
                            Button("Cancel") {
                                dismiss()
                            }
                        }
                    }
                    ToolbarItemGroup(placement: .navigationBarTrailing) {
                        EditButton()
                        Button("Save") {
                            Task { await save() }
                        }
                    }
                #else
                    ToolbarItem(placement: .cancellationAction) {
                        if existingGroup == nil {
                            Button("Cancel") {
                                dismiss()
                            }
                        }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") {
                            Task { await save() }
                        }
                    }
                #endif
            }
            .alertBinding($alert)
            .onAppear {
                previewMonitor.start { snapshot in
                    DispatchQueue.main.async {
                        liveSnapshot = snapshot
                    }
                }
                Task { await refreshSnapshot() }
            }
            .onDisappear {
                previewMonitor.stop()
            }
        }

        private func diagnosticRow(label: String, value: String) -> some View {
            HStack {
                Text(label)
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.secondary)
                Spacer()
                Text(value)
                    .font(.system(.subheadline, design: .monospaced))
                    .textSelection(.enabled)
            }
        }

        private func ruleRow(rule: Binding<SubnetRuleItem>) -> some View {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Picker("Condition", selection: rule.type) {
                        ForEach(SubnetConditionType.allCases) { type in
                            Text(type.displayName).tag(type)
                        }
                    }
                    .labelsHidden()
                    .onChangeCompat(of: rule.wrappedValue.type) { newType in
                        if newType == .type && PhysicalNetworkType(rawValue: rule.wrappedValue.pattern.uppercased()) == nil {
                            rule.wrappedValue.pattern = PhysicalNetworkType.wifi.rawValue
                        }
                        if newType.requiresLocationPermission && !locationHelper.isAuthorized && !locationHelper.isDeniedOrRestricted {
                            locationHelper.requestAuthorization()
                        }
                    }
                    Spacer()
                }

                if rule.wrappedValue.type == .type {
                    Picker("Network Type", selection: rule.pattern) {
                        ForEach(PhysicalNetworkType.selectableCases) { netType in
                            Text(netType.rawValue).tag(netType.rawValue)
                        }
                    }
                    .pickerStyle(.segmented)
                } else {
                    TextField(placeholder(for: rule.wrappedValue.type), text: rule.pattern)
                        .font(.system(.body, design: .monospaced))
                        .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                }

                if selectableOutbounds.isEmpty {
                    TextField("Target Outbound", text: rule.outboundTag)
                } else {
                    Picker("Target Outbound", selection: rule.outboundTag) {
                        ForEach(selectableOutbounds, id: \.self) { outbound in
                            Text(outbound).tag(outbound)
                        }
                    }
                }
            }
            .padding(.vertical, 4)
        }

        private func placeholder(for type: SubnetConditionType) -> String {
            switch type {
            case .ssid:
                return String(localized: "e.g. Home-WiFi-*")
            case .bssid:
                return String(localized: "e.g. 00:1a:2b:*")
            case .router:
                return String(localized: "e.g. 192.168.1.1")
            case .type:
                return "WIFI"
            }
        }

        private func addRule() {
            let fallbackTarget = defaultOutbound.isEmpty ? (selectableOutbounds.first ?? "") : defaultOutbound
            let newRule = SubnetRuleItem(
                type: .ssid,
                pattern: "",
                outboundTag: fallbackTarget
            )
            rules.append(newRule)
            if !locationHelper.isAuthorized && !locationHelper.isDeniedOrRestricted {
                locationHelper.requestAuthorization()
            }
        }

        private func deleteRules(at offsets: IndexSet) {
            rules.remove(atOffsets: offsets)
        }

        private func moveRules(from source: IndexSet, to destination: Int) {
            rules.move(fromOffsets: source, toOffset: destination)
        }

        private func refreshSnapshot() async {
            isProbing = true
            let snapshot = await previewMonitor.probeCurrentSnapshot()
            liveSnapshot = snapshot
            isProbing = false
        }

        private func save() async {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Group tag cannot be empty."))
                return
            }
            let trimmedDefault = defaultOutbound.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedDefault.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Please select a default outbound."))
                return
            }
            if existingGroup == nil && SubnetPolicyStore.shared.groups(for: profileID).contains(where: { $0.tag == trimmedTag }) {
                alert = Alert(errorMessage: String(localized: "A Subnet group with this tag already exists."))
                return
            }

            var sanitizedRules: [SubnetRuleItem] = []
            for (index, item) in rules.enumerated() {
                let pattern = item.pattern.trimmingCharacters(in: .whitespacesAndNewlines)
                let target = item.outboundTag.trimmingCharacters(in: .whitespacesAndNewlines)
                if pattern.isEmpty {
                    alert = Alert(errorMessage: String(format: NSLocalizedString("Rule #%d has an empty match pattern.", comment: ""), index + 1))
                    return
                }
                if target.isEmpty {
                    alert = Alert(errorMessage: String(format: NSLocalizedString("Rule #%d has no target outbound selected.", comment: ""), index + 1))
                    return
                }
                sanitizedRules.append(SubnetRuleItem(id: item.id, type: item.type, pattern: pattern, outboundTag: target))
            }

            let updated = SubnetGroupConfig(
                tag: trimmedTag,
                rules: sanitizedRules,
                defaultOutbound: trimmedDefault,
                interruptExistConnections: interruptExistConnections,
                enabled: enabled
            )

            do {
                try SubnetPolicyStore.shared.upsertGroup(updated, for: profileID)
            } catch {
                alert = Alert(error)
                return
            }

            let isConnected = environments.extensionProfile?.status.isConnectedStrict == true
            onSavedTag?(trimmedTag)
            if !isConnected {
                onSaved(.savedInactive)
                dismiss()
                return
            }

            let needsRestart = SubnetPolicyStore.requiresTunnelRestart(
                previousGroup: existingGroup,
                updatedGroup: updated
            )
            if needsRestart {
                onSaved(.requiresRestart)
            } else {
                _ = await environments.extensionProfile?.reloadSubnetPolicies()
                onSaved(.hotReloaded)
            }
            dismiss()
        }
    }
#endif
