import MeshUpCore
import SwiftUI

/// Kontaktinfo wie ContactInfoScreen der App: Geräte des Kontakts (laut geprüfter Geräteliste), gemeinsame Gruppen mit
/// „Gruppe mit … erstellen“ und „Zu Gruppen hinzufügen“, „Chat leeren“, blockieren bzw. freigeben, „Kontakt löschen“ und im Menü
/// „Namen ändern“. Eine gemeinsame Gruppe antippen öffnet hier ihren Chat (die Gruppeninfo gibt es nur am offenen Chat).
@MainActor
@Observable
final class ContactInfoExtras {
    var contact: Contact?
    var devices: [ListedDevice] = []
    var groups: [GroupInfo] = []
    var adminGroups: [GroupInfo] = []
    var hasChat = false
    var renaming = false
    var aliasDraft = ""
    var confirmBlock = false
    var newGroup = false
    var addToGroup = false

    /// Gruppen, in denen man Admin ist und der Kontakt noch fehlt.
    var candidates: [GroupInfo] { adminGroups.filter { g in !groups.contains { $0.id == g.id } } }

    func load(_ key: String) async {
        guard let m = AppModel.shared.messenger, key.isMeshKey, key != AppModel.shared.myKey else { return }
        contact = await m.contact(key)
        devices = await m.contactDevices(key)
        groups = await m.commonGroups(with: key)
        adminGroups = await m.adminGroups()
        hasChat = AppModel.shared.chats.contains { $0.id == key }
    }

    func rename(_ key: String) async {
        await AppModel.shared.messenger?.renameContact(key, alias: aliasDraft)
        await AppModel.shared.refresh()
        await load(key)
    }

    func setBlocked(_ key: String, _ on: Bool) async {
        await AppModel.shared.messenger?.setBlocked(key, on)
        await AppModel.shared.refresh()
        await load(key)
    }

    func deleteContact(_ key: String) async {
        await AppModel.shared.messenger?.deleteContact(key)
        await AppModel.shared.refresh()
        await load(key)
    }

    func add(_ key: String, name: String, to g: GroupInfo) async {
        let invited = await AppModel.shared.messenger?.addOrInvite(g.id, keys: [key])
        ChatManage.shared.show(invited != nil ? String(localized: "Einladung an \(name) gesendet")
                                              : String(localized: "\(name) zu „\(g.name)“ hinzugefügt"))
        await AppModel.shared.refresh()
        await load(key)
    }

    /// Geräte kurz (DeviceTexts.summary der App): „2 Handys, 1 Computer“.
    static func summary(_ devices: [ListedDevice]) -> String {
        let tablets = devices.filter { $0.kind == 2 }.count
        let computers = devices.filter(\.desktop).count
        let phones = devices.count - tablets - computers
        var parts = [String]()
        if phones > 0 { parts.append(phones == 1 ? String(localized: "1 Handy") : String(localized: "\(phones) Handys")) }
        if tablets > 0 { parts.append(tablets == 1 ? String(localized: "1 Tablet") : String(localized: "\(tablets) Tablets")) }
        if computers > 0 { parts.append(String(localized: "\(computers) Computer")) }
        return parts.joined(separator: ", ")
    }

    /// Kopf der gemeinsamen Gruppen (contacts_common_groups).
    static func groupsTitle(_ count: Int) -> String {
        switch count {
        case 0: String(localized: "Keine gemeinsamen Gruppen")
        case 1: String(localized: "1 gemeinsame Gruppe")
        default: String(localized: "\(count) gemeinsame Gruppen")
        }
    }
}

/// Die zusätzlichen Abschnitte der Kontaktinfo (in deren Liste).
struct ContactInfoSections: View {
    @Environment(\.dismiss) private var dismiss
    let key: String
    let name: String
    let extras: ContactInfoExtras

