import MeshUpCore
import SwiftUI
import UIKit

/// Text einer Ebene schreiben (TextInputLayer der App): abgedunkelt, Schrift wie auf dem Bild bei Maßstab 1 – gleiche Zeilenbreite,
/// gleiche Umbrüche (das Bild der Ebene liegt unter dem Eingabefeld, dessen Schrift durchsichtig ist). Links der Regler für die
/// Schriftgröße, oben das „A“ (keine Hervorhebung, Umrandung, Hintergrund) samt Stärke der Umrandung, unten wofür die Farben gelten,
/// die Deckkraft der Hervorhebung und die Farben.
struct StoryTextInput: View {
    /// Breite des Bildes auf dem Bildschirm (Punkte) – Schrift und Zeilenbreite hängen daran.
    let mediaWidth: CGFloat
    let done: (String, UInt32, CGFloat, TextHighlight) -> Void
    @State private var text: String
    @State private var color: UInt32
    @State private var size: CGFloat
    @State private var highlight: TextHighlight
    /// Wofür die Farben gelten: Text (false) oder Hervorhebung (true).
    @State private var paintHighlight = false
    @Environment(\.displayScale) private var displayScale

    init(initial: StoryOverlay?, mediaWidth: CGFloat, done: @escaping (String, UInt32, CGFloat, TextHighlight) -> Void) {
        self.mediaWidth = mediaWidth
        self.done = done
        _text = State(initialValue: initial?.text ?? "")
        _color = State(initialValue: initial?.color ?? StoryOverlayStyle.colors[0])
        _size = State(initialValue: initial?.size ?? 1)
        _highlight = State(initialValue: initial?.highlight ?? TextHighlight())
    }

    private var fontPx: CGFloat { StoryOverlayStyle.fontPx(emoji: false, width: mediaWidth, size: size) }

    var body: some View {
        ZStack {
            Color.black.opacity(0.6).ignoresSafeArea()
            VStack(spacing: 0) {
                HStack(spacing: 6) {
                    Spacer()
                    HighlightButton(kind: highlight.kind) {
                        highlight = StoryHighlight.next(highlight)
                        if highlight.kind == .none { paintHighlight = false }
                    }
                    if highlight.kind == .outline {
                        WeightButton(weight: highlight.weight) { highlight.weight = StoryHighlight.nextWeight(highlight.weight) }
                    }
                    Button { finish() } label: { Text("Fertig").font(.system(size: 17, weight: .semibold)).foregroundStyle(.white).padding(.horizontal, 8) }
                        .accessibilityIdentifier("story.text.done")
                }
                .padding(8)
                Spacer(minLength: 8)
                field
                Spacer(minLength: 8)
                VStack(spacing: 10) {
                    if highlight.kind != .none {
                        HighlightPanel(highlight: $highlight, textColor: color, paintHighlight: $paintHighlight)
                    }
                    StoryColorRow(selected: paintHighlight ? StoryHighlight.color(highlight, textColor: color) : color) { c in
                        if paintHighlight { highlight.color = c } else { color = c }
                    }
                }
                .padding(.bottom, 12)
            }
            .overlay(alignment: .leading) {
                StoryTextSizeSlider(size: $size).padding(.leading, 6)
            }
        }
    }

    /// Bild der Ebene, darüber das Eingabefeld mit durchsichtiger Schrift (Schreibmarke und Auswahl bleiben sichtbar).
    private var field: some View {
        let preview = StoryOverlay(id: 0, text: text, color: color, emoji: false, size: size, highlight: highlight)
        let art = StoryLayerArt.text(preview, width: mediaWidth, pixelScale: displayScale)
        let wrap = StoryOverlayStyle.wrapPx(width: mediaWidth)
        return StoryLayerInputView(text: $text, fontPx: fontPx, caret: highlight.kind == .box ? StoryLayerArt.color(color) : .white)
            .frame(width: wrap)
            .background {
                if let art {
                    Image(decorative: art.image, scale: displayScale)
                        .resizable()
                        .frame(width: art.full.width, height: art.full.height)
                        .allowsHitTesting(false)
                }
            }
    }

    private func finish() {
        done(text, color, size, highlight)
    }
}

