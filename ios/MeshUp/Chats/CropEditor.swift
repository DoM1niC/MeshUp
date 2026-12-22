import SwiftUI
import UIKit

/// „Zuschneiden und drehen“ (CropEditor der App): Rahmen an Ecken ziehen oder verschieben, um 90° drehen, frei oder mit festem
/// Seitenverhältnis (Original, Quadrat, 4:3, 3:4, 16:9, 9:16); „Zurücksetzen“ holt das Original zurück. Gerechnet wird in
/// voller Größe (bis 4096 px). Auch für Hintergründe (festes Seitenverhältnis des Bildschirms) und Profilbilder.
struct CropEditorView: View {
    @Environment(\.dismiss) private var dismiss
    let image: UIImage
    /// Festes Seitenverhältnis (Breite/Höhe); nil = wählbar.
    var fixedAspect: CGFloat?
    var title: LocalizedStringKey = "Zuschneiden und drehen"
    /// Statt des fertigen Bilds nur der Schnitt: Vierteldrehungen gegen den Uhrzeigersinn und der Ausschnitt als Anteil des gedrehten
    /// Bilds (Sticker-Editor – er schneidet Bild und Maske gleich).
    var region: ((_ turns: Int, _ crop: CGRect) -> Void)?
    let done: (UIImage) -> Void

    enum Aspect: Hashable, CaseIterable {
        case free, original, square, r4x3, r3x4, r16x9, r9x16

        var title: LocalizedStringKey {
            switch self {
            case .free: return "Frei"
            case .original: return "Original"
            case .square: return "Quadrat"
            case .r4x3: return "4:3"
            case .r3x4: return "3:4"
            case .r16x9: return "16:9"
            case .r9x16: return "9:16"
            }
        }

        func ratio(original: CGFloat) -> CGFloat? {
            switch self {
            case .free: return nil
            case .original: return original
            case .square: return 1
            case .r4x3: return 4.0 / 3
            case .r3x4: return 3.0 / 4
            case .r16x9: return 16.0 / 9
            case .r9x16: return 9.0 / 16
            }
        }
    }

    @State private var turns = 0
    @State private var crop = CGRect(x: 0, y: 0, width: 1, height: 1)
    @State private var aspect: Aspect = .free
    @State private var preview: UIImage?
    @State private var dragStart: CGRect?

    private var rotatedSize: CGSize {
        let s = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        return turns % 2 == 0 ? s : CGSize(width: s.height, height: s.width)
    }

