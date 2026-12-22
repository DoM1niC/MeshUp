import CoreImage
import CoreImage.CIFilterBuiltins
import ImageIO
import MeshUpCore
import Photos
import SwiftUI
import UniformTypeIdentifiers
import Vision

// Sticker erstellen wie in der App (StickerEditorScreen.kt), in zwei Schritten: Motiv freistellen (Vision statt U²-Netp/MagicTouch,
// auf dem Gerät), „Zuschneiden“, „Motiv wählen“, Radierer und Wiederherstellen mit Pinselgröße, Rückgängig; dann „Sticker
// fertigstellen“ mit weißem Rand, Emoji, Ziel (Favoriten bzw. ein Paket, auch neu) und Senden, Speichern, Kopieren, Teilen, In Galerie.
// Ausgabe 512 × 512 mit Transparenz, das Motiv mit kleinem Rand eingepasst – WebP, wenn das System es schreiben kann, sonst PNG.
// Rechnen an Bild und Maske: im Kern (Stickers/CutoutMask.swift, CutoutImage.swift); Fläche zum Malen: StickerCanvas.swift.

enum StickerImages {
    static let side: CGFloat = 512
    static let maxBytes = 100 * 1024

    /// Was Vision im Bild findet: je Motiv eine Maske in Bildgröße.
    enum Subjects: Sendable {
        /// Freistellen geht auf diesem Gerät nicht (z. B. Simulator).
        case unavailable
        case found([CutoutMask])
    }

    static func subjects(_ image: CGImage) async -> Subjects {
        await Task.detached(priority: .userInitiated) { () -> Subjects in
            let request = VNGenerateForegroundInstanceMaskRequest()
            let handler = VNImageRequestHandler(cgImage: image, options: [:])
            guard (try? handler.perform([request])) != nil else { return .unavailable }
            guard let result = request.results?.first else { return .found([]) }
            let masks = result.allInstances.prefix(16).compactMap { i in
                (try? result.generateScaledMaskForImage(forInstances: IndexSet(integer: i), from: handler)).flatMap(mask)
            }
            return .found(masks.filter { $0.width == image.width && $0.height == image.height })
        }.value
    }

    /// Maske aus dem Puffer von Vision (eine Gleitkommazahl 0…1 je Pixel).
    private static func mask(_ buffer: CVPixelBuffer) -> CutoutMask? {
        guard CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_OneComponent32Float,
              CVPixelBufferLockBaseAddress(buffer, .readOnly) == kCVReturnSuccess else { return nil }
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        let w = CVPixelBufferGetWidth(buffer), h = CVPixelBufferGetHeight(buffer), stride = CVPixelBufferGetBytesPerRow(buffer)
        guard w > 0, h > 0, let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        var alpha = [UInt8](repeating: 0, count: w * h)
        for y in 0..<h {
            let row = base.advanced(by: y * stride).assumingMemoryBound(to: Float32.self)
            for x in 0..<w { alpha[y * w + x] = UInt8(max(0, min(255, row[x] * 255))) }
        }
        return CutoutMask(width: w, height: h, alpha: alpha)
    }

    /// Auf 512 × 512 einpassen (kleiner Rand), optional mit weißem Rand ums Motiv.
    static func compose(_ motif: UIImage, outline: Bool) -> UIImage {
        let canvas = CGSize(width: side, height: side)
        let margin: CGFloat = outline ? 26 : 16
        let box = CGSize(width: side - 2 * margin, height: side - 2 * margin)
        let scale = min(box.width / motif.size.width, box.height / motif.size.height)
        let size = CGSize(width: motif.size.width * scale, height: motif.size.height * scale)
        let origin = CGPoint(x: (side - size.width) / 2, y: (side - size.height) / 2)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        return UIGraphicsImageRenderer(size: canvas, format: format).image { ctx in
            if outline, let mask = outlineMask(motif, size: size, radius: 10) {
                // Weiße Silhouette, etwas größer als das Motiv.
                ctx.cgContext.saveGState()
                ctx.cgContext.translateBy(x: 0, y: side)
                ctx.cgContext.scaleBy(x: 1, y: -1)
                let rect = CGRect(x: origin.x - 10, y: side - origin.y - size.height - 10, width: size.width + 20, height: size.height + 20)
                ctx.cgContext.clip(to: rect, mask: mask)
                ctx.cgContext.setFillColor(UIColor.white.cgColor)
                ctx.cgContext.fill(rect)
                ctx.cgContext.restoreGState()
            }
            motif.draw(in: CGRect(origin: origin, size: size))
        }
    }

