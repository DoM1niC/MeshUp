import Foundation

/// Ein übernommener Chat der App: seine Kennung hier und was für die Zeilen darin gilt.
struct AndroidChat: Sendable, Equatable {
    enum Kind: Sendable, Equatable {
        case direct, group, list
        /// Chat eines verbundenen Netzes; [direct] = zu zweit (dort steht kein Absender an der Nachricht).
        case network(direct: Bool)
    }

    var id: String
    var kind: Kind
    /// Wer ich dort bin: das Konto, in einer anonymen Gruppe mein Pseudonym.
    var me: String

    var isNet: Bool { if case .network = kind { return true } else { return false } }
    /// Steht der Absender an der Nachricht?
    var namesSender: Bool {
        switch kind {
        case .group, .network(direct: false): return true
        default: return false
        }
    }

    /// Kommt [key] als Absender, Reagierender oder Abstimmender in Frage? In Netz-Chats auch x:-Kennungen.
    func knows(_ key: String) -> Bool { key.isMeshKey || (isNet && NetIds.isExternal(key) && key.utf8.count <= 256) }

    /// Nachrichten-IDs: in MeshUp-Chats wie beim Empfang, in Netz-Chats die Ereignis-ID der Bridge.
    func validMessageId(_ id: String) -> Bool {
        isNet ? !id.isEmpty && id.utf16.count <= ThreadRules.maxId && !id.unicodeScalars.contains { $0.properties.generalCategory == .control }
            : GapItems.validMessageId(id)
    }
}

/// Eine Nachricht der App mit allem, was daran hängt.
struct AndroidMessage {
    var item: GapItem
    var row: SQLiteDatabase.Row
    /// „Einmal ansehen“, hier noch nicht geöffnet: der Inhalt (Foto, Ton) – ein Video hängt als Datei an der Nachricht.
    var once: Data?
    /// Reaktionen mit eigenem Emoji eines Netzes: Kurzname → Bild unter files/emoji.
    var reactionImages = [String: String]()

    /// Ungefähr so viel belegt sie im Speicher.
    var bytes: Int { (item.media?.count ?? 0) + (item.linkImage?.count ?? 0) + (once?.count ?? 0) + 1024 }
}

/// Eine Seite des Verlaufs: die Zeilen und was die anderen Tabellen dazu haben. Der Verlauf wird seitenweise gelesen und jede
/// Nachricht einzeln mit ihrem Medium – ein großes Backup passt nicht in den Speicher.
struct AndroidMessagePage {
    var rows = [SQLiteDatabase.Row]()
    var files = [String: SQLiteDatabase.Row]()
    var reactions = [String: [SQLiteDatabase.Row]]()
    var receipts = [String: [SQLiteDatabase.Row]]()
    var polls = [String: SQLiteDatabase.Row]()
    var votes = [String: [SQLiteDatabase.Row]]()

    static let size = 100
}

extension AndroidPairSource {
    /// Zeilennummern aller Nachrichten in der Reihenfolge ihrer Ankunft.
    func messageRows() -> [Int64] {
        rows("SELECT rowid AS seq FROM messages ORDER BY timestamp, rowid").map { $0.int("seq") }
    }

    func messagePage(_ seqs: ArraySlice<Int64>) -> AndroidMessagePage {
        var page = AndroidMessagePage()
        guard !seqs.isEmpty else { return page }
        let marks = Array(repeating: "?", count: seqs.count).joined(separator: ",")
        page.rows = rows("""
            SELECT *, CAST(latitude AS TEXT) AS lat_text, CAST(longitude AS TEXT) AS lon_text, CAST(accuracy AS TEXT) AS acc_text
            FROM messages WHERE rowid IN (\(marks)) ORDER BY timestamp, rowid
            """, seqs.map { .int($0) })
        let ids = page.rows.compactMap { $0.text("id") }.map { SQLiteDatabase.Value.text($0) }
        guard !ids.isEmpty else { return page }
        let idMarks = Array(repeating: "?", count: ids.count).joined(separator: ",")
        func each(_ sql: String, _ body: (String, SQLiteDatabase.Row) -> Void) {
            for r in rows(sql, ids) { if let id = r.text("messageId") { body(id, r) } }
        }
        each("SELECT * FROM reactions WHERE messageId IN (\(idMarks)) ORDER BY at") { page.reactions[$0, default: []].append($1) }
        each("SELECT * FROM receipts WHERE messageId IN (\(idMarks))") { page.receipts[$0, default: []].append($1) }
        each("SELECT * FROM polls WHERE messageId IN (\(idMarks))") { page.polls[$0] = $1 }
        each("SELECT * FROM poll_votes WHERE messageId IN (\(idMarks))") { page.votes[$0, default: []].append($1) }
        let fileIds = page.rows.compactMap { $0.text("fileId") }.map { SQLiteDatabase.Value.text($0) }
        if !fileIds.isEmpty {
            for r in rows("SELECT * FROM files WHERE fileId IN (\(Array(repeating: "?", count: fileIds.count).joined(separator: ",")))", fileIds) {
                if let id = r.text("fileId") { page.files[id] = r }
            }
        }
        return page
    }

