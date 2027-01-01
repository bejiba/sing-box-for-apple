import Libbox
import Library
import SwiftUI

@MainActor
public struct ConnectionListView: View {
    private let initialStateFilter: ConnectionStateFilter?
    private let ownsClient: Bool
    @Environment(\.scenePhase) private var scenePhase
    @State private var isLoading = true
    @StateObject private var commandClient: Library.CommandClient
    @State private var connections: [Connection] = []
    @State private var displayedConnections: [Connection] = []
    @State private var selection: ConnectionListPage = .active
    @State private var searchText = ""
    @State private var alert: Alert?

    public init(initialStateFilter: ConnectionStateFilter? = nil, sharedClient: Library.CommandClient? = nil) {
        self.initialStateFilter = initialStateFilter
        if let sharedClient {
            ownsClient = false
            _commandClient = StateObject(wrappedValue: sharedClient)
        } else {
            ownsClient = true
            _commandClient = StateObject(wrappedValue: Library.CommandClient(.connections, initialStateFilter: initialStateFilter, connectionsDetailActive: true))
        }
    }
    public var body: some View {
        VStack {
            if isLoading {
                Text("Loading...")
            } else {
                if displayedConnections.isEmpty {
                    Text("Empty connections")
                } else {
                    ScrollView {
                        LazyVGrid(columns: [GridItem(.flexible())], alignment: .leading) {
                            ForEach(displayedConnections, id: \.id) { it in
                                ConnectionView(it)
                            }
                        }
                    }
                    .padding()
                }
            }
        }
        .toolbar {
            ToolbarItem {
                Menu {
                    Picker("State", selection: $commandClient.connectionStateFilter) {
                        ForEach(ConnectionStateFilter.allCases) { state in
                            Text(state.name)
                        }
                    }

                    Picker("Sort By", selection: $commandClient.connectionSort) {
                        ForEach(ConnectionSort.allCases, id: \.self) { sortBy in
                            Text(sortBy.name)
                        }
                    }

                    Button("Close All Connections", role: .destructive) {
                        do {
                            guard let client = newStandaloneCommandClient() else {
                                return
                            }
                            try client.closeConnections()
                        } catch {
                            alert = Alert(error)
                        }
                    }
                } label: {
                    Label("Filter", systemImage: "line.3.horizontal.circle")
                }
            }
        }
        .searchable(text: $searchText)
        .alertBinding($alert)
        .onAppear {
            commandClient.setConnectionsDetailActive(true)
            connect()
        }
        .onDisappear {
            commandClient.setConnectionsDetailActive(false)
            if ownsClient {
                commandClient.disconnect()
            }
        }
        .onChangeCompat(of: scenePhase) { newValue in
            if newValue == .active {
                commandClient.setConnectionsDetailActive(true)
                commandClient.connect()
            } else {
                commandClient.setConnectionsDetailActive(false)
                if ownsClient {
                    commandClient.disconnect()
                }
            }
        }
        .onChangeCompat(of: searchText) { _ in
            updateDisplayedConnections()
        }
        .onChangeCompat(of: commandClient.connectionStateFilter) { it in
            commandClient.filterConnectionsNow()
            if initialStateFilter == nil {
                Task {
                    await SharedPreferences.connectionStateFilter.set(it.rawValue)
                }
            }
        }
        .onChangeCompat(of: commandClient.connectionSort) { it in
            commandClient.filterConnectionsNow()
            Task {
                await SharedPreferences.connectionSort.set(it.rawValue)
            }
        }
        .onReceive(commandClient.$connections, perform: { connections in
            if let connections {
                self.connections = convertConnections(connections)
                updateDisplayedConnections()
                isLoading = false
            }
        })
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
        #if os(iOS)
            .background(Color(uiColor: .systemGroupedBackground))
        #endif
    }

    private var backgroundColor: Color {
        #if os(iOS)
            return Color(uiColor: .secondarySystemGroupedBackground)
        #elseif os(macOS)
            return Color(nsColor: .textBackgroundColor)
        #elseif os(tvOS)
            return Color(uiColor: .black)
        #endif
    }

    private func connect() {
        if ApplicationLibrary.inPreview {
            isLoading = false
        } else {
            commandClient.connect()
        }
    }

    private func updateDisplayedConnections() {
        if searchText.isEmpty {
            displayedConnections = connections
        } else {
            displayedConnections = connections.filter { $0.performSearch(searchText) }
        }
    }

    private func convertConnections(_ goConnections: [Libbox.Connection]) -> [Connection] {
        var connections = [Connection]()
        for goConnection in goConnections {
            if goConnection.outboundType == "dns" {
                continue
            }
            var closedAt: Date?
            if goConnection.closedAt > 0 {
                closedAt = Date(timeIntervalSince1970: Double(goConnection.closedAt) / 1000)
            }
            connections.append(Connection(
                id: goConnection.id,
                inbound: goConnection.inbound,
                inboundType: goConnection.inboundType,
                ipVersion: goConnection.ipVersion,
                network: goConnection.network,
                source: goConnection.source,
                destination: goConnection.destination,
                domain: goConnection.domain,
                displayDestination: goConnection.displayDestination,
                protocolName: goConnection.protocol,
                user: goConnection.user,
                fromOutbound: goConnection.fromOutbound,
                createdAt: Date(timeIntervalSince1970: Double(goConnection.createdAt) / 1000),
                closedAt: closedAt,
                upload: goConnection.uplink,
                download: goConnection.downlink,
                uploadTotal: goConnection.uplinkTotal,
                downloadTotal: goConnection.downlinkTotal,
                rule: goConnection.rule,
                outbound: goConnection.outbound,
                outboundType: goConnection.outboundType,
                chain: goConnection.chain
            ))
        }
        return connections
    }
}
