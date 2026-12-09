import MeshUpCore
import SwiftUI

/// Kontakt hinzufügen: eigene Kontaktkarte als QR-Code zeigen (und als Einladungslink teilen), fremde scannen oder einen
/// Link einfügen – dasselbe Format wie in der Android-App (meshup://add?k=…&n=…&r=…). Mit der Kamera gescannt gilt der Kontakt
/// als persönlich verifiziert (AddContactScreen.onCard), eingefügt nicht. [verifyKey]: nur scannen und prüfen, ob der Code zu
/// diesem Kontakt gehört („Sicherheitsnummer prüfen“ → „Code scannen“) – stimmt er, ist der Kontakt verifiziert.
struct AddContactView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let verifyKey: String?
    let onAdded: (String) -> Void

    enum Mode: Hashable { case show, scan }
    @State private var mode: Mode
    @State private var linkText = ""
    @State private var nfc = NFCContactReader()
    @State private var found: FoundCard?
    @State private var error: String?
    @State private var verifyResult: Bool?

    /// [scan] = gleich mit dem Scanner beginnen (Tab „In der Nähe“: „Kontakt hinzufügen“).
    init(scan: Bool = false, verifyKey: String? = nil, onAdded: @escaping (String) -> Void) {
        self.verifyKey = verifyKey
        self.onAdded = onAdded
        _mode = State(initialValue: scan || verifyKey != nil ? .scan : .show)
    }

    /// Gefundene Kontaktkarte; [verified] = persönlich (Kamera) statt über einen eingefügten Link.
    struct FoundCard: Identifiable {
        let card: ContactCard
        let verified: Bool
        var id: String { card.id }
    }

    private func onCard(_ card: ContactCard, verified: Bool) {
        guard found == nil, verifyResult == nil else { return }
        if let verifyKey {
            let match = card.key == verifyKey
            if match && verified { Task { await model.markVerified(verifyKey) } }
            verifyResult = match
            return
        }
        found = FoundCard(card: card, verified: verified)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                if verifyKey == nil {
                    Picker("Art", selection: $mode) {
                        Text("Mein Code").tag(Mode.show)
                        Text("Scannen").tag(Mode.scan)
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("add.mode")
                    .padding(.horizontal)
                }

                switch mode {
                case .show: myCard
                case .scan: scanner
                }
                Spacer(minLength: 0)
            }
            .padding(.top)
            .navigationTitle(verifyKey != nil ? "Sicherheitsnummer prüfen" : "Kontakt hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Schließen") { dismiss() }
                }
            }
            .sheet(item: $found) { f in
                ConfirmContactView(card: f.card, verified: f.verified) { chat in
                    found = nil
                    if let chat { onAdded(chat) }
                }
            }
            .alert(verifyResult == true ? "Verifiziert" : "Stimmt nicht überein",
                   isPresented: Binding(get: { verifyResult != nil }, set: { if !$0 { verifyResult = nil } })) {
                Button("OK") {
                    let ok = verifyResult == true
                    verifyResult = nil
                    if ok { dismiss() }
                }
            } message: {
                Text(verifyResult == true
                     ? "Der Schlüssel dieses Kontakts ist bestätigt. Ab jetzt ist er als verifiziert markiert."
                     : "Der gescannte Code gehört nicht zu diesem Kontakt. Möglicherweise hat sich jemand dazwischengeschaltet oder ihr habt den falschen Code gescannt.")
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
                guard found == nil, verifyResult == nil else { return }
                if let card = model.card(from: text) { onCard(card, verified: true) } else { error = String(localized: "Kein MeshUp-Kontakt in diesem Code.") }
            }
            .frame(height: 300)
            .clipShape(RoundedRectangle(cornerRadius: 20))
            .padding(.horizontal)
            if verifyKey != nil {
                Text("Scanne den QR-Code in der App deines Kontakts („Mein Code“).")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)
            } else {
                pasteLink
                // Android-Handy mit „Mein Code“ an das iPhone halten (Contacts/NFCContactReader.swift).
                if NFCContactReader.available {
                    Button {
                        nfc.scan { text in
                            guard let text, found == nil else { return }
                            if let card = model.card(from: text) { onCard(card, verified: true) } else { error = String(localized: "Kein MeshUp-Kontakt auf diesem Gerät.") }
                        }
                    } label: { Label("Per NFC lesen", systemImage: "wave.3.right") }
                    .buttonStyle(.bordered)
                }
            }
            if let error {
                Text(error).font(.footnote).foregroundStyle(.red)
            }
        }
    }

    @ViewBuilder
    private var pasteLink: some View {
        VStack(spacing: 14) {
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
                    if let card = model.card(from: linkText) { onCard(card, verified: false) } else { error = String(localized: "Kein gültiger Einladungslink.") }
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("add.check")
            }
            .padding(.horizontal)
        }
    }
}

/// Bestätigung vor dem Speichern: Name aus der Karte (nur ein Vorschlag), Kurzform des Schlüssels.
struct ConfirmContactView: View {
    @Environment(AppModel.self) private var model
    let card: ContactCard
    /// Persönlich ausgetauscht (QR-Code mit der Kamera): wird als verifiziert gespeichert.
    var verified = false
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
            Text(verified ? "Persönlich ausgetauscht (QR/NFC) – der Kontakt wird als verifiziert markiert."
                          : "Prüft danach gemeinsam die Sicherheitsnummer, um sicherzugehen, dass niemand dazwischen sitzt.")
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
                            done(try await model.add(card, verified: verified))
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