    /// Alpha des Motivs, um [radius] Punkte geweitet (CIMorphologyMaximum), als Maske.
    private static func outlineMask(_ motif: UIImage, size: CGSize, radius: CGFloat) -> CGImage? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        let padded = CGSize(width: size.width + 2 * radius, height: size.height + 2 * radius)
        let base = UIGraphicsImageRenderer(size: padded, format: format).image { _ in
            motif.draw(in: CGRect(x: radius, y: radius, width: size.width, height: size.height))
        }
        guard let ci = CIImage(image: base) else { return nil }
        let alpha = CIFilter.colorMatrix()
        alpha.inputImage = ci
        // Maske aus dem Alphakanal: weiß, wo Motiv.
        alpha.rVector = CIVector(x: 0, y: 0, z: 0, w: 1)
        alpha.gVector = CIVector(x: 0, y: 0, z: 0, w: 1)
        alpha.bVector = CIVector(x: 0, y: 0, z: 0, w: 1)
        alpha.aVector = CIVector(x: 0, y: 0, z: 0, w: 1)
        let grow = CIFilter.morphologyMaximum()
        grow.inputImage = alpha.outputImage
        grow.radius = Float(radius)
        guard let out = grow.outputImage?.cropped(to: CGRect(origin: .zero, size: padded)) else { return nil }
        let gray = CGColorSpaceCreateDeviceGray()
        guard let cg = CIContext().createCGImage(out, from: out.extent, format: .L8, colorSpace: gray) else { return nil }
        return cg
    }

    /// Sticker-Datei: WebP (Qualität passt sich an) bzw. PNG; höchstens [maxBytes] angestrebt, nie über die Grenze des Kerns.
    static func encode(_ image: UIImage) -> Data? {
        guard let cg = image.cgImage else { return nil }
        let types = (CGImageDestinationCopyTypeIdentifiers() as? [String]) ?? []
        if types.contains(UTType.webP.identifier) {
            for q in [0.9, 0.8, 0.7, 0.55, 0.4] as [CGFloat] {
                if let d = write(cg, type: UTType.webP, quality: q), d.count <= maxBytes { return d }
            }
        }
        if let png = write(cg, type: .png, quality: nil), png.count <= StickerRules.maxOwnBytes { return png }
        // Zu groß: kleiner rechnen (384 px).
        let small = UIGraphicsImageRenderer(size: CGSize(width: 384, height: 384), format: {
            let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = false; return f
        }()).image { _ in image.draw(in: CGRect(x: 0, y: 0, width: 384, height: 384)) }
        return small.cgImage.flatMap { write($0, type: .png, quality: nil) }
    }

    /// In die Mediathek legen (nur hinzufügen – keine Leseberechtigung nötig); PNG behält die Transparenz.
    static func toGallery(_ png: Data, name: String) async -> Bool {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { return false }
        return (try? await PHPhotoLibrary.shared().performChanges {
            let options = PHAssetResourceCreationOptions()
            options.originalFilename = name
            PHAssetCreationRequest.forAsset().addResource(with: .photo, data: png, options: options)
        }) != nil
    }

    private static func write(_ cg: CGImage, type: UTType, quality: CGFloat?) -> Data? {
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, type.identifier as CFString, 1, nil) else { return nil }
        let props: [CFString: Any] = quality.map { [kCGImageDestinationLossyCompressionQuality: $0] } ?? [:]
        CGImageDestinationAddImage(dest, cg, props as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return out as Data
    }
}

