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
        @State private var groupMetadata: [String: GroupEditorMetadata] = [:]
        @State private var availableRuleSetTags: [String] = []
        @State private var isLoading = true

        @State private var isCreating = false
        @State private var editingRule: VisualRouteRuleItem?
        @State private var isEditingFinal = false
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
                } else {
                    Section {
                        ForEach(rules) { rule in
                            #if os(iOS)
                                if editMode.isEditing {
                                    ruleRow(rule)
                                } else {
                                    Button {
                                        editingRule = rule
                                    } label: {
                                        ruleRow(rule)
                                    }
                                    .buttonStyle(.plain)
                                }
                            #else
                                Button {
                                    editingRule = rule
                                } label: {
                                    ruleRow(rule)
                                }
                                .buttonStyle(.plain)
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
                        if !rules.isEmpty || editMode == .active {
                            EditButton()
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
                    ToolbarItem(placement: .primaryAction) {
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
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
                        groupMetadata: groupMetadata
                    ) { updatedObject in
                        var list = store.routeRules
                        list.append(updatedObject)
                        store.routeRules = list
                        try await store.save(validateKernel: false)
                        environments.profileUpdate.send()
                        reload()
                    }
                    .environmentObject(store)
                }
            }
            .sheet(item: $editingRule) { rule in
                NavigationStackCompat {
                    VisualRouteRuleEditorSheet(
                        initialRule: rule,
                        initialStrategy: store.displayPolicyName(forOutboundTag: rule.outbound),
                        availableRuleSetTags: availableRuleSetTags,
                        groupTags: groupTags,
                        groupMetadata: groupMetadata
                    ) { updatedObject in
                        var list = store.routeRules
                        guard rule.index < list.count else { return }
                        list[rule.index] = updatedObject
                        store.routeRules = list
                        try await store.save(validateKernel: false)
                        environments.profileUpdate.send()
                        reload()
                    }
                    .environmentObject(store)
                }
            }
            .sheet(isPresented: $isEditingFinal) {
                NavigationStackCompat {
                    VisualFinalPolicyPickerSheet(
                        selectedStrategy: store.displayPolicyName(forOutboundTag: routeFinal.isEmpty ? defaultStrategyChoice : routeFinal),
                        groupTags: groupTags,
                        groupMetadata: groupMetadata
                    ) { choice in
                        let resolvedTag = store.resolveOutboundTag(forPolicyChoice: choice)
                        store.routeFinal = resolvedTag
                        try await store.save(validateKernel: false)
                        environments.profileUpdate.send()
                        reload()
                    }
                }
            }
            .alertBinding($alert)
            .onAppear { reload() }
            .onReceive(environments.profileUpdate) { _ in
                reload()
            }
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

        private func reload() {
            Task {
                do {
                    try await store.load()
                    let raw = try store.formattedJSON()
                    let loadedRules = ConfigJSONHelper.routeRules(from: raw)
                    let loadedFinal = ConfigJSONHelper.routeFinal(from: raw)
                    let loadedGroups = ConfigJSONHelper.groups(from: raw, profileID: profileID).map(\.tag)
                    let loadedMeta = SurgeStyleStore.shared.groupMetadata(for: profileID)
                    let loadedRuleSets = ConfigJSONHelper.ruleSets(from: raw).map(\.tag)
                    await MainActor.run {
                        rules = loadedRules
                        routeFinal = loadedFinal
                        groupTags = loadedGroups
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

        private func moveRules(from source: IndexSet, to destination: Int) {
            var list = store.routeRules
            list.move(fromOffsets: source, toOffset: destination)
            store.routeRules = list
            if let raw = try? store.formattedJSON() {
                rules = ConfigJSONHelper.routeRules(from: raw)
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

        private func deleteRules(at offsets: IndexSet) {
            var list = store.routeRules
            list.remove(atOffsets: offsets)
            store.routeRules = list
            if let raw = try? store.formattedJSON() {
                rules = ConfigJSONHelper.routeRules(from: raw)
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

    // MARK: - Rule Editor Modal (Edit Rule / New Rule)

    @MainActor
    private struct VisualRouteRuleEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        @EnvironmentObject private var store: ConfigEditorStore

        let initialRule: VisualRouteRuleItem?
        let availableRuleSetTags: [String]
        let groupTags: [String]
        let groupMetadata: [String: GroupEditorMetadata]
        let onSave: ([String: Any]) async throws -> Void

        @State private var conditions: [RouteRuleConditionDraft]
        @State private var strategy: String
        @State private var isSaving = false
        @State private var alert: Alert?

        init(
            initialRule: VisualRouteRuleItem?,
            initialStrategy: String,
            availableRuleSetTags: [String],
            groupTags: [String],
            groupMetadata: [String: GroupEditorMetadata],
            onSave: @escaping ([String: Any]) async throws -> Void
        ) {
            self.initialRule = initialRule
            self.availableRuleSetTags = availableRuleSetTags
            self.groupTags = groupTags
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

        var body: some View {
            Form {
                ForEach(Array(conditions.enumerated()), id: \.element.id) { index, _ in
                    Section {
                        NavigationLink {
                            VisualRuleConditionTypePickerView(
                                selectedKey: $conditions[index].key
                            ) { oldKey, newKey in
                                guard oldKey != newKey else { return }
                                if (oldKey == "rule_set" && newKey != "rule_set") || (oldKey != "rule_set" && newKey == "rule_set") {
                                    conditions[index].values = []
                                }
                            }
                        } label: {
                            HStack {
                                Text("Type")
                                    .foregroundColor(.primary)
                                Spacer()
                                Text(conditions[index].key)
                                    .foregroundColor(.secondary)
                            }
                        }

                        if RouteRuleConditionCatalog.booleanKeys.contains(conditions[index].key) {
                            Toggle(String(localized: "Rule Content"), isOn: $conditions[index].boolValue)
                        } else {
                            NavigationLink {
                                VisualRuleContentView(
                                    condition: $conditions[index],
                                    availableRuleSetTags: availableRuleSetTags
                                )
                            } label: {
                                HStack {
                                    Text("Rule Content")
                                        .foregroundColor(.primary)
                                    Spacer()
                                    Text("\(conditions[index].values.count)")
                                        .foregroundColor(.secondary)
                                        .monospacedDigit()
                                }
                            }
                        }
                    } header: {
                        HStack {
                            Text(String(format: NSLocalizedString("Type %d", comment: ""), index + 1))
                            Spacer()
                            Button {
                                removeCondition(at: index)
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
                                .foregroundColor(.accentColor)
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                    }
                    .buttonStyle(.plain)
                }

                Section("Rule Policy") {
                    NavigationLink {
                        VisualRulePolicyPickerView(
                            selectedStrategy: $strategy,
                            groupTags: groupTags,
                            groupMetadata: groupMetadata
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

        private var hasValidConditionContent: Bool {
            conditions.contains { cond in
                RouteRuleConditionCatalog.booleanKeys.contains(cond.key) || !cond.values.isEmpty
            }
        }

        private func removeCondition(at index: Int) {
            guard conditions.count > 1, index < conditions.count else { return }
            withAnimation {
                conditions.remove(at: index)
            }
        }

        private func addConditionType() {
            let used = Set(conditions.map(\.key))
            let fallbackOrder = ["domain", "domain_suffix", "domain_keyword", "ip_cidr", "port", "rule_set"]
            let nextKey = fallbackOrder.first { !used.contains($0) }
                ?? RouteRuleConditionCatalog.supportedKeys.first { !used.contains($0) }
                ?? "domain"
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
            isSaving = true
            let resolvedOutbound = store.resolveOutboundTag(forPolicyChoice: strategy)
            let updatedObject = ConfigJSONHelper.buildRuleObject(
                base: initialRule?.rawObject ?? [:],
                conditions: conditions,
                outboundTag: resolvedOutbound
            )
            Task {
                do {
                    try await onSave(updatedObject)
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
        let onTypeChanged: (String, String) -> Void

        var body: some View {
            Form {
                ForEach(RouteRuleConditionCatalog.supportedKeys, id: \.self) { key in
                    Button {
                        let old = selectedKey
                        selectedKey = key
                        onTypeChanged(old, key)
                        dismiss()
                    } label: {
                        HStack {
                            Text(key)
                                .foregroundColor(.primary)
                            Spacer()
                            if selectedKey == key {
                                Image(systemName: "checkmark")
                                    .foregroundColor(.accentColor)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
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

        private var remainingRuleSetTags: [String] {
            let selected = Set(condition.values)
            return availableRuleSetTags.filter { !selected.contains($0) }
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

                                    Image(systemName: "line.3.horizontal")
                                        .foregroundColor(.secondary)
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

                                        Image(systemName: "line.3.horizontal")
                                            .foregroundColor(.secondary)
                                    }
                                    .padding(.vertical, 2)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                } else {
                    Section("Add Rule Content") {
                        HStack(spacing: 8) {
                            TextField(placeholderForKey(condition.key), text: $newValueText)
                                .autocorrectionDisabledCompat(true)
                                #if os(iOS)
                                    .textInputAutocapitalization(.never)
                                    .keyboardType(RouteRuleConditionCatalog.integerArrayKeys.contains(condition.key) ? .numbersAndPunctuation : .URL)
                                #endif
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

                                    Image(systemName: "line.3.horizontal")
                                        .foregroundColor(.secondary)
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
            #endif
            .navigationTitle("Rule Content")
        }

        private func appendNewValues() {
            let parts = newValueText
                .split(whereSeparator: { $0 == "," || $0 == "\n" })
                .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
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
        let groupMetadata: [String: GroupEditorMetadata]

        private let builtinChoices = ["DIRECT", "REJECT"]

        var body: some View {
            Form {
                Section("Built-in") {
                    ForEach(builtinChoices, id: \.self) { name in
                        policyRow(name: name, icon: nil)
                    }
                }

                Section("Proxy Policy Groups") {
                    ForEach(groupTags, id: \.self) { tag in
                        let iconText = (groupMetadata[tag]?.icon ?? "")
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                        policyRow(name: tag, icon: iconText.isEmpty ? nil : iconText)
                    }
                }
            }
            .navigationTitle("Policy")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }

        @ViewBuilder
        private func policyRow(name: String, icon: String?) -> some View {
            Button {
                selectedStrategy = name
                dismiss()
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
        let groupMetadata: [String: GroupEditorMetadata]
        let onSelect: (String) async throws -> Void
        @State private var alert: Alert?

        init(
            selectedStrategy: String,
            groupTags: [String],
            groupMetadata: [String: GroupEditorMetadata],
            onSelect: @escaping (String) async throws -> Void
        ) {
            _selectedStrategy = State(initialValue: selectedStrategy)
            self.groupTags = groupTags
            self.groupMetadata = groupMetadata
            self.onSelect = onSelect
        }

        var body: some View {
            VisualRulePolicyPickerView(
                selectedStrategy: Binding(
                    get: { selectedStrategy },
                    set: { newValue in
                        selectedStrategy = newValue
                        Task {
                            do {
                                try await onSelect(newValue)
                                await MainActor.run { dismiss() }
                            } catch {
                                await MainActor.run { alert = Alert(error) }
                            }
                        }
                    }
                ),
                groupTags: groupTags,
                groupMetadata: groupMetadata
            )
            .toolbar {
                #if os(iOS)
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Close") { dismiss() }
                    }
                #else
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                #endif
            }
            .alertBinding($alert)
        }
    }
#endif
