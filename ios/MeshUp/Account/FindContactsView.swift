import Contacts
import MeshUpCore
import SwiftUI

/// Einstellungen → Kontakte finden (DiscoveryScreen der App): mit Nummer bzw. E-Mail auffindbar sein und das Adressbuch
/// abgleichen. Die Nodes sehen nur Prüfsummen (Argon2id), nie Nummern, Adressen oder Namen; Treffer sind Vorschläge.
struct FindContactsView: View {
    @Environment(AppModel.self) private var model
    @State private var phone = ""
    @State private var email = ""
    @State private var discoverable = false
    @State private var contactSync = false
    @State private var syncedAt: Int64 = 0
    @State private var nodes: [String]?
    @State private var status: [String: DirectoryNodeStatus] = [:]
    @State private var saving = false
    @State private var syncing: (done: Int, total: Int)?
    @State private var matches: [DirectoryMatch] = []
    @State private var note: String?
    @State private var denied = false

    private var countryIso: String? { Locale.current.region?.identifier.lowercased() }

    var body: some View {
        Form {
            Section {
                Text("Finde Kontakte, die MeshUp nutzen, über Telefonnummer oder E-Mail-Adresse. Die Mesh-Nodes sehen dabei nur Prüfsummen, nie Nummern, Adressen oder Namen.")
                if let nodes, nodes.isEmpty {
                    Text("Gerade ist kein Node mit Verzeichnis verbunden – eingetragen und abgeglichen wird, sobald einer erreichbar ist.")
                        .foregroundStyle(.secondary)
                }
            }
            Section {
                TextField("Telefonnummer", text: $phone)
                    .keyboardType(.phonePad)
                    .textContentType(.telephoneNumber)
                TextField("E-Mail-Adresse", text: $email)
                    .keyboardType(.emailAddress)
                    .textContentType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                Toggle("Auffindbar sein", isOn: $discoverable)
                    .accessibilityIdentifier("discovery.discoverable")
                Button {
                    save()
                } label: {
                    if saving { ProgressView() } else { Text("Übernehmen") }
                }
                .disabled(saving)
                ForEach(status.keys.sorted(), id: \.self) { node in
                    LabeledContent(node, value: statusText(status[node]!))
                        .font(.footnote)
                }
            } header: {
                Text("Selbst auffindbar sein")
            } footer: {
                Text("Wer deine Nummer oder Adresse kennt, kann dir dann eine Kontaktanfrage schicken. Der Eintrag gilt 30 Tage und wird verlängert, solange MeshUp läuft.")
            }
            Section {
                Toggle("Adressbuch abgleichen", isOn: $contactSync)
                    .onChange(of: contactSync) { _, on in Task { await setSync(on) } }
                if contactSync {
                    if let syncing {
                        ProgressView(value: Double(syncing.done), total: Double(max(1, syncing.total))) { Text("Prüfsummen werden berechnet …") }
                    } else {
                        Button("Jetzt abgleichen") { Task { await sync() } }
                        if syncedAt > 0 {
                            LabeledContent("Zuletzt", value: Date(timeIntervalSince1970: Double(syncedAt) / 1000).formatted(date: .abbreviated, time: .shortened))
                        }
                    }
                }
                if denied {
                    Text("MeshUp darf nicht auf deine Kontakte zugreifen. Das lässt sich in den Einstellungen von iOS ändern.").foregroundStyle(.secondary)
                }
            } header: {
                Text("Adressbuch")
            } footer: {
                Text("Nummern und Adressen aus deinen Kontakten werden auf diesem Gerät zu Prüfsummen und so nachgeschlagen. Gespeichert wird nichts davon.")
            }
            if contactSync {
                Section("Vorschläge") {
                    if matches.isEmpty {
                        Text(syncedAt > 0 ? "Keine neuen Kontakte gefunden." : "Noch nicht abgeglichen.").foregroundStyle(.secondary)
                    }
                    ForEach(matches) { match in
                        HStack(spacing: 12) {
                            AvatarView(key: match.key, name: match.name, size: 32)
                            VStack(alignment: .leading) {
                                Text(match.name)
                                if match.ambiguous {
                                    Text("Mehrere Konten zu diesem Eintrag").font(.caption).foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            Button("Anfrage senden") { Task { await add(match) } }
                                .buttonStyle(.borderless)
                        }
                    }
                }
            }
            if let note {
                Text(note).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Kontakte finden")
        .task { await reload() }
    }

    private func statusText(_ s: DirectoryNodeStatus) -> String {
        if s.noAnswer { return String(localized: "keine Antwort") }
        if s.limited { return String(localized: "später erneut") }
        if s.removed { return String(localized: "ausgetragen") }
        if s.full { return String(localized: "Verzeichnis voll") }
        if !s.taken.isEmpty { return String(localized: "schon vergeben") }
        return s.registered.isEmpty ? String(localized: "nicht eingetragen") : String(localized: "eingetragen")
    }

    private func reload() async {
        guard let m = model.messenger else { return }
        let s = await m.discoverySettings
        phone = s.phone ?? ""
        email = s.email ?? ""
        discoverable = s.discoverable
        contactSync = s.contactSync
        syncedAt = s.syncedAt
        matches = await m.directoryMatches()
        nodes = await m.directoryNodes()
    }

    private func save() {
        guard let m = model.messenger else { return }
        saving = true
        note = nil
        let (p, e, d) = (phone.trimmingCharacters(in: .whitespaces), email.trimmingCharacters(in: .whitespaces), discoverable)
        Task {
            status = await m.setDiscovery(phone: p.isEmpty ? nil : p, email: e.isEmpty ? nil : e, discoverable: d, countryIso: countryIso)
            let s = await m.discoverySettings
            if !p.isEmpty, s.phone == nil { note = String(localized: "Die Telefonnummer ließ sich nicht erkennen – bitte mit Ländervorwahl, etwa +49 …") }
            if !e.isEmpty, s.email == nil { note = String(localized: "Die E-Mail-Adresse ist ungültig.") }
            saving = false
            await reload()
        }
    }

    private func setSync(_ on: Bool) async {
        guard let m = model.messenger else { return }
        let current = await m.discoverySettings.contactSync
        guard current != on else { return }
        await m.setContactSync(on)
        if on { await sync() } else { await reload() }
    }

    private func sync() async {
        guard let m = model.messenger else { return }
        denied = false
        let store = CNContactStore()
        let status = CNContactStore.authorizationStatus(for: .contacts)
        if status == .notDetermined {
            _ = try? await store.requestAccess(for: .contacts)
        }
        guard Self.canRead(CNContactStore.authorizationStatus(for: .contacts)) else {
            // Ohne Zugriff kein Abgleich – die Einwilligung gilt dann nicht.
            denied = true
            await m.setContactSync(false)
            contactSync = false
            return
        }
        syncing = (0, 0)
        let entries = await Task.detached(priority: .userInitiated) { Self.addressBook() }.value
        let result = await m.syncAddressBook(entries, countryIso: countryIso) { done, total in
            Task { @MainActor in syncing = (done, total) }
        }
        syncing = nil
        if !result.answered { note = String(localized: "Kein Node mit Verzeichnis hat geantwortet.") } else if result.limited { note = String(localized: "Der Node bremst – später erneut versuchen.") }
        await reload()
    }

    /// Voller oder (ab iOS 18) auf ausgewählte Kontakte beschränkter Zugriff.
    private static func canRead(_ status: CNAuthorizationStatus) -> Bool {
        if status == .authorized { return true }
        if #available(iOS 18.0, *), status == .limited { return true }
        return false
    }

    /// Namen, Nummern und Adressen aus den Kontakten von iOS.
    nonisolated private static func addressBook() -> [AddressEntry] {
        let store = CNContactStore()
        let keys: [CNKeyDescriptor] = [CNContactFormatter.descriptorForRequiredKeys(for: .fullName), CNContactPhoneNumbersKey as CNKeyDescriptor,
                                       CNContactEmailAddressesKey as CNKeyDescriptor, CNContactOrganizationNameKey as CNKeyDescriptor]
        var out: [AddressEntry] = []
        try? store.enumerateContacts(with: CNContactFetchRequest(keysToFetch: keys)) { contact, _ in
            let phones = contact.phoneNumbers.map { $0.value.stringValue }
            let emails = contact.emailAddresses.map { $0.value as String }
            guard !phones.isEmpty || !emails.isEmpty else { return }
            let name = CNContactFormatter.string(from: contact, style: .fullName) ?? contact.organizationName
            out.append(AddressEntry(name: name, phones: phones, emails: emails))
        }
        return out
    }

    private func add(_ match: DirectoryMatch) async {
        guard let m = model.messenger else { return }
        do {
            _ = try await m.addDirectoryMatch(match)
            note = String(localized: "Anfrage an \(match.name) gesendet.")
        } catch {
            note = String(localized: "Anfrage ließ sich nicht senden.")
        }
        await AppModel.shared.refresh()
        await reload()
    }
}
