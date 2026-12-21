import AVKit
import Contacts
import ContactsUI
import EventKit
import EventKitUI
import MapKit
import MeshUpCore
import QuickLook
import SwiftUI

/// Medien in der Blase: Sprachnachricht, Datei, Video, Videonotiz, GIF, Musik, Album, Einmal-Medium, Standort, Bitte um den
/// Live-Standort, Kontakt, Termin, Sticker, Sticker-Paket. Die Bildunterschrift zeigt die Blase selbst darunter.
struct MediaContent: View {
    let message: ChatMessage
    let media: MessageMedia

    var body: some View {
        if let once = media.viewOnce {
            ViewOnceView(message: message, once: once)
        } else if let voice = media.voice {
            VoiceBubble(message: message, voice: voice)
        } else if let sticker = media.sticker, !message.hasImage {
            StickerFileView(message: message, sticker: sticker)
        } else if let file = media.file {
            if file.videoNote {
                VideoNoteView(message: message, file: file)
            } else if file.isVideo {
                VideoView(message: message, file: file)
            } else if file.isImage && media.sticker == nil {
                ImageFileView(message: message, file: file)
            } else if file.isAudio {
                MusicView(message: message, file: file)
            } else {
                FileView(message: message, file: file)
            }
        } else if let pack = media.stickerPack {
            StickerPackView(message: message, pack: pack)
        } else if let card = media.card {
            if let vcard = card.vcard { ContactCardView(vcard: vcard) } else if let ics = card.ics { EventCardView(ics: ics) }
        } else if let location = media.location {
            LocationView(message: message, location: location)
        } else if let request = media.locationRequest {
            LocationRequestView(message: message, request: request)
        }
    }

    /// Text unter den Medien: bei Karten, Stickern, Einmal-Medien und Paketen ist er nur Zusammenfassung bzw. Hinweis.
    static func showsText(_ m: ChatMessage) -> Bool {
        guard let media = m.media else { return true }
        return media.card == nil && media.sticker == nil && media.viewOnce == nil && media.stickerPack == nil && media.locationRequest == nil
    }

    /// Bearbeiten: Text und Bildunterschriften von Fotos, Videos und Dateien – nicht Ton, Karten, Standorte, Sticker, Einmal-Medien.
    static func editable(_ m: ChatMessage) -> Bool {
        guard let media = m.media else { return true }
        return media.voice == nil && media.card == nil && media.location == nil && media.locationRequest == nil && media.sticker == nil
            && media.stickerPack == nil && media.viewOnce == nil && media.file?.videoNote != true
    }
}

extension ChatMessage {
    /// Eine Zeile für Zitate, angepinnte Nachrichten und die Antwortleiste: bei Medien die Vorschau der App („🎤 Sprachnachricht (0:12)“).
    var summaryText: String {
        media?.preview(text: text, outgoing: outgoing) ?? (text.isEmpty && hasImage ? String(localized: "📷 Foto") : text)
    }
}

// ---------------------------------------------------------------- Alben

/// Alben im Verlauf: Teile hintereinander (gleiche ID, gleiche Richtung) als ein Raster am ersten Teil.
enum AlbumLayout {
    static func parts(of m: ChatMessage, in all: [ChatMessage]) -> [ChatMessage] {
        guard let id = m.media?.album?.id else { return [m] }
        return all.filter { $0.media?.album?.id == id && $0.outgoing == m.outgoing && !$0.deleted }
            .sorted { ($0.media?.album?.index ?? 0) < ($1.media?.album?.index ?? 0) }
    }

    /// Wird dieser Teil im Raster eines anderen gezeigt?
    static func hidden(_ m: ChatMessage, in all: [ChatMessage]) -> Bool {
        guard m.media?.album != nil, !m.deleted else { return false }
        return parts(of: m, in: all).first?.id != m.id
    }

    /// Zeile, in der [id] zu sehen ist (bei Albumteilen der erste Teil) – Ziel fürs Rollen.
    static func visibleId(of id: String, in all: [ChatMessage]) -> String {
        guard let m = all.last(where: { $0.id == id }), hidden(m, in: all) else { return id }
        return parts(of: m, in: all).first?.id ?? id
    }
}

struct AlbumGrid: View {
    @Environment(AppModel.self) private var model
    let parts: [ChatMessage]

