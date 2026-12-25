import Foundation
import GRDB
import Libbox

public extension Profile {
    nonisolated func updateRemoteProfile() async throws {
        if type != .remote {
            return
        }
        let remoteContent = try HTTPClient().getString(remoteURL)
        let extracted = SubnetConfigPreprocessor.extractAndNormalize(
            rawJSON: remoteContent,
            profileID: id
        )
        var error: NSError?
        LibboxCheckConfig(extracted.sanitizedJSON, &error)
        if let error {
            throw error
        }
        try write(extracted.sanitizedJSON)
        lastUpdated = Date()
        try await ProfileManager.update(self)
    }
}