extension UIImage {
    /// Ausrichtung eingerechnet (Vision und CoreImage arbeiten auf den rohen Pixeln).
    func normalized() -> UIImage {
        guard imageOrientation != .up else { return self }
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in draw(in: CGRect(origin: .zero, size: size)) }
    }
}

/// Bild, Maske und Werkzeug des Sticker-Editors.
@MainActor
@Observable
final class StickerEditor {
    enum Tool { case none, select, erase, restore }

    private struct Step {
        var source: CGImage
        var mask: CutoutMask
        var subjects: [CutoutMask]?
    }

    /// Arbeitsgröße (längste Seite).
    nonisolated static let workSide: CGFloat = 1280

    private(set) var source: CGImage?
    /// Zählt bei jeder Änderung, die die ganze Fläche neu zeichnet (nicht bei jedem Pinseltupfer).
    private(set) var version = 0
    private(set) var working = false
    private(set) var canUndo = false
    /// Sichtbarer Anteil des Bilds, 0…1.
    private(set) var visible = 1.0
    var tool = Tool.none
    /// Radius des Pinsels in Punkten.
    var brush = 28.0
    var note: String?

    @ObservationIgnored private(set) var mask: CutoutMask?
    /// Erkannte Motive in Bildgröße; nil = noch nicht gesucht.
    @ObservationIgnored private var subjects: [CutoutMask]?
    @ObservationIgnored private var history = EditHistory<Step>()
    /// Wie viele Motive seit „Motiv wählen“ angetippt sind: Das erste ersetzt die Maske, jedes weitere kommt dazu.
    @ObservationIgnored private var taps = 0

    func load(_ image: UIImage) async {
        guard source == nil else { return }
        let cg = await Task.detached { image.normalized().scaledDown(maxSide: Self.workSide).cgImage }.value
        guard let cg else {
            note = String(localized: "Bild konnte nicht gelesen werden")
            return
        }
        source = cg
        mask = .full(width: cg.width, height: cg.height)
        changed()
        await cut()
    }

    private func changed() {
        version += 1
        measure()
    }

    /// Sichtbaren Anteil neu bestimmen (im Hintergrund – bei großen Bildern zu viel für den Haupt-Thread).
    private func measure() {
        guard let mask else { return }
        let v = version
        Task {
            let share = await Task.detached { mask.coverage }.value
            if v == version { visible = share }
        }
    }

    private func remember() {
        guard let source, let mask else { return }
        history.push(Step(source: source, mask: mask, subjects: subjects))
        canUndo = true
    }

    func undo() {
        guard let s = history.pop() else { return }
        source = s.source
        mask = s.mask
        subjects = s.subjects
        canUndo = !history.isEmpty
        taps = 0
        changed()
    }

    func toggle(_ t: Tool) {
        tool = tool == t ? .none : t
        taps = 0
    }

    // ---------------------------------------------------------------- Freistellen, Motiv wählen

    /// Motive suchen; nil = geht auf diesem Gerät nicht (dann steht der Hinweis da).
    private func find() async -> [CutoutMask]? {
        if let subjects { return subjects }
        guard let source else { return nil }
        working = true
        defer { working = false }
        switch await StickerImages.subjects(source) {
        case .unavailable:
            note = String(localized: "Automatisches Freistellen ist auf diesem Gerät nicht verfügbar – mit dem Radierer geht es trotzdem.")
            return nil
        case .found(let masks):
            subjects = masks
            return masks
        }
    }

