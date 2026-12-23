import MeshUpCore
import SwiftUI

/// Seite einer Community (CommunityScreen der App): Kopf (Bild antippen zeigt es groß), Ankündigungen, Gruppen (beitreten bzw.
/// öffnen, ab CommunityFilter.pageSearchMin Einträgen mit „Gruppen suchen“), Mitglieder (antippen: Nachricht bzw. Info), Einladen
/// und – für Admins – Gruppen hinzufügen, Bearbeiten und Löschen.
struct CommunityDetailView: View {
    @Environment(AppModel.self) private var app
    let id: String
    @State private var detail: CommunityModel.Detail?
    @State private var loaded = false
    @State private var editing = false
    @State private var creatingGroup = false
    @State private var addingGroup = false
    @State private var inviting = false
    @State private var confirmLeave = false
    @State private var confirmDelete = false
    @State private var unlinkTarget: CommunityGroupEntry?
    @State private var groupQuery = ""
    @State private var viewer: ViewedImage?
    @State private var memberTarget: CommunityMemberTarget?
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        Group {
            if let d = detail {
                content(d)
            } else if loaded {
                ContentUnavailableView("Diese Gruppe bzw. Community gibt es nicht mehr", systemImage: "person.3.sequence")
            } else {
                ProgressView()
            }
        }
        .navigationTitle(detail?.info.name ?? String(localized: "Community"))
        .navigationBarTitleDisplayMode(.inline)
        .task(id: model.revision) {
            detail = await model.detail(id)
            loaded = true
        }
    }

    private func content(_ d: CommunityModel.Detail) -> some View {
        let active = !d.info.dissolved
        // Suche über Ankündigungen und Gruppen erst ab einigen Einträgen (gefaltet wie im Reiter).
        let searchable = (d.info.announcement == nil ? 0 : 1) + d.groups.count >= CommunityFilter.pageSearchMin
        let q = searchable ? groupQuery : ""
        let groups = CommunityFilter.filterEntries(d.groups, query: q, title: groupTitle)
        let announcementShown = !CommunityFilter.filterEntries([String(localized: "Ankündigungen")], query: q) { $0 }.isEmpty
        return List {
            header(d)
            if !active {
                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Community wurde aufgelöst").font(.headline)
                        Text("Diese Community wurde aufgelöst. Ihre Gruppen bestehen als normale Gruppen weiter, die Ankündigungen sind beendet.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    Button("Aus der Liste entfernen") { Task { await model.dismiss(id) } }
                }
            }
            if searchable {
                Section {
                    InlineSearchField(prompt: "Gruppen suchen", text: $groupQuery, identifier: "community.groupSearch")
                    if groups.isEmpty && !announcementShown {
                        Text("Keine Gruppen gefunden").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
            if announcementShown { announcementSection(d) }
            if !groups.isEmpty || (d.isAdmin && active && q.isEmpty) { groupsSection(d, rows: groups, active: active) }
            if active && !d.members.isEmpty { membersSection(d) }
            if active && d.isAnnouncementAdmin { inviteSection(d) }
            if active {
                Section {
                    Button("Community verlassen", role: .destructive) { confirmLeave = true }
                    if d.isAdmin {
                        Button("Community löschen", role: .destructive) { confirmDelete = true }
                    }
                }
            }
        }
        .toolbar {
            if d.isAdmin && active {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Bearbeiten") { editing = true }
                        .accessibilityLabel("Community bearbeiten")
                }
            }
        }
        .sheet(isPresented: $editing) { CommunityEditView(info: d.info) }
        .imageViewer($viewer)
        .communityMemberActions($memberTarget)
        .sheet(isPresented: $creatingGroup) { CommunityNewGroupView(community: d.info) }
        .sheet(isPresented: $addingGroup) { CommunityAddGroupView(community: d.info, groups: d.linkable) }
        .sheet(isPresented: $inviting) { CommunityInviteContactsView(id: id) }
        .confirmationDialog("„\(d.info.name)“ verlassen?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Verlassen", role: .destructive) { Task { await model.leave(id, alsoGroups: false) } }
            let joined = d.groups.filter(\.joined).count
            if joined > 0 {
                Button(joined == 1 ? String(localized: "Auch ihre 1 Gruppe verlassen") : String(localized: "Auch ihre \(joined) Gruppen verlassen"),
                       role: .destructive) { Task { await model.leave(id, alsoGroups: true) } }
            }
        } message: {
            if d.isAdmin {
                Text("Du verlässt die Ankündigungen und siehst die Community nicht mehr. Bist du der letzte Admin, wird ein anderes Mitglied Admin.")
            } else {
                Text("Du verlässt die Ankündigungen und siehst die Community nicht mehr.")
            }
        }
        .alert("„\(d.info.name)“ löschen?", isPresented: $confirmDelete) {
            Button("Abbrechen", role: .cancel) {}
            Button("Löschen", role: .destructive) { Task { await model.dissolve(id) } }
        } message: {
            Text(dissolveText(d))
        }
        .confirmationDialog(unlinkTarget.map { String(localized: "„\($0.name)“ aus „\(d.info.name)“ entfernen?") } ?? "",
                            isPresented: Binding(get: { unlinkTarget != nil }, set: { if !$0 { unlinkTarget = nil } }),
                            titleVisibility: .visible) {
            Button("Entfernen", role: .destructive) {
                if let entry = unlinkTarget { Task { await model.unlinkGroup(id, entry) } }
                unlinkTarget = nil
            }
        } message: {
            Text("Die Gruppe bleibt bestehen, gehört aber nicht mehr zur Community. Ihre Mitglieder bleiben in der Gruppe.")
        }
    }

    // ---------------------------------------------------------------- Abschnitte

    /// Was beim Löschen passiert: Ankündigungen enden, die verknüpften Gruppen bleiben normale Gruppen.
    private func dissolveText(_ d: CommunityModel.Detail) -> String {
        var text = String(localized: "Die Community wird für alle Mitglieder aufgelöst. Das lässt sich nicht rückgängig machen.\n\n• Die Ankündigungen enden: Niemand kann dort mehr schreiben, der Verlauf bleibt.\n• Alle Mitglieder sehen „Community wurde aufgelöst“.")
        let groups = d.info.linked.count
        if groups == 1 {
            text += "\n" + String(localized: "• Die Gruppe bleibt als normale Gruppe mit ihren Mitgliedern und Nachrichten bestehen – sie gehört nur zu keiner Community mehr.")
        } else if groups > 1 {
            text += "\n" + String(localized: "• Die \(groups) Gruppen bleiben als normale Gruppen mit ihren Mitgliedern und Nachrichten bestehen – sie gehören nur zu keiner Community mehr.")
        }
        return text
    }

    private func header(_ d: CommunityModel.Detail) -> some View {
        Section {
            VStack(spacing: 8) {
                Button {
                    Task {
                        if let image = await model.avatar(d.info.id).flatMap(UIImage.init(data:)) { viewer = ViewedImage(image: image) }
                    }
                } label: {
                    CommunityImageView(source: .community(d.info.id), seed: d.info.id, hash: d.info.avatarHash, size: 88)
                }
                .buttonStyle(.plain)
                .disabled(d.info.avatarHash == nil)
                .accessibilityLabel("Bild ansehen")
                .accessibilityIdentifier("community.image")
                Text(d.info.name).font(.title2.bold()).multilineTextAlignment(.center)
                Text("Community · \(CommunityText.groups(d.info.linked.count))").font(.subheadline).foregroundStyle(.secondary)
                if let text = d.info.description {
                    Text(text).font(.callout).multilineTextAlignment(.center).padding(.top, 4)
                }
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear)
        }
    }

    @ViewBuilder
    private func announcementSection(_ d: CommunityModel.Detail) -> some View {
        if let a = d.info.announcement {
            Section {
                let local = d.announcement
                let joined = local.map { $0.version > 0 } ?? false
                Button {
                    model.openChat(a)
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "megaphone.fill")
                            .font(.system(size: 18))
                            .foregroundStyle(MeshTheme.onAccent)
                            .frame(width: 44, height: 44)
                            .background(RoundedRectangle(cornerRadius: 11, style: .continuous).fill(.tint))
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Ankündigungen").font(.headline).foregroundStyle(Color.primary)
                            Text(joined ? lastLine(a) : statusLine(local)).font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
                        }
                        Spacer()
                        if let unread = app.chats.first(where: { $0.id == a })?.unread, unread > 0 { UnreadBadge(count: unread) }
                    }
                }
                .disabled(local == nil)
            }
        }
    }

    private func groupsSection(_ d: CommunityModel.Detail, rows: [CommunityModel.GroupRow], active: Bool) -> some View {
        Section("Gruppen in dieser Community") {
            ForEach(rows) { row in
                groupRow(row, d: d, active: active)
                    .swipeActions {
                        if d.isAdmin && active {
                            Button("Aus der Community entfernen", role: .destructive) { unlinkTarget = row.entry }
                        }
                    }
                    .contextMenu {
                        if d.isAdmin && active {
                            Button(role: .destructive) { unlinkTarget = row.entry } label: {
                                Label("Aus der Community entfernen", systemImage: "minus.circle")
                            }
                        }
                    }
            }
            if d.isAdmin && active {
                Button { creatingGroup = true } label: {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Neue Gruppe erstellen")
                            Text("In dieser Community").font(.caption).foregroundStyle(Color.secondary)
                        }
                    } icon: { Image(systemName: "plus.circle") }
                }
                .accessibilityIdentifier("community.newGroup")
                Button { addingGroup = true } label: { Label("Vorhandene Gruppe hinzufügen", systemImage: "rectangle.stack.badge.plus") }
            }
        }
    }

    @ViewBuilder
    private func groupRow(_ row: CommunityModel.GroupRow, d: CommunityModel.Detail, active: Bool) -> some View {
        let label = HStack(spacing: 12) {
            if row.joined, let g = row.local {
                GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash, size: 44)
            } else {
                CommunityImageView(source: .groupThumb(d.info.id, row.entry.groupId), seed: row.entry.groupId, hash: row.entry.thumbHash, size: 44)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(groupTitle(row)).font(.headline).foregroundStyle(Color.primary).lineLimit(1)
                Text(groupLine(row)).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            if row.joined, let unread = app.chats.first(where: { $0.id == row.id })?.unread, unread > 0 { UnreadBadge(count: unread) }
        }
        if row.joined {
            Button { model.openChat(row.id) } label: { label }
        } else if row.requested {
            Button { model.openChat(row.id) } label: { label }
        } else {
            HStack {
                label
                if active && d.isMember {
                    Button("Beitreten") { Task { await model.joinGroup(d.info.id, row.entry) } }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .accessibilityIdentifier("community.group.join")
                }
            }
        }
    }

    /// Name einer Gruppe wie in der Zeile (beigetreten: wie hier gespeichert, sonst laut Community).
    private func groupTitle(_ row: CommunityModel.GroupRow) -> String {
        row.local.flatMap { row.joined ? $0.name : nil } ?? row.entry.name
    }

    private func groupLine(_ row: CommunityModel.GroupRow) -> String {
        if row.requested { return String(localized: "Angefragt · wartet auf einen Admin") }
        if !row.joined { return String(localized: "Nicht beigetreten") + " · " + CommunityText.members(row.entry.members) }
        let last = lastLine(row.id)
        return last.isEmpty ? CommunityText.members(row.entry.members) : last
    }

    private func statusLine(_ local: GroupInfo?) -> String {
        guard let local else { return String(localized: "Nicht beigetreten") }
        if local.rejected { return String(localized: "Beitritt abgelehnt") }
        if local.placeholder { return String(localized: "Angefragt · wartet auf einen Admin") }
        return String(localized: "Nicht beigetreten")
    }

    /// Letzte Nachricht eines Gruppenchats wie in der Chatliste; leer = keine.
    private func lastLine(_ chat: String) -> String {
        guard let summary = app.chats.first(where: { $0.id == chat }), let last = summary.last else {
            return String(localized: "Noch keine Nachrichten")
        }
        return GroupNoteText.preview(summary, last)
    }

    private func membersSection(_ d: CommunityModel.Detail) -> some View {
        Section {
            ForEach(d.members.prefix(5), id: \.key) { m in
                CommunityMemberButton(member: m, name: memberName(m, d)) { memberTarget = $0 }
            }
            NavigationLink(value: CommunityRoute.members(id)) { Text("Alle ansehen") }
        } header: {
            Text("Mitglieder (\(d.members.count))")
        }
    }

    private func inviteSection(_ d: CommunityModel.Detail) -> some View {
        Section("Mitglieder einladen") {
            Button { inviting = true } label: {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Kontakte einladen")
                        Text("Sie bekommen eine Einladung, die sie annehmen oder ablehnen können").font(.caption).foregroundStyle(Color.secondary)
                    }
                } icon: { Image(systemName: "person.badge.plus") }
            }
            .accessibilityIdentifier("community.invite")
            NavigationLink(value: CommunityRoute.link(id)) {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Einladungslink")
                        Text("Link oder QR-Code teilen").font(.caption).foregroundStyle(.secondary)
                    }
                } icon: { Image(systemName: "link") }
            }
            .accessibilityIdentifier("community.link")
        }
    }

    private func memberName(_ m: GroupMemberInfo, _ d: CommunityModel.Detail) -> String {
        if m.key == model.myKey { return String(localized: "Du") }
        return d.names[m.key] ?? (m.name.isEmpty ? app.name(of: m.key) : m.name)
    }
}

