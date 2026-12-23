import MeshUpCore
import Observation
import UIKit

/// Communitys für die Oberfläche (CommunitiesViewModel der App): Liste, eingehende Einladungen und ein Community-Link, der auf
/// Bestätigung wartet. Lädt nach, wenn der Kern Communitys oder eine ihrer Gruppen meldet (AppModel → [changed]); die Aktionen
/// gehen an den Kern (MeshUpCore/Community/).
@MainActor
@Observable
final class CommunityModel {
    static let shared = CommunityModel()

    private(set) var communities: [CommunityInfo] = []
    /// Eingehende Einladungen oben im Reiter (offen bzw. angenommen, Beitritt läuft).
    private(set) var invites: [CommunityInviteInfo] = []
    /// Zählt jedes Nachladen – offene Detailansichten laden daran neu.
    private(set) var revision = 0
    /// Navigation im Reiter.
    var path: [CommunityRoute] = []
    /// Community-Link aus einem Link (meshup://community?…) – wartet auf Bestätigung.
    var incomingLink: CommunityLink?
    /// Kurzer Hinweis unten im Reiter (wie die Snackbar der App).
    var notice: String?

    /// Gruppen, die zu einer Community gehören – ihre Ereignisse laden die Liste neu.
    private var groupIds: Set<String> = []
    /// Community jeder Gruppe auf dem Gerät (Hinweis im Chatkopf und in der Gruppeninfo).
    private(set) var groupCommunities: [String: CommunityInfo] = [:]

    private var messenger: Messenger? { AppModel.shared.messenger }
    var myKey: String { AppModel.shared.myKey }

    /// Offene Einladungen – Zahl am Reiter.
    var openInvites: Int { invites.filter { $0.state == .open }.count }

    /// Meldung aus dem Kern: Communitys, eine ihrer Gruppen oder „alles“.
    /// [chats]: nur diese haben sich geändert; nil = alles.
    func changed(_ chats: Set<String>?) async {
        guard let chats else { return await refresh() }
        if chats.contains(Messenger.communityEventChat) || !groupIds.isDisjoint(with: chats) { await refresh() }
    }

    func refresh() async {
        guard let m = messenger else { return }
        communities = await m.communities()
        invites = await m.communityInvitesShown()
        groupCommunities = await m.groupCommunities()
        var ids = Set(groupCommunities.keys)
        for c in communities { ids.formUnion(c.groups.map(\.groupId)) }
        for i in invites { if let a = i.announcement { ids.insert(a) } }
        groupIds = ids
        revision += 1
        await SocialNotifications.removeStaleInvites(open: Set(invites.filter { $0.state == .open }.map(\.id)))
    }

    /// Link aus onOpenURL: zum Reiter wechseln und dort bestätigen lassen.
    func open(_ link: CommunityLink) {
        incomingLink = link
        StatusModel.shared.tab = .communities
    }

    /// Chat einer Gruppe öffnen (Reiter „Chats“, wie „Chat öffnen“ im Statusbetrachter).
    func openChat(_ groupId: String) {
        AppModel.shared.pendingChat = groupId
    }

    func show(_ text: String) {
        notice = text
    }

    /// Seite einer Community im Reiter „Communitys“ öffnen (aus der Gruppeninfo, einer Mitteilung).
    func openCommunity(_ id: String) {
        path = [.community(id)]
        StatusModel.shared.tab = .communities
    }

    // ---------------------------------------------------------------- Gruppen einer Community

    /// Untertitel im Chatkopf einer Gruppe der Community: „Community · Name“, bei der beendeten Ankündigungsgruppe einer
    /// aufgelösten Community „Community aufgelöst“ (chat_header_dissolved der App); nil = keine Community.
    func headerHint(_ group: GroupInfo) -> String? {
        guard let c = groupCommunities[group.id] else { return nil }
        if c.dissolved { return group.active ? nil : String(localized: "Community aufgelöst") }
        return String(localized: "Community · \(c.name)")
    }

    /// Hinweis statt Eingabezeile in der beendeten Ankündigungsgruppe einer aufgelösten Community (statt „kein Mitglied mehr“).
    func composerNotice(_ group: GroupInfo) -> String? {
        guard !group.active, let c = groupCommunities[group.id], c.dissolved, c.announcement == group.id else { return nil }
        return String(localized: "Die Community wurde aufgelöst. Hier kann niemand mehr Nachrichten senden.")
    }

    // ---------------------------------------------------------------- Lesen

