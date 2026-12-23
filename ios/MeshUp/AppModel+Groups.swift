import Foundation
import MeshUpCore
import Observation
import UIKit

/// Zustand der offenen Gruppe für die Oberfläche (Gruppeninfo, Absendernamen, Rechte) und ein Einladungslink, der auf
/// Bestätigung wartet. Gehört zum [AppModel] (AppModel.groups); geladen wird in [AppModel.refreshOpenGroup].
@MainActor
@Observable
final class GroupUIState {
    /// Offene Gruppe (nil = der offene Chat ist keine Gruppe).
    var info: GroupInfo?
    var members: [GroupMemberInfo] = []
    var bans: [GroupMemberInfo] = []
    var avatar: Data?
    var isAdmin = false
    var isModerator = false
    var mayPost = false
    var mayPin = false
    /// Anzeigenamen der Mitglieder und früherer Absender (Schlüssel → Name).
    var names: [String: String] = [:]
    /// Fantasiename, wenn man in der offenen Gruppe anonym ist (Pseudonym); nil = mit der eigenen Identität.
    var anonymousName: String?
    /// Gruppenlink aus einem Link (meshup://join?…) – wartet auf Bestätigung.
    var incomingInvite: GroupInvite?

    func reset() {
        info = nil
        members = []
        bans = []
        avatar = nil
        isAdmin = false
        isModerator = false
        mayPost = false
        mayPin = false
        names = [:]
        anonymousName = nil
    }
}

/// Gruppen in der Oberfläche: Anlegen, Beitreten, Verwalten – dünne Hüllen um den Kern (Messenger+GroupActions).
extension AppModel {
    /// Offene Gruppe, falls der offene Chat [chat] eine ist.
    func openGroup(_ chat: String) -> GroupInfo? {
        groups.info?.id == chat ? groups.info : nil
    }

    /// Lädt die Gruppe des offenen Chats neu (aus refreshOpenChat).
    func refreshOpenGroup() async {
        guard let m = messenger, let chat = openChat else { return groups.reset() }
        guard m.isGroupChat(chat), let g = await m.group(chat) else {
            // Netz-Chats: Absendernamen aus Mitgliedern und Kontakten im Netz (Networks/NetChatViews.swift).
            let names = chat.isNetChat ? await m.netNames(chat) : [:]
            guard chat == openChat else { return }
            if groups.info != nil { groups.reset() }
            if groups.names != names { groups.names = names }
            return
        }
        let members = await m.groupMembers(chat)
        let names = await m.memberNames(Set(members.map(\.key) + messages.compactMap(\.sender)), in: chat)
        let bans = await m.groupBans(chat), avatar = await m.groupAvatar(chat)
        let isAdmin = await m.isGroupAdmin(chat), isModerator = await m.isGroupModerator(chat)
        let mayPost = await m.mayPostInGroup(chat), mayPin = await m.mayPinInGroup(chat)
        // Inzwischen ein anderer Chat offen: nicht dessen Namen und Rechte überschreiben.
        guard chat == openChat else { return }
        // In anonymen Gruppen ist man selbst das Pseudonym.
        let me = g.selfKey ?? myKey
        groups.info = g
        groups.members = members.sorted { a, b in
            if (a.key == me) != (b.key == me) { return a.key == me }
            if a.admin != b.admin { return a.admin }
            if a.moderator != b.moderator { return a.moderator }
            return (names[a.key] ?? "").localizedCaseInsensitiveCompare(names[b.key] ?? "") == .orderedAscending
        }
        groups.bans = bans
        groups.avatar = avatar
        groups.isAdmin = isAdmin
        groups.isModerator = isModerator
        groups.mayPost = mayPost
        groups.mayPin = mayPin
        groups.names = names
        groups.anonymousName = m.anonymousName(chat)
    }

    /// Eigener Schlüssel im Chat [chat]: in der offenen anonymen Gruppe das Pseudonym (eigene Stimmen, Reaktionen, Erwähnungen),
    /// sonst die eigene Identität.
    func chatSelfKey(_ chat: String) -> String { openGroup(chat)?.selfKey ?? myKey }

    /// „Du bist hier anonym als …“ über dem Verlauf der offenen Gruppe [chat]; nil = nicht anonym.
    func anonymousName(_ chat: String) -> String? { openGroup(chat) == nil ? nil : groups.anonymousName }

    /// Absender einer Nachricht in der offenen Gruppe.
    func senderName(_ m: ChatMessage) -> String {
        if m.outgoing { return String(localized: "Du") }
        guard let key = m.sender else { return name(of: m.chat) }
        return groups.names[key] ?? name(of: key)
    }

    func groupAvatar(_ id: String) async -> Data? { await messenger?.groupAvatar(id) }

