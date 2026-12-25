import Libbox
import Library
import SwiftUI
#if os(iOS)
    import UIKit
#elseif os(macOS)
    import AppKit
#endif

@MainActor
public struct GroupListView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var isLoading = true
    @StateObject private var commandClient = CommandClient(.groups)
    @State private var groups: [OutboundGroup] = []
    @State private var subnetTags: Set<String> = []
    @State private var groupIcons: [String: String] = [:]
    @State private var activeProfileID: Int64 = -1

    @State private var isCardView = false
    @State private var expandedCardTag: String?
    @State private var alert: Alert?

    public init() {}

    private var listBackgroundColor: Color {
        #if os(iOS)
            return Color(uiColor: .systemGroupedBackground)
        #elseif os(macOS)
            return Color(nsColor: .windowBackgroundColor)
        #else
            return Color.clear
        #endif
    }

    public var body: some View {
        ZStack {
            Group {
                if isLoading {
                    ProgressView()
                } else if !groups.isEmpty {
                    ScrollView {
                        if isCardView {
                            cardGridContent
                                .padding(16)
                        } else {
                            VStack {
                                ForEach($groups) { $group in
                                    GroupView($group)
                                }
                            }
                            .padding()
                        }
                    }
                    #if os(iOS)
                    .background(listBackgroundColor)
                    #endif
                } else {
                    Text("Empty groups")
                        .foregroundColor(.secondary)
                }
            }

            if isCardView,
               let activeTag = expandedCardTag,
               let index = groups.firstIndex(where: { $0.tag == activeTag })
            {
                GroupFloatingCardOverlay(
                    group: $groups[index],
                    onDismiss: {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.86)) {
                            expandedCardTag = nil
                        }
                    },
                    onError: { err in
                        alert = Alert(err)
                    }
                )
                .zIndex(10)
            }
        }
        #if os(iOS) || os(macOS)
        .toolbar {
            ToolbarItemGroup(placement: .automatic) {
                Button {
                    let nextValue = !isCardView
                    withAnimation(.easeInOut(duration: 0.2)) {
                        isCardView = nextValue
                        if !nextValue {
                            expandedCardTag = nil
                        }
                    }
                    Task {
                        await SharedPreferences.groupCardViewEnabled.set(nextValue)
                    }
                } label: {
                    Image(systemName: isCardView ? "list.bullet" : "square.grid.2x2")
                }
                .accessibilityLabel(isCardView ? String(localized: "List View") : String(localized: "Card View"))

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
        .alertBinding($alert)
        .onAppear {
            loadViewPreference()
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
        .onReceive(commandClient.$groups) { groups in
            if let groups {
                setGroups(groups)
            }
        }
    }

    // MARK: - Card Grid

    private var cardColumns: [GridItem] {
        #if os(iOS)
            return [
                GridItem(.flexible(), spacing: 12),
                GridItem(.flexible(), spacing: 12),
            ]
        #else
            return [
                GridItem(.adaptive(minimum: 170), spacing: 12),
            ]
        #endif
    }

    private var cardGridContent: some View {
        LazyVGrid(columns: cardColumns, spacing: 12) {
            ForEach(groups) { group in
                GroupCardTile(
                    group: group,
                    onTap: {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.86)) {
                            expandedCardTag = group.tag
                        }
                    },
                    onURLTest: {
                        Task {
                            await triggerURLTest(tag: group.tag)
                        }
                    }
                )
            }
        }
    }

    // MARK: - Data & Actions

    private func loadViewPreference() {
        Task {
            let enabled = await SharedPreferences.groupCardViewEnabled.get()
            await MainActor.run {
                isCardView = enabled
            }
        }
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
        var nextGroups = [OutboundGroup]()
        for goGroup in goGroups {
            var items = [OutboundGroupItem]()
            let itemIterator = goGroup.getItems()!
            while itemIterator.hasNext() {
                let goItem = itemIterator.next()!
                items.append(OutboundGroupItem(
                    tag: goItem.tag,
                    type: goItem.type,
                    urlTestTime: Date(timeIntervalSince1970: Double(goItem.urlTestTime)),
                    urlTestDelay: UInt16(goItem.urlTestDelay)
                ))
            }
            nextGroups.append(OutboundGroup(
                tag: goGroup.tag,
                type: goGroup.type,
                icon: groupIcons[goGroup.tag] ?? "",
                selected: goGroup.selected,
                selectable: goGroup.selectable,
                isExpand: goGroup.isExpand,
                items: items,
                isSubnetGroup: subnetTags.contains(goGroup.tag)
            ))
        }
        groups = nextGroups
        isLoading = false
        if let expandedCardTag, !nextGroups.contains(where: { $0.tag == expandedCardTag }) {
            self.expandedCardTag = nil
        }
    }

    private func refreshSubnetTags() {
        Task {
            let profileID = Int64(await SharedPreferences.selectedProfileID.get())
            let tags = SubnetPolicyStore.shared.enabledGroupTags(for: profileID)
            let meta = SurgeStyleStore.shared.groupMetadata(for: profileID)
            var icons: [String: String] = [:]
            for (tag, item) in meta where !item.icon.isEmpty {
                icons[tag] = item.icon
            }
            await MainActor.run {
                activeProfileID = profileID
                subnetTags = tags
                groupIcons = icons
                if !groups.isEmpty {
                    groups = groups.map { existing in
                        var copy = existing
                        copy = OutboundGroup(
                            tag: existing.tag,
                            type: existing.type,
                            icon: icons[existing.tag] ?? "",
                            selected: existing.selected,
                            selectable: existing.selectable,
                            isExpand: existing.isExpand,
                            items: existing.items,
                            isSubnetGroup: tags.contains(existing.tag)
                        )
                        return copy
                    }
                }
            }
        }
    }

    private nonisolated func triggerURLTest(tag: String) async {
        do {
            try await LibboxNewStandaloneCommandClient()?.urlTest(tag)
        } catch {
            await MainActor.run {
                alert = Alert(error)
            }
        }
    }
}

