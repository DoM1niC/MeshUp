import MeshUpCore
import PhotosUI
import SwiftUI

// Eigene Sticker wie in der App (ui/chat/StickerViews.kt): Sticker-Fach mit „Erstellen“, Emoji-Filter, „Zuletzt benutzt“,
// Favoriten und eigenen Paketen; Antippen sendet. Langer Druck: senden, Favorit, in ein Paket, aus dem Paket, verschieben,
// aus „Zuletzt“ entfernen, löschen. Pakete anlegen, teilen, umbenennen, löschen. Kern: Chats/Messenger+Stickers.swift.

@MainActor
@Observable
final class StickerModel {
    static let shared = StickerModel()

    private(set) var stickers = [MySticker]()
    private(set) var packs = [MyStickerPack]()
    private var images = [String: UIImage]()

    private var messenger: Messenger? { AppModel.shared.messenger }

    func reload() async {
        guard let m = messenger else { return }
        let s = await m.myStickers()
        let p = await m.myStickerPacks()
        if s != stickers { stickers = s }
        if p != packs { packs = p }
    }

    var recent: [MySticker] { stickers.filter { $0.usedAt > 0 }.sorted { $0.usedAt > $1.usedAt }.prefix(24).map { $0 } }
    var favorites: [MySticker] { stickers.filter(\.favorite) }
    func sticker(_ id: String) -> MySticker? { stickers.first { $0.id == id } }
    var emojis: [String] {
        var seen = Set<String>()
        return stickers.compactMap(\.emoji).flatMap { $0.map(String.init) }.filter { seen.insert($0).inserted }
    }

    func image(_ id: String) async -> UIImage? {
        if let i = images[id] { return i }
        guard let data = await messenger?.myStickerData(id), let image = UIImage(data: data) else { return nil }
        images[id] = image
        return image
    }

    func send(_ id: String, to chat: String) async {
        // Aus dem offenen Thread: dorthin (Media/AppModel+Media.swift).
        do { try await AppModel.shared.inOpenThread(chat) { try await messenger?.sendMySticker(id, to: chat) } } catch {
            MediaModel.shared.error = error.localizedDescription
        }
        await reload()
    }
}

/// Bild eines eigenen Stickers (lädt aus dem Speicher, mit Cache).
struct MyStickerImage: View {
    let id: String
    var size: CGFloat = 72
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() } else { Color.clear }
        }
        .frame(width: size, height: size)
        .task(id: id) { image = await StickerModel.shared.image(id) }
    }
}

// ---------------------------------------------------------------- Sticker-Fach

