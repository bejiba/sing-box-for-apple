#if os(iOS) || os(macOS)
    import Foundation
    import Library
    import SwiftUI
    #if os(iOS)
        import UIKit
    #endif

    #if os(iOS)
        /// UIKit UITextView wrapper for editing raw JSON configs without smart quotes,
        /// smart dashes, or auto-capitalization, with automatic keyboard/bottom inset handling.
        struct ConfigCodeTextView: UIViewRepresentable {
            @Binding var text: String
            var isEditable: Bool
            var onTextChange: (() -> Void)?

            func makeCoordinator() -> Coordinator {
                Coordinator(self)
            }

            func makeUIView(context: Context) -> UITextView {
                let textView = UITextView()
                textView.delegate = context.coordinator
                textView.font = UIFont.monospacedSystemFont(
                    ofSize: UIFont.preferredFont(forTextStyle: .footnote).pointSize,
                    weight: .regular
                )
                textView.isEditable = isEditable
                textView.isSelectable = true
                textView.isScrollEnabled = true
                textView.alwaysBounceVertical = true
                textView.smartQuotesType = .no
                textView.smartDashesType = .no
                textView.smartInsertDeleteType = .no
                textView.autocorrectionType = .no
                textView.autocapitalizationType = .none
                textView.spellCheckingType = .no
                textView.keyboardType = .asciiCapable
                textView.textContentType = UITextContentType(rawValue: "")
                textView.backgroundColor = .secondarySystemGroupedBackground
                textView.textColor = .label
                textView.textContainerInset = UIEdgeInsets(top: 10, left: 8, bottom: 20, right: 8)
                textView.text = text
                context.coordinator.observeKeyboard(for: textView)
                return textView
            }

            func updateUIView(_ uiView: UITextView, context: Context) {
                context.coordinator.parent = self
                uiView.isEditable = isEditable
                if uiView.text != text {
                    context.coordinator.isProgrammaticUpdate = true
                    let selectedRange = uiView.selectedRange
                    uiView.text = text
                    let maxLength = (text as NSString).length
                    if selectedRange.location <= maxLength {
                        let clampedLength = min(selectedRange.length, maxLength - selectedRange.location)
                        uiView.selectedRange = NSRange(location: selectedRange.location, length: clampedLength)
                    }
                    context.coordinator.isProgrammaticUpdate = false
                }
            }

            final class Coordinator: NSObject, UITextViewDelegate {
                var parent: ConfigCodeTextView
                var isProgrammaticUpdate = false
                private weak var textView: UITextView?
                private var observers: [NSObjectProtocol] = []

                init(_ parent: ConfigCodeTextView) {
                    self.parent = parent
                }

                deinit {
                    for observer in observers {
                        NotificationCenter.default.removeObserver(observer)
                    }
                }

                func observeKeyboard(for textView: UITextView) {
                    self.textView = textView
                    let center = NotificationCenter.default
                    let showObserver = center.addObserver(
                        forName: UIResponder.keyboardWillChangeFrameNotification,
                        object: nil,
                        queue: .main
                    ) { [weak self] notification in
                        self?.updateKeyboardInset(notification: notification)
                    }
                    let hideObserver = center.addObserver(
                        forName: UIResponder.keyboardWillHideNotification,
                        object: nil,
                        queue: .main
                    ) { [weak self] _ in
                        self?.resetKeyboardInset()
                    }
                    observers = [showObserver, hideObserver]
                }

                private func updateKeyboardInset(notification: Notification) {
                    guard let textView,
                          let frameValue = notification.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? NSValue
                    else { return }
                    let keyboardFrameInScreen = frameValue.cgRectValue
                    let keyboardFrameInView = textView.convert(keyboardFrameInScreen, from: nil)
                    let overlap = max(0, textView.bounds.maxY - keyboardFrameInView.minY)
                    let bottomInset = max(12, overlap + 12)
                    textView.contentInset.bottom = bottomInset
                    textView.verticalScrollIndicatorInsets.bottom = bottomInset
                }

                private func resetKeyboardInset() {
                    guard let textView else { return }
                    textView.contentInset.bottom = 12
                    textView.verticalScrollIndicatorInsets.bottom = 12
                }

                func textViewDidChange(_ textView: UITextView) {
                    guard !isProgrammaticUpdate else { return }
                    parent.text = textView.text ?? ""
                    parent.onTextChange?()
                }
            }
        }
    #endif

    @MainActor
    public struct EditProfileContentView: View {
        public struct Context: Codable, Hashable {
            public let profileID: Int64
            public let readOnly: Bool
        }

        private let profileID: Int64?
        private let readOnly: Bool

        public init(_ context: Context?) {
            profileID = context?.profileID
            readOnly = context?.readOnly == true
        }

        @Environment(\.dismiss) private var dismiss
        @EnvironmentObject private var environments: ExtensionEnvironments

        @State private var isLoading = true
        @State private var isSaving = false
        @State private var profile: Profile!
        @State private var profileContent = ""
        @State private var isChanged = false
        @State private var alert: Alert?

        public var body: some View {
            viewBuilder {
                if isLoading {
                    ProgressView().onAppear {
                        Task {
                            await loadContent()
                        }
                    }
                } else {
                    #if os(iOS)
                        ConfigCodeTextView(
                            text: readOnly ? .constant(profileContent) : $profileContent,
                            isEditable: !readOnly
                        ) {
                            if !isChanged {
                                isChanged = true
                            }
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(Color(UIColor.secondarySystemGroupedBackground))
                    #elseif os(macOS)
                        viewBuilder {
                            if readOnly {
                                TextEditor(text: .constant(profileContent))
                            } else {
                                TextEditor(text: $profileContent)
                            }
                        }
                        .font(Font.system(.footnote, design: .monospaced))
                        .autocorrectionDisabledCompat(true)
                        .padding()
                        .onChangeCompat(of: profileContent) {
                            isChanged = true
                        }
                    #endif
                }
            }
            .hideTabBarCompat()
            .alertBinding($alert)
            .navigationTitle(navigationTitle)
            #if os(macOS)
                .toolbar {
                    ToolbarItemGroup(placement: .navigation) {
                        if !readOnly {
                            Button {
                                Task {
                                    await saveContent()
                                }
                            } label: {
                                Label("Store", image: "save")
                            }
                            .disabled(!isChanged || isSaving)
                        } else {
                            Button {
                                let pasteboard = NSPasteboard.general
                                pasteboard.clearContents()
                                pasteboard.setString(profileContent, forType: .string)
                            } label: {
                                Label("Copy", systemImage: "clipboard.fill")
                            }
                        }
                    }
                }
            #elseif os(iOS)
                .toolbar {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        if !readOnly {
                            Button("Store") {
                                UIApplication.shared.sendAction(
                                    #selector(UIResponder.resignFirstResponder),
                                    to: nil,
                                    from: nil,
                                    for: nil
                                )
                                Task {
                                    await saveContent()
                                }
                            }
                            .disabled(!isChanged || isSaving)
                        } else {
                            Button("Copy") {
                                UIPasteboard.general.string = profileContent
                            }
                        }
                    }
                }
                .navigationBarTitleDisplayMode(.inline)
            #endif
        }

        private var navigationTitle: String {
            if readOnly {
                return String(localized: "View Content")
            } else {
                return String(localized: "Edit Content")
            }
        }

        private func loadContent() async {
            do {
                guard let profileID else {
                    throw NSError(domain: "EditProfileContentView", code: 0, userInfo: [NSLocalizedDescriptionKey: String(localized: "Profile not found.")])
                }
                let store = ConfigEditorStore(profileID: profileID)
                try await store.load()
                let raw = try store.profile?.read() ?? ""
                let displayContent: String
                if let formatted = try? store.formattedJSON(), !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    displayContent = formatted
                } else {
                    displayContent = raw
                }
                await MainActor.run {
                    self.profile = store.profile
                    self.profileContent = displayContent
                    self.isChanged = false
                    self.isLoading = false
                }
            } catch {
                // Fall back to raw text so user can still inspect or fix malformed JSON
                if let profileID, let fetched = try? await ProfileManager.get(profileID), let raw = try? fetched.read() {
                    await MainActor.run {
                        self.profile = fetched
                        self.profileContent = raw
                        self.isChanged = false
                        self.isLoading = false
                        self.alert = Alert(error)
                    }
                } else {
                    await MainActor.run {
                        self.alert = Alert(error)
                        self.isLoading = false
                    }
                }
            }
        }

        private func saveContent() async {
            guard let profileID else { return }
            isSaving = true
            defer { isSaving = false }
            let store = ConfigEditorStore(profileID: profileID)
            let loadedExisting: Bool
            do {
                try await store.load()
                loadedExisting = true
            } catch {
                loadedExisting = false
            }

            if loadedExisting {
                do {
                    let normalized = try store.replaceRoot(withJSON: profileContent)
                    try await store.save(validateKernel: true)
                    let savedText = (try? store.formattedJSON()) ?? normalized
                    await MainActor.run {
                        profile = store.profile
                        profileContent = savedText
                        isChanged = false
                        environments.profileUpdate.send()
                    }
                    await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
                } catch {
                    await MainActor.run {
                        alert = Alert(error)
                    }
                }
                return
            }

            // Fallback if existing file couldn't load initially as valid JSON
            do {
                guard let fetched = try await ProfileManager.get(profileID) else {
                    throw NSError(domain: "EditProfileContentView", code: 0, userInfo: [NSLocalizedDescriptionKey: String(localized: "Profile not found.")])
                }
                let parsed = try ConfigEditorStore.parse(profileContent)
                let formatted = try ConfigEditorStore.serialize(parsed)
                let extracted = SubnetConfigPreprocessor.extractAndNormalize(
                    rawJSON: formatted,
                    profileID: profileID,
                    persist: false
                )
                let finalParsed = try ConfigEditorStore.parse(extracted.sanitizedJSON)
                let finalJSON = try ConfigEditorStore.serialize(finalParsed)
                try ConfigEditorStore.validateKernelConfig(finalJSON, profileID: profileID)

                let previousSubnetGroups = !extracted.extractedGroups.isEmpty ? SubnetPolicyStore.shared.groups(for: profileID) : []
                let previousDiskJSON = try? fetched.read()
                var didWriteDisk = false
                do {
                    if !extracted.extractedGroups.isEmpty {
                        for group in extracted.extractedGroups {
                            try SubnetPolicyStore.shared.upsertGroup(group, for: profileID)
                        }
                    }
                    try fetched.write(finalJSON)
                    didWriteDisk = true
                    fetched.lastUpdated = Date()
                    try await ProfileManager.update(fetched)
                } catch {
                    if didWriteDisk, let previousDiskJSON {
                        try? fetched.write(previousDiskJSON)
                    }
                    if !extracted.extractedGroups.isEmpty {
                        try? SubnetPolicyStore.shared.saveGroups(previousSubnetGroups, for: profileID)
                    }
                    throw error
                }
                await MainActor.run {
                    profile = fetched
                    profileContent = finalJSON
                    isChanged = false
                    environments.profileUpdate.send()
                }
                await ConfigEditorStore.reloadRunningServiceIfNeeded(profileID: profileID)
            } catch {
                await MainActor.run {
                    alert = Alert(error)
                }
            }
        }
    }
#endif
