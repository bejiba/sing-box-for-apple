#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI

    // MARK: - Main Visual Config Editor

    @MainActor
    public struct VisualConfigEditorView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        private let profileID: Int64

        @State private var summary = ProfileVisualSummary()
        @State private var isRemoteProfile = false
        @State private var isLoading = true
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                if isLoading {
                    Section {
                        HStack {
                            Spacer()
                            ProgressView()
                            Spacer()
                        }
                    }
                } else {
                    if isRemoteProfile {
                        Section {
                            Label {
                                Text("This is a remote profile. Updating it from its subscription URL will overwrite local visual edits.")
                                    .font(.footnote)
                                    .foregroundColor(.orange)
                            } icon: {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .foregroundColor(.orange)
                            }
                        }
                    }

                    Section {
                        NavigationLink {
                            VisualProxyListView(profileID: profileID)
                        } label: {
                            editorRow(icon: "list.bullet.rectangle", title: String(localized: "Proxies"), count: summary.proxiesCount)
                        }

                        NavigationLink {
                            VisualPolicyGroupListView(profileID: profileID)
                        } label: {
                            editorRow(icon: "square.grid.2x2.fill", title: String(localized: "Policy Groups"), count: summary.groupsCount)
                        }

                        NavigationLink {
                            VisualRouteRuleListView(profileID: profileID)
                        } label: {
                            editorRow(icon: "arrow.triangle.branch", title: String(localized: "Rules"), count: summary.rulesCount)
                        }

                        NavigationLink {
                            VisualRuleSetListView(profileID: profileID)
                        } label: {
                            editorRow(icon: "tray.full.fill", title: String(localized: "Rule Sets"), count: summary.ruleSetsCount)
                        }

                        NavigationLink {
                            MitMHostnamesView(profileID: profileID)
                        } label: {
                            editorRow(icon: "globe", title: String(localized: "Hostnames"), count: summary.hostnamesCount)
                        }

                        NavigationLink {
                            RewriteRulesView(profileID: profileID)
                        } label: {
                            editorRow(icon: "pencil.circle.fill", title: String(localized: "Rewrite"), count: summary.rewritesCount)
                        }

                        NavigationLink {
                            ModulesListView(profileID: profileID)
                        } label: {
                            editorRow(icon: "shippingbox", title: String(localized: "Modules"), count: summary.modulesCount)
                        }
                    }
                }
            }
            .navigationTitle("Visual Editor")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .alertBinding($alert)
            .onAppear {
                reloadSummary()
            }
            .onReceive(environments.profileUpdate) { _ in
                reloadSummary()
            }
        }

        private func editorRow(icon: String, title: String, count: Int) -> some View {
            HStack(spacing: 12) {
                Image(systemName: icon)
                    .font(.body)
                    .foregroundColor(.accentColor)
                    .frame(width: 24, alignment: .center)
                Text(title)
                    .foregroundColor(.primary)
                Spacer()
                Text("\(count)")
                    .foregroundColor(.secondary)
                    .monospacedDigit()
            }
            .padding(.vertical, 2)
        }

        private func reloadSummary() {
            Task {
                do {
                    let profile = try await ProfileManager.get(profileID)
                    let store = ConfigEditorStore(profileID: profileID)
                    try await store.load()
                    let raw = (try? store.formattedJSON()) ?? "{}"
                    let s = ConfigJSONHelper.summary(rawJSON: raw, profileID: profileID)
                    await MainActor.run {
                        isRemoteProfile = (profile?.type == .remote)
                        summary = s
                        isLoading = false
                    }
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                        isLoading = false
                    }
                }
            }
        }
    }
#endif