    var body: some View {
        let columns = [GridItem(.flexible(), spacing: 3), GridItem(.flexible(), spacing: 3)]
        LazyVGrid(columns: columns, spacing: 3) {
            ForEach(parts) { p in
                Group {
                    if p.hasImage {
                        AlbumPhotoCell(message: p)
                    } else if let f = p.media?.file {
                        if f.isVideo { VideoView(message: p, file: f, compact: true) } else { ImageFileView(message: p, file: f, compact: true) }
                    }
                }
                .frame(height: 120)
                .clipShape(RoundedRectangle(cornerRadius: 8))
            }
        }
        .frame(width: 250)
        if let caption = parts.compactMap({ $0.text.isEmpty ? nil : $0.text }).first, parts.count > 1 {
            Text(caption)
        }
    }
}

/// Foto im Album: füllt die Zelle, antippen zeigt es groß.
struct AlbumPhotoCell: View {
    @Environment(AppModel.self) private var model
    @Environment(\.chatLightbox) private var lightbox
    let message: ChatMessage
    @State private var image: UIImage?
    @State private var full = false

    var body: some View {
        Color(.tertiarySystemFill)
            .overlay {
                if let image { Image(uiImage: image).resizable().scaledToFill() }
            }
            .clipped()
            .contentShape(Rectangle())
            // Im Chat: Großansicht mit allen Medien (Chats/MediaLightbox.swift).
            .onTapGesture { if image != nil { if let lightbox { lightbox(message) } else { full = true } } }
            .accessibilityLabel("Foto")
            .task(id: message.id) {
                if let data = await model.imageData(message) { image = UIImage(data: data) }
            }
            .fullScreenCover(isPresented: $full) {
                ZStack(alignment: .topTrailing) {
                    Color.black.ignoresSafeArea()
                    if let image { Image(uiImage: image).resizable().scaledToFit() }
                    SharePhotoButton(message: message).frame(maxWidth: .infinity, alignment: .leading)
                    Button { full = false } label: { Image(systemName: "xmark.circle.fill").font(.largeTitle).foregroundStyle(.white) }
                        .padding()
                        .accessibilityLabel("Schließen")
                }
            }
    }
}

// ---------------------------------------------------------------- Sprachnachrichten

