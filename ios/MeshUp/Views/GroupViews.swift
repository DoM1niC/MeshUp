import MeshUpCore
import SwiftUI

/// Gruppen in der Chatliste: Knopf „Neue Gruppe“, Anlegen, Beitreten über einen Gruppenlink (aus einem Link oder eingefügt).
struct GroupListAdditions: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var path: [String]
    @State private var showNew = false

    func body(content: Content) -> some View {
        @Bindable var groups = model.groups
        content
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showNew = true } label: {
                        Image(systemName: "person.3")
                    }
                    .accessibilityLabel("Neue Gruppe")
                    .accessibilityIdentifier("chats.newGroup")
                }
            }
            .sheet(isPresented: $showNew) {
                NewGroupView { chat in
                    showNew = false
                    if let chat { path = [chat] }
                } join: { invite in
                    showNew = false
                    groups.incomingInvite = invite
                }
            }
            .sheet(item: $groups.incomingInvite) { invite in
                JoinGroupView(invite: invite) { chat in
                    groups.incomingInvite = nil
                    if let chat { path = [chat] }
                }
            }
    }
}

/// Neue Gruppe: Name, Beschreibung, „Nur Admins dürfen senden“, Mitglieder aus den Kontakten – oder per Link beitreten.
struct NewGroupView: View {
    @Environment(AppModel.self) private var model
    let done: (String?) -> Void
    let join: (GroupInvite) -> Void
    /// Schon gewählte Mitglieder („Gruppe mit … erstellen“ in der Kontaktinfo).
    var preselected: [String] = []
    @State private var name = ""
    @State private var description = ""
    @State private var announce = false
    @State private var selected = Set<String>()
    @State private var link = ""
    @State private var linkError: String?
    @State private var busy = false

    var body: some View {
        let contacts = model.invitableContacts()
        NavigationStack {
            Form {
                Section {
                    TextField("Gruppenname", text: $name)
                        .accessibilityIdentifier("group.name")
                    TextField("Worum geht es in dieser Gruppe?", text: $description, axis: .vertical)
                        .lineLimit(1...4)
                }
                Section {
                    Toggle(isOn: $announce) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Nur Admins dürfen senden")
                            Text("Mitglieder können lesen, aber nicht schreiben").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                Section {
                    if contacts.isEmpty {
                        Text("Keine (weiteren) Kontakte. Füge zuerst Kontakte per QR-Code, NFC oder Einladung hinzu.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    ForEach(contacts) { c in
                        ContactPickRow(contact: c, selected: selected.contains(c.key)) {
                            if selected.contains(c.key) { selected.remove(c.key) } else { selected.insert(c.key) }
                        }
                    }
                } header: {
                    Text("Mitglieder auswählen")
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        if !contacts.isEmpty { Text("\(selected.count) von \(contacts.count) ausgewählt") }
                        Text("Gruppennachrichten werden einzeln für jedes Mitglied verschlüsselt und über das Mesh zugestellt.")
                    }
                }
                Section {
                    HStack {
                        TextField("meshup://join?…", text: $link)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .accessibilityIdentifier("group.joinLink")
                        Button("Beitreten") {
                            if let invite = model.groupInvite(from: link) { join(invite) } else { linkError = String(localized: "Kein gültiger Gruppenlink.") }
                        }
                        .disabled(link.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    if let linkError { Text(linkError).font(.footnote).foregroundStyle(.red) }
                } header: {
                    Text("Gruppe beitreten")
                } footer: {
                    Text("Gruppenlink einfügen, den dir ein Admin geschickt hat.")
                }
            }
            .navigationTitle("Neue Gruppe")
            .onAppear { if selected.isEmpty { selected = Set(preselected) } }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { done(nil) } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Erstellen") {
                        busy = true
                        Task {
                            let id = await model.createGroup(name: name, members: Array(selected), description: description, announce: announce)
                            busy = false
                            done(id)
                        }
                    }
                    .disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("group.create")
                }
            }
        }
    }
}

/// Kontakt zum Auswählen (Haken rechts).
struct ContactPickRow: View {
    let contact: Contact
    let selected: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            HStack(spacing: 12) {
                AvatarView(key: contact.key, name: contact.displayName, size: 36)
                Text(contact.displayName).foregroundStyle(.primary)
                Spacer()
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
            }
        }
        .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
    }
}

