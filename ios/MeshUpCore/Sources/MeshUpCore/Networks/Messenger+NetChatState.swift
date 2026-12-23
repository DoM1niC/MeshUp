import Foundation

/// Was das Netz ablehnt, gilt auch hier nicht: Stand vor einer eigenen Bearbeitung, Reaktion bzw. Stimme (Networks.finishOp der App).
struct NetOpUndo: Sendable {
    var id: String
    var text: Store.TextState?
    var reaction: ChatMessage.Reaction?
    var choices: [Int] = []
}

/// Einstellung eines Netz-Chats, die das Netz nicht übernommen hat – für einen Hinweis der Oberfläche.
public struct NetChatProblem: Sendable, Equatable {
    public var chat: String
    public var error: NetError
}

/// Pausen für Profilbilder, die nicht kamen (networks/NetAvatarBackoff.kt der App): 10, 20, 40 … Minuten, höchstens sechs Stunden.
/// Ohne sie kostete jede Nachricht in einer belebten Gruppe einen vergeblichen Abruf. Ein neues Bild beginnt von vorn.
struct NetAvatarBackoff {
    static let firstPauseMs: Int64 = 10 * 60_000
    static let maxPauseMs: Int64 = 6 * 60 * 60_000

    private var failures = [String: (uri: String, count: Int, at: Int64)]()

    static func pause(_ failures: Int) -> Int64 { failures <= 0 ? 0 : min(firstPauseMs << Int64(min(failures - 1, 10)), maxPauseMs) }

    func mayFetch(_ owner: String, uri: String, now: Int64 = Store.now()) -> Bool {
        guard let f = failures[owner], f.uri == uri else { return true }
        // Uhr zurückgestellt: lieber einmal zu früh versuchen als stundenlang gar nicht.
        return now < f.at || now - f.at >= NetAvatarBackoff.pause(f.count)
    }

    mutating func failed(_ owner: String, uri: String, now: Int64 = Store.now()) {
        let count = failures[owner].flatMap { $0.uri == uri ? $0.count : nil } ?? 0
        failures[owner] = (uri, count + 1, now)
    }

    mutating func succeeded(_ owner: String, uri: String) {
        if failures[owner]?.uri == uri { failures[owner] = nil }
    }
}

/// Neues Medium per Bearbeitung (Bridge-Link 1.22, editmedia.v1): etwa die HD-Fassung, die WhatsApp nach dem Foto schickt.
struct NetEditMedia {
    var image: Data?
    var imageWidth = 0
    var imageHeight = 0
    var file: FileOffer?
    /// Nur nachgereicht: der neue Stand, aber nicht „bearbeitet“.
    var hidden = false

    init?(inner: Data) {
        guard case .array(let parts)? = try? CBORDecoder.decode(inner), parts.count == 2, case .text("edit") = parts[0],
              let o = try? KotlinxObject(parts[1], context: "edit") else { return nil }
        image = (try? o.bytes("image")).flatMap { $0 }.flatMap { $0.isEmpty ? nil : $0 }
        imageWidth = max(0, (try? o.int("imageWidth")).flatMap { $0 } ?? 0)
        imageHeight = max(0, (try? o.int("imageHeight")).flatMap { $0 } ?? 0)
        file = (try? o.object("file").map(FileOffer.init)).flatMap { $0 }
        hidden = (try? o.bool("hideEdited")).flatMap { $0 } ?? false
    }

    /// Nur an Text (Platzhalter), Foto und Datei – keine Sprachnachricht, Karte, Umfrage, kein Standort, Sticker, Einmal-Medium.
    static func replaces(_ m: ChatMessage) -> Bool {
        guard m.kind == .text, !m.deleted, m.poll == nil else { return false }
        guard let media = m.media else { return true }
        return media.voice == nil && media.card == nil && media.location == nil && media.locationRequest == nil && media.sticker == nil
            && media.stickerPack == nil && media.viewOnce == nil && media.file?.videoNote != true
    }
}

extension Messenger {
    // ---------------------------------------------------------------- Bearbeitung aus dem Netz

