import SwiftUI
import UIKit

/// Foto bemalen und beschriften (Editor der App für Fotos und Status): Zeichnen mit Farben und drei Pinselstärken, Text
/// (verschieben, mit zwei Fingern zoomen und drehen, auf den Papierkorb ziehen, Farbe, mit Hintergrund), Rückgängig,
/// Zuschneiden und Drehen. Gerechnet wird in voller Größe.
struct PhotoMarkupView: View {
    @Environment(\.dismiss) private var dismiss
    @State var image: UIImage
    let done: (UIImage) -> Void

    struct Stroke: Identifiable {
        let id = UUID()
        var points: [CGPoint]
        var color: Color
        var width: CGFloat
    }

    struct Caption: Identifiable {
        let id = UUID()
        var text: String
        var color: Color
        var background: Bool
        /// Mitte, 0…1 im Bild.
        var center: CGPoint
        var size: CGFloat
        /// Drehung im Bogenmaß.
        var angle: Double = 0
    }

    enum Mode { case draw, text }
    private enum Step { case stroke(UUID), caption(UUID) }

    static let colors: [Color] = [.white, .black, .red, .orange, .yellow, .green, .blue, .purple, .pink]
    static let widths: [CGFloat] = [0.006, 0.012, 0.024]

    @State private var strokes: [Stroke] = []
    @State private var captions: [Caption] = []
    @State private var history: [Step] = []
    @State private var mode: Mode = .draw
    @State private var color: Color = .red
    @State private var width = 1
    @State private var editingText: Caption?
    @State private var draft = ""
    @State private var cropping = false
    @State private var dragging: [UUID: CGPoint] = [:]
    /// Größe bzw. Drehung beim Beginn der Zwei-Finger-Geste.
    @State private var pinching: [UUID: CGFloat] = [:]
    @State private var turning: [UUID: Double] = [:]

