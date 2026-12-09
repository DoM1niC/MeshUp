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
            guard let f = m.media?.file, m.media?.viewOnce == nil, m.media?.sticker == nil else { return false }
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
                MediaLightbox(items: media.reversed(), startId: start.id, chat: chat) { m in
                    lightbox = nil
                    jump(m)
                    dismiss()
                }
            }
        }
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
                                .onTapGesture { lightbox = .init(id: m.id) }
                                .contextMenu {
                                    Button { jump(m); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                                }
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
                Button { jump(m); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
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
                .contextMenu {
                    Button { jump(m); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                }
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

    /// In der Mediathek sichern (nur hinzufügen – keine Leseberechtigung nötig).
    static func saveToPhotos(_ m: ChatMessage) async -> Bool {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { return false }
        if isVideo(m) {
            guard let url = await AppModel.shared.fileURL(m) else { return false }
            return (try? await PHPhotoLibrary.shared().performChanges {
                PHAssetCreationRequest.forAsset().addResource(with: .video, fileURL: url, options: nil)
            }) != nil
        }
        guard let data = await imageData(m) else { return false }
        return (try? await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: nil)
        }) != nil
    }

    /// Angaben zum Bild (wie „Details“ der App): Größe, Auflösung, Aufnahmedatum, Kamera, Ort.
    static func details(_ m: ChatMessage) async -> [(LocalizedStringKey, String)] {
        var out = [(LocalizedStringKey, String)]()
        out.append(("Gesendet", Date(timeIntervalSince1970: Double(m.sentAt) / 1000).formatted(date: .abbreviated, time: .shortened)))
        if let f = m.media?.file {
            out.append(("Datei", f.name))
            out.append(("Größe", ByteCountFormatter.string(fromByteCount: f.size, countStyle: .file)))
            if f.width > 0 { out.append(("Auflösung", "\(f.width) × \(f.height)")) }
            if f.durationMs > 0 { out.append(("Dauer", MessageMedia.duration(Int64(f.durationMs)))) }
        } else if m.imageWidth > 0 {
            out.append(("Auflösung", "\(m.imageWidth) × \(m.imageHeight)"))
        }
        guard !isVideo(m), let data = await imageData(m), let src = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any] else { return out }
        if m.media?.file == nil { out.append(("Größe", ByteCountFormatter.string(fromByteCount: Int64(data.count), countStyle: .file))) }
        let exif = props[kCGImagePropertyExifDictionary] as? [CFString: Any]
        let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any]
        let gps = props[kCGImagePropertyGPSDictionary] as? [CFString: Any]
        if let taken = exif?[kCGImagePropertyExifDateTimeOriginal] as? String { out.append(("Aufgenommen", taken)) }
        let camera = [tiff?[kCGImagePropertyTIFFMake] as? String, tiff?[kCGImagePropertyTIFFModel] as? String].compactMap { $0 }.joined(separator: " ")
        if !camera.isEmpty { out.append(("Kamera", camera)) }
        if let lat = gps?[kCGImagePropertyGPSLatitude] as? Double, let lon = gps?[kCGImagePropertyGPSLongitude] as? Double {
            let ns = (gps?[kCGImagePropertyGPSLatitudeRef] as? String) == "S" ? -1.0 : 1.0
            let ew = (gps?[kCGImagePropertyGPSLongitudeRef] as? String) == "W" ? -1.0 : 1.0
            out.append(("Ort", String(format: "%.5f, %.5f", lat * ns, lon * ew)))
        }
        return out
    }
}

/// Kachel im Raster: Vorschaubild, bei Videos Dauer.
struct GalleryCell: View {
    @Environment(AppModel.self) private var model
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
                if message.hasImage, let data = await model.imageData(message) {
                    thumb = await Task.detached { UIImage(data: data)?.preparingThumbnail(of: CGSize(width: 300, height: 300)) }.value
                } else if let data = await model.thumbnail(message) {
                    thumb = UIImage(data: data)
                }
            }
    }
}

