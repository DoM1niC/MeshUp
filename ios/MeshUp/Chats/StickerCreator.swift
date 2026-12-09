import CoreImage
import CoreImage.CIFilterBuiltins
import ImageIO
import MeshUpCore
import SwiftUI
import UniformTypeIdentifiers
import Vision

// Sticker erstellen – Motiv ausschneiden (wie „Sticker erstellen“ der App): Das Motiv wird auf dem Gerät freigestellt (Vision,
// VNGenerateForegroundInstanceMaskRequest statt U²-Netp/MagicTouch), „Zuschneiden“ quadratisch bzw. frei, weißer Rand
// (Sticker-Look) ein/aus, Emoji zuordnen, Ziel Favoriten oder ein Paket (auch neu); dann Senden (aus einem Chat) bzw.
// Speichern, dazu Kopieren (PNG mit Transparenz). Ausgabe 512 × 512 mit Transparenz, das Motiv mit kleinem Rand eingepasst –
// WebP, wenn das System es schreiben kann, sonst PNG.

enum StickerImages {
    static let side: CGFloat = 512
    static let maxBytes = 100 * 1024

    /// Motiv freistellen (alle erkannten Vordergrund-Objekte); nil = kein Motiv gefunden.
    static func cutout(_ image: UIImage) async -> UIImage? {
        await Task.detached(priority: .userInitiated) { () -> UIImage? in
            guard let cg = image.normalized().cgImage else { return nil }
            let request = VNGenerateForegroundInstanceMaskRequest()
            let handler = VNImageRequestHandler(cgImage: cg, options: [:])
            guard (try? handler.perform([request])) != nil, let result = request.results?.first, !result.allInstances.isEmpty,
                  let buffer = try? result.generateMaskedImage(ofInstances: result.allInstances, from: handler, croppedToInstancesExtent: true)
            else { return nil }
            let ci = CIImage(cvPixelBuffer: buffer)
            guard let out = CIContext().createCGImage(ci, from: ci.extent) else { return nil }
            return UIImage(cgImage: out)
        }.value
    }

    /// Auf 512 × 512 einpassen (kleiner Rand), optional mit weißem Rand ums Motiv.
    static func compose(_ motif: UIImage, outline: Bool) -> UIImage {
        let canvas = CGSize(width: side, height: side)
        let margin: CGFloat = outline ? 28 : 16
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

struct StickerCreatorView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let image: UIImage
    /// Aus einem Chat: „Senden“ schickt den Sticker gleich dorthin.
    let chat: String?
    var done: (Bool) -> Void = { _ in }

    @State private var source: UIImage?
    @State private var motif: UIImage?
    @State private var cutout = true
    @State private var noMotif = false
    @State private var outline = true
    @State private var emoji = ""
    @State private var target = "fav"
    @State private var newPackName = ""
    @State private var cropping = false
    @State private var working = true
    @State private var stickers = StickerModel.shared
    @State private var note: String?

    private var result: UIImage? {
        guard let base = cutout ? (motif ?? source) : source else { return nil }
        return StickerImages.compose(base, outline: outline && cutout && motif != nil)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ZStack {
                        Checkerboard().clipShape(RoundedRectangle(cornerRadius: 12))
                        if working { ProgressView("Motiv wird freigestellt …") } else if let result { Image(uiImage: result).resizable().scaledToFit() }
                    }
                    .frame(height: 260)
                    .listRowInsets(EdgeInsets())
                    .accessibilityElement()
                    .accessibilityLabel("Vorschau des Stickers")
                }
                Section {
                    Toggle("Freistellen", isOn: $cutout).disabled(motif == nil)
                    if noMotif { Text("Kein Motiv erkannt – das ganze Bild wird zum Sticker.").font(.footnote).foregroundStyle(.secondary) }
                    Toggle("Weißer Rand", isOn: $outline).disabled(!cutout || motif == nil)
                    Button { cropping = true } label: { Label("Zuschneiden", systemImage: "crop") }
                }
                Section("Emoji (für die Suche)") {
                    TextField("z. B. 😀", text: $emoji)
                        .accessibilityIdentifier("sticker.emoji")
                        .onChange(of: emoji) { _, e in if e.count > 3 { emoji = String(e.prefix(3)) } }
                }
                Section("Ablegen in") {
                    Picker("Ziel", selection: $target) {
                        Text("Favoriten").tag("fav")
                        ForEach(stickers.packs) { p in Text(p.name).tag(p.id) }
                        Text("Neues Paket …").tag("new")
                    }
                    if target == "new" { TextField("Name des Pakets", text: $newPackName) }
                }
                Section {
                    if chat != nil {
                        Button { Task { await save(send: true) } } label: { Label("Senden", systemImage: "paperplane.fill") }
                            .accessibilityIdentifier("sticker.send")
                    }
                    Button { Task { await save(send: false) } } label: { Label("Speichern", systemImage: "square.and.arrow.down") }
                        .accessibilityIdentifier("sticker.save")
                    Button {
                        if let result, let png = result.pngData() { UIPasteboard.general.setData(png, forPasteboardType: UTType.png.identifier) }
                        note = String(localized: "Kopiert")
                    } label: { Label("Kopieren", systemImage: "doc.on.doc") }
                    if let note { Text(note).font(.footnote).foregroundStyle(.secondary) }
                }
                .disabled(working || result == nil)
            }
            .navigationTitle("Sticker erstellen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } } }
            .fullScreenCover(isPresented: $cropping) {
                CropEditorView(image: source ?? image, fixedAspect: nil, title: "Zuschneiden") { cropped in
                    cropping = false
                    Task { await prepare(cropped) }
                }
            }
        }
        .task {
            await stickers.reload()
            await prepare(image)
        }
    }

    private func prepare(_ image: UIImage) async {
        working = true
        source = image.normalized()
        motif = await StickerImages.cutout(image)
        noMotif = motif == nil
        cutout = motif != nil
        working = false
    }

    private func save(send: Bool) async {
        guard let m = model.messenger, let result, let data = StickerImages.encode(result) else {
            note = String(localized: "Sticker lässt sich nicht erstellen")
            return
        }
        var pack: String?
        switch target {
        case "fav": pack = nil
        case "new": pack = await m.createStickerPack(newPackName.isEmpty ? String(localized: "Meine Sticker") : newPackName)
        default: pack = target
        }
        let e = emoji.trimmingCharacters(in: .whitespaces)
        guard let sticker = await m.addMySticker(data, emoji: e.isEmpty ? nil : e, favorite: target == "fav", pack: pack) else {
            note = String(localized: "Sticker lässt sich nicht erstellen")
            return
        }
        await stickers.reload()
        if send, let chat { await stickers.send(sticker.id, to: chat) }
        done(send)
        dismiss()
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
