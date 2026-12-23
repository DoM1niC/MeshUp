import AVKit
import MeshUpCore
import PhotosUI
import SwiftUI

/// Sendedialog für Fotos und Videos (MediaSendScreen der App): alle gewählten Teile durchblättern, entfernen, je Teil eine
/// Bildunterschrift, Fotos zuschneiden/drehen und bemalen bzw. beschriften, Videos ansehen und zuschneiden, Qualität wählen.
struct MediaSendView: View {
    @Environment(\.dismiss) private var dismiss
    @State var items: [MediaSendItem]
    let abilities: ChatAbilities
    let replyTo: String?
    /// Gesendet bzw. geplant: Entwurf und Antwort leeren.
    let sent: () -> Void
    @State private var scheduling = false
    @State private var current: UUID?
    @State private var level = MediaModel.shared.quality
    @State private var viewOnceChosen = false
    @State private var cropping: MediaSendItem?
    @State private var marking: MediaSendItem?
    @State private var trimming: MediaSendItem?
    @State private var sticker: IdentifiedImage?
    @State private var showMore = false
    @State private var more: [PhotosPickerItem] = []
    /// Gruppen: wen man in Bildunterschriften erwähnen kann (Chats/ComposerMentions.swift); leer = gewöhnliches Feld.
    @State private var people: [String: MentionPerson] = [:]

    private var index: Int? { items.firstIndex { $0.id == current } }
    /// „Einmal ansehen“ nur für ein einzelnes Foto oder Video.
    private var viewOnceOffered: Bool { items.count == 1 && abilities.viewOnce.contains(items[0].isVideo ? .video : .photo) }
    private var viewOnce: Bool { viewOnceChosen && viewOnceOffered }
    private static let maxItems = 30