    /// „Freistellen“: alle erkannten Motive. Sind es mehrere, wählt danach ein Tipp eins.
    func cut() async {
        guard let source, let masks = await find() else { return }
        working = true
        let (all, count) = await Task.detached { () -> (CutoutMask, Int) in
            var all = CutoutMask(width: source.width, height: source.height)
            for m in masks { all.formUnion(m) }
            return (all, all.coverage < 0.002 ? 0 : masks.filter { $0.coverage >= 0.0005 }.count)
        }.value
        working = false
        guard count > 0 else {
            note = String(localized: "Kein Motiv gefunden – probier „Zuschneiden“ und den Radierer.")
            return
        }
        remember()
        mask = all
        changed()
        if count > 1 {
            tool = .select
            taps = 0
            note = String(localized: "Mehrere Motive erkannt – tippe auf das, das du behalten willst.")
        }
    }

    /// „Motiv wählen“: Motiv unter ([x], [y]), in Pixeln des Bilds.
    func select(_ x: Int, _ y: Int) async {
        guard !working, let current = mask else { return }
        let masks = await find()
        let first = taps == 0
        working = true
        // Ohne Vision: die zusammenhängende Fläche der Maske darunter.
        let picked = await Task.detached { () -> CutoutMask? in
            var next = current
            guard let masks else { return next.select(x, y) && next != current ? next : nil }
            guard let i = CutoutMask.pick(masks, x, y) else { return nil }
            if first { return masks[i] }
            next.formUnion(masks[i])
            return next
        }.value
        working = false
        guard let picked else {
            if masks != nil { note = String(localized: "Dort ist kein Motiv") }
            return
        }
        remember()
        mask = picked
        taps += 1
        changed()
    }

    // ---------------------------------------------------------------- Radierer, Wiederherstellen, Zuschneiden

    /// Beginn eines Strichs: ein Schritt für „Rückgängig“.
    func beginStroke() {
        remember()
        note = nil
    }

    func stroke(from a: CGPoint, to b: CGPoint, radius: Double) {
        mask?.stroke(from: (Double(a.x), Double(a.y)), to: (Double(b.x), Double(b.y)), radius: radius, restore: tool == .restore)
    }

    func endStroke() { measure() }

    /// Derselbe Schnitt auf Bild, Maske und Motive ([turns] Vierteldrehungen gegen den Uhrzeigersinn, [crop] als Anteil).
    func crop(turns: Int, _ crop: CGRect) async {
        guard let source, let mask else { return }
        working = true
        let subjects = subjects
        let next = await Task.detached { () -> Step? in
            guard let image = CutoutMask.transformed(source, turns: turns, crop: crop) else { return nil }
            return Step(source: image, mask: mask.transformed(turns: turns, crop: crop), subjects: subjects?.map { $0.transformed(turns: turns, crop: crop) })
        }.value
        working = false
        guard let next, next.mask.width == next.source.width, next.mask.height == next.source.height else { return }
        remember()
        self.source = next.source
        self.mask = next.mask
        self.subjects = next.subjects
        changed()
    }

    /// Das Motiv, wie es gerade aussieht (für „Zuschneiden“, volle Fläche).
    func preview() async -> UIImage? {
        guard let source, let mask else { return nil }
        return await Task.detached { mask.applied(to: source).map { UIImage(cgImage: $0) } }.value
    }

    /// Das fertige Motiv ohne leeren Rand.
    func motif() async -> UIImage? {
        guard let source, let mask else { return nil }
        return await Task.detached { mask.motif(of: source).map { UIImage(cgImage: $0) } }.value
    }
}

struct StickerCreatorView: View {
    @Environment(\.dismiss) private var dismiss
    let image: UIImage
    /// Aus einem Chat: „Senden“ schickt den Sticker gleich dorthin.
    let chat: String?
    /// Antwort, die der Sticker wird.
    var replyTo: Binding<ChatMessage?> = .constant(nil)
    var done: (Bool) -> Void = { _ in }

    private struct Motif: Hashable {
        let id = UUID()
        let image: UIImage
    }

    @State private var editor = StickerEditor()
    @State private var cropping: IdentifiedImage?
    @State private var finishing: Motif?