/// Bestätigung vor dem Beitritt über einen Gruppenlink – wahlweise anonym mit eigenem Pseudonym nur für diese Gruppe
/// (JoinGroupDialog der App): Name in der Gruppe bzw. Fantasiename („Anonym-1A2B“ vorgeschlagen). Ist man schon in einer Gruppe
/// mit derselben Kennung, deren Admins den Link nicht erstellt haben, bleibt es bei der vorhandenen (wie die App, ohne „Neu
/// beitreten“).
struct JoinGroupView: View {
    @Environment(AppModel.self) private var model
    let invite: GroupInvite
    let done: (String?) -> Void
    @State private var conflict = false
    @State private var error: String?
    @State private var busy = false
    @State private var anonymous = false
    @State private var name = ""
    /// Eigener Profilname – Vorschlag, wenn man nicht anonym beitritt.
    @State private var realName = ""
    /// Vorschlag für den Fantasienamen: „Anonym-“ und vier zufällige Hex-Ziffern (wie die App).
    @State private var randomName = String(localized: "Anonym-\(String(format: "%04X", UInt16.random(in: .min ... .max)))")

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                GroupAvatarView(id: invite.groupId, name: invite.name, size: 72)
                    .padding(.top, 24)
                Text("„\(invite.name.isEmpty ? String(localized: "Gruppe") : invite.name)“ beitreten?")
                    .font(.title3.bold())
                    .multilineTextAlignment(.center)
                if conflict {
                    Text("Du bist schon in einer Gruppe „\(invite.name)“ mit derselben Kennung, aber wer diesen Link erstellt hat, ist dort weder Admin noch Moderator. Der Link kann alt sein – oder die Gruppe, in der du bist, ist nicht die aus dem Link.")
                        .font(.footnote)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal)
                    Button("Bei meiner Gruppe bleiben") { done(invite.groupId) }
                        .buttonStyle(.borderedProminent)
                } else {
                    form
                }
            }
            .padding()
        }
        .presentationDetents([.medium, .large])
        .task {
            realName = await model.profileName()
            if name.isEmpty && !anonymous { name = realName }
            conflict = await model.joinConflicts(invite)
        }
    }

    private var form: some View {
        VStack(spacing: 16) {
            Toggle(isOn: Binding(get: { anonymous }, set: { on in
                anonymous = on
                name = on ? randomName : realName
            })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Anonym beitreten").fontWeight(.semibold)
                    Text("Eigene Identität nur für diese Gruppe: kein Profilbild, kein Banner, nicht mit dir verknüpfbar.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("group.joinAnonymous")
            VStack(alignment: .leading, spacing: 4) {
                Text(anonymous ? "Fantasiename" : "Name in der Gruppe").font(.caption).foregroundStyle(.secondary)
                TextField(anonymous ? "Fantasiename" : "Name in der Gruppe", text: Binding(get: { name }, set: { name = String($0.prefix(64)) }))
                    .textFieldStyle(.roundedBorder)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("group.joinName")
            }
            Text("Ein Admin nimmt dich auf, sobald seine Geräte erreichbar sind. Admins können Mitglieder entfernen oder sperren.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            if let error { Text(error).font(.footnote).foregroundStyle(.red) }
            HStack {
                Button("Abbrechen") { done(nil) }
                    .buttonStyle(.bordered)
                Button("Beitreten") {
                    busy = true
                    Task {
                        do {
                            done(try await model.join(invite, name: name, anonymous: anonymous))
                        } catch {
                            self.error = error.localizedDescription
                            busy = false
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("group.join")
            }
        }
        .padding(.horizontal)
    }
}

/// „Du bist hier anonym als …“ über dem Verlauf einer anonymen Gruppe (AnonymousBanner der App).
struct AnonymousGroupBanner: View {
    let name: String

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "lock").font(.footnote)
            Text("Du bist hier anonym als „\(name)“. Die Gruppe sieht weder deinen Namen noch dein Profilbild.")
                .font(.footnote)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .foregroundStyle(.secondary)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(.bar)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("chat.anonymousBanner")
    }
}

/// Gruppenbild (rund) bzw. Platzhalter mit Gruppensymbol in der Farbe der Gruppe; [hash] lädt neu, wenn es sich ändert.
struct GroupAvatarView: View {
    @Environment(AppModel.self) private var model
    let id: String
    let name: String
    var hash: Data?
    var size: CGFloat = 48
    /// Schon geladenes Bild (Gruppeninfo).
    var data: Data?
    @State private var loaded: UIImage?

    var body: some View {
        let hue = Double(id.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
        Group {
            if let image = data.flatMap(UIImage.init(data:)) ?? loaded {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Circle()
                    .fill(Color(hue: hue, saturation: 0.45, brightness: 0.8))
                    .overlay(Image(systemName: "person.3.fill").font(.system(size: size * 0.32)).foregroundStyle(.white))
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
        .accessibilityHidden(true)
        .task(id: hash) {
            guard data == nil, hash != nil else {
                loaded = nil
                return
            }
            loaded = await model.groupAvatar(id).flatMap(UIImage.init(data:))
        }
    }
}