    /// Zeile [r] als Nachricht des Lückenfüllers (OwnGapStore.item der App) – je Zeile genau die Nachricht des alten Geräts. nil =
    /// ohne ID oder Absender. Ihr Medium wird hier gelesen.
    func message(_ r: SQLiteDatabase.Row, page: AndroidMessagePage, chat: AndroidChat) -> AndroidMessage? {
        guard let id = r.text("id"), let sender = r.text("senderKey") else { return nil }
        let kind = Int(r.int("kind"))
        let outgoing = r.bool("outgoing")
        let deleted = r.bool("deleted")
        let viewOnce = r.bool("viewOnce")
        let content = !deleted && !viewOnce
        let fileId = r.text("fileId")
        let mediaPath = r.text("mediaPath")
        var item = GapItem(id: id, chat: chat.id, sender: outgoing ? chat.me : sender, outgoing: outgoing, kind: kind,
                           timestamp: r.int("timestamp"), sentAt: r.int("sentAt"))
        item.text = deleted ? nil : r.text("text")
        if content, !(kind == GapRules.Kind.voice && fileId != nil) { item.media = read(mediaPath) }
        item.preview = item.media != nil && (mediaPath?.hasSuffix(Messenger.androidPreviewSuffix) ?? false)
        item.mediaWidth = Int(r.int("mediaWidth"))
        item.mediaHeight = Int(r.int("mediaHeight"))
        item.mediaDuration = Int(r.int("mediaDuration"))
        item.waveform = content ? r.blob("waveform") : nil
        item.played = r.bool("played")
        if content, let fileId, let f = page.files[fileId], let offer = Messenger.androidFileOffer(f, message: r) { item.file = offer }
        item.replyTo = r.text("replyToId")
        item.status = Int(r.int("status"))
        item.read = r.bool("read")
        item.deleted = deleted
        item.forwarded = r.bool("forwarded")
        if !deleted {
            item.linkUrl = r.text("linkUrl")
            item.linkTitle = r.text("linkTitle")
            item.linkDescription = r.text("linkDescription")
            item.linkImage = read(r.text("linkImagePath"), limit: Messenger.gapMaxLinkImage)
        }
        item.latitude = r.text("lat_text").flatMap(Double.init)
        item.longitude = r.text("lon_text").flatMap(Double.init)
        item.accuracy = r.text("acc_text").flatMap(Float.init) ?? 0
        item.liveUntil = r.int("liveUntil")
        item.locationUpdatedAt = r.int("locationUpdatedAt")
        item.expiresAt = r.int("expiresAt")
        item.editedAt = r.int("editedAt")
        item.storyId = r.text("storyId")
        item.albumId = r.text("albumId")
        item.albumIndex = Int(r.int("albumIndex"))
        item.viewOnce = viewOnce
        item.viewedAt = r.int("viewedAt")
        item.radio = r.bool("radio")
        item.requestState = Int(r.int("requestState"))
        item.requestUntil = r.int("requestUntil")
        if content, kind == GapRules.Kind.poll, let p = page.polls[id] {
            let votes = (page.votes[id] ?? []).compactMap { v -> GapVote? in
                v.text("voterKey").map { GapVote(voter: $0, choices: v.text("choices") ?? "", at: v.int("at")) }
            }
            item.poll = GapPoll(options: p.text("options") ?? "[]", multiple: p.bool("multiple"), endsAt: p.int("endsAt"), closedAt: p.int("closedAt"),
                                votes: votes)
        }
        var images = [String: String]()
        if !deleted {
            for x in page.reactions[id] ?? [] {
                guard let from = x.text("reactorKey"), let emoji = x.text("emoji") else { continue }
                item.reactions.append(GapReaction(reactor: from, emoji: emoji, at: x.int("at")))
                if let image = x.text("emojiImage"), CustomEmojis.isFile(image) { images[emoji] = image }
            }
        }
        if outgoing {
            item.receipts = (page.receipts[id] ?? []).compactMap { x in
                x.text("recipientKey").map { GapReceipt(recipient: $0, sent: x.int("sentAt"), delivered: x.int("deliveredAt"), read: x.int("readAt"), opened: x.int("openedAt")) }
            }
        }
        if !deleted, let raw = r.text("mentions"), let data = raw.data(using: .utf8) {
            item.mentions = (try? JSONDecoder().decode([Mention].self, from: data)) ?? []
        }
        item.sticker = content ? r.text("sticker") : nil
        item.thread = r.text("threadRootId")
        item.replyFallback = r.bool("replyFallback")
        var m = AndroidMessage(item: item, row: r)
        m.reactionImages = images
        if viewOnce, !deleted, !outgoing, item.viewedAt == 0 {
            if kind == GapRules.Kind.file || fileId != nil {
                if let fileId, let f = page.files[fileId] { m.item.file = Messenger.androidFileOffer(f, message: r) }
            } else {
                m.once = read(mediaPath)
            }
        }
        return m
    }