/// Großansicht mit Wischen zwischen allen Fotos und Videos des Chats: Zoomen, Teilen, In Fotos sichern, Festlegen als
/// (Profilbild, Chat-Hintergrund), Details, Im Chat zeigen.
struct MediaLightbox: View {
    @Environment(\.dismiss) private var dismiss
    let items: [ChatMessage]
    let startId: String
    let chat: String?
    let showInChat: (ChatMessage) -> Void
    @State private var current: String = ""
    @State private var details: [(LocalizedStringKey, String)]?
    @State private var setAs: SetAsTarget?
    @State private var toast: String?

    enum SetAsTarget: Identifiable {
        case avatar(UIImage), chatWallpaper(UIImage), defaultWallpaper(UIImage)
        var id: Int {
            switch self {
            case .avatar: return 0
            case .chatWallpaper: return 1
            case .defaultWallpaper: return 2
            }
        }
        var image: UIImage {
            switch self {
            case .avatar(let i), .chatWallpaper(let i), .defaultWallpaper(let i): return i
            }
        }
    }

    private var message: ChatMessage? { items.first { $0.id == current } }

    var body: some View {
        NavigationStack {
            TabView(selection: $current) {
                ForEach(items) { m in
                    LightboxPage(message: m).tag(m.id)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .background(Color.black.ignoresSafeArea())
            .toolbarBackground(.black, for: .navigationBar, .bottomBar)
            .toolbarBackground(.visible, for: .navigationBar, .bottomBar)
            .toolbarColorScheme(.dark, for: .navigationBar, .bottomBar)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Schließen") { dismiss() } }
                ToolbarItem(placement: .principal) {
                    if let m = message {
                        Text(Date(timeIntervalSince1970: Double(m.receivedAt) / 1000).formatted(date: .abbreviated, time: .shortened))
                            .font(.subheadline).foregroundStyle(.white)
                    }
                }
                ToolbarItemGroup(placement: .bottomBar) {
                    if let m = message {
                        Button { Task { if await !ShareOut.share(m) { ShareOutFailure.shared.show() } } } label: { Image(systemName: "square.and.arrow.up") }
                            .accessibilityLabel("Teilen")
                        Spacer()
                        Button {
                            Task { toast = await GalleryMedia.saveToPhotos(m) ? String(localized: "In Fotos gesichert") : String(localized: "Sichern nicht möglich") }
                        } label: { Image(systemName: "square.and.arrow.down") }
                            .accessibilityLabel("In Fotos sichern")
                        Spacer()
                        Menu {
                            if !GalleryMedia.isVideo(m) {
                                Menu {
                                    Button("Profilbild") { prepare(m) { .avatar($0) } }
                                    if chat != nil { Button("Hintergrund dieses Chats") { prepare(m) { .chatWallpaper($0) } } }
                                    Button("Standard-Hintergrund") { prepare(m) { .defaultWallpaper($0) } }
                                } label: { Label("Festlegen als", systemImage: "photo.badge.checkmark") }
                            }
                            Button { Task { details = await GalleryMedia.details(m) } } label: { Label("Details", systemImage: "info.circle") }
                            Button { showInChat(m) } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                        } label: { Image(systemName: "ellipsis.circle") }
                            .accessibilityLabel("Mehr")
                    }
                }
            }
            .overlay(alignment: .bottom) {
                if let toast {
                    Text(toast).font(.footnote).padding(.horizontal, 14).padding(.vertical, 8)
                        .background(Capsule().fill(.regularMaterial)).padding(.bottom, 20)
                        .task {
                            try? await Task.sleep(for: .seconds(2))
                            self.toast = nil
                        }
                }
            }
            .sheet(isPresented: Binding(get: { details != nil }, set: { if !$0 { details = nil } })) {
                NavigationStack {
                    List(Array((details ?? []).enumerated()), id: \.offset) { _, row in
                        LabeledContent(row.0, value: row.1)
                    }
                    .navigationTitle("Details")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { details = nil } } }
                }
                .presentationDetents([.medium])
            }
            .fullScreenCover(item: $setAs) { target in
                let screen = UIScreen.main.bounds.size
                switch target {
                case .avatar(let img):
                    CropEditorView(image: img, fixedAspect: 1, title: "Profilbild") { cut in
                        Task { await SetImageAs.avatar(cut); toast = String(localized: "Profilbild geändert") }
                    }
                case .chatWallpaper(let img), .defaultWallpaper(let img):
                    CropEditorView(image: img, fixedAspect: screen.width / max(1, screen.height), title: "Hintergrund") { cut in
                        if case .chatWallpaper = target, let chat { SetImageAs.wallpaper(cut, chat: chat) } else { SetImageAs.wallpaper(cut, chat: nil) }
                        toast = String(localized: "Hintergrund festgelegt")
                    }
                }
            }
            .onAppear { if current.isEmpty { current = startId } }
        }
    }

    private func prepare(_ m: ChatMessage, _ make: @escaping (UIImage) -> SetAsTarget) {
        Task { if let img = await GalleryMedia.image(m) { setAs = make(img) } }
    }
}

