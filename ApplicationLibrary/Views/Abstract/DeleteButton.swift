import Foundation
import SwiftUI

public struct DeleteButton<Label>: View where Label: View {
    private let action: () async -> Void
    private let label: Label

    @State private var performDelete = false
    @State private var timer: Timer?
    @State private var isLoading = false

    public init(action: @escaping () async -> Void, @ViewBuilder label: () -> Label) {
        self.action = action
        self.label = label()
    }

    public var body: some View {
        Button(role: .destructive) {
            if let timer {
                timer.invalidate()
                self.timer = nil
            }
            if !performDelete {
                performDelete = true
                timer = Timer.scheduledTimer(withTimeInterval: 3, repeats: false) { _ in
                    DispatchQueue.main.async {
                        self.timer = nil
                        self.performDelete = false
                    }
                }
            } else {
                isLoading = true
                Task {
                    await action()
                    await MainActor.run {
                        isLoading = false
                        performDelete = false
                    }
                }
            }
        } label: {
            if !performDelete {
                label
            } else {
                label.foregroundStyle(.red)
            }
        }
        .disabled(isLoading)
        .onDisappear {
            timer?.invalidate()
            timer = nil
        }
    }
}