// MARK: - Single Card Tile (Surge Style)

@MainActor
private struct GroupCardTile: View {
    let group: OutboundGroup
    let onTap: () -> Void
    let onURLTest: () -> Void

    @State private var isTestingScale = false

    private var selectedItem: OutboundGroupItem? {
        group.items.first(where: { $0.tag == group.selected })
    }

    private var cardBackground: Color {
        #if os(iOS)
            return Color(uiColor: .secondarySystemGroupedBackground)
        #elseif os(macOS)
            return Color(nsColor: .controlBackgroundColor)
        #else
            return Color.gray.opacity(0.2)
        #endif
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 8) {
                GroupIconView(
                    icon: group.icon,
                    size: 28,
                    fallbackSymbol: group.isSubnetGroup ? "wifi.router" : "square.grid.2x2.fill"
                )

                Spacer(minLength: 4)

                Button {
                    onURLTest()
                    withAnimation {
                        isTestingScale = true
                    }
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.14) {
                        withAnimation {
                            isTestingScale = false
                        }
                    }
                } label: {
                    Image(systemName: "bolt.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.accentColor)
                        .scaleEffect(isTestingScale ? 0.82 : 1.0)
                        .padding(6)
                        .background(Color.accentColor.opacity(0.12))
                        .clipShape(Circle())
                }
                .buttonStyle(.plain)
            }

            VStack(alignment: .leading, spacing: 4) {
                Text(group.tag)
                    .font(.headline)
                    .foregroundColor(.primary)
                    .lineLimit(1)

                HStack(spacing: 5) {
                    Text(group.displayType)
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .lineLimit(1)

                    Text("\(group.items.count)")
                        .font(.caption2.weight(.semibold))
                        .foregroundColor(.secondary)
                        .monospacedDigit()
                        .padding(.horizontal, 5)
                        .padding(.vertical, 1)
                        .background(Color.secondary.opacity(0.16))
                        .cornerRadius(4)

                    if group.isSubnetGroup {
                        Text("Subnet")
                            .font(.caption2.weight(.semibold))
                            .foregroundColor(.accentColor)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Color.accentColor.opacity(0.14))
                            .cornerRadius(4)
                    }
                }
            }

            Divider()

            HStack(spacing: 6) {
                Text(group.selected.isEmpty ? "-" : group.selected)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(.primary)
                    .lineLimit(1)

                Spacer(minLength: 4)

                if let selectedItem, selectedItem.urlTestDelay > 0 {
                    Text(selectedItem.delayString)
                        .font(.caption.weight(.semibold))
                        .foregroundColor(selectedItem.delayColor)
                        .monospacedDigit()
                }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(cardBackground)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Color.primary.opacity(0.06), lineWidth: 1)
        )
        .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .onTapGesture {
            onTap()
        }
    }
}

