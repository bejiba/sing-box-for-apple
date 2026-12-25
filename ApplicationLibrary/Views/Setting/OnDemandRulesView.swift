import Foundation
import Library
import NetworkExtension
import SwiftUI

@MainActor
public struct OnDemandRulesView: View {
    @EnvironmentObject private var environments: ExtensionEnvironments

    @State private var isLoading = true
    @State private var alwaysOn = false
    @State private var onDemandEnabled = false
    @State private var disconnectOnSleep = false
    @State private var showDisconnectMessage = false
    @State private var rules: [OnDemandRuleItem] = []

    @State private var isAddingRule = false
    @State private var editingRule: OnDemandRuleItem?
    @State private var alert: Alert?

    public init() {}

    public var body: some View {
        viewBuilder {
            if isLoading {
                ProgressView()
                    .onAppear {
                        Task {
                            await loadSettings()
                        }
                    }
            } else {
                FormView {
                    Section {
                        Toggle("Always Enabled", isOn: alwaysOnBinding)
                    } header: {
                        Text("Always Enabled")
                    } footer: {
                        Text("If enabled, VPN connection will always stay on. Default is No.")
                    }

                    Section {
                        Toggle("Connect On Demand", isOn: onDemandBinding)
                            .disabled(alwaysOn)
                    } header: {
                        Text("Connect On Demand")
                    } footer: {
                        Text("Enable Connect On Demand to toggle VPN automatically.")
                    }

                    Section {
                        Toggle("Disconnect on Sleep", isOn: disconnectOnSleepBinding)
                        Toggle("Show Disconnect Message", isOn: showDisconnectMessageBinding)
                    } header: {
                        Text("Other")
                    } footer: {
                        Text("If enabled, VPN connection will disconnect when device enters sleep. Default is No")
                    }

                    Section {
                        if rules.isEmpty {
                            Text("No on-demand rules configured.")
                                .foregroundColor(.secondary)
                        } else {
                            ForEach(rules) { rule in
                                Button {
                                    editingRule = rule
                                } label: {
                                    HStack {
                                        Text(rule.action.displayName)
                                            .foregroundColor(.primary)
                                        Spacer()
                                        Text(rule.summaryText)
                                            .foregroundColor(.secondary)
                                            .lineLimit(1)
                                        Image(systemName: "chevron.right")
                                            .font(.caption.weight(.semibold))
                                            .foregroundColor(.secondary)
                                    }
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                            .onDelete(perform: deleteRules)
                            .onMove(perform: moveRules)
                        }
                    } header: {
                        HStack {
                            Text("On-Demand Rules")
                            Spacer()
                            Button {
                                isAddingRule = true
                            } label: {
                                Image(systemName: "plus")
                                    .font(.title3.weight(.regular))
                                    .foregroundColor(.primary)
                            }
                            .buttonStyle(.plain)
                        }
                    }

                    Section {
                        FormButton(role: .destructive) {
                            Task {
                                await SharedPreferences.resetOnDemandRules()
                                await applyToManager()
                                await loadSettings()
                            }
                        } label: {
                            Label("Reset", systemImage: "eraser.fill")
                        }
                        .foregroundColor(.red)
                    }
                }
            }
        }
        .navigationTitle("Connect On Demand")
        #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        isAddingRule = true
                    } label: {
                        Image(systemName: "plus")
                    }
                }
            }
        #elseif os(macOS)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        isAddingRule = true
                    } label: {
                        Image(systemName: "plus")
                    }
                }
            }
        #endif
        .sheet(isPresented: $isAddingRule) {
            NavigationStackCompat {
                OnDemandRuleEditorSheet(initial: nil) { newRule in
                    rules.append(newRule)
                    Task {
                        await persistRulesAndApply()
                    }
                }
            }
        }
        .sheet(item: $editingRule) { rule in
            NavigationStackCompat {
                OnDemandRuleEditorSheet(initial: rule) { updated in
                    if let idx = rules.firstIndex(where: { $0.id == updated.id }) {
                        rules[idx] = updated
                        Task {
                            await persistRulesAndApply()
                        }
                    }
                }
            }
        }
        .alertBinding($alert)
    }

    // MARK: - Bindings

    private var alwaysOnBinding: Binding<Bool> {
        Binding(
            get: { alwaysOn },
            set: { newValue in
                alwaysOn = newValue
                if newValue {
                    onDemandEnabled = true
                }
                Task {
                    await SharedPreferences.alwaysOn.set(newValue)
                    if newValue {
                        await SharedPreferences.onDemandEnabled.set(true)
                    }
                    await applyToManager()
                }
            }
        )
    }

    private var onDemandBinding: Binding<Bool> {
        Binding(
            get: { onDemandEnabled },
            set: { newValue in
                onDemandEnabled = newValue
                Task {
                    await SharedPreferences.onDemandEnabled.set(newValue)
                    await applyToManager()
                }
            }
        )
    }

    private var disconnectOnSleepBinding: Binding<Bool> {
        Binding(
            get: { disconnectOnSleep },
            set: { newValue in
                disconnectOnSleep = newValue
                Task {
                    await SharedPreferences.disconnectOnSleep.set(newValue)
                    await applyToManager()
                }
            }
        )
    }

    private var showDisconnectMessageBinding: Binding<Bool> {
        Binding(
            get: { showDisconnectMessage },
            set: { newValue in
                showDisconnectMessage = newValue
                Task {
                    await SharedPreferences.showDisconnectMessage.set(newValue)
                }
            }
        )
    }

    // MARK: - Load & Persist

    private func loadSettings() async {
        let storedAlwaysOn = await SharedPreferences.alwaysOn.get()
        let storedOnDemand = await SharedPreferences.onDemandEnabled.get()
        let storedDisconnectOnSleep = await SharedPreferences.disconnectOnSleep.get()
        let storedShowDisconnectMsg = await SharedPreferences.showDisconnectMessage.get()
        let storedRulesJSON = await SharedPreferences.onDemandRulesJSON.get()

        var resolvedRules = OnDemandRuleItem.decodeRules(from: storedRulesJSON) ?? []
        if resolvedRules.isEmpty {
            if let managerRules = await environments.extensionProfile?.readCurrentRulesFromManager(),
               !managerRules.isEmpty,
               !storedAlwaysOn
            {
                resolvedRules = managerRules
            } else {
                resolvedRules = OnDemandRuleItem.defaultRules
            }
            await SharedPreferences.onDemandRulesJSON.set(OnDemandRuleItem.encodeRules(resolvedRules))
        }

        await MainActor.run {
            alwaysOn = storedAlwaysOn
            onDemandEnabled = storedAlwaysOn ? true : storedOnDemand
            disconnectOnSleep = storedDisconnectOnSleep
            showDisconnectMessage = storedShowDisconnectMsg
            rules = resolvedRules
            isLoading = false
        }
    }

    private func deleteRules(at offsets: IndexSet) {
        rules.remove(atOffsets: offsets)
        Task {
            await persistRulesAndApply()
        }
    }

    private func moveRules(from source: IndexSet, to destination: Int) {
        rules.move(fromOffsets: source, toOffset: destination)
        Task {
            await persistRulesAndApply()
        }
    }

    private func persistRulesAndApply() async {
        await SharedPreferences.onDemandRulesJSON.set(OnDemandRuleItem.encodeRules(rules))
        await applyToManager()
    }

    private func applyToManager() async {
        do {
            if let extProfile = environments.extensionProfile {
                try await extProfile.applyOnDemandConfiguration()
                return
            }
            let managers = try await NETunnelProviderManager.loadAllFromPreferences()
            guard let manager = managers.first else {
                return
            }
            manager.protocolConfiguration?.disconnectOnSleep = disconnectOnSleep
            if alwaysOn {
                manager.isOnDemandEnabled = true
                let anyRule = NEOnDemandRuleConnect()
                anyRule.interfaceTypeMatch = .any
                let probeRule = NEOnDemandRuleConnect()
                probeRule.probeURL = URL(string: "http://captive.apple.com")
                manager.onDemandRules = [anyRule, probeRule]
            } else {
                let neRules = rules.map { $0.toNERule() }
                manager.onDemandRules = neRules
                manager.isOnDemandEnabled = onDemandEnabled && !neRules.isEmpty
            }
            try await manager.saveToPreferences()
        } catch {
            await MainActor.run {
                alert = Alert(error)
            }
        }
    }
}

