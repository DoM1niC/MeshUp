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
    @State private var leaving = false
    /// Schließt auch, was unter diesem Blatt liegt (Neuer Chat).
    private let onLeave: (() -> Void)?

    /// [scan] = gleich mit dem Scanner beginnen (Tab „In der Nähe“: „Kontakt hinzufügen“).
    init(scan: Bool = false, verifyKey: String? = nil, onLeave: (() -> Void)? = nil, onAdded: @escaping (String) -> Void) {
        self.verifyKey = verifyKey
        self.onLeave = onLeave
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

    /// Kontaktkarte, Einladung in eine Gruppe oder Community bzw. Kopplungslink einer Bridge – aus dem QR-Code oder eingefügt
    /// (AddContactScreen der App). false = nichts davon.
    private func onText(_ text: String, scanned: Bool) -> Bool {
        if let card = model.card(from: text) {
            onCard(card, verified: scanned)
            return true
        }
        guard verifyKey == nil else { return false }
        let then: @MainActor () -> Void
        if BridgeLink.parse(text) != nil {
            then = { NetworksModel.shared.incomingLink = text.trimmingCharacters(in: .whitespacesAndNewlines) }
        } else if let invite = model.groupInvite(from: text) {
            then = { AppModel.shared.groups.incomingInvite = invite }
        } else if let link = CommunityLink.find(text) {
            then = { CommunityModel.shared.open(link) }
        } else {
            return false
        }
        guard !leaving else { return true }
        leaving = true
        // Erst dieses Blatt schließen (und das darunter), die Bestätigung kommt an der Wurzel.
        ChatJump.after({ if let onLeave { onLeave() } else { dismiss() } }, then)
        return true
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
                case .show: MyCodeCard()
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

    private var scanner: some View {
        VStack(spacing: 14) {
            QRScannerView { text in
                guard found == nil, verifyResult == nil, !leaving else { return }
                if !onText(text, scanned: true) {
                    error = verifyKey == nil ? String(localized: "Das ist kein MeshUp-Code.") : String(localized: "Kein MeshUp-Kontakt in diesem Code.")
                }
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
                // Einladung aus der Zwischenablage, ohne Nachfrage von iOS.
                PasteButton(payloadType: String.self) { texts in
                    let text = texts.joined(separator: "\n")
                    Task { @MainActor in
                        if !onText(text, scanned: false) { error = String(localized: "Keine Einladung in der Zwischenablage gefunden.") }
                    }
                }
                .labelStyle(.iconOnly)
                .buttonBorderShape(.capsule)
                Button("Prüfen") {
                    if !onText(linkText, scanned: false) { error = String(localized: "Kein gültiger Einladungslink.") }
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("add.check")
            }
            .padding(.horizontal)
        }
    }
}

/// Eigener Code (MyCodeTab der App): Bild, Name, QR-Code auf weißer Fläche – auch im dunklen Design gut zu lesen –, Kurz-ID,
/// „Einladung kopieren“ und „Teilen“.
struct MyCodeCard: View {
    @Environment(AppModel.self) private var model
    @State private var copied = false

    var body: some View {
        if let card = model.card {
            let invitation = card.invitation(german: Locale.current.language.languageCode?.identifier != "en")
            VStack(spacing: 14) {
                VStack(spacing: 14) {
                    AvatarView(key: model.myKey, name: card.name, size: 64)
                    Text(card.name).font(.title3.bold())
                    QRCodeView(text: card.toUri())
                        .accessibilityLabel("Mein QR-Code")
                        .frame(width: 220, height: 220)
                        .padding(14)
                        .background(.white, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
                    if let id = ShortId.text(model.myKey) {
                        Text(id).font(.system(.subheadline, design: .monospaced)).textSelection(.enabled)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 6)
                            .background(MeshTheme.accent.opacity(0.15), in: Capsule())
                            .accessibilityLabel("Kurz-ID \(id)")
                            .accessibilityIdentifier("add.shortId")
                    }
                }
                .padding(24)
                .frame(maxWidth: 340)
                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 32, style: .continuous))
                Text("Lass diesen Code mit MeshUp scannen, um als Kontakt hinzugefügt zu werden.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)
                HStack(spacing: 10) {
                    Button {
                        UIPasteboard.general.string = invitation
                        withAnimation { copied = true }
                    } label: {
                        Label(copied ? "Einladung kopiert" : "Einladung kopieren", systemImage: copied ? "checkmark" : "doc.on.doc")
                    }
                    .accessibilityIdentifier("add.copy")
                    ShareLink(item: invitation) { Label("Teilen", systemImage: "square.and.arrow.up") }
                }
                .quietButton()
                .sensoryFeedback(.success, trigger: copied) { _, on in on }
            }
            .task(id: copied) {
                guard copied else { return }
                try? await Task.sleep(for: .seconds(2.5))
                withAnimation { copied = false }
            }
        }
    }
}

/// „Mein QR-Code“ aus den Einstellungen.
struct MyCodeView: View {
    var body: some View {
        ScrollView { MyCodeCard().padding(.vertical, 24).frame(maxWidth: .infinity) }
            .navigationTitle("Mein QR-Code")
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// Bestätigung vor dem Hinzufügen (ConfirmContactDialog der App) – auch für Links aus anderen Apps und NFC: Name aus der Karte (nur
/// ein Vorschlag), Kurz-ID und wie sicher das ist. Der eigene Code und wer schon in den Kontakten steht, sagen das hier.
struct ConfirmContactView: View {
    @Environment(AppModel.self) private var model
    let card: ContactCard
    /// Persönlich ausgetauscht (QR-Code mit der Kamera): wird als verifiziert gespeichert.
    var verified = false
    let done: (String?) -> Void
    @State private var existing: Contact?
    @State private var error: String?
    @State private var busy = false

    private var own: Bool { card.key == model.myKey }
    private var saved: Bool { existing?.saved == true }
    private var name: String {
        if let existing { return existing.displayName }
        return card.name.isEmpty ? String(localized: "Unbekannt") : card.name
    }

    var body: some View {
        VStack(spacing: 14) {
            AvatarView(key: card.key, name: name, size: 72)
                .padding(.top, 24)
            Text(name).font(.title2.bold()).multilineTextAlignment(.center)
            if let id = ShortId.text(card.key) {
                Text(id).font(.system(.subheadline, design: .monospaced)).foregroundStyle(.secondary)
            }
            hint
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal)
            if let error {
                Text(error).font(.footnote).foregroundStyle(.red)
            }
            Spacer(minLength: 0)
            HStack(spacing: 12) {
                Button { done(nil) } label: { Text(own ? "OK" : "Abbrechen").frame(maxWidth: .infinity) }
                    .quietButton()
                if !own {
                    Button(action: add) { Text(saved ? "Chat öffnen" : "Hinzufügen").frame(maxWidth: .infinity) }
                        .prominentButton()
                        .accessibilityIdentifier("add.confirm")
                        .disabled(busy)
                }
            }
            .controlSize(.large)
        }
        .padding(20)
        .presentationDetents([.medium])
        .task { existing = await model.messenger?.contact(card.key) }
    }

    private var hint: Text {
        if own { return Text("Das ist dein eigener Code.") }
        if saved { return Text("Ist bereits in deinen Kontakten.") }
        return verified ? Text("Persönlich ausgetauscht (QR/NFC) – der Kontakt wird als verifiziert markiert.")
            : Text("Über eine Einladung erhalten. Verifiziere den Kontakt später per QR-Code, wenn ihr euch trefft.")
    }

    /// Auch wer schon gespeichert ist, wird noch einmal hinzugefügt: So kommen neue Mesh-Nodes und die Bestätigung an.
    private func add() {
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
}

extension String {
    func chunked(_ size: Int) -> [String] {
        stride(from: 0, to: count, by: size).map {
            let start = index(startIndex, offsetBy: $0)
            return String(self[start..<index(start, offsetBy: min(size, count - $0))])
        }
    }
}
