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
                } else if ruleSets.isEmpty {
                    Text("No rule sets found in this profile.")
                        .foregroundColor(.secondary)
                } else {
                    Section {
                        ForEach(ruleSets) { item in
                            #if os(iOS)
                                if editMode.isEditing {
                                    ruleSetRow(item)
                                } else {
                                    Button {
                                        editingItem = item
                                    } label: {
                                        ruleSetRow(item)
                                    }
                                    .buttonStyle(.plain)
                                }
                            #else
                                Button {
                                    editingItem = item
                                } label: {
                                    ruleSetRow(item)
                                }
                                .buttonStyle(.plain)
                            #endif
                        }
                        .onMove(perform: moveRuleSets)
                        .onDelete(perform: deleteRuleSets)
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
                        if !ruleSets.isEmpty || editMode == .active {
                            EditButton()
                        }
                        Button { isCreating = true } label: { Image(systemName: "plus") }
                    }
                }
                .environment(\.editMode, $editMode)
            #else
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        Button { isCreating = true } label: { Image(systemName: "plus") }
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
            .alertBinding($alert)
            .onAppear { reload() }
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

        private func reload() {
            Task {
                do {
                    try await store.load()
                    let raw = try store.formattedJSON()
                    let list = ConfigJSONHelper.ruleSets(from: raw)
                    let tags = store.allOutboundTags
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
            var list = store.ruleSets
            var obj = item.rawObject
            obj["tag"] = item.tag
            obj["type"] = item.type
            obj["format"] = item.format
            if item.type == "local" {
                obj["path"] = item.pathOrURL
                obj.removeValue(forKey: "url")
                obj.removeValue(forKey: "download_detour")
                obj.removeValue(forKey: "update_interval")
            } else {
                obj["url"] = item.pathOrURL
                obj.removeValue(forKey: "path")
                if item.downloadDetour.isEmpty {
                    obj.removeValue(forKey: "download_detour")
                } else {
                    obj["download_detour"] = item.downloadDetour
                }
                if item.updateInterval.isEmpty {
                    obj.removeValue(forKey: "update_interval")
                } else {
                    obj["update_interval"] = item.updateInterval
                }
            }
            if let originalTag, let idx = list.firstIndex(where: { ($0["tag"] as? String) == originalTag }) {
                list[idx] = obj
            } else if let idx = list.firstIndex(where: { ($0["tag"] as? String) == item.tag }) {
                list[idx] = obj
            } else {
                list.append(obj)
            }
            store.ruleSets = list
            try await store.save(validateKernel: false)
            environments.profileUpdate.send()
            reload()
        }

        private func moveRuleSets(from source: IndexSet, to destination: Int) {
            var list = store.ruleSets
            list.move(fromOffsets: source, toOffset: destination)
            store.ruleSets = list
            if let raw = try? store.formattedJSON() {
                ruleSets = ConfigJSONHelper.ruleSets(from: raw)
            }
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

        private func deleteRuleSets(at offsets: IndexSet) {
            let tags = Set(offsets.compactMap { index -> String? in
                guard index < ruleSets.count else { return nil }
                return ruleSets[index].tag
            })
            guard !tags.isEmpty else { return }
            var list = store.ruleSets
            list.removeAll { tags.contains(($0["tag"] as? String) ?? "") }
            store.ruleSets = list
            if let raw = try? store.formattedJSON() {
                ruleSets = ConfigJSONHelper.ruleSets(from: raw)
            }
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
    }

    // MARK: - Rule Set Editor Sheet

    @MainActor
    private struct VisualRuleSetEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        let initial: VisualRuleSetItem?
        let outboundTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]
        let onSave: (VisualRuleSetItem, String?) async throws -> Void

        @State private var tag = ""
        @State private var type = "remote"
        @State private var format = "source"
        @State private var pathOrURL = ""
        @State private var downloadDetour = ""
        @State private var updateInterval = "1d"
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
                            TextField("https://...", text: $pathOrURL)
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
                            TextField("/path/to/rule.srs", text: $pathOrURL)
                                .multilineTextAlignment(.trailing)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                #endif
                        }
                    }
                }
            }
            .navigationTitle(String(localized: "Rule Set"))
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
                if let initial {
                    tag = initial.tag
                    type = initial.type
                    format = initial.format
                    pathOrURL = initial.pathOrURL
                    downloadDetour = initial.downloadDetour
                    updateInterval = initial.updateInterval.isEmpty ? "1d" : initial.updateInterval
                }
            }
        }

        private func save() {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Tag cannot be empty."))
                return
            }
            let trimmedPath = pathOrURL.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedPath.isEmpty else {
                alert = Alert(errorMessage: type == "local" ? String(localized: "File path cannot be empty.") : String(localized: "URL cannot be empty."))
                return
            }
            let item = VisualRuleSetItem(
                tag: trimmedTag,
                type: type,
                format: format,
                pathOrURL: trimmedPath,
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
            }
            .navigationTitle(String(localized: "Download Detour"))
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }
#endif
