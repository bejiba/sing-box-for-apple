#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI

    // MARK: - Main Visual Config Editor (Screenshot 3)

    @MainActor
    public struct VisualConfigEditorView: View {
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
                            editorRow(icon: "square.grid.2x2.fill", title: String(localized: "Groups"), count: summary.groupsCount)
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
                    guard let profile = try await ProfileManager.get(profileID) else {
                        await MainActor.run { isLoading = false }
                        return
                    }
                    let raw = try profile.read()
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

    // MARK: - Proxies

    @MainActor
    public struct VisualProxyListView: View {
        private let profileID: Int64
        @State private var rawJSON = ""
        @State private var proxies: [VisualOutboundItem] = []
        @State private var isCreating = false
        @State private var editingProxy: VisualOutboundItem?
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                if proxies.isEmpty {
                    Text("No proxies found in this profile.")
                        .foregroundColor(.secondary)
                } else {
                    ForEach(proxies) { proxy in
                        Button {
                            editingProxy = proxy
                        } label: {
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
                                Image(systemName: "chevron.right")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                    .onDelete(perform: deleteProxies)
                }
            }
            .navigationTitle("Proxies")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button {
                            isCreating = true
                        } label: {
                            Image(systemName: "plus")
                        }
                    }
                }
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
                    VisualRawJSONEditorSheet(
                        title: String(localized: "New Proxy"),
                        initialJSON: "{\n  \"type\": \"shadowsocks\",\n  \"tag\": \"new-proxy\",\n  \"server\": \"example.com\",\n  \"server_port\": 443,\n  \"method\": \"2022-blake3-aes-128-gcm\",\n  \"password\": \"\"\n}"
                    ) { jsonText in
                        try await saveProxyJSON(jsonText, originalTag: nil)
                    }
                }
            }
            .sheet(item: $editingProxy) { proxy in
                let serialized = (try? ConfigJSONHelper.serializeRoot(proxy.rawObject)) ?? "{}"
                NavigationStackCompat {
                    VisualRawJSONEditorSheet(
                        title: proxy.tag,
                        initialJSON: serialized
                    ) { jsonText in
                        try await saveProxyJSON(jsonText, originalTag: proxy.tag)
                    }
                }
            }
            .alertBinding($alert)
            .onAppear { reload() }
        }

        private func reload() {
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    let raw = try profile.read()
                    let list = ConfigJSONHelper.proxies(from: raw)
                    await MainActor.run {
                        rawJSON = raw
                        proxies = list
                    }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }

        private func saveProxyJSON(_ jsonText: String, originalTag: String?) async throws {
            guard let profile = try await ProfileManager.get(profileID) else { return }
            let updated = try ConfigJSONHelper.upsertOutboundJSON(jsonText, originalTag: originalTag, in: rawJSON)
            try profile.write(updated)
            reload()
        }

        private func deleteProxies(at offsets: IndexSet) {
            let targets = offsets.map { proxies[$0].tag }
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    var updated = rawJSON
                    for tag in targets {
                        updated = try ConfigJSONHelper.deleteOutbound(tag: tag, in: updated)
                    }
                    try profile.write(updated)
                    reload()
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    // MARK: - Policy Groups (selector / urltest / Subnet)

    @MainActor
    public struct VisualPolicyGroupListView: View {
        private let profileID: Int64
        @State private var rawJSON = ""
        @State private var groups: [VisualGroupItem] = []
        @State private var availableOutbounds: [String] = []
        @State private var isCreating = false
        @State private var editingGroup: VisualGroupItem?
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                Section {
                    NavigationLink {
                        SubnetGroupListView(profileID: profileID)
                    } label: {
                        HStack {
                            Image(systemName: "wifi.router.fill")
                                .foregroundColor(.accentColor)
                            Text("Subnet Policy Groups")
                            Spacer()
                            Text("\(SubnetPolicyStore.shared.groups(for: profileID).count)")
                                .foregroundColor(.secondary)
                        }
                    }
                }

                Section("Groups") {
                    if groups.isEmpty {
                        Text("No policy groups found.")
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(groups) { group in
                            if group.isSubnetGroup {
                                NavigationLink {
                                    SubnetGroupListView(profileID: profileID)
                                } label: {
                                    groupRow(group)
                                }
                            } else {
                                Button {
                                    editingGroup = group
                                } label: {
                                    groupRow(group)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .onDelete(perform: deleteGroups)
                    }
                }
            }
            .navigationTitle("Groups")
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
                    VisualGroupEditorSheet(
                        initial: nil,
                        availableOutbounds: availableOutbounds
                    ) { item in
                        try await saveGroup(item, originalTag: nil)
                    }
                }
            }
            .sheet(item: $editingGroup) { group in
                NavigationStackCompat {
                    VisualGroupEditorSheet(
                        initial: group,
                        availableOutbounds: availableOutbounds
                    ) { item in
                        try await saveGroup(item, originalTag: group.tag)
                    }
                }
            }
            .alertBinding($alert)
            .onAppear { reload() }
        }

        private func groupRow(_ group: VisualGroupItem) -> some View {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(group.tag)
                            .font(.headline)
                            .foregroundColor(.primary)
                        if group.isSubnetGroup {
                            Text("Subnet")
                                .font(.caption2.weight(.semibold))
                                .foregroundColor(.accentColor)
                                .padding(.horizontal, 5)
                                .padding(.vertical, 1)
                                .background(Color.accentColor.opacity(0.14))
                                .cornerRadius(4)
                        }
                    }
                    Text("\(group.type) · \(group.outbounds.count) outbound(s)")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                Spacer()
            }
        }

        private func reload() {
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    let raw = try profile.read()
                    let g = ConfigJSONHelper.groups(from: raw, profileID: profileID)
                    let outbounds = ConfigJSONHelper.allOutboundTags(from: raw, profileID: profileID)
                    await MainActor.run {
                        rawJSON = raw
                        groups = g
                        availableOutbounds = outbounds
                    }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }

        private func saveGroup(_ group: VisualGroupItem, originalTag: String?) async throws {
            guard let profile = try await ProfileManager.get(profileID) else { return }
            let updated = try ConfigJSONHelper.upsertPolicyGroup(group, originalTag: originalTag, in: rawJSON)
            try profile.write(updated)
            reload()
        }

        private func deleteGroups(at offsets: IndexSet) {
            let targets = offsets.map { groups[$0] }.filter { !$0.isSubnetGroup }.map(\.tag)
            guard !targets.isEmpty else { return }
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    var updated = rawJSON
                    for tag in targets {
                        updated = try ConfigJSONHelper.deleteOutbound(tag: tag, in: updated)
                    }
                    try profile.write(updated)
                    reload()
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    @MainActor
    private struct VisualGroupEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        let initial: VisualGroupItem?
        let availableOutbounds: [String]
        let onSave: (VisualGroupItem) async throws -> Void

        @State private var tag = ""
        @State private var type = "selector"
        @State private var selectedOutbounds: [String] = []
        @State private var defaultOutbound = ""
        @State private var url = "https://www.gstatic.com/generate_204"
        @State private var interval = "3m"
        @State private var alert: Alert?

        var body: some View {
            Form {
                Section("General") {
                    TextField("Group Tag", text: $tag)
                        .autocorrectionDisabledCompat(true)
                        #if os(iOS)
                            .textInputAutocapitalization(.never)
                        #endif
                    Picker("Type", selection: $type) {
                        Text("selector").tag("selector")
                        Text("urltest").tag("urltest")
                    }
                    .pickerStyle(.segmented)
                }

                if type == "selector" {
                    Section("Default") {
                        Picker("Default Outbound", selection: $defaultOutbound) {
                            Text("-").tag("")
                            ForEach(selectedOutbounds, id: \.self) { name in
                                Text(name).tag(name)
                            }
                        }
                    }
                } else {
                    Section("URL Test") {
                        TextField("Test URL", text: $url)
                            .autocorrectionDisabledCompat(true)
                            #if os(iOS)
                                .textInputAutocapitalization(.never)
                            #endif
                        TextField("Interval (e.g. 3m)", text: $interval)
                            .autocorrectionDisabledCompat(true)
                    }
                }

                Section("Outbounds") {
                    ForEach(availableOutbounds.filter { $0 != tag }, id: \.self) { name in
                        Button {
                            if let idx = selectedOutbounds.firstIndex(of: name) {
                                selectedOutbounds.remove(at: idx)
                                if defaultOutbound == name {
                                    defaultOutbound = selectedOutbounds.first ?? ""
                                }
                            } else {
                                selectedOutbounds.append(name)
                                if defaultOutbound.isEmpty {
                                    defaultOutbound = name
                                }
                            }
                        } label: {
                            HStack {
                                Text(name)
                                    .foregroundColor(.primary)
                                Spacer()
                                if selectedOutbounds.contains(name) {
                                    Image(systemName: "checkmark")
                                        .foregroundColor(.accentColor)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .navigationTitle(initial == nil ? String(localized: "New Group") : initial!.tag)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Save") { save() }
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { save() }
                    }
                }
            #endif
            .alertBinding($alert)
            .onAppear {
                if let initial {
                    tag = initial.tag
                    type = initial.type
                    selectedOutbounds = initial.outbounds
                    defaultOutbound = initial.defaultOutbound
                    url = initial.url.isEmpty ? "https://www.gstatic.com/generate_204" : initial.url
                    interval = initial.interval.isEmpty ? "3m" : initial.interval
                }
            }
        }

        private func save() {
            let trimmedTag = tag.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedTag.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Group tag cannot be empty."))
                return
            }
            guard !selectedOutbounds.isEmpty else {
                alert = Alert(errorMessage: String(localized: "Select at least one outbound."))
                return
            }
            let item = VisualGroupItem(
                tag: trimmedTag,
                type: type,
                outbounds: selectedOutbounds,
                defaultOutbound: defaultOutbound,
                url: url,
                interval: interval,
                isSubnetGroup: false
            )
            Task {
                do {
                    try await onSave(item)
                    await MainActor.run { dismiss() }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    // MARK: - Route Rules

    @MainActor
    public struct VisualRouteRuleListView: View {
        private let profileID: Int64
        @State private var rawJSON = ""
        @State private var rules: [VisualRouteRuleItem] = []
        @State private var isCreating = false
        @State private var editingRule: VisualRouteRuleItem?
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                if rules.isEmpty {
                    Text("No route rules found in this profile.")
                        .foregroundColor(.secondary)
                } else {
                    ForEach(rules) { rule in
                        Button {
                            editingRule = rule
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(rule.summaryTitle)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundColor(.primary)
                                        .lineLimit(1)
                                    HStack(spacing: 6) {
                                        Text(rule.outbound)
                                            .font(.caption.weight(.semibold))
                                            .foregroundColor(.accentColor)
                                        if !rule.summarySubtitle.isEmpty {
                                            Text(rule.summarySubtitle)
                                                .font(.caption)
                                                .foregroundColor(.secondary)
                                        }
                                    }
                                }
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                    .onDelete(perform: deleteRules)
                    .onMove(perform: moveRules)
                }
            }
            .navigationTitle("Rules")
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItemGroup(placement: .navigationBarTrailing) {
                        EditButton()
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
                    VisualRawJSONEditorSheet(
                        title: String(localized: "New Rule"),
                        initialJSON: "{\n  \"domain_suffix\": [\n    \"example.com\"\n  ],\n  \"outbound\": \"direct\"\n}"
                    ) { jsonText in
                        var list = rules.map(\.rawJSON)
                        list.append(jsonText)
                        try await persistRules(list)
                    }
                }
            }
            .sheet(item: $editingRule) { rule in
                NavigationStackCompat {
                    VisualRawJSONEditorSheet(
                        title: String(localized: "Edit Rule"),
                        initialJSON: rule.rawJSON
                    ) { jsonText in
                        var list = rules.map(\.rawJSON)
                        guard rule.index < list.count else { return }
                        list[rule.index] = jsonText
                        try await persistRules(list)
                    }
                }
            }
            .alertBinding($alert)
            .onAppear { reload() }
        }

        private func reload() {
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    let raw = try profile.read()
                    let list = ConfigJSONHelper.routeRules(from: raw)
                    await MainActor.run {
                        rawJSON = raw
                        rules = list
                    }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }

        private func persistRules(_ list: [String]) async throws {
            guard let profile = try await ProfileManager.get(profileID) else { return }
            let updated = try ConfigJSONHelper.saveRouteRulesJSON(list, in: rawJSON)
            try profile.write(updated)
            reload()
        }

        private func deleteRules(at offsets: IndexSet) {
            var list = rules.map(\.rawJSON)
            list.remove(atOffsets: offsets)
            Task {
                do {
                    try await persistRules(list)
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }

        private func moveRules(from source: IndexSet, to destination: Int) {
            var list = rules.map(\.rawJSON)
            list.move(fromOffsets: source, toOffset: destination)
            Task {
                do {
                    try await persistRules(list)
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    // MARK: - Rule Sets

    @MainActor
    public struct VisualRuleSetListView: View {
        private let profileID: Int64
        @State private var rawJSON = ""
        @State private var ruleSets: [VisualRuleSetItem] = []
        @State private var isCreating = false
        @State private var editingItem: VisualRuleSetItem?
        @State private var alert: Alert?

        public init(profileID: Int64) {
            self.profileID = profileID
        }

        public var body: some View {
            Form {
                if ruleSets.isEmpty {
                    Text("No rule sets found in this profile.")
                        .foregroundColor(.secondary)
                } else {
                    ForEach(ruleSets) { item in
                        Button {
                            editingItem = item
                        } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(item.tag)
                                    .font(.headline)
                                    .foregroundColor(.primary)
                                Text("\(item.type) · \(item.format)")
                                    .font(.caption)
                                    .foregroundColor(.accentColor)
                                if !item.pathOrURL.isEmpty {
                                    Text(item.pathOrURL)
                                        .font(.caption2)
                                        .foregroundColor(.secondary)
                                        .lineLimit(1)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                    .onDelete(perform: deleteRuleSets)
                }
            }
            .navigationTitle("Rule Sets")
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
                    VisualRuleSetEditorSheet(initial: nil) { item in
                        try await saveItem(item, originalTag: nil)
                    }
                }
            }
            .sheet(item: $editingItem) { item in
                NavigationStackCompat {
                    VisualRuleSetEditorSheet(initial: item) { updated in
                        try await saveItem(updated, originalTag: item.tag)
                    }
                }
            }
            .alertBinding($alert)
            .onAppear { reload() }
        }

        private func reload() {
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    let raw = try profile.read()
                    let list = ConfigJSONHelper.ruleSets(from: raw)
                    await MainActor.run {
                        rawJSON = raw
                        ruleSets = list
                    }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }

        private func saveItem(_ item: VisualRuleSetItem, originalTag: String?) async throws {
            guard let profile = try await ProfileManager.get(profileID) else { return }
            let updated = try ConfigJSONHelper.upsertRuleSet(item, originalTag: originalTag, in: rawJSON)
            try profile.write(updated)
            reload()
        }

        private func deleteRuleSets(at offsets: IndexSet) {
            let tags = offsets.map { ruleSets[$0].tag }
            Task {
                do {
                    guard let profile = try await ProfileManager.get(profileID) else { return }
                    var updated = rawJSON
                    for tag in tags {
                        updated = try ConfigJSONHelper.deleteRuleSet(tag: tag, in: updated)
                    }
                    try profile.write(updated)
                    reload()
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    @MainActor
    private struct VisualRuleSetEditorSheet: View {
        @Environment(\.dismiss) private var dismiss
        let initial: VisualRuleSetItem?
        let onSave: (VisualRuleSetItem) async throws -> Void

        @State private var tag = ""
        @State private var type = "remote"
        @State private var format = "binary"
        @State private var pathOrURL = ""
        @State private var downloadDetour = ""
        @State private var updateInterval = "1d"
        @State private var alert: Alert?

        var body: some View {
            Form {
                TextField("Tag", text: $tag)
                    .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                Picker("Type", selection: $type) {
                    Text("remote").tag("remote")
                    Text("local").tag("local")
                }
                .pickerStyle(.segmented)
                Picker("Format", selection: $format) {
                    Text("binary").tag("binary")
                    Text("source").tag("source")
                }
                .pickerStyle(.segmented)
                TextField(type == "local" ? String(localized: "File Path") : String(localized: "URL"), text: $pathOrURL)
                    .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                if type == "remote" {
                    TextField("Download Detour (Optional)", text: $downloadDetour)
                        .autocorrectionDisabledCompat(true)
                    TextField("Update Interval (e.g. 1d)", text: $updateInterval)
                        .autocorrectionDisabledCompat(true)
                }
            }
            .navigationTitle(initial == nil ? String(localized: "New Rule Set") : initial!.tag)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Save") { save() }
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { save() }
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
            let item = VisualRuleSetItem(
                tag: trimmedTag,
                type: type,
                format: format,
                pathOrURL: pathOrURL.trimmingCharacters(in: .whitespacesAndNewlines),
                downloadDetour: downloadDetour.trimmingCharacters(in: .whitespacesAndNewlines),
                updateInterval: updateInterval.trimmingCharacters(in: .whitespacesAndNewlines)
            )
            Task {
                do {
                    try await onSave(item)
                    await MainActor.run { dismiss() }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }

    // MARK: - Shared Raw JSON Item Sheet

    @MainActor
    private struct VisualRawJSONEditorSheet: View {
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
                TextEditor(text: $text)
                    .font(Font.system(.caption, design: .monospaced))
                    .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .keyboardType(.asciiCapable)
                        .textInputAutocapitalization(.none)
                    #endif
                    .padding(8)
            }
            .navigationTitle(title)
            #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Save") { save() }
                    }
                }
            #else
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Save") { save() }
                    }
                }
            #endif
            .alertBinding($alert)
        }

        private func save() {
            guard ConfigJSONHelper.parseRoot(text) != nil else {
                alert = Alert(errorMessage: String(localized: "Invalid JSON object."))
                return
            }
            Task {
                do {
                    try await onSave(text)
                    await MainActor.run { dismiss() }
                } catch {
                    await MainActor.run { alert = Alert(error) }
                }
            }
        }
    }
#endif
