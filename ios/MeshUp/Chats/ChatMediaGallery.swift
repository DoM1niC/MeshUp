import AVKit
import ImageIO
import MeshUpCore
import Photos
import SwiftUI

/// „Medien, Links und Doks“ eines Chats (ChatMedia.kt): Fotos und Videos als Raster nach Monaten, Links, Dokumente und
/// Musik; antippen öffnet groß (Wischen zwischen allen), „Im Chat zeigen“ springt zur Nachricht.
struct ChatMediaView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String
    let title: String
    let jump: (ChatMessage) -> Void
    @State private var tab = 0
    @State private var all: [ChatMessage] = []
    @State private var loaded = false
    @State private var lightbox: LightboxStart?
    @State private var forwarding: ChatMessage?
    @Namespace private var lightboxSpace

    struct LightboxStart: Identifiable {
        let id: String
    }

    private var media: [ChatMessage] { all.filter(GalleryMedia.isVisual) }
    private var links: [(ChatMessage, String)] {
        all.compactMap { m in
            if let l = m.link { return (m, l.url) }
            guard m.media == nil, let first = ChatLinks.find(m.text).first else { return nil }
            return (m, first.url)
        }
    }
    private var docs: [ChatMessage] {
        all.filter { m in
            // Lange Sprachnachrichten und Sticker-Pakete kommen als Datei, sind aber keine Dokumente.
            guard let f = m.media?.file, m.media?.viewOnce == nil, m.media?.sticker == nil, m.media?.voice == nil, m.media?.stickerPack == nil else { return false }
            return !f.isImage && !f.isVideo
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("Ansicht", selection: $tab) {
                    Text("Medien").tag(0)
                    Text("Links").tag(1)
                    Text("Doks").tag(2)
                }
                .pickerStyle(.segmented)
                .padding()
                switch tab {
                case 0: mediaGrid
                case 1: linkList
                default: docList
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task {
                all = await ChatsModel.shared.mediaMessages(chat)
                loaded = true
            }
            .fullScreenCover(item: $lightbox) { start in
                ChatLightbox(chat: chat, startId: start.id, known: media.reversed()) { m in
                    lightbox = nil
                    jump(m)
                    dismiss()
                }
            }
            .environment(\.lightboxSpace, lightboxSpace)
            .sheet(item: $forwarding) { m in ForwardTargetsSheet(message: m) }
        }
    }

    /// Lang drücken: Teilen, Weiterleiten, zur Nachricht.
    @ViewBuilder
    private func menu(_ m: ChatMessage) -> some View {
        if ShareOut.canShare(m) {
            Button {
                Task {
                    // Erst muss das Menü zu sein, sonst kann iOS das Teilen-Menü nicht zeigen.
                    try? await Task.sleep(for: .milliseconds(350))
                    if await !ShareOut.share(m) { ShareOutFailure.shared.show() }
                }
            } label: { Label("Teilen", systemImage: "square.and.arrow.up") }
        }
        if SelectionRules.isForwardable(m) {
            Button { forwarding = m } label: { Label("Weiterleiten", systemImage: "arrowshape.turn.up.right") }
        }
        Button { jump(m); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
    }

    private var mediaGrid: some View {
        let sections = Dictionary(grouping: media) { m in
            Calendar.current.dateInterval(of: .month, for: Date(timeIntervalSince1970: Double(m.receivedAt) / 1000))?.start ?? .distantPast
        }
        return ScrollView {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: 4), spacing: 2, pinnedViews: .sectionHeaders) {
                ForEach(sections.keys.sorted(by: >), id: \.self) { month in
                    Section {
                        ForEach(sections[month] ?? []) { m in
                            GalleryCell(message: m)
                                .lightboxSource(m.id)
                                .onTapGesture { lightbox = .init(id: m.id) }
                                .contextMenu { menu(m) }
                        }
                    } header: {
                        Text(Calendar.current.isDate(month, equalTo: Date(), toGranularity: .month) ? String(localized: "Diesen Monat")
                             : month.formatted(.dateTime.month(.wide).year()))
                            .font(.subheadline.bold())
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(.bar)
                    }
                }
            }
        }
        .overlay { if loaded && media.isEmpty { ContentUnavailableView("Keine Medien", systemImage: "photo.on.rectangle") } }
    }

    private var linkList: some View {
        List(links, id: \.0.id) { m, url in
            VStack(alignment: .leading, spacing: 6) {
                if let l = m.link { LinkCard(link: l) } else if let u = URL(string: url) {
                    Link(destination: u) { Text(url).lineLimit(2) }
                }
                Text(MessageText.time(m.receivedAt)).font(.caption2).foregroundStyle(.secondary)
            }
            .contextMenu {
                Button { UIPasteboard.general.string = url } label: { Label("Link kopieren", systemImage: "doc.on.doc") }
                menu(m)
            }
        }
        .listStyle(.plain)
        .overlay { if loaded && links.isEmpty { ContentUnavailableView("Keine Links", systemImage: "link") } }
    }

    private var docList: some View {
        List(docs) { m in
            if let f = m.media?.file {
                VStack(alignment: .leading, spacing: 4) {
                    if f.isAudio { MusicView(message: m, file: f) } else { FileView(message: m, file: f) }
                    Text(MessageText.time(m.receivedAt)).font(.caption2).foregroundStyle(.secondary)
                }
                .contextMenu { menu(m) }
            }
        }
        .listStyle(.plain)
        .overlay { if loaded && docs.isEmpty { ContentUnavailableView("Keine Dokumente", systemImage: "doc") } }
    }
}

