import Foundation
import NetworkExtension

public enum OnDemandRuleAction: String, Codable, CaseIterable, Identifiable {
    case connect
    case disconnect
    case evaluateConnection
    case ignore

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .connect:
            return String(localized: "Connect")
        case .disconnect:
            return String(localized: "Disconnect")
        case .evaluateConnection:
            return String(localized: "Evaluate Connection")
        case .ignore:
            return String(localized: "Ignore")
        }
    }
}

public enum OnDemandInterfaceType: String, Codable, CaseIterable, Identifiable {
    case any
    case wifi
    case cellular
    case ethernet

    public var id: String { rawValue }

    public static var selectableCases: [OnDemandInterfaceType] {
        #if os(iOS)
            return [.any, .wifi, .cellular]
        #elseif os(macOS)
            return [.any, .wifi, .ethernet]
        #else
            return [.any, .wifi]
        #endif
    }

    public var displayName: String {
        switch self {
        case .any:
            return String(localized: "Any")
        case .wifi:
            return String(localized: "Wi-Fi")
        case .cellular:
            return String(localized: "Cellular")
        case .ethernet:
            return String(localized: "Ethernet")
        }
    }

    public var neValue: NEOnDemandRuleInterfaceType {
        switch self {
        case .any:
            return .any
        case .wifi:
            return .wiFi
        case .cellular:
            #if os(iOS)
                return .cellular
            #else
                return .any
            #endif
        case .ethernet:
            #if os(macOS)
                return .ethernet
            #else
                return .any
            #endif
        }
    }

    public static func from(_ type: NEOnDemandRuleInterfaceType) -> OnDemandInterfaceType {
        switch type {
        case .any:
            return .any
        case .wiFi:
            return .wifi
        default:
            #if os(iOS)
                if type == .cellular {
                    return .cellular
                }
            #elseif os(macOS)
                if type == .ethernet {
                    return .ethernet
                }
            #endif
            return .any
        }
    }
}

public struct OnDemandRuleItem: Codable, Identifiable, Equatable {
    public var id: UUID
    public var action: OnDemandRuleAction
    public var interfaceType: OnDemandInterfaceType
    public var ssidMatch: [String]
    public var dnsSearchDomainMatch: [String]
    public var dnsServerAddressMatch: [String]
    public var probeURL: String
    public var evaluationDomains: [String]

    public init(
        id: UUID = UUID(),
        action: OnDemandRuleAction = .connect,
        interfaceType: OnDemandInterfaceType = .any,
        ssidMatch: [String] = [],
        dnsSearchDomainMatch: [String] = [],
        dnsServerAddressMatch: [String] = [],
        probeURL: String = "",
        evaluationDomains: [String] = []
    ) {
        self.id = id
        self.action = action
        self.interfaceType = interfaceType
        self.ssidMatch = ssidMatch
        self.dnsSearchDomainMatch = dnsSearchDomainMatch
        self.dnsServerAddressMatch = dnsServerAddressMatch
        self.probeURL = probeURL
        self.evaluationDomains = evaluationDomains
    }

    public static var defaultRules: [OnDemandRuleItem] {
        [OnDemandRuleItem(action: .connect, interfaceType: .any)]
    }

    public var summaryText: String {
        var parts: [String] = [interfaceType.displayName]
        if !ssidMatch.isEmpty {
            parts.append("SSID: \(ssidMatch.joined(separator: ", "))")
        }
        if !evaluationDomains.isEmpty && action == .evaluateConnection {
            parts.append("\(evaluationDomains.count) domain(s)")
        }
        if !probeURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            parts.append("Probe")
        }
        return parts.joined(separator: " · ")
    }

    public func toNERule() -> NEOnDemandRule {
        let rule: NEOnDemandRule
        switch action {
        case .connect:
            rule = NEOnDemandRuleConnect()
        case .disconnect:
            rule = NEOnDemandRuleDisconnect()
        case .ignore:
            rule = NEOnDemandRuleIgnore()
        case .evaluateConnection:
            let evalRule = NEOnDemandRuleEvaluateConnection()
            let domains = evaluationDomains
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            if !domains.isEmpty {
                evalRule.connectionRules = [
                    NEEvaluateConnectionRule(matchDomains: domains, andAction: .connectIfNeeded),
                ]
            }
            rule = evalRule
        }

        rule.interfaceTypeMatch = interfaceType.neValue

        let cleanSSIDs = ssidMatch.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if !cleanSSIDs.isEmpty {
            rule.ssidMatch = cleanSSIDs
        }

        let cleanSearchDomains = dnsSearchDomainMatch.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if !cleanSearchDomains.isEmpty {
            rule.dnsSearchDomainMatch = cleanSearchDomains
        }

        let cleanDNSServers = dnsServerAddressMatch.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if !cleanDNSServers.isEmpty {
            rule.dnsServerAddressMatch = cleanDNSServers
        }

        let cleanProbe = probeURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanProbe.isEmpty, let url = URL(string: cleanProbe) {
            rule.probeURL = url
        }

        return rule
    }

    public static func from(_ neRule: NEOnDemandRule) -> OnDemandRuleItem {
        let action: OnDemandRuleAction
        var evalDomains: [String] = []

        if let evalRule = neRule as? NEOnDemandRuleEvaluateConnection {
            action = .evaluateConnection
            evalDomains = (evalRule.connectionRules ?? []).flatMap(\.matchDomains)
        } else if neRule is NEOnDemandRuleDisconnect {
            action = .disconnect
        } else if neRule is NEOnDemandRuleIgnore {
            action = .ignore
        } else {
            action = .connect
        }

        return OnDemandRuleItem(
            action: action,
            interfaceType: OnDemandInterfaceType.from(neRule.interfaceTypeMatch),
            ssidMatch: neRule.ssidMatch ?? [],
            dnsSearchDomainMatch: neRule.dnsSearchDomainMatch ?? [],
            dnsServerAddressMatch: neRule.dnsServerAddressMatch ?? [],
            probeURL: neRule.probeURL?.absoluteString ?? "",
            evaluationDomains: evalDomains
        )
    }

    public static func encodeRules(_ rules: [OnDemandRuleItem]) -> String {
        guard let data = try? JSONEncoder().encode(rules),
              let string = String(data: data, encoding: .utf8)
        else {
            return ""
        }
        return string
    }

    public static func decodeRules(from jsonString: String) -> [OnDemandRuleItem]? {
        let trimmed = jsonString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let data = trimmed.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode([OnDemandRuleItem].self, from: data)
    }
}
