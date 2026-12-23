import SwiftUI
import UIKit

/// Unsichtbare Fläche zum Spulen über einer Leiste bzw. Wellenform: Antippen springt, waagerecht ziehen spult – senkrecht scrollt der
/// Verlauf weiter, und das Wischen zum Antworten ruht so lange.
struct ScrubArea: UIViewRepresentable {
    /// Es wird gerade gespult.
    @MainActor static var active = false

    /// Stelle (0…1), solange gezogen wird.
    let moved: @MainActor (Double) -> Void
    /// Losgelassen bzw. angetippt; nil = abgebrochen.
    let ended: @MainActor (Double?) -> Void

    final class Area: UIView, UIGestureRecognizerDelegate {
        var moved: @MainActor (Double) -> Void = { _ in }
        var ended: @MainActor (Double?) -> Void = { _ in }

        override init(frame: CGRect) {
            super.init(frame: frame)
            let pan = UIPanGestureRecognizer(target: self, action: #selector(panned))
            pan.delegate = self
            pan.maximumNumberOfTouches = 1
            addGestureRecognizer(pan)
            addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
        }

        required init?(coder: NSCoder) { nil }

        override func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
            guard let pan = g as? UIPanGestureRecognizer else { return true }
            let v = pan.velocity(in: self)
            return abs(v.x) > abs(v.y)
        }

        private func fraction(_ g: UIGestureRecognizer) -> Double {
            let x = g.location(in: self).x
            let at = min(1, max(0, x / max(1, bounds.width)))
            return effectiveUserInterfaceLayoutDirection == .rightToLeft ? 1 - at : at
        }

        @objc private func tapped(_ g: UITapGestureRecognizer) { ended(fraction(g)) }

        @objc private func panned(_ g: UIPanGestureRecognizer) {
            switch g.state {
            case .began, .changed:
                ScrubArea.active = true
                moved(fraction(g))
            case .ended:
                ScrubArea.active = false
                ended(fraction(g))
            default:
                ScrubArea.active = false
                ended(nil)
            }
        }
    }

    func makeUIView(context: Context) -> Area {
        let v = Area()
        v.backgroundColor = .clear
        update(v)
        return v
    }

    func updateUIView(_ view: Area, context: Context) { update(view) }

    static func dismantleUIView(_ view: Area, coordinator: ()) { active = false }

    private func update(_ v: Area) {
        v.moved = moved
        v.ended = ended
    }
}

/// Leiste mit geladenem und gespieltem Teil (AudioSeekBar der App); beim Ziehen wird sie dicker wie in Apple Musik.
struct SeekBar: View {
    let progress: Double
    /// Geladener Anteil.
    var loaded = 1.0
    let played, rest: Color
    var enabled = true
    let value: String
    let seek: (Double) -> Void
    @State private var dragging: Double?

    var body: some View {
        let at = min(1, max(0, dragging ?? progress))
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(rest.opacity(0.45))
                if loaded > 0 { Capsule().fill(rest).frame(width: geo.size.width * min(1, loaded)) }
                if at > 0 { Capsule().fill(played).frame(width: max(4, geo.size.width * at)) }
            }
            .frame(height: dragging == nil ? 5 : 9)
            .frame(maxHeight: .infinity)
            .animation(.snappy(duration: 0.2), value: dragging == nil)
        }
        .frame(height: 24)
        .overlay {
            if enabled {
                ScrubArea(moved: { dragging = $0 }, ended: { to in
                    if let to { seek(to) }
                    dragging = nil
                })
            }
        }
        .accessibilityElement()
        .accessibilityLabel("Wiedergabeposition")
        .accessibilityValue(value)
        .accessibilityAdjustableAction { d in seek(min(1, max(0, progress + (d == .increment ? 0.1 : -0.1)))) }
    }
}

/// Runder Knopf zum Abspielen bzw. Anhalten in der Akzentfarbe; [ring] = Ladefortschritt, [waiting] = wartet auf Daten.
struct PlayCircle: View {
    let playing: Bool
    var ring: Double?
    var waiting = false
    var label: String?
    let action: () -> Void

    var body: some View {
        let look = MeshTheme.chat
        Button(action: action) {
            ZStack {
                Circle().fill(look.unreadBadge)
                if waiting {
                    ProgressView().tint(look.onUnreadBadge)
                } else {
                    Image(systemName: playing ? "pause.fill" : "play.fill")
                        .font(.system(size: ring == nil ? 18 : 14, weight: .semibold))
                        .contentTransition(.symbolEffect(.replace))
                        .offset(x: playing ? 0 : 1)
                }
                if let ring {
                    Circle().inset(by: 4).stroke(look.onUnreadBadge.opacity(0.3), lineWidth: 2.5)
                    Circle().inset(by: 4).trim(from: 0, to: max(0.02, ring)).stroke(look.onUnreadBadge, style: .init(lineWidth: 2.5, lineCap: .round)).rotationEffect(.degrees(-90))
                }
            }
            .foregroundStyle(look.onUnreadBadge)
            .frame(width: 44, height: 44)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label ?? (playing ? String(localized: "Pause") : String(localized: "Abspielen")))
    }
}

/// Tempo 1× → 1,5× → 2×.
struct RateChip: View {
    let rate: Float
    let action: () -> Void

    var body: some View {
        let accent = MeshTheme.chat.unreadBadge
        let label = rate == 1.5 ? Double(1.5).formatted() + "×" : "\(Int(rate))×"
        Button(action: action) {
            Text(verbatim: label)
                .font(.caption.bold()).foregroundStyle(accent)
                .frame(width: 42, height: 26)
                .background(accent.opacity(0.16), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Wiedergabegeschwindigkeit \(label)")
        .accessibilityIdentifier("playback.rate")
    }
}
