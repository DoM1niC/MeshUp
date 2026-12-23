import Foundation

// Regeln der verbundenen Netze ohne Datenbank, damit sie sich testen lassen – wie networks/NetReceipts.kt, NetReadMarks.kt,
// NetStories.kt, NetSearch.kt und NetCommunity.kt der App.

/// Ghost-IDs der Bridge („@whatsapp_49170…:bridge.meshup.invalid“) – Ergänzungen zu NetIds.
extension NetIds {
    private static let networkPattern = "^[a-z0-9]{1,32}$"

    public static func isGhostId(_ ghostId: String) -> Bool {
        guard ghostId.hasPrefix("@"), ghostId.hasSuffix(":\(server)") else { return false }
        let local = localpart(ghostId, "@")
        return !local.isEmpty && !local.hasSuffix("_")
    }

    /// Netz einer Ghost-ID („@whatsapp_lid-1:…“ → „whatsapp“); nil, wenn sie keins erkennen lässt.
    public static func networkOf(_ ghostId: String) -> String? {
        let local = localpart(ghostId, "@")
        guard let underscore = local.firstIndex(of: "_") else { return nil }
        let net = local[..<underscore].lowercased()
        return net.range(of: networkPattern, options: .regularExpression) != nil ? net : nil
    }

    /// Gehört [ghostId] ins Netz [network]? Lässt die ID kein Netz erkennen, zählt sie dazu.
    public static func inNetwork(_ ghostId: String, _ network: String) -> Bool { (networkOf(ghostId) ?? network) == network }

    /// Ghost-ID der Bridge zu einer Kontakt-ID (`x:<b8>:<netz>:<id>` → „@<netz>_<id>:bridge.meshup.invalid“), soweit umkehrbar.
    public static func ghostIdOf(_ id: String) -> String? {
        guard isExternal(id) else { return nil }
        let parts = id.dropFirst(prefix.count).split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 3, parts[1].range(of: networkPattern, options: .regularExpression) != nil, !parts[2].isEmpty,
              parts[2].range(of: "^[0-9a-f]{32}$", options: .regularExpression) == nil else { return nil }
        return "@\(parts[1])_\(parts[2]):\(server)"
    }
}

/// Lesebestätigungen in Netz-Gruppen (NetReceipts.kt, NetReadMarks.kt): Haken erst blau, wenn alle gelesen haben.
public enum NetReceiptRules {
    /// Höchstens so viele eigene Nachrichten prüft eine Bestätigung.
    public static let maxMessages = 200

    /// Rückt eine Bestätigung bis zur Nachricht von [time] den Stand vor? Nur nach vorn.
    public static func advances(current: Int64?, time: Int64) -> Bool { current == nil || time > current! }

    /// Zeitpunkt einer Bestätigung: die gemeldete Zeit, wenn sie plausibel ist, sonst die Ankunft.
    public static func timeOf(_ at: Int64, now: Int64) -> Int64 { (1...max(1, now)).contains(at) ? at : now }

    /// Seit wann die Mitglieder zählen: Bekannte behalten ihren Wert, neue zählen erst für eigene Nachrichten nach [mark];
    /// kannte die App noch keine Mitglieder, zählen alle von Anfang an (0).
    public static func joinedAt(previous: [String: Int64], members: some Collection<String>, mark: Int64) -> [String: Int64] {
        var out = [String: Int64]()
        for m in members { out[m] = previous.isEmpty ? 0 : (previous[m] ?? mark) }
        return out
    }

