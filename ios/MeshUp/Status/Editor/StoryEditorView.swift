import AVFoundation
import MeshUpCore
import SwiftUI
import UIKit

/// Was der Status-Editor von außen braucht – in der App aus AppModel, StatusModel und NetworksModel (StoryEditorApp.swift), in
/// der Teilen-Erweiterung „Als Status teilen“ aus deren Messenger. Alles auf dem Hauptthread.
struct StoryEditorContext {
    /// Wen man in der Bildunterschrift erwähnen kann (wer den Status sehen darf).
    var mentionPeople: @MainActor () async -> [String: MentionPerson]
    var stickers: @MainActor () async -> [MySticker]
    var stickerImage: @MainActor (String) async -> UIImage?
    /// Gesendete Sticker nach vorn in „Zuletzt benutzt“.
    var stickersUsed: @MainActor ([String]) -> Void
    /// „Auch als WhatsApp-Status“: Name des Ziels; nil = keins.
    var netTarget: String?
    /// Akzentfarbe der App; die Teilen-Erweiterung kennt nur die aus dem Asset-Katalog.
    var accent: Color = .accentColor
    var onAccent: Color = .white
    var netDefault = false
    /// Wer den Status bekommt (Chip „Status (Meine Kontakte)“).
    var privacy: @MainActor () -> StoryPrivacy
    /// Status-Datenschutz zum Antippen des Chips; nil = nur anzeigen.
    var privacySheet: (@MainActor () -> AnyView)?
    /// „Video zuschneiden“; nil = keins (dann die ersten 90 s).
    var trimSheet: (@MainActor (URL, ClosedRange<Double>?, @escaping (ClosedRange<Double>?) -> Void) -> AnyView)?
    /// Bild einer Person in den Vorschlägen (Schlüssel, Name); nil = Anfangsbuchstabe.
    var avatar: (@MainActor (String, String) -> AnyView)?
    /// Posten; wirft mit einer Meldung, wenn es nicht ging.
    var post: @MainActor (StoryEditorOutput) async throws -> Void
}

/// Status-Editor für Foto und Video wie StoryEditorScreen der App: Emojis und eigene Sticker, Text mit Hervorhebung (Umrandung bzw.
/// Hintergrund, Farbe, Deckkraft, Stärke) und Schriftgröße, Zeichnen; Ebenen ziehen, mit zwei Fingern zoomen und drehen (der zweite
/// Finger darf überall liegen), leichtes Einrasten in der Mitte und bei 90°, Papierkorb unten. Fotos lassen sich drehen, Videos
/// zuschneiden. Unten Bildunterschrift mit Erwähnungen, „Auch als WhatsApp-Status“, Empfänger und Senden. Die Ebenen werden ins
/// Foto bzw. Video eingebrannt (StoryLayerArt) – die Vorschau zeichnet sie mit demselben Code.
struct StoryEditorView: View {
    enum Source {
        case photo(UIImage)
        case video(URL)
    }

    enum Mode {
        case none, text, draw
    }

    let source: Source
    let context: StoryEditorContext
    var initialCaption = ""
    let close: () -> Void
    let done: () -> Void

    @State private var model = StoryEditorModel()
    @State private var photo: UIImage?
    @State private var aspect: CGFloat?
    @State private var duration: Double = 0
    @State private var clip: ClosedRange<Double>?
    @State private var trimming = false
    @State private var trimOffered = false
    @State private var mode = Mode.none
    @State private var editingId: Int?
    @State private var drawColor = StoryOverlayStyle.colors[2]
    @State private var caption = ""
    @State private var mentions: [Mention] = []
    @State private var caret = 0
    @State private var people: [String: MentionPerson] = [:]
    @State private var alsoNet = false
    @State private var emojiPicker = false
    @State private var stickers: [MySticker] = []
    @State private var showPrivacy = false
    @State private var sending = false
    @State private var failed: String?
    @State private var note: String?
    @State private var loaded = false
    @Environment(\.displayScale) private var displayScale

    private var isVideo: Bool { if case .video = source { return true } else { return false } }
    private var clipLength: Double { clip.map { $0.upperBound - $0.lowerBound } ?? duration }
    private var tooLong: Bool { isVideo && clipLength > Double(StoryRules.maxVideoMs) / 1000 + 0.05 }