struct VoiceBubble: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let voice: MessageMedia.Voice
    @State private var progress: FileProgress?

    private var player: VoicePlayer { MediaModel.shared.player }
    private var ready: Bool { message.media?.file == nil || progress?.complete == true || message.outgoing }

    var body: some View {
        let current = player.current == message.id
        HStack(spacing: 10) {
            Button {
                Task { await player.toggle(message, model: model) }
            } label: {
                Image(systemName: current && player.playing ? "pause.circle.fill" : (voice.radio ? "dot.radiowaves.left.and.right" : "play.circle.fill"))
                    .font(.system(size: 34))
            }
            .buttonStyle(.plain)
            .foregroundStyle(.tint)
            .disabled(!ready)
            .accessibilityLabel(current && player.playing ? "Pause" : "Abspielen")
            VStack(alignment: .leading, spacing: 3) {
                WaveformView(levels: VoiceWaveform.forDisplay(voice.waveform), progress: player.progress(message.id))
                    .frame(width: 150, height: 26)
                    .onTapGesture { point in player.seek(message.id, to: min(1, max(0, point.x / 150))) }
                HStack(spacing: 6) {
                    Text(MessageMedia.duration(current ? Int64(player.position * 1000) : Int64(voice.durationMs)))
                        .monospacedDigit()
                    if !message.outgoing && message.media?.opened == false {
                        Circle().fill(.tint).frame(width: 6, height: 6).accessibilityLabel("nicht abgespielt")
                    }
                    if message.outgoing && message.media?.opened == true {
                        Image(systemName: "headphones").accessibilityLabel("abgespielt")
                    }
                    if message.media?.file != nil && !message.outgoing {
                        DownloadButton(message: message, progress: progress).scaleEffect(0.7)
                    }
                    Spacer()
                    if current {
                        Button(player.rate == 1 ? "1×" : (player.rate == 1.5 ? "1,5×" : "2×")) { player.cycleRate() }
                            .font(.caption.bold())
                            .buttonStyle(.bordered)
                            .controlSize(.mini)
                            .accessibilityLabel("Tempo")
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(voice.radio ? "Funkspruch" : "Sprachnachricht")
        .task(id: message.id) {
            guard message.media?.file != nil else { return }
            while !Task.isCancelled {
                progress = await model.fileProgress(message)
                if progress?.complete != false { break }
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
        }
    }
}

/// Balken der Wellenform (Pegel 0…1), Gespieltes in der Akzentfarbe.
struct WaveformView: View {
    let levels: [Float]
    var progress: Double = 0

    var body: some View {
        GeometryReader { geo in
            let count = max(1, Int(geo.size.width / 4))
            let bars = VoiceWaveform.resample(levels.isEmpty ? [Float](repeating: 0.1, count: 8) : levels, to: count)
            HStack(alignment: .center, spacing: 1.5) {
                ForEach(0..<bars.count, id: \.self) { i in
                    Capsule()
                        .fill(Double(i) / Double(bars.count) < progress ? Color.accentColor : Color.secondary.opacity(0.45))
                        .frame(width: 2.5, height: max(3, CGFloat(bars[i]) * geo.size.height))
                }
            }
            .frame(maxHeight: .infinity)
        }
        .accessibilityHidden(true)
    }
}

// ---------------------------------------------------------------- Dateien

/// Fortschritt einer Datei, solange sie lädt (alle halbe Sekunde).
struct FileProgressModifier: ViewModifier {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @Binding var progress: FileProgress?
    @Binding var url: URL?

    func body(content: Content) -> some View {
        content.task(id: message.id) {
            while !Task.isCancelled {
                progress = await model.fileProgress(message)
                if progress?.complete == true || message.outgoing {
                    url = await model.fileURL(message)
                    break
                }
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
        }
    }
}

extension View {
    func fileProgress(_ message: ChatMessage, _ progress: Binding<FileProgress?>, _ url: Binding<URL?>) -> some View {
        modifier(FileProgressModifier(message: message, progress: progress, url: url))
    }
}

/// Knopf „Laden“/„Pause“ mit Fortschritt (Tempo, Quellen).
struct DownloadButton: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let progress: FileProgress?

    var body: some View {
        if let p = progress, !p.complete {
            Button {
                Task { p.wanted ? await model.pauseDownload(message) : await model.startDownload(message) }
            } label: {
                ZStack {
                    Circle().stroke(Color.secondary.opacity(0.3), lineWidth: 3)
                    Circle().trim(from: 0, to: p.fraction).stroke(Color.accentColor, lineWidth: 3).rotationEffect(.degrees(-90))
                    Image(systemName: p.wanted ? "pause.fill" : "arrow.down").font(.caption.bold())
                }
                .frame(width: 32, height: 32)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(p.wanted ? "Laden anhalten" : "Laden")
            .accessibilityValue("\(Int(p.fraction * 100)) %")
        }
    }
}

struct FileView: View {
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var preview: URL?

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: icon).font(.title).foregroundStyle(.tint).frame(width: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(file.name).font(.subheadline.bold()).lineLimit(2)
                Text(subtitle).font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            DownloadButton(message: message, progress: progress)
            if let url { ShareLink(item: url) { Image(systemName: "square.and.arrow.up") }.accessibilityLabel("Teilen") }
        }
        .frame(minWidth: 220)
        .contentShape(Rectangle())
        .onTapGesture { if let url { preview = url } }
        .fileProgress(message, $progress, $url)
        .quickLookPreview($preview)
    }

    private var icon: String {
        if Cards.kindOfFile(name: file.name, mime: file.mime) != nil { return "person.text.rectangle" }
        if file.mime == "application/pdf" { return "doc.richtext" }
        if file.mime.hasPrefix("text/") { return "doc.text" }
        if file.mime.contains("zip") || file.mime.contains("compressed") { return "doc.zipper" }
        return "doc"
    }

    private var subtitle: String {
        let size = ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file)
        guard let p = progress, !p.complete else { return size }
        if !p.wanted { return size }
        let rate = p.bytesPerSecond > 0 ? " · " + ByteCountFormatter.string(fromByteCount: Int64(p.bytesPerSecond), countStyle: .file) + "/s" : ""
        return p.sources == 0 ? String(localized: "\(size) · wartet auf den Absender") : "\(Int(p.fraction * 100)) % von \(size)\(rate)"
    }
}

/// Foto in Originalqualität bzw. Bild als Datei: Vorschaubild, nach dem Laden groß.
struct ImageFileView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.chatLightbox) private var lightbox
    let message: ChatMessage
    let file: MessageMedia.FileRef
    var compact = false
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var preview: URL?

    var body: some View {
        ZStack {
            if let thumb {
                Image(uiImage: thumb).resizable().scaledToFill()
            } else {
                Rectangle().fill(Color(.tertiarySystemFill))
            }
            DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
        }
        .frame(width: compact ? nil : 240, height: compact ? 120 : 240 * aspect)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        // Im Chat: Foto in Originalqualität in der Großansicht (lädt dort weiter); GIFs wie bisher.
        .onTapGesture { if let lightbox, !file.gif { lightbox(message) } else if let url { preview = url } }
        .fileProgress(message, $progress, $url)
        .quickLookPreview($preview)
        .task(id: url) {
            if thumb == nil, let data = await model.thumbnail(message) { thumb = UIImage(data: data) }
            if let path = url?.path, let image = await Task.detached(operation: { UIImage(contentsOfFile: path)?.preparingThumbnail(of: CGSize(width: 720, height: 720)) }).value {
                thumb = image
            }
        }
        .accessibilityLabel("Foto")
    }

    private var aspect: CGFloat {
        guard file.width > 0, file.height > 0 else { return 0.75 }
        return min(1.4, max(0.5, CGFloat(file.height) / CGFloat(file.width)))
    }
}

