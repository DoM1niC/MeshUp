import MeshUpCore
import SwiftUI

/// Neuer Textstatus: Text mittig auf einer Farbe der Palette, Schrift und Größe wählbar (wie der Editor der App); „@“ erwähnt,
/// wer den Status sehen darf (StoryMentions.kt).
struct TextStoryComposer: View {
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var mentions: [Mention] = []
    @State private var caret: Int
    @State private var people: [String: MentionPerson] = [:]
    @State private var background = 0
    @State private var font = 0
    @State private var scale: Float = 1
    @State private var sending = false
    @State private var failed = false
    @State private var alsoNet = NetworksModel.shared.statusDefault

    /// [text]: geteilter Text („Als Status teilen“, Intents/AppLinks.swift).
    init(text: String = "") {
        _text = State(initialValue: text)
        _caret = State(initialValue: (text as NSString).length)
    }

    var body: some View {
        ZStack {
            Color(storyARGB: StoryRules.backgrounds[background]).ignoresSafeArea()
            StoryMentionField(text: $text, mentions: $mentions, caret: $caret,
                              font: StoryTextFont.uiFont(font, size: 30 * CGFloat(scale)), alignment: .center,
                              minHeight: 44, maxHeight: 420, identifier: "story.composer.text", focus: true)
                .padding(.horizontal, 32)
                .overlay {
                    if text.isEmpty {
                        Text("Status schreiben").font(TextStoryView.font(font, size: 30 * CGFloat(scale))).foregroundStyle(.white.opacity(0.6))
                            .allowsHitTesting(false)
                    }
                }
            VStack {
                HStack(spacing: 18) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }
                        .accessibilityLabel("Schließen")
                    Spacer()
                    Button { font = (font + 1) % StoryRules.fonts } label: {
                        Text("Aa").font(TextStoryView.font(font, size: 22))
                    }
                    .accessibilityLabel("Schrift")
                    Button { background = (background + 1) % StoryRules.backgrounds.count } label: { Image(systemName: "paintpalette") }
                        .accessibilityLabel("Hintergrundfarbe")
                }
                .font(.title2)
                .foregroundStyle(.white)
                .padding()
                Spacer()
                StoryMentionSuggestions(text: text, caret: caret, mentions: mentions, people: people,
                                        avatar: { key, name in AnyView(AvatarView(key: key, name: name, size: 36)) }) { inserted in
                    mentions = inserted.mentions
                    caret = inserted.caret
                    text = inserted.text
                }
                .padding(.horizontal)
                NetStatusToggle(on: $alsoNet)
                HStack {
                    Image(systemName: "textformat.size.smaller")
                    Slider(value: $scale, in: StoryRules.textScaleRange)
                        .accessibilityLabel("Textgröße")
                    Image(systemName: "textformat.size.larger")
                    Button(action: send) {
                        if sending { ProgressView() } else { Image(systemName: "arrow.up.circle.fill").font(.system(size: 40)) }
                    }
                    .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || sending)
                    .accessibilityLabel("Senden")
                    .accessibilityIdentifier("story.composer.send")
                }
                .foregroundStyle(.white)
                .padding()
            }
        }
        .onAppear { background = Int.random(in: 0..<StoryRules.backgrounds.count) }
        .task { people = await AppModel.shared.messenger?.storyMentionPeople() ?? [:] }
        .alert("Status konnte nicht gesendet werden", isPresented: $failed) { Button("OK") {} }
    }

    private func send() {
        sending = true
        Task {
            do {
                try await StatusModel.shared.postText(text, background: StoryRules.backgrounds[background], font: font, textScale: scale,
                                                      mentions: mentions, alsoNet: alsoNet && NetworksModel.shared.statusTargetName != nil)
                dismiss()
            } catch {
                failed = true
            }
            sending = false
        }
    }
}

/// Status-Datenschutz: wer neue Status sieht und ob Kontakte sie speichern bzw. weiterleiten dürfen.
struct StoryPrivacyView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var privacy = StatusModel.shared.privacy

    /// Nur echte Kontakte: Gruppen, Listen, Netz-Chats und Bridges sehen keinen Status (storyRecipients).
    @State private var contacts = [Contact]()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Wer meine Status-Updates sehen kann", selection: $privacy.mode) {
                        Text("Meine Kontakte").tag(StoryPrivacy.contacts)
                        Text("Meine Kontakte außer …").tag(StoryPrivacy.except)
                        Text("Nur teilen mit …").tag(StoryPrivacy.only)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } header: {
                    Text("Wer meine Status-Updates sehen kann")
                } footer: {
                    // Im Netz gelten dessen Einstellungen – sonst dächte man, sie stünden hier.
                    if let net = NetworksModel.shared.statusTargetName {
                        Text("Änderungen gelten für neue Status-Updates.") + Text(verbatim: "\n") + Text("Gilt nur für MeshUp. Wer deinen Status bei \(net) sieht, bestimmt deine Status-Datenschutzeinstellung in \(net).")
                    } else {
                        Text("Änderungen gelten für neue Status-Updates.")
                    }
                }
                if privacy.mode != .contacts {
                    Section("Kontakte auswählen") {
                        ForEach(contacts) { c in
                            let list = privacy.mode == .except ? privacy.except : privacy.only
                            Button {
                                toggle(c.key)
                            } label: {
                                HStack(spacing: 10) {
                                    AvatarView(key: c.key, name: c.displayName, size: 32)
                                    Text(c.displayName).foregroundStyle(Color.primary)
                                    Spacer()
                                    Image(systemName: list.contains(c.key) ? "checkmark.circle.fill" : "circle").foregroundStyle(.tint)
                                }
                            }
                        }
                    }
                }
                Section {
                    Toggle(isOn: $privacy.allowSave) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Speichern und Weiterleiten erlauben")
                            Text("Kontakte können deine Status speichern und als Foto bzw. Video in Chats weiterleiten").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                } footer: {
                    Text("Gilt für neue Status-Updates. Bildschirmfotos lassen sich nicht verhindern, und bei WhatsApp und anderen Netzen gelten deren Regeln.")
                }
            }
            .task {
                let bridges = Set(NetworksModel.shared.bridges.map(\.key))
                contacts = await AppModel.shared.messenger?.contacts().filter { $0.saved && !$0.blocked && !bridges.contains($0.key) && $0.key != AppModel.shared.myKey }
                    .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending } ?? []
            }
            .navigationTitle("Status-Datenschutz")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        let p = privacy
                        Task {
                            await StatusModel.shared.setPrivacy(p)
                            dismiss()
                        }
                    }
                }
            }
        }
    }

    private func toggle(_ key: String) {
        if privacy.mode == .except {
            if privacy.except.contains(key) { privacy.except.remove(key) } else { privacy.except.insert(key) }
        } else {
            if privacy.only.contains(key) { privacy.only.remove(key) } else { privacy.only.insert(key) }
        }
    }
}
