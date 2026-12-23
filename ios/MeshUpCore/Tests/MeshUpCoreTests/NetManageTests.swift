import Foundation
import XCTest
@testable import MeshUpCore

/// Netz-Gruppen und Communitys verwalten: Regeln (portiert aus NetMembersTest, NetModeratorsTest, CommunityMembersTest und
/// NetCommunityTest der App) und die Abläufe durch den echten Kern – ein zweiter Kern spielt die Bridge.
final class NetManageTests: XCTestCase {
    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private static let owner = "@a_00000000:bridge.meshup.invalid"
    private static let anna = "@whatsapp_4917012345:bridge.meshup.invalid"
    private static let ben = "@whatsapp_4917099999:bridge.meshup.invalid"
    private static let cara = "@whatsapp_4917033333:bridge.meshup.invalid"

    private static let whatsappCaps = #"{"reply":2,"member_actions":{"invite":2,"kick":2,"leave":2}}"#
    private static let matrixCaps = #"{"reply":2,"member_actions":{"ban":2,"invite":2,"kick":2,"leave":2,"revoke_invite":2}}"#
    private static let features = ["member.v1", "community.v1", "communitymembers.v1", "spaceinvite.v1", "presence.v1"]

    // ---------------------------------------------------------------- Regeln: Mitglieder

