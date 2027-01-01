import Libbox
import Library
import NetworkExtension
import SwiftUI

public struct LogView: View {
    @Environment(\.selection) private var selection
    @EnvironmentObject private var environments: ExtensionEnvironments

    public init() {}

    public var body: some View {
        LogView0().environmentObject(environments.logClient)
    }

    private struct LogView0: View {
        private enum LogLevelFilter: Int32, CaseIterable, Identifiable {
            case all = -1
            case error = 2
            case warn = 3
            case info = 4
            case debug = 5

            var id: Self { self }

            var title: String {
                switch self {
                case .all: return String(localized: "All")
                case .error: return String(localized: "Error")
                case .warn: return String(localized: "Warn")
                case .info: return String(localized: "Info")
                case .debug: return String(localized: "Debug")
                }
            }
        }

        @Environment(\.scenePhase) private var scenePhase
        @EnvironmentObject private var environments: ExtensionEnvironments
        @EnvironmentObject private var logClient: Library.CommandClient
        @State private var searchText = ""
        @State private var levelFilter: LogLevelFilter = .all
        @State private var pauseAutoScroll = false
        @State private var lastServiceError: String?
        @State private var isRetainingLog = false
        @State private var cachedFilteredLogs: [LogLineItem] = []
        private let logFont = Font.system(.caption2, design: .monospaced)

        private struct LogRevision: Equatable {
            let count: Int
            let firstID: UInt64?
            let lastID: UInt64?
        }

        private var logRevision: LogRevision {
            LogRevision(
                count: logClient.logList.count,
                firstID: logClient.logList.first?.id,
                lastID: logClient.logList.last?.id
            )
        }

        private func acquireLogIfNeeded() {
            guard !ApplicationLibrary.inPreview, !isRetainingLog else { return }
            isRetainingLog = true
            environments.retainLog()
        }

        private func releaseLogIfHeld() {
            guard isRetainingLog else { return }
            isRetainingLog = false
            environments.releaseLog()
        }

        private func recomputeFilteredLogs() {
            let trimmed = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
            if levelFilter == .all && trimmed.isEmpty {
                cachedFilteredLogs = logClient.logList
                return
            }
            cachedFilteredLogs = logClient.logList.filter { item in
                if levelFilter != .all {
                    if levelFilter == .error {
                        if item.level > 2 { return false }
                    } else if item.level != levelFilter.rawValue {
                        return false
                    }
                }
                if !trimmed.isEmpty {
                    return item.text.localizedCaseInsensitiveContains(trimmed)
                }
                return true
            }
        }

        var body: some View {
            logContent
                #if !os(tvOS)
                .searchable(text: $searchText)
                .toolbar {
                    ToolbarItemGroup {
                        Picker("Level", selection: $levelFilter) {
                            ForEach(LogLevelFilter.allCases) { level in
                                Text(level.title).tag(level)
                            }
                        }

                        Button {
                            pauseAutoScroll.toggle()
                        } label: {
                            Label(
                                pauseAutoScroll ? "Resume Scroll" : "Pause Scroll",
                                systemImage: pauseAutoScroll ? "play.fill" : "pause.fill"
                            )
                        }

                        Button(role: .destructive) {
                            logClient.clearLocalLogs()
                            Task.detached(priority: .utility) {
                                try? newStandaloneCommandClient()?.clearLogs()
                            }
                        } label: {
                            Label("Clear", systemImage: "trash")
                        }
                    }
                }
                #endif
                .onAppear {
                    if !ApplicationLibrary.inPreview {
                        recomputeFilteredLogs()
                        if scenePhase != .background {
                            acquireLogIfNeeded()
                        }
                        refreshServiceErrorAsync()
                    }
                }
                .onChangeCompat(of: logRevision) { _ in
                    if !ApplicationLibrary.inPreview {
                        recomputeFilteredLogs()
                    }
                }
                .onChangeCompat(of: searchText) { _ in
                    if !ApplicationLibrary.inPreview {
                        recomputeFilteredLogs()
                    }
                }
                .onChangeCompat(of: levelFilter) { _ in
                    if !ApplicationLibrary.inPreview {
                        recomputeFilteredLogs()
                    }
                }
                .onDisappear {
                    releaseLogIfHeld()
                }
                .onChangeCompat(of: scenePhase) { newPhase in
                    guard !ApplicationLibrary.inPreview else { return }
                    if newPhase == .active {
                        acquireLogIfNeeded()
                    } else if newPhase == .background {
                        releaseLogIfHeld()
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: NSNotification.Name.NEVPNStatusDidChange)) { _ in
                    if !ApplicationLibrary.inPreview {
                        DispatchQueue.main.async {
                            if isRetainingLog {
                                environments.connectLog()
                            }
                            refreshServiceErrorAsync()
                        }
                    }
                }
        }

        private func refreshServiceErrorAsync() {
            Task.detached(priority: .utility) {
                let message = FilePath.readServiceError(clearAfterRead: false)
                await MainActor.run {
                    lastServiceError = message
                }
            }
        }

        @ViewBuilder
        private var logContent: some View {
            if ApplicationLibrary.inPreview {
                let previewLogs = [
                    "(packet-tunnel) log server started",
                    "INFO[0000] router: loaded geoip database: 250 codes",
                    "INFO[0000] router: loaded geosite database: 1400 codes",
                    "INFO[0000] router: updated default interface en0, index 11",
                    "inbound/tun[0]: started at utun3",
                    "sing-box started (1.666s)",
                ]
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(Array(previewLogs.enumerated()), id: \.offset) { it in
                            Text(it.element)
                                .font(logFont)
                            #if os(tvOS)
                                .focusable()
                            #endif
                            Spacer(minLength: 8)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .padding()
                }
                #if os(tvOS)
                .focusEffectDisabled()
                .focusSection()
                #endif
            } else if cachedFilteredLogs.isEmpty {
                VStack(spacing: 12) {
                    if logClient.isConnected {
                        Text(logClient.logList.isEmpty ? "Empty logs" : "No matching logs")
                    } else {
                        Text("Service not started")
                        if let lastServiceError, !lastServiceError.isEmpty {
                            Text(lastServiceError)
                                .font(logFont)
                                .foregroundColor(.red)
                                .multilineTextAlignment(.leading)
                                .padding()
                        }
                    }
                }
                .padding()
            } else {
                ScrollViewReader { reader in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 0) {
                            ForEach(cachedFilteredLogs) { item in
                                Text(item.text)
                                    .font(logFont)
                                    .padding(.bottom, 8)
                                    .id(item.id)
                                #if os(tvOS)
                                    .focusable()
                                #endif
                            }
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .padding()
                    }
                    #if os(tvOS)
                    .focusEffectDisabled()
                    .focusSection()
                    #endif
                    .onChangeCompat(of: cachedFilteredLogs.last?.id) { latestID in
                        guard !pauseAutoScroll, let latestID else { return }
                        withAnimation {
                            reader.scrollTo(latestID)
                        }
                    }
                    .onAppear {
                        guard !pauseAutoScroll, let latestID = cachedFilteredLogs.last?.id else { return }
                        reader.scrollTo(latestID)
                    }
                }
            }
        }
    }
}