// MARK: - Floating Expanded Card Modal Overlay

@MainActor
private struct GroupFloatingCardOverlay: View {
    @Binding var group: OutboundGroup
    let onDismiss: () -> Void
    let onError: (Error) -> Void

    @State private var isTestingScale = false

    private var modalBackground: Color {
        #if os(iOS)
            return Color(uiColor: .systemGroupedBackground)
        #elseif os(macOS)
            return Color(nsColor: .windowBackgroundColor)
        #else
            return Color.black.opacity(0.92)
        #endif
    }

    private var itemColumns: [GridItem] {
        #if os(tvOS)
            return [
                GridItem(.flexible(), spacing: 10),
                GridItem(.flexible(), spacing: 10),
                GridItem(.flexible(), spacing: 10),
            ]
        #else
            return [
                GridItem(.flexible(), spacing: 10),
                GridItem(.flexible(), spacing: 10),
            ]
        #endif
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.opacity(0.38)
                    .ignoresSafeArea()
                    .onTapGesture {
                        onDismiss()
                    }

                VStack(spacing: 0) {
                    // Header
                    HStack(spacing: 10) {
                        if !group.icon.isEmpty {
                            GroupIconView(icon: group.icon, size: 30)
                        }

                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text(group.tag)
                                    .font(.headline.weight(.bold))
                                    .foregroundColor(.primary)
                                    .lineLimit(1)

                                if group.isSubnetGroup {
                                    Text("Subnet")
                                        .font(.caption2.weight(.semibold))
                                        .foregroundColor(.accentColor)
                                        .padding(.horizontal, 5)
                                        .padding(.vertical, 1)
                                        .background(Color.accentColor.opacity(0.14))
                                        .cornerRadius(4)
                                }
                            }

                            HStack(spacing: 6) {
                                Text(group.displayType)
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                                Text("·")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                                Text("\(group.items.count)")
                                    .font(.caption.weight(.semibold))
                                    .foregroundColor(.secondary)
                                    .monospacedDigit()
                            }
                        }

                        Spacer()

                        Button {
                            triggerTest()
                        } label: {
                            Image(systemName: "bolt.fill")
                                .font(.body.weight(.semibold))
                                .foregroundColor(.accentColor)
                                .scaleEffect(isTestingScale ? 0.82 : 1.0)
                                .padding(8)
                                .background(Color.accentColor.opacity(0.14))
                                .clipShape(Circle())
                        }
                        .buttonStyle(.plain)

                        Button {
                            onDismiss()
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.title2)
                                .foregroundColor(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 14)

                    Divider()

                    // Scrollable Outbound Items
                    ScrollView {
                        LazyVGrid(columns: itemColumns, spacing: 10) {
                            ForEach(group.items, id: \.tag) { item in
                                GroupItemView($group, item)
                            }
                        }
                        .padding(14)
                    }
                    .frame(maxHeight: max(220, geo.size.height * 0.62))
                }
                .frame(maxWidth: min(geo.size.width - 28, 520))
                .background(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(modalBackground)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .stroke(Color.primary.opacity(0.08), lineWidth: 1)
                )
                .shadow(color: Color.black.opacity(0.22), radius: 22, x: 0, y: 10)
                .padding(.horizontal, 14)
                .transition(.scale(scale: 0.94).combined(with: .opacity))
            }
        }
    }

    private func triggerTest() {
        let tag = group.tag
        Task {
            do {
                try await LibboxNewStandaloneCommandClient()?.urlTest(tag)
            } catch {
                await MainActor.run {
                    onError(error)
                }
            }
        }
        withAnimation {
            isTestingScale = true
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.14) {
            withAnimation {
                isTestingScale = false
            }
        }
    }
}
