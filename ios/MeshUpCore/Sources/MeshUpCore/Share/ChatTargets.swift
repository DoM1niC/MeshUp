import Foundation

/// Abschnitt einer Chat-Auswahl (share.TargetSection der App, Teilen und Weiterleiten mit „Zuletzt kontaktiert“).
public enum TargetSection: Sendable, Equatable {
    /// „Zuletzt kontaktiert“: Chats, in die man selbst zuletzt geschrieben bzw. angerufen hat.
    case contacted
    /// „Weitere Chats“: alle übrigen nach letzter Aktivität.
    case chats
}

/// Ein Abschnitt mit seinen Chats.
public struct TargetGroup: Sendable, Equatable {
    public var section: TargetSection
    public var chats: [ChatSummary]

    public init(section: TargetSection, chats: [ChatSummary]) {
        self.section = section
        self.chats = chats
    }
}

/// Welche Chats in „Teilen mit …“ und „Weiterleiten an …“ stehen und in welcher Reihenfolge (share/ChatTargets.kt,
/// contactedFirst): oben bis zu [recentLimit] Chats, in die man selbst zuletzt geschrieben oder angerufen hat (neueste zuerst),
/// darunter alle übrigen nach letzter Aktivität. Nie dabei: gesperrte Chats (solange sie nicht entsperrt sind), verlassene
/// Gruppen (auch im Netz) und blockierte Kontakte. Auf dem iPhone steht jeder Kontakt schon als Chat in der Liste – einen
/// eigenen Abschnitt „Kontakte“ ohne Chat braucht es daher nicht.
public enum ChatTargets {
    /// ChatTargets.RECENT_LIMIT der App.
    public static let recentLimit = 8

    /// Darf [chat] Ziel sein? [inactiveNet] = verlassene bzw. beendete Netz-Chats, [locked] = gesperrte Chats; Pseudonym-Chats
    /// (anonyme Gruppen) nur mit [allowAnonymous] (forShare der App; Kurzbefehle und Widgets nie).
    public static func eligible(_ chat: ChatSummary, locked: Set<String>, inactiveNet: Set<String>, allowAnonymous: Bool = true) -> Bool {
        if locked.contains(chat.id) { return false }
        if chat.contact.blocked { return false }
        if let g = chat.group { return g.active && (allowAnonymous || !g.anonymous) }
        if chat.id.isNetChat { return !inactiveNet.contains(chat.id) }
        return true
    }

    /// Abschnitte für [chats] (Reihenfolge der Chatliste egal); [lastOwn] = Chat → letzte eigene Nachricht (ms).
    public static func sections(_ chats: [ChatSummary], lastOwn: [String: Int64], locked: Set<String> = [], inactiveNet: Set<String> = [],
                                limit: Int = recentLimit) -> [TargetGroup] {
        let rows = chats.filter { eligible($0, locked: locked, inactiveNet: inactiveNet) }
        let recent = rows.filter { lastOwn[$0.id] != nil }
            .enumerated()
            .sorted { a, b in
                let x = lastOwn[a.element.id] ?? 0, y = lastOwn[b.element.id] ?? 0
                return x != y ? x > y : a.offset < b.offset
            }
            .prefix(limit)
            .map(\.element)
        let recentIds = Set(recent.map(\.id))
        let others = rows.filter { !recentIds.contains($0.id) }
            .enumerated()
            .sorted { a, b in
                let x = activity(a.element), y = activity(b.element)
                return x != y ? x > y : a.offset < b.offset
            }
            .map(\.element)
        return [TargetGroup(section: .contacted, chats: recent), TargetGroup(section: .chats, chats: others)].filter { !$0.chats.isEmpty }
    }

    /// Abschnitte nach [query] gefiltert (Namen, ohne Groß-/Kleinschreibung); leere fallen weg.
    public static func filter(_ groups: [TargetGroup], query: String) -> [TargetGroup] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return groups }
        return groups.map { g in
            TargetGroup(section: g.section, chats: g.chats.filter { title($0).localizedCaseInsensitiveContains(q) })
        }.filter { !$0.chats.isEmpty }
    }

    /// Name eines Ziels: Gruppen- bzw. Listenname, sonst der des Kontakts.
    public static func title(_ chat: ChatSummary) -> String {
        chat.group?.name ?? chat.broadcast?.name ?? chat.contact.displayName
    }

    /// Letzte Aktivität: letzte Nachricht, sonst wann der Chat entstand.
    static func activity(_ chat: ChatSummary) -> Int64 {
        chat.last?.receivedAt ?? chat.contact.createdAt
    }
}

extension Store {
    /// Je Chat die Zeit der letzten eigenen Nachricht, eigene Anrufe eingeschlossen (MessageDao.lastOwnPerChat); Hinweise des
    /// Systems zählen nicht.
    func lastOwnPerChat() -> [String: Int64] {
        let rows = (try? db.query("""
            SELECT chat, MAX(sent_at) AS at FROM messages WHERE outgoing = 1 AND (kind != ? OR text LIKE 'call:%') GROUP BY chat
            """, [.int(Int64(MessageKind.system.rawValue))])) ?? []
        var out = [String: Int64]()
        for r in rows { if let chat = r.text("chat") { out[chat] = r.int("at") } }
        return out
    }
}

extension Messenger {
    /// Chat → wann man dort zuletzt selbst geschrieben bzw. angerufen hat – „Zuletzt kontaktiert“ beim Teilen und Weiterleiten.
    public func lastOwnPerChat() -> [String: Int64] { store.lastOwnPerChat() }

    /// Netz-Chats, die kein Ziel mehr sind (verlassen bzw. vom Netz beendet).
    public func inactiveNetChats() -> Set<String> {
        Set(store.netChats().filter { !$0.active }.map(\.id))
    }