// ---------------------------------------------------------------- Videos

struct VideoView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let file: MessageMedia.FileRef
    var compact = false
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var playing = false

    var body: some View {
        ZStack {
            if file.gif, let url {
                LoopingVideo(url: url)
            } else if let thumb {
                Image(uiImage: thumb).resizable().scaledToFill()
            } else {
                Rectangle().fill(Color.black.opacity(0.8))
            }
            if progress?.complete == true || message.outgoing {
                if !file.gif {
                    Image(systemName: "play.circle.fill").font(.system(size: 44)).foregroundStyle(.white).shadow(radius: 3)
                }
            } else {
                DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
            }
            if !compact {
                VStack {
                    Spacer()
                    HStack {
                        Text(file.gif ? "GIF" : MessageMedia.duration(Int64(file.durationMs)))
                            .font(.caption2.bold()).padding(.horizontal, 5).padding(.vertical, 2)
                            .background(.black.opacity(0.5), in: Capsule()).foregroundStyle(.white)
                        Spacer()
                    }
                    .padding(6)
                }
            }
        }
        .frame(width: compact ? nil : 240, height: compact ? 120 : 240 * aspect)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .contentShape(Rectangle())
        .onTapGesture { if url != nil && !file.gif { playing = true } }
        .fileProgress(message, $progress, $url)
        .task(id: message.id) { if let data = await model.thumbnail(message) { thumb = UIImage(data: data) } }
        .fullScreenCover(isPresented: $playing) { if let url { VideoScreen(url: url) } }
        .accessibilityLabel(file.gif ? "GIF" : "Video")
    }

    private var aspect: CGFloat {
        guard file.width > 0, file.height > 0 else { return 0.5625 }
        return min(1.4, max(0.5, CGFloat(file.height) / CGFloat(file.width)))
    }
}

/// Videonotiz: rund, tippen spielt sie im Kreis ab (VideoNote der App).
struct VideoNoteView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var player: AVPlayer?

    var body: some View {
        ZStack {
            if let player {
                VideoPlayer(player: player).disabled(true)
            } else if let thumb {
                Image(uiImage: thumb).resizable().scaledToFill()
            } else {
                Color.black.opacity(0.8)
            }
            if player == nil {
                if url != nil {
                    Image(systemName: "play.fill").font(.title).foregroundStyle(.white).shadow(radius: 3)
                } else {
                    DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
                }
            }
        }
        .frame(width: 200, height: 200)
        .clipShape(Circle())
        .overlay(alignment: .bottom) {
            Text(MessageMedia.duration(Int64(file.durationMs) + 500)).font(.caption2.bold()).padding(4)
                .background(.black.opacity(0.5), in: Capsule()).foregroundStyle(.white).padding(.bottom, 8)
        }
        .onTapGesture {
            guard let url else { return }
            if let player {
                player.pause()
                self.player = nil
            } else {
                let p = AVPlayer(url: url)
                player = p
                p.play()
            }
        }
        .fileProgress(message, $progress, $url)
        .task(id: message.id) { if let data = await model.thumbnail(message) { thumb = UIImage(data: data) } }
        .accessibilityLabel("Videonotiz")
    }
}

/// GIF als Video: stumm in Schleife.
struct LoopingVideo: View {
    let url: URL
    @State private var player = AVQueuePlayer()
    @State private var looper: AVPlayerLooper?

    var body: some View {
        VideoPlayer(player: player)
            .disabled(true)
            .onAppear {
                player.isMuted = true
                looper = AVPlayerLooper(player: player, templateItem: AVPlayerItem(url: url))
                player.play()
            }
            .onDisappear { player.pause() }
    }
}

struct VideoScreen: View {
    @Environment(\.dismiss) private var dismiss
    let url: URL
    @State private var player: AVPlayer?

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.black.ignoresSafeArea()
            if let player { VideoPlayer(player: player).ignoresSafeArea() }
            HStack {
                ShareLink(item: url) { Image(systemName: "square.and.arrow.up.circle.fill") }.accessibilityLabel("Teilen")
                Button { dismiss() } label: { Image(systemName: "xmark.circle.fill") }.accessibilityLabel("Schließen")
            }
            .font(.largeTitle)
            .foregroundStyle(.white)
            .padding()
        }
        .onAppear {
            try? AVAudioSession.sharedInstance().setCategory(.playback)
            let p = AVPlayer(url: url)
            player = p
            p.play()
        }
        .onDisappear { player?.pause() }
    }
}

