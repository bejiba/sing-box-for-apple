#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI

    // MARK: - Rule Sets List (Visual Editor -> Rule Sets)

    @MainActor
    public struct VisualRuleSetListView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments

        private let profileID: Int64
        @StateObject private var store: ConfigEditorStore

        @State private var ruleSets: [VisualRuleSetItem] = []
        @State private var outboundTags: [String] = []
        @State private var groupMetadata: [String: GroupEditorMetadata] = [:]
        @State private var isLoading = true
        @State private var isCreating = false
        @State private var editingItem: VisualRuleSetItem?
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
                } else if ruleSets.isEmpty {
                    Text("No rule sets found in this profile.")
                        .foregroundColor(.secondary)
                } else {
                    Section {
                        ForEach(Array(ruleSets.enumerated()), id: \.element.id) { index, item in
                            #if os(iOS)
                                Button {
                                    guard !editMode.isEditing else { return }
                                    editingItem = item
                                } label: {
                                    ruleSetRow(item)
                                }
                                .buttonStyle(.plain)
                            #else
                                Button {
                                    editingItem = item
                                } label: {
                                    ruleSetRow(item)
                                }
                                .buttonStyle(.plain)
                                .contextMenu {
                                    if index > 0 {
                                        Button {
                                            moveRuleSets(from: IndexSet(integer: index), to: index - 1)
                                        } label: {
                                            Label(String(localized: "Move Up"), systemImage: "arrow.up")
                                        }
                                    }
                                    if index < ruleSets.count - 1 {
                                        Button {
                                            moveRuleSets(from: IndexSet(integer: index), to: index + 2)
                                        } label: {
                                            Label(String(localized: "Move Down"), systemImage: "arrow.down")
                                        }
                                    }
                                    Button(role: .destructive) {
                                        requestDeleteRuleSets(at: IndexSet(integer: index))
                                    } label: {
                                        Label(String(localized: "Delete"), systemImage: "trash")
                                    }
                                }
                            #endif
                        }
                        .onMove(perform: moveRuleSets)
                        .onDelete(perform: requestDeleteRuleSets)
                    }
                }
            }
            #if os(iOS)
                .listStyle(.insetGrouped)
            #endif
            .navigationTitle("Rule Sets")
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
                        .disabled(ruleSets.isEmpty && editMode != .active)
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                            .disabled(isLoading)
                    }
                }
                .environment(\.editMode, $editMode)
            #else
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                            .disabled(isLoading)
                    }
                }
            #endif
            .sheet(isPresented: $isCreating) {
                NavigationStackCompat {
                    VisualRuleSetEditorSheet(
                        initial: nil,
                        outboundTags: outboundTags,
                        groupMetadata: groupMetadata
                    ) { item, originalTag in
                        try await saveItem(item, originalTag: originalTag)
                    }
                }
            }
            .sheet(item: $editingItem) { item in
                NavigationStackCompat {
                    VisualRuleSetEditorSheet(
                        initial: item,
                        outboundTags: outboundTags,
                        groupMetadata: groupMetadata
                    ) { updated, originalTag in
                        try await saveItem(updated, originalTag: originalTag)
                    }
                }
            }
            .confirmationDialog(
                String(localized: "Referenced Rule Set"),
                isPresented: $showDeleteConfirmation,
                titleVisibility: .visible
            ) {
                Button(String(localized: "Delete & Clean References"), role: .destructive) {
                    performDeleteRuleSets(pendingDeleteTags, cleanReferences: true)
                }
                Button(String(localized: "Cancel"), role: .cancel) {
                    pendingDeleteTags = []
                    pendingDeleteReferences = []
                }
            } message: {
                let names = pendingDeleteTags.joined(separator: ", ")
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

        @ViewBuilder
        private func ruleSetRow(_ item: VisualRuleSetItem) -> some View {
            HStack {
                VStack(alignment: .leading, spacing: 5) {
                    Text(item.tag)
                        .font(.body)
                        .foregroundColor(.primary)
                    Text(item.type.uppercased())
                        .font(.caption2.weight(.semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(item.type.lowercased() == "remote" ? Color(red: 0.25, green: 0.78, blue: 0.42) : Color.gray)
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

        private func notifyProfileUpdated() {
            suppressNextProfileUpdate = true
            environments.profileUpdate.send()
        }

        private func reload() {
            Task {
                do {
                    try await store.load()
                    let raw = try store.formattedJSON()
                    let list = ConfigJSONHelper.ruleSets(from: raw)
                    var tags = store.allOutboundTags
                    for builtin in ["direct", "block"] where !tags.contains(builtin) {
                        tags.append(builtin)
                    }
                    let meta = SurgeStyleStore.shared.groupMetadata(for: profileID)
                    await MainActor.run {
                        ruleSets = list
                        outboundTags = tags
                        groupMetadata = meta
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

        private func saveItem(_ item: VisualRuleSetItem, originalTag: String?) async throws {
            guard store.isLoaded else {
                throw NSError(domain: "VisualRuleSetListView", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
            }
            let previousRoute = store.rootObject["route"]
            let previousDNS = store.rootObject["dns"]
            let previousOutbounds = store.outbounds

            // Prevent silent overwrite when creating or renaming onto an existing tag
            let existingList = store.ruleSets
            if let originalTag {
                if originalTag != item.tag && existingList.contains(where: { ($0["tag"] as? String) == item.tag }) {
                    throw NSError(domain: "VisualRuleSetListView", code: 2, userInfo: [NSLocalizedDescriptionKey: String(format: NSLocalizedString("Rule set \"%@\" already exists.", comment: ""), item.tag)])
                }
            } else if existingList.contains(where: { ($0["tag"] as? String) == item.tag }) {
                throw NSError(domain: "VisualRuleSetListView", code: 2, userInfo: [NSLocalizedDescriptionKey: String(format: NSLocalizedString("Rule set \"%@\" already exists.", comment: ""), item.tag)])
            }

            var resolvedItem = item
            if resolvedItem.type == "remote" && !resolvedItem.downloadDetour.isEmpty {
                let existingTags = Set(store.outbounds.compactMap { $0["tag"] as? String })
                if !existingTags.contains(resolvedItem.downloadDetour) {
                    let lower = resolvedItem.downloadDetour.lowercased()
                    if lower == "direct" {
                        resolvedItem.downloadDetour = store.resolveOutboundTag(forPolicyChoice: "DIRECT")
                    } else if lower == "block" || lower == "reject" {
                        resolvedItem.downloadDetour = store.resolveOutboundTag(forPolicyChoice: "REJECT")
                    }
                }
            }

            do {
                let currentRaw = try store.formattedJSON()
                let updatedRaw = try ConfigJSONHelper.upsertRuleSet(resolvedItem, originalTag: originalTag, in: currentRaw)
                let parsedUpdated = try ConfigEditorStore.parse(updatedRaw)
                if let route = parsedUpdated["route"] {
                    store.rootObject["route"] = route
                } else {
                    store.rootObject.removeValue(forKey: "route")
                }
                if let originalTag, originalTag != resolvedItem.tag {
                    store.renameRuleSetReferences(from: originalTag, to: resolvedItem.tag)
                }
                try await store.save(validateKernel: true)
            } catch {
                store.rootObject["outbounds"] = previousOutbounds
                if let previousRoute { store.rootObject["route"] = previousRoute } else { store.rootObject.removeValue(forKey: "route") }
                if let previousDNS { store.rootObject["dns"] = previousDNS } else { store.rootObject.removeValue(forKey: "dns") }
                reload()
                throw error
            }
            if let raw = try? store.formattedJSON() {
                ruleSets = ConfigJSONHelper.ruleSets(from: raw)
            }
            notifyProfileUpdated()
            await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
        }

        private func moveRuleSets(from source: IndexSet, to destination: Int) {
            guard !isLoading, store.isLoaded else { return }
            var list = store.ruleSets
            list.move(fromOffsets: source, toOffset: destination)
            store.ruleSets = list
            if let raw = try? store.formattedJSON() {
                ruleSets = ConfigJSONHelper.ruleSets(from: raw)
            }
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

        private func requestDeleteRuleSets(at offsets: IndexSet) {
            guard !isLoading, store.isLoaded else { return }
            let tags = offsets.compactMap { index -> String? in
                guard index < ruleSets.count else { return nil }
                return ruleSets[index].tag
            }
            guard !tags.isEmpty else { return }

            var allRefs: [String] = []
            for tag in tags {
                allRefs.append(contentsOf: store.references(toRuleSet: tag))
            }
            let uniqueRefs = Array(NSOrderedSet(array: allRefs)) as? [String] ?? allRefs
            if !uniqueRefs.isEmpty {
                pendingDeleteTags = tags
                pendingDeleteReferences = uniqueRefs
                showDeleteConfirmation = true
            } else {
                performDeleteRuleSets(tags, cleanReferences: true)
            }
        }

        private func performDeleteRuleSets(_ tags: [String], cleanReferences: Bool) {
            let tagSet = Set(tags)
            guard !tagSet.isEmpty else { return }
            Task {
                do {
                    var list = store.ruleSets
                    list.removeAll { tagSet.contains(($0["tag"] as? String) ?? "") }
                    store.ruleSets = list
                    if cleanReferences {
                        for tag in tags {
                            store.removeRuleSetReferences(tag: tag)
                        }
                    }
                    try await store.save(validateKernel: true)
                    await MainActor.run {
                        pendingDeleteTags = []
                        pendingDeleteReferences = []
                        if let raw = try? store.formattedJSON() {
                            ruleSets = ConfigJSONHelper.ruleSets(from: raw)
                        }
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

    // MARK: - Rule Set Editor Sheet

    @MainActor
    private struct VisualRuleSetEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        let initial: VisualRuleSetItem?
        let outboundTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]
        let onSave: (VisualRuleSetItem, String?) async throws -> Void

        @State private var hasLoaded = false
        @State private var tag = ""
        @State private var type = "remote"
        @State private var format = "binary"
        @State private var remoteURL = ""
        @State private var localPath = ""
        @State private var downloadDetour = ""
        @State private var updateInterval = ""
        @State private var isSaving = false
        @State private var alert: Alert?

        private var formatDisplay: String {
            format == "source" ? String(localized: "Source File") : String(localized: "Binary")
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

                    Picker(String(localized: "Type"), selection: $type) {
                        Text("remote").tag("remote")
                        Text("local").tag("local")
                    }

                    NavigationLink {
                        VisualRuleSetFormatPickerView(selectedFormat: $format)
                    } label: {
                        HStack {
                            Text(String(localized: "Format"))
                            Spacer()
                            Text(formatDisplay)
                                .foregroundColor(.secondary)
                        }
                    }
                }

                if type == "remote" {
                    Section {
                        HStack {
                            Text("URL")
                            Spacer(minLength: 16)
                            TextField("https://...", text: $remoteURL)
                                .multilineTextAlignment(.trailing)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                    .keyboardType(.URL)
                                #endif
                        }

                        NavigationLink {
                            VisualDetourPickerView(
                                selectedDetour: $downloadDetour,
                                outboundTags: outboundTags,
                                groupMetadata: groupMetadata
                            )
                        } label: {
                            HStack {
                                Text(String(localized: "Download Detour"))
                                Spacer()
                                if downloadDetour.isEmpty {
                                    Text(String(localized: "Default"))
                                        .foregroundColor(.secondary)
                                } else {
                                    HStack(spacing: 4) {
                                        if let icon = groupMetadata[downloadDetour]?.icon, !icon.isEmpty {
                                            GroupIconPreview(icon: icon)
                                        }
                                        Text(downloadDetour)
                                            .foregroundColor(.secondary)
                                    }
                                }
                            }
                        }

                        HStack {
                            Text(String(localized: "Update Interval"))
                            Spacer(minLength: 16)
                            TextField("1d", text: $updateInterval)
                                .multilineTextAlignment(.trailing)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                #endif
                        }
                    } footer: {
                        Text(String(localized: "The outbound tag for downloading rule-sets.\nIf empty, the default outbound will be used.\n\nUpdate interval for remote rule-sets.\nIf empty, \"1d\" will be used."))
                    }
                } else {
                    Section {
                        HStack {
                            Text(String(localized: "File Path"))
                            Spacer(minLength: 16)
                            TextField("/path/to/rule.srs", text: $localPath)
                                .multilineTextAlignment(.trailing)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                #endif
                        }
                    }
                }
            }
            .disabled(isSaving)
            .navigationTitle(String(localized: "Rule Set"))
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
                if let initial {
                    tag = initial.tag
                    type = initial.type
                    format = initial.format
                    if initial.type == "local" {
                        localPath = initial.pathOrURL
                    } else {
                        remoteURL = initial.pathOrURL
                    }
                    downloadDetour = initial.downloadDetour
                    updateInterval = initial.updateInterval
                }
            }
        }

        private func save() {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Tag cannot be empty."))
                return
            }
            let activePath = (type == "local" ? localPath : remoteURL).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !activePath.isEmpty else {
                alert = Alert(errorMessage: type == "local" ? String(localized: "File path cannot be empty.") : String(localized: "URL cannot be empty."))
                return
            }
            let item = VisualRuleSetItem(
                tag: trimmedTag,
                type: type,
                format: format,
                pathOrURL: activePath,
                downloadDetour: downloadDetour.trimmingCharacters(in: .whitespacesAndNewlines),
                updateInterval: updateInterval.trimmingCharacters(in: .whitespacesAndNewlines),
                rawObject: initial?.rawObject ?? [:]
            )
            isSaving = true
            Task {
                do {
                    try await onSave(item, initial?.tag)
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

    private struct VisualRuleSetFormatPickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedFormat: String

        var body: some View {
            List {
                Button {
                    selectedFormat = "source"
                    dismiss()
                } label: {
                    HStack {
                        Text(String(localized: "Source File"))
                            .foregroundColor(.primary)
                        Spacer()
                        if selectedFormat == "source" {
                            Image(systemName: "checkmark").foregroundColor(.accentColor)
                        }
                    }
                }
                .buttonStyle(.plain)

                Button {
                    selectedFormat = "binary"
                    dismiss()
                } label: {
                    HStack {
                        Text(String(localized: "Binary"))
                            .foregroundColor(.primary)
                        Spacer()
                        if selectedFormat == "binary" {
                            Image(systemName: "checkmark").foregroundColor(.accentColor)
                        }
                    }
                }
                .buttonStyle(.plain)
            }
            .navigationTitle(String(localized: "Format"))
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    private struct VisualDetourPickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedDetour: String
        let outboundTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]

        var body: some View {
            List {
                Button {
                    selectedDetour = ""
                    dismiss()
                } label: {
                    HStack {
                        Text(String(localized: "Default"))
                            .foregroundColor(.primary)
                        Spacer()
                        if selectedDetour.isEmpty {
                            Image(systemName: "checkmark").foregroundColor(.accentColor)
                        }
                    }
                }
                .buttonStyle(.plain)

                ForEach(outboundTags, id: \.self) { tag in
                    Button {
                        selectedDetour = tag
                        dismiss()
                    } label: {
                        HStack {
                            if let icon = groupMetadata[tag]?.icon, !icon.isEmpty {
                                GroupIconPreview(icon: icon)
                            }
                            Text(tag)
                                .foregroundColor(.primary)
                            Spacer()
                            if selectedDetour == tag {
                                Image(systemName: "checkmark").foregroundColor(.accentColor)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }

                if !selectedDetour.isEmpty && !outboundTags.contains(selectedDetour) {
                    Section(String(localized: "Unavailable")) {
                        Button {
                            selectedDetour = ""
                            dismiss()
                        } label: {
                            HStack {
                                Text(String(format: NSLocalizedString("Clear Missing: %@", comment: ""), selectedDetour))
                                    .foregroundColor(.orange)
                                Spacer()
                                Image(systemName: "xmark.circle.fill").foregroundColor(.orange)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .navigationTitle(String(localized: "Download Detour"))
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }
#endif
