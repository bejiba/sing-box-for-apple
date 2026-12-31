import Foundation
import Libbox
import Library
import Network
import QRCode
import SwiftUI

@MainActor
public struct ProfileView: View {
    @EnvironmentObject private var environments: ExtensionEnvironments
    @Environment(\.importProfile) private var importProfile
    @Environment(\.importRemoteProfile) private var importRemoteProfile
    @State private var importRemoteProfileRequest: NewProfileView.ImportRequest?
    @State private var importRemoteProfilePresented = false

    @State private var isLoading = true
    @State private var isUpdating = false

    @State private var alert: Alert?
    @State private var profileList: [Library.ProfilePreview] = []
    @State private var selectedProfileID: Int64 = -1
    @State private var metadataEditProfile: Profile?
    @State private var metadataEditPresented = false

    private let relativeFormatter: RelativeDateTimeFormatter = {
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .short
        return f
    }()

    #if os(iOS) || os(tvOS)
        @State private var editMode = EditMode.inactive
    #endif

    #if os(tvOS)
        @Environment(\.devicePickerSupports) private var devicePickerSupports
    #endif

    public init() {}

    private var selectedProfile: Library.ProfilePreview? {
        profileList.first(where: { $0.id == selectedProfileID }) ?? profileList.first
    }