    /// Bearbeitung eines Netz-Ereignisses: nur die neueste gilt, ein neues Medium ersetzt das alte, Nachgereichtes heißt nicht „bearbeitet“.
    func applyNetEdit(_ b: NetBridge, _ chat: NetChatInfo, _ m: ChatMessage, text: String, editedAt: Int64, mentions: [Mention], inner: Data) async {
        guard editedAt > store.editedAt(m.id) else { return }
        let edit = NetEditMedia(inner: inner), hidden = edit?.hidden ?? false
        if let edit, NetEditMedia.replaces(m) { await replaceNetMedia(chat.id, m, edit) }
        store.setText(chat: chat.id, id: m.id, text: text, edited: hidden ? nil : true)
        applyNetEditEmojis(chat: chat.id, m, inner: inner, text: text)
        if !chat.isDirect { store.setMentions(chat: chat.id, id: m.id, Mention.clean(mentionsFromNet(mentions, bridge: b, network: chat.network), text: text)) }
        if !hidden { store.noteEdited(m.id, at: editedAt) }
        emit(.changed(chat: chat.id))
    }

    private func replaceNetMedia(_ chat: String, _ m: ChatMessage, _ edit: NetEditMedia) async {
        guard let offer = edit.file else {
            guard let image = edit.image, image.count <= Envelope.maxSize else { return }
            store.setImage(chat: chat, id: m.id, data: image, width: edit.imageWidth, height: edit.imageHeight)
            if m.media?.file != nil { store.updateMedia(chat: chat, id: m.id) { $0.file = nil } }
            return
        }
        // Ein Foto, das schon da ist, ist viel schärfer als das Vorschaubild des Netzes: Es bleibt als Vorschau stehen.
        let photo = m.hasImage && offer.mime.hasPrefix("image/") ? store.image(chat: chat, id: m.id) : nil
        let kept = photo ?? (m.media?.file?.thumbnail == true ? thumbnail(of: m) : nil)
        var payload = MessagePayload(id: m.id, sentAt: m.sentAt, text: nil)
        payload.file = offer
        guard var incoming = await incomingMedia(chat, payload, now: Store.now(), verifyByKey: true, autoDownload: netMediaAuto),
              incoming.media?.file != nil else { return }
        if let kept, photo != nil || incoming.media?.file?.thumbnail != true {
            incoming.attachments.removeAll { $0.kind == "thumb" }
            incoming.attachments.append(.init(kind: "thumb", data: kept))
            incoming.media?.file?.thumbnail = true
        }
        incoming.media?.album = m.media?.album
        incoming.receivedAt = nil
        if m.hasImage { store.dropImage(chat: chat, id: m.id) }
        await applyIncomingMedia(chat, m.id, incoming, now: Store.now())
    }

    // ---------------------------------------------------------------- Abgelehntes zurücknehmen

    /// Stand von [id] vor einer eigenen Änderung; nil außerhalb der Netze.
    func netUndo(_ chat: String, _ id: String) -> NetOpUndo? {
        guard chat.isNetChat, let m = store.message(id, chat: chat) else { return nil }
        return NetOpUndo(id: id, text: store.textState(chat: chat, id: id), reaction: m.reactions[myKey], choices: m.votes[myKey]?.choices ?? [])
    }

    func revertNetOp(_ kind: String, chat: String, _ undo: NetOpUndo) {
        let now = Store.now()
        switch kind {
        case "edit":
            if let text = undo.text { store.restoreText(chat: chat, id: undo.id, text) }
        case "react":
            store.setReaction(chat: chat, messageId: undo.id, from: myKey, emoji: undo.reaction?.emoji ?? "", at: now)
        case "vote":
            store.setVote(chat: chat, pollId: undo.id, voter: myKey, choices: undo.choices, at: now)
        default:
            return
        }
        emit(.changed(chat: chat))
    }

    /// Die Bridge kennt die Nachricht jetzt: was man inzwischen an ihr geändert hat, geht hinaus.
    func sendDeferredNetControls(_ id: String, chat: String) {
        guard let list = net.deferred.removeValue(forKey: id) else { return }
        Task { for (payload, undo) in list { try? await self.sendNetControl(payload, to: chat, undo: undo) } }
    }

    // ---------------------------------------------------------------- Einstellungen

