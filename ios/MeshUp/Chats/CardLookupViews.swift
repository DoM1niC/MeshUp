import MeshUpCore
import SwiftUI

/// „In MeshUp schreiben“ an einer geteilten Visitenkarte (CardBubbles.kt): erscheint nur, wenn der Abgleich an ist und die Karte
/// eindeutig zu einem Konto bei MeshUp passt (MeshUpCore/Discovery/Messenger+CardLookup.swift). Schon Kontakt: der Chat öffnet;
/// sonst geht eine Kontaktanfrage wie bei einem Vorschlag aus dem Adressbuch. Hängt an der Zeile der Karte (der Knopf darunter): An
/// einer leeren Gruppe liefe das Nachschlagen nie an.
struct CardMeshUpRow: ViewModifier {
    let card: ContactShare.Card
    /// Der Chat öffnet gleich (Details schließen).
    var opening: () -> Void = {}
    @State private var match: DirectoryMatch?
    @State private var busy = false

    /// Ergebnisse je Karte, solange die App läuft (Prüfsummen kosten Rechenzeit – nicht bei jedem Scrollen neu).
    @MainActor private static var cache = [String: DirectoryMatch?]()

    private var cacheKey: String { ([card.formattedName] + card.phones.map(\.value) + ["|"] + card.emails.map(\.value)).joined(separator: "\u{1F}") }

    func body(content: Content) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            content
            if let match {
                Button {
                    write(match)
                } label: {
                    Label("In MeshUp schreiben", systemImage: "bubble.left.and.bubble.right")
                }
                .disabled(busy)
                .accessibilityIdentifier("card.writeMeshUp")
            }
        }
        .task(id: cacheKey) {
            if let known = Self.cache[cacheKey] {
                match = known
                return
            }
            guard let m = AppModel.shared.messenger else { return }
            let entry = AddressEntry(name: card.formattedName, phones: card.phones.map(\.value), emails: card.emails.map(\.value))
            let found = await m.lookupCard(entry, countryIso: Locale.current.region?.identifier.lowercased())
            Self.cache[cacheKey] = .some(found)
            match = found
        }
    }

    private func write(_ match: DirectoryMatch) {
        guard let m = AppModel.shared.messenger else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let chat = try await m.writeFromCard(match, name: card.formattedName)
                await AppModel.shared.refresh()
                opening()
                AppModel.shared.openDirectChat(chat)
            } catch {
                MediaModel.shared.error = String(localized: "Anfrage ließ sich nicht senden.")
            }
        }
    }
}
