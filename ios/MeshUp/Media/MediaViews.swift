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
        } else if media.onceInNetwork == true {
            ViewOnceElsewhereView(message: message)
        } else if let voice = media.voice {
            VoiceBubble(message: message, voice: voice)
        } else if media.sticker != nil, !message.hasImage {
            StickerImage(message: message)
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
            CardBubble(message: message, card: card)
        } else if let location = media.location {
            LocationView(message: message, location: location)
        } else if let request = media.locationRequest {
            LocationRequestView(message: message, request: request)
        }
    }

    /// Text unter den Medien: bei Karten, Stickern, Einmal-Medien und Paketen ist er nur Zusammenfassung bzw. Hinweis.
    static func showsText(_ m: ChatMessage) -> Bool {
        guard let media = m.media else { return true }
        return media.card == nil && media.sticker == nil && media.viewOnce == nil && media.onceInNetwork == nil && media.stickerPack == nil && media.locationRequest == nil && media.location == nil
    }
}

extension ChatMessage {
    /// Eine Zeile für Zitate, angepinnte Nachrichten und die Antwortleiste: bei Medien die Vorschau der App („🎤 Sprachnachricht (0:12)“).
    @MainActor var summaryText: String {
        media?.preview(text: text, outgoing: outgoing, details: FileLabels.shared.details(self)) ?? (text.isEmpty && hasImage ? String(localized: "📷 Foto") : text)
    }
}

// ---------------------------------------------------------------- Alben

/// Alle geladenen Teile des Albums, zu dem eine Nachricht gehört, der Reihe nach – sonst nur sie selbst. Dieselbe Regel wie im Verlauf
/// (ChatItems): Teile mit eigener Bildunterschrift stehen für sich.
enum AlbumLayout {
    static func parts(of m: ChatMessage, in all: [ChatMessage]) -> [ChatMessage] {
        guard ChatItems.albumPart(m), let id = m.media?.album?.id else { return [m] }
        let parts = all.filter { $0.media?.album?.id == id && $0.sender == m.sender && $0.outgoing == m.outgoing && ChatItems.albumPart($0) }
        return parts.isEmpty ? [m] : parts.sorted { ($0.media?.album?.index ?? 0) < ($1.media?.album?.index ?? 0) }
    }
}

/// Album in der Blase (Album.kt der App): zwei Teile nebeneinander, drei als einer breit plus zwei, ab vier ein 2×2-Raster mit „+N“
/// auf der letzten Kachel.
struct AlbumGrid: View {
    @Environment(\.bubbleMedia) private var frame
    @Environment(\.colorScheme) private var scheme
    let parts: [ChatMessage]
    private let gap: CGFloat = 2

    var body: some View {
        let half = (frame.width - gap) / 2
        let square = CGSize(width: half, height: half)
        VStack(spacing: gap) {
            switch parts.count {
            case 0: EmptyView()
            case 1: AlbumTile(message: parts[0], size: CGSize(width: frame.width, height: frame.width * 0.75))
            case 2: row(0, 1, CGSize(width: half, height: half / 0.75))
            case 3:
                AlbumTile(message: parts[0], size: CGSize(width: frame.width, height: frame.width / 1.6))
                row(1, 2, square)
            default:
                row(0, 1, square)
                row(2, 3, square, more: parts.count - 4)
            }
        }
        .frame(width: frame.width)
        // Lücken: dunkel schwarz, hell in der Farbe des Chats – nicht in der Blasenfarbe, die sonst als Linien durchschiene.
        .background(scheme == .dark ? Color.black : MeshTheme.chat.wallpaper)
        .clipShape(RoundedRectangle(cornerRadius: frame.corner, style: .continuous))
    }

    private func row(_ a: Int, _ b: Int, _ size: CGSize, more: Int = 0) -> some View {
        HStack(spacing: gap) {
            AlbumTile(message: parts[a], size: size)
            AlbumTile(message: parts[b], size: size, more: more)
        }
    }
}