    var body: some View {
        NavigationStack {
            TabView(selection: $current) {
                ForEach(items) { item in
                    MediaSendPage(item: item, active: item.id == current).tag(Optional(item.id))
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .background(Color.black.ignoresSafeArea())
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 8) {
                    strip
                    if viewOnce {
                        Text("Der Empfänger kann es nur einmal öffnen – ohne Bildschirmfoto, Speichern oder Weiterleiten.")
                            .font(.footnote).foregroundStyle(.white.opacity(0.8)).multilineTextAlignment(.center).padding(.horizontal, 24)
                    }
                    if let i = index { bottom(i) }
                }
                .padding(.vertical, 8)
            }
            .environment(\.colorScheme, .dark)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }.accessibilityLabel("Abbrechen")
                }
                ToolbarItemGroup(placement: .primaryAction) { if let i = index { tools(i) } }
            }
            .task {
                if current == nil { current = items.first?.id }
                if let chat = AppModel.shared.openChat, let m = AppModel.shared.messenger { people = await m.mentionPeople(chat) }
                await loadItems()
            }
            .photosPicker(isPresented: $showMore, selection: $more, maxSelectionCount: max(1, Self.maxItems - items.count), selectionBehavior: .ordered,
                          matching: abilities.videos ? .any(of: [.images, .videos]) : .images, preferredItemEncoding: .current)
            .onChange(of: more) { _, picked in
                guard !picked.isEmpty else { return }
                more = []
                let added = picked.prefix(Self.maxItems - items.count).map { MediaSendItem($0) }
                items += added
                if let first = added.first { current = first.id }
                Task { await loadItems() }
            }
            .sheet(isPresented: $scheduling) {
                SchedulePickerSheet(summary: nil) { date in
                    let items = items, level = level, once = viewOnce, reply = replyTo
                    Task { await AttachmentPick.schedule(items, level: level, replyTo: reply, viewOnce: once, at: date) }
                    finish()
                }
            }
            .fullScreenCover(item: $cropping) { item in
                if let img = item.original {
                    CropEditorView(image: img) { cut in update(item.id) { $0.edited = cut; $0.markup = nil } }
                }
            }
            .fullScreenCover(item: $marking) { item in
                if let img = item.edited ?? item.original {
                    PhotoMarkupView(image: img) { out in update(item.id) { $0.edited = out } }
                }
            }
            .fullScreenCover(item: $trimming) { item in
                if let url = item.videoURL {
                    VideoTrimView(url: url, range: item.trim) { range in update(item.id) { $0.trim = range } }
                }
            }
            .fullScreenCover(item: $sticker) { s in
                StickerCreatorView(image: s.image, chat: AppModel.shared.openChat) { gone in if gone { finish() } }
            }
        }
    }

    /// Alle Teile zum Durchblättern, dahinter „Mehr hinzufügen“.
    private var strip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                if items.count > 1 {
                    ForEach(items) { item in
                        Button { withAnimation(.snappy) { current = item.id } } label: {
                            Color(.tertiarySystemFill)
                                .frame(width: 52, height: 52)
                                .overlay { if let t = item.preview { Image(uiImage: t).resizable().scaledToFill() } }
                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(item.id == current ? MeshTheme.accent : .clear, lineWidth: 2))
                                .overlay(alignment: .bottomLeading) {
                                    if item.isVideo { Image(systemName: item.trim != nil ? "scissors" : "video.fill").font(.caption2).foregroundStyle(.white).padding(4) }
                                }
                        }
                        .buttonStyle(.plain)
                    }
                }
                if items.count < Self.maxItems, !viewOnce {
                    Button { showMore = true } label: {
                        Image(systemName: "plus").font(.headline).foregroundStyle(.white).frame(width: 52, height: 52)
                            .glassSurface(RoundedRectangle(cornerRadius: 12, style: .continuous), interactive: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Mehr hinzufügen")
                    .accessibilityIdentifier("send.more")
                }
            }
            .padding(.horizontal, 12)
        }
    }

    private func bottom(_ i: Int) -> some View {
        HStack(alignment: .bottom, spacing: 8) {
            HStack(alignment: .bottom, spacing: 0) {
                if viewOnce {
                    Text("Bei „Einmal ansehen“ ohne Bildunterschrift").font(.subheadline).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).padding(.leading, 14)
                } else if people.isEmpty {
                    TextField("Bildunterschrift", text: $items[i].caption, axis: .vertical)
                        .lineLimit(1...4)
                        .padding(.leading, 14)
                        .padding(.vertical, 11)
                        .accessibilityIdentifier("send.caption")
                } else {
                    CaptionMentionField(text: $items[i].caption, mentions: $items[i].captionMentions, people: people)
                        .id(items[i].id)
                }
                if viewOnceOffered {
                    Button { withAnimation(.snappy(duration: 0.2)) { viewOnceChosen.toggle() } } label: {
                        Image(systemName: viewOnce ? "1.circle.fill" : "1.circle")
                            .font(.system(size: 24))
                            .foregroundStyle(viewOnce ? MeshTheme.accent : .white)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .sensoryFeedback(.selection, trigger: viewOnce)
                    .accessibilityLabel(viewOnce ? "„Einmal ansehen“ ist an" : "Als „Einmal ansehen“ senden")
                    .accessibilityIdentifier("send.viewOnce")
                }
            }
            .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous))
            Button {
                let items = items, level = level, once = viewOnce, reply = replyTo
                Task { await AttachmentPick.send(items, level: level, replyTo: reply, viewOnce: once) }
                finish()
            } label: { RoundGlyph(symbol: "arrow.up", dimmed: items.contains { !$0.ready }) }
                .buttonStyle(.plain)
                .disabled(items.contains { !$0.ready })
                .contextMenu { Button { scheduling = true } label: { Label("Senden planen", systemImage: "clock") } }
                .accessibilityLabel("Senden")
                .accessibilityIdentifier("send.media")
        }
        .padding(.horizontal, 10)
    }

    @ViewBuilder
    private func tools(_ i: Int) -> some View {
        if items[i].isVideo {
            Button { trimming = items[i] } label: { Image(systemName: "scissors") }
                .accessibilityLabel("Video zuschneiden")
                .disabled(items[i].videoURL == nil)
        } else {
            Button { cropping = items[i] } label: { Image(systemName: "crop.rotate") }
                .accessibilityLabel("Zuschneiden und drehen")
                .disabled(items[i].original == nil)
            Button { marking = items[i] } label: { Image(systemName: "pencil.tip.crop.circle") }
                .accessibilityLabel("Zeichnen und Text")
                .disabled(items[i].original == nil)
        }
        Menu {
            Picker("Qualität", selection: $level) {
                ForEach(levels(items[i]), id: \.self) { l in
                    Text(l.title)
                    Text(MediaEstimate.text(l, item: items[i]))
                }
            }
            .pickerStyle(.inline)
            if items.count == 1, !items[i].isVideo, abilities.stickers, !viewOnce {
                Button { if let img = items[i].edited ?? items[i].original { sticker = IdentifiedImage(image: img) } } label: {
                    Label("Als Sticker", systemImage: "scissors")
                }
            }
            if items.count > 1 {
                Button(role: .destructive) {
                    let removed = items[i].id
                    items.remove(at: i)
                    if current == removed { current = items[min(i, items.count - 1)].id }
                } label: { Label("Entfernen", systemImage: "trash") }
            }
        } label: { Image(systemName: "ellipsis") }
            .accessibilityLabel("Qualität und mehr")
            .accessibilityIdentifier("send.options")
    }

    /// „Einmal ansehen“: Fotos nie im Original.
    private func levels(_ item: MediaSendItem) -> [PhotoQuality.Level] {
        viewOnce && !item.isVideo ? PhotoQuality.Level.allCases.filter { $0 != .original } : PhotoQuality.Level.allCases
    }

    private func finish() {
        sent()
        dismiss()
    }

    /// Nacheinander laden; was der Nutzer inzwischen ändert (Bildunterschrift, Entfernen), bleibt.
    private func loadItems() async {
        for item in items where !item.ready {
            let loaded = await item.loaded()
            update(item.id) { $0.apply(loaded) }
        }
    }

    private func update(_ id: UUID, _ change: (inout MediaSendItem) -> Void) {
        guard let i = items.firstIndex(where: { $0.id == id }) else { return }
        change(&items[i])
    }
}

