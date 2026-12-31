import Foundation
import Libbox
import SwiftUI
import UniformTypeIdentifiers

public extension Profile {
    func toContent() throws -> ProfileContent {
        let remotePath: String
        if type != .local {
            guard let remoteURL else {
                throw NSError(domain: "Profile", code: 1, userInfo: [NSLocalizedDescriptionKey: "Missing remote URL"])
            }
            remotePath = remoteURL
        } else {
            remotePath = ""
        }
        return ProfileContent(
            name: name,
            type: Int32(type.rawValue),
            config: try read(),
            remotePath: remotePath,
            autoUpdate: type == .remote ? autoUpdate : false,
            autoUpdateInterval: type == .remote ? autoUpdateInterval : 0,
            lastUpdated: type == .remote ? Int64(lastUpdated?.timeIntervalSince1970 ?? 0) : 0
        )
    }
}

@available(iOS 16.0, macOS 13.0, *)
extension Profile: Transferable {
    public static var transferRepresentation: some TransferRepresentation {
        ProxyRepresentation { profile in
            try TypedProfile(profile.toContent())
        }
    }
}

private func sanitizeShareFileName(_ raw: String, fallback: String) -> String {
    let base = (raw as NSString).lastPathComponent
        .replacingOccurrences(of: "/", with: "_")
        .replacingOccurrences(of: "\\", with: "_")
        .replacingOccurrences(of: "..", with: "_")
        .trimmingCharacters(in: .whitespacesAndNewlines)
    return base.isEmpty ? fallback : base
}

public extension ProfileContent {
    static func from(_ data: Data) throws -> ProfileContent {
        try decodeProfileContent(data)
    }

    func importProfile() async throws {
        guard let profileType = ProfileType(rawValue: Int(type)) else {
            throw NSError(domain: "ProfileContent", code: 2, userInfo: [NSLocalizedDescriptionKey: "Unsupported profile type: \(type)"])
        }
        let nextProfileID = try await ProfileManager.nextID()
        let profileConfigDirectory = FilePath.sharedDirectory.appendingPathComponent("configs", isDirectory: true)
        try FileManager.default.createDirectory(at: profileConfigDirectory, withIntermediateDirectories: true)
        let profileConfig = profileConfigDirectory.appendingPathComponent("config_\(nextProfileID).json")
        let extracted = SubnetConfigPreprocessor.extractAndNormalize(
            rawJSON: config,
            profileID: nextProfileID
        )
        try extracted.sanitizedJSON.write(to: profileConfig, atomically: true, encoding: .utf8)
        var lastUpdatedAt: Date?
        if lastUpdated > 0 {
            lastUpdatedAt = Date(timeIntervalSince1970: Double(lastUpdated))
        }
        try await ProfileManager.create(Profile(name: name, type: profileType, path: profileConfig.relativePath, remoteURL: remotePath, autoUpdate: autoUpdate, autoUpdateInterval: autoUpdateInterval, lastUpdated: lastUpdatedAt))
    }

    func generateShareFile() throws -> URL {
        let shareDirectory = FilePath.cacheDirectory.appendingPathComponent("share", isDirectory: true)
        try FileManager.default.createDirectory(at: shareDirectory, withIntermediateDirectories: true)
        let safeName = sanitizeShareFileName("\(name).bpf", fallback: "profile.bpf")
        let shareFile = shareDirectory.appendingPathComponent(safeName)
        let encoded = encodeProfileContent(self)
        try encoded.write(to: shareFile)
        return shareFile
    }
}

public extension String {
    func generateShareFile(name: String) throws -> URL {
        let shareDirectory = FilePath.cacheDirectory.appendingPathComponent("share", isDirectory: true)
        try FileManager.default.createDirectory(at: shareDirectory, withIntermediateDirectories: true)
        let safeName = sanitizeShareFileName(name, fallback: "export.txt")
        let shareFile = shareDirectory.appendingPathComponent(safeName)
        try write(to: shareFile, atomically: true, encoding: .utf8)
        return shareFile
    }
}

@available(iOS 16.0, macOS 13.0, *)
public struct TypedProfile: Transferable, Codable {
    public let content: ProfileContent
    public init(_ content: ProfileContent) {
        self.content = content
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        let data = try container.decode(Data.self)
        try self.init(.from(data))
    }

    public static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .profile) { typed in
            try SentTransferredFile(typed.content.generateShareFile(), allowAccessingOriginalFile: true)
        } importing: { received in
            try TypedProfile(.from(Data(contentsOf: received.file)))
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(encodeProfileContent(content))
    }
}

public extension UTType {
    static var profile: UTType { .init(exportedAs: "com.zsheep.box.profile") }
}
