import ApplicationLibrary
import Foundation
import Libbox
import Library
import UIKit

class ApplicationDelegate: NSObject, UIApplicationDelegate {
    func application(_: UIApplication, didFinishLaunchingWithOptions _: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        NSLog("Here I stand")
        let options = SetupOptions(
            basePath: FilePath.sharedDirectory.relativePath,
            workingPath: FilePath.workingDirectory.relativePath,
            tempPath: FilePath.cacheDirectory.relativePath,
            fixAndroidStack: false,
            commandServerListenPort: 0,
            commandServerSecret: "",
            logMaxLines: 0,
            debug: false,
            crashReportSource: "SFT",
            appVersion: Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "unknown",
            appMarketingVersion: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "unknown",
            oomKillerEnabled: false,
            oomKillerDisabled: false,
            oomMemoryLimit: 0,
            powerReportEnabled: false,
            platformMetadata: "{}"
        )
        do {
            try Libbox.setup(options)
        } catch {
            NSLog("setup service error: \(error.localizedDescription)")
        }
        do {
            try setLocale(Locale.current.identifier)
        } catch {
            NSLog("set locale error: \(error.localizedDescription)")
        }
        _ = UIProfileUpdateTask.registerTask()
        Task {
            await setup()
        }
        return true
    }

    private func setup() async {
        do {
            try await UIProfileUpdateTask.configure()
            NSLog("setup background task success")
        } catch {
            NSLog("setup background task error: \(error.localizedDescription)")
        }
    }
}
