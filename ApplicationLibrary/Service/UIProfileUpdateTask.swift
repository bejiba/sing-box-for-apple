import BackgroundTasks
import Foundation
import Library
#if canImport(UIKit)
    import UIKit
#endif

#if os(iOS) || os(tvOS)
    public class UIProfileUpdateTask: BGAppRefreshTask {
        private static let taskSchedulerPermittedIdentifier = "\(FilePath.packageName).update_profiles"

        private static let registerLock = NSLock()
        private static var isRegistered = false

        @discardableResult
        public static func registerTask() -> Bool {
            registerLock.lock()
            defer { registerLock.unlock() }
            if isRegistered {
                return true
            }
            let success = BGTaskScheduler.shared.register(forTaskWithIdentifier: taskSchedulerPermittedIdentifier, using: nil) { task in
                NSLog("profile update task started")
                Task {
                    await UIProfileUpdateTask.getAndUpdateProfiles(task)
                }
            }
            if success {
                isRegistered = true
            }
            return success
        }

        private actor Register {
            func configure() async throws {
                if !UIProfileUpdateTask.registerTask() {
                    throw NSError(domain: "register failed", code: 0)
                }
                BGTaskScheduler.shared.cancelAllTaskRequests()
                let profiles = try await ProfileManager.listAutoUpdateEnabled()
                if profiles.isEmpty {
                    return
                }
                try scheduleUpdate(ProfileUpdateTask.calculateEarliestBeginDate(profiles))
            }
        }

        private static let register = Register()
        public static func configure() async throws {
            try await register.configure()
            if await UIApplication.shared.backgroundRefreshStatus != .available {
                Task {
                    await updateOnce()
                }
            }
        }

        private nonisolated static func updateOnce() async {
            NSLog("update profiles at start since background refresh unavailable")
            let profiles: [Profile]
            do {
                profiles = try await ProfileManager.listAutoUpdateEnabled()
            } catch {
                return
            }
            if profiles.isEmpty {
                return
            }
            _ = await ProfileUpdateTask.updateProfiles(profiles)
        }

        private final class TaskCompletionGuard {
            private let lock = NSLock()
            private var completed = false

            func complete(_ task: BGTask, success: Bool) {
                lock.lock()
                guard !completed else {
                    lock.unlock()
                    return
                }
                completed = true
                lock.unlock()
                task.setTaskCompleted(success: success)
            }
        }

        private nonisolated static func getAndUpdateProfiles(_ task: BGTask) async {
            let completionGuard = TaskCompletionGuard()
            let workTask = Task { () -> Bool in
                let profiles: [Profile]
                do {
                    profiles = try await ProfileManager.listAutoUpdateEnabled()
                } catch {
                    return false
                }
                if Task.isCancelled {
                    return false
                }
                if profiles.isEmpty {
                    return true
                }
                let success = await ProfileUpdateTask.updateProfiles(profiles)
                if !Task.isCancelled {
                    try? scheduleUpdate(ProfileUpdateTask.calculateEarliestBeginDate(profiles))
                }
                return success
            }
            task.expirationHandler = {
                workTask.cancel()
                try? scheduleUpdate(nil)
                completionGuard.complete(task, success: false)
            }
            let success = await workTask.value
            completionGuard.complete(task, success: success)
        }

        private static func scheduleUpdate(_ earliestBeginDate: Date?) throws {
            let request = BGAppRefreshTaskRequest(identifier: taskSchedulerPermittedIdentifier)
            request.earliestBeginDate = earliestBeginDate
            try BGTaskScheduler.shared.submit(request)
        }
    }
#endif