/// Zahl ungelesener Nachrichten.
private struct UnreadBadge: View {
    let count: Int

    var body: some View {
        Text("\(count)")
            .font(.caption.bold())
            .foregroundStyle(MeshTheme.onAccent)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(Capsule().fill(.tint))
    }
}

/// Ein Mitglied als Knopf: antippen öffnet „Nachricht an …“ / „Info anzeigen“ – nicht bei mir und anonymen Mitgliedern.
struct CommunityMemberButton: View {
    let member: GroupMemberInfo
    let name: String
    let tap: (CommunityMemberTarget) -> Void

    var body: some View {
        if CommunityMemberTarget.tappable(member) {
            Button { tap(CommunityMemberTarget(member: member, name: name)) } label: {
                CommunityMemberRow(member: member, name: name).foregroundStyle(Color.primary)
            }
            .accessibilityIdentifier("community.member")
        } else {
            CommunityMemberRow(member: member, name: name)
        }
    }
}

/// Ein Mitglied: Bild, Name, „Admin“.
struct CommunityMemberRow: View {
    let member: GroupMemberInfo
    let name: String

    var body: some View {
        HStack(spacing: 12) {
            AvatarView(key: member.key, name: name, size: 36)
            Text(name)
            Spacer()
            if member.admin {
                Text("Admin")
                    .font(.caption.bold())
                    .foregroundStyle(.tint)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 2)
                    .background(Capsule().stroke(.tint))
            }
        }
    }
}

