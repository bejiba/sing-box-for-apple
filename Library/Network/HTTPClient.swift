import Foundation
import Libbox

public class HTTPClient {
    private static var userAgent: String {
        var userAgent = Variant.applicationName
        userAgent += "/"
        userAgent += Bundle.main.version
        userAgent += " (Build "
        userAgent += Bundle.main.versionNumber
        userAgent += "; sing-box "
        userAgent += version()
        userAgent += ")"
        return userAgent
    }

    private let client: HTTPClientRef

    public init() {
        client = newHTTPClient()!
        client.modernTLS()
    }

    public func getString(_ url: String?) throws -> String {
        let request = client.newRequest()!
        request.setUserAgent(HTTPClient.userAgent)
        try request.setURL(url ?? "")
        let response = try request.execute()!
        return try response.getContent()
    }

    deinit {
        client.close()
    }
}
