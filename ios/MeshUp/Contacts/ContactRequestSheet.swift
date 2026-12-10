import MeshUpCore
import SwiftUI

// Kontaktanfrage aus einer Gruppe heraus (ui/chat/ContactRequestSheet.kt): Das Blatt beim Antippen eines Mitglieds steht in
// Views/GroupMemberViews.swift (ContactRequestSheet, groupMemberSheets), die Regeln im Kern (Contacts/ContactRequests.swift).

/// Hinweis im Chat beim Empfänger einer Kontaktanfrage (ContactRequests.introText): über eine Gruppe, über das Verzeichnis
/// bzw. ohne Herkunft. Der Name steht im Chat schon oben.
enum IntroText {
    static func text(_ systemText: String) -> String? {
        switch ContactRequests.origin(systemText) {
        case .group(let title): return String(localized: "hat dich über die Gruppe „\(title)“ als Kontakt hinzugefügt")
        case .directory: return String(localized: "hat dich über deine Telefonnummer oder E-Mail-Adresse gefunden und als Kontakt hinzugefügt")
        case .plain: return String(localized: "hat dich als Kontakt hinzugefügt")
        case nil: return nil
        }
    }
}