struct StickerPanel: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Chat, in den Antippen sendet (nil = nur verwalten).
    let chat: String?
    @State private var stickers = StickerModel.shared
    @State private var filter: String?
    @State private var picking = false
    @State private var picked: PhotosPickerItem?
    @State private var creating: IdentifiedImage?
    @State private var newPack = false
    @State private var newPackName = ""
    @State private var renaming: MyStickerPack?
    @State private var renameText = ""
    @State private var deleting: MyStickerPack?

    private let columns = [GridItem(.adaptive(minimum: 72), spacing: 10)]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if !stickers.emojis.isEmpty { emojiFilter }
                    if let filter {
                        section("Sticker mit \(filter)", stickers.stickers.filter { $0.emoji?.contains(filter) == true }.map(\.id), pack: nil)
                    } else {
                        if !stickers.recent.isEmpty { section("Zuletzt benutzt", stickers.recent.map(\.id), pack: nil, recent: true) }
                        if !stickers.favorites.isEmpty { section("Favoriten", stickers.favorites.map(\.id), pack: nil) }
                        ForEach(stickers.packs) { p in section(LocalizedStringKey(p.name), p.stickers, pack: p) }
                        let loose = Set(stickers.packs.flatMap(\.stickers)).union(stickers.favorites.map(\.id))
                        let others = stickers.stickers.filter { !loose.contains($0.id) }.map(\.id)
                        if !others.isEmpty { section("Weitere eigene Sticker", others, pack: nil) }
                        if stickers.stickers.isEmpty {
                            ContentUnavailableView("Noch keine Sticker", systemImage: "face.smiling",
                                                   description: Text("Erstelle einen aus einem Foto oder füge ein geteiltes Paket hinzu."))
                        }
                    }
                }
                .padding()
            }
            .navigationTitle("Sticker")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Fertig") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button { picking = true } label: { Label("Erstellen", systemImage: "scissors") }
                        Button { newPackName = ""; newPack = true } label: { Label("Neues Paket", systemImage: "plus.square.on.square") }
                    } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Sticker erstellen oder Paket anlegen")
                    .accessibilityIdentifier("stickers.add")
                }
            }
            .photosPicker(isPresented: $picking, selection: $picked, matching: .images)
            .onChange(of: picked) { _, item in
                guard let item else { return }
                picked = nil
                Task {
                    if let data = try? await item.loadTransferable(type: Data.self), let image = UIImage(data: data) {
                        creating = IdentifiedImage(image: image)
                    }
                }
            }
            .fullScreenCover(item: $creating) { c in
                StickerCreatorView(image: c.image, chat: chat) { sent in if sent { dismiss() } }
            }
            .alert("Neues Paket", isPresented: $newPack) {
                TextField("Name", text: $newPackName)
                Button("Abbrechen", role: .cancel) {}
                Button("Anlegen") {
                    let name = newPackName
                    Task { await model.messenger?.createStickerPack(name); await stickers.reload() }
                }
            }
            .alert("Paket umbenennen", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
                TextField("Name", text: $renameText)
                Button("Abbrechen", role: .cancel) {}
                Button("Sichern") {
                    if let p = renaming { let name = renameText; Task { await model.messenger?.renameStickerPack(p.id, name); await stickers.reload() } }
                }
            }
            .confirmationDialog("Paket löschen? Die Sticker bleiben in deinen Stickern.", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                                titleVisibility: .visible) {
                Button("Löschen", role: .destructive) {
                    if let p = deleting { Task { await model.messenger?.deleteStickerPack(p.id); await stickers.reload() } }
                }
            }
        }
        .task { await stickers.reload() }
        .presentationDetents([.medium, .large])
    }

    private var emojiFilter: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(stickers.emojis, id: \.self) { e in
                    Button(e) { filter = filter == e ? nil : e }
                        .font(.title3)
                        .padding(6)
                        .background(filter == e ? Color.accentColor.opacity(0.2) : Color(.secondarySystemBackground), in: Capsule())
                        .buttonStyle(.plain)
                }
            }
        }
    }

    private func section(_ title: LocalizedStringKey, _ ids: [String], pack: MyStickerPack?, recent: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(title).font(.subheadline.bold()).foregroundStyle(.secondary)
                Spacer()
                if let pack {
                    Menu {
                        if let chat, !chat.isNetChat {
                            Button { share(pack, chat) } label: { Label("Paket teilen", systemImage: "square.and.arrow.up") }
                        }
                        Button { renameText = pack.name; renaming = pack } label: { Label("Umbenennen", systemImage: "pencil") }
                        Button(role: .destructive) { deleting = pack } label: { Label("Löschen", systemImage: "trash") }
                    } label: { Image(systemName: "ellipsis.circle") }
                    .accessibilityLabel("Paket \(pack.name)")
                }
            }
            if ids.isEmpty {
                Text("Leer – füge über langen Druck auf einen Sticker welche hinzu.").font(.caption).foregroundStyle(.secondary)
            }
            LazyVGrid(columns: columns, spacing: 10) {
                ForEach(ids, id: \.self) { id in
                    Button {
                        guard let chat else { return }
                        Task { await stickers.send(id, to: chat) }
                        dismiss()
                    } label: { MyStickerImage(id: id) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(stickers.sticker(id)?.emoji.map { "Sticker \($0)" } ?? String(localized: "Sticker"))
                    .accessibilityIdentifier("stickers.item")
                    .contextMenu { menu(id, pack: pack, recent: recent) }
                }
            }
        }
    }

    @ViewBuilder
    private func menu(_ id: String, pack: MyStickerPack?, recent: Bool) -> some View {
        let m = model.messenger
        if let chat {
            Button { Task { await stickers.send(id, to: chat) }; dismiss() } label: { Label("Senden", systemImage: "paperplane") }
        }
        let fav = stickers.sticker(id)?.favorite == true
        Button { Task { await m?.setStickerFavorite(id, !fav); await stickers.reload() } } label: {
            Label(fav ? "Aus Favoriten entfernen" : "Zu Favoriten", systemImage: fav ? "star.slash" : "star")
        }
        Menu {
            ForEach(stickers.packs.filter { $0.id != pack?.id }) { p in
                Button(p.name) { Task { await m?.addStickerToPack(id, pack: p.id); await stickers.reload() } }
            }
        } label: { Label("In ein Paket", systemImage: "plus.square.on.square") }
        if let pack {
            Button { Task { await m?.moveStickerInPack(id, pack: pack.id, up: true); await stickers.reload() } } label: { Label("Nach vorn", systemImage: "arrow.left") }
            Button { Task { await m?.moveStickerInPack(id, pack: pack.id, up: false); await stickers.reload() } } label: { Label("Nach hinten", systemImage: "arrow.right") }
            Button { Task { await m?.removeStickerFromPack(id, pack: pack.id); await stickers.reload() } } label: { Label("Aus dem Paket entfernen", systemImage: "minus.circle") }
        }
        if recent {
            Button { Task { await m?.forgetRecentSticker(id); await stickers.reload() } } label: { Label("Aus „Zuletzt“ entfernen", systemImage: "clock.badge.xmark") }
        }
        Button(role: .destructive) { Task { await m?.deleteMySticker(id); await stickers.reload() } } label: { Label("Sticker löschen", systemImage: "trash") }
    }

    private func share(_ pack: MyStickerPack, _ chat: String) {
        Task {
            do {
                try await model.messenger?.shareStickerPack(pack.id, to: chat)
                dismiss()
            } catch {
                MediaModel.shared.error = error.localizedDescription
            }
        }
    }
}

// ---------------------------------------------------------------- Sticker in der Nachricht

