import Foundation
import Library
import SwiftUI

@MainActor
public struct ServiceLogView: View {
    @Environment(\.dismiss) private var dismiss

    @State private var isLoading = true
    @State private var lines: [String] = []
    @State private var alert: Alert?

    private let logFont = Font.system(.caption, design: .monospaced)
    private nonisolated static let ansiEscapeRegex: NSRegularExpression? = try? NSRegularExpression(
        pattern: "\u{001B}\\[[0-9;]*[A-Za-z]"
    )

    public init() {}

    public var body: some View {
        viewBuilder {
            if isLoading {
                ProgressView().onAppear {
                    Task {
                        await loadContent()
                    }
                }
            } else {
                if lines.isEmpty {
                    Text("Empty content")
                } else {
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 2) {
                            ForEach(Array(lines.enumerated()), id: \.offset) { item in
                                Text(item.element)
                                    .font(logFont)
                                    .frame(maxWidth: .infinity, alignment: .topLeading)
                            }
                        }
                    }
                    .padding()
                }
            }
        }
        .toolbar {
            if !lines.isEmpty {
                #if !os(tvOS)
                    ShareButtonCompat($alert) {
                        Label("Export", systemImage: "square.and.arrow.up.fill")
                    } itemURL: {
                        try lines.joined(separator: "\n").generateShareFile(name: "service.log")
                    }
                #endif
                Button(role: .destructive) {
                    Task {
                        await deleteContent()
                    }
                } label: {
                    #if !os(tvOS)
                        Label("Delete", systemImage: "trash.fill")
                    #else
                        Image(systemName: "trash.fill")
                    #endif
                }
            }
        }
        .alertBinding($alert)
        .navigationTitle("Service Log")
        #if os(tvOS)
            .focusable()
        #endif
    }

    private nonisolated static var crashReportFileNames: [String] {
        #if os(tvOS)
            return ["CrashReport-SFT-Extension.log", "CrashReport-SFT.log"]
        #elseif os(macOS)
            return ["CrashReport-SFM-Extension.log", "CrashReport-SFM.log"]
        #else
            return ["CrashReport-SFI-Extension.log", "CrashReport-SFI.log"]
        #endif
    }

    private nonisolated func loadContent() async {
        var sections: [String] = []
        if let serviceError = FilePath.readServiceError(clearAfterRead: false) {
            sections.append("=== Service Error ===\n" + serviceError)
        }
        for fileName in Self.crashReportFileNames {
            let fileURL = FilePath.workingDirectory.appendingPathComponent(fileName)
            if let text = FilePath.readFileTail(at: fileURL, maxBytes: 64 * 1024) {
                let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty {
                    sections.append("=== \(fileName) ===\n" + trimmed)
                }
            }
        }
        let crashReportsDir = FilePath.workingDirectory.appendingPathComponent("crash_reports", isDirectory: true)
        if let entries = try? FileManager.default.contentsOfDirectory(
            at: crashReportsDir,
            includingPropertiesForKeys: [.isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) {
            let sortedEntries = entries.sorted { $0.lastPathComponent > $1.lastPathComponent }.prefix(5)
            for entry in sortedEntries {
                let goLogURL = entry.appendingPathComponent("go.log")
                if let text = FilePath.readFileTail(at: goLogURL, maxBytes: 64 * 1024) {
                    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmed.isEmpty {
                        sections.append("=== crash_reports/\(entry.lastPathComponent)/go.log ===\n" + trimmed)
                    }
                }
            }
        }
        for legacyName in ["stderr.log", "stderr.log.old"] {
            let legacyURL = FilePath.cacheDirectory.appendingPathComponent(legacyName)
            if let text = FilePath.readFileTail(at: legacyURL, maxBytes: 64 * 1024) {
                let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty {
                    sections.append("=== \(legacyName) ===\n" + trimmed)
                }
            }
        }
        var content = sections.joined(separator: "\n\n")
        if !content.isEmpty {
            var systemInfo = utsname()
            uname(&systemInfo)
            let machineMirror = Mirror(reflecting: systemInfo.machine)
            let machineName = machineMirror.children.reduce("") { identifier, element in
                guard let value = element.value as? Int8, value != 0 else { return identifier }
                return identifier + String(UnicodeScalar(UInt8(value)))
            }
            var deviceInfo = String(localized: "Machine: ") + machineName + "\n"
            #if os(iOS)
                await deviceInfo += String(localized: "System: ") + (UIDevice.current.systemName) + " " + (UIDevice.current.systemVersion) + "\n"
            #elseif os(macOS)
                deviceInfo += String(localized: "System: ") + "macOS " + ProcessInfo().operatingSystemVersionString + "\n"
            #endif
            content = deviceInfo + "\n" + content
        }
        if !content.isEmpty, content.contains("\u{001B}"), let regex = Self.ansiEscapeRegex {
            let range = NSRange(content.startIndex..., in: content)
            content = regex.stringByReplacingMatches(in: content, options: [], range: range, withTemplate: "")
        }
        let splitLines = content.isEmpty ? [] : content.components(separatedBy: .newlines)
        await MainActor.run { [splitLines] in
            self.lines = splitLines
            isLoading = false
        }
    }

    private nonisolated func deleteContent() async {
        FilePath.clearServiceError()
        for fileName in Self.crashReportFileNames {
            try? FileManager.default.removeItem(at: FilePath.workingDirectory.appendingPathComponent(fileName))
        }
        try? FileManager.default.removeItem(at: FilePath.workingDirectory.appendingPathComponent("crash_reports", isDirectory: true))
        try? FileManager.default.removeItem(at: FilePath.cacheDirectory.appendingPathComponent("stderr.log"))
        try? FileManager.default.removeItem(at: FilePath.cacheDirectory.appendingPathComponent("stderr.log.old"))
        await MainActor.run {
            dismiss()
            isLoading = true
        }
    }
}
