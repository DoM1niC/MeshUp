import MeshUpCore
import SwiftUI

/// Rotes Ausrufezeichen neben einer fehlgeschlagenen eigenen Nachricht (FailedMessage.kt der App, wie bei WhatsApp):
/// Antippen fragt „Erneut senden“ oder „Löschen“ (nur auf diesem Gerät). Beim Album zählt jeder fehlgeschlagene Teil.
struct FailedMarker: View {
    let message: ChatMessage
    var album: [ChatMessage] = []
    @State private var nets = NetworksModel.shared
    @State private var asking = false

    /// Fehlgeschlagene Teile: die Nachricht selbst bzw. die Teile des Albums.
    private var failed: [ChatMessage] {
        (album.count > 1 ? album : [message]).filter(ResendRules.isFailed)
    }

    var body: some View {
        let failed = failed
        if !failed.isEmpty {
            Button { asking = true } label: {
                Image(systemName: "exclamationmark.circle.fill")
                    .font(.title3)
                    .foregroundStyle(.red)
                    .padding(6)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Nicht gesendet")
            .accessibilityIdentifier("message.failed")
            .alert(Self.title(failed.count), isPresented: $asking) {
                Button("Erneut senden") { Task { await Self.resend(failed) } }
                Button("Löschen", role: .destructive) {
                    Task { for m in failed { await AppModel.shared.deleteForMe(m) } }
                }
                Button("Abbrechen", role: .cancel) {}
            } message: {
                Text(reason(failed) ?? Self.text(failed.count))
            }
        }
    }

    /// Netz-Chats: der Grund laut Bridge (z. B. „nicht im Netz angemeldet“) statt des allgemeinen Hinweises.
    private func reason(_ failed: [ChatMessage]) -> String? {
        guard message.chat.isNetChat, let code = failed.lazy.compactMap({ nets.openExtras.errors[$0.id] }).first else { return nil }
        return NetText.errorText(code: code)
    }

    static func title(_ count: Int) -> String {
        count == 1 ? String(localized: "Nachricht nicht gesendet") : String(localized: "\(count) Teile nicht gesendet")
    }

    static func text(_ count: Int) -> String {
        count == 1
            ? String(localized: "MeshUp konnte sie nicht senden. Erneut senden oder löschen? Gelöscht wird sie nur auf deinem Gerät.")
            : String(localized: "MeshUp konnte sie nicht senden. Erneut senden oder löschen? Gelöscht werden sie nur auf deinem Gerät.")
    }

    /// Sendet die Teile nacheinander erneut und meldet, was nicht ging (Snackbar der App → Hinweis der Medien).
    static func resend(_ messages: [ChatMessage]) async {
        guard let messenger = AppModel.shared.messenger else { return }
        var gone = 0, failed = 0
        for m in messages {
            switch await messenger.resend(m.id, in: m.chat) {
            case .sent: break
            case .gone: gone += 1
            case .failed: failed += 1
            }
        }
        if gone > 0 {
            MediaModel.shared.error = gone == 1
                ? String(localized: "Erneut senden geht nicht mehr – das Medium ist nicht mehr da")
                : String(localized: "\(gone) Teile lassen sich nicht mehr senden – das Medium ist nicht mehr da")
        } else if failed > 0 {
            MediaModel.shared.error = failed == 1
                ? String(localized: "Senden ist wieder fehlgeschlagen")
                : String(localized: "\(failed) Teile ließen sich wieder nicht senden")
        }
    }
}