/// „Festlegen als“: Profilbild bzw. Hintergrund (schon zugeschnitten).
@MainActor
enum SetImageAs {
    static func avatar(_ image: UIImage) async {
        guard let m = AppModel.shared.messenger else { return }
        let data = await Task.detached { ProfileImages.avatarJPEG(image) }.value
        guard let data else { return }
        await m.updateProfile(name: await m.profileName, about: await m.profileAbout, avatar: .set(data))
        await AppModel.shared.refresh()
    }

    static func wallpaper(_ image: UIImage, chat: String?) {
        let prefs = ChatPreferences.shared
        guard prefs.storeImage(image, for: chat) else { return }
        var w = prefs.wallpaper(for: chat)
        w.image = true
        if let chat { prefs.setWallpaper(w, for: chat) } else { prefs.wallpaper = w }
    }
}

/// Eine Seite: Foto mit Zoomen (Zwei-Finger bzw. Doppeltippen) oder Video mit Abspielen.
struct LightboxPage: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @State private var image: UIImage?
    @State private var videoURL: URL?
    @State private var scale: CGFloat = 1
    @State private var base: CGFloat = 1
    @State private var playing = false

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .scaleEffect(scale)
                    .gesture(MagnifyGesture()
                        .onChanged { scale = max(1, min(5, base * $0.magnification)) }
                        .onEnded { _ in base = scale })
                    .onTapGesture(count: 2) {
                        withAnimation { scale = scale > 1 ? 1 : 2.5 }
                        base = scale
                    }
                    .accessibilityLabel("Foto")
            } else {
                ProgressView().tint(.white)
            }
            if GalleryMedia.isVideo(message) {
                Button { playing = videoURL != nil } label: {
                    Image(systemName: videoURL != nil ? "play.circle.fill" : "arrow.down.circle")
                        .font(.system(size: 64)).foregroundStyle(.white).shadow(radius: 4)
                }
                .accessibilityLabel(videoURL != nil ? "Abspielen" : "Noch nicht geladen")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: message.id) {
            if GalleryMedia.isVideo(message) {
                if let data = await model.thumbnail(message) { image = UIImage(data: data) }
                videoURL = await model.fileURL(message)
                if videoURL == nil { await model.startDownload(message) }
            } else {
                if let data = await model.thumbnail(message), image == nil { image = UIImage(data: data) }
                image = await GalleryMedia.image(message) ?? image
            }
        }
        .fullScreenCover(isPresented: $playing) { if let videoURL { VideoScreen(url: videoURL) } }
    }
}