// ---------------------------------------------------------------- Mitglieder

/// Alle Mitglieder (CommunityMembersScreen der App) mit Suche; Admins sehen Einladungen („Eingeladen“, „Abgelehnt“), machen
/// Mitglieder zu Admins und entfernen sie.
struct CommunityMembersView: View {
    @Environment(AppModel.self) private var app
    let id: String
    @State private var detail: CommunityModel.Detail?
    @State private var query = ""
    @State private var removeTarget: GroupMemberInfo?
    @State private var memberTarget: CommunityMemberTarget?
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        List {
            if let d = detail {
                let manage = d.isAnnouncementAdmin && !d.info.dissolved
                Section {
                    let shown = filtered(d)
                    if shown.isEmpty && !query.isEmpty {
                        Text("Keine Mitglieder gefunden").foregroundStyle(.secondary)
                    }
                    ForEach(shown, id: \.key) { m in
                        let name = memberName(m, d)
                        CommunityMemberButton(member: m, name: name) { memberTarget = $0 }
                            .contextMenu {
                                if manage && m.key != model.myKey && !m.anonymous {
                                    Button {
                                        Task { await model.setAdmin(id, key: m.key, name: name, on: !m.admin) }
                                    } label: {
                                        Label(m.admin ? "Als Admin entfernen" : "Zum Admin machen", systemImage: "star")
                                    }
                                }
                                if d.removable.contains(m.key) {
                                    Button(role: .destructive) { removeTarget = m } label: {
                                        Label("Aus Community entfernen", systemImage: "person.badge.minus")
                                    }
                                }
                            }
                    }
                } header: {
                    Text("Mitglieder (\(d.members.count))")
                } footer: {
                    if manage { Text("Admins der Community kannst du nicht entfernen – entziehe zuerst die Admin-Rechte.") }
                }
                if manage && !d.pending.isEmpty {
                    Section {
                        ForEach(d.pending) { invite in
                            HStack(spacing: 12) {
                                AvatarView(key: invite.peerKey, name: invite.peerName, size: 36)
                                Text(app.name(of: invite.peerKey))
                                Spacer()
                                Group {
                                    if invite.state == .declined { Text("Abgelehnt") } else { Text("Eingeladen") }
                                }
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            }
                            .swipeActions {
                                if invite.state == .declined {
                                    Button("Aus der Liste entfernen") { Task { await model.hideDeclined(id, key: invite.peerKey) } }
                                } else {
                                    Button("Einladung zurückziehen", role: .destructive) { Task { await model.revokeInvite(id, key: invite.peerKey) } }
                                }
                            }
                        }
                    } header: {
                        Text("Einladungen")
                    }
                }
            }
        }
        .searchable(text: $query, prompt: "Mitglieder suchen")
        .navigationTitle("Mitglieder")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: model.revision) { detail = await model.detail(id) }
        // Antippen: Nachricht, Info und – für Admins – dieselben Aktionen wie im Kontextmenü.
        .communityMemberActions($memberTarget) { t in
            if let d = detail, d.isAnnouncementAdmin && !d.info.dissolved {
                Button(t.member.admin ? "Als Admin entfernen" : "Zum Admin machen") {
                    Task { await model.setAdmin(id, key: t.member.key, name: t.name, on: !t.member.admin) }
                }
            }
            if detail?.removable.contains(t.member.key) == true {
                Button("Aus Community entfernen", role: .destructive) { removeTarget = t.member }
            }
        }
        .sheet(item: $removeTarget) { m in
            if let d = detail {
                CommunityRemoveMemberView(detail: d, member: m, name: memberName(m, d))
            }
        }
    }

    /// Suche wie in der App (CommunityMembers.search): jedes Wort im Namen, ohne Groß/Klein und Akzente.
    private func filtered(_ d: CommunityModel.Detail) -> [GroupMemberInfo] {
        CommunityMemberSearch.search(d.members, query: query) { memberName($0, d) }
    }

    private func memberName(_ m: GroupMemberInfo, _ d: CommunityModel.Detail) -> String {
        if m.key == model.myKey { return String(localized: "Du") }
        return d.names[m.key] ?? (m.name.isEmpty ? app.name(of: m.key) : m.name)
    }
}

