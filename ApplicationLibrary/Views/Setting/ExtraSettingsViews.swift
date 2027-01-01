#if os(iOS) || os(macOS)
    import Foundation
    import Libbox
    import Library
    import SwiftUI
    #if os(iOS)
        import UIKit
    #endif

    // MARK: - General Settings (通用设置)

    @MainActor
    public struct GeneralSettingsView: View {
        private static let logLevels: [(key: String, labelKey: String)] = [
            ("trace", "Trace"),
            ("debug", "Debug"),
            ("info", "Info"),
            ("warn", "Warn"),
            ("error", "Error"),
            ("fatal", "Fatal"),
            ("panic", "Panic"),
        ]

        #if os(macOS)
            private static let maxAllowedLogLines = 2000
        #else
            private static let maxAllowedLogLines = 500
        #endif

        @EnvironmentObject private var environments: ExtensionEnvironments
        @State private var isLoading = true
        @State private var logLevel = "error"
        @State private var maxLogLines = 300
        @State private var systemProxyEnabled = true
        @State private var alert: Alert?

        public init() {}
        public var body: some View {
            Form {
                if isLoading {
                    ProgressView()
                } else {
                    Section {
                        Picker("Log Level", selection: $logLevel) {
                            ForEach(Self.logLevels, id: \.key) { item in
                                Text(LocalizedStringKey(item.labelKey)).tag(item.key)
                            }
                        }
                        .onChangeCompat(of: logLevel) { newValue in
                            Task {
                                await persistLogLevel(newValue)
                            }
                        }
                    }

                    Section("Advanced") {
                        Toggle("HTTP Proxy", isOn: $systemProxyEnabled)
                            .onChangeCompat(of: systemProxyEnabled) { newValue in
                                Task {
                                    await SharedPreferences.systemProxyEnabled.set(newValue)
                                }
                            }

                        Stepper(value: $maxLogLines, in: 100 ... Self.maxAllowedLogLines, step: 100) {
                            HStack {
                                Text("Max Log Lines")
                                Spacer()
                                Text("\(maxLogLines)")
                                    .foregroundColor(.secondary)
                            }
                        }
                        .onChangeCompat(of: maxLogLines) { newValue in
                            Task {
                                await SharedPreferences.maxLogLines.set(newValue)
                            }
                        }
                    }

                    Section {
                        Button(role: .destructive) {
                            Task {
                                await SharedPreferences.logLevel.set(nil)
                                await SharedPreferences.maxLogLines.set(nil)
                                await SharedPreferences.systemProxyEnabled.set(nil)
                                await load()
                            }
                        } label: {
                            Label("Reset", systemImage: "arrow.counterclockwise")
                        }
                    }
                }
            }
            .navigationTitle("General Settings")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .alertBinding($alert)
            .onAppear {
                Task { await load() }
            }
        }

        private func load() async {
            let storedLevel = await SharedPreferences.logLevel.get()
            let lines = await SharedPreferences.maxLogLines.get()
            let proxy = await SharedPreferences.systemProxyEnabled.get()
            var effectiveLevel = storedLevel
            let selectedID = await SharedPreferences.selectedProfileID.get()
            if selectedID >= 0 {
                let store = ConfigEditorStore(profileID: selectedID)
                if (try? await store.load()) != nil {
                    let profileLevel = store.logLevel.lowercased()
                    if Self.logLevels.contains(where: { $0.key == profileLevel }) {
                        effectiveLevel = profileLevel
                    }
                }
            }
            await MainActor.run {
                logLevel = Self.logLevels.contains(where: { $0.key == effectiveLevel }) ? effectiveLevel : "error"
                maxLogLines = max(100, min(lines, Self.maxAllowedLogLines))
                systemProxyEnabled = proxy
                isLoading = false
            }
        }

        private func persistLogLevel(_ newLevel: String) async {
            await SharedPreferences.logLevel.set(newLevel)
            let selectedID = await SharedPreferences.selectedProfileID.get()
            guard selectedID >= 0 else { return }
            let store = ConfigEditorStore(profileID: selectedID)
            do {
                try await store.load()
                if store.logLevel != newLevel {
                    store.logLevel = newLevel
                    try await store.save(validateKernel: true)
                    await MainActor.run {
                        environments.profileUpdate.send()
                    }
                    await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: selectedID)
                }
            } catch {
                await MainActor.run {
                    alert = Alert(error)
                }
            }
        }
    }

    // MARK: - External Controller (外部控制器)

    @MainActor
    public struct ExternalControllerView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments

        @State private var isLoading = true
        @State private var profileID: Int64 = -1
        @State private var config = ExternalControllerConfig()
        @State private var message: String?
        @State private var alert: Alert?

        public init() {}
        public var body: some View {
            Form {
                if isLoading {
                    ProgressView()
                } else if profileID < 0 {
                    Text("No profile selected.")
                        .foregroundColor(.secondary)
                } else {
                    Section {
                        Toggle("Enable External Controller", isOn: $config.enabled)
                        TextField("Address (e.g. 127.0.0.1:9090)", text: $config.address)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                                .keyboardType(.URL)
                            #endif
                            .disabled(!config.enabled)
                        TextField("Secret (Optional)", text: $config.secret)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                            .disabled(!config.enabled)
                        TextField("External UI Path (Optional)", text: $config.externalUI)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                            .disabled(!config.enabled)
                    } header: {
                        Text("Clash API")
                    } footer: {
                        Text("Writes experimental.clash_api into the currently selected profile. Reload or restart the VPN for changes to take effect.")
                    }

                    Section {
                        Button("Save") {
                            save()
                        }
                        #if os(iOS)
                            if config.enabled && !config.address.isEmpty {
                                Button("Copy Address") {
                                    UIPasteboard.general.string = "http://\(config.address)"
                                    message = String(localized: "Copied to clipboard.")
                                }
                            }
                        #endif
                    }

                    if let message {
                        Section {
                            Text(message)
                                .font(.footnote)
                                .foregroundColor(.secondary)
                        }
                    }
                }
            }
            .navigationTitle("External Controller")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .alertBinding($alert)
            .onAppear {
                Task { await load() }
            }
        }

        private func load() async {
            let selectedID = await SharedPreferences.selectedProfileID.get()
            guard selectedID >= 0 else {
                await MainActor.run {
                    profileID = -1
                    isLoading = false
                }
                return
            }
            let store = ConfigEditorStore(profileID: selectedID)
            guard (try? await store.load()) != nil,
                  let raw = try? store.formattedJSON()
            else {
                await MainActor.run {
                    profileID = -1
                    isLoading = false
                }
                return
            }
            let parsed = ConfigJSONHelper.externalController(from: raw)
            await MainActor.run {
                profileID = selectedID
                config = parsed
                isLoading = false
            }
        }

        private func save() {
            let targetProfileID = profileID
            let draftConfig = config
            guard targetProfileID >= 0 else { return }
            Task {
                do {
                    let store = ConfigEditorStore(profileID: targetProfileID)
                    try await store.load()
                    let currentRaw = try store.formattedJSON()
                    let updated = try ConfigJSONHelper.saveExternalController(draftConfig, in: currentRaw)
                    let parsedUpdated = try ConfigEditorStore.parse(updated)
                    if let experimental = parsedUpdated["experimental"] {
                        store.rootObject["experimental"] = experimental
                    } else {
                        store.rootObject.removeValue(forKey: "experimental")
                    }
                    try await store.save(validateKernel: true)
                    await MainActor.run {
                        environments.profileUpdate.send()
                        message = String(localized: "Saved. Reload profile to apply.")
                    }
                    await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: targetProfileID)
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    // MARK: - Profile Reload & Override (配置重载)

    @MainActor
    public struct ProfileReloadView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        @State private var message: String?
        @State private var alert: Alert?

        public init() {}
        public var body: some View {
            Form {
                Section {
                    Button {
                        reloadService()
                    } label: {
                        Label("Reload Current Profile", systemImage: "arrow.clockwise")
                    }
                    .disabled(environments.extensionProfile?.status.isConnectedStrict != true)

                    if let message {
                        Text(message)
                            .font(.footnote)
                            .foregroundColor(.secondary)
                    }
                } footer: {
                    Text("Triggers the running sing-box service to reload the active profile configuration.")
                }

                Section {
                    NavigationLink {
                        ProfileOverrideView()
                    } label: {
                        Label("Profile Override", systemImage: "square.dashed.inset.filled")
                    }
                }
            }
            .navigationTitle("Profile Reload")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .alertBinding($alert)
        }

        private func reloadService() {
            Task {
                do {
                    try newStandaloneCommandClient()?.serviceReload()
                    await MainActor.run {
                        message = String(localized: "Profile reloaded successfully.")
                    }
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                    }
                }
            }
        }
    }
#endif