/// Eine Kachel des Albums: füllt ihre Fläche, antippen öffnet die Großansicht. [more] weitere Teile stehen nicht mehr da („+N“).
struct AlbumTile: View {
    @Environment(AppModel.self) private var model
    @Environment(\.chatLightbox) private var lightbox
    let message: ChatMessage
    let size: CGSize
    var more = 0
    @State private var image: UIImage?
    @State private var missing = false
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var full = false

    private var file: MessageMedia.FileRef? { message.media?.file }
    private var video: Bool { file?.isVideo == true }
    private var side: CGFloat { max(size.width, size.height) / 1.5 }

    var body: some View {
        // Nur Dateien (Videos, Fotos in Originalqualität) laden nach; ein Foto steckt in der Nachricht.
        if file != nil { tile.fileProgress(message, $progress, $url) } else { tile }
    }

    private var tile: some View {
        Color.black.opacity(0.08)
            .overlay {
                if let image = image ?? ChatImages.shared.cached(message, side: side) {
                    Image(uiImage: image).resizable().scaledToFill()
                } else if missing, !video {
                    Image(systemName: "photo").font(.title2).foregroundStyle(MeshTheme.chat.metaIn)
                }
            }
            .frame(width: size.width, height: size.height)
            .clipped()
            .overlay {
                if more > 0 {
                    Color.black.opacity(0.45).overlay { Text(verbatim: "+\(more)").font(.system(size: 28, weight: .semibold)).foregroundStyle(.white) }
                } else if video {
                    Image(systemName: "play.circle.fill").font(.system(size: 40)).foregroundStyle(.white.opacity(0.9)).shadow(radius: 3)
                } else if progress?.complete == false {
                    DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
                }
            }
            .overlay(alignment: .bottomLeading) {
                if more == 0, video, let ms = file?.durationMs, ms > 0 { MediaPill(text: MessageMedia.duration(Int64(ms)), symbol: "video.fill").padding(6) }
            }
            .overlay(alignment: .topTrailing) {
                if more == 0 {
                    if ResendRules.isFailed(message) {
                        // Fehlgeschlagener Teil; das große Ausrufezeichen steht neben dem Album.
                        Image(systemName: "exclamationmark.circle.fill").font(.system(size: 20)).foregroundStyle(.white, MeshTheme.chat.missed).padding(4)
                    } else if video, progress?.complete == false {
                        DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle()).padding(6)
                    }
                }
            }
            .contentShape(Rectangle())
            .lightboxSource(message.id)
            .onTapGesture { if let lightbox { lightbox(message) } else { full = true } }
            .accessibilityElement()
            .accessibilityLabel(video ? Text("Video") : Text("Foto"))
            .accessibilityValue(more > 0 ? Text(verbatim: "+\(more)") : Text(verbatim: ""))
            .accessibilityAddTraits([.isImage, .isButton])
            .accessibilityIdentifier("message.album.tile")
            .task(id: message.id) {
                if let found = await ChatImages.shared.preview(message, side: side) { image = found } else { missing = true }
            }
            .task(id: url) {
                // Foto in Originalqualität ist da: statt der kleinen Vorschau zeigen.
                guard !video, let url, let sharp = await ChatImages.file(url, side: side * 2) else { return }
                image = sharp
            }
            .fullScreenCover(isPresented: $full) {
                if video { VideoScreen(video: .chat(message, model)) } else { SinglePhotoView(message: message, preview: image) { full = false } }
            }
    }
}

/// Dauer bzw. „GIF“ auf einem Bild: auf einer dunklen Pille, auch auf hellen Bildern lesbar.
struct MediaPill: View {
    let text: String
    var symbol: String?

    var body: some View {
        HStack(spacing: 4) {
            if let symbol { Image(systemName: symbol).font(.system(size: 10)) }
            Text(verbatim: text).monospacedDigit()
        }
        .font(.caption2.weight(.semibold))
        .foregroundStyle(.white)
        .padding(.horizontal, 7)
        .padding(.vertical, 3)
        .background(.black.opacity(0.5), in: Capsule())
    }
}