// ---------------------------------------------------------------- Musik

/// Musik (AudioFiles der App): Cover, „Titel – Interpret“ aus den Tags, Wiedergabe mit 1×/1,5×/2×.
struct MusicView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var cover: UIImage?
    @State private var label: String?
    @State private var player: AVPlayer?
    @State private var rate: Float = 1

    var body: some View {
        HStack(spacing: 10) {
            ZStack {
                if let cover { Image(uiImage: cover).resizable().scaledToFill() } else { Image(systemName: "music.note").font(.title2).foregroundStyle(.tint) }
            }
            .frame(width: 48, height: 48)
            .background(Color(.tertiarySystemFill))
            .clipShape(RoundedRectangle(cornerRadius: 6))
            VStack(alignment: .leading, spacing: 2) {
                Text(label ?? MessageMedia.musicTitle(file.name)).font(.subheadline.bold()).lineLimit(2)
                Text(file.durationMs > 0 ? MessageMedia.duration(Int64(file.durationMs)) : ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file))
                    .font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            if let url {
                Button {
                    if let player, player.rate > 0 {
                        player.pause()
                        self.player = nil
                    } else {
                        try? AVAudioSession.sharedInstance().setCategory(.playback)
                        let p = AVPlayer(url: url)
                        player = p
                        p.playImmediately(atRate: rate)
                    }
                } label: { Image(systemName: player == nil ? "play.circle.fill" : "stop.circle.fill").font(.system(size: 30)) }
                .buttonStyle(.plain).foregroundStyle(.tint)
                .accessibilityLabel(player == nil ? "Abspielen" : "Stopp")
                if player != nil {
                    Button(rate == 1 ? "1×" : (rate == 1.5 ? "1,5×" : "2×")) {
                        rate = rate == 1 ? 1.5 : (rate == 1.5 ? 2 : 1)
                        player?.rate = rate
                    }
                    .font(.caption.bold()).buttonStyle(.bordered).controlSize(.mini)
                }
            } else {
                DownloadButton(message: message, progress: progress)
            }
        }
        .frame(minWidth: 230)
        .fileProgress(message, $progress, $url)
        .task(id: url) {
            if cover == nil, let data = await model.thumbnail(message) { cover = UIImage(data: data) }
            if let url {
                let tags = await AudioFileInfo.titleAndArtist(url)
                if let title = tags.title?.trimmingCharacters(in: .whitespaces), !title.isEmpty {
                    label = tags.artist.map { "\(title) – \($0)" } ?? title
                }
            }
        }
        .onDisappear { player?.pause() }
    }
}

// ---------------------------------------------------------------- Einmal ansehen

struct ViewOnceView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let once: MessageMedia.ViewOnce
    @State private var showing = false
    @State private var content: Data?
    @State private var videoURL: URL?

    private var title: String {
        switch once.kind {
        case .photo: return String(localized: "Foto zum einmaligen Ansehen")
        case .video: return String(localized: "Video zum einmaligen Ansehen")
        case .voice: return String(localized: "Sprachnachricht zum einmaligen Anhören")
        }
    }

    var body: some View {
        let opened = message.media?.opened == true
        Button {
            Task { await open() }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: opened ? "circle.dashed" : (once.kind == .voice ? "1.circle.fill" : "1.circle"))
                    .font(.title2).foregroundStyle(.tint)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.bold())
                    Text(opened ? String(localized: "Geöffnet") : (message.outgoing ? String(localized: "Einmal ansehen")
                        : (once.kind == .voice ? String(localized: "Zum Anhören antippen") : String(localized: "Zum Ansehen antippen"))))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .buttonStyle(.plain)
        .disabled(opened || message.outgoing)
        .fullScreenCover(isPresented: $showing, onDismiss: {
            content = nil
            videoURL = nil
            MediaModel.shared.player.forget(message.id)
            Task { await model.consumeViewOnce(message) }
        }) {
            ViewOnceScreen(message: message, kind: once.kind, content: content, videoURL: videoURL)
        }
    }

    private func open() async {
        guard !message.outgoing, message.media?.opened == false else { return }
        if once.kind == .video {
            guard let url = await model.fileURL(message) else {
                await model.startDownload(message)
                let p = await model.fileProgress(message)
                MediaModel.shared.error = p == nil ? String(localized: "Das ist nicht mehr verfügbar.")
                    : String(localized: "Lädt … \(Int((p?.fraction ?? 0) * 100)) %")
                return
            }
            videoURL = url
        } else {
            content = await model.viewOnceContent(message)
            guard content != nil else { return }
        }
        showing = true
    }
}

