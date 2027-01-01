import AppKit
import ApplicationLibrary
import Foundation
import Libbox
import Library

open class ApplicationDelegate: NSObject, NSApplicationDelegate {
    public func applicationDidFinishLaunching(_: Foundation.Notification) {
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
            crashReportSource: "SFM",
            appVersion: Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "unknown",
            appMarketingVersion: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "unknown",
            oomKillerEnabled: false,
            oomKillerDisabled: false,
            oomMemoryLimit: 0,
            powerReportEnabled: false,
            platformMetadata: "{}"
        )
        do {
            try setup(options)
        } catch {
            NSLog("setup service error: \(error.localizedDescription)")
        }
        do {
            try setLocale(Locale.current.identifier)
        } catch {
            NSLog("set locale error: \(error.localizedDescription)")
        }
        let event = NSAppleEventManager.shared().currentAppleEvent
        let launchedAsLogInItem =
            event?.eventID == kAEOpenApplication &&
            event?.paramDescriptor(forKeyword: keyAEPropData)?.enumCodeValue == keyAELaunchedAsLogInItem
        if SharedPreferences.inDebug || !launchedAsLogInItem || !SharedPreferences.showMenuBarExtra.getBlocking() || !SharedPreferences.menuBarExtraInBackground.getBlocking() {
            NSApp.setActivationPolicy(.regular)
            NSApp.activate(ignoringOtherApps: true)
        } else {
            NSApp.windows.first?.close()
        }
        Task {
            do {
                try await ProfileUpdateTask.configure()
                if launchedAsLogInItem {
                    if await SharedPreferences.startedByUser.get() {
                        if let profile = try await ExtensionProfile.load() {
                            try await profile.start()
                        }
                    }
                }
            } catch {
                NSLog("application setup error: \(error.localizedDescription)")
            }
        }
    }

    public func applicationShouldTerminateAfterLastWindowClosed(_: NSApplication) -> Bool {
        SharedPreferences.inDebug || !SharedPreferences.menuBarExtraInBackground.getBlocking()
    }

    public func applicationShouldHandleReopen(_: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag, NSApp.activationPolicy() == .accessory {
            NSApp.setActivationPolicy(.regular)
            NSRunningApplication.runningApplications(withBundleIdentifier: "com.apple.dock").first?.activate()
        }
        return true
    }
}
