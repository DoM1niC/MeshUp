import Foundation
import XCTest
@testable import MeshUpCore

/// MeshUp-Communitys über mehrere Kerne ohne Netz: Anlegen, Gruppe in der Community (Mitglieder kommen in die
/// Ankündigungsgruppe), Einladung annehmen bzw. ablehnen, Beitritt zu einer Gruppe mit Nachweis, Link, Auflösen – durch den
/// echten Code.
final class CommunityMessengerTests: XCTestCase {
    func testCreateLinkInviteJoinAndDissolve() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        let ben = try await SocialPeer.make("Ben"), carl = try await SocialPeer.make("Carl")
        let all = [me, anna, ben, carl]
        await SocialPeer.befriend(all)

        // Anlegen: Community mit Ankündigungsgruppe (nur Admins senden), ich einziges Mitglied.
        let id = try await me.core.createCommunity(name: "  Verein\nNord ", description: "Alles zum Verein")
        let createdInfo = await me.core.community(id)
        let created = try XCTUnwrap(createdInfo)
        XCTAssertEqual(created.name, "Verein Nord")
        let a = try XCTUnwrap(created.announcement)
        let announcementGroup = await me.core.group(a)
        XCTAssertEqual(announcementGroup?.announce, true)
        XCTAssertEqual(announcementGroup?.communityId, id)
        let isAdmin = await me.core.isCommunityAdmin(id)
        XCTAssertTrue(isAdmin)

        // Neue Gruppe in der Community mit Anna: Anna bekommt die Gruppe, kommt in die Ankündigungsgruppe und kennt die Community.
        let sport = try await me.core.createCommunityGroup(id, name: "Fußball", members: [anna.key])
        try await SocialNet.settle(all)
        let annaInfo = await anna.core.community(id)
        let atAnna = try XCTUnwrap(annaInfo)
        XCTAssertEqual(atAnna.linked.map(\.groupId), [sport])
        XCTAssertEqual(atAnna.admins.map(\.key), [me.key])
        let annaMember = await anna.core.isCommunityMember(id)
        XCTAssertTrue(annaMember)
        let annaMayPost = await anna.core.mayPostInGroup(a)
        XCTAssertFalse(annaMayPost, "In der Ankündigungsgruppe senden nur Admins")
        let annaList = await anna.core.communities()
        XCTAssertEqual(annaList.map(\.id), [id])
        // Hinweis „Community · …“: Gruppe und Ankündigungsgruppe gehören zur Community.
        let annaGroups = await anna.core.groupCommunities()
        XCTAssertEqual(annaGroups.mapValues(\.id), [a: id, sport: id])
        XCTAssertEqual(annaGroups[a]?.announcement, a)
        XCTAssertEqual(annaGroups[a]?.dissolved, false)

        // Ben eingeladen: Anfrage im Reiter, keine Chatnachricht; annehmen → Mitglied, Einladung erledigt.
        let sent = await me.core.inviteToCommunity(id, keys: [ben.key, carl.key, anna.key])
        XCTAssertEqual(sent, 2, "Anna ist schon Mitglied")
        try await SocialNet.settle(all)
        let shown = await ben.core.communityInvitesShown()
        XCTAssertEqual(shown.map(\.name), ["Verein Nord"])
        XCTAssertEqual(shown.first?.peerKey, me.key)
        let benChat = await ben.core.messages(chat: me.key)
        XCTAssertTrue(benChat.isEmpty, "Die Einladung ist keine Nachricht im Chat")
        let accepted = await ben.core.acceptCommunityInvite(try XCTUnwrap(shown.first?.id))
        XCTAssertTrue(accepted)
        try await SocialNet.settle(all)
        let benMember = await ben.core.isCommunityMember(id)
        XCTAssertTrue(benMember)
        let benInvites = await ben.core.communityInvitesShown()
        XCTAssertTrue(benInvites.isEmpty)
        let members = await me.core.communityMembers(id)
        XCTAssertEqual(Set(members.map(\.key)), [me.key, anna.key, ben.key])

        // Carl lehnt ab: beim Einladenden „Abgelehnt“.
        let carlShown = await carl.core.communityInvitesShown()
        let carlInvite = try XCTUnwrap(carlShown.first)
        await carl.core.declineCommunityInvite(carlInvite.id)
        try await SocialNet.settle(all)
        let pending = await me.core.communityInvitesPending(id)
        XCTAssertEqual(pending.map(\.peerKey), [carl.key])
        XCTAssertEqual(pending.first?.state, .declined)

