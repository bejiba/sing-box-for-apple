#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI

    @MainActor
    public struct ProfileSwitcherSheet: View {
        @Environment(\.dismiss) private var dismiss
        @EnvironmentObject private var environments: ExtensionEnvironments

        @Binding private var profileList: [ProfilePreview]
        @Binding private var selectedProfileID: Int64
        private let onSelectProfile: (Int64) -> Void

        private let relativeFormatter: RelativeDateTimeFormatter = {
            let f = RelativeDateTimeFormatter()
            f.unitsStyle = .short
            return f
        }()

        public init(
            profileList: Binding<[ProfilePreview]>,
            selectedProfileID: Binding<Int64>,
            onSelectProfile: @escaping (Int64) -> Void
        ) {
            _profileList = profileList
            _selectedProfileID = selectedProfileID
            self.onSelectProfile = onSelectProfile
        }

        private var selectedProfile: ProfilePreview? {
            profileList.first(where: { $0.id == selectedProfileID }) ?? profileList.first
        }

        public var body: some View {
            NavigationStackCompat {
                Form {
                    Section {
                        if profileList.isEmpty {
                            Text("Empty profiles")
                                .foregroundColor(.secondary)
                        } else {
                            ForEach(profileList, id: \.id) { item in
                                Button {
                                    selectedProfileID = item.id
                                    onSelectProfile(item.id)
                                    dismiss()
                                } label: {
                                    HStack {
                                        VStack(alignment: .leading, spacing: 3) {
                                            Text(item.name)
                                                .font(.body)
                                                .foregroundColor(.primary)
                                            Text(lastEditedText(for: item))
                                                .font(.caption)
                                                .foregroundColor(.secondary)
                                        }
                                        Spacer()
                                        if item.id == selectedProfileID {
                                            Image(systemName: "checkmark")
                                                .font(.body.weight(.semibold))
                                                .foregroundColor(.accentColor)
                                        }
                                    }
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    } header: {
                        Text("Profiles")
                    }

                    if let current = selectedProfile {
                        Section {
                            NavigationLink {
                                EditProfileContentView(
                                    EditProfileContentView.Context(profileID: current.id, readOnly: false)
                                )
                            } label: {
                                Label {
                                    Text("Edit Content")
                                        .foregroundColor(.primary)
                                } icon: {
                                    Image(systemName: "square.and.pencil")
                                        .foregroundColor(.accentColor)
                                }
                            }

                            NavigationLink {
                                VisualConfigEditorView(profileID: current.id)
                            } label: {
                                Label {
                                    Text("Visual Editor")
                                        .foregroundColor(.primary)
                                } icon: {
                                    Image(systemName: "face.smiling")
                                        .foregroundColor(.accentColor)
                                }
                            }
                        } header: {
                            Text("Edit")
                        }
                    }

                    Section {
                        NavigationLink {
                            NewProfileView()
                        } label: {
                            Label {
                                Text("New Profile")
                                    .foregroundColor(.primary)
                            } icon: {
                                Image(systemName: "plus.square")
                                    .foregroundColor(.accentColor)
                            }
                        }
                    } header: {
                        Text("Create")
                    }
                }
                .navigationTitle("Profiles")
                .onReceive(environments.profileUpdate) { _ in
                    Task {
                        await refreshProfiles()
                    }
                }
                #if os(iOS)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .navigationBarLeading) {
                            Button("Close") {
                                dismiss()
                            }
                        }
                    }
                #else
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Close") {
                                dismiss()
                            }
                        }
                    }
                #endif
            }
        }

        private func refreshProfiles() async {
            guard !ApplicationLibrary.inPreview else { return }
            if let list = try? await ProfileManager.list().map({ ProfilePreview($0) }) {
                let currentID = await SharedPreferences.selectedProfileID.get()
                await MainActor.run {
                    profileList = list
                    if list.contains(where: { $0.id == currentID }) {
                        selectedProfileID = currentID
                    } else if let first = list.first {
                        selectedProfileID = first.id
                    }
                    environments.emptyProfiles = list.isEmpty
                }
            }
        }

        private func lastEditedText(for item: ProfilePreview) -> String {
            let date: Date
            if let lastUpdated = item.lastUpdated {
                date = lastUpdated
            } else {
                let url = URL(fileURLWithPath: item.path)
                if let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
                   let modDate = attrs[.modificationDate] as? Date
                {
                    date = modDate
                } else {
                    date = Date()
                }
            }
            let relative = relativeFormatter.localizedString(for: date, relativeTo: Date())
            return String(format: NSLocalizedString("Last edited: %@", comment: ""), relative)
        }
    }
#endif
