import MeshUpCore
import SwiftUI

/// Gerät hinzufügen am Hauptgerät (PairScreen der App): QR-Code des neuen Geräts scannen, verbinden (WLAN-Adressen aus dem Code,
/// Bluetooth, Mesh-Node), „Gerät … hinzufügen?“ samt Auswahl, was mitkommt, Übertragen mit Fortschritt, neu verbinden nach einem
/// Abriss, Ergebnis.
struct PairAddView: View {
    @State private var pair = PairModel.shared
    @Environment(\.dismiss) private var dismiss
    @State private var scanning = false
    @State private var refused: Int?
    @State private var content: PairContent = .previews

    var body: some View {
        ScrollView {
            VStack(spacing: 16) { body(pair.adding) }
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity)
        }
        .background(Color(.systemGroupedBackground))
        .navigationTitle("Gerät hinzufügen")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(pair.addRunning)
        .toolbar {
            if pair.addRunning {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Abbrechen") { pair.cancelAdd() }
                        .accessibilityIdentifier("pair.cancel")
                }
            }
        }
        .sheet(isPresented: $scanning) {
            PairScannerSheet { code in
                scanning = false
                start(code)
            }
        }
        .onDisappear {
            if !pair.addRunning { pair.dismissAdd() }
        }
    }

    private func start(_ code: PairCode) {
        pair.linkedCode = nil
        Task {
            if let reason = await pair.refusal(code) {
                refused = reason
            } else {
                refused = nil
                pair.startAdd(code)
            }
        }
    }

    @ViewBuilder
    private func body(_ s: PairOutgoing.State?) -> some View {
        if let s, s.reason != 0 {
            failed(s.reason)
        } else if let s, let step = s.step {
            stepView(s, step)
        } else if let s {
            MoveProgress(text: String(localized: "Verbinde mit \(s.code.name) …"), fraction: nil)
        } else {
            intro
        }
    }

    private var intro: some View {
        VStack(spacing: 16) {
            Image(systemName: "qrcode.viewfinder")
                .font(.system(size: 56))
                .foregroundStyle(.tint)
                .padding(.top, 16)
            if let code = pair.linkedCode {
                Text("„\(code.name)“ möchte sich mit deinem Konto verknüpfen. Fahre nur fort, wenn das dein eigenes Gerät ist und du es gerade einrichtest.")
                    .multilineTextAlignment(.center)
            } else {
                Text("Scanne den QR-Code am neuen iPhone oder iPad. Dort bei der Einrichtung „Mit bestehendem Konto verknüpfen“ wählen.")
                    .multilineTextAlignment(.center)
            }
            if let refused {
                Text(pairReasonText(refused)).foregroundStyle(.red).multilineTextAlignment(.center)
            }
            if let code = pair.linkedCode {
                Button {
                    start(code)
                } label: {
                    Label("Gerät verknüpfen", systemImage: "link").frame(maxWidth: .infinity).padding(.vertical, 4)
                }
                .prominentButton()
                .accessibilityIdentifier("pair.linked")
            } else {
                Button {
                    scanning = true
                } label: {
                    Label("QR-Code scannen", systemImage: "qrcode.viewfinder").frame(maxWidth: .infinity).padding(.vertical, 4)
                }
                .prominentButton()
                .accessibilityIdentifier("pair.scan")
            }
        }
        .padding(.horizontal, 20)
    }

    @ViewBuilder
    private func stepView(_ s: PairOutgoing.State, _ step: PairPrimaryState) -> some View {
        switch step {
        case .authenticating:
            MoveProgress(text: s.reconnecting ? reconnectText(s) : String(localized: "Verbinde mit \(s.code.name) …"), fraction: nil)
        case .confirm(let name, _, let request):
            if s.reconnecting {
                MoveProgress(text: reconnectText(s), fraction: nil)
            } else {
                confirmView(name: name, request: request)
            }
        case .preparing:
            MoveProgress(text: String(localized: "Daten werden vorbereitet …"), fraction: nil)
        case .waitingAccept(let size, _):
            MoveProgress(text: String(localized: "Bestätige auf dem neuen Gerät (\(storageBytes(size)))."), fraction: nil)
        case .sending(let sent, let total, let waitingDirect):
            if waitingDirect {
                MoveProgress(text: String(localized: "Nur noch über den Mesh-Node verbunden. Fotos in voller Größe gehen nur über WLAN oder Bluetooth – warte, bis beide Geräte wieder im selben WLAN sind …"),
                             fraction: Double(sent) / Double(max(1, total)))
            } else {
                MoveProgress(text: String(localized: "Übertrage … \(storageBytes(sent)) von \(storageBytes(total))"), fraction: Double(sent) / Double(max(1, total)),
                             detail: String(localized: "noch \(storageBytes(max(0, total - sent)))"))
            }
        case .finishing:
            MoveProgress(text: String(localized: "Gerät wird eingetragen …"), fraction: nil)
        case .done(let name, _, let confirmed, _):
            MoveOutcome(icon: "checkmark.circle", tint: MeshTheme.accent,
                        text: confirmed ? String(localized: "\(name) hinzugefügt")
                            : String(localized: "\(name) hinzugefügt. Das Gerät hat den Abschluss nicht bestätigt – startet es nicht als Teil deines Kontos, dort erneut verknüpfen.")) {
                Button("Fertig") {
                    pair.dismissAdd()
                    dismiss()
                }
                .prominentButton()
                .accessibilityIdentifier("pair.done")
            }
        case .failed(let reason, _):
            if s.reconnecting {
                MoveProgress(text: reconnectText(s), fraction: s.total > 0 ? Double(s.sent) / Double(s.total) : nil)
            } else {
                failed(reason, sent: s.sent, total: s.total)
            }
        }
    }

    private func reconnectText(_ s: PairOutgoing.State) -> String {
        if s.total > 0 {
            return String(localized: "Verbindung unterbrochen bei \(storageBytes(s.sent)) von \(storageBytes(s.total)). Verbinde neu …")
        }
        return String(localized: "Verbindung unterbrochen. Verbinde neu …")
    }

    private func failed(_ reason: Int, sent: Int64 = 0, total: Int64 = 0) -> some View {
        var text = String(localized: "Hinzufügen fehlgeschlagen: \(pairReasonText(reason))")
        if total > 0, sent > 0, PairProtocol.Reason.resumable(reason) {
            text += "\n\n" + String(localized: "\(storageBytes(sent)) von \(storageBytes(total)) sind schon auf dem neuen Gerät. Ein neuer Versuch setzt dort fort – zeigt es noch denselben Code, auch ohne neuen Scan.")
        }
        return MoveOutcome(icon: "exclamationmark.circle", tint: .red, text: text) {
            Button("Erneut versuchen") {
                pair.dismissAdd()
                scanning = true
            }
            .prominentButton()
        }
    }

    /// „Gerät … hinzufügen?“ mit der Auswahl, was mitkommt (über den Mesh-Node nur Texte und Vorschaubilder).
    private func confirmView(name: String, request: PairRequest) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Gerät \(name) hinzufügen?").font(.title2.bold()).padding(.top, 16)
            Text("Es wird ein weiteres Gerät deines Kontos und bekommt Profil, Konto-Einstellungen, Kontakte, Gruppen und Chats. Füge es nur hinzu, wenn es dir gehört.")
            MoveCard {
                Text("Was soll mitkommen?").font(.headline)
                if let resume = request.resume {
                    Text("Fortsetzen: noch \(storageBytes(resume.remaining)) von \(storageBytes(resume.size))").foregroundStyle(.secondary)
                } else {
                    Picker("Was soll mitkommen?", selection: $content) {
                        Text("Texte und Vorschaubilder (ca. \(storageBytes(request.sizes.previews)))").tag(PairContent.previews)
                        if !request.relay {
                            Text("Auch Fotos und Sprachnachrichten in voller Größe (ca. \(storageBytes(request.sizes.full)))").tag(PairContent.full)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                    .accessibilityIdentifier("pair.content")
                }
                Text(request.relay
                     ? "Nur über den Mesh-Node verbunden: Es kommen nur Texte und Vorschaubilder. Für Fotos in voller Größe beide Geräte ins selbe WLAN bringen."
                     : "Videos und Dateien kommen nicht mit – das neue Gerät lädt sie bei Bedarf direkt von diesem Gerät oder vom Absender.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            HStack {
                Button("Abbrechen", role: .cancel) { Task { await pair.answerAdd(nil) } }
                    .buttonStyle(.bordered)
                Spacer()
                Button(request.resume != nil ? "Fortsetzen" : "Hinzufügen") {
                    Task { await pair.answerAdd(request.resume?.content ?? (request.relay ? .previews : content)) }
                }
                .prominentButton()
                .accessibilityIdentifier("pair.confirm")
            }
        }
        .padding(.horizontal, 20)
    }
}

/// QR-Code des neuen Geräts scannen; anderes als ein Kopplungscode zeigt einen Hinweis.
private struct PairScannerSheet: View {
    let onCode: (PairCode) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var invalid = false

    var body: some View {
        NavigationStack {
            ZStack {
                QRScannerView { text in
                    if let code = PairCode.parse(text) { onCode(code) } else { invalid = true }
                }
                .ignoresSafeArea()
                RoundedRectangle(cornerRadius: 24).stroke(.white.opacity(0.85), lineWidth: 3).frame(width: 250, height: 250)
                VStack {
                    Spacer()
                    Text(invalid ? "Das ist kein Kopplungscode von MeshUp" : "Scanne den QR-Code auf dem neuen Gerät")
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                        .padding(32)
                }
            }
            .background(.black)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
            }
        }
    }
}