    /// Originale der Broadcast-Listen: Nachricht → Liste (ohne „bc-“).
    func broadcastMasters() -> [String: String] {
        var out = [String: String]()
        for r in rows("SELECT m.id AS id, m.conversationId AS list FROM messages m JOIN conversations c ON c.id = m.conversationId WHERE c.type = 2") {
            if let id = r.text("id"), let list = r.text("list") { out[id] = list }
        }
        return out
    }
}

// ---------------------------------------------------------------- Koppeln

extension Messenger {
    /// So viel Medien auf einmal gehen höchstens an den Lückenfüller.
    private static let androidBatchBytes = 16 << 20

    /// Kopplung: Nachrichten der Einzelchats und Gruppen als Lieferung des Lückenfüllers ([gapApply]). Danach: Sprachnachrichten
    /// ohne Ton und Fotos nur als Vorschau merken (Nachladen), Kopien von Rundnachrichten mit ihrer Liste verbinden.
    func importAndroidMessages(_ source: AndroidPairSource, chats: [String: AndroidChat], now: Int64) async -> Int {
        let masters = source.broadcastMasters()
        var inserted = 0
        var batch = [AndroidMessage]()
        var bytes = 0
        let seqs = source.messageRows()
        for start in stride(from: 0, to: seqs.count, by: AndroidMessagePage.size) {
            let page = source.messagePage(seqs[start..<min(start + AndroidMessagePage.size, seqs.count)])
            for r in page.rows {
                guard let c = r.text("conversationId"), let chat = chats[c], chat.kind != .list else { continue }
                let kind = Int(r.int("kind"))
                if kind == GapRules.Kind.system || kind == GapRules.Kind.call { continue }
                guard var a = source.message(r, page: page, chat: chat) else { continue }
                // „Einmal ansehen“ kommt beim Koppeln ohne Medium und ohne Reaktionen – es lässt sich nur auf einem Gerät öffnen.
                a.once = nil
                if a.item.viewOnce {
                    a.item.file = nil
                    a.item.reactions = []
                }
                batch.append(a)
                bytes += a.bytes
                if batch.count >= Messenger.gapBatchCount || bytes >= Messenger.androidBatchBytes {
                    inserted += await applyAndroidBatch(batch, masters: masters, now: now)
                    batch = []
                    bytes = 0
                }
            }
        }
        return inserted + (await applyAndroidBatch(batch, masters: masters, now: now))
    }

    private func applyAndroidBatch(_ batch: [AndroidMessage], masters: [String: String], now: Int64) async -> Int {
        guard !batch.isEmpty else { return 0 }
        _ = await gapApply(batch.map(\.item), from: "pairing")
        var inserted = 0
        for a in batch where store.message(a.item.id, chat: a.item.chat) != nil {
            inserted += 1
            noteAndroidMissing(a, now: now)
            let item = a.item
            if item.outgoing, !GapItems.isGroup(item.chat), let master = a.row.text("broadcastId"), master != item.id, let list = masters[master],
               let copy = store.message(item.id, chat: item.chat) {
                linkBroadcastCopy(copy, OwnPayload.BroadcastRef(list: list, master: master))
            }
        }
        return inserted
    }