    var body: some View {
        GeometryReader { geo in
            let rect = Self.fit(aspect, in: geo.size)
            ZStack(alignment: .topLeading) {
                Color.black
                if aspect != nil {
                    media(rect)
                } else {
                    ProgressView().tint(.white).position(x: geo.size.width / 2, y: geo.size.height / 2)
                }
                if mode == .none && aspect != nil {
                    LayerGestureSurface(model: model) { id in
                        if model.overlays.first(where: { $0.id == id })?.isText == true {
                            editingId = id
                            mode = .text
                        }
                    }
                    .accessibilityHidden(true)
                }
            }
            .onAppear { model.place(rect, scale: displayScale) }
            .onChange(of: rect) { _, r in model.place(r, scale: displayScale) }
        }
        .ignoresSafeArea()
        .overlay { if mode != .text { controls.opacity(model.movingId == nil ? 1 : 0).animation(.easeInOut(duration: 0.15), value: model.movingId) } }
        .overlay {
            if mode == .text {
                StoryTextInput(initial: model.overlays.first { $0.id == editingId }, mediaWidth: model.frame.width) { text, color, size, highlight in
                    finishText(text, color: color, size: size, highlight: highlight)
                }
            }
        }
        .preferredColorScheme(.dark)
        .statusBarHidden(mode != .none)
        .task { await load() }
        .sheet(isPresented: $emojiPicker) {
            StoryEmojiPicker(stickers: stickers, stickerImage: { await context.stickerImage($0) }, pickEmoji: { e in
                emojiPicker = false
                model.add(StoryOverlay(id: model.nextId, text: e, color: StoryOverlayStyle.colors[0], emoji: true, y: 0.4))
            }, pickSticker: { id in
                emojiPicker = false
                Task { await addSticker(id) }
            })
        }
        .sheet(isPresented: $showPrivacy) { context.privacySheet?() }
        .fullScreenCover(isPresented: $trimming) {
            if case .video(let url) = source, let sheet = context.trimSheet {
                sheet(url, clip) { r in
                    if let r { clip = r } else if duration <= Double(StoryRules.maxVideoMs) / 1000 { clip = nil }
                }
            }
        }
        .alert("Status konnte nicht gesendet werden", isPresented: Binding(get: { failed != nil }, set: { if !$0 { failed = nil } })) {
            Button("OK") {}
        } message: { Text(failed ?? "") }
    }

    // ---------------------------------------------------------------- Bild

    /// Bild bzw. Video genau im Seitenverhältnis, beschnitten wie das Ergebnis – was über den Rand ragt, fehlt auch im Status.
    private func media(_ rect: CGRect) -> some View {
        let w = rect.width
        let h = rect.height
        return ZStack(alignment: .topLeading) {
            switch source {
            case .photo:
                if let photo { Image(uiImage: photo).resizable().frame(width: w, height: h) }
            case .video(let url):
                StoryLoopingVideo(url: url, clip: clip, paused: trimming || sending).frame(width: w, height: h)
            }
            Canvas { ctx, size in
                for s in model.strokes { stroke(s.points, color: s.color, width: s.width, in: &ctx, size: size) }
                if let d = model.drawing { stroke(d, color: drawColor, width: StoryOverlayStyle.strokeWidth, in: &ctx, size: size) }
            }
            .frame(width: w, height: h)
            .allowsHitTesting(false)
            if mode == .draw {
                Color.clear.contentShape(Rectangle()).frame(width: w, height: h)
                    .gesture(DragGesture(minimumDistance: 0).onChanged { v in
                        let p = CGPoint(x: v.location.x / max(w, 1), y: v.location.y / max(h, 1))
                        model.drawing = (model.drawing ?? []) + [p]
                    }.onEnded { _ in
                        if let d = model.drawing { model.strokes.append(StoryStroke(color: drawColor, points: d)) }
                        model.drawing = nil
                    })
                    .accessibilityIdentifier("story.editor.canvas")
            }
            ForEach(model.overlays) { o in
                if o.id != editingId { layer(o, w: w, h: h) }
            }
            .allowsHitTesting(false)
            if let s = model.snapped { guides(vertical: s.centerX, horizontal: s.centerY, w: w, h: h) }
            if let id = model.movingId {
                let over = model.overlays.first { $0.id == id }.map(StoryLayers.overTrash) == true
                Image(systemName: "trash.fill")
                    .foregroundStyle(.white)
                    .frame(width: over ? 68 : 56, height: over ? 68 : 56)
                    .background(over ? Color(red: 0xE5 / 255, green: 0x39 / 255, blue: 0x35 / 255) : .black.opacity(0.5), in: Circle())
                    .animation(.easeOut(duration: 0.12), value: over)
                    .position(x: w / 2, y: h - 16 - 34)
                    .allowsHitTesting(false)
            }
        }
        .frame(width: w, height: h, alignment: .topLeading)
        .clipped()
        .offset(x: rect.minX, y: rect.minY)
    }