/// Eingabefeld der Textebene: fette Systemschrift in [fontPx], mittig, ohne Ränder, Schrift durchsichtig, höchstens 300 Zeichen.
private struct StoryLayerInputView: UIViewRepresentable {
    @Binding var text: String
    let fontPx: CGFloat
    let caret: UIColor

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.isScrollEnabled = false
        view.keyboardAppearance = .dark
        view.autocapitalizationType = .sentences
        view.delegate = context.coordinator
        view.accessibilityIdentifier = "story.text.input"
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        context.coordinator.style(view)
        view.text = text
        DispatchQueue.main.async { view.becomeFirstResponder() }
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.parent = self
        context.coordinator.style(view)
        if view.text != text { view.text = text }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite, width > 0 else { return nil }
        let fit = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        return CGSize(width: width, height: max(fit.height, UIFont.systemFont(ofSize: fontPx, weight: .bold).lineHeight))
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: StoryLayerInputView
        init(_ parent: StoryLayerInputView) { self.parent = parent }

        func style(_ view: UITextView) {
            let p = NSMutableParagraphStyle()
            p.alignment = .center
            // Umbrüche wie beim Setzen der Ebene (CTTypesetter): ohne „letzte Zeile nicht allein“.
            p.lineBreakStrategy = []
            let attributes: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: parent.fontPx, weight: .bold),
                                                             .foregroundColor: UIColor.clear, .paragraphStyle: p]
            view.tintColor = parent.caret
            if view.typingAttributes[.font] as? UIFont != attributes[.font] as? UIFont || view.attributedText.length == 0 {
                let selected = view.selectedRange
                view.typingAttributes = attributes
                view.attributedText = NSAttributedString(string: view.text ?? "", attributes: attributes)
                view.selectedRange = selected
            }
        }

        func textView(_ view: UITextView, shouldChangeTextIn range: NSRange, replacementText replacement: String) -> Bool {
            (view.text as NSString).length - range.length + (replacement as NSString).length <= 300 || (replacement as NSString).length == 0
        }

        func textViewDidChange(_ view: UITextView) {
            parent.text = view.text ?? ""
        }
    }
}

/// „Hintergrund“ hinter dem Text (story_highlight_box der App): eigener Schlüssel, weil dasselbe Wort beim Chat-Hintergrund auf Englisch
/// „Wallpaper“ heißt.
private var boxName: Text { Text(LocalizedStringResource("story.highlight.box", defaultValue: "Hintergrund")) }

/// Knopf „A“ wie bei WhatsApp: zeigt die gewählte Hervorhebung und schaltet weiter.
private struct HighlightButton: View {
    let kind: TextHighlight.Kind
    let action: () -> Void

    var body: some View {
        StoryToolButton(action: action) {
            switch kind {
            case .none:
                Text(verbatim: "A").font(.system(size: 18, weight: .bold)).foregroundStyle(.white)
            case .outline:
                // Umrandetes „A“: weiß ringsum versetzt, dunkel darüber.
                ZStack {
                    ForEach(0..<8, id: \.self) { i in
                        let a = Double(i) * .pi / 4
                        Text(verbatim: "A").font(.system(size: 18, weight: .bold)).foregroundStyle(.white).offset(x: 1.2 * cos(a), y: 1.2 * sin(a))
                    }
                    Text(verbatim: "A").font(.system(size: 18, weight: .bold)).foregroundStyle(Color(white: 0.15))
                }
            case .box:
                Text(verbatim: "A").font(.system(size: 18, weight: .bold)).foregroundStyle(.black)
                    .frame(width: 24, height: 24)
                    .background(.white, in: RoundedRectangle(cornerRadius: 6))
            }
        }
        .accessibilityLabel("Hervorhebung")
        .accessibilityValue(kind == .none ? Text("Keine") : kind == .outline ? Text("Umrandung") : boxName)
        .accessibilityIdentifier("story.text.highlight")
    }
}

/// Stärke der Umrandung: ein Strich in der gewählten Dicke, antippen schaltet dünn → mittel → dick.
private struct WeightButton: View {
    let weight: TextHighlight.Weight
    let action: () -> Void

    var body: some View {
        StoryToolButton(action: action) {
            Capsule().fill(.white).frame(width: 22, height: weight == .thin ? 2 : weight == .medium ? 4 : 7)
        }
        .accessibilityLabel("Stärke der Umrandung")
        .accessibilityValue(Text(weight == .thin ? "Dünn" : weight == .medium ? "Mittel" : "Dick"))
        .accessibilityIdentifier("story.text.weight")
    }
}