/// Mitglied entfernen: auch aus den Gruppen der Community, in denen ich Admin bin, und auf Wunsch sperren.
struct CommunityRemoveMemberView: View {
    @Environment(\.dismiss) private var dismiss
    let detail: CommunityModel.Detail
    let member: GroupMemberInfo
    let name: String
    @State private var alsoGroups = true
    @State private var ban = false
    @State private var groups = 0

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("\(name) wird aus den Ankündigungen entfernt und sieht die Community nicht mehr – außer in einer ihrer Gruppen, in der \(name) bleibt.")
                        .font(.footnote)
                    if groups > 0 {
                        Toggle(groups == 1 ? String(localized: "Auch aus 1 Gruppe der Community entfernen")
                                           : String(localized: "Auch aus \(groups) Gruppen der Community entfernen"), isOn: $alsoGroups)
                    }
                    Toggle("Erneuten Beitritt sperren", isOn: $ban)
                }
            }
            .navigationTitle("\(name) aus „\(detail.info.name)“ entfernen?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .destructiveAction) {
                    Button("Entfernen", role: .destructive) {
                        let request = (id: detail.info.id, key: member.key, name: name, groups: alsoGroups && groups > 0, ban: ban)
                        dismiss()
                        Task {
                            await CommunityModel.shared.removeMember(request.id, key: request.key, name: request.name, alsoGroups: request.groups,
                                                                     ban: request.ban)
                        }
                    }
                }
            }
        }
        .presentationDetents([.medium])
        .task { groups = await CommunityModel.shared.removableGroups(detail.info.id, key: member.key) }
    }
}