        // Ben tritt der Gruppe der Community bei – mit dem Stand der Ankündigungsgruppe als Nachweis.
        let asked = await ben.core.joinCommunityGroup(id, groupId: sport)
        XCTAssertTrue(asked)
        try await SocialNet.settle(all)
        let benInSport = await ben.core.group(sport)
        XCTAssertEqual(benInSport?.active, true)
        let sportMembers = await me.core.groupMembers(sport)
        XCTAssertTrue(sportMembers.contains { $0.key == ben.key })

        // Auflösen: Ankündigungsgruppe endet überall, die Gruppe bleibt ohne Community.
        let dissolved = await me.core.dissolveCommunity(id)
        XCTAssertTrue(dissolved)
        try await SocialNet.settle(all)
        for p in [anna, ben] {
            let c = await p.core.community(id)
            XCTAssertEqual(c?.dissolved, true)
            let ann = await p.core.group(a)
            XCTAssertEqual(ann?.active, false)
            let g = await p.core.group(sport)
            XCTAssertEqual(g?.active, true)
            XCTAssertNil(g?.communityId)
            // Die Gruppe hat keinen Community-Hinweis mehr; die beendete Ankündigungsgruppe zeigt „aufgelöst“.
            let sportCommunity = await p.core.communityOfGroup(sport)
            XCTAssertNil(sportCommunity)
            let annCommunity = await p.core.communityOfGroup(a)
            XCTAssertEqual(annCommunity?.dissolved, true)
            XCTAssertEqual(annCommunity?.announcement, a)
        }
        // Endgültig: ein späterer Stand bringt sie nicht zurück; aus der Liste nehmen lässt den Grabstein.
        await anna.core.dismissCommunity(id)
        let annaAfter = await anna.core.communities()
        XCTAssertTrue(annaAfter.isEmpty)
        let tombstone = await anna.core.community(id)
        XCTAssertEqual(tombstone?.archived, true)
    }

    func testJoinViaLinkLinkExistingGroupAndLeave() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        let all = [me, anna, ben]
        await SocialPeer.befriend(all)
        let id = try await me.core.createCommunity(name: "Nachbarn")
        // Vorhandene Gruppe mit Ben hinzufügen: Ben kommt in die Ankündigungsgruppe.
        let garden = try await me.core.createGroup(name: "Garten", members: [ben.key])
        try await SocialNet.settle(all)
        let linkable = await me.core.linkableGroups(id)
        XCTAssertEqual(linkable.map(\.id), [garden])
        let linked = await me.core.linkCommunityGroup(id, groupId: garden)
        XCTAssertTrue(linked)
        try await SocialNet.settle(all)
        let benGarden = await ben.core.group(garden)
        XCTAssertEqual(benGarden?.communityId, id)
        let benMember = await ben.core.isCommunityMember(id)
        XCTAssertTrue(benMember)

        // Anna über den Community-Link.
        let maybeLink = await me.core.communityLink(id)
        let link = try XCTUnwrap(maybeLink)
        let parsed = try XCTUnwrap(CommunityLink.parse(link.toUri()))
        _ = try await anna.core.joinCommunity(parsed, name: " Anna vom Garten ")
        try await SocialNet.settle(all)
        // Der gewählte Name gilt in der Community (JoinCommunityDialog der App).
        XCTAssertEqual(me.core.store.groupMembers(link.groupId).first { $0.key == anna.key }?.name, "Anna vom Garten")
        let annaMember = await anna.core.isCommunityMember(id)
        XCTAssertTrue(annaMember)
        let annaCommunity = await anna.core.community(id)
        XCTAssertEqual(annaCommunity?.linked.map(\.groupId), [garden])

        // Gruppe aus der Community nehmen: Die Gruppe bleibt, ohne Community.
        let unlinked = await me.core.unlinkCommunityGroup(id, groupId: garden)
        XCTAssertTrue(unlinked)
        try await SocialNet.settle(all)
        let benGardenAfter = await ben.core.group(garden)
        XCTAssertNil(benGardenAfter?.communityId)
        let benCommunity = await ben.core.community(id)
        XCTAssertEqual(benCommunity?.linked.count, 0)

        // Als letzter Admin verlassen: vorher jemand anderes Admin; hier ist die Community weg.
        await me.core.leaveCommunity(id, alsoGroups: false)
        try await SocialNet.settle(all)
        let mine = await me.core.communities()
        XCTAssertTrue(mine.isEmpty)
        let admins = await anna.core.community(id)?.admins.map(\.key) ?? []
        XCTAssertFalse(admins.isEmpty)
        XCTAssertFalse(admins.contains(me.key))
    }
}