    /// Alles, was die Seite einer Community braucht.
    struct Detail {
        var info: CommunityInfo
        /// Admin laut Stand der Community.
        var isAdmin: Bool
        /// Admin der Ankündigungsgruppe – darf einladen, Mitglieder verwalten und den Link zeigen.
        var isAnnouncementAdmin: Bool
        var isMember: Bool
        var announcement: GroupInfo?
        var groups: [GroupRow]
        var members: [GroupMemberInfo]
        var names: [String: String]
        var pending: [CommunityInviteInfo]
        var linkable: [GroupInfo]
        /// Wen ich aus der Community entfernen darf: als Admin alle außer ihren Admins, als Moderator gewöhnliche Mitglieder.
        var removable: Set<String> = []
    }

    /// Eine verknüpfte Gruppe laut Stand und wie sie hier steht.
    struct GroupRow: Identifiable {
        var entry: CommunityGroupEntry
        var local: GroupInfo?
        var id: String { entry.groupId }
        var joined: Bool { local.map { $0.active && $0.version > 0 } ?? false }
        /// Beitrittsanfrage unterwegs.
        var requested: Bool { local.map { !$0.active && $0.version == 0 } ?? false }
    }

    func detail(_ id: String) async -> Detail? {
        guard let m = messenger, let info = await m.community(id) else { return nil }
        var announcement: GroupInfo?
        var names = [String: String]()
        var isAnnouncementAdmin = false
        let members = await m.communityMembers(id)
        if let a = info.announcement {
            announcement = await m.group(a)
            names = await m.memberNames(Set(members.map(\.key)), in: a)
            isAnnouncementAdmin = await m.isGroupAdmin(a)
        }
        var groups = [GroupRow]()
        for e in info.linked { groups.append(GroupRow(entry: e, local: await m.group(e.groupId))) }
        let isAdmin = await m.isCommunityAdmin(id)
        return Detail(info: info, isAdmin: isAdmin, isAnnouncementAdmin: isAnnouncementAdmin, isMember: await m.isCommunityMember(id),
                      announcement: announcement, groups: groups, members: members, names: names,
                      pending: isAdmin ? await m.communityInvitesPending(id) : [],
                      linkable: isAdmin ? await m.linkableGroups(id) : [], removable: await m.removableCommunityMembers(id))
    }

    func isMember(_ id: String) async -> Bool { await messenger?.isCommunityMember(id) ?? false }

    func avatar(_ id: String) async -> Data? { await messenger?.communityAvatar(id) }
    func inviteAvatar(_ inviteId: String) async -> Data? { await messenger?.communityInviteAvatar(inviteId) }
    func groupThumb(_ id: String, groupId: String) async -> Data? { await messenger?.communityGroupThumb(id, groupId: groupId) }