    private func noteAndroidMissing(_ a: AndroidMessage, now: Int64) {
        let item = a.item
        guard !item.deleted, !item.viewOnce, a.row.text("fileId") == nil else { return }
        if item.kind == GapRules.Kind.image && item.preview { store.notePairMissing(chat: item.chat, id: item.id, kind: item.kind, at: now) }
        if item.kind == GapRules.Kind.voice && item.media == nil {
            // Ton fehlt (mit „Vorschaubildern“ gekoppelt): als Sprachnachricht ohne Ton – Nachladen holt ihn.
            var media = store.media(chat: item.chat, id: item.id) ?? MessageMedia()
            media.voice = MessageMedia.Voice(durationMs: item.mediaDuration, waveform: item.waveform ?? Data())
            store.setMedia(chat: item.chat, id: item.id, media)
            store.notePairMissing(chat: item.chat, id: item.id, kind: item.kind, at: now)
        }
    }
}

// ---------------------------------------------------------------- Backup und Umzug

/// Hinweise im Verlauf aus der App: dort fertige Sätze, hier „note:<Satz>“ – die Oberfläche zeigt ihn, wie er ist. (Eigene Hinweise
/// speichert iOS als Angabe und bildet den Satz erst beim Anzeigen.)
public enum AndroidNote {
    static let prefix = "note:"

    static func encode(_ text: String) -> String { prefix + text }

    /// Satz zu einer Systemnachricht aus der App; nil = keine.
    public static func text(_ raw: String) -> String? { raw.hasPrefix(prefix) ? String(raw.dropFirst(prefix.count)) : nil }
}

extension Messenger {
    /// Backup und Umzug: der ganze Verlauf aller übernommenen Chats [chats], Zeile für Zeile – auch Hinweise, Anrufeinträge, noch
    /// nicht geöffnete Einmal-Medien und Originale der Broadcast-Listen. Still: keine Benachrichtigung, nichts geht hinaus. Eine
    /// Zeile, mit der hier nichts anzufangen ist, wird übersprungen (Zahl in skipped); kann die Datenbank nicht schreiben,
    /// scheitert alles.
    func restoreAndroidMessages(_ source: AndroidPairSource, chats: [String: AndroidChat], now: Int64,
                                progress: (Double) -> Void) async throws -> (messages: Int, skipped: Int) {
        var counts = (messages: 0, skipped: 0)
        let seqs = source.messageRows()
        for start in stride(from: 0, to: seqs.count, by: AndroidMessagePage.size) {
            try Task.checkCancellation()
            // Voller Speicher: gleich aufhören statt bis zum Ende weiterzulesen.
            if let fault = store.db.fault { throw fault }
            let page = source.messagePage(seqs[start..<min(start + AndroidMessagePage.size, seqs.count)])
            for r in page.rows {
                guard let c = r.text("conversationId"), let chat = chats[c] else { continue }
                let expires = r.int("expiresAt")
                if expires > 0 && expires <= now { continue }
                guard let a = source.message(r, page: page, chat: chat), chat.validMessageId(a.item.id) else {
                    counts.skipped += 1
                    continue
                }
                if try await restoreAndroidMessage(a, chat: chat, now: now) { counts.messages += 1 } else { counts.skipped += 1 }
            }
            progress(Double(min(start + AndroidMessagePage.size, seqs.count)) / Double(max(1, seqs.count)))
        }
        return counts
    }