    var body: some View {
        NavigationStack {
            VStack(spacing: 10) {
                GeometryReader { geo in
                    let fit = Self.fit(image.size, in: geo.size)
                    ZStack(alignment: .topLeading) {
                        Image(uiImage: image).resizable().frame(width: fit.width, height: fit.height)
                        Canvas { ctx, _ in
                            for s in strokes { ctx.stroke(Self.path(s.points, in: fit), with: .color(s.color), style: StrokeStyle(lineWidth: s.width * fit.width, lineCap: .round, lineJoin: .round)) }
                        }
                        .frame(width: fit.width, height: fit.height)
                        .gesture(mode == .draw ? drawGesture(fit) : nil)
                        ForEach(captions) { c in
                            captionView(c, scale: fit.width)
                                .position(x: c.center.x * fit.width, y: c.center.y * fit.height)
                                .gesture(DragGesture().onChanged { g in
                                    moveCaption(c.id, by: g.translation, in: fit)
                                }.onEnded { _ in
                                    dragging[c.id] = nil
                                    if let i = captions.firstIndex(where: { $0.id == c.id }), Self.overTrash(captions[i].center) { removeCaption(c.id) }
                                })
                                .simultaneousGesture(MagnifyGesture().onChanged { v in
                                    guard let i = captions.firstIndex(where: { $0.id == c.id }) else { return }
                                    let base = pinching[c.id] ?? captions[i].size
                                    if pinching[c.id] == nil { pinching[c.id] = base }
                                    captions[i].size = min(max(0.025, base * v.magnification), 0.4)
                                }.onEnded { _ in pinching[c.id] = nil })
                                .simultaneousGesture(RotateGesture().onChanged { v in
                                    guard let i = captions.firstIndex(where: { $0.id == c.id }) else { return }
                                    let base = turning[c.id] ?? captions[i].angle
                                    if turning[c.id] == nil { turning[c.id] = base }
                                    captions[i].angle = base + v.rotation.radians
                                }.onEnded { _ in turning[c.id] = nil })
                                .onTapGesture { editingText = c; draft = c.text }
                        }
                        // Papierkorb, solange ein Text gezogen wird.
                        if let id = dragging.keys.first, let c = captions.first(where: { $0.id == id }) {
                            let over = Self.overTrash(c.center)
                            Image(systemName: "trash")
                                .font(.title2)
                                .foregroundStyle(.white)
                                .padding(12)
                                .background(Circle().fill(over ? Color.red : Color.black.opacity(0.55)))
                                .scaleEffect(over ? 1.2 : 1)
                                .position(x: fit.width / 2, y: fit.height - 36)
                                .allowsHitTesting(false)
                                .accessibilityHidden(true)
                        }
                    }
                    .frame(width: fit.width, height: fit.height)
                    .clipped()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                .padding(.horizontal, 8)
                HStack(spacing: 10) {
                    ForEach(Self.colors.indices, id: \.self) { i in
                        Button { color = Self.colors[i] } label: {
                            Circle().fill(Self.colors[i]).frame(width: 26, height: 26)
                                .overlay(Circle().strokeBorder(.white, lineWidth: color == Self.colors[i] ? 3 : 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Farbe \(i + 1)")
                    }
                }
                HStack(spacing: 22) {
                    Picker("Werkzeug", selection: $mode) {
                        Image(systemName: "scribble").tag(Mode.draw).accessibilityLabel("Zeichnen")
                        Image(systemName: "textformat").tag(Mode.text).accessibilityLabel("Text")
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 120)
                    if mode == .draw {
                        ForEach(0..<3) { i in
                            Button { width = i } label: {
                                Circle().fill(width == i ? Color.white : Color.gray).frame(width: CGFloat(8 + i * 6), height: CGFloat(8 + i * 6))
                            }
                            .accessibilityLabel(i == 0 ? "Dünn" : i == 1 ? "Mittel" : "Dick")
                        }
                    } else {
                        Button {
                            draft = ""
                            editingText = Caption(text: "", color: color, background: false, center: CGPoint(x: 0.5, y: 0.5), size: 0.07)
                        } label: { Label("Text hinzufügen", systemImage: "plus") }
                    }
                    Button { undo() } label: { Image(systemName: "arrow.uturn.backward") }
                        .disabled(history.isEmpty)
                        .accessibilityLabel("Rückgängig")
                    Button { cropping = true } label: { Image(systemName: "crop.rotate") }
                        .accessibilityLabel("Zuschneiden und drehen")
                }
                .foregroundStyle(.white)
                .padding(.bottom, 8)
            }
            .background(Color.black.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        done(render())
                        dismiss()
                    }
                }
            }
            .fullScreenCover(isPresented: $cropping) {
                // Erst die Zeichnung einrechnen, dann zuschneiden.
                CropEditorView(image: render()) { cut in
                    image = cut
                    strokes = []
                    captions = []
                    history = []
                }
            }
            .alert("Text", isPresented: Binding(get: { editingText != nil }, set: { if !$0 { editingText = nil } })) {
                TextField("Text", text: $draft)
                Button("Abbrechen", role: .cancel) { editingText = nil }
                if let e = editingText, captions.contains(where: { $0.id == e.id }) {
                    Button("Entfernen", role: .destructive) {
                        captions.removeAll { $0.id == e.id }
                        editingText = nil
                    }
                }
                Button("Mit Hintergrund") { commitText(background: true) }
                Button("Fertig") { commitText(background: editingText?.background ?? false) }
            }
        }
    }

    private func captionView(_ c: Caption, scale: CGFloat) -> some View {
        Text(c.text)
            .font(.system(size: max(12, c.size * scale), weight: .bold))
            .foregroundStyle(c.background ? (c.color == .white ? Color.black : Color.white) : c.color)
            .shadow(color: c.background ? .clear : .black.opacity(0.5), radius: 2)
            .padding(.horizontal, c.background ? 10 : 0)
            .padding(.vertical, c.background ? 4 : 0)
            .background { if c.background { RoundedRectangle(cornerRadius: 8).fill(c.color) } }
            .multilineTextAlignment(.center)
            .rotationEffect(.radians(c.angle))
    }

    /// Mitte eines Textes über dem Papierkorb (unten in der Mitte).
    static func overTrash(_ center: CGPoint) -> Bool { center.y > 0.88 && abs(center.x - 0.5) < 0.15 }

    private func removeCaption(_ id: UUID) {
        captions.removeAll { $0.id == id }
        history.removeAll { if case .caption(let c) = $0 { return c == id }; return false }
    }

    private func commitText(background: Bool) {
        guard var c = editingText else { return }
        editingText = nil
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        if let i = captions.firstIndex(where: { $0.id == c.id }) {
            if text.isEmpty { captions.remove(at: i) } else { captions[i].text = text; captions[i].background = background }
            return
        }
        guard !text.isEmpty else { return }
        c.text = text
        c.background = background
        captions.append(c)
        history.append(.caption(c.id))
    }

    private func moveCaption(_ id: UUID, by t: CGSize, in fit: CGSize) {
        guard let i = captions.firstIndex(where: { $0.id == id }) else { return }
        let start = dragging[id] ?? captions[i].center
        if dragging[id] == nil { dragging[id] = start }
        captions[i].center = CGPoint(x: min(max(0, start.x + t.width / fit.width), 1), y: min(max(0, start.y + t.height / fit.height), 1))
    }

    private func drawGesture(_ fit: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { g in
                let p = CGPoint(x: g.location.x / fit.width, y: g.location.y / fit.height)
                if g.translation == .zero || strokes.isEmpty || !drawingActive {
                    let s = Stroke(points: [p], color: color, width: Self.widths[width])
                    strokes.append(s)
                    history.append(.stroke(s.id))
                    drawingActive = true
                } else {
                    strokes[strokes.count - 1].points.append(p)
                }
            }
            .onEnded { _ in drawingActive = false }
    }

    @State private var drawingActive = false

    private func undo() {
        guard let last = history.popLast() else { return }
        switch last {
        case .stroke(let id): strokes.removeAll { $0.id == id }
        case .caption(let id): captions.removeAll { $0.id == id }
        }
    }

    static func fit(_ size: CGSize, in area: CGSize) -> CGSize {
        let s = min(area.width / max(1, size.width), area.height / max(1, size.height))
        return CGSize(width: size.width * s, height: size.height * s)
    }

    static func path(_ points: [CGPoint], in size: CGSize) -> Path {
        var p = Path()
        guard let first = points.first else { return p }
        p.move(to: CGPoint(x: first.x * size.width, y: first.y * size.height))
        if points.count == 1 { p.addLine(to: CGPoint(x: first.x * size.width + 0.1, y: first.y * size.height)) }
        for pt in points.dropFirst() { p.addLine(to: CGPoint(x: pt.x * size.width, y: pt.y * size.height)) }
        return p
    }

    /// Foto mit Zeichnung und Texten in voller Größe.
    @MainActor
    private func render() -> UIImage {
        let size = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        let content = ZStack(alignment: .topLeading) {
            Image(uiImage: image).resizable().frame(width: size.width, height: size.height)
            Canvas { ctx, _ in
                for s in strokes { ctx.stroke(Self.path(s.points, in: size), with: .color(s.color), style: StrokeStyle(lineWidth: s.width * size.width, lineCap: .round, lineJoin: .round)) }
            }
            .frame(width: size.width, height: size.height)
            ForEach(captions) { c in
                captionView(c, scale: size.width).position(x: c.center.x * size.width, y: c.center.y * size.height)
            }
        }
        .frame(width: size.width, height: size.height)
        let renderer = ImageRenderer(content: content)
        renderer.scale = 1
        return renderer.uiImage ?? image
    }
}