    var body: some View {
        NavigationStack {
            VStack(spacing: 10) {
                canvas.frame(maxWidth: .infinity, maxHeight: .infinity).padding(.horizontal)
                    // Über der Fläche statt darunter: Kommt oder geht der Hinweis, darf das Bild unter dem Finger nicht springen.
                    .overlay(alignment: .bottom) { hint }
                if editor.tool == .erase || editor.tool == .restore {
                    HStack(spacing: 12) {
                        Text("Pinsel").font(.footnote)
                        Slider(value: $editor.brush, in: 6...80).accessibilityLabel("Pinsel").accessibilityIdentifier("sticker.brush")
                    }
                    .padding(.horizontal, 24)
                }
                tools
                Button { Task { finishing = await editor.motif().map { Motif(image: $0) } } } label: { Text("Weiter").frame(maxWidth: .infinity) }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .disabled(editor.working || editor.source == nil || editor.visible <= 0.001)
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                    .accessibilityIdentifier("sticker.next")
            }
            .navigationTitle("Sticker erstellen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                if editor.canUndo {
                    ToolbarItem(placement: .primaryAction) {
                        Button { editor.undo() } label: { Label("Rückgängig", systemImage: "arrow.uturn.backward") }
                            .disabled(editor.working)
                            .accessibilityIdentifier("sticker.undo")
                    }
                }
            }
            .navigationDestination(item: $finishing) { motif in
                StickerFinishView(motif: motif.image, chat: chat, replyTo: replyTo) { sent in
                    done(sent)
                    dismiss()
                }
            }
            .fullScreenCover(item: $cropping) { c in
                CropEditorView(image: c.image, title: "Sticker zuschneiden", region: { turns, crop in Task { await editor.crop(turns: turns, crop) } }) { _ in }
            }
        }
        .task { await editor.load(image) }
        .task(id: editor.note) {
            // Hinweise verschwinden von selbst.
            guard editor.note != nil, (try? await Task.sleep(for: .seconds(8))) != nil else { return }
            editor.note = nil
        }
    }

    @ViewBuilder
    private var canvas: some View {
        if let source = editor.source {
            StickerCanvas(editor: editor, source: source, version: editor.version, tool: editor.tool, brush: editor.brush)
                .background { Checkerboard() }
                .aspectRatio(CGFloat(source.width) / CGFloat(source.height), contentMode: .fit)
                .accessibilityElement()
                .accessibilityLabel("Vorschau des Stickers")
                .accessibilityValue(editor.visible.formatted(.percent.precision(.fractionLength(0))))
                .accessibilityIdentifier("sticker.canvas")
        } else if editor.note == nil {
            ProgressView()
        }
    }

    @ViewBuilder
    private var hint: some View {
        if editor.working {
            bubble { HStack(spacing: 8) { ProgressView(); Text("Motiv wird freigestellt …") } }
        } else if let note = editor.note {
            bubble { Text(note).multilineTextAlignment(.center).accessibilityIdentifier("sticker.note") }
        }
    }

    private func bubble(@ViewBuilder _ content: () -> some View) -> some View {
        content()
            .font(.footnote)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
            .padding(.horizontal, 24)
            .allowsHitTesting(false)
    }

    private var tools: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                StickerToolButton("Freistellen", "wand.and.stars", id: "sticker.cut") { Task { await editor.cut() } }
                StickerToolButton("Zuschneiden", "crop", id: "sticker.crop") { Task { cropping = await editor.preview().map { IdentifiedImage(image: $0) } } }
                StickerToolButton("Motiv wählen", "hand.tap", active: editor.tool == .select, id: "sticker.select") { editor.toggle(.select) }
                StickerToolButton("Radierer", "eraser", active: editor.tool == .erase, id: "sticker.erase") { editor.toggle(.erase) }
                StickerToolButton("Wiederherstellen", "paintbrush.pointed", active: editor.tool == .restore, id: "sticker.restore") { editor.toggle(.restore) }
            }
            .padding(.horizontal)
        }
        .disabled(editor.working || editor.source == nil)
    }
}