/// Wofür die Farben gelten (Text oder Umrandung bzw. Hintergrund, je mit einem Punkt in seiner Farbe) und die Deckkraft der
/// Hervorhebung (10 … 100 % in 5-%-Schritten).
private struct HighlightPanel: View {
    @Binding var highlight: TextHighlight
    let textColor: UInt32
    @Binding var paintHighlight: Bool

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                chip(Text("Text"), color: textColor, selected: !paintHighlight) { paintHighlight = false }
                chip(highlight.kind == .box ? boxName : Text("Umrandung"), color: StoryHighlight.color(highlight, textColor: textColor),
                     selected: paintHighlight) { paintHighlight = true }
            }
            HStack(spacing: 8) {
                Image(systemName: "drop.halffull").foregroundStyle(.white).font(.system(size: 16))
                Slider(value: Binding(get: { highlight.alpha }, set: { highlight.alpha = StoryHighlight.snapAlpha($0) }),
                       in: StoryHighlight.alphaMin...1, step: StoryHighlight.alphaStep)
                    .tint(.white)
                    .accessibilityLabel("Deckkraft der Hervorhebung")
                    .accessibilityIdentifier("story.text.opacity")
                Text(verbatim: "\(StoryHighlight.percent(highlight.alpha)) %")
                    .font(.subheadline.weight(.medium)).monospacedDigit()
                    .foregroundStyle(.white)
                    .frame(width: 48, alignment: .trailing)
            }
            .frame(maxWidth: 360)
            .padding(.horizontal, 24)
        }
    }

    private func chip(_ label: Text, color: UInt32, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Circle().fill(Color(uiColor: StoryLayerArt.color(color))).frame(width: 16, height: 16)
                    .overlay(Circle().stroke(selected ? Color.black.opacity(0.3) : .white, lineWidth: 1.5))
                label.font(.subheadline.weight(.medium))
            }
            .foregroundStyle(selected ? .black : .white)
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(selected ? Color.white : Color.white.opacity(0.18), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Senkrechter Regler für die Schriftgröße wie bei Instagram: oben groß, unten klein, als Keil; logarithmisch.
struct StoryTextSizeSlider: View {
    @Binding var size: CGFloat
    private let inset: CGFloat = 14

    var body: some View {
        GeometryReader { geo in
            let h = geo.size.height
            let fraction = StoryLayers.sliderFraction(size)
            ZStack {
                Path { p in
                    let cx = geo.size.width / 2
                    p.move(to: CGPoint(x: cx - 8, y: inset))
                    p.addLine(to: CGPoint(x: cx + 8, y: inset))
                    p.addLine(to: CGPoint(x: cx + 1.5, y: h - inset))
                    p.addLine(to: CGPoint(x: cx - 1.5, y: h - inset))
                    p.closeSubpath()
                }
                .fill(.white.opacity(0.45))
                Circle().fill(.white).frame(width: 22, height: 22)
                    .position(x: geo.size.width / 2, y: h - inset - fraction * (h - 2 * inset))
            }
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0).onChanged { v in
                size = StoryLayers.sliderSize(1 - (v.location.y - inset) / max(h - 2 * inset, 1))
            })
        }
        .frame(width: 44, height: 240)
        .accessibilityElement()
        .accessibilityLabel("Textgröße")
        .accessibilityValue(Text(verbatim: "\(Int((StoryLayers.sliderFraction(size) * 100).rounded())) %"))
        .accessibilityAdjustableAction { direction in
            let f = StoryLayers.sliderFraction(size)
            size = StoryLayers.sliderSize(direction == .increment ? f + 0.1 : f - 0.1)
        }
        .accessibilityIdentifier("story.text.size")
    }
}

/// Die neun Farben der Ebenen nebeneinander bzw. untereinander.
struct StoryColorRow: View {
    let selected: UInt32
    var vertical = false
    let pick: (UInt32) -> Void

    var body: some View {
        let layout = vertical ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 10))
        layout {
            ForEach(StoryOverlayStyle.colors.indices, id: \.self) { i in
                let c = StoryOverlayStyle.colors[i]
                let on = c == selected
                Button { pick(c) } label: {
                    Circle().fill(Color(uiColor: StoryLayerArt.color(c)))
                        .frame(width: on ? 30 : 26, height: on ? 30 : 26)
                        .overlay(Circle().stroke(.white, lineWidth: on ? 3 : 1.5))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Farbe \(i + 1)")
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }
}

/// Runder Werkzeugknopf auf dunklem Grund – lesbar auf hellen wie dunklen Bildern.
struct StoryToolButton<Label: View>: View {
    let action: () -> Void
    @ViewBuilder let label: () -> Label

    var body: some View {
        Button(action: action) {
            label()
                .frame(width: 40, height: 40)
                .background(.black.opacity(0.35), in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(.white)
    }
}
