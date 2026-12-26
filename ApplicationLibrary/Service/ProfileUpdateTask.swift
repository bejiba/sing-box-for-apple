import Foundation
import Library

public enum ProfileUpdateTask {
    static let minUpdateInterval: TimeInterval = 15 * 60
    static let defaultUpdateInterval: TimeInterval = 60 * 60

    private static var timer: Timer?

    public static func configure() async throws {
        await MainActor.run {
            timer?.invalidate()
            timer = nil
        }
        let profiles = try await ProfileManager.listAutoUpdateEnabled()
        guard let minInterval = profiles.map(\.autoUpdateIntervalOrDefault).min() else {
            return
        }
        let updateInterval = max(minInterval, minUpdateInterval)
        let fireDate = calculateEarliestBeginDate(profiles)
        await MainActor.run {
            let newTimer = Timer(fire: fireDate, interval: updateInterval, repeats: true) { _ in
                Task {
                    await getAndupdateProfiles()
                }
            }
            RunLoop.main.add(newTimer, forMode: .common)
            timer = newTimer
        }
    }

    static func calculateEarliestBeginDate(_ profiles: [Profile]) -> Date {
        let nowTime = Date()
        guard var earliestBeginDate = profiles.map({ it in
            (it.lastUpdated ?? .distantPast).addingTimeInterval(it.autoUpdateIntervalOrDefault)
        }).min() else {
            return nowTime
        }
        if earliestBeginDate <= nowTime {
            earliestBeginDate = nowTime
        }
        return earliestBeginDate
    }

    private nonisolated static func getAndupdateProfiles() async {
        do {
            _ = try await updateProfiles(ProfileManager.listAutoUpdateEnabled())
            NSLog("profile update task succeed")
        } catch {
            NSLog("profile update task failed: \(error.localizedDescription)")
        }
    }

    static func updateProfiles(_ profiles: [Profile]) async -> Bool {
        var success = true
        for profile in profiles {
            if let lastUpdated = profile.lastUpdated,
               lastUpdated > Date(timeIntervalSinceNow: -profile.autoUpdateIntervalOrDefault)
            {
                continue
            }
            do {
                try await profile.updateRemoteProfile()
                NSLog("Updated profile \(profile.name)")
            } catch {
                NSLog("Update profile \(profile.name) failed: \(error.localizedDescription)")
                success = false
            }
        }
        return success
    }
}

extension Profile {
    var autoUpdateIntervalOrDefault: TimeInterval {
        if autoUpdateInterval > 0 {
            return TimeInterval(autoUpdateInterval * 60)
        } else {
            return ProfileUpdateTask.defaultUpdateInterval
        }
    }
}
