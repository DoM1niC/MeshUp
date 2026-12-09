import MeshUpCore
import PhotosUI
import SwiftUI

/// Neuer Beitrag (FeedComposeScreen der App): Text, bis zu vier Fotos und auf Wunsch eine Umfrage (die Frage ist der Text).
struct FeedComposerView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var picked: [PhotosPickerItem] = []
    @State private var photos: [Photo] = []
    @State private var pollOn = false
    @State private var options = ["", ""]
    @State private var days = 1
    @State private var multi = false
    @State private var sending = false
    @State private var failed = false

    private struct Photo: Identifiable {
        let id = UUID()
        let data: Data
        let image: UIImage
    }

    private var body_: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    private var poll: FeedPoll? {
        pollOn ? FeedRules.newPoll(options, days: days, now: Int64(Date().timeIntervalSince1970 * 1000), multi: multi) : nil
    }

    private var canPost: Bool {
        if sending { return false }
        if pollOn { return !body_.isEmpty && poll != nil }
        return !body_.isEmpty || !photos.isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Schreib etwas …", text: $text, axis: .vertical)
                        .lineLimit(4...14)
                        .accessibilityIdentifier("feed.compose.text")
                } footer: {
                    Text("Deine Beiträge sieht jeder, der dir folgt. Sie sind nicht vertraulich wie ein Chat: Follower können sie teilen.")
                }
                Section {
                    if !photos.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack {
                                ForEach(photos) { photo in
                                    Image(uiImage: photo.image)
                                        .resizable()
                                        .scaledToFill()
                                        .frame(width: 84, height: 84)
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                        .overlay(alignment: .topTrailing) {
                                            Button { photos.removeAll { $0.id == photo.id } } label: {
                                                Image(systemName: "xmark.circle.fill").symbolRenderingMode(.palette)
                                                    .foregroundStyle(.white, .black.opacity(0.6))
                                            }
                                            .buttonStyle(.borderless)
                                            .padding(4)
                                            .accessibilityLabel("Entfernen")
                                        }
                                }
                            }
                        }
                    }
                    if photos.count < FeedRules.maxImages {
                        PhotosPicker(selection: $picked, maxSelectionCount: FeedRules.maxImages - photos.count, matching: .images) {
                            Label("Fotos hinzufügen", systemImage: "photo.on.rectangle")
                        }
                    }
                }
                Section {
                    Toggle("Umfrage", isOn: $pollOn.animation())
                    if pollOn {
                        ForEach(options.indices, id: \.self) { i in
                            HStack {
                                TextField("Antwort \(i + 1)", text: $options[i])
                                if options.count > FeedRules.minPollOptions {
                                    Button { options.remove(at: i) } label: { Image(systemName: "minus.circle.fill") }
                                        .buttonStyle(.borderless)
                                        .foregroundStyle(.red)
                                        .accessibilityLabel("Antwort entfernen")
                                }
                            }
                        }
                        if options.count < FeedRules.maxPollOptions {
                            Button("Antwort hinzufügen") { options.append("") }
                        }
                        Picker("Laufzeit", selection: $days) {
                            ForEach(FeedRules.pollDays, id: \.self) { d in
                                Text(d == 0 ? String(localized: "Ohne Ende") : d == 1 ? String(localized: "1 Tag") : String(localized: "\(d) Tage")).tag(d)
                            }
                        }
                        Toggle(isOn: $multi) {
                            VStack(alignment: .leading) {
                                Text("Mehrfachauswahl")
                                Text("Es dürfen mehrere Antworten gewählt werden.").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: {
                    if pollOn { Text("Die Frage ist der Text des Beitrags.") }
                }
            }
            .navigationTitle("Neuer Beitrag")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if sending { ProgressView() } else {
                        Button("Posten") { post() }.disabled(!canPost).accessibilityIdentifier("feed.compose.post")
                    }
                }
            }
            .onChange(of: picked) { _, items in
                guard !items.isEmpty else { return }
                picked = []
                Task {
                    for item in items {
                        guard photos.count < FeedRules.maxImages, let data = try? await item.loadTransferable(type: Data.self),
                              let image = UIImage(data: data) else { continue }
                        photos.append(Photo(data: data, image: image))
                    }
                }
            }
            .alert("Der Beitrag konnte nicht gesendet werden.", isPresented: $failed) { Button("OK") {} }
            .interactiveDismissDisabled(sending)
        }
    }

    private func post() {
        sending = true
        let text = body_
        let data = photos.map(\.data)
        let poll = poll
        Task {
            if await FeedModel.shared.post(text: text, photos: data, poll: poll) {
                dismiss()
            } else {
                failed = true
            }
            sending = false
        }
    }
}

/// Text eines eigenen Beitrags bzw. Kommentars ändern.
struct FeedEditView: View {
    let item: FeedItem
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var saving = false

    var body: some View {
        NavigationStack {
            Form {
                TextField("Schreib etwas …", text: $text, axis: .vertical).lineLimit(4...14)
            }
            .navigationTitle("Bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") {
                        saving = true
                        Task {
                            _ = await FeedModel.shared.edit(item, text: text)
                            dismiss()
                        }
                    }
                    .disabled(saving || text == (item.text ?? ""))
                }
            }
            .onAppear { text = item.text ?? "" }
        }
    }
}

/// Fremden Beitrag im eigenen Feed teilen, auf Wunsch mit einem Satz dazu.
struct FeedBoostView: View {
    let item: FeedItem
    @Environment(\.dismiss) private var dismiss
    @State private var comment = ""
    @State private var sending = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(item.boost?.name ?? item.authorName).font(.subheadline.bold())
                        if let text = item.text { Text(text).lineLimit(4).foregroundStyle(.secondary) }
                    }
                } footer: {
                    Text("Diesen Beitrag mit deinen Followern teilen?")
                }
                TextField("Kommentar dazu (optional)", text: $comment, axis: .vertical).lineLimit(1...6)
            }
            .navigationTitle("Im Feed teilen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Teilen") {
                        sending = true
                        Task {
                            if await FeedModel.shared.boost(item, comment: comment) { dismiss() } else { failed = true }
                            sending = false
                        }
                    }
                    .disabled(sending)
                }
            }
            .alert("Dieser Beitrag lässt sich nicht teilen", isPresented: $failed) { Button("OK") { dismiss() } }
        }
        .presentationDetents([.medium, .large])
    }
}