    /// Fremde Nachricht für alle löschen? Admins jede, Moderatoren die normaler Mitglieder (wie Messenger.mayModerateDelete).
    func mayModerateDelete(_ m: ChatMessage) -> Bool {
        guard let g = openGroup(m.chat), g.active, !m.outgoing, !m.deleted, m.kind != .system else { return false }
        if groups.isAdmin { return true }
        guard groups.isModerator else { return false }
        return !groups.members.contains { $0.key == m.sender && ($0.admin || $0.moderator) }
    }

    /// Hinweis statt Eingabezeile, wenn man in der offenen Gruppe nicht schreiben kann; nil = schreiben erlaubt.
    func groupComposerNotice(_ chat: String) -> String? {
        if chat.isNetChat { return NetworksModel.shared.composerNotice(chat) }
        guard let g = openGroup(chat) else { return nil }
        if g.rejected { return String(localized: "Dein Beitritt wurde abgelehnt. Bitte um einen neuen Einladungslink.") }
        if g.placeholder { return String(localized: "Beitrittsanfrage gesendet — du wirst aufgenommen, sobald ein Admin erreichbar ist.") }
        if let notice = CommunityModel.shared.composerNotice(g) { return notice }
        if !g.active { return String(localized: "Du kannst keine Nachrichten senden, weil du kein Mitglied dieser Gruppe mehr bist.") }
        if !groups.mayPost {
            return groups.members.contains { $0.moderator && !$0.admin } ? String(localized: "Nur Admins und Moderatoren können Nachrichten senden")
                : String(localized: "Nur Admins können Nachrichten senden")
        }
        return nil
    }

    /// Hinweis an Stelle der Eingabe im offenen Chat (BottomNotice der App); nil = schreiben erlaubt. Blockierte lassen sich gleich dort
    /// freigeben.
    func chatNotice(_ chat: String, inThread: Bool = false) -> ChatNotice? {
        if BroadcastRules.isListId(chat) { return nil }
        if chat.isNetChat { return NetworksModel.shared.chatNotice(chat, inThread: inThread) }
        guard let g = openGroup(chat) else {
            guard openChat == chat, openContact?.blocked == true else { return nil }
            return ChatNotice(text: String(localized: "Du hast diesen Kontakt blockiert. Tippe zum Freigeben."), symbol: "hand.raised") {
                Task { await self.unblock(chat) }
            }
        }
        guard let text = groupComposerNotice(chat) else { return nil }
        return ChatNotice(text: text, symbol: g.active ? "megaphone" : (g.placeholder && !g.rejected ? "hourglass" : "person.slash"))
    }

    /// Untertitel im Chatkopf: „Community · Name“ bei Gruppen einer Community, sonst Mitglieder, eigene zuletzt („Anna, Bea, Du“).
    func groupSubtitle(_ chat: String) -> String {
        guard let g = openGroup(chat) else { return "" }
        if let hint = CommunityModel.shared.headerHint(g) { return hint }
        let me = g.selfKey ?? myKey
        let others = groups.members.filter { $0.key != me }.map { groups.names[$0.key] ?? $0.name }
        let mine = groups.members.contains { $0.key == me } ? [String(localized: "Du")] : []
        return (others + mine).joined(separator: ", ")
    }

    // ---------------------------------------------------------------- Anlegen und Beitreten

    /// Neue Gruppe mit den Kontakten [members]; liefert ihre ID.
    func createGroup(name: String, members: [String], description: String, announce: Bool) async -> String? {
        guard let m = messenger else { return nil }
        let id = try? await m.createGroup(name: name, members: members, description: description, announce: announce)
        await refresh()
        return id
    }

