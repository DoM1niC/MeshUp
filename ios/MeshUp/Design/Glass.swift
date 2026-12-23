import SwiftUI

/// Schwebende Flächen in der Formensprache des Systems: ab iOS 26 Liquid Glass, davor Material. Leisten, Blätter und Menüs bringen
/// das selbst mit – hier nur, was die App frei über dem Inhalt schweben lässt (Eingabe, Pfeil nach unten, Datum, Steuerung im Anruf).
extension View {
    /// [tint] färbt die Fläche (Hauptaktion), [interactive] gibt beim Drücken nach.
    @ViewBuilder
    func glassSurface(_ shape: some Shape, tint: Color? = nil, interactive: Bool = false) -> some View {
        if #available(iOS 26.0, *) {
            glassEffect(.regular.tint(tint).interactive(interactive), in: shape)
        } else {
            background {
                if let tint {
                    shape.fill(tint)
                } else {
                    shape.fill(.regularMaterial)
                    shape.stroke(Color.primary.opacity(0.08), lineWidth: 0.5)
                }
            }
        }
    }

    /// Hinweis unter dem Kopf eines Chats: ab iOS 26 eine schwebende Glasfläche, davor über die ganze Breite auf Material.
    @ViewBuilder
    func floatingBar() -> some View {
        if #available(iOS 26.0, *) {
            glassEffect(.regular, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                .padding(.horizontal, 10)
                .padding(.vertical, 3)
        } else {
            background(.bar)
        }
    }

    /// Hauptknopf eines Bildschirms in der Akzentfarbe, mit darauf lesbarer Schrift (helle Akzente im dunklen Design: dunkle Schrift).
    func prominentButton() -> some View { modifier(ProminentButton()) }

    /// Nebenaktion neben [prominentButton].
    @ViewBuilder
    func quietButton() -> some View {
        if #available(iOS 26.0, *) { buttonStyle(.glass) } else { buttonStyle(.bordered) }
    }
}

private struct ProminentButton: ViewModifier {
    @Environment(\.isEnabled) private var enabled

    func body(content: Content) -> some View {
        // Ausgeschaltet liegt der Knopf auf Grau: Schrift, die zur Akzentfarbe passt, wäre dort (im dunklen Design) nicht zu lesen.
        let text = enabled ? AnyShapeStyle(MeshTheme.onAccent) : AnyShapeStyle(.secondary)
        if #available(iOS 26.0, *) {
            content.buttonStyle(.glassProminent).foregroundStyle(text)
        } else {
            content.buttonStyle(.borderedProminent).foregroundStyle(text)
        }
    }
}

/// Mehrere Glasflächen nebeneinander: verschmelzen beim Näherkommen und werden zusammen gezeichnet (ab iOS 26).
struct GlassGroup<Content: View>: View {
    var spacing: CGFloat = 8
    @ViewBuilder let content: Content

    var body: some View {
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) { content }
        } else {
            content
        }
    }
}