    /// Zeit der neuesten der [pending] eigenen Nachrichten, die alle gelesen haben (nil = keine). Ältere sind immer zuerst von
    /// allen gelesen – darum genügt eine Suche durch Halbieren.
    public static func newestReadByAll(_ pending: [Int64], readByAll: (Int64) -> Bool) -> Int64? {
        let times = Array(Set(pending)).sorted(by: >)
        var lo = 0
        var hi = times.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if readByAll(times[mid]) { hi = mid } else { lo = mid + 1 }
        }
        return lo < times.count ? times[lo] : nil
    }

    /// Haben bei der eigenen Nachricht von [time] alle gelesen? Es zählt jedes Mitglied ([joins]: Mitglied → seit wann), das
    /// beim Senden schon dabei war, mit seinem Lesestand ([marks]: Mitglied → gelesen bis).
    public static func readByAll(_ time: Int64, joins: [String: Int64], marks: [String: Int64]) -> Bool {
        joins.allSatisfy { member, joined in joined >= time || (marks[member] ?? Int64.min) >= time }
    }

    /// Eigene weitere Nummern bei einer Bridge als Ghost-IDs („@whatsapp_<Login-ID>:bridge.meshup.invalid“) je Netz.
    public static func ownLoginGhosts(_ logins: [NetLogin]) -> [(network: String, ghostId: String)] {
        var seen = Set<String>()
        var out = [(network: String, ghostId: String)]()
        for l in logins where !l.login.isEmpty && !l.network.isEmpty {
            let ghost = "@\(l.network.lowercased())_\(l.login):\(NetIds.server)"
            guard NetIds.isGhostId(ghost), seen.insert(l.network + "|" + ghost).inserted else { continue }
            out.append((l.network, ghost))
        }
        return out
    }

    /// Dieselben Logins als Telefonnummer, wie sie in den Kennungen eines Ghosts steht („tel:+49…“).
    public static func ownPhoneIdentifiers(_ logins: [NetLogin]) -> [String] {
        var out = [String]()
        for l in logins {
            for raw in [l.phone, l.login].compactMap({ $0 }) {
                let s = raw.trimmingCharacters(in: .whitespaces)
                guard s.range(of: #"^\+?[0-9][0-9 ()./-]{5,30}$"#, options: .regularExpression) != nil else { continue }
                let id = "tel:+" + s.filter(\.isNumber)
                if !out.contains(id) { out.append(id) }
            }
        }
        return out
    }
}

/// Status aus dem Netz (NetStories.kt).
public enum NetStoryRules {
    public static let feature = "status.v1"
    public static let kindStatus = "status"

    /// Lokale ID eines Status aus dem Netz: stabil aus Bridge und Ereignis-ID, nur Buchstaben und Ziffern.
    public static func storyId(bridge: String, eventId: String) -> String {
        "n" + String(Crypto.sha256(Data("\(bridge)|\(eventId)".utf8)).hex.prefix(31))
    }

    /// Status aus dem Netz, den ein eigenes Gerät nachreicht (Payload.OwnNetStory): Verfasser (Kontakt im Netz bzw. das eigene Konto
    /// [myKey]) und Status-Chat gehören zur Bridge, die Ereignis-ID ist vernünftig.
    static func fromOwnDevice(bridge: String, author: String, chat: String, event: String, myKey: String) -> Bool {
        guard bridge.count == 64, !event.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, event.count <= 255 else { return false }
        let prefix = NetIds.prefix + NetIds.bridgeTag(bridge) + ":"
        return chat.hasPrefix(prefix) && (author == myKey || author.hasPrefix(prefix))
    }

    /// Ablauf: 24 Stunden ab der Zeit des Netzes ([at], höchstens jetzt).
    public static func expiresAt(_ at: Int64, now: Int64) -> Int64 { ((1...max(1, now)).contains(at) ? at : now) + StoryRules.ttlMs }

    /// Hintergrund eines Text-Status: jede Farbe des Netzes, immer deckend; ohne Angabe die erste von MeshUp.
    public static func background(_ argb: Int) -> Int {
        argb == 0 ? StoryRules.backgrounds[0] : Int(Int32(bitPattern: UInt32(truncatingIfNeeded: argb) | 0xFF00_0000))
    }

    /// Schrift (0 normal, 1 Serifen, 2 Schreibschrift); Unbekanntes wird normal.
    public static func font(_ font: Int) -> Int { (0..<StoryRules.fonts).contains(font) ? font : 0 }