    public var body: some View {
        VStack {
            if isLoading {
                ProgressView().onAppear {
                    Task {
                        await doReload()
                    }
                }
            } else {
                ZStack {
                    if let importRemoteProfileRequest {
                        NavigationDestinationCompat(isPresented: $importRemoteProfilePresented) {
                            NewProfileView(importRemoteProfileRequest)
                        }
                    }
                    #if os(iOS)
                        if let metadataEditProfile {
                            NavigationDestinationCompat(isPresented: $metadataEditPresented) {
                                EditProfileView().environmentObject(metadataEditProfile)
                            }
                        }
                    #endif
                    FormView {
                        #if os(iOS)
                            if editMode.isEditing {
                                Section("Profiles") {
                                    ForEach(profileList, id: \.id) { profile in
                                        Text(profile.name)
                                    }
                                    .onMove(perform: moveProfile)
                                    .onDelete(perform: deleteProfile)
                                }
                            } else {
                                Section("Profiles") {
                                    if profileList.isEmpty {
                                        Text("Empty profiles")
                                            .foregroundColor(.secondary)
                                    } else {
                                        ForEach(profileList, id: \.id) { profile in
                                            iOSProfileRow(profile)
                                        }
                                        .onDelete(perform: deleteProfile)
                                    }
                                }

                                if let current = selectedProfile {
                                    Section {
                                        FormNavigationLink {
                                            EditProfileContentView(
                                                EditProfileContentView.Context(profileID: current.id, readOnly: current.type == .remote)
                                            )
                                        } label: {
                                            Label {
                                                Text(current.type == .remote ? "View Content" : "Edit Content")
                                                    .foregroundColor(.primary)
                                            } icon: {
                                                Image(systemName: current.type == .remote ? "doc.fill" : "square.and.pencil")
                                                    .foregroundColor(.accentColor)
                                            }
                                        }

                                        FormNavigationLink {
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
                                    } footer: {
                                        if current.type == .remote {
                                            Text("Updating a remote profile will overwrite local changes made in Visual Editor.")
                                        }
                                    }
                                }

                                Section("Create") {
                                    FormNavigationLink {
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
                                }
                            }
                        #elseif os(macOS)
                            FormNavigationLink {
                                NewProfileView()
                            } label: {
                                Text("New Profile")
                            }
                            if profileList.isEmpty {
                                Text("Empty profiles")
                            } else {
                                List {
                                    ForEach(profileList, id: \.id) { profile in
                                        ProfileItem(self, profile)
                                    }
                                    .onMove(perform: moveProfile)
                                    .onDelete(perform: deleteProfile)
                                }
                            }
                        #elseif os(tvOS)
                            Section {
                                FormNavigationLink {
                                    NewProfileView()
                                } label: {
                                    Text("New Profile").foregroundColor(.accentColor)
                                }
                                if ApplicationLibrary.inPreview || devicePickerSupports(.applicationService(name: "sing-box"), parameters: { .applicationService }) {
                                    FormNavigationLink {
                                        ImportProfileView {
                                            await doReload()
                                        }
                                    } label: {
                                        Text("Import Profile").foregroundColor(.accentColor)
                                    }
                                }
                            }
                            if profileList.isEmpty {
                                Text("Empty profiles")
                            } else {
                                List {
                                    ForEach(profileList, id: \.id) { profile in
                                        viewBuilder {
                                            if editMode.isEditing == true {
                                                Text(profile.name)
                                            } else {
                                                ProfileItem(self, profile)
                                            }
                                        }
                                    }
                                    .onMove(perform: moveProfile)
                                    .onDelete(perform: deleteProfile)
                                }
                            }
                        #endif
                    }
                }
            }
        }
        .disabled(isUpdating)
        .alertBinding($alert, $isLoading)
        .onAppear {
            if let profile = importProfile.wrappedValue {
                importProfile.wrappedValue = nil
                createImportProfileDialog(profile)
            }
            if let remoteProfile = importRemoteProfile.wrappedValue {
                importRemoteProfile.wrappedValue = nil
                createImportRemoteProfileDialog(remoteProfile)
            }
            if !isLoading {
                Task {
                    await doReload()
                }
            }
        }
        .onChangeCompat(of: importProfile.wrappedValue != nil) { hasValue in
            if hasValue, let newValue = importProfile.wrappedValue {
                importProfile.wrappedValue = nil
                createImportProfileDialog(newValue)
            }
        }
        .onChangeCompat(of: importRemoteProfile.wrappedValue != nil) { hasValue in
            if hasValue, let newValue = importRemoteProfile.wrappedValue {
                importRemoteProfile.wrappedValue = nil
                createImportRemoteProfileDialog(newValue)
            }
        }
        .onReceive(environments.profileUpdate) { _ in
            Task {
                await doReload()
            }
        }
        .onReceive(environments.selectedProfileUpdate) { _ in
            Task {
                selectedProfileID = await SharedPreferences.selectedProfileID.get()
            }
        }
        #if os(iOS)
        .navigationTitle("Profiles")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                EditButton().disabled(profileList.isEmpty)
            }
        }
        #elseif os(tvOS)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                if editMode == .inactive {
                    Button("Edit") {
                        editMode = .active
                    }
                    .disabled(profileList.isEmpty)
                } else {
                    Button("Done") {
                        editMode = .inactive
                    }
                }
            }
        }
        #endif
        #if os(iOS) || os(tvOS)
        .environment(\.editMode, $editMode)
        #endif
    }

    #if os(iOS)
        @ViewBuilder
        private func iOSProfileRow(_ item: Library.ProfilePreview) -> some View {
            Button {
                selectProfile(item.id)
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
            .contextMenu {
                Button {
                    metadataEditProfile = item.origin
                    metadataEditPresented = true
                } label: {
                    Label("Edit Profile", systemImage: "info.circle")
                }

                ProfileShareButton($alert, item.origin) {
                    Label("Share", systemImage: "square.and.arrow.up.fill")
                }

                if item.type == .remote {
                    Button {
                        isUpdating = true
                        Task {
                            await updateProfile(item.origin)
                            await doReload()
                        }
                    } label: {
                        Label("Update", systemImage: "arrow.clockwise")
                    }
                }

                Button(role: .destructive) {
                    Task {
                        await deleteProfile(item.origin)
                    }
                } label: {
                    Label("Delete", systemImage: "trash.fill")
                }
            }
            .swipeActions(edge: .leading, allowsFullSwipe: false) {
                Button {
                    metadataEditProfile = item.origin
                    metadataEditPresented = true
                } label: {
                    Label("Edit Profile", systemImage: "info.circle")
                }
                .tint(.accentColor)
            }
        }

        private func selectProfile(_ newID: Int64) {
            selectedProfileID = newID
            Task {
                await SharedPreferences.selectedProfileID.set(newID)
                environments.selectedProfileUpdate.send()
                if environments.extensionProfile?.status.isConnected == true {
                    do {
                        try newStandaloneCommandClient()?.serviceReload()
                    } catch {
                        await MainActor.run {
                            alert = Alert(error)
                        }
                    }
                }
            }
        }

        private func lastEditedText(for item: Library.ProfilePreview) -> String {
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
    #endif

    private func createImportProfileDialog(_ profile: ProfileContent) {
        alert = Alert(
            title: Text("Import Profile"),
            message: Text("Are you sure to import profile \(profile.name)?"),
            primaryButton: .default(Text("Import")) {
                Task {
                    do {
                        try await profile.importProfile()
                    } catch {
                        alert = Alert(error)
                        return
                    }
                    await doReload()
                }
            },
            secondaryButton: .cancel()
        )
    }

    private func createImportRemoteProfileDialog(_ newValue: ImportRemoteProfile) {
        importRemoteProfileRequest = .init(name: newValue.name, url: newValue.url)
        alert = Alert(
            title: Text("Import Remote Profile"),
            message: Text("Are you sure to import remote profile \(newValue.name)? You will connect to \(newValue.host) to download the configuration."),
            primaryButton: .default(Text("Import")) {
                importRemoteProfilePresented = true
            },
            secondaryButton: .cancel()
        )
    }

    private func doReload() async {
        if ApplicationLibrary.inPreview {
            profileList = [
                Library.ProfilePreview(Profile(id: 0, name: "profile local", type: .local, path: "")),
                Library.ProfilePreview(Profile(id: 1, name: "profile remote", type: .remote, path: "", lastUpdated: Date(timeIntervalSince1970: 0))),
            ]
            selectedProfileID = 0
            isLoading = false
        } else {
            defer {
                isLoading = false
            }
            do {
                let list = try await ProfileManager.list().map { Library.ProfilePreview($0) }
                var currentID = await SharedPreferences.selectedProfileID.get()
                if !list.isEmpty && !list.contains(where: { $0.id == currentID }) {
                    currentID = list[0].id
                    await SharedPreferences.selectedProfileID.set(currentID)
                }
                profileList = list
                selectedProfileID = currentID
            } catch {
                alert = Alert(error)
                return
            }
        }
        environments.emptyProfiles = profileList.isEmpty
    }

    private func updateProfile(_ profile: Profile) async {
        await updateProfileBackground(profile)
        isUpdating = false
    }

    private nonisolated func updateProfileBackground(_ profile: Profile) async {
        do {
            _ = try await profile.updateRemoteProfile()
        } catch {
            await MainActor.run {
                alert = Alert(error)
            }
        }
    }

    private func deleteProfile(_ profile: Profile) async {
        do {
            _ = try await ProfileManager.delete(profile)
        } catch {
            alert = Alert(error)
            return
        }
        await doReload()
        environments.profileUpdate.send()
    }

    private func moveProfile(from source: IndexSet, to destination: Int) {
        profileList.move(fromOffsets: source, toOffset: destination)
        for (index, profile) in profileList.enumerated() {
            profileList[index].order = UInt32(index)
            profile.origin.order = UInt32(index)
        }
        Task {
            do {
                try await ProfileManager.update(profileList.map(\.origin))
            } catch {
                alert = Alert(error)
            }
        }
    }

    private func deleteProfile(where profileIndex: IndexSet) {
        let profileToDelete = profileIndex.map { index in
            profileList[index].origin
        }
        profileList.remove(atOffsets: profileIndex)
        environments.emptyProfiles = profileList.isEmpty
        Task {
            do {
                _ = try await ProfileManager.delete(profileToDelete)
                await doReload()
                environments.profileUpdate.send()
            } catch {
                await doReload()
                alert = Alert(error)
            }
        }
    }

    @MainActor
    public struct ProfileItem: View {
        private let parent: ProfileView
        @State private var profile: Library.ProfilePreview
        @State private var shareLinkPresented = false

        public init(_ parent: ProfileView, _ profile: Library.ProfilePreview) {
            self.parent = parent
            _profile = State(initialValue: profile)
        }

        public var body: some View {
            #if os(iOS) || os(macOS)
                if #available(iOS 16.0, macOS 13.0, *) {
                    body0.draggable(profile.origin)
                } else {
                    body0
                }
            #else
                body0
            #endif
        }

        private var body0: some View {
            viewBuilder {
                #if !os(macOS)
                    FormNavigationLink {
                        EditProfileView().environmentObject(profile.origin)
                    } label: {
                        Text(profile.name)
                    }
                    .sheet(isPresented: $shareLinkPresented) {
                        shareLinkView.padding()
                    }
                    .contextMenu {
                        ProfileShareButton(parent.$alert, profile.origin) {
                            Label("Share", systemImage: "square.and.arrow.up.fill")
                        }

                        if profile.type == .remote {
                            Button {
                                shareLinkPresented = true
                            } label: {
                                Label("Share URL as QR Code", systemImage: "qrcode")
                            }
                            Button {
                                parent.isUpdating = true
                                Task {
                                    await parent.updateProfile(profile.origin)
                                    profile = Library.ProfilePreview(profile.origin)
                                }
                            } label: {
                                Label("Update", systemImage: "arrow.clockwise")
                            }
                        }
                        Button(role: .destructive) {
                            Task {
                                await parent.deleteProfile(profile.origin)
                            }
                        } label: {
                            Label("Delete", systemImage: "trash.fill")
                        }
                    }
                #else
                    FormNavigationLink {
                        EditProfileView().environmentObject(profile.origin)
                    } label: {
                        HStack {
                            VStack(alignment: .leading) {
                                Text(profile.name)
                                if profile.type == .remote {
                                    Spacer(minLength: 4)
                                    Text("Last Updated: \(profile.origin.lastUpdated?.myFormat ?? String(localized: "Never"))").font(.caption)
                                }
                            }
                            HStack {
                                if profile.type == .remote {
                                    Button {
                                        parent.isUpdating = true
                                        Task {
                                            await parent.updateProfile(profile.origin)
                                            profile = Library.ProfilePreview(profile.origin)
                                        }
                                    } label: {
                                        Image(systemName: "arrow.clockwise")
                                    }
                                    .padding(.leading, 4)

                                    Button {
                                        shareLinkPresented = true
                                    } label: {
                                        Image(systemName: "qrcode")
                                    }
                                    .padding(.leading, 4)
                                    .popover(isPresented: $shareLinkPresented, arrowEdge: .bottom) {
                                        shareLinkView
                                    }
                                }
                                ProfileShareButton(parent.$alert, profile.origin) {
                                    Image(systemName: "square.and.arrow.up.fill")
                                }
                                .padding(.leading, 4)
                                Button {
                                    Task {
                                        await parent.deleteProfile(profile.origin)
                                    }
                                } label: {
                                    Image(systemName: "trash.fill")
                                }
                                .padding([.leading, .trailing], 4)
                            }
                            .buttonStyle(.plain)
                            .frame(maxWidth: .infinity, alignment: .trailing)
                        }
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                #endif
            }
        }

        private var shareLinkView: some View {
            #if os(iOS)
                viewBuilder {
                    if #available(iOS 16.0, *) {
                        shareLinkView0
                            .presentationDetents([.medium])
                            .presentationDragIndicator(.visible)
                    } else {
                        shareLinkView0
                    }
                }
            #elseif os(macOS)
                shareLinkView0
                    .frame(minWidth: 300, minHeight: 300)
            #else
                shareLinkView0
            #endif
        }

        private var foregroundColor: CGColor {
            #if canImport(UIKit)
                return UIColor.label.cgColor
            #elseif canImport(AppKit)
                return NSColor.labelColor.cgColor
            #endif
        }

        private var shareLinkView0: some View {
            QRCodeViewUI(
                content: generateRemoteProfileImportLink(profile.name, profile.remoteURL ?? ""),
                errorCorrection: .low,
                foregroundColor: foregroundColor,
                backgroundColor: CGColor(gray: 1.0, alpha: 0.0)
            )
        }
    }
}
