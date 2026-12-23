import MeshUpCore
import SwiftUI

/// Zweitgerät (FetchMediaRow der App, Mehrgeräte Phase 5a): Fotos und Sprachnachrichten in voller Größe vom Hauptgerät
/// nachladen – etwa nach einer Kopplung mit „Texte und Vorschaubildern“. Geht nur, solange das Hauptgerät im selben WLAN oder
/// per Bluetooth verbunden ist; ohne Fehlendes erscheint der Abschnitt nicht. Was das Hauptgerät selbst nicht hat, zählt eine
/// Weile nicht mit (der Kern merkt es sich). Das Ergebnis einer Runde steht darunter.
struct FetchMediaSection: View {
    let state: FetchMediaState
    @State private var pair = PairModel.shared

    private var running: Bool { pair.fetching?.running == true }
    private var missing: Int { state.missing }
    private var direct: Bool { state.direct }

    var body: some View {
        if missing > 0 || running || state.result != nil {
            Section {
                if running {
                    HStack(spacing: 12) {
                        row
                        Button("Abbrechen") { pair.cancelFetch() }
                            .buttonStyle(.borderless)
                            .accessibilityIdentifier("devices.fetch.cancel")
                    }
                } else if missing > 0 {
                    Button {
                        state.result = nil
                        pair.startFetch()
                    } label: {
                        row
                    }
                    .disabled(!direct)
                    .accessibilityIdentifier("devices.fetch")
                }
            } footer: {
                if let result = state.result, !running { Text(result) }
            }
        }
    }

    private var row: some View {
        HStack(spacing: 12) {
            Image(systemName: "photo.on.rectangle.angled")
                .font(.title2)
                .foregroundStyle(direct || running ? MeshTheme.accent : .secondary)
                .frame(width: 32)
            VStack(alignment: .leading, spacing: 4) {
                Text("Fotos in voller Größe laden").foregroundStyle(Color.primary)
                if running, let s = pair.fetching, s.total > 0 {
                    ProgressView(value: Double(min(s.received, s.total)), total: Double(s.total))
                }
                Text(subtitle).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
    }

    private var subtitle: String {
        if running, let s = pair.fetching, s.total > 0 {
            return String(localized: "Lade … \(storageBytes(s.received)) von \(storageBytes(s.total))")
        }
        if running { return String(localized: "Frage beim Hauptgerät an …") }
        guard direct else { return String(localized: "Geht, sobald dein Hauptgerät im selben WLAN oder per Bluetooth verbunden ist.") }
        return missing == 1
            ? String(localized: "1 Foto oder Sprachnachricht fehlt in voller Größe – vom Hauptgerät laden")
            : String(localized: "\(missing) Fotos und Sprachnachrichten fehlen in voller Größe – vom Hauptgerät laden")
    }
}

/// Was dem Abschnitt „Fotos in voller Größe laden“ zugrunde liegt; gefüllt von [FetchMediaWatch].
@MainActor
@Observable
final class FetchMediaState {
    var missing = 0
    /// Das Hauptgerät ist im selben WLAN oder per Bluetooth verbunden.
    var direct = false
    var result: String?
}

/// An der ganzen Liste, nicht am Abschnitt: Der ist erst da, wenn schon gezählt wurde.
struct FetchMediaWatch: ViewModifier {
    @Environment(AppModel.self) private var model
    let state: FetchMediaState
    /// Nur auf einem Zweitgerät.
    let active: Bool
    @State private var pair = PairModel.shared

    private struct Round: Equatable { let active, running: Bool }

    func body(content: Content) -> some View {
        content
            // Zählen beim Öffnen und wenn eine Runde beginnt oder endet; die Verbindung zum Hauptgerät, solange die Seite offen ist.
            .task(id: Round(active: active, running: pair.fetching?.running == true)) {
                guard active, let m = model.messenger else { return }
                state.missing = await m.missingFullMedia()
                while !Task.isCancelled {
                    state.direct = await m.primaryDirectlyLinked()
                    try? await Task.sleep(nanoseconds: 3_000_000_000)
                }
            }
            .onChange(of: pair.fetching) { old, new in
                guard old?.running == true, let s = new, !s.running else { return }
                state.result = text(s)
            }
    }

    /// Ergebnis einer Runde (Snackbar der App).
    private func text(_ s: FullMediaFetch.State) -> String {
        if s.reason != 0 { return String(localized: "Nachladen fehlgeschlagen: \(pairReasonText(s.reason))") }
        if s.applied == 0 { return String(localized: "Das Hauptgerät hat davon nichts in voller Größe.") }
        return s.applied == 1
            ? String(localized: "1 Foto oder Sprachnachricht in voller Größe geladen")
            : String(localized: "\(s.applied) Fotos und Sprachnachrichten in voller Größe geladen")
    }
}