    private var ratio: CGFloat? {
        if let fixedAspect { return fixedAspect }
        return aspect.ratio(original: rotatedSize.width / max(1, rotatedSize.height))
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 12) {
                GeometryReader { geo in
                    let area = geo.size
                    let size = rotatedSize
                    let scale = min(area.width / size.width, area.height / size.height)
                    let shown = CGSize(width: size.width * scale, height: size.height * scale)
                    let origin = CGPoint(x: (area.width - shown.width) / 2, y: (area.height - shown.height) / 2)
                    let rect = CGRect(x: origin.x + crop.minX * shown.width, y: origin.y + crop.minY * shown.height,
                                      width: crop.width * shown.width, height: crop.height * shown.height)
                    ZStack(alignment: .topLeading) {
                        if let preview {
                            Image(uiImage: preview).resizable().frame(width: shown.width, height: shown.height).offset(x: origin.x, y: origin.y)
                        }
                        // Außerhalb des Rahmens abgedunkelt.
                        Path { p in
                            p.addRect(CGRect(origin: origin, size: shown))
                            p.addRect(rect)
                        }
                        .fill(Color.black.opacity(0.55), style: FillStyle(eoFill: true))
                        .allowsHitTesting(false)
                        Rectangle()
                            .strokeBorder(.white, lineWidth: 2)
                            .frame(width: rect.width, height: rect.height)
                            .offset(x: rect.minX, y: rect.minY)
                            .contentShape(Rectangle())
                            .gesture(drag(.move, shown: shown))
                        ForEach(Corner.allCases, id: \.self) { corner in
                            Circle()
                                .fill(.white)
                                .frame(width: 22, height: 22)
                                .shadow(radius: 2)
                                .position(corner.point(in: rect))
                                .gesture(drag(.corner(corner), shown: shown))
                                .accessibilityHidden(true)
                        }
                    }
                }
                .padding(20)
                .background(Color.black)
                if fixedAspect == nil {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack {
                            ForEach(Aspect.allCases, id: \.self) { a in
                                Button { setAspect(a) } label: {
                                    Text(a.title).font(.footnote.weight(.medium)).padding(.horizontal, 12).padding(.vertical, 6)
                                        .background(Capsule().fill(aspect == a ? Color.white : Color.white.opacity(0.15)))
                                        .foregroundStyle(aspect == a ? .black : .white)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal)
                    }
                }
                HStack(spacing: 30) {
                    Button {
                        turns = (turns + 3) % 4
                        resetCrop()
                    } label: { Label("Drehen", systemImage: "rotate.left") }
                    Button("Zurücksetzen") {
                        turns = 0
                        aspect = .free
                        resetCrop()
                    }
                }
                .foregroundStyle(.white)
                .padding(.bottom, 8)
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        if let region { region(turns, crop) } else { done(Self.render(image, turns: turns, crop: crop)) }
                        dismiss()
                    }
                }
            }
            .task(id: turns) { preview = Self.rotated(image.scaledDown(maxSide: 1600), turns: turns) }
            .onAppear { resetCrop() }
        }
    }

    enum Corner: CaseIterable {
        case topLeft, topRight, bottomLeft, bottomRight

        func point(in r: CGRect) -> CGPoint {
            switch self {
            case .topLeft: return CGPoint(x: r.minX, y: r.minY)
            case .topRight: return CGPoint(x: r.maxX, y: r.minY)
            case .bottomLeft: return CGPoint(x: r.minX, y: r.maxY)
            case .bottomRight: return CGPoint(x: r.maxX, y: r.maxY)
            }
        }
    }

    enum Handle { case move, corner(Corner) }

    private func drag(_ handle: Handle, shown: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { g in
                let start = dragStart ?? crop
                if dragStart == nil { dragStart = crop }
                let dx = g.translation.width / max(1, shown.width)
                let dy = g.translation.height / max(1, shown.height)
                crop = adjusted(start, handle: handle, dx: dx, dy: dy, shown: shown)
            }
            .onEnded { _ in dragStart = nil }
    }

    private func adjusted(_ r: CGRect, handle: Handle, dx: CGFloat, dy: CGFloat, shown: CGSize) -> CGRect {
        let minSide: CGFloat = 0.08
        switch handle {
        case .move:
            let x = min(max(0, r.minX + dx), 1 - r.width)
            let y = min(max(0, r.minY + dy), 1 - r.height)
            return CGRect(x: x, y: y, width: r.width, height: r.height)
        case .corner(let c):
            var minX = r.minX, minY = r.minY, maxX = r.maxX, maxY = r.maxY
            switch c {
            case .topLeft: minX += dx; minY += dy
            case .topRight: maxX += dx; minY += dy
            case .bottomLeft: minX += dx; maxY += dy
            case .bottomRight: maxX += dx; maxY += dy
            }
            minX = min(max(0, minX), maxX - minSide)
            maxX = max(min(1, maxX), minX + minSide)
            minY = min(max(0, minY), maxY - minSide)
            maxY = max(min(1, maxY), minY + minSide)
            var out = CGRect(x: minX, y: minY, width: maxX - minX, height: maxY - minY)
            if let ratio {
                // Höhe aus der Breite (in Bildpunkten), an der gezogenen Ecke verankert.
                let unitRatio = ratio * shown.height / max(1, shown.width)
                var h = out.width / unitRatio
                var w = out.width
                if h > 1 { h = 1; w = h * unitRatio }
                let top = (c == .bottomLeft || c == .bottomRight) ? out.minY : out.maxY - h
                let left = (c == .topRight || c == .bottomRight) ? out.minX : out.maxX - w
                out = CGRect(x: min(max(0, left), 1 - w), y: min(max(0, top), 1 - h), width: w, height: h)
            }
            return out
        }
    }

    private func setAspect(_ a: Aspect) {
        aspect = a
        resetCrop()
    }

    private func resetCrop() {
        guard let ratio else {
            crop = CGRect(x: 0, y: 0, width: 1, height: 1)
            return
        }
        let size = rotatedSize
        let imageRatio = size.width / max(1, size.height)
        if ratio > imageRatio {
            let h = imageRatio / ratio
            crop = CGRect(x: 0, y: (1 - h) / 2, width: 1, height: h)
        } else {
            let w = ratio / imageRatio
            crop = CGRect(x: (1 - w) / 2, y: 0, width: w, height: 1)
        }
    }

    /// Um [turns] Vierteldrehungen gegen den Uhrzeigersinn gedreht (richtig ausgerichtet, Maßstab 1).
    static func rotated(_ image: UIImage, turns: Int) -> UIImage {
        let w = image.size.width * image.scale
        let h = image.size.height * image.scale
        let t = ((turns % 4) + 4) % 4
        let size = t % 2 == 0 ? CGSize(width: w, height: h) : CGSize(width: h, height: w)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            c.translateBy(x: size.width / 2, y: size.height / 2)
            c.rotate(by: -CGFloat(t) * .pi / 2)
            image.draw(in: CGRect(x: -w / 2, y: -h / 2, width: w, height: h))
        }
    }

    /// Volle Größe (längste Seite bis 4096 px): drehen, dann den Ausschnitt.
    static func render(_ image: UIImage, turns: Int, crop: CGRect) -> UIImage {
        let source = image.scaledDown(maxSide: 4096)
        let rotated = rotated(source, turns: turns)
        guard let cg = rotated.cgImage else { return rotated }
        let W = CGFloat(cg.width), H = CGFloat(cg.height)
        let r = CGRect(x: crop.minX * W, y: crop.minY * H, width: crop.width * W, height: crop.height * H).integral
            .intersection(CGRect(x: 0, y: 0, width: W, height: H))
        guard let cut = cg.cropping(to: r) else { return rotated }
        return UIImage(cgImage: cut, scale: 1, orientation: .up)
    }
}