// ---------------------------------------------------------------- Sprachnachrichten

/// Sprachnachricht in einer Zeile (VoiceBubble der App): Knopf in der Akzentfarbe, Wellenform zum Spulen (antippen oder ziehen), rechts die
/// Zeit mit dem Mikrofon – grün = noch nicht gehört, blau = gehört –, beim Abspielen das Tempo. Lange kommen als Datei: Dann lädt der Knopf.
struct VoiceBubble: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var scheme
    @Environment(\.bubbleMedia) private var frame
    let message: ChatMessage
    let voice: MessageMedia.Voice
    @State private var progress: FileProgress?
    /// Stelle, solange man zieht.
    @State private var dragging: Double?

    private var player: VoicePlayer { MediaModel.shared.player }
    /// Als Datei gekommen und noch nicht ganz da.
    private var pending: Bool { progress?.complete == false }

    var body: some View {
        let look = MeshTheme.chat
        let meta = message.outgoing ? look.metaOut : look.metaIn
        let current = player.current == message.id
        let playing = current && player.playing
        HStack(spacing: 10) {
            if pending, let progress {
                DownloadButton(message: message, progress: progress).scaleEffect(44 / 32).frame(width: 44, height: 44)
            } else {
                PlayCircle(playing: playing) { Task { await player.toggle(message, model: model) } }.accessibilityIdentifier("voice.play")
            }
            WaveformView(levels: VoiceWaveform.forDisplay(voice.waveform), progress: dragging ?? player.progress(message.id), played: look.unreadBadge, rest: look.unreadBadge.opacity(0.32))
                .frame(height: 30)
                .overlay { if !pending { ScrubArea(moved: { dragging = $0 }, ended: scrubbed) } }
                .accessibilityElement()
                .accessibilityLabel("Wiedergabeposition")
                .accessibilityValue(MessageMedia.duration(current ? Int64(player.position * 1000) : 0))
                .accessibilityAdjustableAction { d in scrubbed(player.progress(message.id) + (d == .increment ? 0.1 : -0.1)) }
            if playing { RateChip(rate: player.rate) { player.cycleRate() }.transition(.opacity.combined(with: .scale(scale: 0.8))) }
            VStack(alignment: .trailing, spacing: 1) {
                HStack(spacing: 2) {
                    Image(systemName: voice.radio ? "antenna.radiowaves.left.and.right" : "mic.fill")
                        .font(.system(size: 11)).foregroundStyle(badge)
                        .accessibilityLabel(state ?? "")
                    Text(time(current)).monospacedDigit().fixedSize()
                }
                .font(.caption)
                if voice.radio || (current && player.earpiece) {
                    Text(voice.radio ? "Funkspruch" : "Hörmuschel").font(.caption2)
                } else if pending, let progress {
                    Text(progress.wanted ? "\(Int(progress.fraction * 100)) %" : ByteCountFormatter.string(fromByteCount: progress.size, countStyle: .file)).font(.caption2)
                }
            }
            .foregroundStyle(meta)
        }
        .frame(width: width)
        .animation(.snappy(duration: 0.25), value: playing)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(voice.radio ? "Funkspruch" : "Sprachnachricht")
        .task(id: message.id) {
            guard message.media?.file != nil else { return }
            while !Task.isCancelled {
                progress = await model.fileProgress(message)
                if progress?.complete != false { break }
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
    }

    private var width: CGFloat {
        min(frame.full - BubbleMetrics.textX * 2, max(220, min(340, UIScreen.main.bounds.width * 0.7 - 34)))
    }

    private func time(_ current: Bool) -> String {
        if let dragging { return MessageMedia.duration(Int64(dragging * Double(voice.durationMs))) }
        return MessageMedia.duration(current && player.position > 0 ? Int64(player.position * 1000) : Int64(voice.durationMs))
    }

    /// Losgelassen bzw. angetippt: dorthin – läuft sie noch nicht, von da an abspielen.
    private func scrubbed(_ to: Double?) {
        dragging = nil
        guard let to, !pending else { return }
        let at = min(1, max(0, to))
        if player.current == message.id { player.seek(message.id, to: at) } else { Task { await player.toggle(message, model: model, at: at) } }
    }

    private var heard: Bool { message.media?.opened == true }

    private var badge: Color {
        if message.outgoing { return heard ? VoiceBubble.heardColor : MeshTheme.chat.metaOut }
        return heard ? VoiceBubble.heardColor : (scheme == .dark ? Color(red: 0.13, green: 0.75, blue: 0.39) : Color(red: 0.11, green: 0.67, blue: 0.38))
    }

    /// Eigene ohne Quittung: ob abgespielt, ist unbekannt.
    private var state: String? {
        if heard { return String(localized: "Abgespielt") }
        return message.outgoing ? nil : String(localized: "Noch nicht abgespielt")
    }

    /// „Gehört“ wie gelesene Haken; ist die Akzentfarbe selbst grün, das Blau der Haken.
    static var heardColor: Color {
        let read = MeshTheme.chat.tickRead
        var (h, s, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
        UIColor(read).getHue(&h, saturation: &s, brightness: &b, alpha: &a)
        return s > 0.15 && h > 0.22 && h < 0.47 ? Color(red: 0.33, green: 0.74, blue: 0.92) : read
    }
}

/// Balken der Wellenform (Pegel 0…1), Gespieltes in der Akzentfarbe.
struct WaveformView: View {
    let levels: [Float]
    var progress: Double = 0
    var played = MeshTheme.accent
    var rest = Color.secondary.opacity(0.45)

    var body: some View {
        Canvas { context, size in
            let step: CGFloat = 5, bar: CGFloat = 3
            let count = max(1, Int((size.width + step - bar) / step))
            let bars = VoiceWaveform.resample(levels.isEmpty ? [Float](repeating: 0.1, count: 8) : levels, to: count)
            let edge = size.width * progress
            for (i, level) in bars.enumerated() {
                let h = max(bar, CGFloat(level) * size.height), x = CGFloat(i) * step
                let path = Path(roundedRect: CGRect(x: x, y: (size.height - h) / 2, width: bar, height: h), cornerRadius: bar / 2)
                context.fill(path, with: .color(progress > 0 && x + bar / 2 <= edge ? played : rest))
            }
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
                // Eigene Nachricht von einem anderen eigenen Gerät: Die Datei lädt hier wie jede andere.
                if progress?.complete == true || (message.outgoing && progress == nil) {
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
                    Circle().trim(from: 0, to: p.fraction).stroke(MeshTheme.accent, lineWidth: 3).rotationEffect(.degrees(-90))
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

/// Datei; eine .vcf- bzw. .ics-Datei erscheint als Karte, sobald sie ganz da und gelesen ist (fileCard der App).
struct FileView: View {
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var preview: URL?
    @State private var card: MessageMedia.Card?

    var body: some View {
        Group {
            if let card { CardBubble(message: message, card: card) } else { row.modifier(TextInset()) }
        }
        .fileProgress(message, $progress, $url)
        .quickLookPreview($preview)
        .task(id: url) {
            guard card == nil, let url, Cards.isCardFile(name: file.name, mime: file.mime, size: file.size) else { return }
            let (name, mime) = (file.name, file.mime)
            card = await Task.detached { (try? Data(contentsOf: url)).flatMap { Cards.file($0, name: name, mime: mime)?.card } }.value
        }
    }

    private var row: some View {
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
    @Environment(\.bubbleMedia) private var frame
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var preview: URL?
    @State private var tapped = false

    /// GIF-Datei: läuft in Schleife, sofern „GIFs automatisch abspielen“ an ist, sonst nach einem Tipp.
    private var isGif: Bool { file.mime == "image/gif" }
    private var plays: Bool { ChatPreferences.shared.gifAutoplay || tapped }

    var body: some View {
        ZStack {
            if let thumb {
                Image(uiImage: thumb).resizable().scaledToFill()
            } else {
                Rectangle().fill(Color(.tertiarySystemFill))
            }
            if isGif, plays, let url, file.size <= ImageFileView.maxAnimated { AnimatedPicture(source: .file(url)) }
            DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
            if isGif, url != nil, !plays { GifPlayBadge() }
        }
        .frame(width: frame.width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: frame.corner, style: .continuous))
        .contentShape(Rectangle())
        .lightboxSource(message.id)
        // Im Chat: Foto in Originalqualität in der Großansicht (lädt dort weiter); GIFs wie bisher.
        .onTapGesture {
            if isGif, url != nil, !plays { tapped = true } else if let lightbox, !file.gif { lightbox(message) } else if let url { preview = url }
        }
        .fileProgress(message, $progress, $url)
        .quickLookPreview($preview)
        .task(id: url) {
            if thumb == nil, let data = await model.thumbnail(message) { thumb = UIImage(data: data) }
            if let url, let image = await ChatImages.file(url, side: max(frame.width, height)) { thumb = image }
        }
        .accessibilityLabel(isGif ? "GIF" : "Foto")
    }

    /// Größere GIFs bleiben ein Standbild (GifMedia.MAX_ANIMATED_BYTES der App).
    private static let maxAnimated: Int64 = 24 * 1024 * 1024

    private var height: CGFloat { frame.width / BubbleMetrics.ratio(file.width, file.height, fallback: 4 / 3) }
}

// ---------------------------------------------------------------- Videos

/// „GIF“ in der Mitte eines Standbilds: ein Tipp spielt es ab.
struct GifPlayBadge: View {
    var body: some View {
        Text("GIF").font(.headline).foregroundStyle(.white).frame(width: 52, height: 52).background(.black.opacity(0.5), in: Circle())
            .accessibilityHidden(true)
    }
}

/// Video in der Blase: Antippen spielt es ab, auch solange es noch lädt; daneben der Knopf zum Laden bzw. Anhalten. Ein GIF läuft
/// erst fertig geladen, stumm in Schleife.
struct VideoView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @Environment(\.bubbleMedia) private var frame
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var playing = false
    @State private var tapped = false

    private var loops: Bool { ChatPreferences.shared.gifAutoplay || tapped }
    private var incomplete: Bool { progress?.complete == false }

    var body: some View {
        ZStack {
            if file.gif, loops, let url {
                LoopingVideo(url: url)
            } else if let thumb {
                Image(uiImage: thumb).resizable().scaledToFill()
            } else {
                Rectangle().fill(Color.black.opacity(0.8))
            }
            if file.gif {
                if incomplete {
                    DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
                } else if url != nil, !loops {
                    GifPlayBadge()
                }
            } else if progress != nil {
                Image(systemName: "play.circle.fill").font(.system(size: 44)).foregroundStyle(.white).shadow(radius: 3)
                if incomplete {
                    DownloadButton(message: message, progress: progress).background(.ultraThinMaterial, in: Circle())
                        .padding(6)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                }
            }
        }
        .frame(width: frame.width, height: height)
        .overlay(alignment: .bottomLeading) {
            MediaPill(text: file.gif ? "GIF" : MessageMedia.duration(Int64(file.durationMs)), symbol: file.gif ? nil : "video.fill").padding(8)
        }
        .clipShape(RoundedRectangle(cornerRadius: frame.corner, style: .continuous))
        .contentShape(Rectangle())
        .onTapGesture { if file.gif { tapped = url != nil } else if progress != nil { playing = true } }
        .fileProgress(message, $progress, $url)
        .task(id: message.id) { if let data = await model.thumbnail(message) { thumb = UIImage(data: data) } }
        .fullScreenCover(isPresented: $playing) { VideoScreen(video: .chat(message, model)) }
        .accessibilityLabel(file.gif ? "GIF" : "Video")
    }

    private var height: CGFloat { frame.width / BubbleMetrics.ratio(file.width, file.height, fallback: 16 / 9) }
}

// ---------------------------------------------------------------- Einmal ansehen

/// „Einmal ansehen“ in der Blase (ViewOnceContent der App): nie das Medium selbst, nur die Eins, Art und Zustand. Empfangenes öffnet
/// ein Tipp (was als Datei kommt, lädt er zuerst); eigene lassen sich nicht mehr öffnen – das sagt der Tipp.
struct ViewOnceView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let once: MessageMedia.ViewOnce
    @State private var showing = false
    @State private var content: Data?
    @State private var videoURL: URL?
    @State private var progress: FileProgress?
    @State private var url: URL?

    private var opened: Bool { message.media?.opened == true }
    /// Noch zu laden bzw. gerade dabei.
    private var pending: FileProgress? { message.outgoing || opened ? nil : progress.flatMap { $0.complete ? nil : $0 } }
    private var canOpen: Bool { !message.outgoing && !opened && pending == nil }

    private var title: String {
        switch once.kind {
        case .photo: return String(localized: "Foto")
        case .video: return String(localized: "Video")
        case .voice:
            let name = String(localized: "Sprachnachricht")
            return once.durationMs > 0 ? "\(name) · \(MessageMedia.duration(Int64(once.durationMs)))" : name
        }
    }

    private var hint: String {
        if opened { return String(localized: "Geöffnet") }
        if message.outgoing { return String(localized: "Einmal ansehen") }
        if let p = pending {
            return p.wanted ? String(localized: "Lädt … \(Int(p.fraction * 100)) %") : String(localized: "Zum Laden antippen · \(storageBytes(p.size))")
        }
        let tap = once.kind == .voice ? String(localized: "Zum Anhören antippen") : String(localized: "Zum Ansehen antippen")
        // Wie lange das Netz es nach dem Öffnen zeigt.
        guard let seconds = once.limitSeconds else { return tap }
        return tap + " · " + String(localized: "\(seconds) s sichtbar")
    }

    var body: some View {
        Button {
            Task { await tapped() }
        } label: {
            HStack(spacing: 10) {
                ZStack {
                    if let p = pending, p.wanted {
                        Circle().stroke(.tint.opacity(0.2), lineWidth: 3)
                        Circle().trim(from: 0, to: max(0.02, p.fraction)).stroke(.tint, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                            .rotationEffect(.degrees(-90))
                            .animation(.linear(duration: 0.3), value: p.fraction)
                    }
                    ViewOnceIcon(opened: opened, size: pending?.wanted == true ? 24 : 30)
                        .foregroundStyle(canOpen ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                }
                .frame(width: 38, height: 38)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.weight(.medium))
                    Text(hint).font(.caption).foregroundStyle(canOpen ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary)).monospacedDigit()
                }
                .lineLimit(1)
                Spacer(minLength: 0)
            }
            .frame(minWidth: 200, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(opened && !message.outgoing)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Einmal ansehen: \(title), \(hint)")
        .accessibilityAddTraits(.isButton)
        .modifier(OnceProgress(message: message, progress: $progress, url: $url))
        .fullScreenCover(isPresented: $showing, onDismiss: {
            content = nil
            videoURL = nil
            MediaModel.shared.player.forget(message.id)
            Task { await model.consumeViewOnce(message) }
        }) {
            ViewOnceScreen(message: message, kind: once.kind, content: content, videoURL: videoURL)
        }
    }

    private func tapped() async {
        if message.outgoing {
            ChatManage.shared.show(String(localized: "„Einmal ansehen“-Medien lassen sich nach dem Senden nicht mehr öffnen."))
        } else if let p = pending {
            p.wanted ? await model.pauseDownload(message) : await model.startDownload(message)
            progress = await model.fileProgress(message)
        } else {
            await open()
        }
    }

    private func open() async {
        guard message.media?.opened == false else { return }
        if once.kind == .video || message.media?.file != nil {
            guard let url = await model.fileURL(message) else {
                await model.startDownload(message)
                progress = await model.fileProgress(message)
                if progress == nil { MediaModel.shared.error = String(localized: "Das ist nicht mehr verfügbar.") }
                return
            }
            videoURL = url
        } else {
            content = await model.viewOnceContent(message)
            guard content != nil else {
                // Aus einem Backup ohne Medien.
                MediaModel.shared.error = String(localized: "Das ist nicht mehr verfügbar.")
                return
            }
        }
        showing = true
    }

    /// Nur was als Datei kommt, hat einen Fortschritt.
    private struct OnceProgress: ViewModifier {
        let message: ChatMessage
        @Binding var progress: FileProgress?
        @Binding var url: URL?

        func body(content: Content) -> some View {
            if message.media?.file != nil, !message.outgoing, message.media?.opened != true { content.fileProgress(message, $progress, $url) } else { content }
        }
    }
}

/// Eine Eins im Kreis; geöffnet ist der Kreis gestrichelt.
struct ViewOnceIcon: View {
    let opened: Bool
    var size: CGFloat = 30

    var body: some View {
        Text(verbatim: "1").font(.system(size: size * 0.5, weight: .bold))
            .frame(width: size, height: size)
            .overlay { Circle().strokeBorder(style: StrokeStyle(lineWidth: size * 0.09, dash: opened ? [size * 0.15, size * 0.11] : [])) }
            .accessibilityHidden(true)
    }
}

/// Einmal-Ansicht, die nur das Handy im Netz öffnen kann (ViewOnceElsewhereContent der App) – nichts zum Antippen.
struct ViewOnceElsewhereView: View {
    let message: ChatMessage

    var body: some View {
        let network = NetworksModel.shared.networkName(of: message.chat) ?? NetText.genericNetwork
        HStack(spacing: 10) {
            ViewOnceIcon(opened: true).foregroundStyle(.secondary).frame(width: 38, height: 38)
            VStack(alignment: .leading, spacing: 2) {
                Text("Einmalansicht").font(.subheadline.weight(.medium))
                Text(message.outgoing ? String(localized: "Von einem anderen Gerät gesendet") : String(localized: "Nur am Handy in \(network) zu öffnen"))
                    .font(.caption).foregroundStyle(.secondary).lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .frame(minWidth: 200, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

struct ViewOnceScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    let kind: MessageMedia.ViewOnceKind
    let content: Data?
    let videoURL: URL?
    @Environment(\.scenePhase) private var phase
    @State private var player: AVPlayer?
    @State private var image: UIImage?
    /// Längste Seite, mit der ein Foto hier dekodiert wird – es kommt von anderen und kann riesig sein.
    private static let maxSide: CGFloat = 4096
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
                    if let image { Image(uiImage: image).resizable().scaledToFit() }
                case .video:
                    if let player { VideoPlayer(player: player).ignoresSafeArea() }
                case .voice:
                    VStack(spacing: 16) {
                        Image(systemName: "waveform").font(.system(size: 60)).foregroundStyle(.white)
                        Button(MediaModel.shared.player.playing ? "Pause" : "Abspielen") {
                            Task { await MediaModel.shared.player.toggle(message, model: model) }
                        }
                        .prominentButton()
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
                SoundSources.shared.register(p, playing: { [weak p] in p?.timeControlStatus == .playing }, pause: { [weak p] in p?.pause() })
                SoundSources.shared.claim(p, mode: .moviePlayback)
                p.play()
            }
            if kind == .photo, let content { image = FeedMedia.image(content, side: Self.maxSide) }
        }
        .onDisappear {
            player?.pause()
            SoundSources.shared.release()
        }
        // Beim Verlassen der App anhalten – sonst liefe das Video ungesehen zu Ende und wäre verbraucht.
        .onChange(of: phase) { if phase != .active { player?.pause() } }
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

// ---------------------------------------------------------------- Sticker

/// Sticker selbst: Chats/StickerPlayer.swift.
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
            // Standbilder, außerhalb des Haupt-Threads (Lottie ist im Paket gepackt).
            let images = await Task.detached { file.stickers.prefix(4).compactMap { StickerStill.picture($0, maxPixel: 156) } }.value
            previews = images.map { UIImage(cgImage: $0) }
        }
    }
}