    private func stroke(_ points: [CGPoint], color: UInt32, width: CGFloat, in ctx: inout GraphicsContext, size: CGSize) {
        guard !points.isEmpty else { return }
        ctx.stroke(Path(StoryLayerArt.path(points, width: size.width, height: size.height)), with: .color(Color(uiColor: StoryLayerArt.color(color))),
                   style: StrokeStyle(lineWidth: width * size.width, lineCap: .round, lineJoin: .round))
    }

    @ViewBuilder
    private func layer(_ o: StoryOverlay, w: CGFloat, h: CGFloat) -> some View {
        let faded = o.id == model.movingId && StoryLayers.overTrash(o)
        Group {
            if let id = o.sticker {
                if let image = model.stickerImages[id] {
                    let s = StoryLayerArt.stickerSize(image, width: w)
                    Image(image, scale: 1, label: Text("Sticker")).resizable().frame(width: s.width, height: s.height)
                }
            } else if let art = model.art(o) {
                Image(art.image, scale: displayScale, label: Text(verbatim: o.text)).resizable().frame(width: art.full.width, height: art.full.height)
            }
        }
        .scaleEffect(o.scale)
        .rotationEffect(.degrees(o.rotation))
        .opacity(faded ? 0.45 : 1)
        .position(x: o.x * w, y: o.y * h)
        .accessibilityIdentifier(o.sticker != nil ? "story.layer.sticker" : o.emoji ? "story.layer.emoji" : "story.layer.text")
    }

    /// Dezente Hilfslinien, solange eine Ebene in der Mitte eingerastet ist.
    private func guides(vertical: Bool, horizontal: Bool, w: CGFloat, h: CGFloat) -> some View {
        Canvas { ctx, size in
            func line(_ a: CGPoint, _ b: CGPoint, _ c: Color) {
                var p = Path()
                p.move(to: a)
                p.addLine(to: b)
                ctx.stroke(p, with: .color(c), lineWidth: 1)
            }
            if vertical {
                line(CGPoint(x: size.width / 2 + 1, y: 0), CGPoint(x: size.width / 2 + 1, y: size.height), .black.opacity(0.3))
                line(CGPoint(x: size.width / 2, y: 0), CGPoint(x: size.width / 2, y: size.height), .white.opacity(0.9))
            }
            if horizontal {
                line(CGPoint(x: 0, y: size.height / 2 + 1), CGPoint(x: size.width, y: size.height / 2 + 1), .black.opacity(0.3))
                line(CGPoint(x: 0, y: size.height / 2), CGPoint(x: size.width, y: size.height / 2), .white.opacity(0.9))
            }
        }
        .frame(width: w, height: h)
        .allowsHitTesting(false)
    }

    // ---------------------------------------------------------------- Bedienung

    private var controls: some View {
        VStack(spacing: 0) {
            topBar
            if let note {
                Text(note).font(.footnote).foregroundStyle(.white).padding(8).background(.black.opacity(0.6), in: Capsule()).padding(.top, 6)
            }
            if mode == .draw {
                HStack {
                    Spacer()
                    StoryColorRow(selected: drawColor, vertical: true) { drawColor = $0 }.padding(.trailing, 10)
                }
                .padding(.top, 12)
            }
            Spacer()
            if mode == .none { bottomBar }
        }
    }

    private var topBar: some View {
        HStack(spacing: 4) {
            switch mode {
            case .draw:
                StoryToolButton(action: { if !model.strokes.isEmpty { model.strokes.removeLast() } }) { Image(systemName: "arrow.uturn.backward") }
                    .accessibilityLabel("Rückgängig")
                    .accessibilityIdentifier("story.editor.undo")
                Spacer()
                Button { mode = .none } label: { Text("Fertig").font(.headline).foregroundStyle(.white).padding(.horizontal, 10) }
                    .accessibilityIdentifier("story.editor.drawDone")
            case .none, .text:
                StoryToolButton(action: close) { Image(systemName: "xmark") }
                    .accessibilityLabel("Schließen")
                    .accessibilityIdentifier("story.editor.close")
                Spacer()
                if !isVideo && model.overlays.isEmpty && model.strokes.isEmpty && photo != nil {
                    StoryToolButton(action: rotate) { Image(systemName: "rotate.right") }
                        .accessibilityLabel("Drehen")
                        .accessibilityIdentifier("story.editor.rotate")
                }
                if isVideo && duration > 0 && context.trimSheet != nil {
                    StoryToolButton(action: { trimming = true }) { Image(systemName: "scissors") }
                        .accessibilityLabel("Video zuschneiden")
                        .accessibilityIdentifier("story.editor.trim")
                }
                StoryToolButton(action: openEmojis) { Image(systemName: "face.smiling") }
                    .accessibilityLabel("Emojis und Sticker")
                    .accessibilityIdentifier("story.editor.emoji")
                StoryToolButton(action: {
                    editingId = nil
                    mode = .text
                }) { Image(systemName: "textformat") }
                    .accessibilityLabel("Text")
                    .accessibilityIdentifier("story.editor.text")
                StoryToolButton(action: { mode = .draw }) { Image(systemName: "pencil.tip") }
                    .accessibilityLabel("Zeichnen")
                    .accessibilityIdentifier("story.editor.draw")
            }
        }
        .font(.system(size: 18, weight: .semibold))
        .padding(.horizontal, 8)
        .padding(.top, 4)
    }

