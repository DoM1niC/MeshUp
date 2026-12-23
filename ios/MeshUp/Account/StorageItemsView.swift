import MeshUpCore
import SwiftUI

/// Medien eines Chats bzw. „Größer als 5 MB“ und „Weitergeleitet“ zum Aufräumen (StorageMediaScreen der App): Raster mit Vorschaubild,
/// Größe und Dauer. Antippen öffnet Fotos und Videos, „Auswählen“ (oder lang drücken) markiert mehrere; gelöscht wird nur auf diesem Gerät.
struct StorageItemsView: View {
    enum Filter: Equatable {
        case large
        case forwarded
        case chat(String)
    }

    let title: String
    let filter: Filter
    let changed: () async -> Void
    @Environment(AppModel.self) private var model
    @State private var items: [StorageItem]?
    /// Die Nachrichten dazu (für Vorschau und Großansicht), je Eintrag.
    @State private var messages = [String: ChatMessage]()
    @State private var sort = StorageSort.newest
    @State private var selecting = false
    @State private var selection = Set<String>()
    @State private var confirm = false
    @State private var lightbox: Open?
    @Namespace private var space

    private struct Open: Identifiable {
        let id: String
        let chat: String
    }

    private var sorted: [StorageItem] { StorageRules.sort(items ?? [], sort) }
    private var chosen: [StorageItem] { (items ?? []).filter { selection.contains($0.id) } }

