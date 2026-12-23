import SwiftUI

/// Start gescheitert (IdentityErrorActivity der App): Der Schlüssel liegt vor, lässt sich aber gerade nicht lesen – statt still einen neuen
/// zu erzeugen, erklärt die Seite das und versucht es erneut. „Neu beginnen“ nur ausdrücklich und mit Rückfrage. Andere Fehler (etwa die
/// Datenbank) nennen ihren Grund.
struct StartErrorView: View {
    @Environment(AppModel.self) private var model
    let message: String
    @State private var confirm = false

    var body: some View {
        ContentUnavailableView {
            if model.keyUnreadable {
                Label("Dein Schlüssel ist gerade nicht lesbar", systemImage: "key.slash")
            } else {
                Label("MeshUp konnte nicht starten", systemImage: "exclamationmark.triangle")
            }
        } description: {
            if model.keyUnreadable {
                Text("MeshUp verwahrt deinen Schlüssel im Schlüsselbund des iPhones, und der hat eben nicht geantwortet. Das kommt selten vor, etwa direkt nach einem Neustart. Schlüssel, Chats und Kontakte sind weiter da – MeshUp ersetzt nichts von selbst.")
                Text(model.startRetries > 0 ? "Immer noch nicht lesbar. Warte kurz und versuche es noch einmal." : "Versuche es gleich noch einmal oder starte das Handy neu, wenn es so bleibt.")
                    .foregroundStyle(model.startRetries > 0 ? Color.red : .secondary)
            } else {
                Text(message)
            }
        } actions: {
            Button("Erneut versuchen") { Task { await model.retryStart(byHand: true) } }
            .prominentButton()
            .accessibilityIdentifier("start.retry")
            if model.keyUnreadable {
                Button("Mit neuem Schlüssel neu beginnen") { confirm = true }
            }
        }
        .alert("Mit neuem Schlüssel neu beginnen", isPresented: $confirm) {
            Button("Abbrechen", role: .cancel) {}
            Button("Neuen Schlüssel erzeugen", role: .destructive) { Task { await model.startOverWithNewKey() } }
        } message: {
            Text("Nur, wenn der Schlüssel endgültig verloren ist: MeshUp erzeugt einen neuen. Die Chats bleiben auf diesem Handy, aber deine Kontakte erkennen dich nicht mehr und müssen dich neu hinzufügen. Hast du ein Backup, stelle lieber das wieder her.")
        }
    }
}