/// Kontakte einladen: Auswahl aus den Kontakten, die weder Mitglied noch gesperrt noch eingeladen sind.
struct CommunityInviteContactsView: View {
    @Environment(\.dismiss) private var dismiss
    let id: String
    @State private var contacts: [Contact] = []
    @State private var selected = Set<String>()
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if loaded && contacts.isEmpty {
                        Text("Keine (weiteren) Kontakte. Füge zuerst Kontakte per QR-Code, NFC oder Einladung hinzu.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    ForEach(contacts) { c in
                        ContactPickRow(contact: c, selected: selected.contains(c.key)) {
                            if selected.contains(c.key) { selected.remove(c.key) } else { selected.insert(c.key) }
                        }
                    }
                } footer: {
                    Text("Sie bekommen eine Einladung, die sie annehmen oder ablehnen können")
                }
            }
            .navigationTitle("Kontakte einladen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Einladen") {
                        let keys = Array(selected)
                        dismiss()
                        Task { await CommunityModel.shared.invite(id, keys: keys) }
                    }
                    .disabled(selected.isEmpty)
                    .accessibilityIdentifier("community.invite.send")
                }
            }
            .task {
                contacts = await CommunityModel.shared.inviteCandidates(id)
                loaded = true
            }
        }
    }
}