    /// Link-Funktion der Bridge: Linkvorschau in eigenen Text-Status (Bridge-Link 1.10).
    public static let previewFeature = "statuspreview.v1"

    /// Darf ein eigener Status an dieses Netz einer Bridge? Gekoppelt, status.v1, das Netz darf Status senden (caps
    /// „statusSend“) und ein Login dort ist nicht abgemeldet bzw. gesperrt.
    public static func canSend(paired: Bool, features: [String], networkCaps: String?, loginStates: [String]) -> Bool {
        paired && features.contains(feature) && (NetCommunityRules.json(networkCaps)?["statusSend"] as? Bool) == true
            && loginStates.contains(where: loginCanSend)
    }

    /// Kann ein Login in diesem Zustand einen Status senden?
    public static func loginCanSend(_ state: String) -> Bool { !goneStates.contains(state) }

    /// Kennung der Sendung eines eigenen Status: die erste die Status-ID, jede weitere (je eigener Nummer) mit Zusatz.
    public static func statusTxn(_ storyId: String, suffix: String?) -> String {
        guard let suffix, !suffix.isEmpty else { return storyId }
        return storyId + txnSeparator + suffix
    }

    /// Status-ID zur Kennung einer Sendung ([statusTxn]).
    public static func storyOfTxn(_ txn: String) -> String {
        txn.range(of: txnSeparator).map { String(txn[..<$0.lowerBound]) } ?? txn
    }

    /// Der Status-Chat für [login] unter den bekannten eines Netzes: der mit diesem Login; mit nur einem Login auch einer
    /// ohne Login. nil = die Bridge muss ihn anlegen bzw. nennen (status_chat).
    static func statusChatFor(_ chats: [NetChatInfo], login: String, loginCount: Int) -> NetChatInfo? {
        chats.first { $0.login == login } ?? (loginCount <= 1 ? chats.first { $0.login == nil } : nil)
    }

    private static let txnSeparator = "~"
    private static let goneStates: Set<String> = ["LOGGED_OUT", "BAD_CREDENTIALS"]
}

/// Ziel für eigene Status im Netz (Networks.StatusTarget): ein Netz einer Bridge mit den Logins, die senden können.
public struct NetStatusTarget: Sendable, Equatable, Identifiable {
    public var bridge: String
    public var network: String
    public var name: String
    public var logins: [String]

    public var id: String { "\(bridge)/\(network)" }
}

/// Neuer Chat und Suche im Netz (NetSearch.kt, Networks.contacts/startChat).
public enum NetSearchRules {
    public static let feature = "search.v1"
    public static let command = "search_users"
    public static let minQuery = 2
    public static let maxQuery = 100
    public static let maxResults = 50

    /// Suche, wie sie an die Bridge geht; nil = zu kurz (nicht fragen).
    public static func clean(_ query: String?) -> String? {
        guard let q = query?.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
        let cut = String(q.prefix(maxQuery)).trimmingCharacters(in: .whitespacesAndNewlines)
        return cut.count >= minQuery ? cut : nil
    }

    /// Was unter dem Namen steht: Telefonnummer, Matrix-ID bzw. die erste andere Kennung ohne ihr Schema.
    public static func line(_ identifiers: [String]) -> String? {
        for id in identifiers {
            if id.hasPrefix("tel:") { return String(id.dropFirst(4)) }
            if id.hasPrefix("matrix:u/") { return "@" + id.dropFirst(9) }
            if id.hasPrefix("mailto:") { return String(id.dropFirst(7)) }
            if let colon = id.firstIndex(of: ":") {
                let rest = id[id.index(after: colon)...]
                if !rest.isEmpty { return String(rest) }
            } else if !id.isEmpty {
                return id
            }
        }
        return nil
    }