/// Antippen eines Stickers im Chat: groß, mit Emoji, Paket und Ersteller; „Zu Favoriten“ und „Zu Sticker-Paket hinzufügen“.
struct StickerDetailSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    @State private var image: UIImage?
    @State private var favorite = false
    @State private var stickers = StickerModel.shared
    @State private var note: String?

    var body: some View {
        let info = message.media?.sticker
        NavigationStack {
            VStack(spacing: 14) {
                Group {
                    if let image { Image(uiImage: image).resizable().scaledToFit() } else { Text(info?.emoji ?? "🙂").font(.system(size: 120)) }
                }
                .frame(width: 220, height: 220)
                if let e = info?.emoji, !e.isEmpty { Text(e).font(.title) }
                if let pack = info?.packName { Text(pack).font(.headline) }
                if let publisher = info?.publisher { Text(publisher).font(.subheadline).foregroundStyle(.secondary) }
                if info?.lottie != true {
                    Button {
                        Task {
                            if favorite, let id = await stickerId() { await model.messenger?.setStickerFavorite(id, false) } else {
                                await model.messenger?.saveSticker(from: message, favorite: true)
                            }
                            favorite.toggle()
                            await stickers.reload()
                        }
                    } label: {
                        Label(favorite ? "Aus Favoriten entfernen" : "Zu Favoriten", systemImage: favorite ? "star.slash" : "star")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("sticker.favorite")
                    Menu {
                        ForEach(stickers.packs) { p in
                            Button(p.name) { Task { await add(to: p.id, name: p.name) } }
                        }
                        Button { Task { await addToNewPack() } } label: { Label("Neues Paket", systemImage: "plus") }
                    } label: {
                        Label("Zu Sticker-Paket hinzufügen", systemImage: "plus.square.on.square").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                } else {
                    Text("Animierte Lottie-Sticker kann diese Version nicht speichern.").font(.footnote).foregroundStyle(.secondary)
                }
                if let note { Text(note).font(.footnote).foregroundStyle(.secondary) }
                Spacer()
            }
            .padding()
            .navigationTitle("Sticker")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .task {
            if let data = await model.imageData(message) { image = UIImage(data: data) }
            else if let url = await model.fileURL(message) { image = UIImage(contentsOfFile: url.path) }
            favorite = await model.messenger?.stickerIsFavorite(message) ?? false
            await stickers.reload()
        }
    }

    private func stickerId() async -> String? {
        guard let data = await model.imageData(message) else { return nil }
        return Crypto.sha256(data).hex
    }

    private func add(to pack: String, name: String) async {
        let saved = await model.messenger?.saveSticker(from: message, favorite: false, pack: pack)
        note = saved == nil ? String(localized: "Sticker lässt sich nicht speichern") : String(localized: "Zu „\(name)“ hinzugefügt")
        await stickers.reload()
    }

    private func addToNewPack() async {
        guard let id = await model.messenger?.createStickerPack(String(localized: "Meine Sticker")) else { return }
        await add(to: id, name: String(localized: "Meine Sticker"))
    }
}

/// „Hinzufügen“ unter der Paketkarte: legt das geteilte Paket bei den eigenen Stickern an (danach „Hinzugefügt“). Ein Paket als
/// Datei lädt erst und wird dann hinzugefügt.
struct StickerPackAddButton: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @State private var installed = false
    @State private var working = false
    @State private var note: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if installed {
                Label("Hinzugefügt", systemImage: "checkmark.circle.fill").font(.caption.bold()).foregroundStyle(.green)
            } else if message.chat.isNetChat {
                EmptyView()
            } else {
                Button {
                    Task { await install() }
                } label: {
                    if working { ProgressView().controlSize(.small) } else { Text("Hinzufügen") }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(working)
                .accessibilityIdentifier("stickerpack.add")
            }
            if let note { Text(note).font(.caption2).foregroundStyle(.secondary) }
        }
        .task(id: message.id) { installed = await model.messenger?.stickerPackInstalled(message) ?? false }
    }

    private func install() async {
        guard let m = model.messenger else { return }
        working = true
        defer { working = false }
        if message.media?.stickerPack?.fileId != nil, await m.fileURL(of: message) == nil {
            await m.startDownload(of: message)
            note = String(localized: "Paket wird geladen …")
            for _ in 0..<240 {
                try? await Task.sleep(for: .milliseconds(500))
                if await m.fileURL(of: message) != nil { break }
            }
        }
        if let n = await m.installStickerPack(from: message) {
            installed = n > 0
            note = n > 0 ? String(localized: "\(n) Sticker hinzugefügt") : String(localized: "Keine brauchbaren Sticker im Paket")
            await StickerModel.shared.reload()
        } else {
            note = String(localized: "Paket noch nicht da – später noch einmal versuchen")
        }
    }
}

/// „Sticker“ im Anhang-Menü (Hook in Media/MediaComposer.swift).
struct StickerPanelPresenter: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var isPresented: Bool

    func body(content: Content) -> some View {
        content.sheet(isPresented: $isPresented) { StickerPanel(chat: model.openChat) }
    }
}