    /// Einzelchat im Netz wird als Ziel gezeigt („Weiterleiten an …“): fehlendes Profilbild des Gegenübers holen
    /// (Networks.ensureShownAvatar). Kennt MeshUp noch keine Bildadresse, einmal die Info erfragen („ghost_info“) – die Bridge
    /// meldet das Bild dann mit dem NetGhost, und dessen Verarbeitung holt es für Kontakt und Chat; je Kontakt höchstens alle
    /// fünf Minuten (GHOST_REFRESH_EVERY_MS), damit Scrollen nicht ständig nachfragt.
    public func ensureShownNetAvatar(chat: String) async {
        guard chat.isNetChat, store.avatar(of: chat) == nil, let info = store.netChat(chat), info.isDirect, let peer = info.peer,
              let ghost = store.netGhost(peer) else { return }
        if let uri = ghost.avatar {
            fetchNetAvatar(ghost.bridge, uri: uri, owners: [peer, chat])
            return
        }
        let now = Date()
        if let asked = net.infoAsked[peer], now.timeIntervalSince(asked) < 300 { return }
        net.infoAsked[peer] = now
        _ = await netCommand(ghost.bridge, "ghost_info", ["ghostId": ghost.remoteId])
    }

    /// Ziele fürs Teilen und Weiterleiten in Abschnitten ([ChatTargets]); [includeLocked] = gesperrte Chats sind gerade entsperrt.
    public func chatTargets(includeLocked: Bool = false) -> [TargetGroup] {
        ChatTargets.sections(chats(), lastOwn: store.lastOwnPerChat(), locked: includeLocked ? [] : lockedChats(), inactiveNet: inactiveNetChats())
    }

    /// Datei einer eigenen Nachricht an einen weiteren Chat – mit demselben Manifest (ChatRepository.sendFileCopy der App): Beim
    /// Teilen an mehrere Chats wird ein Video bzw. eine Datei nur einmal vorbereitet und kopiert. Anders als beim Weiterleiten ohne
    /// „Weitergeleitet“, mit eigener Bildunterschrift und Albumangabe. nil = die Nachricht trägt keine fertige Datei.
    @discardableResult
    public func sendFileCopy(of messageId: String, in chat: String, to target: String, caption: String, album: AlbumInfo? = nil,
                             sentAt: Int64? = nil) async throws -> String? {
        guard let message = store.message(messageId, chat: chat), let ref = message.media?.file, message.media?.viewOnce == nil,
              var offer = await files.offer(fileId: ref.fileId) else { return nil }
        offer.width = ref.width
        offer.height = ref.height
        offer.durationMs = ref.durationMs
        offer.videoNote = ref.videoNote
        offer.gif = ref.gif
        offer.thumbnail = thumbnail(of: message)
        var media = MessageMedia()
        media.file = ref
        if let album { media.album = .init(id: album.id, index: album.index, count: album.count) }
        let attachments: [IncomingMedia.Attachment] = offer.thumbnail.map { [.init(kind: "thumb", data: $0)] } ?? []
        let finalOffer = offer
        return try await sendMediaMessage(to: target, text: caption, sentAt: sentAt, media: media, attachments: attachments) { p in
            p.file = finalOffer
            p.album = album
        }
    }

    /// Geteiltes an mehrere Chats (share/ShareSender.kt): je Chat dieselben Teile – mit [asAlbum] als Album (eigene Album-ID je Chat,
    /// Teil i mit sentAt = Start + i), sonst einzeln. Fotos gehen je Chat im Umschlag; Dateien (Videos, Fotos in Originalqualität,
    /// Dokumente) werden nur für den ersten Chat vorbereitet und kopiert, die übrigen bekommen dasselbe Manifest ([sendFileCopy]).
    /// Netz-Chats zuletzt: eine kleine .vcf/.ics ist dann schon Karte. Liefert, wie viele Teile nicht gesendet werden konnten.
    @discardableResult
    public func sendShared(_ items: [AlbumItem], to chats: [String], asAlbum: Bool) async -> Int {
        let list = Array(items.prefix(30))
        guard !list.isEmpty else { return 0 }
        let ordered = chats.filter { !$0.isNetChat } + chats.filter(\.isNetChat)
        let videos = list.filter(\.isVideo).count
        var first = [Int: (chat: String, id: String)]()
        var failed = 0
        for chat in ordered {
            let albumId = asAlbum && list.count > 1 ? UUID().uuidString.lowercased() : nil
            let start = Store.now()
            for (i, item) in list.enumerated() {
                let album = albumId.map { AlbumInfo(id: $0, index: i, count: list.count, videos: videos) }
                let sentAt = albumId.map { _ in start + Int64(i) }
                do {
                    switch item {
                    case .photo(let jpeg, let width, let height, let caption):
                        var media = MessageMedia()
                        if let album { media.album = .init(id: album.id, index: album.index, count: album.count) }
                        _ = try await sendMediaMessage(to: chat, text: caption, sentAt: sentAt, media: media, image: (jpeg, width, height)) { p in
                            p.image = jpeg
                            p.imageWidth = width
                            p.imageHeight = height
                            p.album = album
                        }
                    case .file(let draft):
                        if let original = first[i],
                           try await sendFileCopy(of: original.id, in: original.chat, to: chat, caption: draft.caption, album: album, sentAt: sentAt) != nil {
                            continue
                        }
                        let id = try await sendFile(draft, to: chat, album: album, sentAt: sentAt)
                        // Nur echte Dateien taugen als Vorlage – eine kleine .vcf/.ics wird zur Karte.
                        if first[i] == nil, store.message(id, chat: chat)?.media?.file != nil { first[i] = (chat, id) }
                    }
                } catch {
                    failed += 1
                }
            }
        }
        return failed
    }
}