struct ViewOnceScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    let kind: MessageMedia.ViewOnceKind
    let content: Data?
    let videoURL: URL?
    @State private var player: AVPlayer?
    /// Bildschirmaufnahme läuft: Inhalt verbergen (Bildschirmfotos verhindert iOS nicht).
    @State private var captured = UIScreen.main.isCaptured

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.black.ignoresSafeArea()
            if captured {
                Text("Während einer Bildschirmaufnahme nicht sichtbar").foregroundStyle(.white).frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                switch kind {
                case .photo:
                    if let content, let image = UIImage(data: content) { Image(uiImage: image).resizable().scaledToFit() }
                case .video:
                    if let player { VideoPlayer(player: player).ignoresSafeArea() }
                case .voice:
                    VStack(spacing: 16) {
                        Image(systemName: "waveform").font(.system(size: 60)).foregroundStyle(.white)
                        Button(MediaModel.shared.player.playing ? "Pause" : "Abspielen") {
                            Task { await MediaModel.shared.player.toggle(message, model: model) }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            VStack {
                HStack {
                    Spacer()
                    Button { dismiss() } label: { Image(systemName: "xmark.circle.fill").font(.largeTitle).foregroundStyle(.white) }
                        .accessibilityLabel("Schließen")
                }
                Spacer()
                Text(hint).font(.footnote).foregroundStyle(.white.opacity(0.7))
            }
            .padding()
        }
        .onAppear {
            if let videoURL {
                let p = AVPlayer(url: videoURL)
                player = p
                p.play()
            }
        }
        .onDisappear { player?.pause() }
        .onReceive(NotificationCenter.default.publisher(for: UIScreen.capturedDidChangeNotification)) { _ in
            captured = UIScreen.main.isCaptured
            if captured { player?.pause() }
        }
    }

    private var hint: String {
        switch kind {
        case .photo: return String(localized: "Nach dem Schließen ist das Foto weg.")
        case .video: return String(localized: "Nach dem Schließen ist das Video weg.")
        case .voice: return String(localized: "Nach dem Schließen ist die Sprachnachricht weg.")
        }
    }
}

// ---------------------------------------------------------------- Standort

struct LocationView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let location: MessageMedia.Location
    @State private var now = Date()
    /// Live-Karte mit diesem Standort (Chats/LiveMap.swift).
    @State private var showMap = false

    var body: some View {
        let coordinate = CLLocationCoordinate2D(latitude: location.lat, longitude: location.lon)
        let active = location.isActive(now: Int64(now.timeIntervalSince1970 * 1000))
        VStack(alignment: .leading, spacing: 6) {
            // Datenschutz → „Kartenausschnitte laden“ aus: keine Karte (sie käme von Apple Karten), nur Antippen öffnet sie.
            if AccountModel.shared.privacy.mapPreviews {
                Map(position: .constant(.region(MKCoordinateRegion(center: coordinate, latitudinalMeters: 600, longitudinalMeters: 600)))) {
                    Marker(location.name ?? "", coordinate: coordinate)
                }
                .id("\(location.lat),\(location.lon)")
                .frame(width: 240, height: 140)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .allowsHitTesting(false)
                .overlay { Color.clear.contentShape(Rectangle()).onTapGesture { showMap = true } }
            }
            HStack {
                Image(systemName: location.isLive ? "location.fill.viewfinder" : "mappin.and.ellipse").foregroundStyle(.tint)
                VStack(alignment: .leading, spacing: 1) {
                    Text(location.isLive ? (active ? String(localized: "Live-Standort") : String(localized: "Live-Standort beendet")) : String(localized: "Standort"))
                        .font(.subheadline.bold())
                    if location.isLive && active {
                        Text("Live bis \(Date(timeIntervalSince1970: Double(location.liveUntil) / 1000), format: .dateTime.hour().minute()) · aktualisiert \(Date(timeIntervalSince1970: Double(location.updatedAt) / 1000), format: .dateTime.hour().minute())")
                            .font(.caption).foregroundStyle(.secondary)
                    } else if let address = location.address ?? location.name {
                        Text(address).font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Button { openInMaps(coordinate) } label: { Image(systemName: "map") }.accessibilityLabel("In Karten-App öffnen")
            }
            if message.outgoing && active {
                Button(role: .destructive) { Task { await model.stopLiveLocation(message) } } label: { Text("Teilen beenden") }
                    .buttonStyle(.bordered).controlSize(.small)
            }
        }
        .sheet(isPresented: $showMap) { LiveMapView(focus: message) }
        .task {
            while !Task.isCancelled && location.isLive {
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                now = Date()
            }
        }
    }

    private func openInMaps(_ coordinate: CLLocationCoordinate2D) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: coordinate))
        item.name = location.name ?? String(localized: "Standort")
        item.openInMaps()
    }
}