    /// Kontakte bzw. Treffer aus der Antwort der Bridge („contacts“ bzw. „results“): nur gültige Ghost-IDs im Netz, jede einmal;
    /// ohne Namen gilt die erste Kennung (ohne „tel:“).
    public static func parse(_ list: [Any]?, bridge: String, network: String, limit: Int = .max) -> [NetPerson] {
        var seen = Set<String>()
        var out = [NetPerson]()
        for e in list ?? [] {
            guard out.count < limit, let o = e as? [String: Any] else { continue }
            guard let ghostId = (o["ghostId"] as? String)?.trimmingCharacters(in: .whitespaces), !ghostId.isEmpty, NetIds.isGhostId(ghostId) else { continue }
            if !network.isEmpty && !NetIds.inNetwork(ghostId, network) { continue }
            guard seen.insert(ghostId).inserted else { continue }
            let ids = ((o["identifiers"] as? [Any]) ?? []).compactMap { $0 as? String }.filter { !$0.isEmpty }.prefix(16)
            let rawName = (o["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let name = !rawName.isEmpty ? String(rawName.prefix(Messenger.maxName)) : ids.first.map { $0.hasPrefix("tel:") ? String($0.dropFirst(4)) : $0 }
            guard let name else { continue }
            var p = NetPerson(id: NetIds.ghost(bridge, network, ghostId), bridge: bridge, network: network, ghostId: ghostId, name: name)
            p.identifiers = Array(ids)
            p.remoteId = (o["remoteId"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            p.avatar = (o["avatar"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            p.isBot = o["isBot"] as? Bool ?? false
            p.favorite = o["favorite"] as? Bool ?? false
            p.chatId = (o["chatId"] as? String).flatMap { $0.isEmpty ? nil : NetIds.chat(bridge, $0) }
            out.append(p)
        }
        return out
    }

    /// Kennung für create_dm: die Telefonnummer, sonst die ID im Netz, sonst die Ghost-ID.
    public static func identifier(_ p: NetPerson) -> String {
        p.identifiers.first { $0.hasPrefix("tel:") }.map { String($0.dropFirst(4)) } ?? p.remoteId ?? p.ghostId
    }
}

/// Kontakt aus der Kontaktliste bzw. Suche eines Netzes (Networks.NetContact, NetSearch.Hit).
public struct NetPerson: Sendable, Equatable, Identifiable, Codable {
    /// x:-ID hier.
    public var id: String
    public var bridge: String
    public var network: String
    public var ghostId: String
    public var name: String
    public var identifiers: [String] = []
    public var remoteId: String?
    public var avatar: String?
    public var isBot = false
    public var favorite = false
    /// x:-ID des schon bestehenden Einzelchats laut Bridge (Suche).
    public var chatId: String?

    public init(id: String, bridge: String, network: String, ghostId: String, name: String) {
        self.id = id
        self.bridge = bridge
        self.network = network
        self.ghostId = ghostId
        self.name = name
    }

    /// Nummer bzw. Kennung unter dem Namen.
    public var line: String? { NetSearchRules.line(identifiers) }
}

/// Communitys aus den Netzen (NetCommunity.kt): Spaces, ihre Gruppen und die Befehle, die das Netz kann.
public enum NetCommunityRules {
    public static let feature = "community.v1"
    public static let kindSpace = "space"
    public static let groupsCommand = "community_groups"
    public static let joinCommand = "community_join"
    public static let previewGroups = 3
    private static let cagSuffix = "+cag"

    /// Ankündigungsgruppe: defaultSub laut Bridge, sonst die Kennung „…+cag“ der Fähigkeiten.
    public static func isAnnouncement(_ c: NetChatInfo) -> Bool {
        if c.defaultSub { return true }
        guard let caps = c.caps, caps.contains("\"id\""), let o = json(caps), let id = o["id"] as? String else { return false }
        return id.hasSuffix(cagSuffix)
    }

    /// Verwaltet das Netz Communitys (community.v1 und caps.community)?
    public static func supported(features: [String], networkCaps: String?) -> Bool {
        features.contains(feature) && (json(networkCaps)?["community"] as? Bool) == true
    }

    /// Befehle laut caps.communityCmds; nil = Liste fehlt (ältere Bridge bzw. WhatsApp).
    public static func commands(_ networkCaps: String?) -> Set<String>? {
        guard let list = json(networkCaps)?["communityCmds"] as? [Any] else { return nil }
        return Set(list.compactMap { $0 as? String })
    }

    /// „Beitreten“ für nicht beigetretene Gruppen nur, wo das Netz community_join nennt.
    public static func canJoin(features: [String], networkCaps: String?) -> Bool {
        supported(features: features, networkCaps: networkCaps) && commands(networkCaps)?.contains(joinCommand) == true
    }

    /// Antwort auf community_groups (Chat-IDs der Bridge werden x:-IDs); kaputte Einträge fallen weg.
    public static func parseGroups(_ data: [String: Any]?, bridge: String) -> [NetCommunityGroup] {
        var seen = Set<String>()
        var out = [NetCommunityGroup]()
        for e in (data?["groups"] as? [Any]) ?? [] {
            guard let o = e as? [String: Any], let id = (o["id"] as? String), !id.isEmpty, seen.insert(id).inserted else { continue }
            let chat = (o["chatId"] as? String).flatMap { $0.isEmpty ? nil : NetIds.chat(bridge, $0) }
            let avatar = (o["avatar"] as? String).flatMap { $0.hasPrefix("mxc://") && $0.count <= 2048 ? $0 : nil }
            out.append(NetCommunityGroup(id: id, chat: chat, name: ((o["name"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
                                         defaultSub: o["defaultSub"] as? Bool ?? false, joined: o["joined"] as? Bool ?? false, avatar: avatar))
        }
        return out
    }

    /// Übersicht wie bei WhatsApp: je Community (Space) ihre Ankündigungen und beigetretenen Gruppen (Chats mit parent);
    /// [activity] = letzte Aktivität je Chat. Communitys mit Neuem zuerst, dann nach Namen.
    public static func overview(_ chats: [NetChatInfo], activity: [String: Int64]) -> [NetCommunityBlock] {
        let byParent = Dictionary(grouping: chats.filter { !$0.hidden && $0.parent != nil && !$0.isDirect }, by: { $0.parent! })
        return chats.filter { $0.kind == kindSpace }.map { space in
            let children = (byParent[space.id] ?? []).sorted { (activity[$0.id] ?? 0) > (activity[$1.id] ?? 0) }
            let announcement = children.first(where: isAnnouncement)
            let groups = children.filter { $0.id != announcement?.id }
            let last = ([space] + children).map { activity[$0.id] ?? $0.createdAt }.max() ?? space.createdAt
            return NetCommunityBlock(space: space, announcements: announcement, groups: groups, lastActivity: last)
        }.sorted {
            $0.lastActivity != $1.lastActivity ? $0.lastActivity > $1.lastActivity : $0.space.title.lowercased() < $1.space.title.lowercased()
        }
    }

    static func json(_ text: String?) -> [String: Any]? {
        guard let text, !text.isEmpty else { return nil }
        return (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any]
    }
}

/// Eine Gruppe einer Community laut Bridge (NetCommunity.RemoteGroup): [id] = Kennung im Netz, [chat] = x:-ID, wenn bekannt.
public struct NetCommunityGroup: Sendable, Equatable, Identifiable {
    public var id: String
    public var chat: String?
    public var name: String
    public var defaultSub: Bool
    public var joined: Bool
    public var avatar: String?
}

/// Eine Community aus einem Netz für die Übersicht (NetCommunity.Block): der Space, seine Ankündigungen und Gruppen hier.
public struct NetCommunityBlock: Sendable, Equatable, Identifiable {
    public var space: NetChatInfo
    public var announcements: NetChatInfo?
    /// Übrige beigetretene Gruppen, neueste zuerst.
    public var groups: [NetChatInfo]
    public var lastActivity: Int64

    public var id: String { space.id }
    public var preview: [NetChatInfo] { Array(groups.prefix(NetCommunityRules.previewGroups)) }
}