    private func restoreAndroidMessage(_ a: AndroidMessage, chat: AndroidChat, now: Int64) async throws -> Bool {
        let item = a.item
        if item.kind == GapRules.Kind.system || item.kind == GapRules.Kind.call { return try restoreAndroidNote(a, chat: chat, now: now) }
        guard GapItems.kinds.contains(item.kind), chat.knows(item.sender), item.outgoing || item.sender != chat.me else { return false }
        if chat.kind == .direct, !item.outgoing, item.sender != chat.id { return false }

        var payload = gapPayload(item)
        // Kennungen der Netze sehen anders aus, als gapPayload sie zulässt; geprüft sind sie hier schon.
        payload.replyTo = item.replyTo.flatMap { chat.validMessageId($0) ? $0 : nil }
        payload.thread = item.thread.flatMap { chat.validMessageId($0) && $0 != item.id ? $0 : nil }
        // Die Reihenfolge im Album steht schon in den Zeiten; beim Empfang sucht iOS sonst je Teil den ganzen Chat ab.
        let album = payload.album
        payload.album = nil
        var once = false
        if item.viewOnce, !item.deleted, a.once != nil || item.file != nil {
            payload.viewOnce = item.file.map { ViewOnceMedia(file: $0) }
                ?? (item.kind == GapRules.Kind.voice ? ViewOnceMedia(audio: a.once, audioDurationMs: item.mediaDuration)
                    : ViewOnceMedia(image: a.once, width: item.mediaWidth, height: item.mediaHeight))
            once = true
        }
        var text = item.deleted ? "" : item.text ?? ""
        var incoming = await incomingMedia(chat.id, payload, now: now, verifyByKey: chat.isNet, autoDownload: false)
        if incoming == nil {
            // Unbrauchbares Datei-Angebot: wenigstens Text und Name, statt die Nachricht zu verlieren.
            let name = payload.file?.name ?? payload.viewOnce?.file?.name
            payload.file = nil
            payload.viewOnce = nil
            payload.stickerPack = nil
            once = false
            if let name, !item.viewOnce { text = [text, "📎 " + name].filter { !$0.isEmpty }.joined(separator: "\n") }
            payload.text = text
            incoming = await incomingMedia(chat.id, payload, now: now, verifyByKey: chat.isNet, autoDownload: false)
        }
        if !item.deleted, let t = incoming?.text { text = t }

        var m = ChatMessage(id: item.id, chat: chat.id, outgoing: item.outgoing, kind: .text, text: String(text.prefix(Messenger.maxText)),
                            sentAt: max(item.sentAt, 1), receivedAt: min(max(item.timestamp, 1), now),
                            status: item.outgoing ? Messenger.messageStatus(gap: item.status) : .delivered, read: item.outgoing || item.read,
                            replyTo: payload.replyTo, expiresAt: max(0, item.expiresAt), edited: item.editedAt > 0, deleted: item.deleted)
        m.sender = chat.namesSender && !item.outgoing ? item.sender : nil
        guard try store.insertNew(m) else { return false }
        if chat.isNet { restoreAndroidNetRef(a, chat: chat) }
        if let list = a.row.text("broadcastId"), item.outgoing, GapItems.validMessageId(list), chat.kind == .direct || (chat.kind == .list && list == item.id) {
            store.setBroadcastId(chat: chat.id, id: item.id, master: list)
        }
        guard !item.deleted else { return true }

        if payload.poll != nil || payload.link != nil || payload.thread != nil || payload.forwarded {
            store.setExtras(chat: chat.id, id: item.id, poll: payload.poll, link: payload.link, thread: payload.thread, forwarded: payload.forwarded)
        }
        if let image = payload.image {
            store.setImage(chat: chat.id, id: item.id, data: image, width: payload.imageWidth, height: payload.imageHeight)
        } else if item.kind == GapRules.Kind.image, !item.viewOnce {
            // Backup ohne Medien (oder das Bild fehlt): ein Foto, das nicht geladen ist – nicht etwa eine leere Blase.
            store.setImageMissing(chat: chat.id, id: item.id, width: item.mediaWidth, height: item.mediaHeight)
        }
        var media = incoming?.media ?? MessageMedia()
        for x in incoming?.attachments ?? [] { store.setAttachment(chat: chat.id, id: item.id, kind: x.kind, x.data) }
        completeAndroidMedia(&media, item, once: once, now: now)
        if let album, !item.viewOnce, item.kind == GapRules.Kind.image || media.file != nil, media.voice == nil, media.sticker == nil {
            media.album = .init(id: album.id, index: album.index)
        }
        if chat.isNet, a.row.bool("netViewOnceElsewhere") { media.onceInNetwork = true }
        if media != MessageMedia() { store.setMedia(chat: chat.id, id: item.id, media) }
        if chat.namesSender {
            store.setGroupMessageInfo(chat: chat.id, id: item.id, sender: m.sender, mentions: Mention.clean(item.mentions, text: m.text))
        }
        if let story = item.storyId, GapItems.validMessageId(story) || chat.isNet {
            store.setStoryRef(chat: chat.id, id: item.id, storyId: story, shared: item.kind == GapRules.Kind.story)
        }
        if item.editedAt > 0 { store.noteEdited(item.id, at: item.editedAt) }
        restoreAndroidAnswers(a, chat: chat, poll: payload.poll)
        for x in item.receipts where chat.knows(x.recipient) { restoreAndroidReceipt(x, row: a.row, chat: chat, id: item.id, now: now) }
        if a.row.int("starredAt") > 0 { store.setStarred(chat: chat.id, id: item.id, true) }
        if incoming?.analyzeVoice == true, let audio = incoming?.attachments.first(where: { $0.kind == "audio" })?.data {
            await analyzeVoice(chat: chat.id, id: item.id, ogg: audio)
        }
        return true
    }