struct LocationRequestView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let request: MessageMedia.LocationRequest
    @State private var choose = false

    var body: some View {
        let open = request.answer == MessageMedia.LocationRequest.open && request.until > Store.now()
        VStack(alignment: .leading, spacing: 8) {
            Label(message.outgoing ? String(localized: "Live-Standort angefragt") : String(localized: "Bittet um deinen Live-Standort"), systemImage: "location.circle")
                .font(.subheadline.bold())
            switch request.answer {
            case MessageMedia.LocationRequest.shared: Text("Geteilt").font(.caption).foregroundStyle(.secondary)
            case MessageMedia.LocationRequest.declined: Text("Abgelehnt").font(.caption).foregroundStyle(.secondary)
            default: if !open { Text("Abgelaufen").font(.caption).foregroundStyle(.secondary) }
            }
            if !message.outgoing && open {
                HStack {
                    Button("Ablehnen", role: .destructive) { Task { await model.declineLocationRequest(message) } }.buttonStyle(.bordered)
                    Button("Teilen") { choose = true }.buttonStyle(.borderedProminent)
                }
                .controlSize(.small)
            }
        }
        .confirmationDialog("Live-Standort teilen", isPresented: $choose, titleVisibility: .visible) {
            ForEach(LiveDuration.all, id: \.ms) { d in
                Button(d.title) {
                    Task {
                        if let location = await MediaModel.shared.live.current() {
                            await model.sendLocation(location, liveForMs: d.ms, requestId: message.id, in: message.chat)
                        } else {
                            MediaModel.shared.error = String(localized: "Kein Standort – ist der Zugriff erlaubt?")
                        }
                    }
                }
            }
        }
    }
}

/// Dauern für den Live-Standort (15 min, 1 h, 8 h wie die App).
struct LiveDuration: Sendable {
    let ms: Int64
    let title: String

    static let all = [
        LiveDuration(ms: 15 * 60_000, title: String(localized: "15 Minuten")),
        LiveDuration(ms: 3600_000, title: String(localized: "1 Stunde")),
        LiveDuration(ms: 8 * 3600_000, title: String(localized: "8 Stunden")),
    ]
}

// ---------------------------------------------------------------- Karten

struct ContactCardView: View {
    let vcard: String
    @State private var showing: CNContact?

    var body: some View {
        let cards = Cards.contacts(vcard)
        VStack(alignment: .leading, spacing: 6) {
            ForEach(Array(cards.enumerated()), id: \.offset) { i, c in
                HStack(spacing: 10) {
                    Image(systemName: "person.crop.circle.fill").font(.title).foregroundStyle(.tint)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(c.name).font(.subheadline.bold())
                        if let phone = c.phones.first { Text(phone).font(.caption).foregroundStyle(.secondary) }
                        else if let mail = c.emails.first { Text(mail).font(.caption).foregroundStyle(.secondary) }
                    }
                    Spacer(minLength: 0)
                    Button("Ansehen") { showing = contact(at: i) }.font(.caption).buttonStyle(.bordered).controlSize(.small)
                }
                // Bei MeshUp? Dann darunter „In MeshUp schreiben“ (Chats/CardLookupViews.swift).
                .modifier(CardMeshUpRow(card: c))
            }
        }
        .frame(minWidth: 220)
        .sheet(item: Binding(get: { showing.map(IdentifiedContact.init) }, set: { showing = $0?.contact })) { item in
            ContactScreen(contact: item.contact)
        }
    }

    private func contact(at index: Int) -> CNContact? {
        guard let data = vcard.data(using: .utf8), let list = try? CNContactVCardSerialization.contacts(with: data), index < list.count else { return nil }
        return list[index]
    }
}

struct IdentifiedContact: Identifiable {
    let contact: CNContact
    var id: String { contact.identifier }
}

/// Kontakt aus der vCard zeigen – „Neuer Kontakt“ bzw. „Zu Kontakt hinzufügen“ bietet das System selbst an.
struct ContactScreen: UIViewControllerRepresentable {
    let contact: CNContact

    func makeUIViewController(context: Context) -> UINavigationController {
        let vc = CNContactViewController(forUnknownContact: contact)
        vc.contactStore = CNContactStore()
        vc.allowsActions = true
        let dismiss = context.environment.dismiss
        vc.navigationItem.leftBarButtonItem = UIBarButtonItem(systemItem: .close, primaryAction: UIAction { _ in dismiss() })
        return UINavigationController(rootViewController: vc)
    }

    func updateUIViewController(_ controller: UINavigationController, context: Context) {}
}