/// Ein Teil im Sendedialog.
struct MediaSendItem: Identifiable {
    let id = UUID()
    /// Aus der Mediathek; nil = Aufnahme der Kamera (Media/ChatCamera.swift).
    let source: PhotosPickerItem?
    var isVideo: Bool
    var caption = ""
    /// Erwähnungen in der Bildunterschrift (nur Gruppen).
    var captionMentions: [Mention] = []
    var original: UIImage?
    var edited: UIImage?
    var markup: Bool?
    var videoURL: URL?
    var thumb: UIImage?
    var duration: Double = 0
    /// Größe des Originals (Bytes), Maße und Datenrate – für die Angaben zu den Qualitätsstufen.
    var bytes: Int64 = 0
    var pixels = CGSize.zero
    /// Ausschnitt in Sekunden (nil = ganz).
    var trim: ClosedRange<Double>?
    var ready = false

    init(_ source: PhotosPickerItem, caption: String = "") {
        self.source = source
        self.caption = caption
        isVideo = source.supportedContentTypes.contains { $0.conforms(to: .movie) }
    }

    init(source: PhotosPickerItem?, isVideo: Bool, caption: String) {
        self.source = source
        self.isVideo = isVideo
        self.caption = caption
    }

    var preview: UIImage? { edited ?? thumb ?? original }

    @MainActor
    func loaded() async -> MediaSendItem {
        var c = self
        guard !ready else { return c }
        if isVideo {
            var url = videoURL
            if let source, let movie = try? await source.loadTransferable(type: PickedMovie.self) { url = movie.url }
            if let url {
                c.videoURL = url
                let asset = AVURLAsset(url: url)
                c.duration = (try? await asset.load(.duration).seconds) ?? 0
                c.thumb = await VideoEncoder.thumbnail(asset).flatMap(UIImage.init(data:))
                c.bytes = ((try? FileManager.default.attributesOfItem(atPath: url.path)[.size]) as? NSNumber)?.int64Value ?? 0
                if let track = try? await asset.loadTracks(withMediaType: .video).first, let (size, turn) = try? await track.load(.naturalSize, .preferredTransform) {
                    let shown = size.applying(turn)
                    c.pixels = CGSize(width: abs(shown.width), height: abs(shown.height))
                }
            }
        } else if let source, let data = try? await source.loadTransferable(type: Data.self) {
            c.original = await Task.detached { UIImage(data: data)?.scaledDown(maxSide: 4096) }.value
            c.thumb = c.original?.preparingThumbnail(of: CGSize(width: 200, height: 200))
            c.bytes = Int64(data.count)
        }
        c.ready = true
        return c
    }

    mutating func apply(_ l: MediaSendItem) {
        original = l.original
        videoURL = l.videoURL
        duration = l.duration
        thumb = l.thumb
        bytes = l.bytes
        pixels = l.pixels
        ready = true
    }

