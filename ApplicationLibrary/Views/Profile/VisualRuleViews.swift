#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI

    // MARK: - Route Rules List (Visual Editor -> Rules)

    @MainActor
    public struct VisualRouteRuleListView: View {
        @EnvironmentObject private var environments: ExtensionEnvironments

        private let profileID: Int64
        @StateObject private var store: ConfigEditorStore

        @State private var rules: [VisualRouteRuleItem] = []
        @State private var routeFinal: String = ""
        @State private var groupTags: [String] = []
        @State private var proxyAndBuiltinTags: [String] = []
        @State private var groupMetadata: [String: GroupEditorMetadata] = [:]
        @State private var availableRuleSetTags: [String] = []
        @State private var isLoading = true

        @State private var isCreating = false
        @State private var editingRule: VisualRouteRuleItem?
        @State private var isEditingFinal = false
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
                } else {
                    Section {
                        ForEach(Array(rules.enumerated()), id: \.element.id) { index, rule in
                            #if os(iOS)
                                Button {
                                    guard !editMode.isEditing else { return }
                                    editingRule = rule
                                } label: {
                                    ruleRow(rule)
                                }
                                .buttonStyle(.plain)
                            #else
                                Button {
                                    editingRule = rule
                                } label: {
                                    ruleRow(rule)
                                }
                                .buttonStyle(.plain)
                                .contextMenu {
                                    if index > 0 {
                                        Button {
                                            moveRules(from: IndexSet(integer: index), to: index - 1)
                                        } label: {
                                            Label(String(localized: "Move Up"), systemImage: "arrow.up")
                                        }
                                    }
                                    if index < rules.count - 1 {
                                        Button {
                                            moveRules(from: IndexSet(integer: index), to: index + 2)
                                        } label: {
                                            Label(String(localized: "Move Down"), systemImage: "arrow.down")
                                        }
                                    }
                                    Button(role: .destructive) {
                                        deleteRules(at: IndexSet(integer: index))
                                    } label: {
                                        Label(String(localized: "Delete"), systemImage: "trash")
                                    }
                                }
                            #endif
                        }
                        .onMove(perform: moveRules)
                        .onDelete(perform: deleteRules)

                        // Pinned FINAL fallback row (non-deletable, non-movable)
                        Button {
                            isEditingFinal = true
                        } label: {
                            finalRow
                        }
                        .buttonStyle(.plain)
                        #if os(iOS)
                            .deleteDisabled(true)
                            .moveDisabled(true)
                        #endif
                    }
                }
            }
            #if os(iOS)
                .listStyle(.insetGrouped)
            #endif
            .navigationTitle("Rules")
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
                        .disabled(rules.isEmpty && editMode != .active)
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
                    VisualRouteRuleEditorSheet(
                        initialRule: nil,
                        initialStrategy: defaultStrategyChoice,
                        availableRuleSetTags: availableRuleSetTags,
                        groupTags: groupTags,
                        extraOutboundTags: proxyAndBuiltinTags,
                        groupMetadata: groupMetadata
                    ) { conditions, strategyChoice in
                        try await saveRule(at: nil, base: [:], conditions: conditions, strategyChoice: strategyChoice)
                    }
                }
            }
            .sheet(item: $editingRule) { rule in
                NavigationStackCompat {
                    VisualRouteRuleEditorSheet(
                        initialRule: rule,
                        initialStrategy: initialStrategyDisplay(for: rule),
                        availableRuleSetTags: availableRuleSetTags,
                        groupTags: groupTags,
                        extraOutboundTags: proxyAndBuiltinTags,
                        groupMetadata: groupMetadata
                    ) { conditions, strategyChoice in
                        try await saveRule(at: rule.index, base: rule.rawObject, conditions: conditions, strategyChoice: strategyChoice)
                    }
                }
            }
            .sheet(isPresented: $isEditingFinal) {
                NavigationStackCompat {
                    VisualFinalPolicyPickerSheet(
                        selectedStrategy: store.displayPolicyName(forOutboundTag: routeFinal.isEmpty ? defaultStrategyChoice : routeFinal),
                        groupTags: groupTags,
                        extraOutboundTags: proxyAndBuiltinTags,
                        groupMetadata: groupMetadata
                    ) { choice in
                        guard store.isLoaded else {
                            throw NSError(domain: "VisualRouteRuleListView", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
                        }
                        let previousOutbounds = store.outbounds
                        let previousRoute = store.rootObject["route"]
                        do {
                            let resolvedTag = store.resolveOutboundTag(forPolicyChoice: choice)
                            store.routeFinal = resolvedTag
                            try await store.save(validateKernel: true)
                        } catch {
                            store.rootObject["outbounds"] = previousOutbounds
                            if let previousRoute { store.rootObject["route"] = previousRoute } else { store.rootObject.removeValue(forKey: "route") }
                            reload()
                            throw error
                        }
                        routeFinal = store.routeFinal
                        notifyProfileUpdated()
                        await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
                    }
                }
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

        private func initialStrategyDisplay(for rule: VisualRouteRuleItem) -> String {
            if let action = rule.rawObject["action"] as? String, action != "route", !action.isEmpty {
                return action
            }
            return store.displayPolicyName(forOutboundTag: rule.outbound)
        }

        private var defaultStrategyChoice: String {
            groupTags.first ?? "DIRECT"
        }

        @ViewBuilder
        private func ruleRow(_ rule: VisualRouteRuleItem) -> some View {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 5) {
                    Text(rule.summaryTitle)
                        .font(.body)
                        .foregroundColor(.primary)
                        .lineLimit(1)
                    Text(rule.badgeText)
                        .font(.caption2.weight(.semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color(red: 0.25, green: 0.78, blue: 0.42))
                        .cornerRadius(4)
                }

                Spacer(minLength: 8)

                strategyBadge(forOutbound: rule.outbound)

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
            .padding(.vertical, 3)
            .contentShape(Rectangle())
        }

        private var finalRow: some View {
            let resolvedFinal = routeFinal.isEmpty ? defaultStrategyChoice : routeFinal
            return HStack(spacing: 10) {
                Text("FINAL")
                    .font(.caption2.weight(.semibold))
                    .foregroundColor(.white)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(Color(red: 0.25, green: 0.78, blue: 0.42))
                    .cornerRadius(4)

                Spacer(minLength: 8)

                strategyBadge(forOutbound: resolvedFinal)

                Image(systemName: "chevron.right")
                    .font(.caption)
                    .foregroundColor(.secondary)
            }
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }

        @ViewBuilder
        private func strategyBadge(forOutbound outboundTag: String) -> some View {
            let display = store.displayPolicyName(forOutboundTag: outboundTag)
            let iconText = (groupMetadata[outboundTag]?.icon ?? groupMetadata[display]?.icon ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            HStack(spacing: 5) {
                if !iconText.isEmpty {
                    GroupIconPreview(icon: iconText)
                }
                Text(display)
                    .font(.subheadline)
                    .foregroundColor(.secondary)
                    .lineLimit(1)
            }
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
                    let loadedRules = ConfigJSONHelper.routeRules(from: raw)
                    let loadedFinal = ConfigJSONHelper.routeFinal(from: raw)
                    let loadedGroups = ConfigJSONHelper.groups(from: raw, profileID: profileID).map(\.tag)
                    let groupSet = Set(loadedGroups)
                    let loadedExtras = store.outbounds.compactMap { dict -> String? in
                        guard let tag = dict["tag"] as? String, !tag.isEmpty, !groupSet.contains(tag) else { return nil }
                        let type = ((dict["type"] as? String) ?? "").lowercased()
                        if type == "direct" || type == "block" { return nil }
                        return tag
                    }
                    let loadedMeta = SurgeStyleStore.shared.groupMetadata(for: profileID)
                    let loadedRuleSets = ConfigJSONHelper.ruleSets(from: raw).map(\.tag)
                    await MainActor.run {
                        rules = loadedRules
                        routeFinal = loadedFinal
                        groupTags = loadedGroups
                        proxyAndBuiltinTags = loadedExtras
                        groupMetadata = loadedMeta
                        availableRuleSetTags = loadedRuleSets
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

        private func saveRule(
            at index: Int?,
            base: [String: Any],
            conditions: [RouteRuleConditionDraft],
            strategyChoice: String
        ) async throws {
            guard store.isLoaded else {
                throw NSError(domain: "VisualRouteRuleListView", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Configuration is not loaded yet.")])
            }
            let previousOutbounds = store.outbounds
            let previousRoute = store.rootObject["route"]
            do {
                let resolvedOutbound: String
                if let existingAction = base["action"] as? String,
                   existingAction != "route",
                   strategyChoice == existingAction
                {
                    resolvedOutbound = existingAction
                } else {
                    resolvedOutbound = store.resolveOutboundTag(forPolicyChoice: strategyChoice)
                }
                let updatedObject = ConfigJSONHelper.buildRuleObject(
                    base: base,
                    conditions: conditions,
                    outboundTag: resolvedOutbound
                )
                var list = store.routeRules
                if let index {
                    guard index >= 0 && index < list.count else {
                        throw NSError(domain: "VisualRouteRuleListView", code: 2, userInfo: [NSLocalizedDescriptionKey: String(localized: "Rule index is out of range. Please reload and try again.")])
                    }
                    list[index] = updatedObject
                } else {
                    list.append(updatedObject)
                }
                store.routeRules = list
                try await store.save(validateKernel: true)
            } catch {
                store.rootObject["outbounds"] = previousOutbounds
                if let previousRoute { store.rootObject["route"] = previousRoute } else { store.rootObject.removeValue(forKey: "route") }
                reload()
                throw error
            }
            if let raw = try? store.formattedJSON() {
                rules = ConfigJSONHelper.routeRules(from: raw)
            }
            notifyProfileUpdated()
            await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
        }

        private func moveRules(from source: IndexSet, to destination: Int) {
            guard !isLoading, store.isLoaded else { return }
            var list = store.routeRules
            list.move(fromOffsets: source, toOffset: destination)
            store.routeRules = list
            if let raw = try? store.formattedJSON() {
                rules = ConfigJSONHelper.routeRules(from: raw)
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

        private func deleteRules(at offsets: IndexSet) {
            guard !isLoading, store.isLoaded else { return }
            var list = store.routeRules
            list.remove(atOffsets: offsets)
            store.routeRules = list
            if let raw = try? store.formattedJSON() {
                rules = ConfigJSONHelper.routeRules(from: raw)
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
    }

    // MARK: - Rule Editor Modal (Edit Rule / New Rule)

    @MainActor
    private struct VisualRouteRuleEditorSheet: View {
        @Environment(\.dismiss) private var dismiss

        let initialRule: VisualRouteRuleItem?
        let availableRuleSetTags: [String]
        let groupTags: [String]
        let extraOutboundTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]
        let onSave: ([RouteRuleConditionDraft], String) async throws -> Void

        @State private var conditions: [RouteRuleConditionDraft]
        @State private var strategy: String
        @State private var isSaving = false
        @State private var alert: Alert?

        init(
            initialRule: VisualRouteRuleItem?,
            initialStrategy: String,
            availableRuleSetTags: [String],
            groupTags: [String],
            extraOutboundTags: [String],
            groupMetadata: [String: GroupEditorMetadata],
            onSave: @escaping ([RouteRuleConditionDraft], String) async throws -> Void
        ) {
            self.initialRule = initialRule
            self.availableRuleSetTags = availableRuleSetTags
            self.groupTags = groupTags
            self.extraOutboundTags = extraOutboundTags
            self.groupMetadata = groupMetadata
            self.onSave = onSave

            if let initialRule {
                let extracted = ConfigJSONHelper.extractRuleConditions(from: initialRule.rawObject)
                _conditions = State(initialValue: extracted.isEmpty ? [RouteRuleConditionDraft(key: "rule_set", values: [])] : extracted)
            } else {
                _conditions = State(initialValue: [RouteRuleConditionDraft(key: "rule_set", values: [])])
            }
            _strategy = State(initialValue: initialStrategy)
        }

        private var unusedSupportedKeys: [String] {
            let used = Set(conditions.map(\.key))
            return RouteRuleConditionCatalog.supportedKeys.filter { !used.contains($0) }
        }

        var body: some View {
            Form {
                ForEach($conditions) { $condition in
                    let displayIndex = (conditions.firstIndex(where: { $0.id == condition.id }) ?? 0) + 1
                    let otherUsedKeys = Set(conditions.filter { $0.id != condition.id }.map(\.key))
                    Section {
                        NavigationLink {
                            VisualRuleConditionTypePickerView(
                                selectedKey: $condition.key,
                                disabledKeys: otherUsedKeys
                            ) { oldKey, newKey in
                                guard oldKey != newKey else { return }
                                if shouldClearValues(from: oldKey, to: newKey) {
                                    condition.values = []
                                }
                            }
                        } label: {
                            HStack {
                                Text("Type")
                                    .foregroundColor(.primary)
                                Spacer()
                                Text(condition.key)
                                    .foregroundColor(.secondary)
                            }
                        }

                        if RouteRuleConditionCatalog.booleanKeys.contains(condition.key) {
                            Toggle(String(localized: "Rule Content"), isOn: $condition.boolValue)
                        } else {
                            NavigationLink {
                                VisualRuleContentView(
                                    condition: $condition,
                                    availableRuleSetTags: availableRuleSetTags
                                )
                            } label: {
                                HStack {
                                    Text("Rule Content")
                                        .foregroundColor(.primary)
                                    Spacer()
                                    Text("\(condition.values.count)")
                                        .foregroundColor(.secondary)
                                        .monospacedDigit()
                                }
                            }
                        }
                    } header: {
                        HStack {
                            Text(String(format: NSLocalizedString("Type %d", comment: ""), displayIndex))
                            Spacer()
                            Button {
                                removeCondition(id: condition.id)
                            } label: {
                                Image(systemName: "minus.square.fill")
                                    .font(.body)
                                    .foregroundColor(.red)
                            }
                            .buttonStyle(.plain)
                            .disabled(conditions.count <= 1)
                            .opacity(conditions.count <= 1 ? 0.35 : 1.0)
                        }
                    }
                }

                Section {
                    Button {
                        addConditionType()
                    } label: {
                        HStack {
                            Text("Add Rule Type")
                                .foregroundColor(unusedSupportedKeys.isEmpty ? .secondary : .accentColor)
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                    }
                    .buttonStyle(.plain)
                    .disabled(unusedSupportedKeys.isEmpty)
                }

                Section("Rule Policy") {
                    NavigationLink {
                        VisualRulePolicyPickerView(
                            selectedStrategy: $strategy,
                            groupTags: groupTags,
                            extraOutboundTags: extraOutboundTags,
                            groupMetadata: groupMetadata,
                            autoDismiss: true
                        )
                    } label: {
                        HStack {
                            Text("Policy")
                                .foregroundColor(.primary)
                            Spacer()
                            let iconText = (groupMetadata[strategy]?.icon ?? "")
                                .trimmingCharacters(in: .whitespacesAndNewlines)
                            HStack(spacing: 6) {
                                if !iconText.isEmpty {
                                    GroupIconPreview(icon: iconText)
                                }
                                Text(strategy)
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Edit Rule")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Store") { save() }
                            .font(.body.weight(.semibold))
                            .disabled(isSaving || !hasValidConditionContent)
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Store") { save() }
                            .disabled(isSaving || !hasValidConditionContent)
                    }
                }
            #endif
            .disabled(isSaving)
            .alertBinding($alert)
        }

        private var isStructuralRule: Bool {
            guard let raw = initialRule?.rawObject else { return false }
            if raw["rules"] != nil || raw["invert"] != nil {
                return true
            }
            if let action = raw["action"] as? String, action != "route", !action.isEmpty {
                return true
            }
            return false
        }

        private var hasValidConditionContent: Bool {
            isStructuralRule || conditions.contains { cond in
                RouteRuleConditionCatalog.booleanKeys.contains(cond.key) || !cond.values.isEmpty
            }
        }

        private func shouldClearValues(from oldKey: String, to newKey: String) -> Bool {
            if oldKey == "rule_set" || newKey == "rule_set" { return true }
            if RouteRuleConditionCatalog.booleanKeys.contains(oldKey) || RouteRuleConditionCatalog.booleanKeys.contains(newKey) { return true }
            if RouteRuleConditionCatalog.integerArrayKeys.contains(oldKey) != RouteRuleConditionCatalog.integerArrayKeys.contains(newKey) { return true }
            if RouteRuleConditionCatalog.scalarStringKeys.contains(oldKey) != RouteRuleConditionCatalog.scalarStringKeys.contains(newKey) { return true }
            return false
        }

        private func removeCondition(id: UUID) {
            guard conditions.count > 1 else { return }
            withAnimation {
                conditions.removeAll { $0.id == id }
            }
        }

        private func addConditionType() {
            let used = Set(conditions.map(\.key))
            let fallbackOrder = ["domain", "domain_suffix", "domain_keyword", "ip_cidr", "port", "rule_set"]
            guard let nextKey = fallbackOrder.first(where: { !used.contains($0) })
                ?? RouteRuleConditionCatalog.supportedKeys.first(where: { !used.contains($0) })
            else {
                return
            }
            withAnimation {
                conditions.append(RouteRuleConditionDraft(key: nextKey, values: []))
            }
        }

        private func save() {
            guard hasValidConditionContent else {
                alert = Alert(
                    title: Text("Invalid Rule"),
                    message: Text("Add at least one value in Rule Content before saving."),
                    dismissButton: .default(Text("OK"))
                )
                return
            }
            // Validate integer array conditions (port / source_port) before saving
            for cond in conditions where RouteRuleConditionCatalog.integerArrayKeys.contains(cond.key) {
                for raw in cond.values {
                    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard let portVal = Int(trimmed), (1 ... 65535).contains(portVal) else {
                        alert = Alert(errorMessage: String(format: NSLocalizedString("Invalid port value \"%@\" in %@.", comment: ""), raw, cond.key))
                        return
                    }
                }
            }
            // Validate scalar integer conditions (e.g. ip_version) before saving
            for cond in conditions where RouteRuleConditionCatalog.integerScalarKeys.contains(cond.key) {
                if let raw = cond.values.first {
                    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard let intVal = Int(trimmed), (cond.key != "ip_version" || intVal == 4 || intVal == 6) else {
                        alert = Alert(errorMessage: String(format: NSLocalizedString("Invalid value \"%@\" in %@.", comment: ""), raw, cond.key))
                        return
                    }
                }
            }
            isSaving = true
            Task {
                do {
                    try await onSave(conditions, strategy)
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

    // MARK: - Rule Condition Type Picker

    @MainActor
    private struct VisualRuleConditionTypePickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedKey: String
        let disabledKeys: Set<String>
        let onTypeChanged: (String, String) -> Void

        var body: some View {
            Form {
                ForEach(RouteRuleConditionCatalog.supportedKeys, id: \.self) { key in
                    let isDisabled = disabledKeys.contains(key) && selectedKey != key
                    Button {
                        let old = selectedKey
                        selectedKey = key
                        onTypeChanged(old, key)
                        dismiss()
                    } label: {
                        HStack {
                            Text(key)
                                .foregroundColor(isDisabled ? .secondary : .primary)
                            Spacer()
                            if selectedKey == key {
                                Image(systemName: "checkmark")
                                    .foregroundColor(.accentColor)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(isDisabled)
                }
            }
            .navigationTitle("Type")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    // MARK: - Rule Content Sub-page (Included / Available Rule Sets OR Generic Values)

    @MainActor
    private struct VisualRuleContentView: View {
        @Binding var condition: RouteRuleConditionDraft
        let availableRuleSetTags: [String]
        @State private var newValueText = ""

        #if os(iOS)
            @State private var editMode = EditMode.inactive
        #endif

        private var remainingRuleSetTags: [String] {
            let selected = Set(condition.values)
            return availableRuleSetTags.filter { !selected.contains($0) }
        }

        private var isSingleValueKey: Bool {
            condition.key == "clash_mode"
        }

        var body: some View {
            List {
                if condition.key == "rule_set" {
                    Section("Included Rule Sets") {
                        if condition.values.isEmpty {
                            Text("No rule sets selected.")
                                .foregroundColor(.secondary)
                        } else {
                            ForEach(condition.values, id: \.self) { tag in
                                HStack(spacing: 12) {
                                    Button {
                                        withAnimation {
                                            condition.values.removeAll { $0 == tag }
                                        }
                                    } label: {
                                        Image(systemName: "minus.circle.fill")
                                            .font(.title3)
                                            .foregroundColor(.red)
                                    }
                                    .buttonStyle(.plain)

                                    Text(tag)
                                        .foregroundColor(.primary)

                                    Spacer()
                                }
                                .padding(.vertical, 2)
                            }
                            .onMove { source, destination in
                                condition.values.move(fromOffsets: source, toOffset: destination)
                            }
                        }
                    }

                    Section("Available Rule Sets") {
                        if remainingRuleSetTags.isEmpty {
                            Text("No more rule sets in current profile.")
                                .foregroundColor(.secondary)
                        } else {
                            ForEach(remainingRuleSetTags, id: \.self) { tag in
                                Button {
                                    withAnimation {
                                        if !condition.values.contains(tag) {
                                            condition.values.append(tag)
                                        }
                                    }
                                } label: {
                                    HStack(spacing: 12) {
                                        Image(systemName: "plus.circle.fill")
                                            .font(.title3)
                                            .foregroundColor(Color(red: 0.25, green: 0.78, blue: 0.42))

                                        Text(tag)
                                            .foregroundColor(.primary)

                                        Spacer()
                                    }
                                    .padding(.vertical, 2)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                } else {
                    Section(isSingleValueKey ? "Value" : "Add Rule Content") {
                        HStack(spacing: 8) {
                            TextField(placeholderForKey(condition.key), text: $newValueText)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                    .keyboardType(RouteRuleConditionCatalog.integerArrayKeys.contains(condition.key) ? .numbersAndPunctuation : .URL)
                                #endif
                                .onSubmit {
                                    appendNewValues()
                                }
                            Button("Add") {
                                appendNewValues()
                            }
                            .disabled(newValueText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                    }

                    Section(String(format: NSLocalizedString("Rule Content (%d)", comment: ""), condition.values.count)) {
                        if condition.values.isEmpty {
                            Text("No values added yet.")
                                .foregroundColor(.secondary)
                        } else {
                            ForEach(condition.values, id: \.self) { val in
                                HStack(spacing: 12) {
                                    Button {
                                        withAnimation {
                                            condition.values.removeAll { $0 == val }
                                        }
                                    } label: {
                                        Image(systemName: "minus.circle.fill")
                                            .font(.title3)
                                            .foregroundColor(.red)
                                    }
                                    .buttonStyle(.plain)

                                    Text(val)
                                        .font(.system(.body, design: .monospaced))
                                        .foregroundColor(.primary)

                                    Spacer()
                                }
                            }
                            .onMove { source, destination in
                                condition.values.move(fromOffsets: source, toOffset: destination)
                            }
                        }
                    }
                }
            }
            #if os(iOS)
                .listStyle(.insetGrouped)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button(editMode == .active ? String(localized: "Done") : String(localized: "Edit")) {
                            var transaction = Transaction()
                            transaction.disablesAnimations = true
                            withTransaction(transaction) {
                                editMode = editMode == .active ? .inactive : .active
                            }
                        }
                        .disabled(condition.values.isEmpty || isSingleValueKey)
                    }
                }
                .environment(\.editMode, $editMode)
            #endif
            .navigationTitle("Rule Content")
            .onDisappear {
                if condition.key != "rule_set" {
                    appendNewValues()
                }
            }
        }

        private func appendNewValues() {
            let trimmed = newValueText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return }
            if isSingleValueKey {
                condition.values = [trimmed]
                newValueText = ""
                return
            }
            let parts: [String]
            if condition.key == "domain_regex" {
                parts = trimmed
                    .components(separatedBy: .newlines)
                    .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
            } else {
                parts = trimmed
                    .split(whereSeparator: { $0 == "," || $0 == "\n" })
                    .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
            }
            for item in parts where !condition.values.contains(item) {
                condition.values.append(item)
            }
            newValueText = ""
        }

        private func placeholderForKey(_ key: String) -> String {
            switch key {
            case "port", "source_port":
                return "443, 8443"
            case "ip_cidr", "source_ip_cidr":
                return "192.168.0.0/16"
            case "domain", "domain_suffix":
                return "example.com"
            default:
                return key
            }
        }
    }

    // MARK: - Rule Policy Picker (Built-in + Proxy Policy Groups)

    @MainActor
    private struct VisualRulePolicyPickerView: View {
        @Environment(\.dismiss) private var dismiss
        @Binding var selectedStrategy: String
        let groupTags: [String]
        let extraOutboundTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]
        var autoDismiss: Bool = true
        var isDisabled: Bool = false

        private let builtinChoices = ["DIRECT", "REJECT"]

        var body: some View {
            Form {
                Section("Built-in") {
                    ForEach(builtinChoices, id: \.self) { name in
                        policyRow(name: name, icon: nil)
                    }
                }

                if !groupTags.isEmpty {
                    Section("Proxy Policy Groups") {
                        ForEach(groupTags, id: \.self) { tag in
                            let iconText = (groupMetadata[tag]?.icon ?? "")
                                .trimmingCharacters(in: .whitespacesAndNewlines)
                            policyRow(name: tag, icon: iconText.isEmpty ? nil : iconText)
                        }
                    }
                }

                if !extraOutboundTags.isEmpty {
                    Section("Outbounds") {
                        ForEach(extraOutboundTags, id: \.self) { tag in
                            policyRow(name: tag, icon: nil)
                        }
                    }
                }

                if !selectedStrategy.isEmpty &&
                    !builtinChoices.contains(selectedStrategy) &&
                    !groupTags.contains(selectedStrategy) &&
                    !extraOutboundTags.contains(selectedStrategy)
                {
                    Section("Current") {
                        policyRow(name: selectedStrategy, icon: nil)
                    }
                }
            }
            .disabled(isDisabled)
            .navigationTitle("Policy")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }

        @ViewBuilder
        private func policyRow(name: String, icon: String?) -> some View {
            Button {
                selectedStrategy = name
                if autoDismiss {
                    dismiss()
                }
            } label: {
                HStack(spacing: 10) {
                    if let icon {
                        GroupIconPreview(icon: icon)
                    }
                    Text(name)
                        .foregroundColor(.primary)
                    Spacer()
                    if selectedStrategy == name {
                        Image(systemName: "checkmark")
                            .foregroundColor(.accentColor)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    @MainActor
    private struct VisualFinalPolicyPickerSheet: View {
        @Environment(\.dismiss) private var dismiss
        @State private var selectedStrategy: String
        let groupTags: [String]
        let extraOutboundTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]
        let onSelect: (String) async throws -> Void
        @State private var isSaving = false
        @State private var alert: Alert?

        init(
            selectedStrategy: String,
            groupTags: [String],
            extraOutboundTags: [String],
            groupMetadata: [String: GroupEditorMetadata],
            onSelect: @escaping (String) async throws -> Void
        ) {
            _selectedStrategy = State(initialValue: selectedStrategy)
            self.groupTags = groupTags
            self.extraOutboundTags = extraOutboundTags
            self.groupMetadata = groupMetadata
            self.onSelect = onSelect
        }

        var body: some View {
            VisualRulePolicyPickerView(
                selectedStrategy: Binding(
                    get: { selectedStrategy },
                    set: { newValue in
                        guard !isSaving else { return }
                        selectedStrategy = newValue
                        isSaving = true
                        Task {
                            do {
                                try await onSelect(newValue)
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
                ),
                groupTags: groupTags,
                extraOutboundTags: extraOutboundTags,
                groupMetadata: groupMetadata,
                autoDismiss: false,
                isDisabled: isSaving
            )
            .toolbar {
                #if os(iOS)
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                            .disabled(isSaving)
                    }
                #else
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                            .disabled(isSaving)
                    }
                #endif
            }
            .alertBinding($alert)
        }
    }
#endif