    func testMemberActionsFromRoomFeatures() {
        XCTAssertEqual(NetMembers.memberActions(Self.whatsappCaps), ["invite", "kick", "leave"])
        XCTAssertEqual(NetMembers.memberActions(Self.matrixCaps), ["invite", "kick", "ban", "leave", "revoke_invite", "unban"])
        XCTAssertEqual(NetMembers.memberActions(#"{"member_actions":{"invite":2.0,"kick":1.0,"ban":0.0}}"#), ["invite", "kick"])
        XCTAssertEqual(NetMembers.memberActions(#"{"member_actions":{"ban":1,"unban":0}}"#), ["ban"])
        XCTAssertEqual(NetMembers.memberActions(#"{"member_actions":{"ban":-1,"unban":2}}"#), ["unban"])
        XCTAssertEqual(NetMembers.memberActions(#"{"member_actions":{"kick":0,"invite":-2}}"#), [])
        XCTAssertEqual(NetMembers.memberActions(#"{"reply":2}"#), [])
        XCTAssertEqual(NetMembers.memberActions(nil), [])
    }

    func testRoles() {
        for r in ["admin", "Admin", "owner", "creator", "superadmin", "super_admin", "moderator"] { XCTAssertEqual(NetMembers.role(r), .admin, r) }
        for r in ["member", "user"] { XCTAssertEqual(NetMembers.role(r), .member, r) }
        for r in [nil, "", " ", "irgendwas"] { XCTAssertEqual(NetMembers.role(r), .unknown) }
        XCTAssertTrue(NetMembers.isModerator("Moderator "))
        XCTAssertFalse(NetMembers.isModerator("admin"))
        XCTAssertFalse(NetMembers.isModerator(nil))
    }

    private func options(_ caps: String, _ role: NetMembers.Role, supported: Bool = true, group: Bool = true, active: Bool = true,
                         community: Bool = false, moderators: Bool = false) -> NetMembers.Options {
        NetMembers.options(supported: supported, group: group, active: active, caps: caps, role: role, community: community, moderators: moderators)
    }

    func testOfferedActions() {
        let wa = options(Self.whatsappCaps, .admin)
        XCTAssertEqual(wa, NetMembers.Options(kick: true, invite: true, revoke: true))
        XCTAssertFalse(wa.reason)
        let mx = options(Self.matrixCaps, .admin)
        XCTAssertEqual(mx, NetMembers.Options(kick: true, ban: true, unban: true, invite: true, revoke: true))
        XCTAssertTrue(mx.reason)
        XCTAssertEqual(options(Self.matrixCaps, .unknown), mx)
        XCTAssertEqual(options(Self.matrixCaps, .member, community: true, moderators: true), NetMembers.Options(invite: true))
        XCTAssertFalse(options(Self.matrixCaps, .admin, supported: false).any)
        XCTAssertFalse(options(Self.matrixCaps, .admin, group: false).any)
        XCTAssertFalse(options(Self.matrixCaps, .admin, active: false).any)
        XCTAssertFalse(options(#"{"reply":2}"#, .admin).any)

        XCTAssertEqual(NetMembers.actions(mx, mine: false), [.kick, .ban])
        XCTAssertEqual(NetMembers.actions(mx, mine: false, banned: true), [.unban])
        XCTAssertEqual(NetMembers.actions(mx, mine: true), [])
        XCTAssertEqual(NetMembers.actions(mx, mine: false, invited: true), [.kick])
        XCTAssertEqual(NetMembers.actions(options(Self.matrixCaps, .member), mine: false, invited: true), [])
        XCTAssertEqual(NetMembers.actions(wa, mine: false, banned: true), [])
        // Admins (community.v1) und Moderatoren (Matrix).
        let admins = options(Self.whatsappCaps, .admin, community: true)
        XCTAssertEqual(NetMembers.actions(admins, mine: false), [.promote, .kick])
        XCTAssertEqual(NetMembers.actions(admins, mine: false, admin: true), [.demote, .kick])
        let mods = options(Self.matrixCaps, .admin, community: true, moderators: true)
        XCTAssertEqual(NetMembers.actions(mods, mine: false), [.promote, .moderator, .kick, .ban])
        XCTAssertEqual(NetMembers.actions(mods, mine: false, admin: true, moderator: true), [.promote, .unmoderator, .kick, .ban])
        XCTAssertEqual(NetMembers.actions(mods, mine: false, admin: true), [.demote, .kick, .ban])
        XCTAssertEqual(NetMembers.actions(admins, mine: false, admin: true, moderator: true), [.demote, .kick])
    }

    func testMemberArgsAndSettled() {
        let args = NetMembers.args(chatId: "!r:x", member: Self.anna, action: .ban, reason: "  Spam  ")
        XCTAssertEqual(args["reason"] as? String, "Spam")
        XCTAssertEqual(Set(args.keys), ["chatId", "member", "action", "reason"])
        XCTAssertNil(NetMembers.args(chatId: "!r:x", member: Self.anna, action: .ban, reason: "   ")["reason"])
        XCTAssertEqual((NetMembers.args(chatId: "!r:x", member: Self.anna, action: .ban, reason: String(repeating: "x", count: 1000))["reason"] as? String)?.count,
                       NetMembers.maxReason)

        var c = NetChatInfo(id: "x:b:g", bridge: "b", remoteId: "!g", network: "matrix", kind: "group", title: "", createdAt: 1)
        c.members = [NetMemberInfo(key: "x:a", name: "A", role: "admin"), NetMemberInfo(key: "x:m", name: "M", role: "moderator"), NetMemberInfo(key: "x:b", name: "B")]
        c.banned = [NetMemberInfo(key: "x:c", name: "C")]
        c.invited = [NetMemberInfo(key: "x:i", name: "I")]
        XCTAssertFalse(NetMembers.settled(.kick, member: "x:a", in: c))
        XCTAssertFalse(NetMembers.settled(.kick, member: "x:i", in: c))
        XCTAssertTrue(NetMembers.settled(.ban, member: "x:c", in: c))
        XCTAssertFalse(NetMembers.settled(.unban, member: "x:c", in: c))
        XCTAssertTrue(NetMembers.settled(.invite, member: "x:i", in: c))
        XCTAssertFalse(NetMembers.settled(.invite, member: "x:neu", in: c))
        XCTAssertTrue(NetMembers.settled(.promote, member: "x:a", in: c))
        XCTAssertFalse(NetMembers.settled(.promote, member: "x:m", in: c))
        XCTAssertFalse(NetMembers.settled(.demote, member: "x:m", in: c))
        XCTAssertTrue(NetMembers.settled(.moderator, member: "x:m", in: c))
        XCTAssertTrue(NetMembers.settled(.unmoderator, member: "x:b", in: c))
    }

    // ---------------------------------------------------------------- Regeln: Communitys

    func testCommunityMemberList() {
        var c = NetChatInfo(id: "x:b:s", bridge: "b", remoteId: "!s", network: "matrix", kind: "space", title: "", createdAt: 1)
        c.members = [NetMemberInfo(key: "z", name: "Zoë"), NetMemberInfo(key: "c", name: "Carl", role: "moderator"),
                     NetMemberInfo(key: "a", name: "anna", role: "admin"), NetMemberInfo(key: "me", name: "Ich"),
                     NetMemberInfo(key: "b", name: "Ben"), NetMemberInfo(key: "b", name: "Ben doppelt")]
        c.invited = [NetMemberInfo(key: "d", name: "Dora"), NetMemberInfo(key: "b", name: "Ben"), NetMemberInfo(key: "me", name: "Ich")]
        let list = NetCommunityMembers.list(c, me: "me") { $0.name }
        XCTAssertEqual(list.map(\.key), ["me", "a", "c", "b", "z", "d"])
        XCTAssertEqual(list.map(\.role), [.member, .admin, .moderator, .member, .member, .member])
        XCTAssertTrue(list[0].mine)
        XCTAssertTrue(list[5].invited)
        XCTAssertEqual(NetCommunityMembers.count(reported: 214, list: list), 214)
        XCTAssertEqual(NetCommunityMembers.count(reported: 0, list: list), 5)
        XCTAssertTrue(NetCommunityMembers.hasMore(list, count: 5))
        XCTAssertFalse(NetCommunityMembers.hasMore(Array(list.prefix(3)), count: 3))
        XCTAssertTrue(NetCommunityMembers.hasMore(Array(list.prefix(3)), count: 900))
        XCTAssertEqual(NetCommunityMembers.search(list, "ZOE").map(\.key), ["z"])
        XCTAssertEqual(NetCommunityMembers.search(list, " ").count, 6)
        XCTAssertTrue(NetCommunityMembers.search(list, "niemand").isEmpty)

        let member = NetCommunityMembers.Member(key: "k", name: "K", role: .member)
        let admin = NetCommunityMembers.Member(key: "k", name: "K", role: .admin)
        let mod = NetCommunityMembers.Member(key: "k", name: "K", role: .moderator)
        XCTAssertEqual(NetCommunityMembers.roleActions(member, admin: true, netCan: false, moderators: false), [])
        XCTAssertEqual(NetCommunityMembers.roleActions(member, admin: true, netCan: true, moderators: false), [.promote])
        XCTAssertEqual(NetCommunityMembers.roleActions(mod, admin: true, netCan: true, moderators: false), [.promote, .demote])
        XCTAssertEqual(NetCommunityMembers.roleActions(admin, admin: true, netCan: true, moderators: true), [.demote])
        XCTAssertEqual(NetCommunityMembers.roleActions(mod, admin: true, netCan: true, moderators: true), [.promote, .unmoderator])
        XCTAssertEqual(NetCommunityMembers.roleActions(member, admin: true, netCan: true, moderators: true), [.promote, .moderator])
        XCTAssertEqual(NetCommunityMembers.roleActions(member, admin: false, netCan: true, moderators: true), [])
        XCTAssertEqual(NetCommunityMembers.roleActions(list[0], admin: true, netCan: true, moderators: true), [])
        XCTAssertEqual(NetCommunityMembers.roleActions(list[5], admin: true, netCan: true, moderators: true), [])
    }

    func testCommunityCommands() {
        let wa = #"{"community":true,"communityMembers":true}"#
        let can = { (cmd: String, f: [String], caps: String) in NetCommunityRules.can(cmd, features: f, networkCaps: caps) }
        for cmd in ["community_create", "create_group", "community_link", "community_unlink", "group_settings", "group_info", "promote", "invite",
                    "community_invite_link"] {
            XCTAssertTrue(can(cmd, Self.features, wa), cmd)
        }
        // Ohne Liste nie: Beitreten, Entfernen, Moderatoren.
        for cmd in ["community_join", "remove", "moderator", "unmoderator"] { XCTAssertFalse(can(cmd, Self.features, wa), cmd) }
        XCTAssertFalse(can("invite", ["community.v1"], wa))
        XCTAssertFalse(can("community_invite_link", Self.features, #"{"community":true}"#))
        XCTAssertFalse(can("group_info", Self.features, #"{"community":false}"#))
        XCTAssertFalse(can("group_info", [], wa))
        let mx = #"{"community":true,"communityMembers":true,"communityCmds":["community_groups","invite","remove","moderator"]}"#
        XCTAssertTrue(can("invite", Self.features, mx))
        XCTAssertTrue(can("remove", Self.features, mx))
        XCTAssertTrue(can("moderator", Self.features, mx))
        XCTAssertFalse(can("community_invite_link", Self.features, mx))
        XCTAssertFalse(can("group_info", Self.features, mx))
        XCTAssertTrue(NetCommunityRules.inviteOffered(network: "matrix", selfAdmin: false))
        XCTAssertFalse(NetCommunityRules.inviteOffered(network: "whatsapp", selfAdmin: false))
    }

    func testNamesPicturesAndLinks() {
        XCTAssertEqual(NetCommunityRules.cleanName("  Mein \n Verein ", network: "matrix"), "Mein Verein")
        XCTAssertNil(NetCommunityRules.cleanName(" \n ", network: "matrix"))
        XCTAssertEqual(NetCommunityRules.cleanName(String(repeating: "ä", count: 40), network: "whatsapp")?.count, 25)
        XCTAssertEqual(NetCommunityRules.cleanName(String(repeating: "ä", count: 140), network: "matrix")?.count, 100)
        XCTAssertEqual(NetCommunityRules.cleanName(String(repeating: "x", count: 24) + "😀y", network: "whatsapp"), String(repeating: "x", count: 24) + "😀")
        XCTAssertEqual(NetCommunityRules.cleanDescription(" " + String(repeating: "x", count: 3000)).count, 2048)

        XCTAssertTrue(NetCommunityRules.avatarOk(Data()))
        XCTAssertTrue(NetCommunityRules.avatarOk(Data([0xFF, 0xD8, 0xFF, 0xE0])))
        XCTAssertTrue(NetCommunityRules.avatarOk(Data([0x89, 0x50, 0x4E, 0x47])))
        XCTAssertFalse(NetCommunityRules.avatarOk(Data([0x47, 0x49, 0x46, 0x38])))
        XCTAssertFalse(NetCommunityRules.avatarOk(Data([0xFF, 0xD8]) + Data(count: 512 * 1024)))

        let wa = NetCommunityRules.parseInviteLink(["link": "https://chat.whatsapp.com/AbC", "resettable": true])
        XCTAssertEqual(wa, NetInviteLink(link: "https://chat.whatsapp.com/AbC", resettable: true, inviteOnly: false))
        XCTAssertEqual(NetCommunityRules.parseInviteLink(["link": "https://matrix.to/#/#v:x", "joinRule": "invite"])?.inviteOnly, true)
        XCTAssertNil(NetCommunityRules.parseInviteLink(["link": "javascript:alert(1)"]))
        XCTAssertNil(NetCommunityRules.parseInviteLink(nil))
    }

    func testLinkableGroups() {
        let space = NetChatInfo(id: "x:b:s", bridge: "b", remoteId: "!s", network: "whatsapp", kind: "space", login: "1", title: "Verein", createdAt: 1)
        func group(_ id: String, _ change: (inout NetChatInfo) -> Void = { _ in }) -> NetChatInfo {
            var g = NetChatInfo(id: id, bridge: "b", remoteId: "!" + id, network: "whatsapp", kind: "group", login: "1", title: id, createdAt: 1)
            g.selfAdmin = true
            change(&g)
            return g
        }
        let chats = [group("Zelt"), group("Boot"), group("ohne Login") { $0.login = nil }, group("andere Nummer") { $0.login = "2" },
                     group("kein Admin") { $0.selfAdmin = false }, group("vergeben") { $0.parent = "x:b:andere" }, group("weg") { $0.active = false },
                     group("Ankündigungen") { $0.defaultSub = true }, group("Kanal") { $0.kind = "channel" }, group("fremd") { $0.bridge = "c" }]
        XCTAssertEqual(NetCommunityRules.linkable(space, chats: chats).map(\.id), ["Boot", "ohne Login", "Zelt"])
    }

    /// Gespeicherte Chats älterer Versionen (ohne Eingeladene und Gebannte) bleiben lesbar.
    func testStoredChatsStayReadable() throws {
        let c = NetChatInfo(id: "x:b:g", bridge: "b", remoteId: "!g", network: "matrix", kind: "group", title: "Alt", createdAt: 1)
        var old = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(c)) as? [String: Any])
        old["invited"] = nil
        old["banned"] = nil
        XCTAssertEqual(try JSONDecoder().decode(NetChatInfo.self, from: JSONSerialization.data(withJSONObject: old)), c)
    }

    // ---------------------------------------------------------------- Abläufe

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer, open: Bool = true) async throws -> [Payload] {
        var out = [Payload]()
        for e in from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            out.append(try Payload.decode(opened.payload))
            if open {
                let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
                try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            }
            from.core.store.deleteEnvelope(e.id)
        }
        return out
    }

    private func bridgeSends(_ bridge: Peer, _ phone: Peer, _ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.core.seal(.net(p), to: phone.key, messageId: nil) }
        try await deliver(bridge, phone)
    }

    /// Telefon mit gekoppelter Bridge und verbundenem WhatsApp-Konto.
    private func paired(caps: String = #"{"community":true,"communityMembers":true}"#) async throws -> (phone: Peer, bridge: Peer) {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        _ = await phone.core.pairBridge("meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(Crypto.randomBytes(16)))&n=Bridge&v=1")
        try await deliver(phone, bridge, open: false)
        var hello = NetHello()
        hello.owner = Self.owner
        hello.features = Self.features
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp", caps: caps)]
        try await bridgeSends(bridge, phone, [.hello(hello), .state(NetState(login: "4917055555", network: "whatsapp", state: "CONNECTED"))])
        return (phone, bridge)
    }

    /// Die Bridge wartet auf den Befehl [cmd], antwortet mit [data] bzw. [error] und schickt danach [then] (etwa den neuen Stand).
    private func answer(_ bridge: Peer, _ phone: Peer, _ cmd: String, data: String? = "{}", error: NetError? = nil, then: [NetPayload] = []) async throws -> [String: Any] {
        for _ in 0..<300 {
            for p in try await deliver(phone, bridge, open: false) {
                guard case .net(.command(let id, let name, let args)) = p, name == cmd else { continue }
                try await bridgeSends(bridge, phone, [.result(NetResult(id: id, ok: error == nil, error: error, data: error == nil ? data : nil))] + then)
                return args.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] } ?? [:]
            }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTFail("Kein Befehl \(cmd)")
        return [:]
    }

    private func group(_ members: [NetMember], caps: String = NetManageTests.whatsappCaps) -> NetChat {
        var g = NetChat(chatId: "!grp:bridge.meshup.invalid", network: "whatsapp", kind: "group")
        g.name = "Familie"
        g.caps = caps
        g.members = members
        return g
    }

    func testMemberManagement() async throws {
        let (phone, bridge) = try await paired()
        let me = NetMember(id: Self.owner, role: "admin")
        try await bridgeSends(bridge, phone, [.chat(group([me, NetMember(id: Self.anna, name: "Anna"), NetMember(id: Self.ben, name: "Ben")]))])
        let chat = NetIds.chat(bridge.key, "!grp:bridge.meshup.invalid")
        let anna = NetIds.ghost(bridge.key, "whatsapp", Self.anna)
        var o = await phone.core.netManageOptions(chat)
        XCTAssertEqual(o.members, NetMembers.Options(kick: true, invite: true, revoke: true, admins: true))
        XCTAssertTrue(o.settings)
        XCTAssertFalse(o.info, "Name und Bild ändert man nur an der Community")

        // Entfernen: Befehl mit der Ghost-ID, fertig mit dem neuen Stand; solange läuft die Aktion.
        async let kicked = phone.core.netMemberAction(chat, member: anna, .kick)
        let args = try await answer(bridge, phone, "member", then: [.chat(group([me, NetMember(id: Self.ben, name: "Ben")]))])
        XCTAssertEqual(args as? [String: String], ["chatId": "!grp:bridge.meshup.invalid", "member": Self.anna, "action": "kick"])
        let kickError = await kicked
        XCTAssertNil(kickError)
        XCTAssertFalse(phone.core.store.netChat(chat)!.members.contains { $0.key == anna })
        let ops = await phone.core.netMemberOps()
        XCTAssertTrue(ops.isEmpty)

        // Abgelehnt: Fehler der Bridge, der Stand bleibt.
        async let refused = phone.core.netMemberAction(chat, member: NetIds.ghost(bridge.key, "whatsapp", Self.ben), .promote)
        _ = try await answer(bridge, phone, "member", error: NetError(code: "not_admin", message: "Nur Admins"))
        let refusal = await refused
        XCTAssertEqual(refusal, .refused(NetError(code: "not_admin", message: "Nur Admins")))

        // Per Nummer einladen: erst die Person erfragen, dann einladen (Matrix-artig: Eingeladene stehen eigens).
        async let invited = phone.core.inviteNetIdentifier(chat, " +4917033333 ")
        let resolve = try await answer(bridge, phone, "resolve_identifier", data: #"{"ghostId":"\#(Self.cara)"}"#)
        XCTAssertEqual(resolve as? [String: String], ["identifier": "+4917033333", "network": "whatsapp"])
        let invite = try await answer(bridge, phone, "member", then: [.chat(group([me, NetMember(id: Self.cara, name: "Cara", membership: "invite"),
                                                                                   NetMember(id: Self.ben, name: "Ben", membership: "ban")]))])
        XCTAssertEqual(invite["member"] as? String, Self.cara)
        XCTAssertEqual(invite["action"] as? String, "invite")
        let inviteError = await invited
        XCTAssertNil(inviteError)
        let now = phone.core.store.netChat(chat)!
        XCTAssertEqual(now.invited?.map(\.name), ["Cara"])
        XCTAssertEqual(now.banned?.map(\.name), ["Ben"])
        XCTAssertEqual(now.members.map(\.key), [phone.key])
        // Unbekannte Nummer.
        async let unknown = phone.core.inviteNetIdentifier(chat, "+49000")
        _ = try await answer(bridge, phone, "resolve_identifier", error: NetError(code: "bad_request"))
        let unknownError = await unknown
        XCTAssertEqual(unknownError, .unknownPerson)

        // Wer schon drin oder gebannt ist, steht nicht zur Wahl.
        async let candidates = phone.core.netMemberCandidates(chat)
        _ = try await answer(bridge, phone, "contacts", data: """
        {"contacts":[{"ghostId":"\(Self.anna)","name":"Anna"},{"ghostId":"\(Self.ben)","name":"Ben"}]}
        """)
        let people = await candidates
        XCTAssertEqual(people.people.map(\.name), ["Anna"])

        // Kein Admin: nur noch hinzufügen.
        try await bridgeSends(bridge, phone, [.chat(group([NetMember(id: Self.owner, role: "member"), NetMember(id: Self.ben, name: "Ben")]))])
        o = await phone.core.netManageOptions(chat)
        XCTAssertEqual(o.members, NetMembers.Options(invite: true))
        XCTAssertFalse(o.settings)
    }

    /// Teilen an Kontakte ohne Chat: Die Kontaktliste bleibt gespeichert, den Chat legt erst das Senden an; was nicht geht, wird gemeldet.
    func testTargetsWithoutChat() async throws {
        let (phone, bridge) = try await paired()
        async let list = phone.core.netContacts(bridge: bridge.key, network: "whatsapp")
        _ = try await answer(bridge, phone, "contacts", data: """
        {"contacts":[{"ghostId":"\(Self.anna)","name":"Anna","identifiers":["tel:+4917011111"]},{"ghostId":"\(Self.ben)","name":"Ben","favorite":true}]}
        """)
        _ = await list
        let groups = await phone.core.netTargetPeople()
        XCTAssertEqual(groups.flatMap(\.people).map(\.name), ["Ben", "Anna"])
        let saved = try XCTUnwrap(phone.core.store.setting(Messenger.netBookKey(bridge.key, "whatsapp")))
        XCTAssertEqual(try JSONDecoder().decode([NetPerson].self, from: Data(saved.utf8)).count, 2)

        async let resolving = phone.core.resolveTargets(chats: ["a"], people: groups.flatMap(\.people).reversed(), timeout: 5)
        let dm = try await answer(bridge, phone, "create_dm", data: #"{"chatId":"!neu:bridge.meshup.invalid","ghostId":"\#(Self.anna)"}"#)
        XCTAssertEqual(dm["identifier"] as? String, "+4917011111")
        _ = try await answer(bridge, phone, "create_dm", error: NetError(code: "not_found"))
        let resolved = await resolving
        XCTAssertEqual(resolved.chats, ["a", NetIds.chat(bridge.key, "!neu:bridge.meshup.invalid")])
        XCTAssertEqual(resolved.failed.map(\.person.name), ["Ben"])
        // Anna hat jetzt einen Chat und steht nicht mehr als Kontakt da.
        let left = await phone.core.netTargetPeople()
        XCTAssertEqual(left.flatMap(\.people).map(\.name), ["Ben"])
        await phone.core.unpairBridge(bridge.key)
        XCTAssertNil(phone.core.store.setting(Messenger.netBookKey(bridge.key, "whatsapp")))
    }

    func testGroupSettings() async throws {
        let (phone, bridge) = try await paired()
        try await bridgeSends(bridge, phone, [.chat(group([NetMember(id: Self.owner, role: "admin")]))])
        let chat = NetIds.chat(bridge.key, "!grp:bridge.meshup.invalid")
        async let announced = phone.core.setNetGroupSettings(chat, announce: true)
        let args = try await answer(bridge, phone, "group_settings")
        XCTAssertEqual(Set(args.keys), ["chatId", "announce"])
        XCTAssertEqual(args["announce"] as? Bool, true)
        let error = await announced
        XCTAssertNil(error)
        XCTAssertTrue(phone.core.store.netChat(chat)!.announce)
        // „unsupported“: danach bietet die App es in diesem Chat nicht mehr an.
        async let locked = phone.core.setNetGroupSettings(chat, locked: true)
        _ = try await answer(bridge, phone, "group_settings", error: NetError(code: "unsupported"))
        let lockError = await locked
        XCTAssertEqual(lockError, .refused(NetError(code: "unsupported")))
        XCTAssertFalse(phone.core.store.netChat(chat)!.locked)
        let o = await phone.core.netManageOptions(chat)
        XCTAssertFalse(o.settings)
    }

    func testCreateAndManageCommunity() async throws {
        let (phone, bridge) = try await paired()
        let targets = await phone.core.netCommunityTargets()
        XCTAssertEqual(targets, [NetCommunityTarget(bridge: bridge.key, network: "whatsapp", login: "4917055555", name: "WhatsApp", account: nil)])
        async let created = phone.core.createNetCommunity(targets[0], name: " Mein  Verein ", description: "Alles")
        let create = try await answer(bridge, phone, "community_create", data: #"{"chatId":"!sp:bridge.meshup.invalid"}"#)
        XCTAssertEqual(create as? [String: String], ["name": "Mein Verein", "description": "Alles", "network": "whatsapp", "login": "4917055555"])
        let space = try await created.get()
        XCTAssertEqual(space, NetIds.chat(bridge.key, "!sp:bridge.meshup.invalid"))
        XCTAssertEqual(phone.core.store.netChat(space)?.title, "Mein Verein")
        let o = await phone.core.netManageOptions(space)
        XCTAssertTrue(o.info && o.createGroup && o.link && o.unlink && o.invite && o.inviteLink && o.admins)
        XCTAssertFalse(o.remove || o.moderators, "WhatsApp kennt beides nicht")
        let leer = await phone.core.createNetCommunity(targets[0], name: "  ", description: nil)
        XCTAssertEqual(leer, .failure(.emptyName))

        // Neue Gruppe mit Teilnehmern (mindestens einer).
        let anna = NetPerson(id: NetIds.ghost(bridge.key, "whatsapp", Self.anna), bridge: bridge.key, network: "whatsapp", ghostId: Self.anna, name: "Anna")
        let ohne = await phone.core.createNetGroup(space: space, name: "Jugend", participants: [])
        XCTAssertEqual(ohne, .failure(.noParticipants))
        async let group = phone.core.createNetGroup(space: space, name: "Jugend", participants: [anna, anna])
        let args = try await answer(bridge, phone, "create_group", data: #"{"chatId":"!jg:bridge.meshup.invalid"}"#)
        XCTAssertEqual(args["participants"] as? [String], [Self.anna])
        XCTAssertEqual(args["parent"] as? String, "!sp:bridge.meshup.invalid")
        let youth = try await group.get()
        XCTAssertEqual(phone.core.store.netChat(youth)?.parent, space)

        // Aus der Community nehmen und wieder hinzufügen.
        async let unlinked = phone.core.setNetGroupLinked(space: space, group: youth, false)
        let unlink = try await answer(bridge, phone, "community_unlink")
        XCTAssertEqual(unlink as? [String: String], ["parent": "!sp:bridge.meshup.invalid", "chatId": "!jg:bridge.meshup.invalid"])
        var error = await unlinked
        XCTAssertNil(error)
        XCTAssertNil(phone.core.store.netChat(youth)?.parent)
        let linkable = await phone.core.netLinkableGroups(space: space)
        XCTAssertEqual(linkable.map(\.id), [youth])
        async let linked = phone.core.setNetGroupLinked(space: space, group: youth, true)
        _ = try await answer(bridge, phone, "community_link")
        error = await linked
        XCTAssertNil(error)
        XCTAssertEqual(phone.core.store.netChat(youth)?.parent, space)

        // Name, Beschreibung löschen, Bild.
        async let renamed = phone.core.setNetInfo(space, name: "Neuer Name", description: " ", avatar: Data([0xFF, 0xD8, 0xFF, 0xE0]))
        let info = try await answer(bridge, phone, "group_info")
        XCTAssertEqual(info as? [String: String], ["chatId": "!sp:bridge.meshup.invalid", "name": "Neuer Name", "description": "", "avatar": "/9j/4A=="])
        error = await renamed
        XCTAssertNil(error)
        XCTAssertEqual(phone.core.store.netChat(space)?.title, "Neuer Name")
        XCTAssertNil(phone.core.store.netChat(space)?.topic)
        error = await phone.core.setNetInfo(space, avatar: Data([1, 2, 3, 4]))
        XCTAssertEqual(error, .tooLarge)

        // Einladungslink, zurückgesetzt.
        async let link = phone.core.netInviteLink(space, reset: true)
        let reset = try await answer(bridge, phone, "community_invite_link", data: #"{"link":"https://chat.whatsapp.com/Neu","resettable":true}"#)
        XCTAssertEqual(reset["reset"] as? Bool, true)
        let got = try await link.get()
        XCTAssertEqual(got.link, "https://chat.whatsapp.com/Neu")
    }

    func testSpaceInvite() async throws {
        let (phone, bridge) = try await paired()
        var space = NetChat(chatId: "!inv:bridge.meshup.invalid", network: "whatsapp", kind: "space")
        space.name = "Segelclub"
        space.memberCount = 12
        var invite = space
        invite.invite = NetInvite(by: Self.anna, byName: "Anna", at: Store.now() - 1000)
        try await bridgeSends(bridge, phone, [.chat(invite)])
        let id = NetIds.chat(bridge.key, space.chatId)
        var list = await phone.core.netSpaceInvites()
        XCTAssertEqual(list.map(\.name), ["Segelclub"])
        XCTAssertEqual(list.first?.inviterName, "Anna")
        XCTAssertEqual(list.first?.members, 12)
        XCTAssertNil(phone.core.store.netChat(id))

        async let accepted = phone.core.answerNetSpaceInvite(id, accept: true)
        let args = try await answer(bridge, phone, "community_invite_accept")
        XCTAssertEqual(args as? [String: String], ["chatId": space.chatId])
        var error = await accepted
        XCTAssertNil(error)
        list = await phone.core.netSpaceInvites()
        XCTAssertEqual(list.map(\.accepted), [true])
        // Der Space ist da: Einladung weg.
        try await bridgeSends(bridge, phone, [.chat(space)])
        list = await phone.core.netSpaceInvites()
        XCTAssertTrue(list.isEmpty)
        XCTAssertNotNil(phone.core.store.netChat(id))

        // Ablehnen scheitert erst (bleibt stehen), dann weg; zurückgezogen verschwindet sie auch.
        invite.chatId = "!inv2:bridge.meshup.invalid"
        try await bridgeSends(bridge, phone, [.chat(invite)])
        let second = NetIds.chat(bridge.key, invite.chatId)
        async let failed = phone.core.answerNetSpaceInvite(second, accept: false)
        _ = try await answer(bridge, phone, "community_invite_decline", error: NetError(code: "network_error"))
        error = await failed
        XCTAssertEqual(error, .refused(NetError(code: "network_error")))
        list = await phone.core.netSpaceInvites()
        XCTAssertEqual(list.map(\.id), [second])
        async let declined = phone.core.answerNetSpaceInvite(second, accept: false)
        _ = try await answer(bridge, phone, "community_invite_decline")
        error = await declined
        XCTAssertNil(error)
        list = await phone.core.netSpaceInvites()
        XCTAssertTrue(list.isEmpty)
        try await bridgeSends(bridge, phone, [.chat(invite), .chatGone(chatId: invite.chatId, reason: nil)])
        list = await phone.core.netSpaceInvites()
        XCTAssertTrue(list.isEmpty)
    }

    func testMediaAndPresenceSwitches() async throws {
        let (phone, bridge) = try await paired()
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.dmWith = Self.anna
        try await bridgeSends(bridge, phone, [.chat(dm)])
        let chat = NetIds.chat(bridge.key, dm.chatId)

        func photo(_ n: UInt8) async throws -> String {
            let offer = FileOffer(fileId: Data(repeating: n, count: 16), name: "Foto.jpg", mime: "image/jpeg", size: 1000, chunkSize: 262_144,
                                  key: Data(repeating: 7, count: 32), hashes: Data())
            var m = MessagePayload(id: "p\(n)", sentAt: Store.now(), text: "")
            m.file = offer
            var ev = NetEvent(chatId: dm.chatId, eventId: "$p\(n)", sender: Self.anna, at: Store.now())
            ev.inner = try Payload.message(m).encode()
            try await bridgeSends(bridge, phone, [.event(ev)])
            return offer.idHex
        }
        var auto = await phone.core.netMediaAuto
        XCTAssertTrue(auto)
        let first = try await photo(1)
        XCTAssertEqual(phone.core.store.file(first)?.wanted, true)
        await phone.core.setNetMediaAuto(false)
        auto = await phone.core.netMediaAuto
        XCTAssertFalse(auto)
        let second = try await photo(2)
        XCTAssertEqual(phone.core.store.file(second)?.wanted, false, "erst auf Antippen")

        // Online-Status: nur, wenn eingeschaltet und nicht über den Datenschutz verborgen.
        let presence = NetPresence(ghostId: Self.anna, online: true).encode()
        await phone.core.onNetFrame(bridge.key, NetFrame.presence, presence)
        var seen = await phone.core.netPresence(chat)
        XCTAssertEqual(seen?.online, true)
        await phone.core.setNetPresence(false)
        seen = await phone.core.netPresence(chat)
        XCTAssertNil(seen)
        await phone.core.onNetFrame(bridge.key, NetFrame.presence, presence)
        seen = await phone.core.netPresence(chat)
        XCTAssertNil(seen)
        await phone.core.setNetPresence(true)
        await phone.core.setOpenChat(chat)
        var watched = await phone.core.netWatchedChat
        XCTAssertEqual(watched, chat)
        var privacy = await phone.core.privacy
        privacy.lastSeen = .nobody
        privacy.online = .sameAsLastSeen
        await phone.core.setPrivacy(privacy)
        watched = await phone.core.netWatchedChat
        XCTAssertNil(watched, "wer seinen Online-Status niemandem zeigt, tauscht ihn auch im Netz nicht aus")
        privacy.online = .everyone
        await phone.core.setPrivacy(privacy)
        watched = await phone.core.netWatchedChat
        XCTAssertEqual(watched, chat)
        await phone.core.setOpenChat(nil)
    }
}

/// Die erfundene Bridge der UI-Tests (NetTestBridge) hält sich an dieselben Regeln wie die echte.
final class NetTestBridgeTests: XCTestCase {
    private func wait(_ what: String, _ done: () async -> Bool) async throws {
        for _ in 0..<200 {
            if await done() { return }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTFail(what)
    }

    func testPairsAnswersAndUpdates() async throws {
        let phone = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await phone.setProfileName("Dominic")
        let bridge = try NetTestBridge(phone: phone)
        let task = Task.detached { await bridge.run() }
        defer { task.cancel() }
        try await wait("Chats") { await phone.netChatList().count >= 4 }
        let chats = await phone.netChatList()
        let family = try XCTUnwrap(chats.first { $0.title == "Familie" }), club = try XCTUnwrap(chats.first { $0.kind == "space" })
        XCTAssertEqual(family.members.count, 3)
        try await wait("Einladung") { await phone.netSpaceInvites().map(\.name) == ["Chor"] }
        try await wait("Nachricht") { await phone.messages(chat: family.id).map(\.text) == ["Bis Sonntag!"] }
        let options = await phone.netManageOptions(family.id)
        XCTAssertTrue(options.settings && options.members.kick && options.members.ban && options.members.admins)

        let ben = try XCTUnwrap(family.members.first { $0.name == "Ben Beispiel" })
        var error = await phone.netMemberAction(family.id, member: ben.key, .ban)
        XCTAssertNil(error)
        var now = await phone.netChat(family.id)
        XCTAssertEqual(now?.banned?.map(\.key), [ben.key])
        error = await phone.inviteNetIdentifier(family.id, "+4917044444")
        XCTAssertNil(error)
        now = await phone.netChat(family.id)
        XCTAssertTrue(now?.members.contains { $0.name == "Dora Probe" } == true)

        let people = await phone.netMemberCandidates(club.id)
        XCTAssertEqual(people.people.map(\.name), ["Ben Beispiel", "Cara Test", "Dora Probe"])
        let group = try await phone.createNetGroup(space: club.id, name: "Ausflug", participants: [people.people[0]]).get()
        now = await phone.netChat(group)
        XCTAssertEqual(now?.parent, club.id)
        let invites = await phone.netSpaceInvites()
        error = await phone.answerNetSpaceInvite(try XCTUnwrap(invites.first).id, accept: true)
        XCTAssertNil(error)
        try await wait("Chor") { await phone.netChatList().contains { $0.title == "Chor" } }
        let link = try await phone.netInviteLink(club.id, reset: true).get()
        XCTAssertTrue(link.resettable)
    }
}
