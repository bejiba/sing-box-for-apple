import Foundation
import Libbox

/// Extension-side runtime coordinator that keeps native sing-box `selector` groups
/// synchronized with the current physical network environment via `selectOutbound`.
///
/// Key guarantees:
/// - Immediately evaluates & applies selection on tunnel start (never waits for first handoff).
/// - Tracks `lastAppliedSelection[groupTag]` so repeated unchanged evaluations never clobber
///   a user's temporary manual override in the Groups panel.
/// - Supports live rule reload via `reloadAndApply()` invoked by `handleAppMessage("reload_subnet")`.
public final class SubnetPolicyCoordinator {
    public let profileID: Int64
    private let store: SubnetPolicyStore
    private let monitor: NetworkEnvironmentMonitor
    private let logger: ((String) -> Void)?
    private let queue = DispatchQueue(label: "com.zsheep.box.subnet.coordinator", qos: .utility)

    private var groups: [SubnetGroupConfig] = []
    private var lastAppliedSelection: [String: String] = [:]
    private var lastEnvironmentKey: String?
    private var isActive = false

    public init(
        profileID: Int64,
        store: SubnetPolicyStore = .shared,
        debounceMilliseconds: Int = 400,
        pathProvider: (any NetworkPathProviding)? = nil,
        logger: ((String) -> Void)? = nil
    ) {
        self.profileID = profileID
        self.store = store
        self.monitor = NetworkEnvironmentMonitor(
            debounceMilliseconds: debounceMilliseconds,
            externalPathProvider: pathProvider
        )
        self.logger = logger
    }

    deinit {
        stop()
    }

    public func start() {
        queue.async { [weak self] in
            guard let self else { return }
            self.isActive = true
            self.groups = self.store.enabledGroups(for: self.profileID)
            self.lastAppliedSelection.removeAll()
            self.lastEnvironmentKey = nil
            guard !self.groups.isEmpty else {
                self.log("(subnet) no enabled subnet groups for profile \(self.profileID)")
                return
            }
            self.log("(subnet) coordinator started with \(self.groups.count) group(s)")
            self.monitor.start { [weak self] snapshot in
                self?.evaluateAndApply(snapshot: snapshot, force: false)
            }
            Task { [weak self] in
                // Give CommandServer a brief moment to accept local IPC after service.start().
                try? await Task.sleep(nanoseconds: 150 * NSEC_PER_MSEC)
                guard let self else { return }
                let initialSnapshot = await self.monitor.probeCurrentSnapshot()
                self.evaluateAndApply(snapshot: initialSnapshot, force: true)
            }
        }
    }

    public func stop() {
        monitor.stop()
        queue.async { [weak self] in
            guard let self else { return }
            self.isActive = false
            self.groups.removeAll()
            self.lastAppliedSelection.removeAll()
            self.lastEnvironmentKey = nil
        }
    }

    /// Hot-reloads Subnet rules from the shared App Group store and re-evaluates immediately.
    @discardableResult
    public func reloadAndApply() async -> String {
        let updatedGroups = store.enabledGroups(for: profileID)
        let shouldStartMonitor: Bool = await withCheckedContinuation { continuation in
            queue.async { [weak self] in
                guard let self else {
                    continuation.resume(returning: false)
                    return
                }
                self.groups = updatedGroups
                if self.isActive && !updatedGroups.isEmpty {
                    continuation.resume(returning: true)
                } else {
                    continuation.resume(returning: false)
                }
            }
        }

        if shouldStartMonitor {
            monitor.start { [weak self] snapshot in
                self?.evaluateAndApply(snapshot: snapshot, force: false)
            }
            let snapshot = await monitor.probeCurrentSnapshot()
            evaluateAndApply(snapshot: snapshot, force: true)
            log("(subnet) reloaded \(updatedGroups.count) group(s)")
            return "reloaded"
        }

        monitor.stop()
        log("(subnet) reload complete: 0 enabled group(s)")
        return "empty"
    }

    private func evaluateAndApply(snapshot: NetworkEnvironmentSnapshot, force: Bool) {
        queue.async { [weak self] in
            guard let self, self.isActive else { return }
            guard !self.groups.isEmpty else { return }

            let currentEnvKey = snapshot.environmentKey
            let environmentChanged = (self.lastEnvironmentKey != currentEnvKey)
            self.lastEnvironmentKey = currentEnvKey

            // Avoid clobbering user manual overrides when the physical network has not changed.
            if !force && !environmentChanged {
                return
            }

            var pendingUpdates: [(group: SubnetGroupConfig, result: SubnetEvaluationResult, target: String)] = []
            for group in self.groups {
                let result = SubnetMatcher.evaluate(group: group, snapshot: snapshot)
                let target = result.selectedOutbound
                guard !target.isEmpty else { continue }

                if !force && !environmentChanged && self.lastAppliedSelection[group.tag] == target {
                    continue
                }
                pendingUpdates.append((group, result, target))
            }

            guard !pendingUpdates.isEmpty else { return }
            guard let client = newStandaloneCommandClient() else {
                self.log("(subnet) command client unavailable for \(pendingUpdates.count) group(s)")
                return
            }

            for item in pendingUpdates {
                do {
                    try client.selectOutbound(item.group.tag, item.target)
                    self.lastAppliedSelection[item.group.tag] = item.target
                    let reason: String
                    if let idx = item.result.matchedRuleIndex, let rule = item.result.matchedRule {
                        reason = "rule #\(idx + 1) [\(rule.type.rawValue)=\(rule.pattern)]"
                    } else {
                        reason = "default"
                    }
                    self.log("(subnet) '\(item.group.tag)' -> '\(item.target)' (\(reason), net=\(snapshot.type.rawValue), ssid=\(snapshot.ssid ?? "-"), gw=\(snapshot.router ?? "-"))")
                } catch {
                    self.log("(subnet) selectOutbound failed for '\(item.group.tag)' -> '\(item.target)': \(error.localizedDescription)")
                }
            }
        }
    }

    private func log(_ message: String) {
        logger?(message)
    }
}
