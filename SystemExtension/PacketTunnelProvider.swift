import Library
import NetworkExtension

class PacketTunnelProvider: ExtensionProvider {
    override func startTunnel(options: [String: NSObject]?) async throws {
        guard let rawUsername = options?["username"] as? String else {
            writeFatalError("missing start options")
            return
        }
        let username = rawUsername.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !username.isEmpty,
              username != ".",
              username != "..",
              username.range(of: #"^[A-Za-z0-9._-]+$"#, options: .regularExpression) != nil
        else {
            writeFatalError("invalid username option")
            return
        }
        let usersBase = URL(fileURLWithPath: "/Users", isDirectory: true).standardizedFileURL
        let userHome = usersBase.appendingPathComponent(username, isDirectory: true).standardizedFileURL
        guard userHome.path.hasPrefix(usersBase.path + "/") else {
            writeFatalError("invalid username path")
            return
        }
        FilePath.sharedDirectory = userHome
            .appendingPathComponent("Library/Group Containers/\(FilePath.groupName)", isDirectory: true)
            .standardizedFileURL
        FilePath.iCloudDirectory = userHome
            .appendingPathComponent("Library/Mobile Documents/iCloud~\(FilePath.packageName.replacingOccurrences(of: ".", with: "~"))/Documents", isDirectory: true)
            .standardizedFileURL
        self.username = username
        try await super.startTunnel(options: options)
    }
}