    var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 110), spacing: 2)], spacing: 2) {
                ForEach(sorted) { item in
                    StorageTile(item: item, message: messages[item.id], selected: selecting ? selection.contains(item.id) : nil)
                        .lightboxSource(item.messageId)
                        .onTapGesture { tapped(item) }
                        .onLongPressGesture {
                            guard item.deletable else { return }
                            selecting = true
                            toggle(item)
                        }
                        .accessibilityAction(named: "Auswählen") {
                            selecting = true
                            toggle(item)
                        }
                }
            }
        }
        .environment(\.lightboxSpace, space)
        .overlay {
            if items == nil { ProgressView() } else if items?.isEmpty == true {
                ContentUnavailableView("Keine Medien auf diesem Gerät", systemImage: "photo.on.rectangle")
            }
        }
        .sensoryFeedback(.selection, trigger: selection)
        .navigationTitle(selecting ? String(localized: "\(selection.count) ausgewählt") : title)
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(selecting)
        .toolbar { toolbar }
        .confirmationDialog(selection.count == 1 ? String(localized: "1 Element löschen?") : String(localized: "\(selection.count) Elemente löschen?"),
                            isPresented: $confirm, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) { Task { await delete() } }
        } message: {
            Text("\(storageBytes(StorageRules.freed(chosen))) werden nur auf diesem Gerät gelöscht. Die Nachrichten bleiben im Chat: Fotos als Platzhalter, Videos und Dateien lassen sich von Geräten, die sie noch haben, erneut laden.")
        }
        .fullScreenCover(item: $lightbox) { open in
            ChatLightbox(chat: open.chat, startId: open.id, known: sorted.reversed().compactMap { $0.chat == open.chat ? messages[$0.id] : nil }.filter(GalleryMedia.isVisual)) { m in
                ChatJump.shared.pending[m.chat] = m.id
                ChatJump.open(m.chat) { lightbox = nil }
            }
        }
        .task { await load() }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarTrailing) {
            Menu {
                Picker("Sortieren", selection: $sort) {
                    Text("Neueste").tag(StorageSort.newest)
                    Text("Älteste").tag(StorageSort.oldest)
                    Text("Größte").tag(StorageSort.largest)
                }
            } label: { Image(systemName: "arrow.up.arrow.down") }
            .accessibilityLabel("Sortieren")
        }
        ToolbarItem(placement: .topBarTrailing) {
            Button(selecting ? "Fertig" : "Auswählen") {
                withAnimation(.snappy(duration: 0.2)) { selecting.toggle() }
                selection = []
            }
            .disabled(items?.contains(where: \.deletable) != true)
            .accessibilityIdentifier("storage.select")
        }
        if selecting {
            ToolbarItem(placement: .topBarLeading) {
                let all = Set((items ?? []).filter(\.deletable).map(\.id))
                Button(selection == all ? "Keine" : "Alle") { selection = selection == all ? [] : all }
            }
            ToolbarItem(placement: .bottomBar) {
                Button(role: .destructive) { confirm = true } label: {
                    Text(selection.isEmpty ? String(localized: "Löschen") : String(localized: "Löschen (\(storageBytes(StorageRules.freed(chosen))))"))
                }
                .tint(.red)
                .disabled(selection.isEmpty)
                .accessibilityIdentifier("storage.delete")
            }
        } else if let items, !items.isEmpty {
            ToolbarItem(placement: .status) {
                let size = storageBytes(StorageRules.freed(items))
                Text(items.count == 1 ? String(localized: "1 Element · \(size)") : String(localized: "\(items.count) Elemente · \(size)"))
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func tapped(_ item: StorageItem) {
        if !selecting, let m = messages[item.id], GalleryMedia.isVisual(m) {
            lightbox = Open(id: item.messageId, chat: item.chat)
        } else if item.deletable {
            selecting = true
            toggle(item)
        }
    }

    private func toggle(_ item: StorageItem) {
        guard item.deletable else { return }
        if selection.remove(item.id) == nil { selection.insert(item.id) }
    }

    private func load() async {
        guard let m = model.messenger else { return }
        let report = await m.storageReport()
        var list: [StorageItem] = switch filter {
        case .large: report.large
        case .forwarded: report.forwarded
        case .chat(let chat): report.items.filter { $0.chat == chat && $0.kind != nil }
        }
        // Medien gesperrter Chats erst nach dem Entsperren.
        let account = AccountModel.shared
        if !account.chatsUnlocked { list.removeAll { account.isLocked($0.chat) } }
        let store = m.store
        let wanted = list
        messages = await Task.detached { Dictionary(wanted.compactMap { i in store.message(i.messageId, chat: i.chat).map { (i.id, $0) } }, uniquingKeysWith: { a, _ in a }) }.value
        items = list
        selection = selection.intersection(list.map(\.id))
    }

    private func delete() async {
        let freed = await model.messenger?.deleteStorage(chosen) ?? 0
        selection = []
        selecting = false
        await load()
        await changed()
        await model.refresh()
        ChatManage.shared.show(String(localized: "\(storageBytes(freed)) freigegeben"))
    }
}

/// Kachel: Bild bzw. Symbol mit Namen, unten Größe (bei Videos auch die Dauer), oben rechts die Auswahl.
private struct StorageTile: View {
    let item: StorageItem
    let message: ChatMessage?
    /// nil = gerade wird nichts ausgewählt.
    let selected: Bool?
    @State private var thumb: UIImage?

    var body: some View {
        Color(.secondarySystemFill)
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                if let thumb {
                    Image(uiImage: thumb).resizable().scaledToFill()
                } else {
                    VStack(spacing: 6) {
                        Image(systemName: icon).font(.title2)
                        Text(item.name ?? label).font(.caption2).lineLimit(2).multilineTextAlignment(.center)
                    }
                    .foregroundStyle(.secondary)
                    .padding(8)
                }
            }
            .overlay { if selected == true { Color.black.opacity(0.3) } }
            .overlay(alignment: .bottomLeading) {
                MediaPill(text: item.kind == .video && item.durationMs > 0 ? MessageMedia.duration(Int64(item.durationMs)) + " · " + storageBytes(item.bytes) : storageBytes(item.bytes),
                          symbol: item.kind == .video ? "video.fill" : nil)
                    .padding(4)
            }
            .overlay(alignment: .topTrailing) {
                if let selected, item.deletable {
                    Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                        .font(.title3)
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, selected ? MeshTheme.accent : .white)
                        .shadow(radius: 2)
                        .padding(6)
                }
            }
            .clipped()
            .contentShape(Rectangle())
            .accessibilityElement()
            .accessibilityLabel("\(item.name ?? label), \(storageBytes(item.bytes)), \(AppModel.shared.name(of: item.chat))")
            .accessibilityAddTraits(selected == true ? [.isButton, .isSelected] : .isButton)
            .task(id: message?.id) { if let message, item.kind != .voice { thumb = await ChatImages.shared.preview(message, side: 64) } }
    }

    private var icon: String {
        switch item.kind {
        case .photo: "photo"
        case .video: "video"
        case .voice: "waveform"
        case .audio: "music.note"
        case .document: "doc"
        case .other, nil: "paperclip"
        }
    }

    private var label: String {
        switch item.kind {
        case .photo: String(localized: "Foto")
        case .video: String(localized: "Video")
        case .voice: String(localized: "Sprachnachricht")
        case .audio: String(localized: "Audio")
        case .document: String(localized: "Dokument")
        case .other, nil: String(localized: "Datei")
        }
    }
}