/// Fotos und Videos einer Nachricht laden (eingebettet bzw. als Datei).
@MainActor
enum GalleryMedia {
    static func isVisual(_ m: ChatMessage) -> Bool {
        guard m.media?.viewOnce == nil, m.media?.sticker == nil else { return false }
        if m.hasImage { return true }
        guard let f = m.media?.file else { return false }
        return (f.isImage || f.isVideo) && !f.videoNote
    }

    static func isVideo(_ m: ChatMessage) -> Bool { !m.hasImage && m.media?.file?.isVideo == true }

    /// Bilddaten in voller Größe (eingebettetes Foto oder geladene Bilddatei).
    static func imageData(_ m: ChatMessage) async -> Data? {
        let model = AppModel.shared
        if m.hasImage { return await model.imageData(m) }
        guard let url = await model.fileURL(m) else { return nil }
        return try? Data(contentsOf: url)
    }

    static func image(_ m: ChatMessage) async -> UIImage? {
        guard let data = await imageData(m) else { return nil }
        return await Task.detached { UIImage(data: data) }.value
    }

    /// In der Mediathek sichern (nur hinzufügen – keine Leseberechtigung nötig). performChanges mit @Sendable: Photos ruft den
    /// Block auf seiner eigenen Warteschlange auf, nicht am Main Actor.
    static func saveToPhotos(_ image: UIImage) async -> Bool {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited, let data = await Task.detached(operation: { image.jpegData(compressionQuality: 0.95) }).value else { return false }
        return (try? await PHPhotoLibrary.shared().performChanges { @Sendable in PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: nil) }) != nil
    }

    static func saveToPhotos(_ m: ChatMessage) async -> Bool {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { return false }
        if isVideo(m) {
            guard let url = await AppModel.shared.fileURL(m) else { return false }
            return (try? await PHPhotoLibrary.shared().performChanges { @Sendable in
                PHAssetCreationRequest.forAsset().addResource(with: .video, fileURL: url, options: nil)
            }) != nil
        }
        guard let data = await imageData(m) else { return false }
        return (try? await PHPhotoLibrary.shared().performChanges { @Sendable in
            PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: nil)
        }) != nil
    }
}

/// Kachel im Raster: Vorschaubild, bei Videos Dauer.
struct GalleryCell: View {
    let message: ChatMessage
    @State private var thumb: UIImage?

    var body: some View {
        Color(.tertiarySystemFill)
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                if let thumb { Image(uiImage: thumb).resizable().scaledToFill() }
            }
            .overlay(alignment: .bottomLeading) {
                if GalleryMedia.isVideo(message), let f = message.media?.file {
                    Label(MessageMedia.duration(Int64(f.durationMs)), systemImage: "video.fill")
                        .font(.caption2.bold()).foregroundStyle(.white).shadow(radius: 2).padding(4)
                }
            }
            .clipped()
            .contentShape(Rectangle())
            .accessibilityLabel(GalleryMedia.isVideo(message) ? "Video" : "Foto")
            .task(id: message.id) {
                thumb = await ChatImages.shared.preview(message, side: 64)
            }
    }
}

/// Eine Seite: Foto mit Zoomen (Zwei-Finger bzw. Doppeltippen) oder Video mit Abspielen – das geht schon, bevor es geladen ist.
struct LightboxPage: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @State private var image: UIImage?
    @State private var playing = false

    var body: some View {
        ZStack {
            if let image {
                ZoomableImage(image: image)
            } else {
                ProgressView().tint(.white)
            }
            if GalleryMedia.isVideo(message) {
                Button { playing = true } label: {
                    Image(systemName: "play.circle.fill").font(.system(size: 64)).foregroundStyle(.white).shadow(radius: 4)
                }
                .accessibilityLabel("Abspielen")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: message.id) {
            if GalleryMedia.isVideo(message) {
                if let data = await model.thumbnail(message) { image = UIImage(data: data) }
            } else {
                if let data = await model.thumbnail(message), image == nil { image = UIImage(data: data) }
                image = await GalleryMedia.image(message) ?? image
                // Foto in Originalqualität noch nicht da: laden und, sobald fertig, zeigen (wie FileImageContent der App).
                if message.media?.file != nil, await model.fileURL(message) == nil {
                    await model.startDownload(message)
                    while !Task.isCancelled, await model.fileURL(message) == nil { try? await Task.sleep(for: .seconds(1)) }
                    image = await GalleryMedia.image(message) ?? image
                }
            }
        }
        .fullScreenCover(isPresented: $playing) { VideoScreen(video: .chat(message, model)) }
    }
}
