import Foundation
import Libbox
import Network

public class NWSocket {
    private let connection: NWConnection

    public init(_ connection: NWConnection) {
        self.connection = connection
    }

    private static let maxMessageLength = 10 * 1024 * 1024

    public func read() throws -> Data {
        let lengthChunk = try receiveExact(length: 2)
        let length = Int(LibboxDecodeLengthChunk(lengthChunk))
        guard length > 0, length <= Self.maxMessageLength else {
            throw NSError(
                domain: "NWSocket",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "Invalid message length: \(length)"]
            )
        }
        return try receiveExact(length: length)
    }

    private func receiveExact(length: Int) throws -> Data {
        let semaphore = DispatchSemaphore(value: 0)
        var result: Result<Data, Error> = .failure(
            NSError(domain: "NWSocket", code: 2, userInfo: [NSLocalizedDescriptionKey: "Connection closed"])
        )
        connection.receive(minimumIncompleteLength: length, maximumLength: length) { content, _, _, error in
            if let error {
                result = .failure(error)
            } else if let content, !content.isEmpty {
                result = .success(content)
            } else {
                result = .failure(
                    NSError(domain: "NWSocket", code: 2, userInfo: [NSLocalizedDescriptionKey: "Connection closed"])
                )
            }
            semaphore.signal()
        }
        semaphore.wait()
        return try result.get()
    }

    public func write(_ data: Data?) throws {
        guard let data else {
            return
        }
        let semaphore = DispatchSemaphore(value: 0)
        var result: Error?
        connection.send(content: LibboxEncodeChunkedMessage(data), isComplete: false, completion: .contentProcessed { error in
            result = error
            semaphore.signal()
        })
        semaphore.wait()
        if let result {
            throw result
        }
    }

    public func send(_ data: Data?) {
        guard let data else {
            return
        }
        connection.send(content: LibboxEncodeChunkedMessage(data), completion: .idempotent)
    }

    public func cancel() {
        connection.cancel()
    }
}
