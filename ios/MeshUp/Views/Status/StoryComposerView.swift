import MeshUpCore
import SwiftUI

/// Neuer Textstatus: Text mittig auf einer Farbe der Palette, Schrift und Größe wählbar (wie der Editor der App).
struct TextStoryComposer: View {
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var background = 0
    @State private var font = 0
    @State private var scale: Float = 1
    @State private var sending = false
    @State private var failed = false
    @State private var alsoNet = NetworksModel.shared.statusDefault
    @FocusState private var focused: Bool

    var body: some View {
        ZStack {
            Color(storyARGB: StoryRules.backgrounds[background]).ignoresSafeArea()
            TextField("Status schreiben", text: $text, axis: .vertical)
                .font(TextStoryView.font(font, size: 30 * CGFloat(scale)))
                .foregroundStyle(.white)
                .tint(.white)
                .multilineTextAlignment(.center)
                .focused($focused)
                .padding(.horizontal, 32)
                .onChange(of: text) { _, t in
                    // Höchstens 700 Zeichen (UTF-16 wie in der App).
                    if t.utf16.count > StoryRules.maxText {
                        var cut = t
                        while cut.utf16.count > StoryRules.maxText { cut.removeLast() }
                        text = cut
                    }
                }
                .accessibilityIdentifier("story.composer.text")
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
        .onAppear {
            background = Int.random(in: 0..<StoryRules.backgrounds.count)
            focused = true
        }
        .alert("Status konnte nicht gesendet werden", isPresented: $failed) { Button("OK") {} }
    }

    private func send() {
        sending = true
        Task {
            do {
                try await StatusModel.shared.postText(text, background: StoryRules.backgrounds[background], font: font, textScale: scale,
                                                      alsoNet: alsoNet && NetworksModel.shared.statusTargetName != nil)
                dismiss()
            } catch {
                failed = true
            }
            sending = false
        }
    }
}

/// Neuer Fotostatus: Vorschau und Bildunterschrift.
struct PhotoStoryComposer: View {
    let data: Data
    @Environment(\.dismiss) private var dismiss
    @State private var caption = ""
    @State private var sending = false
    @State private var failed = false
    @State private var alsoNet = NetworksModel.shared.statusDefault
    /// Bemalt, beschriftet bzw. zugeschnitten (Chats/PhotoMarkup.swift).
    @State private var edited: UIImage?
    @State private var editing = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let image = edited ?? UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFit()
            }
            VStack {
                HStack {
                    Button { dismiss() } label: { Image(systemName: "xmark").font(.title2) }
                        .accessibilityLabel("Schließen")
                    Spacer()
                    Button { editing = true } label: { Image(systemName: "pencil.tip.crop.circle").font(.title2) }
                        .accessibilityLabel("Zeichnen, Text, Zuschneiden")
                }
                .padding()
                Spacer()
                NetStatusToggle(on: $alsoNet)
                HStack(spacing: 10) {
                    TextField("Bildunterschrift hinzufügen …", text: $caption, axis: .vertical)
                        .lineLimit(1...4)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 9)
                        .background(.white.opacity(0.15), in: RoundedRectangle(cornerRadius: 20))
                    Button(action: send) {
                        if sending { ProgressView() } else { Image(systemName: "arrow.up.circle.fill").font(.system(size: 40)) }
                    }
                    .disabled(sending)
                    .accessibilityLabel("Senden")
                }
                .padding()
            }
            .foregroundStyle(.white)
        }
        .preferredColorScheme(.dark)
        .alert("Status konnte nicht gesendet werden", isPresented: $failed) { Button("OK") {} }
        .fullScreenCover(isPresented: $editing) {
            if let image = edited ?? UIImage(data: data) { PhotoMarkupView(image: image) { edited = $0 } }
        }
    }

    private func send() {
        sending = true
        Task {
            do {
                let photo = edited.flatMap { $0.jpegData(compressionQuality: 0.92) } ?? data
                try await StatusModel.shared.postPhoto(photo, caption: caption, alsoNet: alsoNet && NetworksModel.shared.statusTargetName != nil)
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

    private var contacts: [Contact] { AppModel.shared.chats.map(\.contact).filter { $0.saved && !$0.blocked } }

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
                    Text("Änderungen gelten für neue Status-Updates.")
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
                                    Text(c.displayName).foregroundStyle(.primary)
                                    Spacer()
                                    Image(systemName: list.contains(c.key) ? "checkmark.circle.fill" : "circle").foregroundStyle(.tint)
                                }
                            }
                        }
                    }
                }
                Section {
                    Toggle("Speichern und Weiterleiten erlauben", isOn: $privacy.allowSave)
                } footer: {
                    Text("Gilt für neue Status-Updates. Bildschirmfotos lassen sich nicht verhindern.")
                }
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
