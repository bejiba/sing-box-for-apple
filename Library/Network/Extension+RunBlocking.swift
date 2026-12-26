import Foundation
import Libbox
import NetworkExtension

func runBlocking<T>(_ block: @escaping () async -> T) -> T {
    let semaphore = DispatchSemaphore(value: 0)
    let box = resultBox<T>()
    Task.detached {
        let value = await block()
        box.setValue(value)
        semaphore.signal()
    }
    semaphore.wait()
    return box.getValue()
}

func runBlocking<T>(_ tBlock: @escaping () async throws -> T) throws -> T {
    let semaphore = DispatchSemaphore(value: 0)
    let box = resultBox<T>()
    Task.detached {
        do {
            let value = try await tBlock()
            box.setResult(.success(value))
        } catch {
            box.setResult(.failure(error))
        }
        semaphore.signal()
    }
    semaphore.wait()
    return try box.getResult().get()
}

private class resultBox<T> {
    private let lock = NSLock()
    private var result: Result<T, Error>?
    private var result0: T?

    func setValue(_ value: T) {
        lock.lock()
        result0 = value
        lock.unlock()
    }

    func getValue() -> T {
        lock.lock()
        defer { lock.unlock() }
        return result0!
    }

    func setResult(_ value: Result<T, Error>) {
        lock.lock()
        result = value
        lock.unlock()
    }

    func getResult() -> Result<T, Error> {
        lock.lock()
        defer { lock.unlock() }
        return result!
    }
}