    /// Was der Weg eines empfangenen Umschlags nicht kennt oder anders entscheidet: Ton und Sticker, die fehlen, Live-Standorte mit
    /// ihrer Zeit hier, Bitten um den Standort mit ihrer Antwort, Geöffnetes.
    private func completeAndroidMedia(_ media: inout MessageMedia, _ item: GapItem, once: Bool, now: Int64) {
        if item.viewOnce {
            let kind: MessageMedia.ViewOnceKind = item.kind == GapRules.Kind.image ? .photo : (item.kind == GapRules.Kind.voice ? .voice : .video)
            if !once {
                media = MessageMedia()
                media.viewOnce = .init(kind: kind, width: item.mediaWidth, height: item.mediaHeight, durationMs: item.mediaDuration)
            }
            // Geöffnet, wenn es das dort war. Fehlt nur der Inhalt (Backup ohne Medien), bleibt es ungeöffnet und sagt das beim Antippen.
            media.opened = item.viewedAt > 0
            return
        }
        switch item.kind {
        case GapRules.Kind.voice where media.voice == nil:
            media.voice = .init(durationMs: max(0, item.mediaDuration), waveform: item.waveform ?? Data(), radio: item.radio)
        case GapRules.Kind.image where media.sticker == nil && item.media == nil:
            media.sticker = Messenger.stickerInfo(json: item.sticker).map(Messenger.cleanSticker)
        case GapRules.Kind.location:
            // Eigener Live-Standort: Dieses Handy teilt ihn nicht – er endet mit der Übernahme.
            let network = item.liveUntil == MessageMedia.Location.inNetwork
            media.location?.liveUntil = network ? item.liveUntil : item.outgoing ? min(item.liveUntil, now) : max(0, item.liveUntil)
            media.location?.updatedAt = item.locationUpdatedAt > 0 ? item.locationUpdatedAt : item.timestamp
        case GapRules.Kind.locationRequest:
            media.locationRequest = .init(until: item.requestUntil, answer: (0...2).contains(item.requestState) ? item.requestState : 0)
        default:
            break
        }
        if !item.outgoing && item.played { media.opened = true }
    }

    /// Hinweise als fertiger Satz; Anrufe wie sonst als Kachel, wenn die Anrufliste sie kennt.
    private func restoreAndroidNote(_ a: AndroidMessage, chat: AndroidChat, now: Int64) throws -> Bool {
        let item = a.item
        guard let text = item.text, !text.isEmpty else { return false }
        var note = AndroidNote.encode(String(text.prefix(Messenger.maxText)))
        if item.kind == GapRules.Kind.call, !chat.isNet, item.id.hasPrefix("call-"), let call = store.call(String(item.id.dropFirst(5))) { note = call.chatText }
        let time = min(max(item.timestamp, 1), now)
        return try store.insertNew(ChatMessage(id: item.id, chat: chat.id, outgoing: item.outgoing, kind: .system, text: note, sentAt: max(item.sentAt, 1),
                                               receivedAt: time, status: .read, read: item.read || item.outgoing,
                                               // Woran der Hinweis hängt (angepinnte Nachricht): Antippen springt hin.
                                               replyTo: item.replyTo.flatMap { chat.validMessageId($0) ? $0 : nil },
                                               expiresAt: max(0, item.expiresAt), edited: false, deleted: false))
    }

