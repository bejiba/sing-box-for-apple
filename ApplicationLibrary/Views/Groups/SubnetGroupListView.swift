#if os(iOS) || os(macOS)
    import Library
    import SwiftUI

    @MainActor
    public struct SubnetGroupListView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        private let profileID: Int64

        @State private var groups: [SubnetGroupConfig] = []
        @State private var availableOutbounds: [String] = []
        @State private var isCreating = false
        @State private var alert: Alert?
        @State private var restartPromptPresented = false
        @State private var pendingToast: String?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            FormView {
                if let pendingToast {
                    Section {
                        Text(pendingToast)
                            .font(.footnote)
                            .foregroundColor(.secondary)
                    }
                }

                Section {
                    if groups.isEmpty {
                        Text("No Subnet policy groups configured for this profile.")
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(groups) { group in
                            FormNavigationLink {
                                SubnetGroupEditorView(
                                    profileID: profileID,
                                    existingGroup: group,
                                    availableOutbounds: availableOutbounds
                                ) { outcome in
                                    handleSaveOutcome(outcome)
                                }
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 4) {
                                        HStack(spacing: 6) {
                                            Text(group.tag)
                                                .font(.headline)
                                            if !group.enabled {
                                                Text("Disabled")
                                                    .font(.caption2)
                                                    .foregroundColor(.secondary)
                                                    .padding(.horizontal, 6)
                                                    .padding(.vertical, 2)
                                                    .background(Color.secondary.opacity(0.15))
                                                    .cornerRadius(4)
                                            }
                                        }
                                        Text("\(group.rules.count) rule(s) · Default: \(group.defaultOutbound.isEmpty ? "-" : group.defaultOutbound)")
                                            .font(.caption)
                                            .foregroundColor(.secondary)
                                    }
                                    Spacer()
                                }
                            }
                        }
                        .onDelete(perform: deleteGroups)
                    }
                } header: {
                    Text("Subnet Groups")
                } footer: {
                    Text("Subnet groups compile to native sing-box selector outbounds and switch automatically when your network changes without restarting the tunnel.")
                }

                Section {
                    FormButton {
                        isCreating = true
                    } label: {
                        Label("Add Subnet Group", systemImage: "plus.circle.fill")
                    }
                    .foregroundColor(.accentColor)
                }
            }
            .navigationTitle("Subnet Policy Groups")
            .sheet(isPresented: $isCreating) {
                NavigationStackCompat {
                    SubnetGroupEditorView(
                        profileID: profileID,
                        existingGroup: nil,
                        availableOutbounds: availableOutbounds
                    ) { outcome in
                        handleSaveOutcome(outcome)
                    }
                }
            }
            .confirmationDialog(
                "Restart VPN Required",
                isPresented: $restartPromptPresented,
                titleVisibility: .visible
            ) {
                Button("Restart VPN Now") {
                    Task {
                        do {
                            try await environments.extensionProfile?.restart()
                            pendingToast = String(localized: "VPN restarted with updated Subnet candidates.")
                        } catch {
                            alert = Alert(error)
                        }
                    }
                }
                Button("Later", role: .cancel) {}
            } message: {
                Text("New candidate outbound(s) were added or structural settings changed. Restart the tunnel so the core initializes the updated selector list.")
            }
            .alertBinding($alert)
            .onAppear {
                reloadData()
            }
        }

        private func reloadData() {
            groups = SubnetPolicyStore.shared.groups(for: profileID)
            Task {
                do {
                    if let profile = try await ProfileManager.get(profileID) {
                        let raw = try profile.read()
                        let tags = ConfigJSONHelper.allOutboundTags(from: raw, profileID: profileID)
                        await MainActor.run {
                            availableOutbounds = tags
                        }
                    }
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                    }
                }
            }
        }

        private func deleteGroups(at offsets: IndexSet) {
            let previous = groups
            let toRemove = offsets.map { groups[$0] }
            groups.remove(atOffsets: offsets)
            do {
                try SubnetPolicyStore.shared.saveGroups(groups, for: profileID)
                environments.profileUpdate.send()
                if environments.extensionProfile?.status.isConnectedStrict == true, !toRemove.isEmpty {
                    restartPromptPresented = true
                }
            } catch {
                groups = previous
                alert = Alert(error)
            }
        }

        private func handleSaveOutcome(_ outcome: SubnetSaveOutcome) {
            reloadData()
            environments.profileUpdate.send()
            switch outcome {
            case .hotReloaded:
                pendingToast = String(localized: "Applied immediately via hot reload.")
            case .savedInactive:
                pendingToast = String(localized: "Saved. Changes take effect the next time VPN starts.")
            case .requiresRestart:
                pendingToast = String(localized: "Saved. Restart VPN to load newly added outbounds.")
                if environments.extensionProfile?.status.isConnectedStrict == true {
                    restartPromptPresented = true
                }
            }
        }
    }
#endif