// MARK: - Rule Editor Sheet

@MainActor
private struct OnDemandRuleEditorSheet: View {
    @Environment(\.dismiss) private var dismiss

    let initial: OnDemandRuleItem?
    let onSave: (OnDemandRuleItem) -> Void

    @State private var action: OnDemandRuleAction = .connect
    @State private var interfaceType: OnDemandInterfaceType = .any
    @State private var ssidText = ""
    @State private var evalDomainsText = ""
    @State private var dnsSearchText = ""
    @State private var dnsServerText = ""
    @State private var probeURL = ""

    var body: some View {
        Form {
            Section {
                Picker("Action", selection: $action) {
                    ForEach(OnDemandRuleAction.allCases) { item in
                        Text(item.displayName).tag(item)
                    }
                }

                Picker("Interface", selection: $interfaceType) {
                    ForEach(OnDemandInterfaceType.selectableCases) { item in
                        Text(item.displayName).tag(item)
                    }
                }
            }

            if action == .evaluateConnection {
                Section {
                    TextField("example.com, *.internal", text: $evalDomainsText)
                        .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                    #endif
                } header: {
                    Text("Match Domains")
                } footer: {
                    Text("Comma-separated domains that trigger VPN evaluation.")
                }
            }

            Section {
                HStack {
                    Text("SSID")
                    Spacer(minLength: 16)
                    TextField("Optional (comma-separated)", text: $ssidText)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                }

                HStack {
                    Text("Probe URL")
                    Spacer(minLength: 16)
                    TextField("https://...", text: $probeURL)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                    #endif
                }

                HStack {
                    Text("DNS Search Domains")
                    Spacer(minLength: 16)
                    TextField("Optional (comma-separated)", text: $dnsSearchText)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                }

                HStack {
                    Text("DNS Servers")
                    Spacer(minLength: 16)
                    TextField("Optional (comma-separated)", text: $dnsServerText)
                        .multilineTextAlignment(.trailing)
                        .autocorrectionDisabledCompat(true)
                    #if os(iOS)
                        .textInputAutocapitalization(.never)
                    #endif
                }
            } header: {
                Text("Conditions")
            }
        }
        .navigationTitle(initial == nil ? String(localized: "New On-Demand Rule") : String(localized: "Edit On-Demand Rule"))
        #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("Store") { save() }
                }
            }
        #else
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Store") { save() }
                }
            }
        #endif
        .onAppear {
            if let initial {
                action = initial.action
                interfaceType = initial.interfaceType
                ssidText = initial.ssidMatch.joined(separator: ", ")
                evalDomainsText = initial.evaluationDomains.joined(separator: ", ")
                dnsSearchText = initial.dnsSearchDomainMatch.joined(separator: ", ")
                dnsServerText = initial.dnsServerAddressMatch.joined(separator: ", ")
                probeURL = initial.probeURL
            }
        }
    }

    private func splitList(_ raw: String) -> [String] {
        raw.split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    private func save() {
        let item = OnDemandRuleItem(
            id: initial?.id ?? UUID(),
            action: action,
            interfaceType: interfaceType,
            ssidMatch: splitList(ssidText),
            dnsSearchDomainMatch: splitList(dnsSearchText),
            dnsServerAddressMatch: splitList(dnsServerText),
            probeURL: probeURL.trimmingCharacters(in: .whitespacesAndNewlines),
            evaluationDomains: splitList(evalDomainsText)
        )
        onSave(item)
        dismiss()
    }
}
