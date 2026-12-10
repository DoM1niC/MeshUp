import MeshUpCore
import SwiftUI

/// Konto umziehen, neues Handy (MoveInScreen der App), bei der Einrichtung: QR-Code und Gerätename zeigen, beim Weg per Zahl
/// die Zahl, dann „Konto … übernehmen?“, Empfangen, Einrichten – danach lädt die App mit dem übernommenen Konto neu.
///
/// Einen eigenen Hotspot kann ein iPhone nicht öffnen: Beide Handys müssen im selben WLAN sein – oder Bluetooth findet sie.
struct MoveInView: View {
    @State private var move = MoveModel.shared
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
            .navigationTitle("Vom alten Handy übertragen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Abbrechen") { leave() }
                        .disabled(settling)
                        .accessibilityIdentifier("move.in.close")
                }
            }
            .interactiveDismissDisabled(move.incoming != nil)
            .alert(confirmTitle, isPresented: Binding(get: { confirm != nil }, set: { _ in })) {
                Button("Übernehmen") { move.accept(true) }
                Button("Abbrechen", role: .cancel) { move.accept(false) }
            } message: {
                Text(confirmText)
            }
            .alert("Übertragung abbrechen?", isPresented: Binding(get: { cancelAsked && receiving }, set: { if !$0 { cancelAsked = false } })) {
                Button("Abbrechen", role: .destructive) {
                    cancelAsked = false
                    move.cancelIn()
                }
                Button("Weitermachen", role: .cancel) { cancelAsked = false }
            } message: {
                Text("Was schon angekommen ist, wird gelöscht. Das alte Handy behält sein Konto.")
            }
        }
    }

    /// Wird schon eingerichtet oder ist übernommen: bleiben – gleich lädt die App neu.
    private var settling: Bool {
        switch move.incoming?.step {
        case .staging, .finishing, .done: return true
        default: return false
        }
    }

    private var receiving: Bool {
        if case .receiving = move.incoming?.step { return true }
        return false
    }

    private func leave() {
        if settling { return }
        if receiving {
            cancelAsked = true
            return
        }
        move.dismissIn()
        dismiss()
    }

    private var confirm: (accountName: String, from: String, offer: PairOffer, options: MoveOptions)? {
        if case .confirm(let accountName, let from, let offer, let options) = move.incoming?.step { return (accountName, from, offer, options) }
        return nil
    }

    private var confirmTitle: String {
        String(localized: "Konto „\(confirm?.accountName ?? "")“ übernehmen?")
    }

    private var confirmText: String {
        guard let c = confirm else { return "" }
        var parts: [String] = []
        if c.offer.have > 0 {
            parts.append(String(localized: "\(storageBytes(c.offer.have)) von \(storageBytes(c.offer.size)) sind schon da – es geht dort weiter."))
        }
        parts.append(String(localized: "Von „\(c.from)“, etwa \(storageBytes(c.offer.size)). MeshUp startet danach neu und läuft mit diesem Konto; das alte Handy wird zurückgesetzt."))
        if !c.options.media {
            parts.append(String(localized: "Nur Chats, Kontakte und Profilbilder – ohne Fotos und Videos."))
        } else if c.options.videos {
            parts.append(String(localized: "Mit Fotos, Videos und Dateien."))
        } else {
            parts.append(String(localized: "Mit Fotos und Dateien, ohne Videos."))
        }
        if move.incoming?.fromAndroid == true {
            parts.append(String(localized: "Vom Android-Handy kommen Kontakte und Einzelchats mit Texten, Fotos, Sprachnachrichten, Standorten und Umfragen mit – Gruppen, Anrufliste, Status und große Dateien nicht."))
        }
        return parts.joined(separator: "\n\n")
    }

    @ViewBuilder
    private var content: some View {
        if let s = move.incoming {
            switch s.step {
            case .number(let number, let from):
                numberView(number, from: from)
            case .receiving(let received, let total):
                MoveProgress(text: String(localized: "\(storageBytes(received)) von \(storageBytes(total)) empfangen"),
                             fraction: Double(received) / Double(max(1, total)),
                             detail: String(localized: "Noch \(storageBytes(max(0, total - received)))"))
                Button("Abbrechen") { cancelAsked = true }.padding(.top, 8)
            case .staging:
                MoveProgress(text: String(localized: "Konto wird eingerichtet …"), fraction: nil)
            case .finishing:
                MoveProgress(text: String(localized: "Fast fertig – warte auf das alte Handy …"), fraction: nil)
            case .done(let accountName):
                MoveOutcome(icon: "checkmark.circle", tint: .accentColor, text: String(localized: "Konto „\(accountName)“ übernommen. MeshUp startet neu.")) {
                    Button("Neu starten") { Task { await move.restartIn() } }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("move.in.restart")
                }
            case .failed(let reason, _):
                MoveOutcome(icon: "exclamationmark.circle", tint: .red, text: String(localized: "Übertragung abgebrochen: \(moveReasonText(reason))")) {
                    Button("Erneut versuchen") { move.startIn() }.buttonStyle(.borderedProminent)
                }
            default:
                if let code = s.code {
                    codeView(code, step: s.step)
                } else {
                    MoveProgress(text: String(localized: "Warte auf das alte Handy …"), fraction: nil)
                }
            }
        } else {
            intro
        }
    }

    private var intro: some View {
        VStack(spacing: 16) {
            Image(systemName: "iphone.and.arrow.forward")
                .font(.system(size: 56))
                .foregroundStyle(.tint)
                .padding(.top, 16)
            Text("Hol dein Konto mit allen Chats direkt vom alten Handy – über WLAN, einen Hotspot oder Bluetooth. Danach läuft es hier, und das alte Handy wird zurückgesetzt.")
                .multilineTextAlignment(.center)
            MoveCard {
                Text("Öffne auf dem alten Handy MeshUp → Einstellungen → Konto → Konto übertragen → „Auf neues Handy umziehen“.")
            }
            Text("MeshUp fragt gleich nach Bluetooth und dem lokalen Netz – damit das alte Handy dieses findet.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button {
                move.startIn()
            } label: {
                Text("Los geht's").frame(maxWidth: .infinity).padding(.vertical, 4)
            }
            .buttonStyle(.borderedProminent)
            .accessibilityIdentifier("move.in.start")
        }
        .padding(.horizontal, 20)
    }

    /// QR-Code mit Gerätename, darunter der Stand (wartet, verbunden, unterbrochen).
    private func codeView(_ code: MoveCode, step: MoveReceiverState) -> some View {
        VStack(spacing: 14) {
            Text("Scanne diesen Code mit dem alten Handy").multilineTextAlignment(.center).padding(.top, 8)
            QRCodeView(text: code.toUri())
                .padding(16)
                .frame(width: 260, height: 260)
                .background(.white, in: RoundedRectangle(cornerRadius: 16))
                .accessibilityLabel("QR-Code zum Umziehen")
                .accessibilityIdentifier("move.in.code")
            Text("Dieses Handy: \(code.name)").font(.callout).foregroundStyle(.secondary)
            HStack(spacing: 8) {
                switch step {
                case .connected, .confirm, .interrupted: EmptyView()
                default: ProgressView()
                }
                Text(stateText(step)).font(.callout.weight(.medium)).multilineTextAlignment(.center)
            }
            Text("Keine Kamera? Am alten Handy „Mit Zahl verbinden“ wählen.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, 24)
    }

    private func stateText(_ step: MoveReceiverState) -> String {
        switch step {
        case .connected(_, let from), .confirm(_, let from, _, _):
            return String(localized: "Verbunden mit „\(from)“")
        case .interrupted(_, let received, let total, let reason):
            // Unterbrochen: Der Code bleibt gültig – das alte Handy verbindet sich neu (oder scannt ihn noch einmal).
            if total > 0 {
                return String(localized: "Unterbrochen – \(storageBytes(received)) von \(storageBytes(total)) sind da. Das alte Handy verbindet sich neu.")
            }
            return String(localized: "Unterbrochen (\(moveReasonText(reason))) – das alte Handy verbindet sich neu.")
        default:
            return String(localized: "Warte auf das alte Handy …")
        }
    }

    /// Die Zahl groß, in zwei Dreiergruppen – zum Abtippen am alten Handy.
    private func numberView(_ number: String, from: String) -> some View {
        VStack(spacing: 16) {
            Text("Gib diese Zahl am alten Handy ein").font(.title2.bold()).multilineTextAlignment(.center).padding(.top, 32)
            Text(stride(from: 0, to: number.count, by: 3).map { i in
                let start = number.index(number.startIndex, offsetBy: i)
                return String(number[start..<number.index(start, offsetBy: min(3, number.count - i))])
            }.joined(separator: " "))
                .font(.system(size: 44, weight: .semibold, design: .monospaced))
                .foregroundStyle(.tint)
                .padding(.horizontal, 28)
                .padding(.vertical, 16)
                .background(Color.accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 24))
                .accessibilityIdentifier("move.in.number")
            Text("„\(from)“ fragt nach dieser Zahl.").foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
        .padding(.horizontal, 24)
    }
}