/// Werkzeug des Sticker-Editors: Symbol mit Beschriftung.
struct StickerToolButton: View {
    let title: LocalizedStringKey
    let icon: String
    var active = false
    let id: String
    let action: () -> Void

    init(_ title: LocalizedStringKey, _ icon: String, active: Bool = false, id: String, action: @escaping () -> Void) {
        self.title = title
        self.icon = icon
        self.active = active
        self.id = id
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.title3).frame(height: 26)
                Text(title).font(.caption2).lineLimit(1)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .frame(minWidth: 72)
            .background(active ? Color.accentColor.opacity(0.2) : Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
        .accessibilityIdentifier(id)
    }
}

/// Schritt 2: der fertige Sticker, Emoji und Ziel; senden bzw. speichern, kopieren, teilen, in die Galerie.
struct StickerFinishView: View {
    @Environment(AppModel.self) private var model
    let motif: UIImage
    let chat: String?
    let replyTo: Binding<ChatMessage?>
    /// Fertig; true = gesendet.
    let done: (Bool) -> Void

    @State private var stickers = StickerModel.shared
    @State private var result: UIImage?
    @State private var outline = false
    @State private var emoji: String?
    @State private var moreEmoji = false
    /// Paket; nil = Favoriten.
    @State private var pack: String?
    @State private var newPack = false
    @State private var newPackName = ""
    @State private var busy = false
    @State private var note: String?
    @State private var sharing: SharedFile?

    private struct SharedFile: Identifiable {
        let url: URL
        var id: URL { url }
    }

