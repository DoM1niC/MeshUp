import MeshUpCore
import SwiftUI

/// Zweitgerät (FetchMediaRow der App, Mehrgeräte Phase 5a): Fotos und Sprachnachrichten in voller Größe vom Hauptgerät
/// nachladen – etwa nach einer Kopplung mit „Texte und Vorschaubildern“. Geht nur, solange das Hauptgerät im selben WLAN oder
/// per Bluetooth verbunden ist; ohne Fehlendes erscheint der Abschnitt nicht. Was das Hauptgerät selbst nicht hat, zählt eine
/// Weile nicht mit (der Kern merkt es sich). Das Ergebnis einer Runde steht darunter.
struct FetchMediaSection: View {
    @Environment(AppModel.self) private var model
    @State private var pair = PairModel.shared
    @State private var missing = 0
    @State private var direct = false
    @State private var result: String?

    private var running: Bool { pair.fetching?.running == true }

    var body: some View {
        Group {
            if missing > 0 || running || result != nil {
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
                            result = nil
                            pair.startFetch()
                        } label: {
                            row
                        }
                        .disabled(!direct)
                        .accessibilityIdentifier("devices.fetch")
                    }
                } footer: {
                    if let result, !running { Text(result) }
                }
            }
        }
        // Zählen und Verbindung prüfen: beim Öffnen, wenn eine Runde beginnt oder endet, und solange die Seite offen ist.
        .task(id: running) {
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
        .onChange(of: pair.fetching) { old, new in
            guard old?.running == true, let s = new, !s.running else { return }
            result = text(s)
        }
    }

    private var row: some View {
        HStack(spacing: 12) {
            Image(systemName: "photo.on.rectangle.angled")
                .font(.title2)
                .foregroundStyle(direct || running ? Color.accentColor : .secondary)
                .frame(width: 32)
            VStack(alignment: .leading, spacing: 4) {
                Text("Fotos in voller Größe laden").foregroundStyle(.primary)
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

    /// Ergebnis einer Runde (Snackbar der App).
    private func text(_ s: FullMediaFetch.State) -> String {
        if s.reason != 0 { return String(localized: "Nachladen fehlgeschlagen: \(pairReasonText(s.reason))") }
        if s.applied == 0 { return String(localized: "Das Hauptgerät hat davon nichts in voller Größe.") }
        return s.applied == 1
            ? String(localized: "1 Foto oder Sprachnachricht in voller Größe geladen")
            : String(localized: "\(s.applied) Fotos und Sprachnachrichten in voller Größe geladen")
    }

    private func refresh() async {
        guard let m = model.messenger else { return }
        missing = await m.missingFullMedia()
        direct = await m.primaryDirectlyLinked()
    }
}
