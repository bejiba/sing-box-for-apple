import Libbox
import Library
import SwiftUI

@MainActor
public struct GroupView: View {
    @Binding private var group: OutboundGroup
    @State private var geometryWidth: CGFloat = 300
    @State private var alert: Alert?
    @State private var iconIsScaledDown = false

    public init(_ group: Binding<OutboundGroup>) {
        _group = group
    }

    private var title: some View {
        HStack(spacing: 8) {
            if !group.icon.isEmpty {
                GroupIconView(icon: group.icon, size: 28)
            }

            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(group.tag)
                    .font(.title3)
                    .fontWeight(.bold)
                    .multilineTextAlignment(.leading)

                Text(group.displayType)
                    .font(.callout)
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.leading)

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

            Button {
                toggleExpand()
            } label: {
                Text("\(group.items.count)")
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(.primary)
                    .monospacedDigit()
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.gray.opacity(0.35))
                    .cornerRadius(5)
            }
            .buttonStyle(.plain)

            Button {
                toggleExpand()
            } label: {
                Image(systemName: group.isExpand ? "arrow.up" : "arrow.down")
                    .font(.body.weight(.semibold))
                    .foregroundColor(.accentColor)
                    .padding(4)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Button {
                triggerURLTest()
            } label: {
                Image(systemName: "bolt.fill")
                    .font(.body.weight(.semibold))
                    .foregroundColor(.accentColor)
                    .scaleEffect(iconIsScaledDown ? 0.85 : 1.0)
                    .animation(.easeInOut(duration: 0.15), value: iconIsScaledDown)
                    .padding(4)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Spacer()
        }
        .alertBinding($alert)
        .padding([.top, .bottom], 8)
    }

    private func toggleExpand() {
        group.isExpand = !group.isExpand
        let tag = group.tag
        let expanded = group.isExpand
        Task {
            await setGroupExpand(tag: tag, isExpand: expanded)
        }
    }

    private func triggerURLTest() {
        let tag = group.tag
        Task {
            await doURLTest(tag: tag)
        }
        withAnimation {
            iconIsScaledDown = true
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) {
            withAnimation {
                iconIsScaledDown = false
            }
        }
    }

    public var body: some View {
        Section {
            if group.isExpand {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()),
                                         count: explandColumnCount()))
                {
                    ForEach(group.items, id: \.tag) { it in
                        GroupItemView($group, it)
                    }
                }
            } else {
                VStack(spacing: 20) {
                    ForEach(Array(itemGroups.enumerated()), id: \.offset) { items in
                        HStack(spacing: 20) {
                            ForEach(items.element, id: \.tag) { it in
                                ZStack {
                                    Circle()
                                        .fill(it.delayColor)
                                        .frame(width: 25, height: 25)
                                    if it.tag == group.selected {
                                        Circle()
                                            .fill(Color.white)
                                        #if !os(tvOS)
                                            .frame(width: 15, height: 15)
                                        #else
                                            .frame(width: 15, height: 15)
                                        #endif
                                    }
                                }
                                #if !os(tvOS)
                                .frame(width: 10, height: 10)
                                #else
                                .frame(width: 30, height: 30)
                                #endif
                            }
                        }.frame(maxWidth: .infinity, alignment: .topLeading)
                    }
                }
                .padding(EdgeInsets(top: 10, leading: 10, bottom: 10, trailing: 10))
            }
        } header: {
            title
                .frame(maxWidth: .infinity, alignment: .topLeading)
        }
        .background {
            GeometryReader { geometry in
                Rectangle()
                    .fill(.clear)
                    .frame(height: 1)
                    .onChangeCompat(of: geometry.size.width) { newValue in
                        geometryWidth = newValue
                    }
                    .onAppear {
                        geometryWidth = geometry.size.width
                    }
            }.padding()
        }
    }

    private var itemGroups: [[OutboundGroupItem]] {
        let count: Int
        #if os(tvOS)
            count = Int(Int(geometryWidth) / 40)
        #else
            count = Int(Int(geometryWidth) / 28)
        #endif
        if count == 0 {
            return [group.items]
        } else {
            return group.items.chunked(
                into: count
            )
        }
    }

    private func explandColumnCount() -> Int {
        let standardCount = Int(Int(geometryWidth) / 180)
        #if os(iOS)
            return standardCount < 2 ? 2 : standardCount
        #elseif os(tvOS)
            return 4
        #else
            return standardCount < 1 ? 1 : standardCount
        #endif
    }

    private nonisolated func doURLTest(tag: String) async {
        do {
            guard let client = newStandaloneCommandClient() else {
                return
            }
            try client.urlTest(tag)
        } catch {
            await MainActor.run {
                alert = Alert(error)
            }
        }
    }

    private nonisolated func setGroupExpand(tag: String, isExpand: Bool) async {
        do {
            guard let client = newStandaloneCommandClient() else {
                return
            }
            try client.setGroupExpand(tag, isExpand)
        } catch {
            await MainActor.run {
                alert = Alert(error)
            }
        }
    }
}

struct GroupIconView: View {
    let icon: String
    var size: CGFloat = 28
    var fallbackSymbol: String?

    var body: some View {
        if !icon.isEmpty {
            if let iconURL = URL(string: icon), icon.lowercased().hasPrefix("http") {
                AsyncImage(url: iconURL) { image in
                    image.resizable()
                        .aspectRatio(contentMode: .fit)
                } placeholder: {
                    ProgressView()
                }
                .frame(width: size, height: size)
            } else {
                Text(icon)
                    .font(.system(size: size * 0.78))
                    .frame(width: size, height: size)
            }
        } else if let fallbackSymbol {
            Image(systemName: fallbackSymbol)
                .font(.system(size: size * 0.65, weight: .semibold))
                .foregroundColor(.accentColor)
                .frame(width: size, height: size)
        }
    }
}

private extension Array {
    func chunked(into size: Int) -> [[Element]] {
        stride(from: 0, to: count, by: size).map {
            Array(self[$0 ..< Swift.min($0 + size, count)])
        }
    }
}