// ---------------------------------------------------------------- Link

/// Einladungslink (nur Admins): QR-Code, teilen, kopieren, zurücksetzen.
struct CommunityLinkView: View {
    let id: String
    @State private var link: CommunityLink?
    @State private var loaded = false
    @State private var copied = false
    @State private var confirmReset = false
    private var model: CommunityModel { CommunityModel.shared }

    var body: some View {
        Form {
            Section {
                if let link {
                    let uri = link.toUri()
                    QRCodeView(text: uri)
                        .accessibilityLabel("QR-Code des Einladungslinks")
                        .frame(width: 220, height: 220)
                        .padding(12)
                        .background(.white, in: RoundedRectangle(cornerRadius: 16))
                        .frame(maxWidth: .infinity)
                        .listRowBackground(Color.clear)
                    ShareLink(item: link.invitationText()) {
                        Label("Einladungslink teilen", systemImage: "square.and.arrow.up")
                    }
                    Button {
                        UIPasteboard.general.string = uri
                        copied = true
                    } label: {
                        Label(copied ? "Einladungslink kopiert" : "Kopieren", systemImage: copied ? "checkmark" : "doc.on.doc")
                    }
                    Button(role: .destructive) { confirmReset = true } label: { Label("Zurücksetzen", systemImage: "arrow.counterclockwise") }
                } else if loaded {
                    Text("Einladungslink nicht verfügbar: \(String(localized: "Das dürfen nur Admins"))").foregroundStyle(.secondary)
                } else {
                    ProgressView()
                }
            } footer: {
                Text("Wer diesen Link hat, kann der Community (ihren Ankündigungen) beitreten. Du kannst ihn jederzeit zurücksetzen.")
            }
        }
        .navigationTitle("Einladungslink")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: model.revision) {
            let next = await model.link(id)
            if next != link { copied = false }
            link = next
            loaded = true
        }
        .confirmationDialog("Einladungslink zurücksetzen?", isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Zurücksetzen", role: .destructive) { Task { await model.resetLink(id) } }
        } message: {
            Text("Der alte Link gilt danach nicht mehr.")
        }
    }
}

// ---------------------------------------------------------------- Bearbeiten und Gruppen

