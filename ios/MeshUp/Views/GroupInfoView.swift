import MeshUpCore
import SwiftUI

/// Gruppeninfo: Banner und Bild (Admins schneiden sie zu), Name, Beschreibung, Einstellungen (nur Admins senden, wer anpinnen
/// darf), Gruppenlink, Mitglieder mit Rollen und Aktionen (Admin, Moderator, entfernen, sperren), ab 15 Mitgliedern mit Suche,
/// Antippen öffnet die Info bzw. „Kontaktanfrage senden“ (GroupMemberViews.swift), Gesperrte, Verlassen bzw. Löschen – wie
/// GroupScreens der App.
struct GroupInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String
    /// Gruppe gelöscht: auch den Chat schließen.
    let closed: () -> Void
    @State private var editingName = false
    @State private var nameDraft = ""
    @State private var editingDescription = false
    @State private var descriptionDraft = ""
    @State private var showAdd = false
    @State private var banTarget: GroupMemberInfo?
    @State private var confirmLeave = false
    /// Gerade geänderte Einstellungen, bis der neue Stand (signiert und verteilt) da ist.
    @State private var announcePending: Bool?
    @State private var pinPending: Bool?
    /// Suche in der Mitgliederliste (ab MemberSearch.minMembers).
    @State private var memberQuery = ""
    /// Angetipptes Mitglied: Info bzw. Kontaktanfrage.
    @State private var memberTarget: GroupMemberTarget?

    private var groups: GroupUIState { model.groups }

    var body: some View {
        NavigationStack {
            Group {
                if let g = model.openGroup(chat) {
                    form(g)
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("Gruppeninfo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
            }
        }
    }

    private func form(_ g: GroupInfo) -> some View {
        let manage = g.active && (groups.isAdmin || groups.isModerator)
        return Form {
            header(g)
            descriptionSection(g)
            ChatInfoContent(chat: g.id, title: g.name) { dismiss() }
            ChatInfoSettings(chat: g.id, timer: groups.isAdmin && g.active)
            if groups.isAdmin && g.active { settingsSection(g) } else if g.announce || g.pinAdminsOnly || g.callsOff { settingsInfo(g) }
            Section {
                if manage {
                    Button { showAdd = true } label: { Label("Mitglieder hinzufügen", systemImage: "person.badge.plus") }
                    NavigationLink {
                        GroupLinkView(group: g, isAdmin: groups.isAdmin)
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Label("Per Link oder QR-Code einladen", systemImage: "link")
                            Text("Auch Unbekannte und anonyme Nutzer können beitreten").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .accessibilityIdentifier("group.link")
                }
                memberList(g)
            } header: {
                Text("Mitglieder (\(groups.members.count))")
            }
            if !groups.bans.isEmpty && manage {
                Section {
                    ForEach(groups.bans) { ban in
                        HStack {
                            AvatarView(key: ban.key, name: ban.name, size: 36)
                            Text(ban.name.isEmpty ? String(ban.key.prefix(8)) : ban.name)
                            Spacer()
                            Button("Freigeben") { Task { await model.unbanGroupMember(g.id, ban.key) } }
                                .buttonStyle(.bordered)
                        }
                    }
                } header: {
                    Text("Gesperrt (\(groups.bans.count))")
                } footer: {
                    Text("Gesperrte können der Gruppe auch mit Einladungslink nicht beitreten.")
                }
            }
            Section { ChatExportButton(chat: g.id) }
            Section {
                if g.active {
                    Button(role: .destructive) { confirmLeave = true } label: {
                        Label("Gruppe verlassen", systemImage: "rectangle.portrait.and.arrow.right")
                    }
                } else {
                    Button(role: .destructive) {
                        Task {
                            // Wie „Chat löschen“ der App: Nachrichten, Medien, Einstellungen – auch auf den eigenen Geräten.
                            await ChatManage.shared.delete([g.id])
                            dismiss()
                            closed()
                        }
                    } label: { Label("Gruppe löschen", systemImage: "trash") }
                }
            }
        }
        .alert("Gruppennamen ändern", isPresented: $editingName) {
            TextField("Gruppenname", text: $nameDraft)
            Button("Abbrechen", role: .cancel) {}
            Button("Speichern") { Task { await model.renameGroup(g.id, nameDraft) } }
        }
        .alert("Beschreibung", isPresented: $editingDescription) {
            TextField("Worum geht es in dieser Gruppe?", text: $descriptionDraft)
            Button("Abbrechen", role: .cancel) {}
            Button("Speichern") { Task { await model.setGroupDescription(g.id, descriptionDraft) } }
        }
        .confirmationDialog("Gruppe „\(g.name)“ verlassen?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Verlassen", role: .destructive) { Task { await model.leaveGroup(g.id) } }
        }
        .confirmationDialog(banTarget.map { String(localized: "\(groups.names[$0.key] ?? $0.name) sperren?") } ?? "", isPresented: Binding(
            get: { banTarget != nil }, set: { if !$0 { banTarget = nil } }
        ), titleVisibility: .visible) {
            Button("Sperren", role: .destructive) {
                if let t = banTarget { Task { await model.banGroupMember(g.id, t.key) } }
                banTarget = nil
            }
        } message: {
            Text("Die Person wird entfernt und kann der Gruppe auch über den Einladungslink nicht mehr beitreten. Die Sperre lässt sich später aufheben.\n\nDer Einladungslink wird dabei erneuert — sonst könnte die Person mit einem neuen Pseudonym wiederkommen.")
        }
        .sheet(isPresented: $showAdd) {
            AddGroupMembersView(group: g, existing: Set(groups.members.map(\.key)))
        }
        .groupMemberSheets($memberTarget) { dismiss() }
        .chatNotices()
    }

    // ---------------------------------------------------------------- Kopf, Beschreibung, Einstellungen

    private func header(_ g: GroupInfo) -> some View {
        Section {
            VStack(spacing: 10) {
                GroupInfoImages(group: g, avatar: groups.avatar, isAdmin: groups.isAdmin && g.active)
                HStack(spacing: 6) {
                    Text(g.name).font(.title2.bold()).multilineTextAlignment(.center)
                    if groups.isAdmin && g.active {
                        Button {
                            nameDraft = g.name
                            editingName = true
                        } label: { Image(systemName: "pencil") }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("Gruppennamen ändern")
                    }
                }
                Text(statusLine(g)).font(.subheadline).foregroundStyle(.secondary)
                if let anonymous = model.anonymousName(g.id) {
                    Label("Du bist hier anonym als „\(anonymous)“", systemImage: "lock")
                        .font(.footnote)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(Color.secondary.opacity(0.15)))
                        .accessibilityIdentifier("group.anonymousSelf")
                }
                CommunityGroupLink(group: g) { dismiss() }
                if groups.isAdmin && g.active {
                    GroupImageControls(group: g, hasAvatar: groups.avatar != nil)
                }
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            ChatInfoButtons(chat: g.id, direct: false, add: g.active && (groups.isAdmin || groups.isModerator) ? { showAdd = true } : nil) { dismiss() }
        }
    }

    private func statusLine(_ g: GroupInfo) -> String {
        if g.rejected { return String(localized: "Beitritt abgelehnt") }
        if g.placeholder { return String(localized: "Angefragt · wartet auf einen Admin") }
        if !g.active { return String(localized: "Du bist kein Mitglied mehr") }
        if groups.isAdmin { return String(localized: "Gruppe · Du bist Admin") }
        if groups.isModerator { return String(localized: "Gruppe · Du bist Moderator") }
        return String(localized: "Gruppe")
    }

    @ViewBuilder
    private func descriptionSection(_ g: GroupInfo) -> some View {
        let mayEdit = groups.isAdmin && g.active
        if g.description != nil || mayEdit {
            Section("Beschreibung") {
                if let text = g.description {
                    Text(text)
                }
                if mayEdit {
                    Button(g.description == nil ? "Gruppenbeschreibung hinzufügen" : "Beschreibung bearbeiten") {
                        descriptionDraft = g.description ?? ""
                        editingDescription = true
                    }
                }
            }
        }
    }

    private func settingsSection(_ g: GroupInfo) -> some View {
        Section {
            Toggle(isOn: Binding(get: { announcePending ?? g.announce }, set: { on in
                announcePending = on
                Task {
                    await model.setGroupAnnounce(g.id, on)
                    announcePending = nil
                }
            })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Nur Admins dürfen senden")
                    Text("Mitglieder können lesen, aber nicht schreiben").font(.caption).foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("group.announce")
            Picker("Nachrichten anpinnen", selection: Binding(get: { pinPending ?? g.pinAdminsOnly }, set: { on in
                pinPending = on
                Task {
                    await model.setGroupPinAdminsOnly(g.id, on)
                    pinPending = nil
                }
            })) {
                Text("Alle Mitglieder").tag(false)
                Text("Nur Admins").tag(true)
            }
            GroupCallsToggle(group: g)
        } header: {
            Text("Gruppeneinstellungen")
        } footer: {
            Text("Wer darf in dieser Gruppe Nachrichten anpinnen? Admins dürfen es immer.")
        }
    }

    private func settingsInfo(_ g: GroupInfo) -> some View {
        Section("Gruppeneinstellungen") {
            if g.announce { Label("Nur Admins können Nachrichten senden", systemImage: "megaphone") }
            if g.pinAdminsOnly { Label("Nur Admins dürfen Nachrichten anpinnen", systemImage: "pin") }
            if g.callsOff { GroupCallsOffInfo() }
        }
    }

    // ---------------------------------------------------------------- Mitglieder

    /// Mitglieder – ab 15 mit Suchfeld (Name, Kontaktname, Kennung; die Reihenfolge bleibt, Admins zuerst).
    @ViewBuilder
    private func memberList(_ g: GroupInfo) -> some View {
        if MemberSearch.shows(groups.members.count) {
            let contacts = Dictionary(model.chats.filter { $0.group == nil }.map { ($0.id, $0.contact) }, uniquingKeysWith: { a, _ in a })
            let shown = MemberSearch.filter(groups.members, query: memberQuery) { m in
                let c = m.anonymous ? nil : contacts[m.key]
                return [memberName(m, group: g), m.name, c?.name, c?.alias, m.anonymous ? "~" + String(m.key.prefix(8)) : m.key]
            }
            MemberSearchField(query: $memberQuery)
            if shown.isEmpty {
                Text("Keine Mitglieder gefunden").font(.subheadline).foregroundStyle(.secondary)
            }
            ForEach(shown) { member in memberRow(member, group: g) }
        } else {
            ForEach(groups.members) { member in memberRow(member, group: g) }
        }
    }

    /// In anonymen Gruppen ist man selbst das Pseudonym; Anonyme stehen mit ihrem Fantasienamen da (wie die App).
    private func memberName(_ member: GroupMemberInfo, group g: GroupInfo) -> String {
        if member.key == model.chatSelfKey(g.id) { return String(localized: "Du") }
        if member.anonymous { return member.name.isEmpty ? String(localized: "Anonym") : member.name }
        return groups.names[member.key] ?? member.name
    }

    private func memberRow(_ member: GroupMemberInfo, group g: GroupInfo) -> some View {
        let me = member.key == model.chatSelfKey(g.id)
        let name = memberName(member, group: g)
        return HStack(spacing: 12) {
            // Antippen: Kontakt-Info bzw. „Kontaktanfrage senden“ – nicht bei einem selbst und anonymen Mitgliedern.
            Button {
                memberTarget = GroupMemberTarget(key: member.key, group: g.id)
            } label: {
                HStack(spacing: 12) {
                    AvatarView(key: member.key, name: name, size: 36, online: !me && !member.anonymous && model.isOnline(member.key))
                    VStack(alignment: .leading, spacing: 1) {
                        Text(name).foregroundStyle(Color.primary)
                        if member.anonymous {
                            Text("Anonymes Mitglied · ~\(String(member.key.prefix(8)))").font(.caption).foregroundStyle(.secondary)
                        } else {
                            let about = me ? ProfileModel.shared.about : ProfileModel.shared.about(of: member.key)
                            if !about.isEmpty { Text(about).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // Nicht antippbar, aber nicht ausgegraut (wie bisher).
            .allowsHitTesting(!(me || member.anonymous))
            .accessibilityIdentifier("group.member")
            Spacer()
            if member.admin {
                RoleBadge(text: String(localized: "Admin"))
            } else if member.moderator {
                RoleBadge(text: String(localized: "Moderator"))
            }
            if member.anonymous { RoleBadge(text: String(localized: "Anonym")) }
            if !me && g.active && mayManage(member) {
                Menu {
                    memberActions(member, group: g)
                } label: {
                    Image(systemName: "ellipsis.circle").font(.title3)
                }
                .accessibilityLabel("Aktionen für \(name)")
            }
        }
        .contextMenu {
            if !me && g.active && mayManage(member) { memberActions(member, group: g) }
        }
    }

    /// Admins verwalten alle; Moderatoren nur normale Mitglieder (GroupModRules).
    private func mayManage(_ member: GroupMemberInfo) -> Bool {
        groups.isAdmin || (groups.isModerator && !member.admin && !member.moderator)
    }

    @ViewBuilder
    private func memberActions(_ member: GroupMemberInfo, group g: GroupInfo) -> some View {
        if !member.anonymous {
            Button { memberTarget = GroupMemberTarget(key: member.key, group: g.id) } label: {
                Label("Info anzeigen", systemImage: "info.circle")
            }
        }
        if groups.isAdmin {
            Button {
                Task {
                    await model.setGroupAdmin(g.id, member.key, !member.admin)
                    if !member.admin, !member.anonymous, g.signed, await model.messenger?.signsGroups(member.key) == false {
                        ChatManage.shared.show(String(localized: "Nutzt \(memberName(member, group: g)) noch eine ältere MeshUp-Version, nehmen die anderen Mitglieder Änderungen als Admin erst nach einem Update an."))
                    }
                }
            } label: {
                Label(member.admin ? "Als Admin entfernen" : "Zum Admin machen", systemImage: "star")
            }
            if g.signed && !member.admin {
                Button {
                    Task { await model.setGroupModerator(g.id, member.key, !member.moderator) }
                } label: {
                    Label(member.moderator ? "Als Moderator entfernen" : "Zum Moderator machen", systemImage: "shield")
                }
            }
        }
        Button(role: .destructive) {
            Task {
                await model.removeGroupMember(g.id, member.key)
                ChatManage.shared.show(String(localized: "\(memberName(member, group: g)) entfernt — kann über den Link wieder beitreten"))
            }
        } label: {
            Label("Entfernen", systemImage: "person.badge.minus")
        }
        Button(role: .destructive) { banTarget = member } label: {
            Label("Entfernen und sperren", systemImage: "hand.raised")
        }
    }
}

private struct RoleBadge: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.caption.bold())
            .foregroundStyle(.tint)
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .background(Capsule().stroke(.tint))
    }
}

/// Gruppenlink (wie GroupLinkScreen der App): QR-Code, teilen, kopieren, zurücksetzen (nur Admins). Moderatoren teilen ihren
/// eigenen Link – er nennt sie, sie nehmen die Anfragen an.
struct GroupLinkView: View {
    @Environment(AppModel.self) private var model
    let group: GroupInfo
    let isAdmin: Bool
    @State private var invite: GroupInvite?
    @State private var copied = false
    @State private var confirmReset = false

    var body: some View {
        let g = model.openGroup(group.id) ?? group
        Form {
            Section {
                if let invite {
                    let uri = invite.toUri()
                    QRCodeView(text: uri)
                        .accessibilityLabel("QR-Code des Gruppenlinks")
                        .frame(width: 220, height: 220)
                        .padding(12)
                        .background(.white, in: RoundedRectangle(cornerRadius: 16))
                        .frame(maxWidth: .infinity)
                        .listRowBackground(Color.clear)
                    ShareLink(item: String(localized: "Tritt meiner MeshUp-Gruppe „\(g.name)“ bei — auch anonym möglich:\n\(uri)")) {
                        Label("Gruppenlink teilen", systemImage: "square.and.arrow.up")
                    }
                    Button {
                        UIPasteboard.general.string = uri
                        copied = true
                    } label: {
                        Label(copied ? "Gruppenlink kopiert" : "Kopieren", systemImage: copied ? "checkmark" : "doc.on.doc")
                    }
                    if isAdmin {
                        Button(role: .destructive) { confirmReset = true } label: { Label("Zurücksetzen", systemImage: "arrow.counterclockwise") }
                    }
                } else {
                    ProgressView()
                }
            } footer: {
                Text("Wer diesen Link oder QR-Code hat, kann beitreten — auch anonym. Setze ihn zurück, um ihn ungültig zu machen.")
            }
        }
        .navigationTitle("Gruppenlink")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: g.inviteSecret) {
            copied = false
            invite = await model.groupInviteLink(g.id)
        }
        .confirmationDialog("Gruppenlink zurücksetzen?", isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Zurücksetzen", role: .destructive) { Task { await model.resetGroupInvite(g.id) } }
        } message: {
            Text("Der alte Link gilt danach nicht mehr.")
        }
    }
}

/// Mitglieder hinzufügen: Kontakte, die noch nicht in der Gruppe sind.
struct AddGroupMembersView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let group: GroupInfo
    let existing: Set<String>
    @State private var selected = Set<String>()

    var body: some View {
        let contacts = model.invitableContacts(excluding: existing)
        NavigationStack {
            List {
                if contacts.isEmpty {
                    Text("Keine (weiteren) Kontakte. Füge zuerst Kontakte per QR-Code, NFC oder Einladung hinzu.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                ForEach(contacts) { c in
                    ContactPickRow(contact: c, selected: selected.contains(c.key)) {
                        if selected.contains(c.key) { selected.remove(c.key) } else { selected.insert(c.key) }
                    }
                }
            }
            .navigationTitle("Mitglieder hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Hinzufügen") {
                        let keys = Array(selected)
                        Task {
                            await model.addGroupMembers(group.id, keys)
                            dismiss()
                        }
                    }
                    .disabled(selected.isEmpty)
                }
            }
        }
    }
}