    /// Häufige Emojis zum schnellen Zuordnen (QUICK_EMOJIS der App).
    private static let quick = ["😀", "😂", "😍", "😎", "😮", "😢", "😡", "👍", "🙏", "❤️", "🔥", "🎉"]

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                ZStack {
                    Checkerboard()
                    if let result { Image(uiImage: result).resizable().scaledToFit() }
                }
                .frame(width: 240, height: 240)
                .clipShape(RoundedRectangle(cornerRadius: 16))
                .accessibilityElement()
                .accessibilityLabel("Vorschau des Stickers")
                .accessibilityIdentifier("sticker.result")
                Toggle("Weißer Rand", isOn: $outline).accessibilityIdentifier("sticker.outline")
                VStack(alignment: .leading, spacing: 6) {
                    Text("Emoji zum Sticker (für die Suche)").font(.subheadline).foregroundStyle(.secondary)
                    emojiRow
                }
                HStack {
                    Text("Speichern in")
                    Spacer()
                    Menu {
                        Button("Favoriten") { pack = nil }
                        ForEach(stickers.packs) { p in Button(p.name) { pack = p.id } }
                        Button { newPackName = ""; newPack = true } label: { Label("Neues Paket", systemImage: "plus") }
                    } label: {
                        Text(pack.flatMap { id in stickers.packs.first { $0.id == id }?.name } ?? String(localized: "Favoriten"))
                    }
                    .accessibilityIdentifier("sticker.target")
                }
                Group {
                    if chat != nil {
                        Button { Task { await save(send: true) } } label: { Text("Senden").frame(maxWidth: .infinity) }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("sticker.send")
                    }
                    Button { Task { await save(send: false) } } label: { Text("Speichern").frame(maxWidth: .infinity) }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("sticker.save")
                    HStack(spacing: 8) {
                        StickerToolButton("Kopieren", "doc.on.doc", id: "sticker.copy") { copy() }
                        StickerToolButton("Teilen", "square.and.arrow.up", id: "sticker.share") { share() }
                        StickerToolButton("In Galerie", "square.and.arrow.down", id: "sticker.gallery") { Task { await toGallery() } }
                    }
                }
                .controlSize(.large)
                .disabled(busy || result == nil)
                if let note { Text(note).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("sticker.done") }
            }
            .padding()
        }
        .navigationTitle("Sticker fertigstellen")
        .navigationBarTitleDisplayMode(.inline)
        .task { await stickers.reload() }
        .task(id: outline) {
            let motif = motif, outline = outline
            result = await Task.detached(priority: .userInitiated) { StickerImages.compose(motif, outline: outline) }.value
        }
        .sheet(isPresented: $moreEmoji) { EmojiPickerSheet(title: "Beliebiges Emoji") { emoji = $0 } }
        .sheet(item: $sharing) { ShareSheet(items: [$0.url]) }
        .alert("Neues Paket", isPresented: $newPack) {
            TextField("Name", text: $newPackName)
            Button("Abbrechen", role: .cancel) {}
            Button("Anlegen") {
                let name = newPackName.trimmingCharacters(in: .whitespaces)
                Task {
                    pack = await model.messenger?.createStickerPack(name.isEmpty ? String(localized: "Meine Sticker") : name)
                    await stickers.reload()
                }
            }
        }
    }

    private var emojiRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach((emoji.map { Self.quick.contains($0) ? [] : [$0] } ?? []) + Self.quick, id: \.self) { e in
                    Button { emoji = emoji == e ? nil : e } label: {
                        Text(e).font(.title3).padding(8)
                            .background(emoji == e ? Color.accentColor.opacity(0.25) : Color(.secondarySystemBackground), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(emoji == e ? .isSelected : [])
                }
                Button("Mehr …") { moreEmoji = true }
                    .font(.subheadline)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(Color(.secondarySystemBackground), in: Capsule())
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("sticker.emoji.more")
            }
        }
    }

    private func save(send: Bool) async {
        guard let m = model.messenger, let result else { return }
        busy = true
        defer { busy = false }
        guard let data = await Task.detached(operation: { StickerImages.encode(result) }).value,
              let sticker = await m.addMySticker(data, emoji: emoji, favorite: pack == nil, pack: pack) else {
            note = String(localized: "Nicht gespeichert")
            return
        }
        await stickers.reload()
        if send, let chat {
            let reply = replyTo.wrappedValue?.id
            replyTo.wrappedValue = nil
            await stickers.send(sticker.id, to: chat, replyTo: reply)
            done(true)
        } else {
            note = String(localized: "Sticker gespeichert")
            if chat == nil { done(false) }
        }
    }

    private func copy() {
        guard let png = result?.pngData() else { return }
        UIPasteboard.general.setData(png, forPasteboardType: UTType.png.identifier)
        note = String(localized: "In die Zwischenablage kopiert")
    }

    private func share() {
        guard let png = result?.pngData() else { return }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("MeshUp_Sticker_\(Self.stamp()).png")
        do {
            try png.write(to: url, options: .atomic)
            sharing = SharedFile(url: url)
        } catch { note = String(localized: "Nicht gespeichert") }
    }

    private func toGallery() async {
        guard let png = result?.pngData() else { return }
        note = await StickerImages.toGallery(png, name: "MeshUp_Sticker_\(Self.stamp()).png") ? String(localized: "In der Galerie gespeichert") : String(localized: "Nicht gespeichert")
    }

    private static func stamp() -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd_HHmmss"
        return f.string(from: Date())
    }
}

/// Schachbrett hinter durchsichtigen Stickern.
struct Checkerboard: View {
    var body: some View {
        Canvas { ctx, size in
            let s: CGFloat = 12
            for y in stride(from: 0, to: size.height, by: s) {
                for x in stride(from: 0, to: size.width, by: s) where (Int(x / s) + Int(y / s)) % 2 == 0 {
                    ctx.fill(Path(CGRect(x: x, y: y, width: s, height: s)), with: .color(Color(.systemGray5)))
                }
            }
        }
        .background(Color(.systemBackground))
    }
}