/// Community bearbeiten: Bild, Name, Beschreibung.
struct CommunityEditView: View {
    @Environment(\.dismiss) private var dismiss
    let info: CommunityInfo
    @State private var name = ""
    @State private var description = ""
    /// Neues Bild bzw. .some(nil) = entfernen; nil = unverändert.
    @State private var newImage: Data??
    @State private var current: Data?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(spacing: 10) {
                        CommunityPhotoPreview(data: shown, size: 88)
                        HStack {
                            // Zuschneiden wie Gruppenbild und Banner (Views/GroupImageViews.swift).
                            CroppedPhotoPicker(aspect: 1, title: String(localized: "Bild zuschneiden"), circle: false) { cropped in
                                if let data = cropped.jpegData(compressionQuality: 0.9) { newImage = .some(data) }
                            } label: { Text("Bild ändern") }
                            if shown != nil {
                                Button("Bild entfernen", role: .destructive) { newImage = .some(nil) }
                            }
                        }
                        .buttonStyle(.bordered)
                        .font(.footnote)
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section {
                    TextField("Name der Community", text: $name)
                    TextField("Beschreibung", text: $description, prompt: Text("Worum geht es in dieser Community?"), axis: .vertical)
                        .lineLimit(1...4)
                }
            }
            .navigationTitle("Community bearbeiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") {
                        let change = (id: info.id, name: name, description: description, image: newImage)
                        dismiss()
                        Task { await CommunityModel.shared.update(change.id, name: change.name, description: change.description, photo: change.image) }
                    }
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .onAppear {
                name = info.name
                description = info.description ?? ""
            }
            .task { if info.avatarHash != nil { current = await CommunityModel.shared.avatar(info.id) } }
        }
    }

    private var shown: Data? {
        if case .some(let image) = newImage { return image }
        return current
    }
}

/// Neue Gruppe in der Community: Name und Mitglieder aus den Kontakten; sie kommen auch in die Ankündigungen.
struct CommunityNewGroupView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let community: CommunityInfo
    @State private var name = ""
    @State private var selected = Set<String>()
    @State private var busy = false

    var body: some View {
        let contacts = app.invitableContacts()
        NavigationStack {
            Form {
                Section {
                    TextField("Name der Gruppe", text: $name)
                        .accessibilityIdentifier("community.group.name")
                } footer: {
                    Text("In „\(community.name)“")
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
                    if !contacts.isEmpty { Text("\(selected.count) von \(contacts.count) ausgewählt") }
                }
            }
            .navigationTitle("Neue Gruppe")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Gruppe erstellen") {
                        busy = true
                        Task {
                            _ = await CommunityModel.shared.createGroup(community.id, name: name, members: Array(selected))
                            busy = false
                            dismiss()
                        }
                    }
                    .disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("community.group.create")
                }
            }
        }
    }
}

/// Vorhandene Gruppe hinzufügen: eigene Gruppen, in denen ich Admin bin und die zu keiner Community gehören.
struct CommunityAddGroupView: View {
    @Environment(\.dismiss) private var dismiss
    let community: CommunityInfo
    let groups: [GroupInfo]
    @State private var target: GroupInfo?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if groups.isEmpty {
                        Text("Keine Gruppen zum Hinzufügen").foregroundStyle(.secondary)
                    }
                    ForEach(groups) { g in
                        Button { target = g } label: {
                            HStack(spacing: 12) {
                                GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash, size: 40)
                                Text(g.name).foregroundStyle(Color.primary)
                            }
                        }
                    }
                } footer: {
                    Text("Gruppen, in denen du Admin bist und die noch zu keiner Community gehören.")
                }
            }
            .navigationTitle("Vorhandene Gruppe hinzufügen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
            }
            .confirmationDialog(target.map { String(localized: "„\($0.name)“ zu „\(community.name)“ hinzufügen?") } ?? "",
                                isPresented: Binding(get: { target != nil }, set: { if !$0 { target = nil } }),
                                titleVisibility: .visible) {
                Button("Hinzufügen") {
                    if let g = target {
                        let id = community.id
                        dismiss()
                        Task { await CommunityModel.shared.linkGroup(id, g) }
                    }
                    target = nil
                }
            } message: {
                Text("Alle Mitglieder der Gruppe sehen dann die Community und ihre Ankündigungen.")
            }
        }
    }
}
