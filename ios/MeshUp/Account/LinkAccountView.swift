import MeshUpCore
import SwiftUI

/// Mit bestehendem Konto verknüpfen, neues Gerät (LinkScreen der App), bei der Einrichtung: QR-Code mit Geräteschlüssel, Geheimnis
/// und Adressen zeigen, „Mit Konto … verknüpfen?“, Empfangen, Einrichten – danach lädt die App als Zweitgerät neu. Reißt die
/// Verbindung ab, bleibt der Code gültig: Das Hauptgerät verbindet sich neu und setzt fort.
struct LinkAccountView: View {
    @State private var pair = PairModel.shared
    @Environment(\.dismiss) private var dismiss
    @State private var cancelAsked = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) { content }
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("Mit Konto verknüpfen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Abbrechen") { leave() }
                        .disabled(settling)
                        .accessibilityIdentifier("link.close")
                }
            }
            .interactiveDismissDisabled(pair.linking != nil)
            .alert(confirmTitle, isPresented: Binding(get: { confirm != nil }, set: { _ in })) {
                Button("Verknüpfen") { pair.acceptLink(true) }
                Button("Abbrechen", role: .cancel) { pair.acceptLink(false) }
            } message: {
                Text(confirmText)
            }
            .alert("Verknüpfen abbrechen?", isPresented: Binding(get: { cancelAsked && receiving }, set: { if !$0 { cancelAsked = false } })) {
                Button("Abbrechen", role: .destructive) {
                    cancelAsked = false
                    pair.cancelLink()
                }
                Button("Weiter übertragen", role: .cancel) { cancelAsked = false }
            } message: {
                Text("Was schon übertragen ist, wird auf beiden Geräten gelöscht.")
            }
        }
    }

    /// Wird schon eingerichtet oder ist gekoppelt: bleiben – gleich lädt die App neu.
    private var settling: Bool {
        switch pair.linking?.step {
        case .staging, .done: return true
        default: return false
        }
    }

    private var receiving: Bool {
        if case .receiving = pair.linking?.step { return true }
        return false
    }

    private func leave() {
        if settling { return }
        if receiving {
            cancelAsked = true
            return
        }
        pair.dismissLink()
        dismiss()
    }

    private var confirm: (accountName: String, offer: PairOffer)? {
        if case .confirm(let accountName, _, let offer) = pair.linking?.step { return (accountName, offer) }
        return nil
    }

    private var confirmTitle: String {
        String(localized: "Mit Konto \(confirm?.accountName ?? "") verknüpfen?")
    }

    private var confirmText: String {
        guard let c = confirm else { return "" }
        let size = storageBytes(c.offer.size)
        var parts: [String] = []
        if PairContent.of(c.offer.media) == .full {
            parts.append(String(localized: "Übertragen werden \(size): Profil, Konto-Einstellungen, Kontakte, Gruppen und Chats mit Fotos und Sprachnachrichten in voller Größe. Videos und Dateien lädt dieses Gerät bei Bedarf direkt."))
        } else {
            parts.append(String(localized: "Übertragen werden \(size): Profil, Konto-Einstellungen, Kontakte, Gruppen und Chats mit Vorschaubildern, ohne Sprachnachrichten. Videos und Dateien lädt dieses Gerät bei Bedarf direkt."))
        }
        if c.offer.have > 0 {
            parts.append(String(localized: "Fortsetzen: \(storageBytes(c.offer.have)) von \(size) sind schon da."))
        }
        return parts.joined(separator: "\n\n")
    }

    @ViewBuilder
    private var content: some View {
        if let s = pair.linking {
            switch s.step {
            case .receiving(let received, let total):
                MoveProgress(text: String(localized: "Daten werden übertragen … \(storageBytes(received)) von \(storageBytes(total))"),
                             fraction: Double(received) / Double(max(1, total)),
                             detail: String(localized: "noch \(storageBytes(max(0, total - received)))"))
                Button("Abbrechen") { cancelAsked = true }.padding(.top, 8)
            case .staging:
                MoveProgress(text: String(localized: "Daten werden eingerichtet …"), fraction: nil)
            case .done(let accountName):
                MoveOutcome(icon: "checkmark.circle", tint: .accentColor,
                            text: String(localized: "Fertig! MeshUp startet neu und läuft dann als Gerät von \(accountName).")) {
                    Button("Neu starten") { Task { await pair.restartLink() } }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("link.restart")
                }
            case .failed(let reason, _):
                MoveOutcome(icon: "exclamationmark.circle", tint: .red, text: String(localized: "Verknüpfen fehlgeschlagen: \(pairReasonText(reason))")) {
                    Button("Erneut versuchen") { pair.startLink() }.buttonStyle(.borderedProminent)
                }
            default:
                if let code = s.code {
                    codeView(code, step: s.step)
                } else {
                    MoveProgress(text: String(localized: "Verbindungen werden vorbereitet …"), fraction: nil)
                }
            }
        } else {
            intro
        }
    }

    private var intro: some View {
        VStack(spacing: 16) {
            Image(systemName: "ipad.and.iphone")
                .font(.system(size: 56))
                .foregroundStyle(.tint)
                .padding(.top, 16)
            Text("Dieses Gerät wird ein weiteres Gerät deines MeshUp-Kontos – mit eigenem Schlüssel. Profil, Konto-Einstellungen, Kontakte, Gruppen und Chats kommen von deinem Hauptgerät; dort wählst du, ob auch Fotos und Sprachnachrichten in voller Größe mitkommen.")
                .multilineTextAlignment(.center)
            if let partial = pair.linkPartial {
                MoveCard {
                    Text("Übertragung von \(partial.accountName) unterbrochen: \(storageBytes(partial.have)) von \(storageBytes(partial.size)) sind schon da. Zeig den Code wieder – dein Hauptgerät setzt dort fort.")
                }
            }
            Text("Damit es dein Hauptgerät über WLAN oder Bluetooth findet, fragt MeshUp gleich nach Bluetooth und dem lokalen Netz. Über das Internet (Mesh-Node) klappt es auch ohne.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button {
                pair.startLink()
            } label: {
                Text("Code anzeigen").frame(maxWidth: .infinity).padding(.vertical, 4)
            }
            .buttonStyle(.borderedProminent)
            .accessibilityIdentifier("link.start")
        }
        .padding(.horizontal, 20)
    }

    /// QR-Code mit Gerätename, darunter der Stand (wartet, verbunden, unterbrochen).
    private func codeView(_ code: PairCode, step: PairSecondaryState) -> some View {
        VStack(spacing: 14) {
            Text("Öffne MeshUp auf deinem Hauptgerät: Einstellungen › Verknüpfte Geräte › Gerät hinzufügen – und scanne diesen Code.")
                .multilineTextAlignment(.center)
                .padding(.top, 8)
            QRCodeView(text: code.toUri())
                .padding(16)
                .frame(width: 260, height: 260)
                .background(.white, in: RoundedRectangle(cornerRadius: 16))
                .accessibilityLabel("QR-Code zum Verknüpfen")
                .accessibilityIdentifier("link.code")
            Text("Dieses Gerät: \(code.name)").font(.callout).foregroundStyle(.secondary)
            HStack(spacing: 8) {
                switch step {
                case .connected, .confirm, .interrupted: EmptyView()
                default: ProgressView()
                }
                Text(stateText(step)).font(.callout.weight(.medium)).multilineTextAlignment(.center)
            }
        }
        .padding(.horizontal, 24)
    }

    private func stateText(_ step: PairSecondaryState) -> String {
        switch step {
        case .connected(let accountName), .confirm(let accountName, _, _):
            return String(localized: "Verbunden mit \(accountName) – bitte dort bestätigen")
        case .interrupted(_, let received, let total, let reason):
            if total > 0 {
                return String(localized: "Unterbrochen bei \(storageBytes(received)) von \(storageBytes(total)) – \(pairReasonText(reason)) Warte auf dein Hauptgerät, es setzt dort fort.")
            }
            return String(localized: "\(pairReasonText(reason)) Warte auf dein Hauptgerät …")
        default:
            return String(localized: "Warte auf dein Hauptgerät …")
        }
    }
}
