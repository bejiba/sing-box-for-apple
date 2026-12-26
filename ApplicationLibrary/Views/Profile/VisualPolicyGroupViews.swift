#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI

    // MARK: - Policy Groups List (Visual Editor -> Groups)

    @MainActor
    public struct VisualPolicyGroupListView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments

        private let profileID: Int64
        @StateObject private var store: ConfigEditorStore

        @State private var groups: [VisualGroupItem] = []
        @State private var groupMetadata: [String: GroupEditorMetadata] = [:]
        @State private var proxyTags: [String] = []
        @State private var groupAndBuiltinTags: [String] = []
        @State private var allOutbounds: [String] = []
        @State private var isLoading = true

        @State private var isCreating = false
        @State private var editingGroup: VisualGroupItem?
        @State private var editingSubnetGroup: SubnetGroupConfig?
        @State private var pendingDeleteGroups: [VisualGroupItem] = []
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
                } else if groups.isEmpty {
                    Text("No policy groups found.")
                        .foregroundColor(.secondary)
                } else {
                    Section {
                        ForEach(Array(groups.enumerated()), id: \.element.id) { index, group in
                            #if os(iOS)
                                Button {
                                    guard !editMode.isEditing else { return }
                                    openEditor(for: group)
                                } label: {
                                    groupRow(group)
                                }
                                .buttonStyle(.plain)
                            #else
                                Button {
                                    openEditor(for: group)
                                } label: {
                                    groupRow(group)
                                }
                                .buttonStyle(.plain)
                                .contextMenu {
                                    if index > 0 {
                                        Button {
                                            moveGroups(from: IndexSet(integer: index), to: index - 1)
                                        } label: {
                                            Label(String(localized: "Move Up"), systemImage: "arrow.up")
                                        }
                                    }
                                    if index < groups.count - 1 {
                                        Button {
                                            moveGroups(from: IndexSet(integer: index), to: index + 2)
                                        } label: {
                                            Label(String(localized: "Move Down"), systemImage: "arrow.down")
                                        }
                                    }
                                    Button(role: .destructive) {
                                        requestDeleteGroups(at: IndexSet(integer: index))
                                    } label: {
                                        Label(String(localized: "Delete"), systemImage: "trash")
                                    }
                                }
                            #endif
                        }
                        .onMove(perform: moveGroups)
                        .onDelete(perform: requestDeleteGroups)
                    }
                }
            }
            #if os(iOS)
                .listStyle(.insetGrouped)
            #endif
            .navigationTitle("Policy Groups")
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
                        .disabled(groups.isEmpty && editMode != .active)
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
                    ToolbarItem(placement: .primaryAction) {
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
                        .disabled(isLoading)
                    }
                }
            #endif
            .sheet(isPresented: $isCreating) {
                NavigationStackCompat {
                    VisualPolicyGroupEditorSheet(
                        profileID: profileID,
                        initial: nil,
                        initialMetadata: nil,
                        proxyTags: proxyTags,
                        groupAndBuiltinTags: groupAndBuiltinTags,
                        allOutboundTags: allOutbounds
                    ) { updatedGroup, meta, originalTag in
                        try await saveStandardGroup(updatedGroup, metadata: meta, originalTag: originalTag)
                    } onSubnetSaved: {
                        reload()
                    }
                    .environmentObject(environments)
                }
            }
            .sheet(item: $editingGroup) { group in
                NavigationStackCompat {
                    VisualPolicyGroupEditorSheet(
                        profileID: profileID,
                        initial: group,
                        initialMetadata: groupMetadata[group.tag],
                        proxyTags: proxyTags,
                        groupAndBuiltinTags: groupAndBuiltinTags.filter { $0 != group.tag },
                        allOutboundTags: allOutbounds.filter { $0 != group.tag }
                    ) { updatedGroup, meta, originalTag in
                        try await saveStandardGroup(updatedGroup, metadata: meta, originalTag: originalTag)
                    } onSubnetSaved: {
                        reload()
                    }
                    .environmentObject(environments)
                }
            }
            .sheet(item: $editingSubnetGroup) { subnetGroup in
                NavigationStackCompat {
                    SubnetGroupEditorView(
                        profileID: profileID,
                        existingGroup: subnetGroup,
                        availableOutbounds: allOutbounds.filter { $0 != subnetGroup.tag }
                    ) { outcome in
                        notifyProfileUpdated()
                        reload()
                        if outcome == .requiresRestart {
                            alert = Alert(
                                title: Text("Subnet Group Updated"),
                                message: Text("New candidate outbounds were added. Restart or reload the VPN tunnel for changes to take effect."),
                                dismissButton: .default(Text("OK"))
                            )
                        }
                    }
                    .environmentObject(environments)
                }
            }
            .confirmationDialog(
                String(localized: "Referenced Outbound"),
                isPresented: $showDeleteConfirmation,
                titleVisibility: .visible
            ) {
                Button(String(localized: "Delete & Clean References"), role: .destructive) {
                    performDelete(pendingDeleteGroups, cleanReferences: true)
                }
                Button(String(localized: "Cancel"), role: .cancel) {
                    pendingDeleteGroups = []
                    pendingDeleteReferences = []
                }
            } message: {
                let names = pendingDeleteGroups.map(\.tag).joined(separator: ", ")
                let refs = pendingDeleteReferences.joined(separator: ", ")
                Text(
                    String(
                        format: NSLocalizedString("%@ is referenced by: %@. Delete and remove references?", comment: ""),
                        names,
                        refs
                    )
                )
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

        private func openEditor(for group: VisualGroupItem) {
            if group.isSubnetGroup {
                if let existing = SubnetPolicyStore.shared.groups(for: profileID).first(where: { $0.tag == group.tag }) {
                    editingSubnetGroup = existing
                }
            } else {
                editingGroup = group
            }
        }

        @ViewBuilder
        private func groupRow(_ group: VisualGroupItem) -> some View {
            let meta = groupMetadata[group.tag]
            let iconText = meta?.icon.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        if !iconText.isEmpty {
                            GroupIconPreview(icon: iconText)
                        } else if group.isSubnetGroup {
                            Image(systemName: "wifi.router.fill")
                                .font(.body)
                                .foregroundColor(.accentColor)
                        }
                        Text(group.tag)
                            .font(.body)
                            .foregroundColor(.primary)
                    }

                    Text(group.type.lowercased())
                        .font(.caption2.weight(.semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(badgeColor(for: group))
                        .cornerRadius(4)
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

        private func badgeColor(for group: VisualGroupItem) -> Color {
            if group.isSubnetGroup || group.type.lowercased() == "subnet" {
                return .accentColor
            }
            return Color(red: 0.25, green: 0.78, blue: 0.42)
        }

        private func reload() {
            Task {
                do {
                    try await store.load()
                    let raw = try store.formattedJSON()
                    let loadedGroups = ConfigJSONHelper.groups(from: raw, profileID: profileID)
                    let loadedMeta = SurgeStyleStore.shared.groupMetadata(for: profileID)
                    let loadedProxies = store.proxyOutbounds.compactMap { $0["tag"] as? String }
                    let groupTags = loadedGroups.map(\.tag)
                    let builtinTags = store.outbounds.compactMap { dict -> String? in
                        let type = ((dict["type"] as? String) ?? "").lowercased()
                        guard ConfigEditorStore.builtinOutboundTypes.contains(type) else { return nil }
                        return dict["tag"] as? String
                    }
                    let combinedGroupBuiltins = deduplicated(groupTags + builtinTags + ["direct", "block"])
                    let combinedAll = deduplicated(store.allOutboundTags + ["direct", "block"])

                    await MainActor.run {
                        groups = loadedGroups
                        groupMetadata = loadedMeta
                        proxyTags = loadedProxies
                        groupAndBuiltinTags = combinedGroupBuiltins
                        allOutbounds = combinedAll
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

        private func deduplicated(_ list: [String]) -> [String] {
            var seen = Set<String>()
            var out: [String] = []
            for item in list where !item.isEmpty {
                if seen.insert(item).inserted {
                    out.append(item)
                }
            }
            return out
        }

        private func notifyProfileUpdated() {
            suppressNextProfileUpdate = true
            environments.profileUpdate.send()
        }

        private func saveStandardGroup(
            _ group: VisualGroupItem,
            metadata: GroupEditorMetadata,
            originalTag: String?
        ) async throws {
            guard store.isLoaded else {
                throw NSError(domain: "VisualPolicyGroupListView", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
            }
            let previousOutbounds = store.outbounds
            let previousRoute = store.rootObject["route"]
            let previousDNS = store.rootObject["dns"]

            // Resolve built-in direct/block choices so missing definitions are auto-created instead of dangling.
            let existingTags = Set(store.outbounds.compactMap { $0["tag"] as? String })
            let resolvedOutbounds = group.outbounds.map { out -> String in
                if existingTags.contains(out) {
                    return out
                }
                let lower = out.lowercased()
                if lower == "direct" {
                    return store.resolveOutboundTag(forPolicyChoice: "DIRECT")
                }
                if lower == "block" || lower == "reject" {
                    return store.resolveOutboundTag(forPolicyChoice: "REJECT")
                }
                return out
            }
            let resolvedDefault: String
            if group.type == "selector", !group.defaultOutbound.isEmpty {
                let lower = group.defaultOutbound.lowercased()
                if existingTags.contains(group.defaultOutbound) {
                    resolvedDefault = group.defaultOutbound
                } else if lower == "direct" {
                    resolvedDefault = store.resolveOutboundTag(forPolicyChoice: "DIRECT")
                } else if lower == "block" || lower == "reject" {
                    resolvedDefault = store.resolveOutboundTag(forPolicyChoice: "REJECT")
                } else {
                    resolvedDefault = group.defaultOutbound
                }
            } else {
                resolvedDefault = ""
            }

            var obj = group.rawObject
            obj["type"] = group.type
            obj["tag"] = group.tag
            obj["outbounds"] = resolvedOutbounds
            if group.type == "selector" {
                obj.removeValue(forKey: "url")
                obj.removeValue(forKey: "interval")
                obj.removeValue(forKey: "tolerance")
                if resolvedDefault.isEmpty {
                    obj.removeValue(forKey: "default")
                } else {
                    obj["default"] = resolvedDefault
                }
                if group.interruptExistConnections {
                    obj["interrupt_exist_connections"] = true
                } else {
                    obj.removeValue(forKey: "interrupt_exist_connections")
                }
            } else if group.type == "urltest" {
                obj.removeValue(forKey: "default")
                if !group.url.isEmpty { obj["url"] = group.url } else { obj.removeValue(forKey: "url") }
                if !group.interval.isEmpty { obj["interval"] = group.interval } else { obj.removeValue(forKey: "interval") }
                if group.tolerance > 0 { obj["tolerance"] = group.tolerance } else { obj.removeValue(forKey: "tolerance") }
                if group.interruptExistConnections {
                    obj["interrupt_exist_connections"] = true
                } else {
                    obj.removeValue(forKey: "interrupt_exist_connections")
                }
            }

            do {
                try store.upsertOutbound(obj, originalTag: originalTag)
                try await store.save(validateKernel: true)
            } catch {
                store.rootObject["outbounds"] = previousOutbounds
                if let previousRoute { store.rootObject["route"] = previousRoute } else { store.rootObject.removeValue(forKey: "route") }
                if let previousDNS { store.rootObject["dns"] = previousDNS } else { store.rootObject.removeValue(forKey: "dns") }
                reload()
                throw error
            }

            // Persist client-only metadata ONLY after JSON save succeeds.
            try SurgeStyleStore.shared.saveGroupMetadata(
                metadata,
                forGroup: group.tag,
                originalTag: originalTag,
                profileID: profileID
            )
            notifyProfileUpdated()
            reload()
            await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
        }

        private func moveGroups(from source: IndexSet, to destination: Int) {
            guard !isLoading, store.isLoaded else { return }
            groups.move(fromOffsets: source, toOffset: destination)

            // Persist relative order of standard groups inside rootObject["outbounds"] safely even if duplicates exist.
            let rawGroupMap = Dictionary(
                store.groupOutbounds.compactMap { dict -> (String, [String: Any])? in
                    guard let tag = dict["tag"] as? String else { return nil }
                    return (tag, dict)
                },
                uniquingKeysWith: { first, _ in first }
            )
            var reorderedStandard: [[String: Any]] = []
            for item in groups where !item.isSubnetGroup {
                if let dict = rawGroupMap[item.tag] {
                    reorderedStandard.append(dict)
                }
            }
            let seen = Set(reorderedStandard.compactMap { $0["tag"] as? String })
            for dict in store.groupOutbounds {
                if let tag = dict["tag"] as? String, !seen.contains(tag) {
                    reorderedStandard.append(dict)
                }
            }
            store.replaceGroupOutbounds(reorderedStandard)

            let previousSubnets = SubnetPolicyStore.shared.groups(for: profileID)
            let subnetMap = Dictionary(
                previousSubnets.map { ($0.tag, $0) },
                uniquingKeysWith: { first, _ in first }
            )
            var reorderedSubnets: [SubnetGroupConfig]?
            if !subnetMap.isEmpty {
                var list: [SubnetGroupConfig] = []
                for item in groups where item.isSubnetGroup {
                    if let sg = subnetMap[item.tag] {
                        list.append(sg)
                    }
                }
                let seenSub = Set(list.map(\.tag))
                for sg in previousSubnets where !seenSub.contains(sg.tag) {
                    list.append(sg)
                }
                reorderedSubnets = list
            }

            Task {
                do {
                    try await store.save(validateKernel: true)
                    if let reorderedSubnets {
                        try SubnetPolicyStore.shared.saveGroups(reorderedSubnets, for: profileID)
                    }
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

        private func requestDeleteGroups(at offsets: IndexSet) {
            guard !isLoading, store.isLoaded else { return }
            let targets = offsets.compactMap { index -> VisualGroupItem? in
                guard index < groups.count else { return nil }
                return groups[index]
            }
            guard !targets.isEmpty else { return }

            var allRefs: [String] = []
            for item in targets {
                allRefs.append(contentsOf: store.references(toTag: item.tag))
            }
            let uniqueRefs = Array(NSOrderedSet(array: allRefs)) as? [String] ?? allRefs
            if !uniqueRefs.isEmpty {
                pendingDeleteGroups = targets
                pendingDeleteReferences = uniqueRefs
                showDeleteConfirmation = true
            } else {
                performDelete(targets, cleanReferences: true)
            }
        }

        private func performDelete(_ targets: [VisualGroupItem], cleanReferences: Bool) {
            Task {
                let previousSubnets = SubnetPolicyStore.shared.groups(for: profileID)
                do {
                    for item in targets {
                        if item.isSubnetGroup {
                            try SubnetPolicyStore.shared.deleteGroup(tag: item.tag, for: profileID)
                        }
                        if cleanReferences {
                            store.removeOutboundAndCleanReferences(tag: item.tag)
                        } else {
                            var list = store.outbounds
                            list.removeAll { ($0["tag"] as? String) == item.tag }
                            store.outbounds = list
                        }
                    }
                    try await store.save(validateKernel: true)
                    for item in targets {
                        SurgeStyleStore.shared.deleteGroupMetadata(forGroup: item.tag, profileID: profileID)
                    }
                    await MainActor.run {
                        pendingDeleteGroups = []
                        pendingDeleteReferences = []
                        notifyProfileUpdated()
                        reload()
                    }
                    await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
                } catch {
                    try? SubnetPolicyStore.shared.saveGroups(previousSubnets, for: profileID)
                    await MainActor.run {
                        pendingDeleteGroups = []
                        pendingDeleteReferences = []
                        alert = Alert(error)
                        reload()
                    }
                }
            }
        }
    }

    // MARK: - Policy Group Editor Sheet

    @MainActor
    private struct VisualPolicyGroupEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        @EnvironmentObject private var environments: ExtensionEnvironments

        let profileID: Int64
        let initial: VisualGroupItem?
        let initialMetadata: GroupEditorMetadata?
        let proxyTags: [String]
        let groupAndBuiltinTags: [String]
        let allOutboundTags: [String]
        let onSaveStandard: (VisualGroupItem, GroupEditorMetadata, String?) async throws -> Void
        let onSubnetSaved: () -> Void

        @State private var hasLoaded = false
        @State private var tag = ""
        @State private var icon = ""
        @State private var type = "selector"

        @State private var includeRegex = ""
        @State private var excludeRegex = ""
        @State private var useAllProxies = false
        @State private var selectedGroupTags: [String] = []
        @State private var selectedProxyTags: [String] = []

        @State private var defaultOutbound = ""
        @State private var interruptExistConnections = false
        @State private var url = "https://www.gstatic.com/generate_204"
        @State private var interval = "3m"
        @State private var toleranceText = "50"

        @State private var openSubnetEditor = false
        @State private var isSaving = false
        @State private var alert: Alert?

        private var parsedTolerance: Int {
            Int(toleranceText.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 50
        }

        private var draftMetadata: GroupEditorMetadata {
            GroupEditorMetadata(
                icon: icon.trimmingCharacters(in: .whitespacesAndNewlines),
                includeRegex: includeRegex.trimmingCharacters(in: .whitespacesAndNewlines),
                excludeRegex: excludeRegex.trimmingCharacters(in: .whitespacesAndNewlines),
                useAllProxies: useAllProxies,
                selectedGroupTags: selectedGroupTags,
                selectedProxyTags: selectedProxyTags,
                tolerance: parsedTolerance
            )
        }

        private var resolvedPreview: (outbounds: [String], regexError: String?) {
            do {
                let list = try GroupOutboundFilterHelper.resolveOutbounds(
                    metadata: draftMetadata,
                    allProxyTags: proxyTags,
                    currentGroupTag: tag.trimmingCharacters(in: .whitespacesAndNewlines)
                )
                return (list, nil)
            } catch {
                return ([], error.localizedDescription)
            }
        }

        private var typeDisplayName: String {
            switch type {
            case "urltest":
                return String(localized: "Auto Select")
            case "subnet":
                return String(localized: "Network Switch")
            default:
                return String(localized: "Manual Select")
            }
        }

        var body: some View {
            Form {
                Section {
                    HStack {
                        Text(String(localized: "Name"))
                        Spacer(minLength: 16)
                        TextField(String(localized: "Name"), text: $tag, prompt: Text("Required"))
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                    }

                    HStack {
                        Text(String(localized: "Icon"))
                        Spacer(minLength: 16)
                        TextField(String(localized: "Emoji or URL (Optional)"), text: $icon)
                            .multilineTextAlignment(.trailing)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                    }

                    NavigationLink {
                        VisualPolicyGroupTypePickerView(selectedType: $type)
                    } label: {
                        HStack {
                            Text(String(localized: "Type"))
                            Spacer()
                            Text(typeDisplayName)
                                .foregroundColor(.secondary)
                        }
                    }
                }

                if type == "subnet" {
                    Section {
                        if let initial, !initial.isSubnetGroup {
                            Label {
                                Text(String(localized: "Converting an existing selector/urltest group to Subnet will hide the original JSON entry under the same tag. Delete the old group first if you want a clean replacement."))
                                    .font(.caption)
                                    .foregroundColor(.orange)
                            } icon: {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .foregroundColor(.orange)
                            }
                        }
                        Button {
                            openSubnetEditor = true
                        } label: {
                            HStack {
                                Label(String(localized: "Configure Subnet Rules"), systemImage: "wifi.router.fill")
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                    } header: {
                        Text(String(localized: "Network Switch"))
                    } footer: {
                        Text(String(localized: "Subnet policy group automatically switches outbounds based on SSID, BSSID, Router IP, or Network Type."))
                    }
                } else {
                    Section {
                        HStack {
                            Text(String(localized: "Include"))
                            Spacer(minLength: 16)
                            TextField(String(localized: "Regex (Optional)"), text: $includeRegex)
                                .multilineTextAlignment(.trailing)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                #endif
                        }
                        HStack {
                            Text(String(localized: "Exclude"))
                            Spacer(minLength: 16)
                            TextField(String(localized: "Regex (Optional)"), text: $excludeRegex)
                                .multilineTextAlignment(.trailing)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                #endif
                        }
                    } header: {
                        Text(String(localized: "Filter"))
                    } footer: {
                        Text(String(localized: "Filter uses regular expressions.\nFor example:\n新加坡|狮城\n到期|官网"))
                    }

                    Section {
                        Toggle(String(localized: "Use All Proxies"), isOn: $useAllProxies)

                        NavigationLink {
                            VisualOutboundMultiPickerView(
                                title: String(localized: "Proxy Policy Groups"),
                                allTags: groupAndBuiltinTags,
                                selectedTags: $selectedGroupTags
                            )
                        } label: {
                            HStack {
                                Text(String(localized: "Proxy Policy Groups"))
                                Spacer()
                                Text("\(selectedGroupTags.count)")
                                    .foregroundColor(.secondary)
                                    .monospacedDigit()
                            }
                        }

                        NavigationLink {
                            VisualOutboundMultiPickerView(
                                title: String(localized: "Proxies"),
                                allTags: proxyTags,
                                selectedTags: $selectedProxyTags
                            )
                        } label: {
                            HStack {
                                Text(String(localized: "Proxies"))
                                Spacer()
                                Text("\(useAllProxies ? proxyTags.count : selectedProxyTags.count)")
                                    .foregroundColor(.secondary)
                                    .monospacedDigit()
                            }
                        }
                        .disabled(useAllProxies)
                    } footer: {
                        let preview = resolvedPreview
                        if let err = preview.regexError {
                            Text(err)
                                .foregroundColor(.red)
                        } else {
                            Text(
                                String(
                                    format: NSLocalizedString("Matched outbounds: %d", comment: ""),
                                    preview.outbounds.count
                                )
                            )
                        }
                    }

                    if type == "selector" {
                        Section {
                            let candidates = resolvedPreview.outbounds
                            Picker(String(localized: "Default Outbound"), selection: $defaultOutbound) {
                                Text(String(localized: "First Outbound")).tag("")
                                ForEach(candidates, id: \.self) { name in
                                    Text(name).tag(name)
                                }
                                if !defaultOutbound.isEmpty && !candidates.contains(defaultOutbound) {
                                    Text("\(defaultOutbound) (\(String(localized: "Unavailable")))").tag(defaultOutbound)
                                }
                            }
                            Toggle(String(localized: "Interrupt Existing Connections"), isOn: $interruptExistConnections)
                        } header: {
                            Text(String(localized: "Options"))
                        }
                    } else if type == "urltest" {
                        Section {
                            HStack {
                                Text(String(localized: "Test URL"))
                                Spacer(minLength: 16)
                                TextField("https://www.gstatic.com/generate_204", text: $url)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                        .keyboardType(.URL)
                                    #endif
                            }
                            HStack {
                                Text(String(localized: "Interval"))
                                Spacer(minLength: 16)
                                TextField("3m", text: $interval)
                                    .multilineTextAlignment(.trailing)
                                    .autocorrectionDisabledCompat(true)
                                    #if os(iOS)
                                        .textInputAutocapitalization(.never)
                                    #endif
                            }
                            HStack {
                                Text(String(localized: "Tolerance (ms)"))
                                Spacer(minLength: 16)
                                TextField("50", text: $toleranceText, prompt: Text("50"))
                                    .multilineTextAlignment(.trailing)
                                    #if os(iOS)
                                        .keyboardType(.numberPad)
                                    #endif
                            }
                            Toggle(String(localized: "Interrupt Existing Connections"), isOn: $interruptExistConnections)
                        } header: {
                            Text(String(localized: "URL Test"))
                        }
                    }
                }
            }
            .disabled(isSaving)
            .navigationTitle(String(localized: "Policy Group"))
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                            .disabled(isSaving)
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Store") { save() }
                            .disabled(isSaving || (type != "subnet" && tag.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty))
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
                            .disabled(isSaving || (type != "subnet" && tag.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty))
                    }
                }
            #endif
            .sheet(isPresented: $openSubnetEditor) {
                NavigationStackCompat {
                    let cleanTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
                    let effectiveTag = cleanTag.isEmpty ? "Auto-Subnet" : cleanTag
                    let existingSubnet = SubnetPolicyStore.shared.groups(for: profileID)
                        .first(where: { $0.tag == effectiveTag })
                    SubnetGroupEditorView(
                        profileID: profileID,
                        existingGroup: existingSubnet,
                        initialTag: effectiveTag,
                        availableOutbounds: allOutboundTags,
                        onSavedTag: { savedTag in
                            let iconTrimmed = icon.trimmingCharacters(in: .whitespacesAndNewlines)
                            if !iconTrimmed.isEmpty {
                                try? SurgeStyleStore.shared.saveGroupMetadata(
                                    draftMetadata,
                                    forGroup: savedTag,
                                    originalTag: initial?.tag,
                                    profileID: profileID
                                )
                            }
                        }
                    ) { _ in
                        environments.profileUpdate.send()
                        onSubnetSaved()
                        dismiss()
                    }
                    .environmentObject(environments)
                }
            }
            .alertBinding($alert)
            .onAppear {
                guard !hasLoaded else { return }
                hasLoaded = true
                loadInitial()
            }
        }

        private func loadInitial() {
            guard let initial else { return }
            tag = initial.tag
            type = initial.type
            defaultOutbound = initial.defaultOutbound
            interruptExistConnections = initial.interruptExistConnections
            url = initial.url.isEmpty ? "https://www.gstatic.com/generate_204" : initial.url
            interval = initial.interval.isEmpty ? "3m" : initial.interval
            toleranceText = "\(initial.tolerance > 0 ? initial.tolerance : 50)"

            let proxySet = Set(proxyTags)
            let jsonOutboundsSet = Set(initial.outbounds)
            var useMetadataSelections = false
            if let meta = initialMetadata {
                icon = meta.icon
                includeRegex = meta.includeRegex
                excludeRegex = meta.excludeRegex
                if meta.tolerance > 0 && initial.tolerance <= 0 {
                    toleranceText = "\(meta.tolerance)"
                }
                let hasRegex = !meta.includeRegex.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                    !meta.excludeRegex.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                let resolvedFromMeta = (try? GroupOutboundFilterHelper.resolveOutbounds(
                    metadata: meta,
                    allProxyTags: proxyTags,
                    currentGroupTag: initial.tag
                )) ?? []
                if hasRegex || Set(resolvedFromMeta) == jsonOutboundsSet {
                    useAllProxies = meta.useAllProxies
                    selectedGroupTags = meta.selectedGroupTags
                    selectedProxyTags = meta.selectedProxyTags
                    useMetadataSelections = true
                }
            }

            if !useMetadataSelections {
                var groupsFound: [String] = []
                var proxiesFound: [String] = []
                for out in initial.outbounds {
                    if proxySet.contains(out) {
                        proxiesFound.append(out)
                    } else {
                        groupsFound.append(out)
                    }
                }
                selectedGroupTags = groupsFound
                selectedProxyTags = proxiesFound
                useAllProxies = !proxyTags.isEmpty && proxiesFound.count == proxyTags.count && Set(proxiesFound) == proxySet
            }
        }

        private func save() {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Group tag cannot be empty."))
                return
            }

            if type == "subnet" {
                let existingStandardTags = Set(groupAndBuiltinTags)
                if initial == nil && existingStandardTags.contains(trimmedTag) {
                    alert = Alert(errorMessage: String(format: NSLocalizedString("Tag \"%@\" already exists.", comment: ""), trimmedTag))
                    return
                }
                openSubnetEditor = true
                return
            }

            let trimmedTolerance = toleranceText.trimmingCharacters(in: .whitespacesAndNewlines)
            let resolvedTolerance: Int
            if type == "urltest" {
                if trimmedTolerance.isEmpty {
                    resolvedTolerance = 0
                } else {
                    guard let val = Int(trimmedTolerance), val >= 0 else {
                        alert = Alert(errorMessage: String(localized: "Tolerance (ms) must be a non-negative integer."))
                        return
                    }
                    resolvedTolerance = val
                }
            } else {
                resolvedTolerance = parsedTolerance
            }

            var meta = draftMetadata
            meta.tolerance = resolvedTolerance
            do {
                let resolved = try GroupOutboundFilterHelper.resolveOutbounds(
                    metadata: meta,
                    allProxyTags: proxyTags,
                    currentGroupTag: trimmedTag
                )
                guard !resolved.isEmpty else {
                    alert = Alert(errorMessage: String(localized: "Select at least one outbound or relax your filter."))
                    return
                }

                let resolvedDefault: String
                if type == "selector" {
                    if !defaultOutbound.isEmpty && !resolved.contains(defaultOutbound) {
                        alert = Alert(errorMessage: String(format: NSLocalizedString("Default outbound \"%@\" is not in the selected outbounds.", comment: ""), defaultOutbound))
                        return
                    }
                    resolvedDefault = defaultOutbound
                } else {
                    resolvedDefault = ""
                }

                let item = VisualGroupItem(
                    tag: trimmedTag,
                    type: type,
                    outbounds: resolved,
                    defaultOutbound: resolvedDefault,
                    url: url.trimmingCharacters(in: .whitespacesAndNewlines),
                    interval: interval.trimmingCharacters(in: .whitespacesAndNewlines),
                    tolerance: resolvedTolerance,
                    interruptExistConnections: interruptExistConnections,
                    isSubnetGroup: false,
                    rawObject: initial?.rawObject ?? [:]
                )

                isSaving = true
                Task {
                    do {
                        try await onSaveStandard(item, meta, initial?.tag)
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
            } catch {
                alert = Alert(error)
            }
        }
    }

    // MARK: - Subviews

    private struct VisualPolicyGroupTypePickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedType: String

        private let types: [(id: String, title: String)] = [
            ("selector", String(localized: "Manual Select")),
            ("urltest", String(localized: "Auto Select")),
            ("subnet", String(localized: "Network Switch")),
        ]

        var body: some View {
            List {
                ForEach(types, id: \.id) { item in
                    Button {
                        selectedType = item.id
                        dismiss()
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.title)
                                    .foregroundColor(.primary)
                                Text(item.id)
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                            Spacer()
                            if selectedType == item.id {
                                Image(systemName: "checkmark")
                                    .foregroundColor(.accentColor)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .navigationTitle(String(localized: "Type"))
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    private struct VisualOutboundMultiPickerView: View {
        let title: String
        let allTags: [String]
        @Binding var selectedTags: [String]

        private var displayedTags: [String] {
            var seen = Set<String>()
            var result: [String] = []
            for tag in allTags + selectedTags where !tag.isEmpty {
                if seen.insert(tag).inserted {
                    result.append(tag)
                }
            }
            return result
        }

        var body: some View {
            let items = displayedTags
            List {
                if !items.isEmpty {
                    let allSelected = Set(selectedTags).isSuperset(of: items)
                    Section {
                        Button(allSelected ? String(localized: "Deselect All") : String(localized: "Select All")) {
                            if allSelected {
                                selectedTags = []
                            } else {
                                selectedTags = items
                            }
                        }
                    }
                }
                Section {
                    if items.isEmpty {
                        Text(String(localized: "No items available."))
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(items, id: \.self) { name in
                            let isUnknown = !allTags.contains(name)
                            Button {
                                if let idx = selectedTags.firstIndex(of: name) {
                                    selectedTags.remove(at: idx)
                                } else {
                                    selectedTags.append(name)
                                }
                            } label: {
                                HStack {
                                    Text(isUnknown ? "\(name) (\(String(localized: "Custom")))" : name)
                                        .foregroundColor(isUnknown ? .orange : .primary)
                                    Spacer()
                                    if selectedTags.contains(name) {
                                        Image(systemName: "checkmark")
                                            .foregroundColor(.accentColor)
                                    }
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .navigationTitle(title)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    struct GroupIconPreview: View {
        let icon: String

        var body: some View {
            if let url = URL(string: icon), icon.lowercased().hasPrefix("http") {
                AsyncImage(url: url) { image in
                    image.resizable().aspectRatio(contentMode: .fit)
                } placeholder: {
                    Image(systemName: "circle.grid.2x2")
                        .foregroundColor(.accentColor)
                }
                .frame(width: 20, height: 20)
            } else {
                Text(icon)
                    .font(.body)
            }
        }
    }
#endif