    var body: some View {
        if key.isMeshKey && key != AppModel.shared.myKey {
            if !extras.devices.isEmpty {
                Section {
                    LabeledContent {
                        Text(ContactInfoExtras.summary(extras.devices))
                    } label: {
                        Label("Geräte", systemImage: "laptopcomputer.and.iphone")
                    }
                    .accessibilityIdentifier("contact.devices")
                }
            }
            Section {
                Button { extras.newGroup = true } label: {
                    Label("Gruppe mit \(name) erstellen", systemImage: "person.3")
                }
                .accessibilityIdentifier("contact.newGroup")
                if !extras.candidates.isEmpty {
                    Button { extras.addToGroup = true } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Label("Zu Gruppen hinzufügen", systemImage: "person.2.badge.plus")
                            Text("Füge diesen Kontakt Gruppen hinzu, in denen du Admin bist.").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .accessibilityIdentifier("contact.addToGroups")
                }
                ForEach(extras.groups) { g in
                    Button { open(g.id) } label: {
                        HStack(spacing: 12) {
                            GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash, size: 36)
                            Text(g.name.isEmpty ? String(localized: "Gruppe") : g.name).foregroundStyle(.primary).lineLimit(1)
                        }
                    }
                    .accessibilityIdentifier("contact.group")
                }
            } header: {
                Text(ContactInfoExtras.groupsTitle(extras.groups.count))
            }
            if let c = extras.contact {
                Section {
                    if extras.hasChat { ClearChatButton(chat: key) }
                    Button(role: .destructive) {
                        if c.blocked { Task { await extras.setBlocked(key, false) } } else { extras.confirmBlock = true }
                    } label: {
                        Label(c.blocked ? "\(name) freigeben" : "\(name) blockieren", systemImage: "hand.raised")
                    }
                    .accessibilityIdentifier("contact.block")
                    if c.saved {
                        Button(role: .destructive) { Task { await extras.deleteContact(key) } } label: {
                            Label("Kontakt löschen", systemImage: "person.badge.minus")
                        }
                        .accessibilityIdentifier("contact.delete")
                    }
                }
            }
        }
    }

    /// Chat der Gruppe öffnen: erst dieses Blatt schließen, dann wechselt die Chatliste (AppModel.pendingChat).
    private func open(_ group: String) {
        dismiss()
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            AppModel.shared.pendingChat = group
        }
    }
}

extension View {
    /// Menü „Namen ändern“, Dialoge und Blätter der Kontaktinfo; [close] schließt die Kontaktinfo.
    func contactInfoExtras(key: String, name: String, extras: ContactInfoExtras, close: @escaping () -> Void) -> some View {
        modifier(ContactInfoExtrasModifier(key: key, name: name, extras: extras, close: close))
    }
}

private struct ContactInfoExtrasModifier: ViewModifier {
    @Environment(AppModel.self) private var model
    let key: String
    let name: String
    @Bindable var extras: ContactInfoExtras
    let close: () -> Void

    func body(content: Content) -> some View {
        content
            .toolbar {
                if extras.contact?.saved == true {
                    ToolbarItem(placement: .topBarLeading) {
                        Menu {
                            Button {
                                extras.aliasDraft = extras.contact?.alias ?? extras.contact?.name ?? ""
                                extras.renaming = true
                            } label: { Label("Namen ändern", systemImage: "pencil") }
                            .accessibilityIdentifier("contact.rename")
                        } label: {
                            Image(systemName: "ellipsis.circle")
                        }
                        .accessibilityLabel("Menü")
                        .accessibilityIdentifier("contact.menu")
                    }
                }
            }
            .task(id: model.chats.count) { await extras.load(key) }
            .alert("Namen ändern", isPresented: $extras.renaming) {
                TextField("Name", text: Binding(get: { extras.aliasDraft }, set: { extras.aliasDraft = String($0.prefix(64)) }))
                    .accessibilityIdentifier("contact.renameField")
                Button("Abbrechen", role: .cancel) {}
                Button("Speichern") { Task { await extras.rename(key) } }
            } message: {
                Text("Nur für dich sichtbar.")
            }
            .alert("\(name) blockieren?", isPresented: $extras.confirmBlock) {
                Button("Abbrechen", role: .cancel) {}
                Button("Blockieren", role: .destructive) { Task { await extras.setBlocked(key, true) } }
            } message: {
                Text("Blockierte Kontakte können dich nicht mehr anrufen oder dir Nachrichten senden. Nachrichten für andere leitet dein Gerät weiterhin weiter.")
            }
            .confirmationDialog("Zu Gruppe hinzufügen", isPresented: $extras.addToGroup, titleVisibility: .visible) {
                ForEach(extras.candidates) { g in
                    Button(g.name.isEmpty ? String(localized: "Gruppe") : g.name) { Task { await extras.add(key, name: name, to: g) } }
                }
                Button("Abbrechen", role: .cancel) {}
            }
            .sheet(isPresented: $extras.newGroup) {
                NewGroupView(done: { id in
                    extras.newGroup = false
                    guard let id else { return }
                    close()
                    Task {
                        try? await Task.sleep(for: .milliseconds(450))
                        AppModel.shared.pendingChat = id
                    }
                }, join: { invite in
                    extras.newGroup = false
                    model.groups.incomingInvite = invite
                }, preselected: [key])
            }
            .clearChatConfirmation(key)
            .chatNotices()
    }
}