    /// Reaktionen und Stimmen auf einmal (je Person eine; auf dem alten Gerät schon geprüft).
    private func restoreAndroidAnswers(_ a: AndroidMessage, chat: AndroidChat, poll: PollInfo?) {
        var reactions = [String: ChatMessage.Reaction]()
        for r in a.item.reactions.prefix(Messenger.gapMaxList) where chat.knows(r.reactor) && !r.emoji.isEmpty {
            let known = a.reactionImages[r.emoji] != nil
            guard known ? r.emoji.count <= CustomEmojis.maxName : (chat.isNet ? r.emoji.count <= 16 : ReactionRules.accepts(r.emoji)) else { continue }
            reactions[r.reactor] = .init(emoji: r.emoji, at: r.at)
        }
        var votes = [String: ChatMessage.Vote]()
        if let poll, let g = a.item.poll {
            for v in g.votes.prefix(Messenger.gapMaxList) where chat.knows(v.voter) {
                let valid = Messenger.gapChoices(v.choices).filter { $0 < poll.options.count }.sorted()
                let choices = poll.multiple ? valid : Array(valid.prefix(1))
                if !choices.isEmpty { votes[v.voter] = .init(choices: choices, at: v.at) }
            }
        }
        let closed = poll == nil ? 0 : a.item.poll?.closedAt ?? 0
        if !reactions.isEmpty || !votes.isEmpty || closed > 0 {
            store.setAnswers(chat: chat.id, id: a.item.id, reactions: reactions, votes: votes, closedAt: closed)
        }
        for (emoji, image) in a.reactionImages where reactions.values.contains(where: { $0.emoji == emoji }) {
            store.setReactionImage(chat: chat.id, id: a.item.id, emoji: emoji, file: image)
        }
    }

    /// Häkchen je Empfänger samt Zeiten; der Status der Nachricht kommt aus ihrer eigenen Zeile.
    private func restoreAndroidReceipt(_ r: GapReceipt, row: SQLiteDatabase.Row, chat: AndroidChat, id: String, now: Int64) {
        guard chat.kind == .direct || chat.kind == .group else { return }
        store.updateReceipt(chat: chat.id, messageId: id, peer: r.recipient) { s in
            s.sentAt = min(r.sent, now)
            s.deliveredAt = min(r.delivered, now)
            s.readAt = min(r.read, now)
            s.openedAt = min(r.opened, now)
        }
        if r.opened > 0, chat.kind == .direct { _ = store.updateMedia(chat: chat.id, id: id) { $0.opened = true } }
    }

    /// Bezug einer Nachricht zum Netz: Die ID ist die Ereignis-ID, sobald die Bridge die Sendung bestätigt hat (netTxn behält die
    /// eigene Kennung); dazu Einladungen in Gruppen, eigene Emoji im Text und der Grund eines Fehlschlags.
    private func restoreAndroidNetRef(_ a: AndroidMessage, chat: AndroidChat) {
        let id = a.item.id
        let txn = a.row.text("netTxn")
        let pending = a.item.outgoing && txn == id
        store.setNetRef(NetMessageRef(chat: chat.id, id: id, eventId: pending ? nil : id, txn: txn, error: a.row.text("netError")))
        if let invite = AndroidJSON.netInvite(a.row.text("netInvite")) { store.setNetInvite(chat: chat.id, id: id, invite) }
        let spans = CustomEmojis.decode(a.row.text("emojis"))
        if !spans.isEmpty, !a.item.deleted { store.setCustomEmojis(chat: chat.id, id: id, spans) }
    }
}

extension Store {
    /// Ein Foto, dessen Bytes hier fehlen (nicht geladen).
    func setImageMissing(chat: String, id: String, width: Int, height: Int) {
        try? db.execute("UPDATE messages SET has_image = 1, image_width = ?, image_height = ? WHERE chat = ? AND id = ?",
                        [.int(Int64(max(0, width))), .int(Int64(max(0, height))), .text(chat), .text(id)])
    }

    /// Reaktionen und Stimmen einer gerade übernommenen Nachricht.
    func setAnswers(chat: String, id: String, reactions: [String: ChatMessage.Reaction], votes: [String: ChatMessage.Vote], closedAt: Int64) {
        func json<T: Encodable>(_ v: T, empty: Bool) -> V { empty ? .null : (try? JSONEncoder().encode(v)).map { .text(String(decoding: $0, as: UTF8.self)) } ?? .null }
        try? db.execute("UPDATE messages SET reactions = ?, votes = ?, poll_closed = ? WHERE chat = ? AND id = ?",
                        [json(reactions, empty: reactions.isEmpty), json(votes, empty: votes.isEmpty), .int(max(0, closedAt)), .text(chat), .text(id)])
    }
}
