import Foundation

public enum FilePath {
    #if !NEXT
        public static let packageName = "com.zsheep.box"
    #else
        public static let packageName = "com.zsheep.box.next"
    #endif
}

public extension FilePath {
    static let groupName = "group.\(packageName)"

    private static let defaultSharedDirectory: URL! = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: FilePath.groupName)

    #if os(iOS)
        static let sharedDirectory = defaultSharedDirectory!
    #elseif os(tvOS)
        static let sharedDirectory = defaultSharedDirectory
            .appendingPathComponent("Library", isDirectory: true)
            .appendingPathComponent("Caches", isDirectory: true)
    #elseif os(macOS)
        static var sharedDirectory: URL! = defaultSharedDirectory
    #endif

    #if os(iOS)
        static let cacheDirectory = sharedDirectory
            .appendingPathComponent("Library", isDirectory: true)
            .appendingPathComponent("Caches", isDirectory: true)
    #elseif os(tvOS)
        static let cacheDirectory = sharedDirectory
    #elseif os(macOS)
        static var cacheDirectory: URL {
            sharedDirectory
                .appendingPathComponent("Library", isDirectory: true)
                .appendingPathComponent("Caches", isDirectory: true)
        }
    #endif

    #if os(macOS)
        static var workingDirectory: URL {
            cacheDirectory.appendingPathComponent("Working", isDirectory: true)
        }
    #else
        static let workingDirectory = cacheDirectory.appendingPathComponent("Working", isDirectory: true)

    #endif

    static var iCloudDirectory = FileManager.default.url(forUbiquityContainerIdentifier: nil)?.appendingPathComponent("Documents", isDirectory: true) ?? URL(string: "stub")!
}

public extension FilePath {
    static var serviceErrorURL: URL {
        sharedDirectory.appendingPathComponent("service_error.txt")
    }

    static func clearServiceError() {
        try? FileManager.default.removeItem(at: serviceErrorURL)
    }

    static func writeServiceError(_ message: String) {
        try? FileManager.default.createDirectory(at: sharedDirectory, withIntermediateDirectories: true)
        try? message.write(to: serviceErrorURL, atomically: true, encoding: .utf8)
    }

    static func readServiceError(clearAfterRead: Bool = true) -> String? {
        guard let content = try? String(contentsOf: serviceErrorURL, encoding: .utf8) else {
            return nil
        }
        if clearAfterRead {
            clearServiceError()
        }
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

public extension URL {
    var fileName: String {
        var path = relativePath
        if let index = path.lastIndex(of: "/") {
            path = String(path[path.index(index, offsetBy: 1)...])
        }
        return path
    }
}