struct EventCardView: View {
    let ics: String
    @State private var adding = false

    var body: some View {
        if let e = Cards.singleEvent(ics) {
            VStack(alignment: .leading, spacing: 4) {
                Label(e.title.isEmpty ? String(localized: "Termin") : e.title, systemImage: "calendar").font(.subheadline.bold())
                if let start = e.start {
                    Text(Cards.whenText(start: start, end: e.end, allDay: e.allDay, timeZone: .current)).font(.caption)
                }
                if let location = e.location { Text(location).font(.caption).foregroundStyle(.secondary) }
                Button("Zum Kalender hinzufügen") { adding = true }.font(.caption).buttonStyle(.bordered).controlSize(.small)
            }
            .frame(minWidth: 220, alignment: .leading)
            .sheet(isPresented: $adding) { EventEditScreen(event: e) }
        }
    }
}

/// Termin in den Kalender übernehmen: Bearbeiten-Ansicht des Systems (braucht seit iOS 17 keinen Kalenderzugriff).
struct EventEditScreen: UIViewControllerRepresentable {
    let event: Cards.Event

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let store = EKEventStore()
        let e = EKEvent(eventStore: store)
        e.title = event.title
        e.startDate = event.start
        e.endDate = event.end ?? event.start?.addingTimeInterval(event.allDay ? 86_400 : 3600)
        e.isAllDay = event.allDay
        e.location = event.location
        e.notes = event.description
        let vc = EKEventEditViewController()
        vc.eventStore = store
        vc.event = e
        vc.editViewDelegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ controller: EKEventEditViewController, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, @preconcurrency EKEventEditViewDelegate {
        func eventEditViewController(_ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction) {
            controller.dismiss(animated: true)
        }
    }
}

// ---------------------------------------------------------------- Sticker

/// Sticker im Umschlag (WebP/PNG): klein, ohne Vollbild.
struct StickerImage: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @State private var image: UIImage?
    /// Antippen: Sticker groß mit Favorit und Paket (Chats/Stickers.swift).
    @State private var detail = false

    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() } else { Text(message.media?.sticker?.emoji ?? "🙂").font(.system(size: 64)) }
        }
        .frame(width: 160, height: 160)
        .contentShape(Rectangle())
        .onTapGesture { detail = true }
        .sheet(isPresented: $detail) { StickerDetailSheet(message: message) }
        .accessibilityLabel(MessageMedia.stickerLabel(message.media?.sticker))
        .accessibilityAddTraits(.isButton)
        .task(id: message.id) {
            if let data = await model.imageData(message) { image = UIImage(data: data) }
        }
    }
}

/// Sticker als Datei (großes WebP/PNG bzw. Lottie aus Netzen): nach dem Laden das Bild, Lottie als Platzhalter mit Emoji.
struct StickerFileView: View {
    let message: ChatMessage
    let sticker: StickerInfo
    @State private var progress: FileProgress?
    @State private var url: URL?

    var body: some View {
        Group {
            if !sticker.lottie, let url, let image = UIImage(contentsOfFile: url.path) {
                Image(uiImage: image).resizable().scaledToFit()
            } else {
                VStack(spacing: 4) {
                    Text(sticker.emoji ?? "🙂").font(.system(size: 64))
                    if sticker.lottie { Text("Animierter Sticker").font(.caption2).foregroundStyle(.secondary) }
                    DownloadButton(message: message, progress: progress)
                }
            }
        }
        .frame(width: 160, height: 160)
        .fileProgress(message, $progress, $url)
        .accessibilityLabel(MessageMedia.stickerLabel(sticker))
    }
}

struct StickerPackView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let pack: MessageMedia.StickerPack
    @State private var previews: [UIImage] = []

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Label(pack.name, systemImage: "face.smiling").font(.subheadline.bold())
            Text(pack.count == 1 ? String(localized: "1 Sticker") : String(localized: "\(pack.count) Sticker")).font(.caption).foregroundStyle(.secondary)
            if !previews.isEmpty {
                HStack(spacing: 4) {
                    ForEach(Array(previews.prefix(4).enumerated()), id: \.offset) { _, image in
                        Image(uiImage: image).resizable().scaledToFit().frame(width: 52, height: 52)
                    }
                }
            }
            // „Hinzufügen“ legt das Paket bei den eigenen Stickern an (Chats/Stickers.swift).
            StickerPackAddButton(message: message)
        }
        .frame(minWidth: 220, alignment: .leading)
        .task(id: message.id) {
            guard let file = await model.stickerPack(message) else { return }
            previews = file.stickers.prefix(4).compactMap { UIImage(data: $0.still ?? $0.data) }
        }
    }
}
