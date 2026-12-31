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
        @State private var suppressNextProfileUpdate = false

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
                        ForEach(Array(proxies.enumerated()), id: \.element.id) { index, proxy in
                            #if os(iOS)
                                Button {
                                    guard !editMode.isEditing else { return }
                                    editingProxy = proxy
                                } label: {
                                    proxyRow(proxy)
                                }
                                .buttonStyle(.plain)
                            #else
                                Button {
                                    editingProxy = proxy
                                } label: {
                                    proxyRow(proxy)
                                }
                                .buttonStyle(.plain)
                                .contextMenu {
                                    if index > 0 {
                                        Button {
                                            moveProxies(from: IndexSet(integer: index), to: index - 1)
                                        } label: {
                                            Label(String(localized: "Move Up"), systemImage: "arrow.up")
                                        }
                                    }
                                    if index < proxies.count - 1 {
                                        Button {
                                            moveProxies(from: IndexSet(integer: index), to: index + 2)
                                        } label: {
                                            Label(String(localized: "Move Down"), systemImage: "arrow.down")
                                        }
                                    }
                                    Button(role: .destructive) {
                                        requestDeleteProxies(at: IndexSet(integer: index))
                                    } label: {
                                        Label(String(localized: "Delete"), systemImage: "trash")
                                    }
                                }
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
                .toolbar {
                    ToolbarItemGroup(placement: .navigationBarTrailing) {
                        Button(editMode == .active ? String(localized: "Done") : String(localized: "Edit")) {
                            var transaction = Transaction()
                            transaction.disablesAnimations = true
                            withTransaction(transaction) {
                                editMode = editMode == .active ? .inactive : .active
                            }
                        }
                        .disabled(proxies.isEmpty && editMode != .active)
                        Button {
                            isImporting = true
                        } label: {
                            Image(systemName: "link.badge.plus")
                        }
                        .disabled(isLoading)
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
                        .disabled(isLoading)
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
                        .disabled(isLoading)
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
                        .disabled(isLoading)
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
                    VisualProxyEditorSheet(
                        initial: nil,
                        availableDetourTags: detourCandidates(excluding: nil)
                    ) { updatedDict, originalTag in
                        try await saveProxy(updatedDict, originalTag: originalTag)
                    }
                }
            }
            .sheet(item: $editingProxy) { proxy in
                NavigationStackCompat {
                    VisualProxyEditorSheet(
                        initial: proxy,
                        availableDetourTags: detourCandidates(excluding: proxy.tag)
                    ) { updatedDict, originalTag in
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
            .onReceive(environments.profileUpdate) { _ in
                if suppressNextProfileUpdate {
                    suppressNextProfileUpdate = false
                    return
                }
                reload()
            }
        }

        @ViewBuilder
        private func proxyRow(_ proxy: VisualOutboundItem) -> some View {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text(proxy.tag)
                        .font(.headline)
                        .foregroundColor(.primary)
                    Text(proxySubtitle(proxy))
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                Spacer()
                #if os(iOS)
                    Image(systemName: "chevron.right")
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .opacity(editMode.isEditing ? 0 : 1)
                        .animation(nil, value: editMode)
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

        private func detourCandidates(excluding currentTag: String?) -> [String] {
            let trimmedExcluded = currentTag?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            var seen = Set<String>()
            var result: [String] = []
            for rawTag in store.allOutboundTags {
                let trimmed = rawTag.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty, trimmed != trimmedExcluded, seen.insert(trimmed).inserted else {
                    continue
                }
                result.append(trimmed)
            }
            return result
        }

        private func proxySubtitle(_ proxy: VisualOutboundItem) -> String {
            let base = "\(proxy.type) · \(proxyEndpointSummary(proxy))"
            let detour = ((proxy.rawObject["detour"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if detour.isEmpty {
                return base
            }
            return "\(base) · via \(detour)"
        }

        private func proxyEndpointSummary(_ proxy: VisualOutboundItem) -> String {
            if proxy.type.lowercased() == "wireguard" {
                if let peers = proxy.rawObject["peers"] as? [[String: Any]], let first = peers.first {
                    let addr = (first["address"] as? String) ?? ""
                    let port = (first["port"] as? Int) ?? (first["port"] as? NSNumber)?.intValue ?? 0
                    if !addr.isEmpty && port > 0 { return "\(addr):\(port)" }
                    if !addr.isEmpty { return addr }
                }
                if let addrs = proxy.rawObject["address"] as? [String], !addrs.isEmpty {
                    return addrs.joined(separator: ",")
                }
                return "endpoint"
            }
            if proxy.serverPort > 0 {
                return "\(proxy.server):\(proxy.serverPort)"
            }
            if let ports = proxy.rawObject["server_ports"] as? [String], !ports.isEmpty {
                return "\(proxy.server):\(ports.joined(separator: ","))"
            }
            return proxy.server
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

        private func notifyProfileUpdated() {
            suppressNextProfileUpdate = true
            environments.profileUpdate.send()
        }

        private func saveProxy(_ dict: [String: Any], originalTag: String?) async throws {
            guard store.isLoaded else {
                throw NSError(domain: "VisualProxyListView", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
            }
            let previousOutbounds = store.outbounds
            let previousEndpoints = store.rootObject["endpoints"]
            let previousRoute = store.rootObject["route"]
            let previousDNS = store.rootObject["dns"]
            do {
                try store.upsertOutbound(dict, originalTag: originalTag)
                try await store.save(validateKernel: true)
            } catch {
                store.discardPendingOutboundChanges()
                store.rootObject["outbounds"] = previousOutbounds
                if let previousEndpoints { store.rootObject["endpoints"] = previousEndpoints } else { store.rootObject.removeValue(forKey: "endpoints") }
                if let previousRoute { store.rootObject["route"] = previousRoute } else { store.rootObject.removeValue(forKey: "route") }
                if let previousDNS { store.rootObject["dns"] = previousDNS } else { store.rootObject.removeValue(forKey: "dns") }
                reload()
                throw error
            }
            proxies = mapProxyItems(store.proxyOutbounds)
            notifyProfileUpdated()
            await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
        }

        private func importNodes(_ parsedOutbounds: [[String: Any]]) async throws {
            guard store.isLoaded else {
                throw NSError(domain: "VisualProxyListView", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
            }
            let previousOutbounds = store.outbounds
            let previousEndpoints = store.rootObject["endpoints"]
            do {
                store.appendProxies(parsedOutbounds)
                try await store.save(validateKernel: true)
            } catch {
                store.rootObject["outbounds"] = previousOutbounds
                if let previousEndpoints { store.rootObject["endpoints"] = previousEndpoints } else { store.rootObject.removeValue(forKey: "endpoints") }
                reload()
                throw error
            }
            proxies = mapProxyItems(store.proxyOutbounds)
            notifyProfileUpdated()
            await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
        }

        private func moveProxies(from source: IndexSet, to destination: Int) {
            guard !isLoading, store.isLoaded else { return }
            var current = store.proxyOutbounds
            current.move(fromOffsets: source, toOffset: destination)
            store.replaceProxyOutbounds(current)
            proxies = mapProxyItems(store.proxyOutbounds)
            Task {
                do {
                    try await store.save(validateKernel: true)
                    await MainActor.run {
                        notifyProfileUpdated()
                    }
                    await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                        reload()
                    }
                }
            }
        }

        private func requestDeleteProxies(at offsets: IndexSet) {
            guard !isLoading, store.isLoaded else { return }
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
                            var eps = store.endpoints
                            eps.removeAll { ($0["tag"] as? String) == tag }
                            store.endpoints = eps
                        }
                    }
                    try await store.save(validateKernel: true)
                    await MainActor.run {
                        pendingDeleteTags = []
                        pendingDeleteReferences = []
                        proxies = mapProxyItems(store.proxyOutbounds)
                        notifyProfileUpdated()
                    }
                    await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
                } catch {
                    await MainActor.run {
                        pendingDeleteTags = []
                        pendingDeleteReferences = []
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
        @State private var previewResult = NodeURIParser.ParseBatchResult(outbounds: [], errors: [])
        @State private var isImporting = false
        @State private var alert: Alert?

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
                    Text("Supports ss://, vmess://, vless://, trojan://, hysteria://, hy2://, anytls://, tuic://, socks5://, http(s)://, ssh://, naive+https://, naive+quic://, wg://, wireguard://, or WireGuard .conf.")
                }

                let result = previewResult
                if !result.outbounds.isEmpty {
                    Section {
                        ForEach(Array(result.outbounds.enumerated()), id: \.offset) { _, node in
                            let tag = (node["tag"] as? String) ?? "-"
                            let type = (node["type"] as? String) ?? "-"
                            let server = (node["server"] as? String) ?? ""
                            let endpointText: String = {
                                if type.lowercased() == "wireguard",
                                   let peers = node["peers"] as? [[String: Any]], let first = peers.first
                                {
                                    let addr = (first["address"] as? String) ?? ""
                                    let port = (first["port"] as? Int) ?? (first["port"] as? NSNumber)?.intValue ?? 0
                                    return port > 0 ? "\(addr):\(port)" : addr
                                }
                                if let port = node["server_port"] as? Int, port > 0 {
                                    return "\(server):\(port)"
                                }
                                if let ports = node["server_ports"] as? [String], !ports.isEmpty {
                                    return "\(server):\(ports.joined(separator: ","))"
                                }
                                return server
                            }()
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tag)
                                    .font(.subheadline.weight(.medium))
                                Text("\(type) · \(endpointText)")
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
            .onChangeCompat(of: rawURIText) { newValue in
                previewResult = NodeURIParser.parseMultiple(newValue)
            }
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
            "vless",
            "trojan",
            "hysteria",
            "hysteria2",
            "anytls",
            "tuic",
            "socks",
            "http",
            "ssh",
            "shadowtls",
            "naive",
            "wireguard",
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
        let availableDetourTags: [String]
        let onSave: ([String: Any], String?) async throws -> Void

        @State private var rawObject: [String: Any] = [:]
        @State private var hasLoaded = false
        @State private var tag = ""
        @State private var type = "shadowsocks"
        @State private var detour = ""
        @State private var server = ""
        @State private var serverPortText = "443"

        // Shared Password (Shadowsocks / Trojan / Hysteria2)
        @State private var password = ""

        // Shadowsocks
        @State private var ssMethod = "2022-blake3-aes-128-gcm"
        @State private var ssPlugin = ""
        @State private var ssPluginOpts = ""

        // VMess / VLESS
        @State private var uuid = ""
        @State private var vmessSecurity = "auto"
        @State private var vmessAlterIDText = "0"
        @State private var vlessFlow = ""
        @State private var packetEncoding = ""

        // Hysteria (v1) / Hysteria2
        @State private var hyProtocol = "udp"
        @State private var hyAuthStr = ""
        @State private var hyObfs = ""
        @State private var upMbps = ""
        @State private var downMbps = ""
        @State private var hy2ObfsType = "none"
        @State private var hy2ObfsPassword = ""
        @State private var hy2ServerPorts = ""
        @State private var hy2HopInterval = ""

        // Additional v1.15.0-beta.7 protocols
        @State private var username = ""
        @State private var socksVersion = "5"
        @State private var httpPath = ""
        @State private var udpOverTCP = false
        @State private var anytlsIdleCheckInterval = ""
        @State private var anytlsIdleTimeout = ""
        @State private var anytlsMinIdleSession = ""
        @State private var tuicCongestionControl = "bbr"
        @State private var tuicUDPRelayMode = "native"
        @State private var tuicUDPOverStream = false
        @State private var tuicZeroRTT = false
        @State private var tuicHeartbeat = ""
        @State private var shadowTLSVersion = "3"
        @State private var sshUser = ""
        @State private var sshPrivateKey = ""
        @State private var sshPrivateKeyPassphrase = ""
        @State private var sshHostKey = ""
        @State private var sshClientVersion = ""
        @State private var naiveQUIC = false
        @State private var naiveQUICCongestionControl = ""
        @State private var naiveInsecureConcurrency = ""
        @State private var wgAddress = ""
        @State private var wgPrivateKey = ""
        @State private var wgMTU = ""
        @State private var wgListenPort = ""
        @State private var wgPeerAddress = ""
        @State private var wgPeerPort = "51820"
        @State private var wgPeerPublicKey = ""
        @State private var wgPeerPresharedKey = ""
        @State private var wgPeerAllowedIPs = "0.0.0.0/0,::/0"
        @State private var wgPeerKeepalive = ""
        @State private var wgPeerReserved = ""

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
        @State private var echEnabled = false
        @State private var echConfig = ""
        @State private var echQueryServerName = ""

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
        @State private var muxUseMaxConnections = true
        @State private var muxHasExistingStreams = false
        @State private var muxPadding = false

        // Raw JSON fallback
        @State private var rawExpanded = false
        @State private var rawJSONDraft = ""
        @State private var rawJSONBaseline = ""
        @State private var rawJSONDirty = false
        @State private var formSnapshotAtRawDirty = ""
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
                            originalType: (rawObject["type"] as? String) ?? "",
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

                    NavigationLink {
                        VisualOutboundDetourPickerView(
                            selectedDetour: $detour,
                            candidateTags: availableDetourTags,
                            currentTag: tag
                        )
                    } label: {
                        HStack {
                            Text(String(localized: "Detour"))
                            Spacer()
                            Text(detour.isEmpty ? String(localized: "None") : detour)
                                .foregroundColor(.secondary)
                        }
                    }
                }

                Section {
                    if type.lowercased() != "wireguard" {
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
                            TextField(
                                String(localized: "Port"),
                                text: $serverPortText,
                                prompt: Text(isHy2PortHoppingActive ? String(localized: "Optional (using Server Ports)") : "443")
                            )
                            .multilineTextAlignment(.trailing)
                            #if os(iOS)
                                .keyboardType(.numberPad)
                            #endif
                        }
                    }

                    protocolSpecificFields
                } header: {
                    Text(String(localized: "Server Info"))
                } footer: {
                    if type.lowercased() == "hysteria2" {
                        Text(String(localized: "Port hopping: enter comma-separated ports or ranges (e.g. 20000:50000 or 20000-50000). When Server Ports is set, single Port is omitted and Hop Interval defaults to 30s."))
                    } else if type.lowercased() == "wireguard" {
                        Text(String(localized: "Stored under top-level endpoints for sing-box v1.15. Additional peers in JSON are preserved losslessly."))
                    }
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
                                .onChangeCompat(of: utlsEnabled) { enabled in
                                    if !enabled && realityEnabled {
                                        realityEnabled = false
                                    }
                                }
                            if utlsEnabled {
                                Picker(String(localized: "Fingerprint"), selection: $utlsFingerprint) {
                                    ForEach(fingerprintOptions, id: \.self) { fp in
                                        Text(fp).tag(fp)
                                    }
                                }
                            }
                            Toggle("Reality", isOn: $realityEnabled)
                                .onChangeCompat(of: realityEnabled) { enabled in
                                    if enabled && !utlsEnabled {
                                        utlsEnabled = true
                                    }
                                }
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
                            Toggle("ECH", isOn: $echEnabled)
                            if echEnabled {
                                FormRowField(title: "ECH Query SNI") {
                                    TextField("query_server_name", text: $echQueryServerName)
                                        .multilineTextAlignment(.trailing)
                                        .autocorrectionDisabledCompat(true)
                                        #if os(iOS)
                                            .textInputAutocapitalization(.never)
                                        #endif
                                }
                                FormRowField(title: "ECH Config") {
                                    TextField("Base64 / PEM (optional)", text: $echConfig)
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
                            if muxHasExistingStreams {
                                Toggle(String(localized: "Use Max Connections"), isOn: $muxUseMaxConnections)
                            }
                            if muxUseMaxConnections {
                                Stepper(value: $muxMaxConnections, in: 1 ... 16) {
                                    HStack {
                                        Text(String(localized: "Max Connections"))
                                        Spacer()
                                        Text("\(muxMaxConnections)")
                                            .foregroundColor(.secondary)
                                    }
                                }
                            } else {
                                Text(String(localized: "Preserving existing min_streams / max_streams settings."))
                                    .font(.caption)
                                    .foregroundColor(.secondary)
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
                        if rawJSONDirty {
                            Button(String(localized: "Discard Raw JSON Edits"), role: .destructive) {
                                discardRawDraft()
                            }
                            Text(String(localized: "Unapplied Raw JSON edits exist. Storing will ask before overriding form changes."))
                                .font(.caption)
                                .foregroundColor(.orange)
                        }
                        if let rawJSONError {
                            Text(rawJSONError)
                                .font(.caption)
                                .foregroundColor(.red)
                        }
                    }
                    .onChangeCompat(of: rawJSONDraft) { newValue in
                        let isNowDirty = (newValue != rawJSONBaseline)
                        if isNowDirty && !rawJSONDirty {
                            formSnapshotAtRawDirty = Self.canonicalJSON(buildMergedDictionary())
                        } else if !isNowDirty {
                            formSnapshotAtRawDirty = ""
                        }
                        rawJSONDirty = isNowDirty
                    }
                    .onChangeCompat(of: rawExpanded) { expanded in
                        if expanded && !rawJSONDirty {
                            syncRawDraftFromForm()
                        }
                    }
                }
            }
            .disabled(isSaving)
            .navigationTitle("Proxy")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                            .disabled(isSaving)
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
                            .disabled(isSaving)
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Store") { save() }
                            .disabled(isSaving)
                    }
                }
            #endif
            .alertBinding($alert)
            .onAppear {
                guard !hasLoaded else { return }
                hasLoaded = true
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
                    TextField(String(localized: "Password"), text: $password, prompt: Text("Required"))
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
                    ForEach(vmessSecurityOptions, id: \.self) { sec in
                        Text(sec).tag(sec)
                    }
                }
                FormRowField(title: "Alter ID") {
                    TextField("0", text: $vmessAlterIDText, prompt: Text("0"))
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
                    TextField("obfs", text: $hyObfs)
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
                FormRowField(title: String(localized: "Server Ports")) {
                    TextField(String(localized: "Server Ports"), text: $hy2ServerPorts, prompt: Text("20000:50000"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                            .keyboardType(.numbersAndPunctuation)
                        #endif
                }
                FormRowField(title: String(localized: "Hop Interval")) {
                    TextField(
                        String(localized: "Hop Interval"),
                        text: $hy2HopInterval,
                        prompt: Text(isHy2PortHoppingActive ? "30s" : String(localized: "Requires Server Ports"))
                    )
                    .multilineTextAlignment(.trailing)
                    .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                }
                Picker("Obfs", selection: $hy2ObfsType) {
                    Text(String(localized: "None")).tag("none")
                    Text("salamander").tag("salamander")
                }
                if hy2ObfsType != "none" {
                    FormRowField(title: String(localized: "Obfs Password")) {
                        TextField("obfs password", text: $hy2ObfsPassword)
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                    }
                }

            case "anytls":
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Password"), text: $password, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                }
                FormRowField(title: "Idle Check") {
                    TextField("30s", text: $anytlsIdleCheckInterval)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Idle Timeout") {
                    TextField("30s", text: $anytlsIdleTimeout)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Min Idle Session") {
                    TextField("0", text: $anytlsMinIdleSession)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }

            case "tuic":
                FormRowField(title: "UUID") {
                    TextField("UUID", text: $uuid, prompt: Text("Required"))
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Password"), text: $password)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                Picker("Congestion Control", selection: $tuicCongestionControl) {
                    Text("bbr").tag("bbr")
                    Text("cubic").tag("cubic")
                    Text("new_reno").tag("new_reno")
                }
                Picker("UDP Relay Mode", selection: $tuicUDPRelayMode) {
                    Text("native").tag("native")
                    Text("quic").tag("quic")
                }
                Toggle("UDP over Stream", isOn: $tuicUDPOverStream)
                Toggle("Zero RTT Handshake", isOn: $tuicZeroRTT)
                FormRowField(title: "Heartbeat") {
                    TextField("10s", text: $tuicHeartbeat)
                        .multilineTextAlignment(.trailing)
                }

            case "socks":
                Picker("Version", selection: $socksVersion) {
                    Text("5").tag("5")
                    Text("4a").tag("4a")
                    Text("4").tag("4")
                }
                FormRowField(title: String(localized: "Username")) {
                    TextField(String(localized: "Optional"), text: $username)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Optional"), text: $password)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                Toggle("UDP over TCP", isOn: $udpOverTCP)

            case "http":
                FormRowField(title: String(localized: "Username")) {
                    TextField(String(localized: "Optional"), text: $username)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Optional"), text: $password)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: String(localized: "Path")) {
                    TextField("/", text: $httpPath)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }

            case "ssh":
                FormRowField(title: "User") {
                    TextField("root", text: $sshUser)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Optional"), text: $password)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Private Key") {
                    TextField(String(localized: "Optional"), text: $sshPrivateKey)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Passphrase") {
                    TextField(String(localized: "Optional"), text: $sshPrivateKeyPassphrase)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Host Key") {
                    TextField("comma-separated", text: $sshHostKey)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Client Version") {
                    TextField("SSH-2.0-...", text: $sshClientVersion)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }

            case "shadowtls":
                Picker("Version", selection: $shadowTLSVersion) {
                    Text("3").tag("3")
                    Text("2").tag("2")
                    Text("1").tag("1")
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Password"), text: $password)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }

            case "naive":
                FormRowField(title: String(localized: "Username")) {
                    TextField(String(localized: "Optional"), text: $username)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: String(localized: "Password")) {
                    TextField(String(localized: "Optional"), text: $password)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                Toggle("QUIC", isOn: $naiveQUIC)
                if naiveQUIC {
                    FormRowField(title: "QUIC Congestion") {
                        TextField("bbr / bbr2 / cubic / reno", text: $naiveQUICCongestionControl)
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                    }
                }
                FormRowField(title: "Concurrency") {
                    TextField("0", text: $naiveInsecureConcurrency)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                Toggle("UDP over TCP", isOn: $udpOverTCP)

            case "wireguard":
                FormRowField(title: "Local Address") {
                    TextField("172.16.0.2/32", text: $wgAddress)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Private Key") {
                    TextField("Required", text: $wgPrivateKey)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "MTU") {
                    TextField("1408", text: $wgMTU)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Listen Port") {
                    TextField("Optional", text: $wgListenPort)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Peer Address") {
                    TextField("example.com", text: $wgPeerAddress)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Peer Port") {
                    TextField("51820", text: $wgPeerPort)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Peer Public Key") {
                    TextField("Required", text: $wgPeerPublicKey)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Pre-Shared Key") {
                    TextField("Optional", text: $wgPeerPresharedKey)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Allowed IPs") {
                    TextField("0.0.0.0/0,::/0", text: $wgPeerAllowedIPs)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                }
                FormRowField(title: "Keepalive (s)") {
                    TextField("Optional", text: $wgPeerKeepalive)
                        .multilineTextAlignment(.trailing)
                        #if os(iOS)
                            .keyboardType(.numberPad)
                        #endif
                }
                FormRowField(title: "Reserved") {
                    TextField("0,0,0", text: $wgPeerReserved)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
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
            let parsedType = (dict["type"] as? String) ?? "shadowsocks"
            type = parsedType
            detour = ((dict["detour"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            server = (dict["server"] as? String) ?? ""
            let parsedHy2Ports = Self.parseStoredServerPorts(dict["server_ports"])
            hy2ServerPorts = parsedHy2Ports.joined(separator: ", ")
            hy2HopInterval = (dict["hop_interval"] as? String) ?? ""
            if let parsedPort = (dict["server_port"] as? Int)
                ?? (dict["server_port"] as? NSNumber)?.intValue
                ?? (dict["server_port"] as? String).flatMap({ Int($0.trimmingCharacters(in: .whitespacesAndNewlines)) }),
                parsedPort > 0
            {
                serverPortText = "\(parsedPort)"
            } else if parsedType.lowercased() == "hysteria2" && !parsedHy2Ports.isEmpty {
                serverPortText = ""
            } else if Self.standardProtocols.contains(parsedType.lowercased()) {
                serverPortText = "443"
            } else {
                serverPortText = ""
            }

            // Shared password
            password = (dict["password"] as? String) ?? ""

            // Shadowsocks
            ssMethod = (dict["method"] as? String) ?? "2022-blake3-aes-128-gcm"
            ssPlugin = (dict["plugin"] as? String) ?? ""
            ssPluginOpts = (dict["plugin_opts"] as? String) ?? ""

            // VMess / VLESS
            uuid = (dict["uuid"] as? String) ?? ""
            vmessSecurity = (dict["security"] as? String) ?? "auto"
            let parsedAlterID = (dict["alter_id"] as? Int) ?? (dict["alter_id"] as? NSNumber)?.intValue ?? 0
            vmessAlterIDText = "\(parsedAlterID)"
            vlessFlow = (dict["flow"] as? String) ?? ""
            packetEncoding = (dict["packet_encoding"] as? String) ?? ""

            // Hysteria (v1) / Hysteria2
            hyProtocol = (dict["protocol"] as? String) ?? "udp"
            hyAuthStr = (dict["auth_str"] as? String) ?? ""
            if let up = (dict["up_mbps"] as? Int) ?? (dict["up_mbps"] as? NSNumber)?.intValue {
                upMbps = "\(up)"
            } else if let upStr = dict["up"] as? String, let parsed = Self.parseMbpsString(upStr) {
                upMbps = "\(parsed)"
            } else {
                upMbps = ""
            }
            if let down = (dict["down_mbps"] as? Int) ?? (dict["down_mbps"] as? NSNumber)?.intValue {
                downMbps = "\(down)"
            } else if let downStr = dict["down"] as? String, let parsed = Self.parseMbpsString(downStr) {
                downMbps = "\(parsed)"
            } else {
                downMbps = ""
            }
            if let obfsDict = dict["obfs"] as? [String: Any] {
                hy2ObfsType = (obfsDict["type"] as? String) ?? "none"
                hy2ObfsPassword = (obfsDict["password"] as? String) ?? ""
                hyObfs = ""
            } else if let obfsStr = dict["obfs"] as? String {
                hyObfs = obfsStr
                hy2ObfsType = "none"
                hy2ObfsPassword = ""
            } else {
                hyObfs = ""
                hy2ObfsType = "none"
                hy2ObfsPassword = ""
            }

            // Additional v1.15.0-beta.7 protocols
            username = (dict["username"] as? String) ?? ""
            socksVersion = (dict["version"] as? String) ?? ((dict["version"] as? NSNumber)?.stringValue ?? (parsedType.lowercased() == "shadowtls" ? "3" : "5"))
            httpPath = (dict["path"] as? String) ?? ""
            if let uot = dict["udp_over_tcp"] as? Bool {
                udpOverTCP = uot
            } else if let uotObj = dict["udp_over_tcp"] as? [String: Any] {
                udpOverTCP = (uotObj["enabled"] as? Bool) ?? false
            } else {
                udpOverTCP = false
            }
            anytlsIdleCheckInterval = (dict["idle_session_check_interval"] as? String) ?? ""
            anytlsIdleTimeout = (dict["idle_session_timeout"] as? String) ?? ""
            anytlsMinIdleSession = (dict["min_idle_session"] as? Int).map { "\($0)" } ?? ((dict["min_idle_session"] as? NSNumber)?.stringValue ?? "")
            tuicCongestionControl = (dict["congestion_control"] as? String) ?? "bbr"
            tuicUDPRelayMode = (dict["udp_relay_mode"] as? String) ?? "native"
            tuicUDPOverStream = (dict["udp_over_stream"] as? Bool) ?? false
            tuicZeroRTT = (dict["zero_rtt_handshake"] as? Bool) ?? false
            tuicHeartbeat = (dict["heartbeat"] as? String) ?? ""
            shadowTLSVersion = (dict["version"] as? Int).map { "\($0)" } ?? ((dict["version"] as? String) ?? "3")
            sshUser = (dict["user"] as? String) ?? ""
            sshPrivateKey = (dict["private_key"] as? String) ?? ""
            sshPrivateKeyPassphrase = (dict["private_key_passphrase"] as? String) ?? ""
            if let hk = dict["host_key"] as? [String] {
                sshHostKey = hk.joined(separator: ",")
            } else if let hk = dict["host_key"] as? String {
                sshHostKey = hk
            } else {
                sshHostKey = ""
            }
            sshClientVersion = (dict["client_version"] as? String) ?? ""
            naiveQUIC = (dict["quic"] as? Bool) ?? false
            naiveQUICCongestionControl = (dict["quic_congestion_control"] as? String) ?? ""
            naiveInsecureConcurrency = (dict["insecure_concurrency"] as? Int).map { "\($0)" } ?? ((dict["insecure_concurrency"] as? NSNumber)?.stringValue ?? "")
            if let addrs = dict["address"] as? [String] {
                wgAddress = addrs.joined(separator: ",")
            } else if let addr = dict["address"] as? String {
                wgAddress = addr
            } else {
                wgAddress = ""
            }
            wgPrivateKey = (dict["private_key"] as? String) ?? ""
            wgMTU = (dict["mtu"] as? Int).map { "\($0)" } ?? ((dict["mtu"] as? NSNumber)?.stringValue ?? "")
            wgListenPort = (dict["listen_port"] as? Int).map { "\($0)" } ?? ((dict["listen_port"] as? NSNumber)?.stringValue ?? "")
            if let peers = dict["peers"] as? [[String: Any]], let first = peers.first {
                wgPeerAddress = (first["address"] as? String) ?? ""
                wgPeerPort = (first["port"] as? Int).map { "\($0)" } ?? ((first["port"] as? NSNumber)?.stringValue ?? "51820")
                wgPeerPublicKey = (first["public_key"] as? String) ?? ""
                wgPeerPresharedKey = (first["pre_shared_key"] as? String) ?? ""
                if let allowed = first["allowed_ips"] as? [String] {
                    wgPeerAllowedIPs = allowed.joined(separator: ",")
                } else {
                    wgPeerAllowedIPs = "0.0.0.0/0,::/0"
                }
                wgPeerKeepalive = (first["persistent_keepalive_interval"] as? Int).map { "\($0)" } ?? ((first["persistent_keepalive_interval"] as? NSNumber)?.stringValue ?? "")
                if let res = first["reserved"] as? [Int] {
                    wgPeerReserved = res.map { "\($0)" }.joined(separator: ",")
                } else if let res = first["reserved"] as? [NSNumber] {
                    wgPeerReserved = res.map { "\($0.intValue)" }.joined(separator: ",")
                } else {
                    wgPeerReserved = ""
                }
            } else {
                wgPeerAddress = ""
                wgPeerPort = "51820"
                wgPeerPublicKey = ""
                wgPeerPresharedKey = ""
                wgPeerAllowedIPs = "0.0.0.0/0,::/0"
                wgPeerKeepalive = ""
                wgPeerReserved = ""
            }

            // TLS
            if let tls = dict["tls"] as? [String: Any] {
                tlsEnabled = (tls["enabled"] as? Bool) ?? false
                tlsServerName = (tls["server_name"] as? String) ?? ""
                tlsInsecure = (tls["insecure"] as? Bool) ?? false
                if let alpn = tls["alpn"] as? [String] {
                    tlsALPN = alpn.joined(separator: ",")
                } else if let alpnStr = tls["alpn"] as? String {
                    tlsALPN = alpnStr
                } else {
                    tlsALPN = ""
                }
                if let utls = tls["utls"] as? [String: Any] {
                    utlsEnabled = (utls["enabled"] as? Bool) ?? false
                    utlsFingerprint = (utls["fingerprint"] as? String) ?? "chrome"
                } else {
                    utlsEnabled = false
                    utlsFingerprint = "chrome"
                }
                if let reality = tls["reality"] as? [String: Any] {
                    realityEnabled = (reality["enabled"] as? Bool) ?? false
                    realityPublicKey = (reality["public_key"] as? String) ?? ""
                    realityShortID = (reality["short_id"] as? String) ?? ""
                } else {
                    realityEnabled = false
                    realityPublicKey = ""
                    realityShortID = ""
                }
                if let ech = tls["ech"] as? [String: Any] {
                    echEnabled = (ech["enabled"] as? Bool) ?? false
                    if let cfg = ech["config"] as? [String] {
                        echConfig = cfg.joined(separator: "\n")
                    } else if let cfg = ech["config"] as? String {
                        echConfig = cfg
                    } else {
                        echConfig = ""
                    }
                    echQueryServerName = (ech["query_server_name"] as? String) ?? ""
                } else {
                    echEnabled = false
                    echConfig = ""
                    echQueryServerName = ""
                }
            } else {
                tlsEnabled = false
                tlsServerName = ""
                tlsInsecure = false
                tlsALPN = ""
                utlsEnabled = false
                utlsFingerprint = "chrome"
                realityEnabled = false
                realityPublicKey = ""
                realityShortID = ""
                echEnabled = false
                echConfig = ""
                echQueryServerName = ""
            }

            // Transport
            if let transport = dict["transport"] as? [String: Any] {
                transportType = (transport["type"] as? String) ?? ""
                transportPath = (transport["path"] as? String) ?? ""
                transportServiceName = (transport["service_name"] as? String) ?? ""
                if let headers = transport["headers"] as? [String: Any],
                   let hostEntry = headers.first(where: { $0.key.lowercased() == "host" }),
                   let h = hostEntry.value as? String
                {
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
                let hasMaxConnections = mux["max_connections"] != nil
                let hasStreams = mux["min_streams"] != nil || mux["max_streams"] != nil
                muxHasExistingStreams = hasStreams
                muxUseMaxConnections = hasMaxConnections || !hasStreams
                muxMaxConnections = (mux["max_connections"] as? Int) ?? (mux["max_connections"] as? NSNumber)?.intValue ?? 4
                muxPadding = (mux["padding"] as? Bool) ?? false
            } else {
                muxEnabled = false
                muxProtocol = "h2mux"
                muxHasExistingStreams = false
                muxUseMaxConnections = true
                muxMaxConnections = 4
                muxPadding = false
            }

            let serialized = (try? ConfigEditorStore.serialize(dict)) ?? "{}"
            rawJSONBaseline = serialized
            rawJSONDraft = serialized
            rawJSONDirty = false
            formSnapshotAtRawDirty = ""
        }

        private func syncRawDraftFromForm() {
            let built = buildMergedDictionary()
            if let formatted = try? ConfigEditorStore.serialize(built) {
                rawJSONBaseline = formatted
                rawJSONDraft = formatted
                rawJSONDirty = false
                formSnapshotAtRawDirty = ""
                rawJSONError = nil
            }
        }

        private func discardRawDraft() {
            syncRawDraftFromForm()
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
                    "uuid", "security", "alter_id", "flow", "packet_encoding", "global_padding", "authenticated_length",
                    "protocol", "auth", "auth_str", "up", "down", "up_mbps", "down_mbps", "obfs",
                    "recv_window_conn", "recv_window", "disable_mtu_discovery", "brutal_debug", "masquerade",
                    "server_ports", "hop_interval",
                    "udp_over_tcp", "network", "version", "username", "path",
                    "idle_session_check_interval", "idle_session_timeout", "min_idle_session",
                    "congestion_control", "udp_relay_mode", "udp_over_stream", "zero_rtt_handshake", "heartbeat",
                    "user", "private_key", "private_key_path", "private_key_passphrase", "host_key", "host_key_algorithms", "client_version",
                    "quic", "quic_congestion_control", "insecure_concurrency",
                    "address", "mtu", "listen_port", "peers",
                ]
                for key in protocolKeys {
                    obj.removeValue(forKey: key)
                }
            }

            obj["tag"] = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            obj["type"] = lowerType
            if lowerType == "wireguard" {
                obj.removeValue(forKey: "server")
                obj.removeValue(forKey: "server_port")
            } else {
                let trimmedServer = server.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmedServer.isEmpty {
                    obj.removeValue(forKey: "server")
                } else {
                    obj["server"] = trimmedServer
                }
                let trimmedPort = serverPortText.trimmingCharacters(in: .whitespacesAndNewlines)
                if let parsedPort = Int(trimmedPort), parsedPort > 0 {
                    obj["server_port"] = parsedPort
                } else {
                    obj.removeValue(forKey: "server_port")
                }
            }
            setOptionalString(&obj, key: "detour", value: detour)

            switch lowerType {
            case "shadowsocks":
                obj["method"] = ssMethod
                obj["password"] = password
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
                let parsedAlterID = Int(vmessAlterIDText.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0
                if parsedAlterID > 0 {
                    obj["alter_id"] = parsedAlterID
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
                let trimmedAuth = hyAuthStr.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmedAuth.isEmpty {
                    obj.removeValue(forKey: "auth_str")
                } else {
                    obj["auth_str"] = trimmedAuth
                    obj.removeValue(forKey: "auth")
                }
                setOptionalBandwidthMbps(&obj, mbpsKey: "up_mbps", stringKey: "up", raw: upMbps)
                setOptionalBandwidthMbps(&obj, mbpsKey: "down_mbps", stringKey: "down", raw: downMbps)
                setOptionalString(&obj, key: "obfs", value: hyObfs)

            case "hysteria2":
                obj["password"] = password
                setOptionalBandwidthMbps(&obj, mbpsKey: "up_mbps", stringKey: "up", raw: upMbps)
                setOptionalBandwidthMbps(&obj, mbpsKey: "down_mbps", stringKey: "down", raw: downMbps)
                let portHopResult = Self.parseServerPortsInput(hy2ServerPorts)
                let portHopTokens = portHopResult.error == nil ? portHopResult.ports : Self.splitPortTokens(hy2ServerPorts)
                if !portHopTokens.isEmpty {
                    obj["server_ports"] = portHopTokens
                    obj.removeValue(forKey: "server_port")
                    setOptionalString(&obj, key: "hop_interval", value: hy2HopInterval)
                } else {
                    obj.removeValue(forKey: "server_ports")
                    obj.removeValue(forKey: "hop_interval")
                }
                if hy2ObfsType != "none" {
                    var obfsDict = (obj["obfs"] as? [String: Any]) ?? [:]
                    obfsDict["type"] = hy2ObfsType
                    setOptionalString(&obfsDict, key: "password", value: hy2ObfsPassword)
                    obj["obfs"] = obfsDict
                } else {
                    obj.removeValue(forKey: "obfs")
                }

            case "anytls":
                obj["password"] = password
                setOptionalString(&obj, key: "idle_session_check_interval", value: anytlsIdleCheckInterval)
                setOptionalString(&obj, key: "idle_session_timeout", value: anytlsIdleTimeout)
                if let minIdle = Int(anytlsMinIdleSession.trimmingCharacters(in: .whitespacesAndNewlines)), minIdle >= 0 {
                    obj["min_idle_session"] = minIdle
                } else {
                    obj.removeValue(forKey: "min_idle_session")
                }

            case "tuic":
                obj["uuid"] = uuid.trimmingCharacters(in: .whitespacesAndNewlines)
                obj["password"] = password
                setOptionalString(&obj, key: "congestion_control", value: tuicCongestionControl)
                setOptionalString(&obj, key: "udp_relay_mode", value: tuicUDPRelayMode)
                if tuicUDPOverStream { obj["udp_over_stream"] = true } else { obj.removeValue(forKey: "udp_over_stream") }
                if tuicZeroRTT { obj["zero_rtt_handshake"] = true } else { obj.removeValue(forKey: "zero_rtt_handshake") }
                setOptionalString(&obj, key: "heartbeat", value: tuicHeartbeat)

            case "socks":
                obj["version"] = socksVersion.isEmpty ? "5" : socksVersion
                setOptionalString(&obj, key: "username", value: username)
                setOptionalString(&obj, key: "password", value: password)
                if udpOverTCP { obj["udp_over_tcp"] = true } else { obj.removeValue(forKey: "udp_over_tcp") }

            case "http":
                setOptionalString(&obj, key: "username", value: username)
                setOptionalString(&obj, key: "password", value: password)
                setOptionalString(&obj, key: "path", value: httpPath)

            case "ssh":
                setOptionalString(&obj, key: "user", value: sshUser)
                setOptionalString(&obj, key: "password", value: password)
                setOptionalString(&obj, key: "private_key", value: sshPrivateKey)
                setOptionalString(&obj, key: "private_key_passphrase", value: sshPrivateKeyPassphrase)
                let hkList = Self.splitCommaList(sshHostKey)
                if hkList.isEmpty { obj.removeValue(forKey: "host_key") } else { obj["host_key"] = hkList }
                setOptionalString(&obj, key: "client_version", value: sshClientVersion)

            case "shadowtls":
                obj["version"] = Int(shadowTLSVersion) ?? 3
                setOptionalString(&obj, key: "password", value: password)

            case "naive":
                setOptionalString(&obj, key: "username", value: username)
                setOptionalString(&obj, key: "password", value: password)
                if naiveQUIC {
                    obj["quic"] = true
                    setOptionalString(&obj, key: "quic_congestion_control", value: naiveQUICCongestionControl)
                } else {
                    obj.removeValue(forKey: "quic")
                    obj.removeValue(forKey: "quic_congestion_control")
                }
                if let ic = Int(naiveInsecureConcurrency.trimmingCharacters(in: .whitespacesAndNewlines)), ic > 0 {
                    obj["insecure_concurrency"] = ic
                } else {
                    obj.removeValue(forKey: "insecure_concurrency")
                }
                if udpOverTCP { obj["udp_over_tcp"] = true } else { obj.removeValue(forKey: "udp_over_tcp") }

            case "wireguard":
                let addrs = Self.splitCommaList(wgAddress)
                if !addrs.isEmpty { obj["address"] = addrs }
                setOptionalString(&obj, key: "private_key", value: wgPrivateKey)
                if let mtu = Int(wgMTU.trimmingCharacters(in: .whitespacesAndNewlines)), mtu >= 576 {
                    obj["mtu"] = mtu
                } else {
                    obj.removeValue(forKey: "mtu")
                }
                if let lp = Int(wgListenPort.trimmingCharacters(in: .whitespacesAndNewlines)), (1 ... 65535).contains(lp) {
                    obj["listen_port"] = lp
                } else {
                    obj.removeValue(forKey: "listen_port")
                }
                var existingPeers = (obj["peers"] as? [[String: Any]]) ?? []
                var firstPeer = existingPeers.first ?? [:]
                setOptionalString(&firstPeer, key: "address", value: wgPeerAddress)
                if let pPort = Int(wgPeerPort.trimmingCharacters(in: .whitespacesAndNewlines)), (1 ... 65535).contains(pPort) {
                    firstPeer["port"] = pPort
                }
                setOptionalString(&firstPeer, key: "public_key", value: wgPeerPublicKey)
                setOptionalString(&firstPeer, key: "pre_shared_key", value: wgPeerPresharedKey)
                let allowed = Self.splitCommaList(wgPeerAllowedIPs)
                if !allowed.isEmpty { firstPeer["allowed_ips"] = allowed }
                if let ka = Int(wgPeerKeepalive.trimmingCharacters(in: .whitespacesAndNewlines)), ka > 0 {
                    firstPeer["persistent_keepalive_interval"] = ka
                } else {
                    firstPeer.removeValue(forKey: "persistent_keepalive_interval")
                }
                let reservedInts = Self.splitCommaList(wgPeerReserved).compactMap { Int($0) }
                if reservedInts.count == 3 {
                    firstPeer["reserved"] = reservedInts
                } else if wgPeerReserved.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    firstPeer.removeValue(forKey: "reserved")
                }
                if existingPeers.isEmpty {
                    existingPeers = [firstPeer]
                } else {
                    existingPeers[0] = firstPeer
                }
                obj["peers"] = existingPeers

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
                let alpnList = Self.splitCommaList(tlsALPN)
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
                if echEnabled {
                    var ech = (tls["ech"] as? [String: Any]) ?? [:]
                    ech["enabled"] = true
                    let lines = echConfig.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                    if lines.isEmpty { ech.removeValue(forKey: "config") } else { ech["config"] = lines }
                    setOptionalString(&ech, key: "query_server_name", value: echQueryServerName)
                    tls["ech"] = ech
                } else {
                    tls.removeValue(forKey: "ech")
                }
                obj["tls"] = tls
            } else if var existingTLS = obj["tls"] as? [String: Any] {
                existingTLS["enabled"] = false
                obj["tls"] = existingTLS
            } else {
                obj.removeValue(forKey: "tls")
            }

            // Transport
            if !transportType.isEmpty {
                var transport = (obj["transport"] as? [String: Any]) ?? [:]
                transport["type"] = transportType
                if transportType == "ws" {
                    transport.removeValue(forKey: "host")
                    transport.removeValue(forKey: "service_name")
                    transport.removeValue(forKey: "method")
                    transport.removeValue(forKey: "idle_timeout")
                    transport.removeValue(forKey: "ping_timeout")
                    transport.removeValue(forKey: "permit_without_stream")
                    setOptionalString(&transport, key: "path", value: transportPath)
                    let hostTrimmed = transportHost.trimmingCharacters(in: .whitespacesAndNewlines)
                    if var headers = transport["headers"] as? [String: Any] {
                        for key in headers.keys where key.lowercased() == "host" {
                            headers.removeValue(forKey: key)
                        }
                        if !hostTrimmed.isEmpty {
                            headers["Host"] = hostTrimmed
                        }
                        if headers.isEmpty {
                            transport.removeValue(forKey: "headers")
                        } else {
                            transport["headers"] = headers
                        }
                    } else if !hostTrimmed.isEmpty {
                        transport["headers"] = ["Host": hostTrimmed]
                    }
                } else if transportType == "http" {
                    transport.removeValue(forKey: "service_name")
                    transport.removeValue(forKey: "early_data_header_name")
                    transport.removeValue(forKey: "max_early_data")
                    transport.removeValue(forKey: "idle_timeout")
                    transport.removeValue(forKey: "ping_timeout")
                    transport.removeValue(forKey: "permit_without_stream")
                    Self.stripHostHeader(&transport)
                    setOptionalString(&transport, key: "path", value: transportPath)
                    let hosts = Self.splitCommaList(transportHost)
                    if hosts.isEmpty {
                        transport.removeValue(forKey: "host")
                    } else {
                        transport["host"] = hosts
                    }
                } else if transportType == "httpupgrade" {
                    transport.removeValue(forKey: "service_name")
                    transport.removeValue(forKey: "early_data_header_name")
                    transport.removeValue(forKey: "max_early_data")
                    transport.removeValue(forKey: "method")
                    transport.removeValue(forKey: "idle_timeout")
                    transport.removeValue(forKey: "ping_timeout")
                    transport.removeValue(forKey: "permit_without_stream")
                    Self.stripHostHeader(&transport)
                    setOptionalString(&transport, key: "path", value: transportPath)
                    setOptionalString(&transport, key: "host", value: transportHost)
                } else if transportType == "grpc" {
                    transport.removeValue(forKey: "path")
                    transport.removeValue(forKey: "host")
                    transport.removeValue(forKey: "headers")
                    transport.removeValue(forKey: "early_data_header_name")
                    transport.removeValue(forKey: "max_early_data")
                    transport.removeValue(forKey: "method")
                    setOptionalString(&transport, key: "service_name", value: transportServiceName)
                } else {
                    transport.removeValue(forKey: "path")
                    transport.removeValue(forKey: "host")
                    transport.removeValue(forKey: "headers")
                    transport.removeValue(forKey: "service_name")
                    transport.removeValue(forKey: "early_data_header_name")
                    transport.removeValue(forKey: "max_early_data")
                    transport.removeValue(forKey: "method")
                    transport.removeValue(forKey: "idle_timeout")
                    transport.removeValue(forKey: "ping_timeout")
                    transport.removeValue(forKey: "permit_without_stream")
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
                if muxUseMaxConnections {
                    mux["max_connections"] = muxMaxConnections
                    mux.removeValue(forKey: "min_streams")
                    mux.removeValue(forKey: "max_streams")
                } else {
                    mux.removeValue(forKey: "max_connections")
                }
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

        private var isHy2PortHoppingActive: Bool {
            type.lowercased() == "hysteria2" && !Self.splitPortTokens(hy2ServerPorts).isEmpty
        }

        private static func parseStoredServerPorts(_ raw: Any?) -> [String] {
            if let list = raw as? [String] {
                return list.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
            }
            if let list = raw as? [Any] {
                return list.compactMap { item in
                    if let s = item as? String {
                        let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
                        return trimmed.isEmpty ? nil : trimmed
                    }
                    if let n = item as? Int {
                        return "\(n)"
                    }
                    if let n = item as? NSNumber {
                        return "\(n.intValue)"
                    }
                    return nil
                }
            }
            if let str = raw as? String {
                return splitPortTokens(str)
            }
            return []
        }

        private static func splitPortTokens(_ raw: String) -> [String] {
            raw
                .components(separatedBy: CharacterSet(charactersIn: ",;\n"))
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
        }

        private static func parseServerPortsInput(_ raw: String) -> (ports: [String], error: String?) {
            let tokens = splitPortTokens(raw)
            var result: [String] = []
            for token in tokens {
                if let single = Int(token), (1 ... 65535).contains(single) {
                    result.append("\(single)")
                    continue
                }
                let separator: Character?
                if token.contains(":") && !token.contains("-") {
                    separator = ":"
                } else if token.contains("-") && !token.contains(":") {
                    separator = "-"
                } else {
                    separator = nil
                }
                if let sep = separator {
                    let parts = token.split(separator: sep, omittingEmptySubsequences: false)
                    if parts.count == 2,
                       let start = Int(parts[0].trimmingCharacters(in: .whitespaces)),
                       let end = Int(parts[1].trimmingCharacters(in: .whitespaces)),
                       (1 ... 65535).contains(start),
                       (1 ... 65535).contains(end),
                       start <= end
                    {
                        result.append("\(start)\(sep)\(end)")
                        continue
                    }
                }
                let message = String(
                    format: NSLocalizedString("Invalid port or port range: %@", comment: ""),
                    token
                )
                return ([], message)
            }
            return (result, nil)
        }

        private static func isValidGoDuration(_ raw: String) -> Bool {
            let pattern = #"^(?:(\d+(?:\.\d+)?)(?:ns|us|µs|μs|ms|s|m|h))+$"#
            guard raw.range(of: pattern, options: .regularExpression) != nil else {
                return false
            }
            let numPattern = #"\d+(?:\.\d+)?"#
            guard let regex = try? NSRegularExpression(pattern: numPattern) else {
                return false
            }
            let range = NSRange(raw.startIndex ..< raw.endIndex, in: raw)
            let matches = regex.matches(in: raw, range: range)
            return matches.contains { match in
                guard let r = Range(match.range, in: raw), let val = Double(raw[r]) else { return false }
                return val > 0
            }
        }

        private var fingerprintOptions: [String] {
            var base = ["chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized"]
            if !utlsFingerprint.isEmpty && !base.contains(utlsFingerprint) {
                base.insert(utlsFingerprint, at: 0)
            }
            return base
        }

        private var vmessSecurityOptions: [String] {
            var base = ["auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero", "aes-128-cfb"]
            if !vmessSecurity.isEmpty && !base.contains(vmessSecurity) {
                base.insert(vmessSecurity, at: 0)
            }
            return base
        }

        private static func splitCommaList(_ raw: String) -> [String] {
            raw
                .components(separatedBy: CharacterSet(charactersIn: ",，\n"))
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
        }

        private static func parseMbpsString(_ raw: String) -> Int? {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            let pattern = #"^(\d+)\s*(?:mbps)?$"#
            guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else {
                return nil
            }
            let range = NSRange(trimmed.startIndex ..< trimmed.endIndex, in: trimmed)
            guard let match = regex.firstMatch(in: trimmed, range: range),
                  match.numberOfRanges > 1,
                  let digitRange = Range(match.range(at: 1), in: trimmed)
            else {
                return nil
            }
            return Int(trimmed[digitRange])
        }

        private static func stripHostHeader(_ transport: inout [String: Any]) {
            guard var headers = transport["headers"] as? [String: Any] else { return }
            for key in headers.keys where key.lowercased() == "host" {
                headers.removeValue(forKey: key)
            }
            if headers.isEmpty {
                transport.removeValue(forKey: "headers")
            } else {
                transport["headers"] = headers
            }
        }

        private static func canonicalJSON(_ dict: [String: Any]) -> String {
            (try? ConfigEditorStore.serialize(dict)) ?? ""
        }

        private func setOptionalBandwidthMbps(_ dict: inout [String: Any], mbpsKey: String, stringKey: String, raw: String) {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if let num = Int(trimmed), num > 0 {
                dict[mbpsKey] = num
                dict.removeValue(forKey: stringKey)
            } else {
                dict.removeValue(forKey: mbpsKey)
                // Only clear string form if it was already an integer Mbps value we surfaced in the field.
                if let existing = dict[stringKey] as? String, Self.parseMbpsString(existing) != nil {
                    dict.removeValue(forKey: stringKey)
                }
            }
        }

        private func save() {
            if rawJSONDirty {
                let currentFormSnapshot = Self.canonicalJSON(buildMergedDictionary())
                if !formSnapshotAtRawDirty.isEmpty && currentFormSnapshot != formSnapshotAtRawDirty {
                    alert = Alert(
                        title: Text(String(localized: "Conflicting Edits")),
                        message: Text(String(localized: "Both form fields and Raw JSON were modified. Choose which version to store.")),
                        primaryButton: .default(Text(String(localized: "Use Form"))) {
                            Task { @MainActor in
                                saveFormIgnoringRawDraft()
                            }
                        },
                        secondaryButton: .destructive(Text(String(localized: "Use Raw JSON"))) {
                            Task { @MainActor in
                                saveRawDraft()
                            }
                        }
                    )
                    return
                }
                saveRawDraft()
                return
            }
            saveFormIgnoringRawDraft()
        }

        private func saveRawDraft() {
            do {
                let parsed = try ConfigEditorStore.parse(rawJSONDraft)
                let parsedTag = ((parsed["tag"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                guard !parsedTag.isEmpty else {
                    alert = Alert(errorMessage: String(localized: "Tag cannot be empty."))
                    return
                }
                var sanitized = parsed
                sanitized["tag"] = parsedTag
                if let rawDetour = sanitized["detour"] as? String {
                    let trimmedDetour = rawDetour.trimmingCharacters(in: .whitespacesAndNewlines)
                    if trimmedDetour.isEmpty {
                        sanitized.removeValue(forKey: "detour")
                    } else if trimmedDetour == parsedTag {
                        alert = Alert(errorMessage: String(localized: "Detour cannot reference itself."))
                        return
                    } else {
                        sanitized["detour"] = trimmedDetour
                    }
                }
                rawJSONError = nil
                commitSave(sanitized)
            } catch {
                rawJSONError = error.localizedDescription
                alert = Alert(error)
            }
        }

        private func saveFormIgnoringRawDraft() {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Tag cannot be empty."))
                return
            }
            let trimmedDetour = detour.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedDetour.isEmpty && trimmedDetour == trimmedTag {
                alert = Alert(errorMessage: String(localized: "Detour cannot reference itself."))
                return
            }
            let lowerType = type.lowercased()
            let hy2PortsResult = lowerType == "hysteria2"
                ? Self.parseServerPortsInput(hy2ServerPorts)
                : (ports: [String](), error: nil as String?)
            if let portHopError = hy2PortsResult.error {
                alert = Alert(errorMessage: portHopError)
                return
            }
            let hasHy2ServerPorts = lowerType == "hysteria2" && !hy2PortsResult.ports.isEmpty
            if Self.standardProtocols.contains(lowerType) && lowerType != "wireguard" {
                let trimmedServer = server.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmedServer.isEmpty else {
                    alert = Alert(errorMessage: String(localized: "Server address cannot be empty."))
                    return
                }
                if !hasHy2ServerPorts {
                    let trimmedPort = serverPortText.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard let parsedPort = Int(trimmedPort), (1 ... 65535).contains(parsedPort) else {
                        alert = Alert(errorMessage: String(localized: "Port must be a number between 1 and 65535."))
                        return
                    }
                }
            }
            if lowerType == "vmess" {
                let trimmedAlterID = vmessAlterIDText.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmedAlterID.isEmpty {
                    guard let parsedAlter = Int(trimmedAlterID), parsedAlter >= 0 else {
                        alert = Alert(errorMessage: String(localized: "Alter ID must be a non-negative integer."))
                        return
                    }
                }
            }
            if lowerType == "hysteria" || lowerType == "hysteria2" {
                let trimmedUp = upMbps.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmedUp.isEmpty {
                    guard let v = Int(trimmedUp), v > 0 else {
                        alert = Alert(errorMessage: String(localized: "Up (Mbps) must be a positive integer."))
                        return
                    }
                }
                let trimmedDown = downMbps.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmedDown.isEmpty {
                    guard let v = Int(trimmedDown), v > 0 else {
                        alert = Alert(errorMessage: String(localized: "Down (Mbps) must be a positive integer."))
                        return
                    }
                }
            }
            if lowerType == "hysteria2" {
                let trimmedHopInterval = hy2HopInterval.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmedHopInterval.isEmpty {
                    guard hasHy2ServerPorts else {
                        alert = Alert(errorMessage: String(localized: "Hop Interval requires Server Ports to be set."))
                        return
                    }
                    guard Self.isValidGoDuration(trimmedHopInterval) else {
                        alert = Alert(errorMessage: String(localized: "Hop Interval must be a positive duration such as 30s or 1m."))
                        return
                    }
                }
                if hy2ObfsType == "salamander" && hy2ObfsPassword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    alert = Alert(errorMessage: String(localized: "Obfs Password cannot be empty when salamander is enabled."))
                    return
                }
            }
            if transportType == "httpupgrade" && Self.splitCommaList(transportHost).count > 1 {
                alert = Alert(errorMessage: String(localized: "httpupgrade Host accepts only a single hostname."))
                return
            }
            if tlsEnabled && realityEnabled && !utlsEnabled {
                alert = Alert(errorMessage: String(localized: "Reality requires uTLS to be enabled."))
                return
            }
            commitSave(buildMergedDictionary())
        }

        private func commitSave(_ merged: [String: Any]) {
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
        let originalType: String
        let supportedTypes: [String]

        private var displayTypes: [String] {
            var list = supportedTypes
            for candidate in [originalType, selectedType] {
                let trimmed = candidate.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if !trimmed.isEmpty && !list.contains(trimmed) {
                    list.insert(trimmed, at: 0)
                }
            }
            return list
        }

        var body: some View {
            List {
                ForEach(displayTypes, id: \.self) { proto in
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

    private struct VisualOutboundDetourPickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedDetour: String
        let candidateTags: [String]
        let currentTag: String

        private var filteredTags: [String] {
            let excluded = currentTag.trimmingCharacters(in: .whitespacesAndNewlines)
            var seen = Set<String>()
            var result: [String] = []
            for rawTag in candidateTags {
                let trimmed = rawTag.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmed.isEmpty, trimmed != excluded, seen.insert(trimmed).inserted else {
                    continue
                }
                result.append(trimmed)
            }
            return result
        }

        private var trimmedSelected: String {
            selectedDetour.trimmingCharacters(in: .whitespacesAndNewlines)
        }

        var body: some View {
            List {
                Button {
                    selectedDetour = ""
                    dismiss()
                } label: {
                    HStack {
                        Text(String(localized: "None"))
                            .foregroundColor(.primary)
                        Spacer()
                        if trimmedSelected.isEmpty {
                            Image(systemName: "checkmark")
                                .foregroundColor(.accentColor)
                        }
                    }
                }
                .buttonStyle(.plain)

                ForEach(filteredTags, id: \.self) { tag in
                    Button {
                        selectedDetour = tag
                        dismiss()
                    } label: {
                        HStack {
                            Text(tag)
                                .foregroundColor(.primary)
                            Spacer()
                            if trimmedSelected == tag {
                                Image(systemName: "checkmark")
                                    .foregroundColor(.accentColor)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }

                if !trimmedSelected.isEmpty && !filteredTags.contains(trimmedSelected) {
                    Section(String(localized: "Unavailable")) {
                        HStack {
                            Text(trimmedSelected)
                                .foregroundColor(.primary)
                            Spacer()
                            Image(systemName: "checkmark")
                                .foregroundColor(.accentColor)
                        }

                        Button {
                            selectedDetour = ""
                            dismiss()
                        } label: {
                            HStack {
                                Text(String(format: NSLocalizedString("Clear Missing: %@", comment: ""), trimmedSelected))
                                    .foregroundColor(.orange)
                                Spacer()
                                Image(systemName: "xmark.circle.fill")
                                    .foregroundColor(.orange)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .navigationTitle(String(localized: "Detour"))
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
