import MeshUpCore
import SwiftUI

/// Sprachnachricht als „Einmal ansehen“ (voiceViewOnce in ChatScreen/ChatInput der App): Schalter in der festgestellten
/// Aufnahme, an = gefüllte Eins in der Akzentfarbe. Gilt nur für die laufende Aufnahme und nur, wenn sie festgestellt gesendet
/// wird; nicht in Chats verbundener Netze (dort entscheidet das Netz, iOS fragt es nicht ab).
@MainActor
@Observable
final class VoiceViewOnce {
    static let shared = VoiceViewOnce()
    var on = false

    /// Beim Senden: an? Danach wieder aus.
    func take(locked: Bool) -> Bool {
        defer { on = false }
        return on && locked
    }
}

struct VoiceViewOnceToggle: View {
    let chat: String?

    var body: some View {
        let state = VoiceViewOnce.shared
        if let chat, !chat.isNetChat {
            Button { state.on.toggle() } label: {
                Image(systemName: state.on ? "1.circle.fill" : "1.circle")
                    .font(.system(size: 24))
                    .foregroundStyle(state.on ? Color.accentColor : Color.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(state.on ? "„Einmal ansehen“ ist an" : "Als „Einmal ansehen“ senden")
            .accessibilityIdentifier("chat.voice.viewOnce")
        }
    }
}
