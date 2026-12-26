#if os(tvOS)

    import DeviceDiscoveryUI
    import Libbox
    import Library
    import SwiftUI

    @MainActor
    public struct ImportProfileView: View {
        @Environment(\.dismiss) private var dismiss

        @State private var isLoading = false
        @State private var selected = false
        @State private var alert: Alert?
        @State private var connection: NWSocket?
        @State private var profiles: [LibboxProfilePreview]?
        @State private var isImporting = false
        private let callback: () async -> Void

        public init(callback: @escaping () async -> Void) {
            self.callback = callback
        }

        public var body: some View {
            VStack(alignment: .center) {
                if !selected {
                    Form {
                        Section {
                            EmptyView()
                        } footer: {
                            Text("To import configurations from your iPhone or iPad, make sure sing-box is the **same version** on both devices and **VPN is disabled**.")
                        }

                        DevicePicker(
                            .applicationService(name: "sing-box:profile"))
                        { endpoint in
                            selected = true
                            Task {
                                await handleEndpoint(endpoint)
                            }
                        } label: {
                            Text("Select Device")
                        } fallback: {
                            EmptyView()
                        } parameters: {
                            .applicationService
                        }
                    }
                } else if let profiles {
                    Form {
                        Section {
                            EmptyView()
                        } footer: {
                            Text("\(profiles.count) Profiles")
                        }
                        ForEach(profiles, id: \.profileID) { profile in
                            Button(profile.name) {
                                isLoading = true
                                Task {
                                    selectProfile(profileID: profile.profileID)
                                    isLoading = false
                                }
                            }.disabled(isLoading || isImporting)
                        }
                    }
                } else {
                    Text("Connecting...")
                }
            }
            .focusSection()
            .alertBinding($alert)
            .navigationTitle("Import Profile")
        }

        private func reset() {
            selected = false
            profiles = nil
        }

        private func handleEndpoint(_ endpoint: NWEndpoint) async {
            let connection = NWConnection(to: endpoint, using: NWParameters.applicationService)
            self.connection = NWSocket(connection)
            connection.start(queue: .global())
            do {
                try await loopMessages()
            } catch {
                alert = Alert(error)
                reset()
            }
        }

        private nonisolated func loopMessages() async throws {
            guard let connection = await connection else {
                return
            }
            var message: Data
            while true {
                do {
                    message = try connection.read()
                } catch {
                    throw NSError(domain: "ImportProfileView", code: 0, userInfo: [NSLocalizedDescriptionKey: "read from connection: \(error.localizedDescription)"])
                }
                guard let messageTypeByte = message.first else {
                    throw NSError(domain: "ImportProfileView", code: 1, userInfo: [NSLocalizedDescriptionKey: "Received empty message from peer."])
                }
                var error: NSError?
                switch Int64(messageTypeByte) {
                case LibboxMessageTypeError:
                    let message = LibboxDecodeErrorMessage(message, &error)
                    if let error {
                        throw error
                    }
                    if let message {
                        throw NSError(domain: "ImportProfileView", code: 2, userInfo: [NSLocalizedDescriptionKey: "remote error: \(message.message)"])
                    }
                case LibboxMessageTypeProfileList:
                    let decoder = LibboxProfileDecoder()
                    try decoder.decode(message)
                    guard let iterator = decoder.iterator() else {
                        throw NSError(domain: "ImportProfileView", code: 3, userInfo: [NSLocalizedDescriptionKey: "Failed to read profile list."])
                    }
                    var profiles = [LibboxProfilePreview]()
                    while iterator.hasNext() {
                        guard let profile = iterator.next() else {
                            break
                        }
                        if profile.type == LibboxProfileTypeiCloud {
                            // not supported on tvOS
                            continue
                        }
                        profiles.append(profile)
                    }
                    await MainActor.run { [self, profiles] in
                        self.profiles = profiles
                        isImporting = false
                    }
                case LibboxMessageTypeProfileContent:
                    let content = LibboxDecodeProfileContent(message, &error)
                    if let error {
                        throw error
                    }
                    guard let content else {
                        throw NSError(domain: "ImportProfileView", code: 4, userInfo: [NSLocalizedDescriptionKey: "Failed to decode profile content."])
                    }
                    try await importProfile(content)
                default:
                    throw NSError(domain: "ImportProfileView", code: 5, userInfo: [NSLocalizedDescriptionKey: "unknown message type \(messageTypeByte)"])
                }
            }
        }

        private func selectProfile(profileID: Int64) {
            guard let connection else {
                return
            }
            let request = LibboxProfileContentRequest()
            request.profileID = profileID
            do {
                try connection.write(request.encode())
                isImporting = true
            } catch {
                alert = Alert(error)
                reset()
            }
        }

        private nonisolated func importProfile(_ content: LibboxProfileContent) async throws {
            var type: ProfileType = .local
            switch content.type {
            case LibboxProfileTypeLocal:
                type = .local
            case LibboxProfileTypeiCloud:
                type = .icloud
            case LibboxProfileTypeRemote:
                type = .remote
            default:
                break
            }
            let nextProfileID = try await ProfileManager.nextID()
            let profileConfigDirectory = FilePath.sharedDirectory.appendingPathComponent("configs", isDirectory: true)
            try FileManager.default.createDirectory(at: profileConfigDirectory, withIntermediateDirectories: true)
            let profileConfig = profileConfigDirectory.appendingPathComponent("config_\(nextProfileID).json")
            let extracted = SubnetConfigPreprocessor.extractAndNormalize(
                rawJSON: content.config,
                profileID: nextProfileID
            )
            try extracted.sanitizedJSON.write(to: profileConfig, atomically: true, encoding: .utf8)
            var lastUpdated: Date?
            if content.lastUpdated > 0 {
                lastUpdated = Date(timeIntervalSince1970: Double(content.lastUpdated))
            }
            try await ProfileManager.create(Profile(name: content.name, type: type, path: profileConfig.relativePath, remoteURL: content.remotePath, autoUpdate: content.autoUpdate, lastUpdated: lastUpdated))
            await callback()
            await MainActor.run {
                dismiss()
            }
        }
    }

#endif
