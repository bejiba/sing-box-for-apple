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
                    let store = ConfigEditorStore(profileID: profileID)
                    try await store.load()
                    let raw = (try? store.formattedJSON()) ?? "{}"
                    let s = ConfigJSONHelper.summary(rawJSON: raw, profileID: profileID)
                    await MainActor.run {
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

    // MARK: - Shared Raw JSON Item Sheet

    @MainActor
    struct VisualRawJSONEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        let title: String
        @State private var text: String
        let onSave: (String) async throws -> Void
        @State private var alert: Alert?

        init(title: String, initialJSON: String, onSave: @escaping (String) async throws -> Void) {
            self.title = title
            _text = State(initialValue: initialJSON)
            self.onSave = onSave
        }

        var body: some View {
            VStack(spacing: 0) {
                #if os(iOS)
                    ConfigCodeTextView(text: $text, isEditable: true)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(Color(UIColor.secondarySystemGroupedBackground))
                #else
                    TextEditor(text: $text)
                        .font(Font.system(.footnote, design: .monospaced))
                        .autocorrectionDisabledCompat(true)
                        .padding(8)
                #endif
            }
            .navigationTitle(title)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Store") { save() }
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Store") { save() }
                    }
                }
            #endif
            .alertBinding($alert)
        }

        private func save() {
            do {
                let parsed = try ConfigEditorStore.parse(text)
                let formatted = try ConfigEditorStore.serialize(parsed)
                text = formatted
                Task {
                    do {
                        try await onSave(formatted)
                        await MainActor.run { dismiss() }
                    } catch {
                        await MainActor.run { alert = Alert(error) }
                    }
                }
            } catch {
                alert = Alert(error)
            }
        }
    }
#endif