    /// Fertiger Teil fürs Album: Bearbeitetes Foto als JPEG, geschnittenes Video umgewandelt, sonst wie bisher.
    func prepare(level: PhotoQuality.Level, caption: String) async throws -> AlbumItem? {
        if let edited {
            let l: PhotoQuality.Level = level == .original ? .high : level
            guard let photo = await Task.detached(operation: { PhotoQuality.encode(edited, level: l) }).value else { return nil }
            return .photo(jpeg: photo.jpeg, width: photo.width, height: photo.height, caption: caption)
        }
        if isVideo, let trim, let url = videoURL {
            let cut = try await VideoTrim.export(url, range: trim)
            return .file(try await VideoEncoder.prepare(cut, level: level, caption: caption))
        }
        guard let source else { return try await prepareCaptured(level: level, caption: caption) }
        return try await PickedMedia.prepare(source, level: level, caption: caption)
    }
}

/// Seite im Sendedialog: Foto bzw. Video mit Abspielen (nur die sichtbare Seite hat einen Player).
private struct MediaSendPage: View {
    let item: MediaSendItem
    let active: Bool
    @State private var player: AVPlayer?
    @State private var observer: Any?

    var body: some View {
        ZStack {
            if item.isVideo {
                if let player, active {
                    VideoPlayer(player: player)
                } else if let t = item.thumb {
                    Image(uiImage: t).resizable().scaledToFit()
                }
            } else if let img = item.edited ?? item.original {
                Image(uiImage: img).resizable().scaledToFit()
            }
            if !item.ready { ProgressView().tint(.white) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onChange(of: active, initial: true) { _, on in setUp(on) }
        .onChange(of: item.trim) { _, _ in setUp(active) }
        .onChange(of: item.ready) { _, _ in setUp(active) }
        .onDisappear { player?.pause() }
    }

    private func setUp(_ on: Bool) {
        player?.pause()
        if let observer, let player { player.removeTimeObserver(observer) }
        observer = nil
        guard on, let url = item.videoURL else { player = nil; return }
        let p = AVPlayer(url: url)
        if let r = item.trim {
            p.seek(to: CMTime(seconds: r.lowerBound, preferredTimescale: 600))
            // Nur den Ausschnitt zeigen: am Ende zurück an den Anfang und anhalten.
            observer = p.addBoundaryTimeObserver(forTimes: [NSValue(time: CMTime(seconds: r.upperBound, preferredTimescale: 600))], queue: .main) { [weak p] in
                p?.pause()
                p?.seek(to: CMTime(seconds: r.lowerBound, preferredTimescale: 600))
            }
        }
        player = p
    }
}

extension AttachmentPick {
    /// Album aus dem Sendedialog vorbereiten und senden (erster Teil trägt die Antwort).
    @MainActor
    static func send(_ items: [MediaSendItem], level: PhotoQuality.Level, replyTo: String?, viewOnce: Bool = false) async {
        if viewOnce, let item = items.first { return await sendOnce(item, level: level, replyTo: replyTo) }
        MediaModel.shared.preparing += 1
        var parts = [AlbumItem]()
        var mentions = [[Mention]]()
        for item in items {
            do {
                // Bildunterschrift wie Text: außen ohne Leerraum, Erwähnungen rücken mit.
                let caption = MentionEditing.trimmed(item.caption, item.captionMentions, maxLength: Messenger.maxChatText)
                if var part = try await item.prepare(level: level, caption: caption.text) {
                    if case .file(var draft) = part {
                        draft.mentions = caption.mentions
                        part = .file(draft)
                    }
                    parts.append(part)
                    mentions.append(caption.mentions)
                }
            } catch {
                MediaModel.shared.error = error.localizedDescription
            }
        }
        MediaModel.shared.preparing -= 1
        guard !parts.isEmpty else {
            if MediaModel.shared.error == nil { MediaModel.shared.error = String(localized: "Fotos bzw. Videos ließen sich nicht laden") }
            return
        }
        await AppModel.shared.sendAlbum(parts, replyTo: replyTo, mentions: mentions)
    }

    /// „Einmal ansehen“: Foto im Umschlag (nie im Original), Video als Datei ohne Vorschaubild; ohne Bildunterschrift.
    @MainActor
    private static func sendOnce(_ item: MediaSendItem, level: PhotoQuality.Level, replyTo: String?) async {
        MediaModel.shared.preparing += 1
        defer { MediaModel.shared.preparing -= 1 }
        do {
            switch try await item.prepare(level: level == .original && !item.isVideo ? .high : level, caption: "") {
            case .photo(let jpeg, let width, let height, _):
                await AppModel.shared.sendViewOncePhoto(.init(jpeg: jpeg, width: width, height: height), replyTo: replyTo)
            case .file(let draft):
                // GIFs gehen sonst als Datei – hier als Foto.
                if !item.isVideo, let data = try? Data(contentsOf: draft.url), let photo = await Task.detached(operation: { PhotoQuality.encode(data, level: .high) }).value {
                    await AppModel.shared.sendViewOncePhoto(photo, replyTo: replyTo)
                } else {
                    await AppModel.shared.sendFile(draft, replyTo: replyTo, viewOnce: true)
                }
            case nil:
                MediaModel.shared.error = String(localized: "Fotos bzw. Videos ließen sich nicht laden")
            }
        } catch {
            MediaModel.shared.error = error.localizedDescription
        }
    }
}

/// Geschätzte Größe und Maße je Qualitätsstufe (MediaSendDialog.kt der App).
enum MediaEstimate {
    static func text(_ level: PhotoQuality.Level, item: MediaSendItem) -> String {
        let bytes = item.trim.map { t in item.duration > 0 ? Int64(Double(item.bytes) * (t.upperBound - t.lowerBound) / item.duration) : item.bytes } ?? item.bytes
        if level == .original { return bytes > 0 ? (item.trim == nil ? "" : "~") + size(bytes) : "—" }
        guard item.isVideo else {
            return "~" + size(Int64(level == .low ? 200 * 1024 : level.maxBytes)) + " · " + String(localized: "höchstens \(Int(level.maxSide)) px")
        }
        guard item.pixels != .zero, item.duration > 0 else { return "…" }
        let short = min(item.pixels.width, item.pixels.height), target: CGFloat = level == .low ? 480 : (level == .high ? 1080 : 720)
        let scale = min(1, target / short)
        let w = Int((item.pixels.width * scale).rounded()), h = Int((item.pixels.height * scale).rounded())
        // Ungefähre Datenraten der Exportstufen des Systems samt Ton.
        let rate = level == .low ? 1_600_000.0 : (level == .high ? 10_000_000 : 5_000_000)
        let seconds = item.trim.map { $0.upperBound - $0.lowerBound } ?? item.duration
        return "~" + size(min(bytes, Int64(rate * seconds / 8))) + " · \(w)×\(h)"
    }

    private static func size(_ bytes: Int64) -> String { ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file) }
}

/// Auswahl aus der Mediathek, die auf den Sendedialog wartet.
struct AttachmentPick: Identifiable {
    let id = UUID()
    let items: [MediaSendItem]
    let replyTo: String?
}

// ---------------------------------------------------------------- Video zuschneiden

enum VideoTrim {
    /// Ausschnitt ohne Umwandlung herausschneiden (umgewandelt wird danach je Qualitätsstufe).
    static func export(_ url: URL, range: ClosedRange<Double>) async throws -> URL {
        let asset = AVURLAsset(url: url)
        guard let session = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetPassthrough) else {
            throw MediaError(String(localized: "Video ließ sich nicht schneiden"))
        }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("trim-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let out = dir.appendingPathComponent(url.deletingPathExtension().lastPathComponent + ".mov")
        session.timeRange = CMTimeRange(start: CMTime(seconds: range.lowerBound, preferredTimescale: 600),
                                        end: CMTime(seconds: range.upperBound, preferredTimescale: 600))
        if #available(iOS 18, *) {
            do { try await session.export(to: out, as: .mov) } catch { throw MediaError(String(localized: "Video ließ sich nicht schneiden")) }
        } else {
            session.outputURL = out
            session.outputFileType = .mov
            await session.export()
            guard session.status == .completed else { throw MediaError(String(localized: "Video ließ sich nicht schneiden")) }
        }
        return out
    }

