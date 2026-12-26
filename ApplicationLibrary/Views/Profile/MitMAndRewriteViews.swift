#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI
    #if os(iOS)
        import UIKit
    #endif

    // MARK: - MitM CA Certificate View

    @MainActor
    public struct MitMCertificateView: View {
        private let profileID: Int64
        @State private var settings = MitMSettings()
        @State private var alert: Alert?
        @State private var isGenerating = false

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                Section {
                    if settings.hasCertificate {
                        HStack {
                            Text("Common Name")
                            Spacer()
                            Text(settings.caCommonName)
                                .foregroundColor(.secondary)
                        }
                        if let created = settings.caCreatedAt {
                            HStack {
                                Text("Created")
                                Spacer()
                                Text(created, style: .date)
                                    .foregroundColor(.secondary)
                            }
                        }
                        VStack(alignment: .leading, spacing: 4) {
                            Text("SHA-256 Fingerprint")
                                .font(.caption)
                                .foregroundColor(.secondary)
                            Text(settings.caFingerprint)
                                .font(Font.system(.caption2, design: .monospaced))
                                .textSelection(.enabled)
                        }
                    } else {
                        Text("No CA certificate generated yet.")
                            .foregroundColor(.secondary)
                    }
                } header: {
                    Text("CA Certificate")
                } footer: {
                    Text("Note: Stock sing-box v1.11.0 core does not perform TLS MitM decryption. This CA certificate is generated locally for configuration readiness and export.")
                }

                Section {
                    Button {
                        generateCA()
                    } label: {
                        HStack {
                            if isGenerating {
                                ProgressView()
                            } else {
                                Image(systemName: "key.fill")
                            }
                            Text(settings.hasCertificate ? String(localized: "Regenerate CA Certificate") : String(localized: "Generate CA Certificate"))
                        }
                    }

                    if settings.hasCertificate, let pem = settings.caCertPEM {
                        ShareButtonCompat($alert) {
                            Label("Install / Export CA Certificate", systemImage: "square.and.arrow.up")
                        } itemURL: {
                            try MitMCACertificateGenerator.exportCertificateFile(certPEM: pem)
                        }

                        Button(role: .destructive) {
                            deleteCA()
                        } label: {
                            Label("Delete CA Certificate", systemImage: "trash")
                        }
                    }
                }

                Section("Trust Instructions") {
                    Text("1. Export the CA certificate and install it in Settings → General → VPN & Device Management.\n2. Enable full trust in Settings → General → About → Certificate Trust Settings.")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
            }
            .navigationTitle("CA Certificate")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .alertBinding($alert)
            .onAppear {
                settings = SurgeStyleStore.shared.mitmSettings(for: profileID)
            }
        }

        private func generateCA() {
            isGenerating = true
            let currentSettings = settings
            let profileID = self.profileID
            Task {
                do {
                    let generated = try await Task.detached(priority: .userInitiated) {
                        try MitMCACertificateGenerator.generate()
                    }.value
                    var updated = currentSettings
                    updated.caCommonName = "sing-box Local CA"
                    updated.caFingerprint = generated.fingerprint
                    updated.caCreatedAt = generated.createdAt
                    updated.caCertPEM = generated.certPEM
                    updated.caKeyPEM = generated.keyPEM
                    try await Task.detached(priority: .userInitiated) {
                        try SurgeStyleStore.shared.saveMitMSettings(updated, for: profileID)
                    }.value
                    await MainActor.run {
                        settings = updated
                        isGenerating = false
                    }
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                        isGenerating = false
                    }
                }
            }
        }

        private func deleteCA() {
            var updated = settings
            updated.caFingerprint = ""
            updated.caCreatedAt = nil
            updated.caCertPEM = nil
            updated.caKeyPEM = nil
            do {
                try SurgeStyleStore.shared.saveMitMSettings(updated, for: profileID)
                settings = updated
            } catch {
                alert = Alert(error)
            }
        }
    }

    // MARK: - MitM Hostnames

    @MainActor
    public struct MitMHostnamesView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        private let profileID: Int64
        @State private var hostnames: [String] = []
        @State private var newHostname = ""
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                Section {
                    HStack {
                        TextField("e.g. *.example.com", text: $newHostname)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                                .keyboardType(.URL)
                            #endif
                            .onSubmit {
                                addHostname()
                            }
                        Button("Add") {
                            addHostname()
                        }
                        .disabled(newHostname.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                } header: {
                    Text("Add Hostname")
                }

                Section {
                    if hostnames.isEmpty {
                        Text("No MitM hostnames configured.")
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(hostnames, id: \.self) { host in
                            Text(host)
                                .font(Font.system(.body, design: .monospaced))
                        }
                        .onDelete(perform: deleteHostnames)
                    }
                } header: {
                    Text("Hostnames")
                } footer: {
                    Text("Saved locally per profile. Note: Stock sing-box v1.11.0 core does not perform HTTPS MitM decryption.")
                }
            }
            .navigationTitle("Hostnames")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
            .alertBinding($alert)
            .onAppear {
                hostnames = SurgeStyleStore.shared.mitmSettings(for: profileID).hostnames
            }
        }

        private func addHostname() {
            let trimmed = newHostname.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            if !hostnames.contains(trimmed) {
                hostnames.append(trimmed)
                do {
                    try SurgeStyleStore.shared.saveHostnames(hostnames, for: profileID)
                    newHostname = ""
                    environments.profileUpdate.send()
                } catch {
                    hostnames.removeAll { $0 == trimmed }
                    alert = Alert(error)
                }
            } else {
                newHostname = ""
            }
        }

        private func deleteHostnames(at offsets: IndexSet) {
            let previous = hostnames
            hostnames.remove(atOffsets: offsets)
            do {
                try SurgeStyleStore.shared.saveHostnames(hostnames, for: profileID)
                environments.profileUpdate.send()
            } catch {
                hostnames = previous
                alert = Alert(error)
            }
        }
    }

    // MARK: - Rewrite Rules

    @MainActor
    public struct RewriteRulesView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        private let profileID: Int64
        @State private var rules: [RewriteRuleItem] = []
        @State private var isCreating = false
        @State private var editingRule: RewriteRuleItem?
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                Section {
                    if rules.isEmpty {
                        Text("No rewrite rules configured.")
                            .foregroundColor(.secondary)
                    } else {
                        ForEach($rules) { $rule in
                            HStack {
                                Button {
                                    editingRule = rule
                                } label: {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(rule.pattern)
                                            .font(Font.system(.subheadline, design: .monospaced))
                                            .foregroundColor(.primary)
                                            .lineLimit(1)
                                        Text("\(rule.type.displayName)\(rule.target.isEmpty ? "" : " → \(rule.target)")")
                                            .font(.caption)
                                            .foregroundColor(.secondary)
                                            .lineLimit(1)
                                    }
                                }
                                .buttonStyle(.plain)
                                Spacer()
                                Toggle("", isOn: $rule.enabled)
                                    .labelsHidden()
                                    .onChangeCompat(of: rule.enabled) { _ in
                                        persist()
                                    }
                            }
                        }
                        .onDelete(perform: deleteRules)
                    }
                } footer: {
                    Text("Saved locally per profile. Note: Stock sing-box v1.11.0 core does not execute HTTP rewrite or script rules.")
                }
            }
            .navigationTitle("Rewrite")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                    }
                }
            #endif
            .sheet(isPresented: $isCreating) {
                NavigationStackCompat {
                    RewriteRuleEditorSheet(initial: nil) { newRule in
                        rules.append(newRule)
                        persist()
                    }
                }
            }
            .sheet(item: $editingRule) { rule in
                NavigationStackCompat {
                    RewriteRuleEditorSheet(initial: rule) { updated in
                        if let idx = rules.firstIndex(where: { $0.id == updated.id }) {
                            rules[idx] = updated
                            persist()
                        }
                    }
                }
            }
            .alertBinding($alert)
            .onAppear {
                rules = SurgeStyleStore.shared.rewriteRules(for: profileID)
            }
        }

        private func persist() {
            do {
                try SurgeStyleStore.shared.saveRewriteRules(rules, for: profileID)
                environments.profileUpdate.send()
            } catch {
                alert = Alert(error)
            }
        }

        private func deleteRules(at offsets: IndexSet) {
            rules.remove(atOffsets: offsets)
            persist()
        }
    }

    @MainActor
    private struct RewriteRuleEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        let initial: RewriteRuleItem?
        let onSave: (RewriteRuleItem) -> Void

        @State private var pattern = ""
        @State private var type = RewriteRuleType.redirect302
        @State private var target = ""
        @State private var note = ""
        @State private var enabled = true
        @State private var hasLoaded = false

        var body: some View {
            Form {
                TextField("URL Regex Pattern", text: $pattern)
                    .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                Picker("Type", selection: $type) {
                    ForEach(RewriteRuleType.allCases) { t in
                        Text(t.displayName).tag(t)
                    }
                }
                if type != .reject {
                    TextField("Target / Replacement", text: $target)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                TextField("Note (Optional)", text: $note)
                Toggle("Enabled", isOn: $enabled)
            }
            .navigationTitle(initial == nil ? String(localized: "New Rewrite Rule") : String(localized: "Edit Rewrite Rule"))
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Save") { save() }
                            .disabled(pattern.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { save() }
                            .disabled(pattern.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            #endif
            .onAppear {
                guard !hasLoaded else { return }
                hasLoaded = true
                if let initial {
                    pattern = initial.pattern
                    type = initial.type
                    target = initial.target
                    note = initial.note
                    enabled = initial.enabled
                }
            }
        }

        private func save() {
            let item = RewriteRuleItem(
                id: initial?.id ?? UUID(),
                pattern: pattern.trimmingCharacters(in: .whitespacesAndNewlines),
                type: type,
                target: target.trimmingCharacters(in: .whitespacesAndNewlines),
                enabled: enabled,
                note: note.trimmingCharacters(in: .whitespacesAndNewlines)
            )
            onSave(item)
            dismiss()
        }
    }

    // MARK: - Rewrite History

    @MainActor
    public struct RewriteHistoryView: View {
        private let profileID: Int64
        @State private var history: [RewriteHistoryItem] = []
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                if history.isEmpty {
                    Section {
                        Text("No rewrite history recorded.")
                            .foregroundColor(.secondary)
                    } footer: {
                        Text("Note: Stock sing-box v1.11.0 core does not perform HTTPS MitM decryption or HTTP rewrite interception, so no rewrite records will be generated at runtime.")
                    }
                } else {
                    ForEach(history) { item in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(item.url)
                                .font(Font.system(.subheadline, design: .monospaced))
                                .lineLimit(2)
                            HStack {
                                Text(item.action)
                                    .font(.caption.weight(.semibold))
                                    .foregroundColor(.accentColor)
                                Spacer()
                                Text(item.timestamp, style: .time)
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Rewrite Records")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Clear", role: .destructive) {
                            clearHistory()
                        }
                        .disabled(history.isEmpty)
                    }
                }
            #endif
            .alertBinding($alert)
            .onAppear {
                history = SurgeStyleStore.shared.rewriteHistory(for: profileID)
            }
        }

        private func clearHistory() {
            do {
                try SurgeStyleStore.shared.clearRewriteHistory(for: profileID)
                history = []
            } catch {
                alert = Alert(error)
            }
        }
    }

    // MARK: - Modules

    @MainActor
    public struct ModulesListView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments
        private let profileID: Int64
        @State private var modules: [ModuleItem] = []
        @State private var isCreating = false
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                if modules.isEmpty {
                    Text("No modules installed.")
                        .foregroundColor(.secondary)
                } else {
                    ForEach($modules) { $module in
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(module.name)
                                    .font(.headline)
                                if !module.sourceURL.isEmpty {
                                    Text(module.sourceURL)
                                        .font(.caption2)
                                        .foregroundColor(.secondary)
                                        .lineLimit(1)
                                }
                            }
                            Spacer()
                            Toggle("", isOn: $module.enabled)
                                .labelsHidden()
                                .onChangeCompat(of: module.enabled) { _ in
                                    persist()
                                }
                        }
                    }
                    .onDelete(perform: deleteModules)
                }
            }
            .navigationTitle("Modules")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                    }
                }
            #endif
            .sheet(isPresented: $isCreating) {
                NavigationStackCompat {
                    NewModuleSheet { item in
                        modules.append(item)
                        persist()
                    }
                }
            }
            .alertBinding($alert)
            .onAppear {
                modules = SurgeStyleStore.shared.modules(for: profileID)
            }
        }

        private func persist() {
            do {
                try SurgeStyleStore.shared.saveModules(modules, for: profileID)
                environments.profileUpdate.send()
            } catch {
                alert = Alert(error)
            }
        }

        private func deleteModules(at offsets: IndexSet) {
            modules.remove(atOffsets: offsets)
            persist()
        }
    }

    @MainActor
    private struct NewModuleSheet: View {
        @Environment(\.dismiss) private var dismiss
        let onSave: (ModuleItem) -> Void
        @State private var name = ""
        @State private var sourceURL = ""
        @State private var description = ""

        var body: some View {
            Form {
                TextField("Module Name", text: $name)
                TextField("Source URL (Optional)", text: $sourceURL)
                    .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                    #endif
                TextField("Description", text: $description)
            }
            .navigationTitle("New Module")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Save") {
                            onSave(ModuleItem(
                                name: name.trimmingCharacters(in: .whitespacesAndNewlines),
                                sourceURL: sourceURL.trimmingCharacters(in: .whitespacesAndNewlines),
                                description: description.trimmingCharacters(in: .whitespacesAndNewlines)
                            ))
                            dismiss()
                        }
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") {
                            onSave(ModuleItem(
                                name: name.trimmingCharacters(in: .whitespacesAndNewlines),
                                sourceURL: sourceURL.trimmingCharacters(in: .whitespacesAndNewlines),
                                description: description.trimmingCharacters(in: .whitespacesAndNewlines)
                            ))
                            dismiss()
                        }
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            #endif
        }
    }
#endif
