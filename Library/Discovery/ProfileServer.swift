import Foundation
import Libbox
import Network

public class ProfileServer {
    private var listener: NWListener

    @available(iOS 16.0, macOS 13.0, *)
    public init() throws {
        listener = try NWListener(using: .applicationService)
        listener.service = NWListener.Service(applicationService: "sing-box:profile")
        listener.newConnectionHandler = { connection in
            connection.stateUpdateHandler = { state in
                if state == .ready {
                    Task.detached {
                        try await Task.sleep(nanoseconds: NSEC_PER_MSEC * 100)
                        await ProfileConnection(connection).process()
                    }
                }
            }
            connection.start(queue: .global())
        }
    }

    public func start() {
        listener.start(queue: .global())
    }

    public func cancel() {
        listener.cancel()
    }

    class ProfileConnection {
        private let connection: NWSocket

        init(_ connection: NWConnection) {
            self.connection = NWSocket(connection)
        }

        func process() async {
            do {
                try await writeProfilePreviewList()
            } catch {
                NSLog("profile server: write profile list: \(error.localizedDescription)")
                writeError(error.localizedDescription)
                return
            }
            do {
                while true {
                    let message = try connection.read()
                    try processMessage(message)
                }
            } catch {
                NSLog("profile server: process connection: \(error.localizedDescription)")
                writeError(error.localizedDescription)
            }
        }

        private func processMessage(_ data: Data) throws {
            guard let firstByte = data.first else {
                return
            }
            let messageType = Int(firstByte)
            switch messageType {
            case MessageTypeProfileContentRequest:
                Task {
                    try await processProfileContentRequest(data)
                }
            default:
                throw NSError(domain: "unexpected message type \(messageType)", code: 0)
            }
        }

        private func processProfileContentRequest(_ data: Data) async throws {
            let request = try decodeProfileContentRequest(data)
            let profile = try await ProfileManager.get(request.profileID)
            guard let profile else {
                throw NSError(domain: "profile not found", code: 0)
            }
            let profileType: Int32
            switch profile.type {
            case .local:
                profileType = ProfileTypeLocal
            case .icloud:
                profileType = ProfileTypeiCloud
            case .remote:
                profileType = ProfileTypeRemote
            }
            let content = ProfileContent(
                name: profile.name,
                type: profileType,
                config: try profile.read(),
                remotePath: profile.type != .local ? (profile.remoteURL ?? "") : "",
                autoUpdate: profile.type == .remote ? profile.autoUpdate : false,
                autoUpdateInterval: profile.type == .remote ? profile.autoUpdateInterval : 0,
                lastUpdated: profile.type == .remote ? Int64(profile.lastUpdated?.timeIntervalSince1970 ?? 0) : 0
            )
            try connection.write(encodeProfileContent(content))
        }

        private func writeProfilePreviewList() async throws {
            let profiles = try await ProfileManager.list()
            var previews: [Libbox.ProfilePreview] = []
            previews.reserveCapacity(profiles.count)
            for profile in profiles {
                let profileType: Int32
                switch profile.type {
                case .local:
                    profileType = ProfileTypeLocal
                case .icloud:
                    profileType = ProfileTypeiCloud
                case .remote:
                    profileType = ProfileTypeRemote
                }
                previews.append(Libbox.ProfilePreview(profileID: profile.mustID, name: profile.name, type: profileType))
            }
            try connection.write(encodeProfiles(previews))
        }

        private func writeError(_ message: String) {
            try? connection.write(encodeErrorMessage(ErrorMessage(message: message)))
        }
    }
}