    /// Stumm bzw. angeheftet hier geändert (aus Messenger.updateChat): auch im Netz – lehnt es ab, gilt wieder der alte Stand. Archiviert
    /// ist getrennt: Hier im Archiv heißt nicht im Netz im Archiv ([setNetArchived]).
    func netChatSettingsChanged(_ chat: String, from before: ChatSettings) {
        guard let c = store.netChat(chat) else { return }
        let after = store.chatSettings(chat)
        if before.muted != after.muted {
            netSetting(c, "mute", ["chatId": c.remoteId, "until": after.muted ? -1 : 0]) { s in
                if s.mutedUntil == after.mutedUntil { s.mutedUntil = before.mutedUntil }
            }
        }
        if before.pinned != after.pinned {
            netSetting(c, "pin", ["chatId": c.remoteId, "pinned": after.pinned]) { s in
                if s.pinned == after.pinned { s.pinned = before.pinned }
            }
        }
    }

    private func netSetting(_ c: NetChatInfo, _ cmd: String, _ args: [String: Any], undo: @escaping @Sendable (inout ChatSettings) -> Void) {
        Task {
            guard let error = await self.netChatCommand(c, cmd, args) else { return }
            self.store.updateChatSettings(c.id, undo)
            self.noteNetProblem(c.id, error)
        }
    }

    /// nil = übernommen.
    private func netChatCommand(_ c: NetChatInfo, _ cmd: String, _ args: [String: Any]) async -> NetError? {
        guard let r = await netCommand(c.bridge, cmd, args) else { return NetError(code: "timeout") }
        return r.ok ? nil : (r.error ?? NetError(code: "unknown"))
    }

    private func noteNetProblem(_ chat: String, _ error: NetError) {
        log.warning("Netz-Einstellung nicht übernommen: \(error.code, privacy: .public)")
        net.chatProblems.append(NetChatProblem(chat: chat, error: error))
        if net.chatProblems.count > 8 { net.chatProblems.removeFirst(net.chatProblems.count - 8) }
        emit(.changed(chat: chat))
    }

    /// Abgelehnte Einstellungen seit dem letzten Aufruf.
    public func takeNetChatProblems() -> [NetChatProblem] {
        defer { net.chatProblems = [] }
        return net.chatProblems
    }

    /// Im Netz archivieren bzw. zurückholen; MeshUp selbst zeigt den Chat weiter.
    public func setNetArchived(_ chat: String, _ on: Bool) async {
        guard let c = store.netChat(chat) else { return }
        storeNetArchived(chat, on)
        guard let error = await netChatCommand(c, "archive", ["chatId": c.remoteId, "archived": on]) else { return }
        storeNetArchived(chat, !on)
        noteNetProblem(chat, error)
    }

    private func storeNetArchived(_ chat: String, _ on: Bool) {
        guard var c = store.netChat(chat) else { return }
        c.netArchived = on
        store.upsertNetChat(c)
        emit(.changed(chat: chat))
    }

    /// „Als ungelesen markiert“ (Bridge-Link 1.1) hier gesetzt bzw. durch Lesen aufgehoben ([on] = false: still).
    func sendNetUnreadMark(_ chat: String, _ on: Bool) {
        guard let c = store.netChat(chat) else { return }
        Task {
            guard let error = await self.netChatCommand(c, "mark_unread", ["chatId": c.remoteId, "unread": on]), on else { return }
            self.store.updateChatFlags(chat) { $0.unreadMark = false }
            self.noteNetProblem(chat, error)
        }
    }

