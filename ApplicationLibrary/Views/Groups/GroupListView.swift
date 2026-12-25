import Libbox
import Library
import SwiftUI

public struct GroupListView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var isLoading = true
    @StateObject private var commandClient = CommandClient(.groups)
    @State private var groups: [OutboundGroup] = []
    @State private var subnetTags: Set<String> = []
    @State private var activeProfileID: Int64 = -1

    public init() {}
    public var body: some View {
        VStack {
            if isLoading {
                Text("Loading...")
            } else if !groups.isEmpty {
                ScrollView {
                    VStack {
                        ForEach(groups, id: \.hashValue) { it in
                            GroupView(it)
                        }
                    }.padding()
                }
            } else {
                Text("Empty groups")
                    .foregroundColor(.secondary)
            }
        }
        #if os(iOS) || os(macOS)
        .toolbar {
            ToolbarItem(placement: .automatic) {
                if activeProfileID >= 0 {
                    NavigationLink {
                        SubnetGroupListView(profileID: activeProfileID)
                    } label: {
                        Label("Subnet", systemImage: "wifi.router")
                    }
                }
            }
        }
        #endif
        .onAppear {
            refreshSubnetTags()
            connect()
        }
        .onDisappear {
            commandClient.disconnect()
        }
        .onChangeCompat(of: scenePhase) { newValue in
            if newValue == .active {
                refreshSubnetTags()
                commandClient.connect()
            } else {
                commandClient.disconnect()
            }
        }
        .onReceive(commandClient.$groups, perform: { groups in
            if let groups {
                setGroups(groups)
            }
        })
    }

    private func connect() {
        if ApplicationLibrary.inPreview {
            groups = [
                OutboundGroup(tag: "新加坡", type: "selector", icon: "https://raw.githubusercontent.com/Orz-3/mini/master/Color/SG.png",
                              selected: "server", selectable: true, isExpand: true, items: [
                    OutboundGroupItem(tag: "server", type: "Shadowsocks", urlTestTime: .now, urlTestDelay: 12),
                    OutboundGroupItem(tag: "server2", type: "WireGuard", urlTestTime: .now, urlTestDelay: 34),
                    OutboundGroupItem(tag: "auto", type: "URLTest", urlTestTime: .now, urlTestDelay: 100),
                ]),
                OutboundGroup(tag: "group2", type: "urltest", icon: "https://raw.githubusercontent.com/Orz-3/mini/master/Color/US.png", selected: "client1", selectable: true, isExpand: false, items:
                    (0 ..< 100).map { index in
                        OutboundGroupItem(tag: "client\(index)", type: "Shadowsocks", urlTestTime: .now, urlTestDelay: UInt16(100 + index * 10))
                    }),
            ]
            isLoading = false
        } else {
            commandClient.connect()
        }
    }

    private func setGroups(_ goGroups: [LibboxOutboundGroup]) {
        var groups = [OutboundGroup]()
        for goGroup in goGroups {
            var items = [OutboundGroupItem]()
            let itemIterator = goGroup.getItems()!
            while itemIterator.hasNext() {
                let goItem = itemIterator.next()!
                items.append(OutboundGroupItem(tag: goItem.tag, type: goItem.type, urlTestTime: Date(timeIntervalSince1970: Double(goItem.urlTestTime)), urlTestDelay: UInt16(goItem.urlTestDelay)))
            }
            groups.append(OutboundGroup(tag: goGroup.tag, type: goGroup.type, icon: "", selected: goGroup.selected,
                                        selectable: goGroup.selectable, isExpand: goGroup.isExpand, items: items,
                                        isSubnetGroup: subnetTags.contains(goGroup.tag)))
        }
        self.groups = groups
        isLoading = false
    }

    private func refreshSubnetTags() {
        Task {
            let profileID = Int64(await SharedPreferences.selectedProfileID.get())
            let tags = SubnetPolicyStore.shared.enabledGroupTags(for: profileID)
            await MainActor.run {
                activeProfileID = profileID
                subnetTags = tags
            }
        }
    }
}
