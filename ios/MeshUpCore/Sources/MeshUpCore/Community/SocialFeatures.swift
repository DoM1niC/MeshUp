import Foundation

/// Fähigkeiten im Hello für Communitys und Feed (Hello.FEATURE_* der App) und was Gegenstellen davon nennen.
extension Messenger {
    /// MeshUp-Communitys (Stände, Beitritt über die Community).
    static let featureCommunities = 512
    /// Einladungen in Communitys als Anfrage (Message.communityInvite).
    static let featureCommunityInvites = 1024
    /// Zählstände in Ankündigungsgruppen (Community/Tallies.swift): Als Admin markiert iOS eigene Nachrichten (MessagePayload.tally)
    /// und verteilt den Stand (Tally); als Mitglied schickt es an Verfasser mit diesem Merkmal nur an die Admins. Gelernt auch aus
    /// markierten Nachrichten (ohne direkte Verbindung).
    static let featureAnnounceTally = 4096
    /// Feed: Beiträge an Follower.
    static let featureFeeds = 8192

    /// Was iOS davon verarbeitet – geht mit FEATURE_GROUP_SIGNATURES ins Hello (Messenger.helloFeatures): Communitys, Einladungen,
    /// Zählstände in Ankündigungsgruppen und Feed – alles wie die App.
    static let socialHelloFeatures = featureCommunities | featureCommunityInvites | featureAnnounceTally | featureFeeds

    /// Fähigkeiten von [key] laut letztem Hello (0 = unbekannt).
    func peerFeatures(_ key: String) -> Int { store.peerFeatures(key) }

    /// Signiert [key] Gruppenstände (FEATURE_GROUP_SIGNATURES)? Sonst nehmen die anderen seine Änderungen als Admin nicht an.
    public func signsGroups(_ key: String) -> Bool { peerFeatures(key) & 256 != 0 }

    /// Aus dem Hello einer Verbindung merken (peerConnected).
    func notePeerFeatures(_ key: String, _ features: Int) {
        guard key.isMeshKey, features >= 0 else { return }
        store.setPeerFeatures(key, features)
    }
}

extension Store {
    /// Fähigkeiten der Gegenstellen (aus dem Hello) – für Feed (automatisch folgen) und Zählstände.
    static let socialPeerMigrations: [(name: String, statements: [String])] = [
        (name: "social-peers-1", statements: [
            "CREATE TABLE IF NOT EXISTS social_peers(key TEXT PRIMARY KEY, features INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL DEFAULT 0)",
        ]),
    ]

    func peerFeatures(_ key: String) -> Int {
        Int((try? db.query("SELECT features FROM social_peers WHERE key = ?", [.text(key)]))?.first?.int("features") ?? 0)
    }

    func setPeerFeatures(_ key: String, _ features: Int) {
        try? db.execute("INSERT OR REPLACE INTO social_peers(key, features, at) VALUES(?, ?, ?)", [.text(key), .int(Int64(features)), .int(Store.now())])
    }
}

extension Messenger {
    /// Regelmäßig aus dem Housekeeping (alle 10 s): Feed und Communitys.
    func socialHousekeeping(tick: Int) async {
        await feedHousekeeping(tick: tick)
    }
}
