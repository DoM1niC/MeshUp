import MeshUpCore
import PhotosUI
import SwiftUI

// Eigene Sticker wie in der App (ui/chat/StickerViews.kt): Sticker-Fach mit „Erstellen“, Emoji-Filter, „Zuletzt benutzt“,
// Favoriten und eigenen Paketen; Antippen sendet. Langer Druck: senden, Favorit, in ein Paket, aus dem Paket, verschieben,
// aus „Zuletzt“ entfernen, löschen. Pakete anlegen, teilen, umbenennen, verschieben, löschen. Das Fach zeigt Standbilder,
// Animierte tragen einen Punkt; die Vorschau beim langen Druck spielt. Kern: Chats/Messenger+Stickers.swift, Ansicht:
// StickerPlayer.swift.

@MainActor
@Observable
final class StickerModel {
    static let shared = StickerModel()

    private(set) var stickers = [MySticker]()
    private(set) var packs = [MyStickerPack]()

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

    /// Standbild für den Status-Editor.
    func image(_ id: String) async -> UIImage? {
        await StickerCache.shared.still(.own(id), pixel: 512).map { UIImage(cgImage: $0.image) }
    }

    func send(_ id: String, to chat: String, replyTo: String? = nil) async {
        // Aus dem offenen Thread: dorthin (Media/AppModel+Media.swift).
        do { try await AppModel.shared.inOpenThread(chat) { try await messenger?.sendMySticker(id, to: chat, replyTo: replyTo) } } catch {
            MediaModel.shared.error = error.localizedDescription
        }
        await reload()
    }

    /// Sticker einer Nachricht in ein eigenes Paket (nil = neues); Name des Pakets, nil = der Sticker ist nicht auf dem Gerät.
    func add(_ message: ChatMessage, to pack: String?) async -> String? {
        guard let messenger, let data = await messenger.stickerData(of: message), !data.isEmpty else { return nil }
        let fresh = String(localized: "Meine Sticker")
        var target = pack
        if target == nil { target = await messenger.createStickerPack(fresh) }
        guard let target, await messenger.saveSticker(from: message, favorite: false, pack: target) != nil else { return nil }
        await reload()
        return packs.first { $0.id == target }?.name ?? fresh
    }

    /// „Zu Favoriten“ aus einer Nachricht (Langdruck-Menü).
    func addFavorite(_ message: ChatMessage) async {
        if await messenger?.saveSticker(from: message, favorite: true) == nil {
            MediaModel.shared.error = String(localized: "Der Sticker ist (noch) nicht auf diesem Gerät")
        }
        await reload()
    }
}

// ---------------------------------------------------------------- Sticker-Fach

