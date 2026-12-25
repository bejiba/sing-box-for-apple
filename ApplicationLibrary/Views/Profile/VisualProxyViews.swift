#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI
    #if os(iOS)
        import UIKit
    #elseif os(macOS)
        import AppKit
    #endif

    // MARK: - Proxies List (Visual Editor -> Proxies)

    @MainActor
    public struct VisualProxyListView: View {
        @Environment(\.dismiss) private var dismiss
        @EnvironmentObject private var environments: ExtensionEnvironments

        private let profileID: Int64
        @StateObject private var store: ConfigEditorStore

        @State private var proxies: [VisualOutboundItem] = []
        @State private var isLoading = true
        @State private var isCreating = false
        @State private var isImporting = false
        @State private var editingProxy: VisualOutboundItem?
        @State private var pendingDeleteTags: [String] = []
        @State private var pendingDeleteReferences: [String] = []
        @State private var showDeleteConfirmation = false
        @State private var alert: Alert?

        #if os(iOS)
            @State private var editMode = EditMode.inactive
        #endif

        public init(profileID: Int64) {
            self.profileID = profileID
            _store = StateObject(wrappedValue: ConfigEditorStore(profileID: profileID))
        }

        public var body: some View {
            List {
                if isLoading {
                    Section {
                        HStack {
                            Spacer()
                            ProgressView()
                            Spacer()
                        }
                    }
                } else if proxies.isEmpty {
                    Text("No proxies found in this profile.")
                        .foregroundColor(.secondary)
                } else {
                    Section {
                        ForEach(proxies) { proxy in
                            #if os(iOS)
                                if editMode.isEditing {
                                    proxyRow(proxy)
                                } else {
                                    Button {
                                        editingProxy = proxy
                                    } label: {
                                        proxyRow(proxy)
                                    }
                                    .buttonStyle(.plain)
                                }
                            #else
                                Button {
                                    editingProxy = proxy
                                } label: {
                                    proxyRow(proxy)
                                }
                                .buttonStyle(.plain)
                            #endif
                        }
                        .onMove(perform: moveProxies)
                        .onDelete(perform: requestDeleteProxies)
                    }
                }
            }
            #if os(iOS)
                .listStyle(.insetGrouped)
            #endif
            .navigationTitle("Proxies")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .navigationBarBackButtonHidden(true)
                .toolbar {
                    ToolbarItemGroup(placement: .navigationBarLeading) {
                        Button {
                            dismiss()
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "chevron.left")
                                    .font(.body.weight(.semibold))
                                Text("Visual Editor")
                            }
                        }

                        if !proxies.isEmpty || editMode == .active {
                            EditButton()
                        }
                    }
                    ToolbarItemGroup(placement: .navigationBarTrailing) {
                        Button {
                            isImporting = true
                        } label: {
                            Image(systemName: "link.badge.plus")
                        }
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
                    }
                }
                .environment(\.editMode, $editMode)
            #else
                .toolbar {
                    ToolbarItemGroup(placement: .primaryAction) {
                        Button {
                            isImporting = true
                        } label: {
                            Image(systemName: "link.badge.plus")
                        }
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
                    }
                }
            #endif
            .sheet(isPresented: $isImporting) {
                NavigationStackCompat {
                    VisualProxyNodeImportSheet { parsedOutbounds in
                        try await importNodes(parsedOutbounds)
                    }
                }
            }
            .sheet(isPresented: $isCreating) {
                NavigationStackCompat {
                    VisualProxyEditorSheet(initial: nil) { updatedDict, originalTag in
                        try await saveProxy(updatedDict, originalTag: originalTag)
                    }
                }
            }
            .sheet(item: $editingProxy) { proxy in
                NavigationStackCompat {
                    VisualProxyEditorSheet(initial: proxy) { updatedDict, originalTag in
                        try await saveProxy(updatedDict, originalTag: originalTag)
                    }
                }
            }
            .confirmationDialog(
                String(localized: "Referenced Outbound"),
                isPresented: $showDeleteConfirmation,
                titleVisibility: .visible
            ) {
                Button(String(localized: "Delete & Clean References"), role: .destructive) {
                    performDelete(tags: pendingDeleteTags, cleanReferences: true)
                }
                Button(String(localized: "Cancel"), role: .cancel) {
                    pendingDeleteTags = []
                    pendingDeleteReferences = []
                }
            } message: {
                Text(deleteWarningMessage)
            }
            .alertBinding($alert)
            .onAppear { reload() }
        }

        @ViewBuilder
        private func proxyRow(_ proxy: VisualOutboundItem) -> some View {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text(proxy.tag)
                        .font(.headline)
                        .foregroundColor(.primary)
                    Text("\(proxy.type) · \(proxy.server)\(proxy.serverPort > 0 ? ":\(proxy.serverPort)" : "")")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                Spacer()
                #if os(iOS)
                    if !editMode.isEditing {
                        Image(systemName: "chevron.right")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                #else
                    Image(systemName: "chevron.right")
                        .font(.caption)
                        .foregroundColor(.secondary)
                #endif
            }
            .padding(.vertical, 2)
            .contentShape(Rectangle())
        }

        private var deleteWarningMessage: String {
            let names = pendingDeleteTags.joined(separator: ", ")
            let refs = pendingDeleteReferences.joined(separator: ", ")
            return String(
                format: NSLocalizedString("%@ is referenced by: %@. Delete and remove references?", comment: ""),
                names,
                refs
            )
        }

        private func reload() {
            Task {
                do {
                    try await store.load()
                    let list = mapProxyItems(store.proxyOutbounds)
                    await MainActor.run {
                        proxies = list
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

        private func mapProxyItems(_ rawList: [[String: Any]]) -> [VisualOutboundItem] {
            rawList.compactMap { dict in
                guard let tag = dict["tag"] as? String, !tag.isEmpty else { return nil }
                let type = (dict["type"] as? String) ?? ""
                let server = (dict["server"] as? String) ?? ""
                let port = (dict["server_port"] as? Int) ?? (dict["server_port"] as? NSNumber)?.intValue ?? 0
                return VisualOutboundItem(tag: tag, type: type, server: server, serverPort: port, rawObject: dict)
            }
        }

        private func saveProxy(_ dict: [String: Any], originalTag: String?) async throws {
            try store.upsertOutbound(dict, originalTag: originalTag)
            try await store.save(validateKernel: false)
            environments.profileUpdate.send()
            reload()
        }

        private func importNodes(_ parsedOutbounds: [[String: Any]]) async throws {
            store.appendProxies(parsedOutbounds)
            try await store.save(validateKernel: false)
            environments.profileUpdate.send()
            reload()
        }

        private func moveProxies(from source: IndexSet, to destination: Int) {
            var current = store.proxyOutbounds
            current.move(fromOffsets: source, toOffset: destination)
            store.replaceProxyOutbounds(current)
            proxies = mapProxyItems(store.proxyOutbounds)
            Task {
                do {
                    try await store.save(validateKernel: false)
                    environments.profileUpdate.send()
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                        reload()
                    }
                }
            }
        }

        private func requestDeleteProxies(at offsets: IndexSet) {
            let targets = offsets.compactMap { index -> String? in
                guard index < proxies.count else { return nil }
                return proxies[index].tag
            }
            guard !targets.isEmpty else { return }

            var allRefs: [String] = []
            for tag in targets {
                allRefs.append(contentsOf: store.references(toTag: tag))
            }
            let uniqueRefs = Array(NSOrderedSet(array: allRefs)) as? [String] ?? allRefs
            if !uniqueRefs.isEmpty {
                pendingDeleteTags = targets
                pendingDeleteReferences = uniqueRefs
                showDeleteConfirmation = true
            } else {
                performDelete(tags: targets, cleanReferences: true)
            }
        }

        private func performDelete(tags: [String], cleanReferences: Bool) {
            Task {
                do {
                    for tag in tags {
                        if cleanReferences {
                            store.removeOutboundAndCleanReferences(tag: tag)
                        } else {
                            var list = store.outbounds
                            list.removeAll { ($0["tag"] as? String) == tag }
                            store.outbounds = list
                        }
                    }
                    try await store.save(validateKernel: false)
                    await MainActor.run {
                        pendingDeleteTags = []
                        pendingDeleteReferences = []
                        proxies = mapProxyItems(store.proxyOutbounds)
                        environments.profileUpdate.send()
                    }
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                        reload()
                    }
                }
            }
        }
    }

    // MARK: - Node URI Import Sheet

    @MainActor
    private struct VisualProxyNodeImportSheet: View {
        @Environment(\.dismiss) private var dismiss
        let onImport: ([[String: Any]]) async throws -> Void

        @State private var rawURIText = ""
        @State private var isImporting = false
        @State private var alert: Alert?

        private var previewResult: NodeURIParser.ParseBatchResult {
            NodeURIParser.parseMultiple(rawURIText)
        }

        var body: some View {
            Form {
                Section {
                    #if os(iOS)
                        ConfigCodeTextView(text: $rawURIText, isEditable: true)
                            .frame(minHeight: 140, maxHeight: 220)
                    #else
                        TextEditor(text: $rawURIText)
                            .font(.system(.footnote, design: .monospaced))
                            .frame(minHeight: 140, maxHeight: 220)
                    #endif

                    Button {
                        pasteFromClipboard()
                    } label: {
                        Label("Paste from Clipboard", systemImage: "doc.on.clipboard")
                    }
                } header: {
                    Text("Node Links")
                } footer: {
                    Text("Supports ss://, vmess://, vless://, trojan://, hysteria2://, hy2:// (one per line).")
                }

                let result = previewResult
                if !result.outbounds.isEmpty {
                    Section {
                        ForEach(Array(result.outbounds.enumerated()), id: \.offset) { _, node in
                            let tag = (node["tag"] as? String) ?? "-"
                            let type = (node["type"] as? String) ?? "-"
                            let server = (node["server"] as? String) ?? ""
                            let port = (node["server_port"] as? Int) ?? 0
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tag)
                                    .font(.subheadline.weight(.medium))
                                Text("\(type) · \(server):\(port)")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                    } header: {
                        Text(String(format: NSLocalizedString("Parsed Nodes (%d)", comment: ""), result.outbounds.count))
                    }
                }

                if !result.errors.isEmpty {
                    Section {
                        ForEach(Array(result.errors.enumerated()), id: \.offset) { _, msg in
                            Text(msg)
                                .font(.caption)
                                .foregroundColor(.red)
                        }
                    } header: {
                        Text("Warnings")
                    }
                }
            }
            .navigationTitle("Import Proxies")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Import") { performImport() }
                            .disabled(previewResult.outbounds.isEmpty || isImporting)
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Import") { performImport() }
                            .disabled(previewResult.outbounds.isEmpty || isImporting)
                    }
                }
            #endif
            .alertBinding($alert)
        }

        private func pasteFromClipboard() {
            #if os(iOS)
                if let str = UIPasteboard.general.string {
                    rawURIText = str
                }
            #elseif os(macOS)
                if let str = NSPasteboard.general.string(forType: .string) {
                    rawURIText = str
                }
            #endif
        }

        private func performImport() {
            let parsed = previewResult.outbounds
            guard !parsed.isEmpty else { return }
            isImporting = true
            Task {
                do {
                    try await onImport(parsed)
                    await MainActor.run {
                        isImporting = false
                        dismiss()
                    }
                } catch {
                    await MainActor.run {
                        isImporting = false
                        alert = Alert(error)
                    }
                }
            }
        }
    }

    // MARK: - Single Proxy Editor Sheet

    @MainActor
    private struct VisualProxyEditorSheet: View {
        private static let standardProtocols = [
            "shadowsocks",
            "vmess",
            "trojan",
            "hysteria",
            "vless",
            "hysteria2",
        ]

        private static let shadowsocksMethods = [
            "2022-blake3-aes-128-gcm",
            "2022-blake3-aes-256-gcm",
            "2022-blake3-chacha20-poly1305",
            "aes-128-gcm",
            "aes-192-gcm",
            "aes-256-gcm",
            "chacha20-ietf-poly1305",
            "xchacha20-ietf-poly1305",
            "none",
        ]

        @Environment(\.dismiss) private var dismiss
        let initial: VisualOutboundItem?
        let onSave: ([String: Any], String?) async throws -> Void

        @State private var rawObject: [String: Any] = [:]
        @State private var tag = ""
        @State private var type = "shadowsocks"
        @State private var server = ""
        @State private var serverPort = 443

        // Shadowsocks
        @State private var ssMethod = "2022-blake3-aes-128-gcm"
        @State private var ssPassword = ""
        @State private var ssPlugin = ""
        @State private var ssPluginOpts = ""

        // VMess / VLESS
        @State private var uuid = ""
        @State private var vmessSecurity = "auto"
        @State private var vmessAlterID = 0
        @State private var vlessFlow = ""
        @State private var packetEncoding = ""

        // Trojan / Hysteria2
        @State private var password = ""

        // Hysteria / Hysteria2
        @State private var hyProtocol = "udp"
        @State private var hyAuthStr = ""
        @State private var upMbps = ""
        @State private var downMbps = ""
        @State private var obfsType = "none"
        @State private var obfsPassword = ""

        // TLS
        @State private var tlsExpanded = false
        @State private var tlsEnabled = false
        @State private var tlsServerName = ""
        @State private var tlsInsecure = false
        @State private var tlsALPN = ""
        @State private var utlsEnabled = false
        @State private var utlsFingerprint = "chrome"
        @State private var realityEnabled = false
        @State private var realityPublicKey = ""
        @State private var realityShortID = ""

        // Transport
        @State private var transportExpanded = false
        @State private var transportType = ""
        @State private var transportPath = ""
        @State private var transportHost = ""
        @State private var transportServiceName = ""

        // Multiplex
        @State private var muxExpanded = false
        @State private var muxEnabled = false
        @State private var muxProtocol = "h2mux"
        @State private var muxMaxConnections = 4
        @State private var muxPadding = false

        // Raw JSON fallback
        @State private var rawExpanded = false
        @State private var rawJSONDraft = ""
        @State private var rawJSONError: String?

        @State private var isSaving = false
        @State private var alert: Alert?

        var body: some View {
            Form {
                Section {
                    FormRowField(title: String(localized: "Name")) {
                        TextField(String(localized: "Name"), text: $tag, prompt: Text("Required"))
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                    }

                    NavigationLink {
                        VisualProxyTypePickerView(
                            selectedType: $type,
                            supportedTypes: Self.standardProtocols
                        )
                    } label: {
                        HStack {
                            Text("Type")
                            Spacer()
                            Text(type)
                                .foregroundColor(.secondary)
                        }
                    }
                }

                Section(String(localized: "Server Info")) {
                    FormRowField(title: String(localized: "Address")) {
                        TextField(String(localized: "Address"), text: $server, prompt: Text("example.com"))
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                                .keyboardType(.URL)
                            #endif
                    }

                    FormRowField(title: String(localized: "Port")) {
                        TextField(String(localized: "Port"), value: $serverPort, format: .number)
                            .multilineTextAlignment(.trailing)
                            #if os(iOS)
                                .keyboardType(.numberPad)
                            #endif
                    }

                    protocolSpecificFields
                }

                Section {
                    DisclosureGroup(String(localized: "TLS"), isExpanded: $tlsExpanded) {
                        Toggle(String(localized: "Enable TLS"), isOn: $tlsEnabled)
                        if tlsEnabled {
                            FormRowField(title: String(localized: "SNI")) {
                                TextField("server_name", text: $tlsServerName)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                    #endif
                            }
                            Toggle(String(localized: "Allow Insecure"), isOn: $tlsInsecure)
                            FormRowField(title: "ALPN") {
                                TextField("h2,http/1.1", text: $tlsALPN)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                    #endif
                            }
                            Toggle("uTLS", isOn: $utlsEnabled)
                            if utlsEnabled {
                                Picker(String(localized: "Fingerprint"), selection: $utlsFingerprint) {
                                    ForEach(["chrome", "firefox", "safari", "ios", "android", "edge", "random", "randomized"], id: \.self) { fp in
                                        Text(fp).tag(fp)
                                    }
                                }
                            }
                            Toggle("Reality", isOn: $realityEnabled)
                            if realityEnabled {
                                FormRowField(title: "Public Key") {
                                    TextField("public_key", text: $realityPublicKey)
                                        .multilineTextAlignment(.trailing)
                                        .autocorrectionDisabledCompat(true)
                                        #if os(iOS)
                                            .textInputAutocapitalization(.never)
                                        #endif
                                }
                                FormRowField(title: "Short ID") {
                                    TextField("short_id", text: $realityShortID)
                                        .multilineTextAlignment(.trailing)
                                        .autocorrectionDisabledCompat(true)
                                        #if os(iOS)
                                            .textInputAutocapitalization(.never)
                                        #endif
                                }
                            }
                        }
                    }

                    DisclosureGroup(String(localized: "Transport"), isExpanded: $transportExpanded) {
                        Picker(String(localized: "Type"), selection: $transportType) {
                            Text(String(localized: "None")).tag("")
                            Text("ws").tag("ws")
                            Text("grpc").tag("grpc")
                            Text("http").tag("http")
                            Text("httpupgrade").tag("httpupgrade")
                            Text("quic").tag("quic")
                        }
                        if transportType == "ws" || transportType == "http" || transportType == "httpupgrade" {
                            FormRowField(title: String(localized: "Path")) {
                                TextField("/", text: $transportPath)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                    #endif
                            }
                            FormRowField(title: String(localized: "Host")) {
                                TextField("example.com", text: $transportHost)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                    #endif
                            }
                        } else if transportType == "grpc" {
                            FormRowField(title: "Service Name") {
                                TextField("service_name", text: $transportServiceName)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                    #endif
                            }
                        }
                    }

                    DisclosureGroup(String(localized: "Multiplex"), isExpanded: $muxExpanded) {
                        Toggle(String(localized: "Enable"), isOn: $muxEnabled)
                        if muxEnabled {
                            Picker(String(localized: "Protocol"), selection: $muxProtocol) {
                                Text("h2mux").tag("h2mux")
                                Text("smux").tag("smux")
                                Text("yamux").tag("yamux")
                            }
                            Stepper(value: $muxMaxConnections, in: 1 ... 16) {
                                HStack {
                                    Text(String(localized: "Max Connections"))
                                    Spacer()
                                    Text("\(muxMaxConnections)")
                                        .foregroundColor(.secondary)
                                }
                            }
                            Toggle(String(localized: "Padding"), isOn: $muxPadding)
                        }
                    }
                }

                Section {
                    DisclosureGroup(String(localized: "Raw JSON"), isExpanded: $rawExpanded) {
                        #if os(iOS)
                            ConfigCodeTextView(text: $rawJSONDraft, isEditable: true)
                                .frame(minHeight: 160, maxHeight: 240)
                        #else
                            TextEditor(text: $rawJSONDraft)
                                .font(.system(.caption, design: .monospaced))
                                .frame(minHeight: 160, maxHeight: 240)
                        #endif

                        Button(String(localized: "Apply Raw JSON to Form")) {
                            applyRawDraftToForm()
                        }
                        if let rawJSONError {
                            Text(rawJSONError)
                                .font(.caption)
                                .foregroundColor(.red)
                        }
                    }
                    .onChangeCompat(of: rawExpanded) { expanded in
                        if expanded {
                            let built = buildMergedDictionary()
                            if let formatted = try? ConfigEditorStore.serialize(built) {
                                rawJSONDraft = formatted
                                rawJSONError = nil
                            }
                        }
                    }
                }
            }
            .navigationTitle("Proxy")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Store") { save() }
                            .disabled(isSaving)
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Store") { save() }
                            .disabled(isSaving)
                    }
                }
            #endif
            .alertBinding($alert)
            .onAppear {
                loadInitial()
            }
        }

        @ViewBuilder
        private var protocolSpecificFields: some View {
            switch type.lowercased() {
            case "shadowsocks":
                NavigationLink {
                    VisualMethodPickerView(
                        title: String(localized: "Method"),
                        selected: $ssMethod,
                        options: Self.shadowsocksMethods
                    )
                } label: {
                    HStack {
                        Text(String(localized: "Method"))
                        Spacer()
                        Text(ssMethod)
                            .foregroundColor(.secondary)
                    }
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Password"), text: $ssPassword, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                FormRowField(title: String(localized: "Plugin")) {
                    TextField("obfs-local / v2ray-plugin", text: $ssPlugin)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                if !ssPlugin.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    FormRowField(title: String(localized: "Plugin Options")) {
                        TextField("obfs=http;obfs-host=...", text: $ssPluginOpts)
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                    }
                }

            case "vmess":
                FormRowField(title: "UUID") {
                    TextField("UUID", text: $uuid, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                Picker(String(localized: "Security"), selection: $vmessSecurity) {
                    ForEach(["auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero"], id: \.self) { sec in
                        Text(sec).tag(sec)
                    }
                }
                FormRowField(title: "Alter ID") {
                    TextField("0", value: $vmessAlterID, format: .number)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                Picker(String(localized: "Packet Encoding"), selection: $packetEncoding) {
                    Text(String(localized: "Default")).tag("")
                    Text("xudp").tag("xudp")
                    Text("packetaddr").tag("packetaddr")
                }

            case "vless":
                FormRowField(title: "UUID") {
                    TextField("UUID", text: $uuid, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                Picker("Flow", selection: $vlessFlow) {
                    Text(String(localized: "None")).tag("")
                    Text("xtls-rprx-vision").tag("xtls-rprx-vision")
                }
                Picker(String(localized: "Packet Encoding"), selection: $packetEncoding) {
                    Text(String(localized: "Default")).tag("")
                    Text("xudp").tag("xudp")
                    Text("packetaddr").tag("packetaddr")
                }

            case "trojan":
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Password"), text: $password, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }

            case "hysteria":
                Picker(String(localized: "Protocol"), selection: $hyProtocol) {
                    Text("udp").tag("udp")
                    Text("wechat-video").tag("wechat-video")
                    Text("faketcp").tag("faketcp")
                }
                FormRowField(title: "Auth") {
                    TextField("auth_str", text: $hyAuthStr)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                FormRowField(title: "Up (Mbps)") {
                    TextField("100", text: $upMbps)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Down (Mbps)") {
                    TextField("100", text: $downMbps)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Obfs") {
                    TextField("obfs", text: $obfsPassword)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }

            case "hysteria2":
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Password"), text: $password, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                FormRowField(title: "Up (Mbps)") {
                    TextField("100", text: $upMbps)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Down (Mbps)") {
                    TextField("100", text: $downMbps)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                Picker("Obfs", selection: $obfsType) {
                    Text(String(localized: "None")).tag("none")
                    Text("salamander").tag("salamander")
                }
                if obfsType != "none" {
                    FormRowField(title: String(localized: "Obfs Password")) {
                        TextField("obfs password", text: $obfsPassword)
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                    }
                }

            default:
                Text(String(localized: "Use Raw JSON below to inspect or edit extra fields for this protocol."))
                    .font(.caption)
                    .foregroundColor(.secondary)
            }
        }

        private func loadInitial() {
            let source = initial?.rawObject ?? [
                "type": "shadowsocks",
                "tag": "",
                "server": "",
                "server_port": 443,
                "method": "2022-blake3-aes-128-gcm",
                "password": "",
            ]
            populateFields(from: source)
        }

        private func populateFields(from dict: [String: Any]) {
            rawObject = dict
            tag = (dict["tag"] as? String) ?? ""
            type = (dict["type"] as? String) ?? "shadowsocks"
            server = (dict["server"] as? String) ?? ""
            serverPort = (dict["server_port"] as? Int) ?? (dict["server_port"] as? NSNumber)?.intValue ?? 443

            // Shadowsocks
            ssMethod = (dict["method"] as? String) ?? "2022-blake3-aes-128-gcm"
            ssPassword = (dict["password"] as? String) ?? ""
            ssPlugin = (dict["plugin"] as? String) ?? ""
            ssPluginOpts = (dict["plugin_opts"] as? String) ?? ""

            // VMess / VLESS
            uuid = (dict["uuid"] as? String) ?? ""
            vmessSecurity = (dict["security"] as? String) ?? "auto"
            vmessAlterID = (dict["alter_id"] as? Int) ?? (dict["alter_id"] as? NSNumber)?.intValue ?? 0
            vlessFlow = (dict["flow"] as? String) ?? ""
            packetEncoding = (dict["packet_encoding"] as? String) ?? ""

            // Trojan / Hysteria2
            password = (dict["password"] as? String) ?? ""

            // Hysteria / Hysteria2
            hyProtocol = (dict["protocol"] as? String) ?? "udp"
            hyAuthStr = (dict["auth_str"] as? String) ?? ""
            if let up = (dict["up_mbps"] as? Int) ?? (dict["up_mbps"] as? NSNumber)?.intValue {
                upMbps = "\(up)"
            } else {
                upMbps = ""
            }
            if let down = (dict["down_mbps"] as? Int) ?? (dict["down_mbps"] as? NSNumber)?.intValue {
                downMbps = "\(down)"
            } else {
                downMbps = ""
            }
            if let obfsDict = dict["obfs"] as? [String: Any] {
                obfsType = (obfsDict["type"] as? String) ?? "none"
                obfsPassword = (obfsDict["password"] as? String) ?? ""
            } else if let obfsStr = dict["obfs"] as? String {
                obfsType = obfsStr.isEmpty ? "none" : "salamander"
                obfsPassword = obfsStr
            } else {
                obfsType = "none"
                obfsPassword = ""
            }

            // TLS
            if let tls = dict["tls"] as? [String: Any] {
                tlsEnabled = (tls["enabled"] as? Bool) ?? false
                tlsServerName = (tls["server_name"] as? String) ?? ""
                tlsInsecure = (tls["insecure"] as? Bool) ?? false
                if let alpn = tls["alpn"] as? [String] {
                    tlsALPN = alpn.joined(separator: ",")
                } else {
                    tlsALPN = ""
                }
                if let utls = tls["utls"] as? [String: Any] {
                    utlsEnabled = (utls["enabled"] as? Bool) ?? false
                    utlsFingerprint = (utls["fingerprint"] as? String) ?? "chrome"
                } else {
                    utlsEnabled = false
                }
                if let reality = tls["reality"] as? [String: Any] {
                    realityEnabled = (reality["enabled"] as? Bool) ?? false
                    realityPublicKey = (reality["public_key"] as? String) ?? ""
                    realityShortID = (reality["short_id"] as? String) ?? ""
                } else {
                    realityEnabled = false
                }
            } else {
                tlsEnabled = false
                tlsServerName = ""
                tlsInsecure = false
                tlsALPN = ""
                utlsEnabled = false
                realityEnabled = false
            }

            // Transport
            if let transport = dict["transport"] as? [String: Any] {
                transportType = (transport["type"] as? String) ?? ""
                transportPath = (transport["path"] as? String) ?? ""
                transportServiceName = (transport["service_name"] as? String) ?? ""
                if let headers = transport["headers"] as? [String: Any], let h = headers["Host"] as? String {
                    transportHost = h
                } else if let h = transport["host"] as? String {
                    transportHost = h
                } else if let hosts = transport["host"] as? [String] {
                    transportHost = hosts.joined(separator: ",")
                } else {
                    transportHost = ""
                }
            } else {
                transportType = ""
                transportPath = ""
                transportHost = ""
                transportServiceName = ""
            }

            // Multiplex
            if let mux = dict["multiplex"] as? [String: Any] {
                muxEnabled = (mux["enabled"] as? Bool) ?? false
                muxProtocol = (mux["protocol"] as? String) ?? "h2mux"
                muxMaxConnections = (mux["max_connections"] as? Int) ?? (mux["max_connections"] as? NSNumber)?.intValue ?? 4
                muxPadding = (mux["padding"] as? Bool) ?? false
            } else {
                muxEnabled = false
                muxProtocol = "h2mux"
                muxMaxConnections = 4
                muxPadding = false
            }

            rawJSONDraft = (try? ConfigEditorStore.serialize(dict)) ?? "{}"
        }

        private func applyRawDraftToForm() {
            do {
                let parsed = try ConfigEditorStore.parse(rawJSONDraft)
                rawJSONError = nil
                populateFields(from: parsed)
            } catch {
                rawJSONError = error.localizedDescription
            }
        }

        private func buildMergedDictionary() -> [String: Any] {
            var obj = rawObject
            let lowerType = type.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let originalType = ((rawObject["type"] as? String) ?? "").lowercased()

            if !originalType.isEmpty && originalType != lowerType {
                // Remove stale protocol-specific fields when switching protocols
                let protocolKeys = [
                    "method", "password", "plugin", "plugin_opts",
                    "uuid", "security", "alter_id", "flow", "packet_encoding",
                    "protocol", "auth_str", "up_mbps", "down_mbps", "obfs",
                ]
                for key in protocolKeys {
                    obj.removeValue(forKey: key)
                }
            }

            obj["tag"] = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            obj["type"] = lowerType
            let trimmedServer = server.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedServer.isEmpty {
                obj["server"] = trimmedServer
            }
            if serverPort > 0 {
                obj["server_port"] = serverPort
            }

            switch lowerType {
            case "shadowsocks":
                obj["method"] = ssMethod
                obj["password"] = ssPassword
                let pluginTrimmed = ssPlugin.trimmingCharacters(in: .whitespacesAndNewlines)
                if pluginTrimmed.isEmpty {
                    obj.removeValue(forKey: "plugin")
                    obj.removeValue(forKey: "plugin_opts")
                } else {
                    obj["plugin"] = pluginTrimmed
                    let optsTrimmed = ssPluginOpts.trimmingCharacters(in: .whitespacesAndNewlines)
                    if optsTrimmed.isEmpty {
                        obj.removeValue(forKey: "plugin_opts")
                    } else {
                        obj["plugin_opts"] = optsTrimmed
                    }
                }

            case "vmess":
                obj["uuid"] = uuid.trimmingCharacters(in: .whitespacesAndNewlines)
                obj["security"] = vmessSecurity
                if vmessAlterID > 0 {
                    obj["alter_id"] = vmessAlterID
                } else {
                    obj.removeValue(forKey: "alter_id")
                }
                setOptionalString(&obj, key: "packet_encoding", value: packetEncoding)

            case "vless":
                obj["uuid"] = uuid.trimmingCharacters(in: .whitespacesAndNewlines)
                setOptionalString(&obj, key: "flow", value: vlessFlow)
                setOptionalString(&obj, key: "packet_encoding", value: packetEncoding)

            case "trojan":
                obj["password"] = password

            case "hysteria":
                obj["protocol"] = hyProtocol
                setOptionalString(&obj, key: "auth_str", value: hyAuthStr)
                setOptionalInt(&obj, key: "up_mbps", raw: upMbps)
                setOptionalInt(&obj, key: "down_mbps", raw: downMbps)
                setOptionalString(&obj, key: "obfs", value: obfsPassword)

            case "hysteria2":
                obj["password"] = password
                setOptionalInt(&obj, key: "up_mbps", raw: upMbps)
                setOptionalInt(&obj, key: "down_mbps", raw: downMbps)
                if obfsType != "none" {
                    var obfsDict = (obj["obfs"] as? [String: Any]) ?? [:]
                    obfsDict["type"] = obfsType
                    setOptionalString(&obfsDict, key: "password", value: obfsPassword)
                    obj["obfs"] = obfsDict
                } else {
                    obj.removeValue(forKey: "obfs")
                }

            default:
                break
            }

            // TLS (preserve extra existing keys like ech/certificate if present)
            if tlsEnabled {
                var tls = (obj["tls"] as? [String: Any]) ?? [:]
                tls["enabled"] = true
                setOptionalString(&tls, key: "server_name", value: tlsServerName)
                if tlsInsecure {
                    tls["insecure"] = true
                } else {
                    tls.removeValue(forKey: "insecure")
                }
                let alpnList = tlsALPN
                    .split(separator: ",")
                    .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
                if alpnList.isEmpty {
                    tls.removeValue(forKey: "alpn")
                } else {
                    tls["alpn"] = alpnList
                }
                if utlsEnabled {
                    var utls = (tls["utls"] as? [String: Any]) ?? [:]
                    utls["enabled"] = true
                    utls["fingerprint"] = utlsFingerprint
                    tls["utls"] = utls
                } else {
                    tls.removeValue(forKey: "utls")
                }
                if realityEnabled {
                    var reality = (tls["reality"] as? [String: Any]) ?? [:]
                    reality["enabled"] = true
                    setOptionalString(&reality, key: "public_key", value: realityPublicKey)
                    setOptionalString(&reality, key: "short_id", value: realityShortID)
                    tls["reality"] = reality
                } else {
                    tls.removeValue(forKey: "reality")
                }
                obj["tls"] = tls
            } else {
                obj.removeValue(forKey: "tls")
            }

            // Transport
            if !transportType.isEmpty {
                var transport = (obj["transport"] as? [String: Any]) ?? [:]
                transport["type"] = transportType
                if transportType == "ws" {
                    setOptionalString(&transport, key: "path", value: transportPath)
                    let hostTrimmed = transportHost.trimmingCharacters(in: .whitespacesAndNewlines)
                    if hostTrimmed.isEmpty {
                        if var headers = transport["headers"] as? [String: Any] {
                            headers.removeValue(forKey: "Host")
                            if headers.isEmpty { transport.removeValue(forKey: "headers") } else { transport["headers"] = headers }
                        }
                    } else {
                        var headers = (transport["headers"] as? [String: Any]) ?? [:]
                        headers["Host"] = hostTrimmed
                        transport["headers"] = headers
                    }
                    transport.removeValue(forKey: "service_name")
                } else if transportType == "http" {
                    setOptionalString(&transport, key: "path", value: transportPath)
                    let hosts = transportHost
                        .split(separator: ",")
                        .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                        .filter { !$0.isEmpty }
                    if hosts.isEmpty {
                        transport.removeValue(forKey: "host")
                    } else {
                        transport["host"] = hosts
                    }
                    transport.removeValue(forKey: "service_name")
                } else if transportType == "httpupgrade" {
                    setOptionalString(&transport, key: "path", value: transportPath)
                    setOptionalString(&transport, key: "host", value: transportHost)
                    transport.removeValue(forKey: "service_name")
                } else if transportType == "grpc" {
                    setOptionalString(&transport, key: "service_name", value: transportServiceName)
                    transport.removeValue(forKey: "path")
                } else {
                    transport.removeValue(forKey: "path")
                    transport.removeValue(forKey: "service_name")
                }
                obj["transport"] = transport
            } else {
                obj.removeValue(forKey: "transport")
            }

            // Multiplex
            if muxEnabled {
                var mux = (obj["multiplex"] as? [String: Any]) ?? [:]
                mux["enabled"] = true
                mux["protocol"] = muxProtocol
                mux["max_connections"] = muxMaxConnections
                if muxPadding {
                    mux["padding"] = true
                } else {
                    mux.removeValue(forKey: "padding")
                }
                obj["multiplex"] = mux
            } else {
                obj.removeValue(forKey: "multiplex")
            }

            return obj
        }

        private func setOptionalString(_ dict: inout [String: Any], key: String, value: String) {
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                dict.removeValue(forKey: key)
            } else {
                dict[key] = trimmed
            }
        }

        private func setOptionalInt(_ dict: inout [String: Any], key: String, raw: String) {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if let num = Int(trimmed), num > 0 {
                dict[key] = num
            } else {
                dict.removeValue(forKey: key)
            }
        }

        private func save() {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Tag cannot be empty."))
                return
            }
            if Self.standardProtocols.contains(type.lowercased()) {
                let trimmedServer = server.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmedServer.isEmpty else {
                    alert = Alert(errorMessage: String(localized: "Server address cannot be empty."))
                    return
                }
            }

            let merged = buildMergedDictionary()
            isSaving = true
            Task {
                do {
                    try await onSave(merged, initial?.tag)
                    await MainActor.run {
                        isSaving = false
                        dismiss()
                    }
                } catch {
                    await MainActor.run {
                        isSaving = false
                        alert = Alert(error)
                    }
                }
            }
        }
    }

    // MARK: - Subpickers & Helpers

    private struct VisualProxyTypePickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedType: String
        let supportedTypes: [String]

        var body: some View {
            List {
                ForEach(supportedTypes, id: \.self) { proto in
                    Button {
                        selectedType = proto
                        dismiss()
                    } label: {
                        HStack {
                            Text(proto)
                                .foregroundColor(.primary)
                            Spacer()
                            if selectedType.lowercased() == proto {
                                Image(systemName: "checkmark")
                                    .foregroundColor(.accentColor)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .navigationTitle("Proxy")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    private struct VisualMethodPickerView: View {
        @Environment(\.dismiss) private var dismiss
        let title: String
        @Binding var selected: String
        let options: [String]

        var body: some View {
            List {
                ForEach(options, id: \.self) { option in
                    Button {
                        selected = option
                        dismiss()
                    } label: {
                        HStack {
                            Text(option)
                                .foregroundColor(.primary)
                            Spacer()
                            if selected == option {
                                Image(systemName: "checkmark")
                                    .foregroundColor(.accentColor)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .navigationTitle(title)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    private struct FormRowField<Content: View>: View {
        let title: String
        @ViewBuilder let content: () -> Content

        var body: some View {
            HStack {
                Text(title)
                Spacer(minLength: 16)
                content()
            }
        }
    }
#endif
