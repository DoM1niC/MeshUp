import SwiftUI

/// Beschriftung eines Filter-Chips (Chatliste, Status, Communitys): gewählt in der Akzentfarbe bzw. der Farbe der Liste, sonst neutral –
/// überall gleich.
struct FilterChipLabel: View {
    let title: Text
    let selected: Bool
    var count = 0
    var icon: String?
    var tint: Color?

    var body: some View {
        HStack(spacing: 5) {
            if let icon { Image(systemName: icon).font(.caption) }
            title
            if count > 0 { Text(verbatim: "\(count)").font(.caption.bold()).monospacedDigit() }
        }
        .font(.subheadline.weight(selected ? .semibold : .medium))
        .lineLimit(1)
        .padding(.horizontal, 14)
        .padding(.vertical, 7)
        .foregroundStyle(foreground)
        .background(background, in: Capsule())
        .contentShape(Capsule())
    }

    private var foreground: Color {
        guard selected else { return .primary }
        return tint.map { $0.isDark ? .white : .black } ?? MeshTheme.onAccent
    }

    private var background: Color {
        if selected { return tint ?? MeshTheme.accent }
        return tint?.opacity(0.16) ?? Color(.secondarySystemFill)
    }
}