struct StickerPanel: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Chat, in den Antippen sendet (nil = nur verwalten).
    let chat: String?
    /// Antwort, die der nächste Sticker wird.
    var replyTo: Binding<ChatMessage?> = .constant(nil)
    /// Im Fach unter der Eingabe (Chats/ChatComposer.swift): ohne Kopf, bleibt nach dem Senden offen.
    var embedded = false
    @State private var stickers = StickerModel.shared
    @State private var filter: String?
    @State private var picking = false
    @State private var picked: PhotosPickerItem?
    @State private var creating: IdentifiedImage?
    /// Kamera für einen neuen Sticker; das Bild geht erst weiter, wenn sie ganz zu ist.
    @State private var shooting = false
    @State private var shot: UIImage?
    @State private var newPack = false
    @State private var newPackName = ""
    /// Sticker, der gleich in das neue Paket soll.
    @State private var newPackSticker: String?
    @State private var renaming: MyStickerPack?
    @State private var renameText = ""
    @State private var deleting: MyStickerPack?

    private let columns = [GridItem(.adaptive(minimum: 72), spacing: 10)]

    var body: some View {
        Group {
            if embedded {
                list
            } else {
                NavigationStack {
                    list
                        .navigationTitle("Sticker")
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { Button("Fertig") { dismiss() } }
                            ToolbarItem(placement: .primaryAction) { addMenu }
                        }
                }
                .presentationDetents([.medium, .large])
            }
        }
        .task { await stickers.reload() }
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
        .fullScreenCover(isPresented: $shooting, onDismiss: {
            if let shot { creating = IdentifiedImage(image: shot) }
            shot = nil
        }) {
            CameraScreen(modes: [.photo]) { media in
                if case .photo(let image) = media { shot = image }
            }
        }
        .fullScreenCover(item: $creating) { c in
            StickerCreatorView(image: c.image, chat: chat, replyTo: replyTo) { sent in if sent { close() } }
        }
        .alert("Neues Paket", isPresented: $newPack) {
            TextField("Name", text: $newPackName)
            Button("Abbrechen", role: .cancel) {}
            Button("Anlegen") {
                let name = newPackName, sticker = newPackSticker
                Task {
                    let pack = await model.messenger?.createStickerPack(name)
                    if let sticker, let pack { await model.messenger?.addStickerToPack(sticker, pack: pack) }
                    await stickers.reload()
                }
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

    private var addMenu: some View {
        Menu {
            Section("Sticker erstellen") {
                Button { picking = true } label: { Label("Aus Fotos", systemImage: "photo.on.rectangle") }
                    .accessibilityIdentifier("stickers.gallery")
                Button {
                    if ChatCameraFlow.available { shooting = true } else { MediaModel.shared.error = String(localized: "Kamera nicht verfügbar") }
                } label: { Label("Mit der Kamera", systemImage: "camera") }
                .accessibilityIdentifier("stickers.camera")
            }
            Button { newPackName = ""; newPackSticker = nil; newPack = true } label: { Label("Neues Paket", systemImage: "plus.square.on.square") }
        } label: { Image(systemName: "plus").frame(minWidth: 36, minHeight: 36).contentShape(Rectangle()) }
        .accessibilityLabel("Sticker erstellen oder Paket anlegen")
        .accessibilityIdentifier("stickers.add")
    }

    private var list: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if embedded {
                    HStack {
                        emojiFilter
                        addMenu
                    }
                } else if !stickers.emojis.isEmpty {
                    emojiFilter
                }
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
    }

    /// Fertig: das Blatt schließt; das Fach unter der Eingabe bleibt offen.
    private func close() {
        if !embedded { dismiss() }
    }

    private var emojiFilter: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(stickers.emojis, id: \.self) { e in
                    Button(e) { filter = filter == e ? nil : e }
                        .font(.title3)
                        .padding(6)
                        .background(filter == e ? MeshTheme.accent.opacity(0.2) : Color(.secondarySystemBackground), in: Capsule())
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
                        if stickers.packs.first?.id != pack.id {
                            Button { movePack(pack, up: true) } label: { Label("Nach vorn", systemImage: "arrow.up") }
                                .accessibilityIdentifier("stickers.pack.up")
                        }
                        if stickers.packs.last?.id != pack.id {
                            Button { movePack(pack, up: false) } label: { Label("Nach hinten", systemImage: "arrow.down") }
                                .accessibilityIdentifier("stickers.pack.down")
                        }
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
                        send(id)
                    } label: { StickerView(source: .own(id), side: 72, marksAnimated: true, emoji: stickers.sticker(id)?.emoji) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(stickers.sticker(id)?.emoji.map { "Sticker \($0)" } ?? String(localized: "Sticker"))
                    .accessibilityIdentifier("stickers.item")
                    .contextMenu { menu(id, pack: pack, recent: recent) } preview: {
                        StickerView(source: .own(id), side: 220, playing: true, emoji: stickers.sticker(id)?.emoji).padding()
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func menu(_ id: String, pack: MyStickerPack?, recent: Bool) -> some View {
        let m = model.messenger
        if chat != nil {
            Button { send(id) } label: { Label("Senden", systemImage: "paperplane") }
        }
        let fav = stickers.sticker(id)?.favorite == true
        Button { Task { await m?.setStickerFavorite(id, !fav); await stickers.reload() } } label: {
            Label(fav ? "Aus Favoriten entfernen" : "Zu Favoriten", systemImage: fav ? "star.slash" : "star")
        }
        Menu {
            ForEach(stickers.packs.filter { $0.id != pack?.id }) { p in
                Button(p.name) { Task { await m?.addStickerToPack(id, pack: p.id); await stickers.reload() } }
            }
            Button { newPackName = ""; newPackSticker = id; newPack = true } label: { Label("Neues Paket", systemImage: "plus") }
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

    private func send(_ id: String) {
        guard let chat else { return }
        let reply = replyTo.wrappedValue?.id
        replyTo.wrappedValue = nil
        Task { await stickers.send(id, to: chat, replyTo: reply) }
        close()
    }

    private func movePack(_ pack: MyStickerPack, up: Bool) {
        Task {
            await model.messenger?.moveStickerPack(pack.id, up: up)
            await stickers.reload()
        }
    }

    private func share(_ pack: MyStickerPack, _ chat: String) {
        Task {
            do {
                try await model.messenger?.shareStickerPack(pack.id, to: chat)
                close()
            } catch {
                MediaModel.shared.error = error.localizedDescription
            }
        }
    }
}

// ---------------------------------------------------------------- Sticker in der Nachricht

/// Antippen eines Stickers im Chat: groß (animiert), mit Emoji, Paket und Ersteller; „Zu Favoriten“ und „Zu Sticker-Paket
/// hinzufügen“ – auch für Lottie und Sticker als Datei, sobald sie geladen sind.
struct StickerDetailSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    /// Medium liegt auf dem Gerät.
    let ready: Bool
    var placeholder: UIImage?
    /// Der Sticker in der eigenen Sammlung (SHA-256 des Mediums); nil = Medium fehlt noch.
    @State private var id: String?
    @State private var stickers = StickerModel.shared
    @State private var note: String?

    private var favorite: Bool { id.flatMap(stickers.sticker)?.favorite == true }

    var body: some View {
        let info = message.media?.sticker
        NavigationStack {
            // Auf halber Höhe passt nicht immer alles hinein.
            ScrollView {
                VStack(spacing: 14) {
                    StickerView(source: .message(message, ready: ready), side: 220, playing: true, placeholder: placeholder, emoji: info?.emoji)
                        .accessibilityElement()
                        .accessibilityLabel(MessageMedia.stickerLabel(info))
                        .accessibilityIdentifier("sticker.large")
                    if let e = info?.emoji, !e.isEmpty { Text(e).font(.title) }
                    if let pack = info?.packName { Text(pack).font(.headline) }
                    if let publisher = info?.publisher { Text(publisher).font(.subheadline).foregroundStyle(.secondary) }
                    Group {
                        Button {
                            Task { await toggleFavorite() }
                        } label: {
                            Label(favorite ? "Aus Favoriten entfernen" : "Zu Favoriten", systemImage: favorite ? "star.slash" : "star")
                                .frame(maxWidth: .infinity)
                        }
                        .prominentButton()
                        .accessibilityIdentifier("sticker.favorite")
                        Menu {
                            ForEach(stickers.packs) { p in
                                Button(p.name) { Task { await add(to: p.id) } }
                            }
                            Button { Task { await add(to: nil) } } label: { Label("Neues Paket", systemImage: "plus") }
                        } label: {
                            Label("Zu Sticker-Paket hinzufügen", systemImage: "plus.square.on.square").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }
                    .disabled(id == nil)
                    if let note { Text(note).font(.footnote).foregroundStyle(.secondary) }
                }
                .padding()
            }
            .navigationTitle("Sticker")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .task(id: ready) {
            let messenger = model.messenger, message = message
            id = await Task.detached { await messenger?.stickerData(of: message).map { Crypto.sha256($0).hex } }.value
            await stickers.reload()
        }
    }

    private func toggleFavorite() async {
        if favorite, let id {
            await model.messenger?.setStickerFavorite(id, false)
        } else if await model.messenger?.saveSticker(from: message, favorite: true) == nil {
            note = String(localized: "Der Sticker ist (noch) nicht auf diesem Gerät")
        }
        await stickers.reload()
    }

    private func add(to pack: String?) async {
        let name = await stickers.add(message, to: pack)
        note = name.map { String(localized: "Zu „\($0)“ hinzugefügt") } ?? String(localized: "Sticker lässt sich nicht speichern")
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
    @Binding var replyTo: ChatMessage?

    func body(content: Content) -> some View {
        content.sheet(isPresented: $isPresented) { StickerPanel(chat: model.openChat, replyTo: $replyTo) }
    }
}