    /// Wen „Kontakte einladen“ anbietet, alphabetisch.
    func inviteCandidates(_ id: String) async -> [Contact] {
        (await messenger?.communityInviteCandidates(id) ?? [])
            .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    func link(_ id: String) async -> CommunityLink? { await messenger?.communityLink(id) }

    // ---------------------------------------------------------------- Anlegen und Bearbeiten

    /// Neue Community; [photo] wird wie ein Gruppenbild verkleinert. Liefert ihre ID.
    func create(name: String, description: String, photo: Data?) async -> String? {
        guard let m = messenger else { return nil }
        let avatar = await Self.encode(photo)
        let id = try? await m.createCommunity(name: name, description: description, avatar: avatar)
        await refresh()
        return id
    }

    /// Name und Beschreibung ändern; [photo]: nil = so lassen, .some(nil) = entfernen.
    func update(_ id: String, name: String, description: String, photo: Data?? = .none) async {
        guard let m = messenger else { return }
        var avatar: Data?? = .none
        if case .some(let data) = photo {
            if let data {
                guard let encoded = await Self.encode(data) else { return show(String(localized: "Das Bild ist zu groß")) }
                avatar = .some(encoded)
            } else {
                avatar = .some(nil)
            }
        }
        await m.updateCommunity(id, name: name, description: description, avatar: avatar)
        await refresh()
    }

    private static func encode(_ photo: Data?) async -> Data? {
        guard let photo else { return nil }
        return await Task.detached { GroupAvatarEncoder.encode(photo) }.value
    }

    // ---------------------------------------------------------------- Gruppen

    func createGroup(_ id: String, name: String, members: [String]) async -> String? {
        guard let m = messenger else { return nil }
        do {
            let groupId = try await m.createCommunityGroup(id, name: name, members: members)
            await refresh()
            return groupId
        } catch {
            show(String(localized: "Gruppe ließ sich nicht erstellen: \(CommunityText.message(error))"))
            return nil
        }
    }

    func linkGroup(_ id: String, _ group: GroupInfo) async {
        guard let m = messenger else { return }
        if await m.linkCommunityGroup(id, groupId: group.id) {
            show(String(localized: "„\(group.name)“ gehört jetzt zur Community"))
        } else {
            show(String(localized: "„\(group.name)“ ließ sich nicht hinzufügen: \(String(localized: "Hat nicht geklappt"))"))
        }
        await refresh()
    }

    func unlinkGroup(_ id: String, _ entry: CommunityGroupEntry) async {
        guard let m = messenger else { return }
        if await !m.unlinkCommunityGroup(id, groupId: entry.groupId) {
            show(String(localized: "„\(entry.name)“ ließ sich nicht entfernen: \(String(localized: "Hat nicht geklappt"))"))
        }
        await refresh()
    }

    func joinGroup(_ id: String, _ entry: CommunityGroupEntry) async {
        guard let m = messenger else { return }
        if await m.joinCommunityGroup(id, groupId: entry.groupId) {
            show(String(localized: "Beitrittsanfrage für „\(entry.name)“ gesendet"))
        } else {
            show(String(localized: "Beitritt zu „\(entry.name)“ hat nicht geklappt: \(String(localized: "kein Admin der Gruppe bekannt"))"))
        }
        await refresh()
    }

    // ---------------------------------------------------------------- Link und Beitritt

    func resetLink(_ id: String) async {
        await messenger?.resetCommunityLink(id)
        await refresh()
    }

    /// Beitritt über einen Community-Link: Anfrage an den Admin aus dem Link.
    func join(_ link: CommunityLink, name: String) async throws {
        guard let m = messenger else { throw CancellationError() }
        guard link.adminKey != myKey else { throw JoinError.ownLink }
        try await m.joinCommunity(link, name: name)
        show(String(localized: "Beitrittsanfrage für „\(link.name)“ gesendet"))
        await refresh()
    }

    enum JoinError: LocalizedError {
        case ownLink
        var errorDescription: String? { String(localized: "Das ist dein eigener Community-Link.") }
    }

    // ---------------------------------------------------------------- Mitglieder und Einladungen

    func invite(_ id: String, keys: [String]) async {
        guard let m = messenger else { return }
        let sent = await m.inviteToCommunity(id, keys: keys)
        if sent == 1 {
            show(String(localized: "1 Einladung gesendet"))
        } else if sent > 1 {
            show(String(localized: "\(sent) Einladungen gesendet"))
        } else if sent == 0 {
            show(String(localized: "Alle Gewählten sind schon Mitglied oder eingeladen"))
        } else {
            show(String(localized: "Hat nicht geklappt"))
        }
        await refresh()
    }

    func revokeInvite(_ id: String, key: String) async {
        await messenger?.revokeCommunityInvite(id, key: key)
        await refresh()
    }

    func hideDeclined(_ id: String, key: String) async {
        await messenger?.hideDeclinedCommunityInvite(id, key: key)
        await refresh()
    }

    /// Admin der Community = Admin ihrer Ankündigungsgruppe; der Stand der Community folgt von selbst.
    func setAdmin(_ id: String, key: String, name: String, on: Bool) async {
        guard let m = messenger, let a = await m.community(id)?.announcement else { return }
        await m.setGroupAdmin(a, key: key, admin: on)
        show(on ? String(localized: "\(name) ist jetzt Admin der Community") : String(localized: "\(name) ist kein Admin der Community mehr"))
        await refresh()
    }

    func removeMember(_ id: String, key: String, name: String, alsoGroups: Bool, ban: Bool) async {
        let done = await messenger?.removeCommunityMember(id, key: key, alsoGroups: alsoGroups, ban: ban) == true
        show(done ? String(localized: "\(name) entfernt") : String(localized: "Hat nicht geklappt"))
        await refresh()
    }

    /// Aus wie vielen Gruppen der Community ich [key] mit entfernen kann.
    func removableGroups(_ id: String, key: String) async -> Int { await messenger?.removableCommunityGroups(id, key: key).count ?? 0 }

    /// Einladung annehmen; false = gilt nicht mehr.
    func accept(_ invite: CommunityInviteInfo) async {
        guard let m = messenger else { return }
        if await !m.acceptCommunityInvite(invite.id) { show(String(localized: "Diese Einladung gilt nicht mehr")) }
        await refresh()
    }

    func decline(_ invite: CommunityInviteInfo) async {
        await messenger?.declineCommunityInvite(invite.id)
        show(String(localized: "Einladung abgelehnt"))
        await refresh()
    }

    // ---------------------------------------------------------------- Verlassen und Auflösen

    func leave(_ id: String, alsoGroups: Bool) async {
        await messenger?.leaveCommunity(id, alsoGroups: alsoGroups)
        path = []
        await refresh()
    }

    func dissolve(_ id: String) async {
        guard let m = messenger else { return }
        if await !m.dissolveCommunity(id) { show(String(localized: "Die Community ließ sich nicht löschen")) }
        await refresh()
    }

    func dismiss(_ id: String) async {
        await messenger?.dismissCommunity(id)
        path = []
        await refresh()
    }
}