    /// Favorit und „ungelesen“ aus dem Netz. Beim Favoriten zählt nur eine Änderung dort – einer, den es nur hier gibt, bleibt.
    func applyNetFlags(_ chat: String, _ local: NetUserLocal?, lastFavorite: Bool) {
        let flags = store.chatFlags()[chat]
        let favorite = local?.favorite.flatMap { $0 != lastFavorite ? $0 : nil }
        let unread = local?.markedUnread ?? false
        guard (favorite.map { $0 != flags?.favorite ?? false } ?? false) || unread != (flags?.unreadMark ?? false) else { return }
        store.updateChatFlags(chat) {
            if let favorite { $0.favorite = favorite }
            $0.unreadMark = unread
        }
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Online-Status

    /// Niemand schaut mehr in den Chat: Ohne Abo käme kein „offline“ mehr, der Stand gilt als unbekannt. Nicht in Netzen, die den Stand
    /// aller Kontakte laufend melden (caps „presenceAll“, etwa Steam).
    func leaveNetPresence(_ c: NetChatInfo) {
        guard let peer = c.peer, NetCommunityRules.json(store.netBridge(c.bridge)?.network(c.network)?.caps)?["presenceAll"] as? Bool != true else { return }
        net.presence[peer] = nil
    }

    /// Bridges, zu denen keine Verbindung mehr besteht: Von ihren Kontakten ist niemand mehr „online“.
    func dropNetPresence(linked: Set<String>) {
        guard !net.presence.isEmpty else { return }
        net.presence = net.presence.filter { id, _ in store.netGhost(id).map { linked.contains($0.bridge) } ?? false }
    }

    /// „Zuletzt online“ für später festhalten – nur, was das Netz selbst nennt; offline ohne Zeit (verborgen) löscht das Gemerkte.
    func noteNetLastSeen(_ id: String, _ p: NetPresence) {
        guard !p.online, var g = store.netGhost(id) else { return }
        let at = p.lastSeen > 0 ? min(p.lastSeen, Store.now()) : 0
        guard at == 0 ? g.lastSeen != 0 : (g.lastSeen == 0 || at - g.lastSeen >= Messenger.lastSeenStepMs) else { return }
        g.lastSeen = at
        store.upsertNetGhost(g)
    }

    /// Info, „zuletzt online“ und Bild eines Kontakts im Netz auffrischen (Kontaktinfo geöffnet) – höchstens alle fünf Minuten.
    public func refreshNetGhost(chat: String) async {
        guard let peer = store.netChat(chat)?.peer, let ghost = store.netGhost(peer) else { return }
        let now = Date()
        if let asked = net.infoAsked[peer], now.timeIntervalSince(asked) < 300 { return }
        net.infoAsked[peer] = now
        _ = await netCommand(ghost.bridge, "ghost_info", ["ghostId": ghost.remoteId])
    }

    // ---------------------------------------------------------------- Einmal-Medien

    /// „Einmal ansehen“, das nur das Handy öffnen kann: eine Zeile vom Absender, ungelesen und mit Benachrichtigung wie sein Bild.
    func onNetViewOnceElsewhere(_ b: NetBridge, _ chat: NetChatInfo, _ e: NetEvent, sender: String, quiet: Bool, backfill: Bool) {
        let now = Store.now(), outgoing = sender == myKey
        let network = b.network(chat.network)?.displayName ?? chat.network
        let text = outgoing ? "Einmalansicht – am Handy in \(network) gesendet" : "Einmalansicht – nur am Handy in \(network) zu öffnen"
        let read = outgoing || backfill || reads(chat.id)
        var m = ChatMessage(id: e.eventId, chat: chat.id, outgoing: outgoing, kind: .text, text: text, sentAt: e.at, receivedAt: min(max(e.at, 1), now),
                            status: outgoing ? .sent : .delivered, read: read, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        m.sender = outgoing || chat.isDirect ? nil : sender
        guard store.insert(m) else { return }
        var media = MessageMedia()
        media.onceInNetwork = true
        store.setMedia(chat: chat.id, id: e.eventId, media)
        store.setNetRef(NetMessageRef(chat: chat.id, id: e.eventId, eventId: e.eventId, txn: e.txn))
        emit(.changed(chat: chat.id))
        if read && !outgoing && !backfill { readAlong(chat.id, id: e.eventId) }
        guard !read, !quiet, mayNotify(chat.id, message: e.eventId) else { return }
        let name = netNames(chat.id)[sender] ?? store.netGhost(sender)?.name ?? "?"
        emit(.incoming(chat: chat.id, messageId: e.eventId, sender: chat.title, preview: chat.isDirect ? text : "\(Messenger.plainLabel(name)): \(text)"))
    }

    // ---------------------------------------------------------------- Textlänge

    /// Längster Text in [chat]: was MeshUp kann, höchstens was das Netz annimmt (maxTextLength).
    func netText(_ text: String, _ c: NetChatInfo) -> String {
        let limit = NetCaps.parse(c.caps, network: c.network).maxTextLength
        return String(text.prefix(limit > 0 ? min(limit, Messenger.maxText) : Messenger.maxText))
    }
}

extension Store {
    /// Text einer Nachricht mit allem, was an ihm hängt (roh wie gespeichert).
    struct TextState: Sendable {
        var text: String
        var edited: Bool
        var mentions: String?
        var emojis: String?
        var link: String?
    }

    func textState(chat: String, id: String) -> TextState? {
        (try? db.query("SELECT text, edited, mentions, cv_emojis, link FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first.map {
            TextState(text: $0.text("text") ?? "", edited: $0.bool("edited"), mentions: $0.text("mentions"), emojis: $0.text("cv_emojis"), link: $0.text("link"))
        }
    }

    func restoreText(chat: String, id: String, _ s: TextState) {
        try? db.execute("UPDATE messages SET text = ?, edited = ?, mentions = ?, cv_emojis = ?, link = ? WHERE chat = ? AND id = ? AND deleted = 0",
                        [.text(s.text), .bool(s.edited), .optionalText(s.mentions), .optionalText(s.emojis), .optionalText(s.link), .text(chat), .text(id)])
    }

    /// Neuer Text; [edited] nil = die Marke „bearbeitet“ bleibt, wie sie ist.
    func setText(chat: String, id: String, text: String, edited: Bool?) {
        try? db.execute("UPDATE messages SET text = ?, edited = COALESCE(?, edited) WHERE chat = ? AND id = ? AND deleted = 0",
                        [.text(text), edited.map { .bool($0) } ?? .null, .text(chat), .text(id)])
        dropStaleLink(chat: chat, id: id)
    }

    func dropImage(chat: String, id: String) {
        try? db.execute("DELETE FROM media WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
        try? db.execute("UPDATE messages SET has_image = 0 WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
    }
}

/// Einladungslinks der Netze im Text (networks/NetGroupInvites.kt der App): Anfänge nennt das Netz (caps „inviteLinks“).
public enum NetGroupInvites {
    public static func prefixes(_ networkCaps: String?) -> [String] {
        ((NetCommunityRules.json(networkCaps)?["inviteLinks"] as? [Any]) ?? []).compactMap { $0 as? String }
            .filter { $0.hasPrefix("https://") && (10...100).contains($0.count) }
    }

    /// Der erste Einladungslink in [text] – ohne Satzzeichen am Ende und nur, wenn nach dem Anfang ein Code folgt.
    public static func link(in text: String, prefixes: [String]) -> String? {
        guard !prefixes.isEmpty else { return nil }
        for word in text.split(whereSeparator: \.isWhitespace) {
            for p in prefixes {
                guard let r = word.range(of: p) else { continue }
                var link = String(word[r.lowerBound...])
                while let last = link.last, ".,;:!?)»“\"'".contains(last) { link.removeLast() }
                let code = link.dropFirst(p.count)
                if link.hasPrefix(p), !code.isEmpty, code.count <= 200, code.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }) { return link }
            }
        }
        return nil
    }
}

/// Kurzname eines Logins (NetChatState.loginLabel der App), wenn es im selben Netz derselben Bridge mehrere gibt, etwa für „In
/// WhatsApp gepostet · …2414“: die letzten Ziffern der Nummer (Kennung, sonst Login-ID wie bei WhatsApp), ohne Ziffern der Name.
public enum NetLoginLabel {
    /// So viele Ziffern – genug, um zwei eigene Nummern auseinanderzuhalten.
    static let digits = 4
    /// Auslassung und Wortverbinder (U+2060), damit „…2414“ nicht nach dem „…“ umbricht.
    static let prefix = "…\u{2060}"

    /// nil, wenn es nur einen Login gibt (dann braucht es keine Unterscheidung) bzw. der Login unbekannt ist.
    public static func label(_ login: String?, network: String?, logins: [NetLogin]) -> String? {
        guard let login, !login.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        let same = logins.filter { network == nil || $0.network == network }
        guard same.count >= 2 else { return nil }
        let l = same.first { $0.login == login }
        let number = [l?.phone, login, l?.remoteName].compactMap { $0?.filter { ("0"..."9").contains($0) } }.first { $0.count >= digits }
        if let number { return prefix + number.suffix(digits) }
        return l?.remoteName.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } ?? login
    }
}

extension Messenger {
    /// Eigener, im Netz geposteter Status: über welche eigene Nummer – nur bei mehreren Logins des Netzes, sonst nil.
    public func netStoryAccount(_ id: String) -> String? {
        guard let link = store.netStory(id), let chat = store.netChat(link.chat) else { return nil }
        return NetLoginLabel.label(chat.login, network: link.network, logins: store.netLogins(link.bridge))
    }
}
