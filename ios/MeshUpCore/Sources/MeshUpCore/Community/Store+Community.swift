import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Communitys, Broadcast-Listen und Netze: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static var communityMigrations: [(name: String, statements: [String])] { broadcastMigrations + socialPeerMigrations + meshCommunityMigrations }

    /// MeshUp-Communitys (docs/communities-meshup.md „Daten“): Communitys samt Vertrauensdaten, ihre Admins, die Gruppen laut Stand
    /// und Einladungen.
    static let meshCommunityMigrations: [(name: String, statements: [String])] = [
        (name: "community-1", statements: [
            """
            CREATE TABLE IF NOT EXISTS cm_communities(
              id TEXT PRIMARY KEY, name TEXT NOT NULL DEFAULT '', description TEXT, version INTEGER NOT NULL DEFAULT 0,
              active INTEGER NOT NULL DEFAULT 1, archived INTEGER NOT NULL DEFAULT 0, avatar_hash BLOB, avatar BLOB, trust BLOB,
              created_at INTEGER NOT NULL DEFAULT 0)
            """,
            """
            CREATE TABLE IF NOT EXISTS cm_admins(
              community TEXT NOT NULL, key TEXT NOT NULL, name TEXT NOT NULL DEFAULT '', PRIMARY KEY(community, key))
            """,
            """
            CREATE TABLE IF NOT EXISTS cm_groups(
              community TEXT NOT NULL, group_id TEXT NOT NULL, name TEXT NOT NULL DEFAULT '', admins TEXT NOT NULL DEFAULT '',
              members INTEGER NOT NULL DEFAULT 0, announcement INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL DEFAULT 0,
              thumb_hash BLOB, thumb BLOB, PRIMARY KEY(community, group_id))
            """,
            "CREATE INDEX IF NOT EXISTS cm_groups_group ON cm_groups(group_id)",
            """
            CREATE TABLE IF NOT EXISTS cm_invites(
              id TEXT PRIMARY KEY, community TEXT NOT NULL, outgoing INTEGER NOT NULL DEFAULT 0, peer TEXT NOT NULL,
              peer_name TEXT NOT NULL DEFAULT '', name TEXT NOT NULL DEFAULT '', description TEXT, avatar BLOB,
              members INTEGER NOT NULL DEFAULT 0, announcement TEXT, secret TEXT, state INTEGER NOT NULL DEFAULT 0,
              sent_at INTEGER NOT NULL DEFAULT 0, until INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL DEFAULT 0)
            """,
            "CREATE INDEX IF NOT EXISTS cm_invites_community ON cm_invites(community)",
        ]),
    ]

    // ---------------------------------------------------------------- Communitys

    func community(_ id: String) -> CommunityInfo? {
        guard let r = (try? db.query("SELECT * FROM cm_communities WHERE id = ?", [.text(id)]))?.first else { return nil }
        return communityInfo(r)
    }

    func communities() -> [CommunityInfo] {
        ((try? db.query("SELECT * FROM cm_communities ORDER BY created_at")) ?? []).compactMap(communityInfo)
    }

    private func communityInfo(_ r: SQLiteDatabase.Row) -> CommunityInfo? {
        guard let id = r.text("id") else { return nil }
        var c = CommunityInfo(id: id, name: r.text("name") ?? "", version: r.int("version"), createdAt: r.int("created_at"))
        c.description = r.text("description")
        c.active = r.bool("active")
        c.archived = r.bool("archived")
        c.avatarHash = r.blob("avatar_hash")
        c.admins = ((try? db.query("SELECT key, name FROM cm_admins WHERE community = ? ORDER BY key", [.text(id)])) ?? []).compactMap { a in
            a.text("key").map { GroupMemberInfo(key: $0, name: a.text("name") ?? "", admin: true) }
        }
        c.groups = communityGroups(id)
        return c
    }

    func communityGroups(_ id: String) -> [CommunityGroupEntry] {
        let rows = (try? db.query("SELECT * FROM cm_groups WHERE community = ? ORDER BY announcement DESC, position", [.text(id)])) ?? []
        return rows.compactMap { g in
            guard let groupId = g.text("group_id") else { return nil }
            return CommunityGroupEntry(groupId: groupId, name: g.text("name") ?? "", admins: (g.text("admins") ?? "").split(separator: ",").map(String.init),
                                       members: Int(g.int("members")), announcement: g.bool("announcement"), position: Int(g.int("position")),
                                       thumbHash: g.blob("thumb_hash"))
        }
    }

    /// Community speichern – Admins und Gruppen ersetzen; Bild, Vorschaubilder und Vertrauensdaten bleiben.
    func saveCommunity(_ c: CommunityInfo) {
        try? db.transaction {
            try db.execute("""
                INSERT INTO cm_communities(id, name, description, version, active, archived, avatar_hash, created_at) VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET name = excluded.name, description = excluded.description, version = excluded.version,
                  active = excluded.active, archived = excluded.archived, avatar_hash = excluded.avatar_hash
                """, [.text(c.id), .text(c.name), .optionalText(c.description), .int(c.version), .bool(c.active), .bool(c.archived),
                      c.avatarHash.map { .blob($0) } ?? .null, .int(c.createdAt)])
            try db.execute("DELETE FROM cm_admins WHERE community = ?", [.text(c.id)])
            for a in c.admins {
                try db.execute("INSERT OR REPLACE INTO cm_admins(community, key, name) VALUES(?, ?, ?)", [.text(c.id), .text(a.key), .text(a.name)])
            }
            let keep = Set(c.groups.map(\.groupId))
            for old in communityGroups(c.id) where !keep.contains(old.groupId) {
                try db.execute("DELETE FROM cm_groups WHERE community = ? AND group_id = ?", [.text(c.id), .text(old.groupId)])
            }
            for g in c.groups {
                try db.execute("""
                    INSERT INTO cm_groups(community, group_id, name, admins, members, announcement, position, thumb_hash) VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(community, group_id) DO UPDATE SET name = excluded.name, admins = excluded.admins, members = excluded.members,
                      announcement = excluded.announcement, position = excluded.position,
                      thumb = CASE WHEN cm_groups.thumb_hash IS excluded.thumb_hash THEN cm_groups.thumb ELSE NULL END,
                      thumb_hash = excluded.thumb_hash
                    """, [.text(c.id), .text(g.groupId), .text(g.name), .text(g.admins.joined(separator: ",")), .int(Int64(g.members)),
                          .bool(g.announcement), .int(Int64(g.position)), g.thumbHash.map { .blob($0) } ?? .null])
            }
        }
    }

    func deleteCommunity(_ id: String) {
        try? db.transaction {
            for sql in ["DELETE FROM cm_communities WHERE id = ?", "DELETE FROM cm_admins WHERE community = ?", "DELETE FROM cm_groups WHERE community = ?"] {
                try db.execute(sql, [.text(id)])
            }
        }
    }

    func communityAvatar(_ id: String) -> Data? {
        (try? db.query("SELECT avatar FROM cm_communities WHERE id = ?", [.text(id)]))?.first?.blob("avatar")
    }

    func setCommunityAvatar(_ id: String, _ data: Data?) {
        try? db.execute("UPDATE cm_communities SET avatar = ? WHERE id = ?", [data.map { .blob($0) } ?? .null, .text(id)])
    }

    func communityTrust(_ id: String) -> GroupTrust? {
        GroupTrust.decode((try? db.query("SELECT trust FROM cm_communities WHERE id = ?", [.text(id)]))?.first?.blob("trust"))
    }

    func saveCommunityTrust(_ id: String, _ trust: GroupTrust) {
        try? db.execute("UPDATE cm_communities SET trust = ? WHERE id = ?", [.blob(trust.encode()), .text(id)])
    }

    /// Communitys, deren Stand die Gruppe [groupId] nennt (als Ankündigungsgruppe bzw. verknüpft).
    func communitiesNaming(_ groupId: String) -> [(community: String, announcement: Bool)] {
        ((try? db.query("SELECT community, announcement FROM cm_groups WHERE group_id = ?", [.text(groupId)])) ?? []).compactMap { r in
            r.text("community").map { ($0, r.bool("announcement")) }
        }
    }

    func communityGroupThumb(_ id: String, _ groupId: String) -> Data? {
        (try? db.query("SELECT thumb FROM cm_groups WHERE community = ? AND group_id = ?", [.text(id), .text(groupId)]))?.first?.blob("thumb")
    }

    func setCommunityGroupThumb(_ id: String, _ groupId: String, _ data: Data?) {
        try? db.execute("UPDATE cm_groups SET thumb = ? WHERE community = ? AND group_id = ?", [data.map { .blob($0) } ?? .null, .text(id), .text(groupId)])
    }

    func setCommunityGroupMembers(_ id: String, _ groupId: String, _ members: Int) {
        try? db.execute("UPDATE cm_groups SET members = ? WHERE community = ? AND group_id = ?", [.int(Int64(members)), .text(id), .text(groupId)])
    }

    // ---------------------------------------------------------------- Einladungen

    func communityInvites() -> [CommunityInviteInfo] {
        ((try? db.query("SELECT * FROM cm_invites ORDER BY sent_at DESC")) ?? []).compactMap(Store.communityInvite)
    }

    func communityInvite(_ id: String) -> CommunityInviteInfo? {
        (try? db.query("SELECT * FROM cm_invites WHERE id = ?", [.text(id)]))?.first.flatMap(Store.communityInvite)
    }

    func communityInvites(of community: String, outgoing: Bool) -> [CommunityInviteInfo] {
        ((try? db.query("SELECT * FROM cm_invites WHERE community = ? AND outgoing = ? ORDER BY sent_at DESC",
                        [.text(community), .bool(outgoing)])) ?? []).compactMap(Store.communityInvite)
    }

    private static func communityInvite(_ r: SQLiteDatabase.Row) -> CommunityInviteInfo? {
        guard let id = r.text("id"), let community = r.text("community"), let peer = r.text("peer") else { return nil }
        return CommunityInviteInfo(id: id, communityId: community, outgoing: r.bool("outgoing"), peerKey: peer, peerName: r.text("peer_name") ?? "",
                                   name: r.text("name") ?? "", description: r.text("description"), members: Int(r.int("members")),
                                   announcement: r.text("announcement"), secret: r.text("secret"),
                                   state: CommunityInviteInfo.State(rawValue: Int(r.int("state"))) ?? .open, sentAt: r.int("sent_at"),
                                   until: r.int("until"), updatedAt: r.int("updated_at"))
    }

    /// Einladung speichern; [avatar] = Bild der Community (nur eingehend, nil = so lassen).
    func saveCommunityInvite(_ i: CommunityInviteInfo, avatar: Data? = nil) {
        try? db.execute("""
            INSERT INTO cm_invites(id, community, outgoing, peer, peer_name, name, description, members, announcement, secret, state, sent_at, until,
                                   updated_at, avatar)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET peer_name = excluded.peer_name, name = excluded.name, description = excluded.description,
              members = excluded.members, state = excluded.state, until = excluded.until, updated_at = excluded.updated_at,
              avatar = COALESCE(excluded.avatar, cm_invites.avatar)
            """, [.text(i.id), .text(i.communityId), .bool(i.outgoing), .text(i.peerKey), .text(i.peerName), .text(i.name), .optionalText(i.description),
                  .int(Int64(i.members)), .optionalText(i.announcement), .optionalText(i.secret), .int(Int64(i.state.rawValue)), .int(i.sentAt),
                  .int(i.until), .int(i.updatedAt), avatar.map { .blob($0) } ?? .null])
    }

    func deleteCommunityInvite(_ id: String) {
        try? db.execute("DELETE FROM cm_invites WHERE id = ?", [.text(id)])
    }

    func communityInviteAvatar(_ id: String) -> Data? {
        (try? db.query("SELECT avatar FROM cm_invites WHERE id = ?", [.text(id)]))?.first?.blob("avatar")
    }
}