    /// Gespeicherte Kontakte, die man einladen kann (ohne die schon in der Gruppe).
    func invitableContacts(excluding: Set<String> = []) -> [Contact] {
        chats.filter { $0.group == nil && $0.contact.saved && !$0.contact.blocked && !excluding.contains($0.contact.key) }
            .map(\.contact)
            .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    /// Gruppenlink aus Text (Link, QR-Code, Zwischenablage).
    func groupInvite(from text: String) -> GroupInvite? { GroupInvite.find(text) }

    func joinConflicts(_ invite: GroupInvite) async -> Bool { await messenger?.groupJoinConflicts(invite) ?? false }

    /// Eigener Profilname (Vorschlag beim Beitritt) – auch, solange [myName] noch nicht geladen ist.
    func profileName() async -> String {
        guard myName.isEmpty, let m = messenger else { return myName }
        return await m.profileName
    }

    /// Beitrittsanfrage an den Admin bzw. Moderator aus dem Link unter dem Namen [name] – [anonymous] mit eigenem Pseudonym nur
    /// für diese Gruppe (ChatRepository.joinGroup der App); liefert die Gruppe.
    func join(_ invite: GroupInvite, name: String, anonymous: Bool) async throws -> String {
        guard let m = messenger else { throw CancellationError() }
        // Eigener Link – auch der, den man als anonymer Admin bzw. Moderator unter dem Pseudonym teilt.
        guard invite.adminKey != myKey, invite.adminKey != m.chatSelfKey(invite.groupId) else { throw GroupJoinError.ownLink }
        let id = try await m.joinGroup(invite, name: name, anonymous: anonymous)
        await refresh()
        return id
    }

    enum GroupJoinError: LocalizedError {
        case ownLink
        var errorDescription: String? { String(localized: "Das ist dein eigener Gruppenlink.") }
    }

    // ---------------------------------------------------------------- Verwalten

    func renameGroup(_ id: String, _ name: String) async { await groupAction { await $0.renameGroup(id, name: name) } }
    func setGroupDescription(_ id: String, _ text: String) async { await groupAction { await $0.setGroupDescription(id, text) } }
    func setGroupAnnounce(_ id: String, _ on: Bool) async { await groupAction { await $0.setGroupAnnounce(id, on) } }
    func setGroupPinAdminsOnly(_ id: String, _ on: Bool) async { await groupAction { await $0.setGroupPinAdminsOnly(id, on) } }
    func addGroupMembers(_ id: String, _ keys: [String]) async { 
        // In die Ankündigungsgruppe einer Community kommt man nur auf Einladung (CommunityInvites.addOrInvite der App).
        var invited = false
        await groupAction { invited = await $0.addOrInvite(id, keys: keys) != nil }
        if invited { ChatManage.shared.show(keys.count == 1 ? String(localized: "1 Einladung gesendet") : String(localized: "\(keys.count) Einladungen gesendet")) }
    }
    func removeGroupMember(_ id: String, _ key: String) async { await groupAction { await $0.removeGroupMember(id, key: key) } }
    func banGroupMember(_ id: String, _ key: String) async { await groupAction { await $0.banGroupMember(id, key: key) } }
    func unbanGroupMember(_ id: String, _ key: String) async { await groupAction { await $0.unbanGroupMember(id, key: key) } }
    func setGroupAdmin(_ id: String, _ key: String, _ on: Bool) async { await groupAction { await $0.setGroupAdmin(id, key: key, admin: on) } }
    func setGroupModerator(_ id: String, _ key: String, _ on: Bool) async { await groupAction { await $0.setGroupModerator(id, key: key, on: on) } }
    func resetGroupInvite(_ id: String) async { await groupAction { await $0.resetGroupInvite(id) } }

    /// Gruppenbild aus einem Foto: mittig quadratisch, 384 px, JPEG bis 56 KiB (MediaFiles.encodeAvatar der App); nil entfernt es.
    func setGroupAvatar(_ id: String, photo: Data?) async {
        var jpeg: Data?
        if let photo {
            guard let encoded = await Task.detached(operation: { GroupAvatarEncoder.encode(photo) }).value else { return }
            jpeg = encoded
        }
        await groupAction { await $0.setGroupAvatar(id, jpeg) }
    }

    func groupInviteLink(_ id: String) async -> GroupInvite? { await messenger?.groupInvite(id) }

    func leaveGroup(_ id: String) async { await groupAction { try? await $0.leaveGroup(id) } }

    func deleteGroup(_ id: String) async { await groupAction { await $0.deleteGroup(id) } }

    /// Fremde Nachricht als Admin bzw. Moderator für alle löschen.
    func moderateDelete(_ m: ChatMessage) async { await groupAction { _ = try? await $0.moderateDelete([m.id], in: m.chat) } }

    private func groupAction(_ action: (Messenger) async -> Void) async {
        guard let m = messenger else { return }
        await action(m)
        await refresh()
    }
}

/// Hinweis statt der Eingabe; mit [action] antippbar.
struct ChatNotice {
    var text: String
    var symbol: String?
    var action: (() -> Void)?
}

/// Gruppenbild wie das Profilbild der App: quadratisch, 384 px, JPEG ab Qualität 0,88 in Schritten bis 56 KiB.
enum GroupAvatarEncoder {
    static let side: CGFloat = 384
    static let maxBytes = 56 * 1024

    static func encode(_ data: Data) -> Data? {
        guard let source = UIImage(data: data), source.size.width > 0, source.size.height > 0 else { return nil }
        let crop = min(source.size.width, source.size.height)
        let scale = side / crop
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            let size = CGSize(width: source.size.width * scale, height: source.size.height * scale)
            source.draw(in: CGRect(x: (side - size.width) / 2, y: (side - size.height) / 2, width: size.width, height: size.height))
        }
        var quality: CGFloat = 0.88
        while true {
            guard let jpeg = image.jpegData(compressionQuality: quality) else { return nil }
            if jpeg.count <= maxBytes { return jpeg }
            if quality <= 0.4 { return nil }
            quality -= 0.08
        }
    }
}