    private var bottomBar: some View {
        VStack(alignment: .leading, spacing: 10) {
            if isVideo, let c = clip {
                Button { if context.trimSheet != nil { trimming = true } } label: {
                    Text("Ausschnitt \(Self.label(c))").font(.footnote).foregroundStyle(.white.opacity(0.85))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("story.editor.clip")
            }
            if tooLong {
                Text("Status-Videos sind höchstens 90 Sekunden lang – bitte zuschneiden.")
                    .font(.footnote).foregroundStyle(.white).padding(8).background(.black.opacity(0.6), in: Capsule())
            }
            StoryMentionSuggestions(text: caption, caret: caret, mentions: mentions, people: people, avatar: context.avatar) { inserted in
                mentions = inserted.mentions
                caret = inserted.caret
                caption = inserted.text
            }
            StoryMentionField(text: $caption, mentions: $mentions, caret: $caret, identifier: "story.editor.caption")
                .padding(.horizontal, 18)
                .padding(.vertical, 12)
                .overlay(alignment: .leading) {
                    if caption.isEmpty {
                        Text("Bildunterschrift hinzufügen …").foregroundStyle(.white.opacity(0.7)).padding(.leading, 18).allowsHitTesting(false)
                    }
                }
                .background(.white.opacity(0.15), in: RoundedRectangle(cornerRadius: 24))
            if let name = context.netTarget { StoryNetToggle(name: name, on: $alsoNet) }
            HStack {
                privacyChip
                Spacer()
                Button(action: send) {
                    ZStack {
                        Circle().fill(context.accent).frame(width: 56, height: 56)
                        if sending { ProgressView().tint(context.onAccent) } else { Image(systemName: "paperplane.fill").font(.title2).foregroundStyle(context.onAccent) }
                    }
                }
                .buttonStyle(.plain)
                .disabled(sending || aspect == nil || tooLong)
                .accessibilityLabel("Senden")
                .accessibilityIdentifier("story.editor.send")
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(.black.opacity(0.35))
    }

    private var privacyChip: some View {
        let label: String
        switch context.privacy() {
        case .except: label = String(localized: "Meine Kontakte außer …")
        case .only: label = String(localized: "Nur teilen mit …")
        case .contacts: label = String(localized: "Meine Kontakte")
        }
        return Button { if context.privacySheet != nil { showPrivacy = true } } label: {
            Text("Status (\(label))")
                .font(.subheadline)
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.white.opacity(0.18), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("story.editor.privacy")
    }

    // ---------------------------------------------------------------- Abläufe

    private func load() async {
        guard !loaded else { return }
        loaded = true
        caption = initialCaption
        caret = (initialCaption as NSString).length
        alsoNet = context.netDefault
        switch source {
        case .photo(let image):
            let box = ImageBox(image: image)
            let prepared = await Task.detached { ImageBox(image: StoryEditorModel.prepare(box.image)) }.value
            photo = prepared.image
            aspect = prepared.image.size.height > 0 ? prepared.image.size.width / prepared.image.size.height : 1
        case .video(let url):
            let info = await StoryEditorPost.videoInfo(url)
            duration = info?.duration ?? 0
            aspect = info?.aspect ?? 9.0 / 16.0
            // Länger als erlaubt: Der Ausschnitt beginnt mit dem Anfang, der Zuschnitt öffnet sich gleich (einmal).
            if duration > Double(StoryRules.maxVideoMs) / 1000 {
                clip = 0...Double(StoryRules.maxVideoMs) / 1000
                if context.trimSheet != nil && !trimOffered {
                    trimOffered = true
                    trimming = true
                }
            }
        }
        people = await context.mentionPeople()
    }

    private func openEmojis() {
        Task {
            stickers = await context.stickers()
            emojiPicker = true
        }
    }

    /// Sticker [id] aus der eigenen Sammlung als neue Ebene – wie ein Emoji, nur größer.
    private func addSticker(_ id: String) async {
        if model.stickerImages[id] == nil {
            guard let image = await context.stickerImage(id), let cg = StoryEditorModel.cgImage(image) else {
                flash(String(localized: "Der Sticker ist (noch) nicht auf diesem Gerät"))
                return
            }
            model.stickerImages[id] = cg
        }
        model.add(StoryOverlay(id: model.nextId, text: "", color: StoryOverlayStyle.colors[0], emoji: false, y: 0.4, sticker: id))
    }

    private func finishText(_ text: String, color: UInt32, size: CGFloat, highlight: TextHighlight) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let id = editingId, var o = model.overlays.first(where: { $0.id == id }) {
            if trimmed.isEmpty {
                model.remove(id)
            } else {
                o.text = trimmed
                o.color = color
                o.size = size
                o.highlight = highlight
                model.replace(o)
            }
        } else if !trimmed.isEmpty {
            model.add(StoryOverlay(id: model.nextId, text: trimmed, color: color, emoji: false, size: size, highlight: highlight))
        }
        editingId = nil
        mode = .none
    }

    private func rotate() {
        guard let p = photo, let rotated = StoryEditorModel.rotated(p) else { return }
        photo = rotated
        aspect = rotated.size.height > 0 ? rotated.size.width / rotated.size.height : 1
    }

    private func flash(_ text: String) {
        note = text
        Task {
            try? await Task.sleep(for: .seconds(2.5))
            if note == text { note = nil }
        }
    }

    private func send() {
        guard !sending, let aspect else { return }
        sending = true
        let layers = Layers(overlays: model.overlays, strokes: model.strokes, stickers: model.stickerImages)
        let used = Array(Set(layers.overlays.compactMap(\.sticker)))
        let text = caption
        let spans = mentions
        let net = alsoNet && context.netTarget != nil
        Task {
            do {
                let media: StoryEditorOutput.Media
                switch source {
                case .photo:
                    guard let p = photo else { throw MediaError(String(localized: "Status konnte nicht gesendet werden")) }
                    let base = ImageBox(image: p)
                    let burned = await Task.detached {
                        StoryLayerArt.photo(base.image, overlays: layers.overlays, strokes: layers.strokes, stickers: layers.stickers).map(ImageBox.init)
                    }.value
                    guard let burned else { throw MediaError(String(localized: "Status konnte nicht gesendet werden")) }
                    media = .photo(burned.image)
                case .video(let url):
                    let overlay = StoryLayerArt.videoOverlay(aspect: aspect, overlays: layers.overlays, strokes: layers.strokes, stickers: layers.stickers)
                    media = .video(url, clip: clip, overlay: overlay)
                }
                if !used.isEmpty { context.stickersUsed(used) }
                try await context.post(StoryEditorOutput(media: media, caption: text, mentions: spans, alsoNet: net))
                sending = false
                done()
            } catch {
                failed = error.localizedDescription
                sending = false
            }
        }
    }

    // ---------------------------------------------------------------- Hilfen

    /// Größtes Rechteck im Seitenverhältnis [aspect] mittig in [size].
    static func fit(_ aspect: CGFloat?, in size: CGSize) -> CGRect {
        guard let aspect, aspect > 0, size.width > 0, size.height > 0 else { return CGRect(origin: .zero, size: size) }
        var w = size.width
        var h = w / aspect
        if h > size.height {
            h = size.height
            w = h * aspect
        }
        return CGRect(x: ((size.width - w) / 2).rounded(), y: ((size.height - h) / 2).rounded(), width: w.rounded(), height: h.rounded())
    }

    /// „0:12 – 1:42 · 1:30“ (VideoTrim.label der App).
    static func label(_ c: ClosedRange<Double>) -> String {
        "\(clock(c.lowerBound)) – \(clock(c.upperBound)) · \(clock(c.upperBound - c.lowerBound))"
    }

    static func clock(_ s: Double) -> String {
        let t = Int(s.rounded())
        return String(format: "%d:%02d", t / 60, t % 60)
    }

    private struct ImageBox: @unchecked Sendable { let image: UIImage }

    private struct Layers: @unchecked Sendable {
        let overlays: [StoryOverlay]
        let strokes: [StoryStroke]
        let stickers: [String: CGImage]
    }
}

/// Ebenen, Striche und Zustand der Geste – geteilt zwischen der SwiftUI-Fläche und der Geste (UIKit).
@MainActor
@Observable
final class StoryEditorModel {
    var overlays: [StoryOverlay] = []
    var strokes: [StoryStroke] = []
    var drawing: [CGPoint]?
    var nextId = 1
    /// Zuletzt berührte bzw. neue Ebene: Ziel der Zwei-Finger-Geste, wenn beide Finger daneben liegen.
    var selectedId: Int?
    /// Die gerade bewegte Ebene und was eingerastet ist (Hilfslinien).
    var movingId: Int?
    var snapped: StoryLayers.Snapped?
    var stickerImages: [String: CGImage] = [:]
    /// Wo das Bild auf der Editorfläche liegt (Punkte).
    private(set) var frame = StoryLayers.Frame(left: 0, top: 0, width: 1, height: 1)
    @ObservationIgnored private(set) var scale: CGFloat = 2
    @ObservationIgnored private var arts: [ArtKey: StoryLayerArt.Art] = [:]

    private struct ArtKey: Hashable {
        let text: String
        let color: UInt32
        let emoji: Bool
        let size: CGFloat
        let kind: TextHighlight.Kind
        let highlightColor: UInt32?
        let alpha: CGFloat
        let weight: TextHighlight.Weight
        let width: CGFloat
        let scale: CGFloat
    }

    func place(_ rect: CGRect, scale: CGFloat) {
        let f = StoryLayers.Frame(left: rect.minX, top: rect.minY, width: max(rect.width, 1), height: max(rect.height, 1))
        if f != frame { frame = f }
        self.scale = scale
    }

    /// Gesetzte Text- bzw. Emoji-Ebene in der Vorschau (gemerkt; Lage, Größe und Drehung ändern sie nicht).
    func art(_ o: StoryOverlay) -> StoryLayerArt.Art? {
        let h = StoryHighlight.of(o)
        let key = ArtKey(text: o.text, color: o.color, emoji: o.emoji, size: o.size, kind: h.kind, highlightColor: h.color, alpha: h.alpha,
                         weight: h.weight, width: frame.width, scale: scale)
        if let a = arts[key] { return a }
        guard let a = StoryLayerArt.text(o, width: frame.width, pixelScale: scale) else { return nil }
        if arts.count > 120 { arts.removeAll() }
        arts[key] = a
        return a
    }

    /// Ungedrehte Größe einer Ebene bei Maßstab 1 für den Treffer-Test.
    func size(_ o: StoryOverlay) -> CGSize? {
        if let id = o.sticker { return stickerImages[id].map { StoryLayerArt.stickerSize($0, width: frame.width) } }
        return art(o)?.size
    }

    func hit(_ p: CGPoint) -> StoryOverlay? {
        var sizes = [Int: CGSize]()
        for o in overlays { if let s = size(o) { sizes[o.id] = s } }
        return StoryLayers.hitTest(overlays, sizes: sizes, frame: frame, p, minTouch: 48)
    }

    func add(_ o: StoryOverlay) {
        overlays.append(o)
        selectedId = o.id
        nextId = max(nextId, o.id) + 1
    }

    func replace(_ o: StoryOverlay) {
        if let i = overlays.firstIndex(where: { $0.id == o.id }) { overlays[i] = o }
    }

    func remove(_ id: Int) {
        overlays.removeAll { $0.id == id }
        if selectedId == id { selectedId = nil }
    }

    /// Die bewegte Ebene kommt nach vorn.
    func bringToFront(_ id: Int) -> StoryOverlay? {
        guard let i = overlays.firstIndex(where: { $0.id == id }) else { return nil }
        let o = overlays.remove(at: i)
        overlays.append(o)
        return o
    }

    /// Foto zum Bearbeiten: aufrecht, längste Seite höchstens 1600 px (so groß wird der Status).
    nonisolated static func prepare(_ image: UIImage) -> UIImage {
        let scale = min(1, CGFloat(StoryRules.maxPhotoSide) / max(image.size.width * image.scale, image.size.height * image.scale, 1))
        let size = CGSize(width: max(1, (image.size.width * image.scale * scale).rounded()), height: max(1, (image.size.height * image.scale * scale).rounded()))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
    }

    /// Um 90° im Uhrzeigersinn gedreht.
    static func rotated(_ image: UIImage) -> UIImage? {
        let size = CGSize(width: image.size.height, height: image.size.width)
        let format = UIGraphicsImageRendererFormat()
        format.scale = image.scale
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            ctx.cgContext.translateBy(x: size.width, y: 0)
            ctx.cgContext.rotate(by: .pi / 2)
            image.draw(in: CGRect(origin: .zero, size: image.size))
        }
    }

    /// Bild als CGImage (aufrecht).
    static func cgImage(_ image: UIImage) -> CGImage? {
        if image.imageOrientation == .up, let cg = image.cgImage { return cg }
        let format = UIGraphicsImageRendererFormat()
        format.scale = image.scale
        return UIGraphicsImageRenderer(size: image.size, format: format).image { _ in image.draw(at: .zero) }.cgImage
    }
}

/// „Auch als WhatsApp-Status“ im Editor (NetStatusToggle der App) – mit dem Namen des Ziels von außen, damit es auch in der
/// Teilen-Erweiterung geht.
private struct StoryNetToggle: View {
    let name: String
    @Binding var on: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Toggle(isOn: $on) {
                Label(String(localized: "Auch als \(name)-Status"), systemImage: "circle.dashed").font(.subheadline.weight(.semibold))
            }
            .tint(.green)
            .accessibilityIdentifier("story.composer.alsoNet")
            if on {
                Text("Wer ihn in \(name) sieht, bestimmt deine Status-Privatsphäre in \(name). Deine MeshUp-Auswahl gilt nur in MeshUp.")
                    .font(.caption).opacity(0.8)
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(.black.opacity(0.35), in: RoundedRectangle(cornerRadius: 16))
    }
}

/// Vorschau des gewählten Videos in Schleife, zugeschnitten nur der Ausschnitt [clip]; [paused] solange der Zuschnitt offen ist.
struct StoryLoopingVideo: UIViewRepresentable {
    let url: URL
    let clip: ClosedRange<Double>?
    let paused: Bool

    final class PlayerView: UIView {
        override static var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
        var looper: AVPlayerLooper?
        var clip: ClosedRange<Double>?
        var started = false
    }

    func makeUIView(context: Context) -> PlayerView {
        let view = PlayerView()
        view.backgroundColor = .black
        view.playerLayer.videoGravity = .resize
        view.isUserInteractionEnabled = false
        try? AVAudioSession.sharedInstance().setCategory(.ambient)
        return view
    }

    func updateUIView(_ view: PlayerView, context: Context) {
        if !view.started || view.clip != clip {
            view.started = true
            view.clip = clip
            let player = AVQueuePlayer()
            player.preventsDisplaySleepDuringVideoPlayback = false
            let item = AVPlayerItem(url: url)
            let range = clip.map { CMTimeRange(start: CMTime(seconds: $0.lowerBound, preferredTimescale: 600), end: CMTime(seconds: $0.upperBound, preferredTimescale: 600)) }
            view.looper = range.map { AVPlayerLooper(player: player, templateItem: item, timeRange: $0) } ?? AVPlayerLooper(player: player, templateItem: item)
            view.playerLayer.player = player
        }
        if paused { view.playerLayer.player?.pause() } else { view.playerLayer.player?.play() }
    }

    static func dismantleUIView(_ view: PlayerView, coordinator: ()) {
        view.playerLayer.player?.pause()
        view.looper = nil
    }
}

/// Geste für die Ebenen auf der ganzen Editorfläche (detectLayerGestures der App): Der erste Finger auf einer Ebene wählt sie,
/// einer zieht sie, zwei verschieben, zoomen und drehen sie – der zweite darf irgendwo liegen. Liegt der erste daneben, gilt eine
/// Zwei-Finger-Geste der zuletzt gewählten. Antippen einer Textebene öffnet sie zum Schreiben. Annahme (iOS): UIKit-Gesten
/// (Ziehen, Zoomen, Drehen gleichzeitig) statt der Zeigerereignisse von Compose – das Verhalten ist dasselbe.
private struct LayerGestureSurface: UIViewRepresentable {
    let model: StoryEditorModel
    let tap: (Int) -> Void

    final class TouchView: UIView {
        var down: ((CGPoint, Int) -> Void)?

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
            if let t = touches.first { down?(t.location(in: self), event?.allTouches?.count ?? touches.count) }
            super.touchesBegan(touches, with: event)
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(model: model, tap: tap) }

    func makeUIView(context: Context) -> TouchView {
        let view = TouchView()
        view.backgroundColor = .clear
        view.isMultipleTouchEnabled = true
        let c = context.coordinator
        c.view = view
        view.down = { [weak c] p, count in c?.touchDown(p, count: count) }
        let pan = UIPanGestureRecognizer(target: c, action: #selector(Coordinator.changed(_:)))
        pan.maximumNumberOfTouches = 2
        let pinch = UIPinchGestureRecognizer(target: c, action: #selector(Coordinator.changed(_:)))
        let rotation = UIRotationGestureRecognizer(target: c, action: #selector(Coordinator.changed(_:)))
        let tap = UITapGestureRecognizer(target: c, action: #selector(Coordinator.tapped(_:)))
        for g in [pan, pinch, rotation, tap] as [UIGestureRecognizer] {
            g.delegate = c
            view.addGestureRecognizer(g)
        }
        return view
    }

    func updateUIView(_ view: TouchView, context: Context) {
        context.coordinator.model = model
        context.coordinator.tap = tap
    }

    @MainActor
    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var model: StoryEditorModel
        var tap: (Int) -> Void
        weak var view: UIView?
        /// Ebene unter dem ersten Finger.
        private var anchor: Int?
        private var target: Int?
        private var anchored = false
        private var active = Set<ObjectIdentifier>()
        private var last = [ObjectIdentifier: (CGPoint, Int)]()
        private var raw: StoryOverlay?
        private let haptics = UISelectionFeedbackGenerator()

        init(model: StoryEditorModel, tap: @escaping (Int) -> Void) {
            self.model = model
            self.tap = tap
        }

        func touchDown(_ p: CGPoint, count: Int) {
            guard active.isEmpty, count == 1 else { return }
            anchor = model.hit(p)?.id
            if let anchor { model.selectedId = anchor }
        }

        func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
            if g is UITapGestureRecognizer { return model.hit(g.location(in: view)) != nil }
            if target != nil { return true }
            if anchor != nil { return true }
            // Erster Finger daneben: erst zwei Finger machen daraus eine Geste – auf der zuletzt gewählten Ebene.
            let selected = model.selectedId.flatMap { id in model.overlays.contains { $0.id == id } ? id : nil }
            return selected != nil && (g.numberOfTouches >= 2 || !(g is UIPanGestureRecognizer))
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

        @objc func tapped(_ g: UITapGestureRecognizer) {
            guard g.state == .ended, let o = model.hit(g.location(in: view)) else { return }
            model.selectedId = o.id
            tap(o.id)
        }

        @objc func changed(_ g: UIGestureRecognizer) {
            let key = ObjectIdentifier(g)
            switch g.state {
            case .began:
                active.insert(key)
                if target == nil { start() }
                last[key] = (g.location(in: view), g.numberOfTouches)
            case .changed:
                step(g)
            default:
                active.remove(key)
                last[key] = nil
                if active.isEmpty { end() }
            }
        }

        private func start() {
            let selected = model.selectedId.flatMap { id in model.overlays.contains { $0.id == id } ? id : nil }
            guard let id = anchor ?? selected, let o = model.bringToFront(id) else { return }
            target = id
            anchored = anchor != nil
            raw = o
            model.snapped = StoryLayers.snap(o, frame: model.frame, distance: 8)
            model.movingId = id
            model.selectedId = id
        }

        private func step(_ g: UIGestureRecognizer) {
            guard target != nil, let o = raw else { return }
            let key = ObjectIdentifier(g)
            let p = g.location(in: view)
            let n = g.numberOfTouches
            // Kommt ein Finger dazu oder geht einer, springt der Schwerpunkt – dann ohne Weg.
            let from = last[key].flatMap { $0.1 == n ? $0.0 : nil } ?? p
            last[key] = (p, n)
            var m = LayerMotion(from: from, to: p, zoom: 1, rotation: 0, anchored: anchored)
            if let pinch = g as? UIPinchGestureRecognizer {
                m.zoom = pinch.scale.isFinite && pinch.scale > 0 ? pinch.scale : 1
                pinch.scale = 1
            } else if let r = g as? UIRotationGestureRecognizer {
                m.rotation = r.rotation * 180 / .pi
                r.rotation = 0
                m.from = p
            } else if n >= 2 && active.count > 1 {
                // Mit zwei Fingern verschiebt das Zoomen (sein Schwerpunkt), nicht noch einmal das Ziehen.
                m.from = p
            }
            let next = StoryLayers.transform(o, frame: model.frame, from: m.from, to: m.to, zoom: m.zoom, rotation: m.rotation, anchored: m.anchored)
            raw = next
            let s = StoryLayers.snap(next, frame: model.frame, distance: 8)
            if let before = model.snapped, (s.centerX && !before.centerX) || (s.centerY && !before.centerY) || (s.angle && !before.angle) {
                haptics.selectionChanged()
            }
            model.snapped = s
            model.replace(s.overlay)
        }

        private func end() {
            // Auf dem Papierkorb losgelassen: weg damit.
            if let id = model.movingId, let o = model.overlays.first(where: { $0.id == id }), StoryLayers.overTrash(o) { model.remove(id) }
            model.movingId = nil
            model.snapped = nil
            raw = nil
            target = nil
            anchor = nil
        }
    }
}