    static func time(_ s: Double) -> String {
        let t = Int(s.rounded())
        return String(format: "%d:%02d", t / 60, t % 60)
    }
}

/// „Video zuschneiden“: Video spielt die Auswahl in Schleife, darunter ein Filmstreifen mit zwei Griffen; oben
/// „0:12 – 1:42 · 1:30“. Die Griffe sind für VoiceOver Regler mit Zeitangabe.
struct VideoTrimView: View {
    @Environment(\.dismiss) private var dismiss
    let url: URL
    let initial: ClosedRange<Double>?
    let done: (ClosedRange<Double>?) -> Void
    @State private var duration: Double = 0
    @State private var start: Double = 0
    @State private var end: Double = 0
    @State private var frames: [UIImage] = []
    @State private var player = AVPlayer()
    @State private var loop: Any?
    @State private var dragStart: (Double, Double)?

    init(url: URL, range: ClosedRange<Double>?, done: @escaping (ClosedRange<Double>?) -> Void) {
        self.url = url
        self.initial = range
        self.done = done
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                VideoPlayer(player: player).frame(maxHeight: .infinity)
                Text("\(VideoTrim.time(start)) – \(VideoTrim.time(end)) · \(VideoTrim.time(end - start))")
                    .font(.subheadline.monospacedDigit()).foregroundStyle(.white)
                GeometryReader { geo in
                    let w = geo.size.width
                    let x0 = duration > 0 ? w * start / duration : 0
                    let x1 = duration > 0 ? w * end / duration : w
                    ZStack(alignment: .leading) {
                        HStack(spacing: 0) {
                            ForEach(frames.indices, id: \.self) { i in
                                Image(uiImage: frames[i]).resizable().scaledToFill().frame(width: w / CGFloat(max(1, frames.count)), height: 52).clipped()
                            }
                        }
                        .frame(width: w, height: 52, alignment: .leading)
                        .background(Color.gray.opacity(0.3))
                        Rectangle().fill(.black.opacity(0.6)).frame(width: max(0, x0), height: 52)
                        Rectangle().fill(.black.opacity(0.6)).frame(width: max(0, w - x1), height: 52).offset(x: x1)
                        RoundedRectangle(cornerRadius: 4).strokeBorder(.yellow, lineWidth: 3)
                            .frame(width: max(0, x1 - x0), height: 52).offset(x: x0)
                            .contentShape(Rectangle())
                            .gesture(DragGesture().onChanged { g in
                                let base = dragStart ?? (start, end)
                                if dragStart == nil { dragStart = (start, end) }
                                let len = base.1 - base.0
                                let d = g.translation.width / w * duration
                                let s = min(max(0, base.0 + d), duration - len)
                                start = s
                                end = s + len
                            }.onEnded { _ in dragStart = nil; restart() })
                        handle(x: x0, label: "Anfang", value: $start, other: end, isStart: true, width: w)
                        handle(x: x1, label: "Ende", value: $end, other: start, isStart: false, width: w)
                    }
                }
                .frame(height: 52)
                .padding(.horizontal, 20)
                .padding(.bottom, 20)
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle("Video zuschneiden")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        player.pause()
                        done(start <= 0.05 && end >= duration - 0.05 ? nil : start...end)
                        dismiss()
                    }
                }
            }
            .task { await load() }
            .onDisappear { player.pause() }
        }
    }

    private func handle(x: CGFloat, label: LocalizedStringKey, value: Binding<Double>, other: Double, isStart: Bool, width: CGFloat) -> some View {
        Capsule().fill(.yellow).frame(width: 14, height: 64)
            .offset(x: x - 7)
            .gesture(DragGesture().onChanged { g in
                let t = min(max(0, g.location.x / width * duration), duration)
                value.wrappedValue = isStart ? min(t, other - 1) : max(t, other + 1)
                player.seek(to: CMTime(seconds: value.wrappedValue, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
            }.onEnded { _ in restart() })
            .accessibilityElement()
            .accessibilityLabel(label)
            .accessibilityValue(VideoTrim.time(value.wrappedValue))
            .accessibilityAdjustableAction { dir in
                let step = 1.0
                let v = value.wrappedValue + (dir == .increment ? step : -step)
                value.wrappedValue = isStart ? min(max(0, v), other - 1) : max(min(duration, v), other + 1)
                restart()
            }
    }

    private func load() async {
        let asset = AVURLAsset(url: url)
        duration = (try? await asset.load(.duration).seconds) ?? 0
        start = initial?.lowerBound ?? 0
        end = initial?.upperBound ?? duration
        player.replaceCurrentItem(with: AVPlayerItem(asset: asset))
        restart()
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 160, height: 160)
        var out = [UIImage]()
        let n = 8
        for i in 0..<n {
            let t = CMTime(seconds: duration * (Double(i) + 0.5) / Double(n), preferredTimescale: 600)
            if let cg = try? await generator.image(at: t).image { out.append(UIImage(cgImage: cg)) }
        }
        frames = out
    }

    /// Auswahl in Schleife spielen.
    private func restart() {
        if let loop { player.removeTimeObserver(loop) }
        let s = start, e = end
        player.seek(to: CMTime(seconds: s, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        loop = player.addBoundaryTimeObserver(forTimes: [NSValue(time: CMTime(seconds: e, preferredTimescale: 600))], queue: .main) { [player] in
            player.seek(to: CMTime(seconds: s, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        player.play()
    }
}
