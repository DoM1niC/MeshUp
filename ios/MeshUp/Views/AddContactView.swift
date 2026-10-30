import MeshUpCore
import SwiftUI

/// Kontakt hinzufügen: eigene Kontaktkarte als QR-Code zeigen (und als Einladungslink teilen), fremde scannen oder einen
/// Link einfügen – dasselbe Format wie in der Android-App (meshup://add?k=…&n=…&r=…).
struct AddContactView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let onAdded: (String) -> Void

    enum Mode: Hashable { case show, scan }
    @State private var mode: Mode = .show
    @State private var linkText = ""
    @State private var found: ContactCard?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Picker("Art", selection: $mode) {
                    Text("Mein Code").tag(Mode.show)
                    Text("Scannen").tag(Mode.scan)
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("add.mode")
                .padding(.horizontal)

                switch mode {
                case .show: myCard
                case .scan: scanner
                }
                Spacer(minLength: 0)
            }
            .padding(.top)
            .navigationTitle("Kontakt hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Schließen") { dismiss() }
                }
            }
            .sheet(item: $found) { card in
                ConfirmContactView(card: card) { chat in
                    found = nil
                    if let chat { onAdded(chat) }
                }
            }
        }
    }

    @ViewBuilder
    private var myCard: some View {
        if let card = model.card {
            VStack(spacing: 14) {
                QRCodeView(text: card.toUri())
                    .frame(width: 240, height: 240)
                    .padding(16)
                    .background(.white, in: RoundedRectangle(cornerRadius: 20))
                    .shadow(color: .black.opacity(0.1), radius: 8, y: 2)
                Text(card.name).font(.title3.bold())
                Text("Lass diesen Code mit MeshUp scannen – auf Android unter „Kontakt hinzufügen“.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)
                ShareLink(item: card.invitation(german: Locale.current.language.languageCode?.identifier != "en")) {
                    Label("Einladungslink teilen", systemImage: "square.and.arrow.up")
                }
                .buttonStyle(.bordered)
            }
        }
    }

    private var scanner: some View {
        VStack(spacing: 14) {
            QRScannerView { text in
                guard found == nil else { return }
                if let card = model.card(from: text) { found = card } else { error = String(localized: "Kein MeshUp-Kontakt in diesem Code.") }
            }
            .frame(height: 300)
            .clipShape(RoundedRectangle(cornerRadius: 20))
            .padding(.horizontal)
            Text("Oder Einladungslink einfügen:")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            HStack {
                TextField("meshup://add?…", text: $linkText)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .textFieldStyle(.roundedBorder)
                    .accessibilityIdentifier("add.link")
                Button("Prüfen") {
                    if let card = model.card(from: linkText) { found = card } else { error = String(localized: "Kein gültiger Einladungslink.") }
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("add.check")
            }
            .padding(.horizontal)
            if let error {
                Text(error).font(.footnote).foregroundStyle(.red)
            }
        }
    }
}

/// Bestätigung vor dem Speichern: Name aus der Karte (nur ein Vorschlag), Kurzform des Schlüssels.
struct ConfirmContactView: View {
    @Environment(AppModel.self) private var model
    let card: ContactCard
    let done: (String?) -> Void
    @State private var error: String?
    @State private var busy = false

    var body: some View {
        VStack(spacing: 16) {
            Avatar(name: card.name, key: card.key, size: 72)
                .padding(.top, 24)
            Text(card.name.isEmpty ? String(localized: "Unbekannt") : card.name)
                .font(.title2.bold())
            Text(card.key.chunked(4).prefix(4).joined(separator: " ") + " …")
                .font(.system(.footnote, design: .monospaced))
                .foregroundStyle(.secondary)
            Text("Prüft danach gemeinsam die Sicherheitsnummer, um sicherzugehen, dass niemand dazwischen sitzt.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal)
            if let error {
                Text(error).font(.footnote).foregroundStyle(.red)
            }
            HStack {
                Button("Abbrechen") { done(nil) }
                    .buttonStyle(.bordered)
                Button("Hinzufügen") {
                    busy = true
                    Task {
                        do {
                            done(try await model.add(card))
                        } catch {
                            self.error = error.localizedDescription
                            busy = false
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("add.confirm")
                .disabled(busy)
            }
            Spacer()
        }
        .padding()
        .presentationDetents([.medium])
    }
}

extension String {
    func chunked(_ size: Int) -> [String] {
        stride(from: 0, to: count, by: size).map {
            let start = index(startIndex, offsetBy: $0)
            return String(self[start..<index(start, offsetBy: min(size, count - $0))])
        }
    }
}
