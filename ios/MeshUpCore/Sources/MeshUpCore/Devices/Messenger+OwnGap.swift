import Foundation

/// Lückenfüller über den Speicher dieses iPhones (data.OwnGapStore der App): Nachrichten so, wie sie hier stehen – Fotos und
/// Sprachnachrichten nur über eine direkte Verbindung, Dateien nur als Manifest –, gelieferte still übernommen (keine
/// Benachrichtigung, ungelesen bleibt ungelesen) und vorhandene nur nach vorn angeglichen. Uhren und Abgleich-Ereignisse kommen
/// aus own_clocks und den Werten dazu und laufen wie ein Abgleich im Umschlag („own“). Arten und Häkchen als Zahlen der App
/// (MessageKind, MessageStatus): iOS speichert Medien in messages.media, die Art ergibt sich daraus.
extension Messenger {
    static let gapBatchBytes = 512 * 1024
    static let gapBatchCount = 100
    static let gapStateEstimate = 400
    static let gapMaxMedia = 780 * 1024
    static let gapMaxLinkImage = 64 * 1024
    static let gapMaxList = 1024

    // ---------------------------------------------------------------- Arten

    /// Art einer Nachricht wie MessageKind der App.
    static func gapKind(hasImage: Bool, hasPoll: Bool, media: MessageMedia?) -> Int {
        if let m = media {
            if m.voice != nil { return GapRules.Kind.voice }
            if let vo = m.viewOnce {
                switch vo.kind {
                case .photo: return GapRules.Kind.image
                case .voice: return GapRules.Kind.voice
                case .video: return GapRules.Kind.file
                }
            }
            if m.stickerPack != nil { return GapRules.Kind.stickerPack }
            if let card = m.card { return card.isContact ? GapRules.Kind.contact : GapRules.Kind.event }
            if m.locationRequest != nil { return GapRules.Kind.locationRequest }
            if m.location != nil { return GapRules.Kind.location }
            if m.file != nil { return GapRules.Kind.file }
        }
        if hasImage { return GapRules.Kind.image }
        if hasPoll { return GapRules.Kind.poll }
        return GapRules.Kind.text
    }

    /// Häkchen wie MessageStatus der App (FAILED = 4).
    static func gapStatus(_ s: MessageStatus) -> Int {
        switch s {
        case .failed: return GapRules.Status.failed
        case .pending: return GapRules.Status.pending
        case .sent: return GapRules.Status.sent
        case .delivered: return GapRules.Status.delivered
        case .read: return GapRules.Status.read
        }
    }

    static func messageStatus(gap: Int) -> MessageStatus {
        switch gap {
        case GapRules.Status.sent: return .sent
        case GapRules.Status.delivered: return .delivered
        case GapRules.Status.read: return .read
        case GapRules.Status.failed: return .failed
        default: return .pending
        }
    }

    /// Chat, den der Lückenfüller kennt: Einzelchat (Konto, nie das eigene bzw. ein eigenes Gerät) oder Gruppe – keine anonyme
    /// (OwnGapStore.deliverable der App: sie gleicht sich nur über das Pseudonym ab, Groups/Messenger+PseudonymFanout.swift).
    func gapChat(_ chat: String) -> Bool {
        if GapItems.isGroup(chat) { return isGroupChat(chat) && !isPseudonymChat(chat) }
        return chat.isMeshKey && chat != myKey && !isOwnDevice(chat)
    }

    // ---------------------------------------------------------------- Vergleich

    func gapEntries(from: Int64, to: Int64) -> [GapEntry] {
        let now = Store.now()
        var chats = [String: Bool]()
        return store.gapRows(from: from, to: to, now: now).compactMap { r in
            let ok = chats[r.chat] ?? gapChat(r.chat)
            chats[r.chat] = ok
            guard ok else { return nil }
            let kind = Messenger.gapKind(hasImage: r.hasImage, hasPoll: r.hasPoll, media: r.media)
            let state = GapRules.state(outgoing: r.outgoing, kind: kind, deleted: r.deleted, editedAt: r.editedAt, read: r.read,
                                       played: r.media?.opened == true && r.media?.voice != nil, viewOnce: r.media?.viewOnce != nil,
                                       viewedAt: r.media?.viewOnce != nil && r.media?.opened == true ? 1 : 0, status: Messenger.gapStatus(r.status))
            return GapEntry(id: r.id, chat: r.chat, sentAt: r.sentAt, state: state)
        }
    }

    func gapDeletedHere(_ ids: [String]) -> Set<String> { store.deletedForMe(ids) }

    // ---------------------------------------------------------------- Liefern

    private func gapMessage(_ id: String) -> ChatMessage? {
        guard let chat = store.chatOfMessage(id), gapChat(chat), let m = store.message(id, chat: chat), m.kind != .system else { return nil }
        return m
    }

    func gapBatches(_ ids: [String], full: Bool, text: Bool) -> [[String]] {
        var out = [[String]]()
        var current = [String]()
        var size = 0
        for id in ids {
            guard let m = gapMessage(id) else { continue }
            let kind = Messenger.gapKind(hasImage: m.hasImage, hasPoll: m.poll != nil, media: m.media)
            if full && text && !m.deleted && !GapRules.textOnly(kind) { continue }
            let bytes = full && !m.deleted && m.media?.viewOnce == nil ? gapMediaSize(m, kind: kind) : 0
            // Ein Foto bzw. eine Sprachnachricht, die nicht in einen Frame passt, ginge nur ohne Medium – dann lieber nicht.
            if full && (kind == GapRules.Kind.image || kind == GapRules.Kind.voice) && bytes > Messenger.gapMaxMedia { continue }
            let estimate = full ? 600 + m.text.utf8.count * 3 + bytes : Messenger.gapStateEstimate
            if !current.isEmpty && (size + estimate > Messenger.gapBatchBytes || current.count >= Messenger.gapBatchCount) {
                out.append(current)
                current = []
                size = 0
            }
            current.append(id)
            size += estimate
        }
        if !current.isEmpty { out.append(current) }
        return out
    }

    private func gapMediaSize(_ m: ChatMessage, kind: Int) -> Int { gapMedia(m, kind: kind)?.count ?? 0 }

    /// Bytes, die mit der Nachricht gehen (GapItem.media): Foto, Ton, Vorschaubild, Karte, Paketdatei.
    func gapMedia(_ m: ChatMessage, kind: Int) -> Data? {
        switch kind {
        case GapRules.Kind.image: return m.hasImage ? store.image(chat: m.chat, id: m.id) : nil
        case GapRules.Kind.voice: return m.media?.file == nil ? store.attachment(chat: m.chat, id: m.id, kind: "audio") : nil
        case GapRules.Kind.file: return m.media?.file?.thumbnail == true ? store.attachment(chat: m.chat, id: m.id, kind: "thumb") : nil
        case GapRules.Kind.contact: return m.media?.card?.vcard.map { Data($0.utf8) }
        case GapRules.Kind.event: return m.media?.card?.ics.map { Data($0.utf8) }
        case GapRules.Kind.stickerPack: return store.attachment(chat: m.chat, id: m.id, kind: "pack")
        default: return nil
        }
    }

    func gapItems(_ ids: [String], full: Bool, text: Bool) -> [GapItem] {
        ids.compactMap { id in
            guard let m = gapMessage(id) else { return nil }
            let kind = Messenger.gapKind(hasImage: m.hasImage, hasPoll: m.poll != nil, media: m.media)
            if full && text && !m.deleted && !GapRules.textOnly(kind) { return nil }
            return gapItem(m, kind: kind, full: full, text: text)
        }
    }

    func gapItem(_ m: ChatMessage, kind: Int, full: Bool, text: Bool) -> GapItem {
        let editedAt = store.editedAt(m.id)
        let withContent = full && !m.deleted
        let media = m.media
        let viewOnce = media?.viewOnce != nil
        let group = isGroupChat(m.chat)
        var item = GapItem(id: m.id, chat: m.chat, sender: m.outgoing ? myKey : (group ? (m.sender ?? "") : m.chat), outgoing: m.outgoing,
                           kind: kind, timestamp: m.receivedAt, sentAt: m.sentAt)
        item.full = full
        // Ein Zustand trägt den Text nur, wenn er bearbeitet wurde (die neuere Fassung gewinnt).
        item.text = m.deleted ? nil : (full || editedAt > 0 ? m.text : nil)
        if withContent && !viewOnce, let bytes = gapMedia(m, kind: kind), bytes.count <= Messenger.gapMaxMedia { item.media = bytes }
        item.mediaWidth = m.hasImage ? m.imageWidth : (media?.file?.width ?? 0)
        item.mediaHeight = m.hasImage ? m.imageHeight : (media?.file?.height ?? 0)
        item.mediaDuration = media?.voice?.durationMs ?? media?.file?.durationMs ?? media?.viewOnce?.durationMs ?? 0
        if withContent, let wave = media?.voice?.waveform, !wave.isEmpty { item.waveform = wave }
        item.played = !m.outgoing && media?.voice != nil && media?.opened == true
        if withContent && !viewOnce, let ref = media?.file, let f = store.file(ref.fileId), let fid = Data(hex: ref.fileId) {
            item.file = FileOffer(fileId: fid, name: f.name, mime: f.mime, size: f.size, chunkSize: f.chunkSize, key: f.key, hashes: f.hashes,
                                  width: ref.width, height: ref.height, durationMs: ref.durationMs, videoNote: ref.videoNote, gif: ref.gif)
        }
        item.replyTo = m.replyTo
        item.status = m.outgoing ? Messenger.gapStatus(m.status) : GapRules.Status.delivered
        item.read = m.outgoing || m.read
        item.deleted = m.deleted
        item.forwarded = m.forwarded
        if withContent, let link = m.link {
            item.linkUrl = link.url
            item.linkTitle = link.title
            item.linkDescription = link.description
            if !text, let image = link.image, image.count <= Messenger.gapMaxLinkImage { item.linkImage = image }
        }
        if let l = media?.location {
            item.latitude = l.lat
            item.longitude = l.lon
            item.accuracy = l.accuracy
            item.locationUpdatedAt = l.updatedAt
            item.liveUntil = max(0, l.liveUntil)
            // Eigener Live-Standort, den dieses Gerät teilt: Das andere zeigt ihn mit den Positionen von hier.
            if m.outgoing, l.isLive { item.liveDevice = l.device ?? (l.isActive(now: Store.now()) ? myDevice : nil) }
        }
        item.expiresAt = m.expiresAt
        item.editedAt = editedAt
        item.storyId = m.storyId
        item.albumId = media?.album?.id
        item.albumIndex = media?.album?.index ?? 0
        item.viewOnce = viewOnce
        item.viewedAt = viewOnce && media?.opened == true ? max(1, m.receivedAt) : 0
        item.radio = media?.voice?.radio == true
        if let r = media?.locationRequest {
            item.requestState = r.answer
            item.requestUntil = r.until
        }
        if withContent, let p = m.poll {
            let options = (try? JSONEncoder().encode(p.options)).map { String(decoding: $0, as: UTF8.self) } ?? "[]"
            item.poll = GapPoll(options: options, multiple: p.multiple, endsAt: p.endsAt ?? 0, closedAt: m.pollClosedAt == 1 ? max(1, m.receivedAt) : m.pollClosedAt,
                                votes: m.votes.prefix(Messenger.gapMaxList).map { GapVote(voter: $0.key, choices: $0.value.choices.sorted().map(String.init).joined(separator: ","), at: $0.value.at) })
        }
        if withContent { item.reactions = m.reactions.prefix(Messenger.gapMaxList).map { GapReaction(reactor: $0.key, emoji: $0.value.emoji, at: $0.value.at) } }
        if m.outgoing { item.receipts = gapReceipts(m, group: group) }
        // Erwähnungen gehören zum Text: nur, wenn er mitgeht.
        if !m.deleted && (full || editedAt > 0) { item.mentions = m.mentions }
        if withContent, let s = media?.sticker { item.sticker = Messenger.stickerJSON(s) }
        item.thread = m.thread
        return item
    }

    /// Häkchen einer eigenen Nachricht je Empfänger; im Einzelchat ohne Einträge aus dem Status der Nachricht.
    private func gapReceipts(_ m: ChatMessage, group: Bool) -> [GapReceipt] {
        let stored = store.receipts(chat: m.chat, messageId: m.id)
        if !stored.isEmpty || group {
            return stored.prefix(Messenger.gapMaxList).map { GapReceipt(recipient: $0.peer, sent: $0.sentAt, delivered: $0.deliveredAt, read: $0.readAt, opened: $0.openedAt) }
        }
        guard m.status == .delivered || m.status == .read else { return [] }
        let at = max(1, m.receivedAt)
        return [GapReceipt(recipient: m.chat, sent: at, delivered: at, read: m.status == .read ? at : 0, opened: m.media?.opened == true ? at : 0)]
    }

    /// StickerInfo wie die Spalte MessageEntity.sticker der App (kotlinx-JSON ohne Vorgabewerte).
    static func stickerJSON(_ s: StickerInfo) -> String? {
        var o = [String: Any]()
        if let v = s.id { o["id"] = v }
        if let v = s.emoji { o["emoji"] = v }
        if s.animated { o["animated"] = true }
        if s.lottie { o["lottie"] = true }
        if let v = s.packId { o["packId"] = v }
        if let v = s.packName { o["packName"] = v }
        if let v = s.publisher { o["publisher"] = v }
        if let v = s.label { o["label"] = v }
        guard let data = try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys]) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    static func stickerInfo(json: String?) -> StickerInfo? {
        guard let json, let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] else { return nil }
        return StickerInfo(id: o["id"] as? String, emoji: o["emoji"] as? String, animated: o["animated"] as? Bool ?? false, lottie: o["lottie"] as? Bool ?? false,
                           packId: o["packId"] as? String, packName: o["packName"] as? String, publisher: o["publisher"] as? String, label: o["label"] as? String)
    }

    // ---------------------------------------------------------------- Übernehmen

    /// Gelieferte still übernehmen (OwnGapStore.apply); liefert die IDs, die hier „für mich“ gelöscht sind.
    func gapApply(_ items: [GapItem], from peer: String) async -> [String] {
        var dropped = [String]()
        var touched = Set<String>()
        var inserted = 0
        for item in items {
            switch await gapApplyOne(item) {
            case .inserted:
                inserted += 1
                touched.insert(item.chat)
            case .changed: touched.insert(item.chat)
            case .dropped: dropped.append(item.id)
            case .none: break
            }
        }
        for c in touched { emit(.changed(chat: c)) }
        if !touched.isEmpty { clearDeliveredNotifications(chats: touched) }
        if inserted > 0 || !dropped.isEmpty {
            log.info("Lückenfüller: \(inserted) Nachricht(en) von \(String(peer.prefix(8)), privacy: .public) übernommen, \(dropped.count) hier gelöscht")
        }
        return dropped
    }

    private enum GapApplied { case inserted, changed, dropped, none }

    private func gapApplyOne(_ item: GapItem) async -> GapApplied {
        guard GapItems.valid(item, myKey: myKey), gapChat(item.chat) else { return .none }
        if let local = store.message(item.id, chat: item.chat) {
            let sameSender = local.outgoing ? item.outgoing : (!isGroupChat(item.chat) || local.sender == nil || local.sender == item.sender)
            return sameSender && gapMergeState(local, item) ? .changed : .none
        }
        guard item.full else { return .none }
        let pending = store.ownPending(item.id).map(\.kind)
        let ahead = OwnPending.arrival(pending)
        if ahead.drop || !store.deletedForMe([item.id]).isEmpty { return .dropped }
        // Chat hier geleert: Was davor war, bleibt weg.
        if let cleared = store.ownClock(OwnStateRules.chatItem(item.chat, OwnStateRules.cleared)), item.timestamp <= cleared { return .none }
        if !item.outgoing, store.contact(item.sender)?.blocked == true { return .none }
        let now = Store.now()
        if (1...now).contains(item.expiresAt) { return .none }
        if !isGroupChat(item.chat) { _ = ensureContact(item.chat) }
        let payload = gapPayload(item)
        guard let incoming = await incomingMedia(item.chat, payload, now: now, autoDownload: false) else { return .none }
        let text = item.deleted ? "" : String((incoming.text ?? item.text ?? "").prefix(Messenger.maxText))
        let inserted = store.insert(ChatMessage(
            id: item.id, chat: item.chat, outgoing: item.outgoing, kind: .text, text: text, sentAt: max(item.sentAt, 1),
            receivedAt: min(max(item.timestamp, 1), now), status: item.outgoing ? Messenger.messageStatus(gap: item.status) : .delivered,
            read: item.outgoing || item.read || ahead.read, replyTo: payload.replyTo, expiresAt: max(0, item.expiresAt),
            edited: item.editedAt > 0, deleted: item.deleted
        ))
        guard inserted else { return .none }
        if !item.deleted {
            if payload.poll != nil || payload.link != nil || payload.thread != nil || payload.forwarded {
                store.setExtras(chat: item.chat, id: item.id, poll: payload.poll, link: payload.link, thread: payload.thread, forwarded: payload.forwarded)
            }
            if let image = payload.image { store.setImage(chat: item.chat, id: item.id, data: image, width: payload.imageWidth, height: payload.imageHeight) }
            await applyIncomingMedia(item.chat, item.id, incoming, now: now, outgoing: item.outgoing)
            if item.liveUntil > 0 { gapLiveLocation(item, now: now) }
            if item.kind == GapRules.Kind.locationRequest, item.requestUntil > 0 {
                var media = store.media(chat: item.chat, id: item.id) ?? MessageMedia()
                media.locationRequest = .init(until: item.requestUntil, answer: (0...2).contains(item.requestState) ? item.requestState : 0)
                store.setMedia(chat: item.chat, id: item.id, media)
            }
        }
        if isGroupChat(item.chat) {
            let mentions = item.deleted ? [] : Mention.clean(item.mentions, text: item.text ?? "")
            store.setGroupMessageInfo(chat: item.chat, id: item.id, sender: item.outgoing ? nil : item.sender, mentions: mentions)
        }
        if item.viewOnce && !item.deleted {
            // „Einmal ansehen“ kommt ohne Medium: eingehend gilt es hier als geöffnet (dort lässt es sich noch ansehen).
            let kind: MessageMedia.ViewOnceKind = item.kind == GapRules.Kind.image ? .photo : (item.kind == GapRules.Kind.voice ? .voice : .video)
            var media = MessageMedia()
            media.viewOnce = .init(kind: kind, width: item.mediaWidth, height: item.mediaHeight, durationMs: item.mediaDuration)
            media.opened = !item.outgoing || item.viewedAt > 0
            store.setMedia(chat: item.chat, id: item.id, media)
        } else if !item.outgoing && (item.played || ahead.opened) {
            _ = store.updateMedia(chat: item.chat, id: item.id) { $0.opened = true }
        }
        if item.editedAt > 0 { store.noteEdited(item.id, at: item.editedAt) }
        for r in item.reactions.prefix(Messenger.gapMaxList) where r.reactor.isMeshKey && ReactionRules.accepts(r.emoji) {
            _ = store.setReaction(chat: item.chat, messageId: item.id, from: r.reactor, emoji: r.emoji, at: r.at)
        }
        if let poll = item.poll {
            for v in poll.votes.prefix(Messenger.gapMaxList) where v.voter.isMeshKey {
                _ = store.setVote(chat: item.chat, pollId: item.id, voter: v.voter, choices: Messenger.gapChoices(v.choices), at: v.at)
            }
            if poll.closedAt > 0, let m = store.message(item.id, chat: item.chat) { store.closePoll(chat: item.chat, pollId: item.id, votes: m.votes, at: poll.closedAt) }
        }
        if item.outgoing { gapReceipts(item.receipts, chat: item.chat, id: item.id) }
        store.clearOwnPending(item.id)
        return .inserted
    }

    /// Live-Standort einer gelieferten Nachricht (GapItems.entity): läuft weiter wie dort. Einen eigenen teilt nie dieses Gerät – ohne
    /// das andere Gerät, das ihn misst, gilt er als beendet.
    private func gapLiveLocation(_ item: GapItem, now: Int64) {
        let sharing = item.liveDevice.flatMap { $0 != myDevice && $0.isMeshKey ? $0 : nil }
        store.updateMedia(chat: item.chat, id: item.id) { media in
            guard var l = media.location else { return }
            l.liveUntil = min(item.liveUntil, now + Messenger.maxLiveMs)
            if item.outgoing {
                l.device = sharing
                if sharing == nil { l.liveUntil = min(l.liveUntil, now) }
            }
            l.updatedAt = min(max(item.locationUpdatedAt, 0), now)
            l.senderAt = max(item.sentAt, 1) + max(0, Messenger.difference(l.updatedAt, item.timestamp))
            media.location = l
        }
    }

    static func gapChoices(_ text: String) -> [Int] {
        var seen = Set<Int>()
        return text.split(separator: ",").compactMap { Int($0) }.filter { (0..<64).contains($0) && seen.insert($0).inserted }
    }

    /// Inhalt einer gelieferten Nachricht als MessagePayload – dieselben Prüfungen der Medien wie beim Empfang (incomingMedia).
    func gapPayload(_ item: GapItem) -> MessagePayload {
        var p = MessagePayload(id: item.id, sentAt: max(item.sentAt, 1), text: item.deleted ? nil : item.text,
                               replyTo: item.replyTo.flatMap { GapItems.validMessageId($0) ? $0 : nil })
        if isGroupChat(item.chat) { p.groupId = item.chat }
        guard !item.deleted else { return p }
        p.forwarded = item.forwarded
        p.storyId = item.storyId.flatMap { GapItems.validMessageId($0) ? $0 : nil }
        p.thread = item.thread.flatMap { GapItems.validMessageId($0) && $0 != item.id ? $0 : nil }
        p.replyFallback = item.replyFallback
        if let url = item.linkUrl, url.count <= 2048, url.hasPrefix("https://") || url.hasPrefix("http://") {
            p.link = LinkPreview(url: url, title: item.linkTitle.map { String($0.prefix(200)) }, description: item.linkDescription.map { String($0.prefix(300)) },
                                 image: item.linkImage.flatMap { $0.count <= Messenger.gapMaxLinkImage ? $0 : nil })
        }
        if let poll = item.poll, let data = poll.options.data(using: .utf8), let options = try? JSONDecoder().decode([String].self, from: data), options.count >= 2 {
            p.poll = PollInfo(options: Array(options.prefix(12)), multiple: poll.multiple, endsAt: poll.endsAt > 0 ? poll.endsAt : nil)
        }
        guard !item.viewOnce else { return p }
        let sticker = Messenger.stickerInfo(json: item.sticker)
        switch item.kind {
        case GapRules.Kind.image:
            p.image = item.media
            p.imageWidth = max(0, min(item.mediaWidth, 100_000))
            p.imageHeight = max(0, min(item.mediaHeight, 100_000))
            p.sticker = sticker
        case GapRules.Kind.voice:
            if let file = item.file {
                p.file = file
            } else {
                p.audio = item.media
            }
            p.audioDurationMs = max(0, item.mediaDuration)
            p.waveform = item.waveform
            p.radio = item.radio
        case GapRules.Kind.file:
            if var file = item.file {
                file.thumbnail = item.media
                p.file = file
            }
            p.sticker = sticker
        case GapRules.Kind.location:
            if let lat = item.latitude, let lon = item.longitude {
                p.location = LocationInfo(lat: lat, lon: lon, accuracy: item.accuracy)
            }
        case GapRules.Kind.contact:
            p.vcard = item.media.map { String(decoding: $0, as: UTF8.self) }
        case GapRules.Kind.event:
            p.ics = item.media.map { String(decoding: $0, as: UTF8.self) }
        case GapRules.Kind.stickerPack:
            if let data = item.media { p.stickerPack = StickerPackShare(data: data) }
        default:
            break
        }
        if let id = item.albumId, GapItems.validMessageId(id) { p.album = AlbumInfo(id: id, index: max(0, min(item.albumIndex, 100))) }
        return p
    }

    /// Zustand einer vorhandenen Nachricht nach vorn angleichen (GapItems.stateChange). true = etwas geändert.
    private func gapMergeState(_ local: ChatMessage, _ item: GapItem) -> Bool {
        guard local.outgoing == item.outgoing else { return false }
        var changed = false
        if item.deleted && !local.deleted {
            if local.outgoing { store.deleteOwn(chat: local.chat, ids: [local.id]) } else { store.deleteMessages(chat: local.chat, ids: [local.id]) }
            changed = true
        }
        let textKind = local.media == nil || (local.hasImage && local.media?.sticker == nil)
        if !item.deleted && !local.deleted, let text = item.text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
           item.editedAt > store.editedAt(local.id), textKind, local.poll == nil {
            let body = String(text.prefix(Messenger.maxText))
            if local.outgoing { store.editOwnMessage(chat: local.chat, id: local.id, text: body) } else { store.editMessage(chat: local.chat, id: local.id, text: body) }
            store.noteEdited(local.id, at: item.editedAt)
            changed = true
        }
        if !local.outgoing && item.read && !local.read {
            changed = !store.markReadIds(chat: local.chat, ids: [local.id]).isEmpty || changed
        }
        if !local.outgoing, local.media?.opened != true,
           (local.media?.voice != nil && item.played) || (local.media?.viewOnce != nil && item.viewedAt > 0) {
            changed = store.updateMedia(chat: local.chat, id: local.id) { $0.opened = true } || changed
        }
        if local.outgoing && !item.receipts.isEmpty {
            let before = local.status
            gapReceipts(item.receipts, chat: local.chat, id: local.id)
            changed = changed || store.message(local.id, chat: local.chat)?.status != before
        }
        return changed
    }

    /// Häkchen je Empfänger übernehmen – sie wachsen nur.
    private func gapReceipts(_ receipts: [GapReceipt], chat: String, id: String) {
        let now = Store.now()
        let group = isGroupChat(chat)
        for r in receipts.prefix(Messenger.gapMaxList) where r.recipient.isMeshKey {
            if group || !store.receipts(chat: chat, messageId: id).isEmpty {
                store.updateReceipt(chat: chat, messageId: id, peer: r.recipient) { s in
                    if s.sentAt == 0 && r.sent > 0 { s.sentAt = min(r.sent, now) }
                    if s.deliveredAt == 0 && r.delivered > 0 { s.deliveredAt = min(r.delivered, now) }
                    if s.readAt == 0 && r.read > 0 { s.readAt = min(r.read, now) }
                    if s.openedAt == 0 && r.opened > 0 { s.openedAt = min(r.opened, now) }
                }
            }
            if !group && r.recipient == chat {
                if r.read > 0 {
                    store.raiseStatus(chat: chat, ids: [id], to: .read)
                } else if r.delivered > 0 {
                    store.raiseStatus(chat: chat, ids: [id], to: .delivered)
                } else if r.sent > 0 {
                    store.raiseStatus(chat: chat, ids: [id], to: .sent)
                }
                if r.opened > 0 { _ = store.updateMedia(chat: chat, id: id) { $0.opened = true } }
            } else if group && r.delivered > 0 {
                store.raiseStatus(chat: chat, ids: [id], to: .delivered)
            }
        }
    }

    // ---------------------------------------------------------------- Uhren und Ereignisse

    func gapClocks() -> [String: Int64] { store.ownClocks() }

    /// Abgleich-Ereignisse („own“, kodiert) für die Uhren [items] – mit den Werten, wie sie hier stehen (OwnGapStore.events).
    func gapEvents(_ items: [String]) async -> [Data] {
        let clocks = store.ownClocks()
        var out = [Data]()
        var settings = [OwnSetting]()
        var groups = [String](), broadcasts = [String](), lists = [String]()
        var stickers = [String]()
        for item in items {
            guard let at = clocks[item] else { continue }
            if StickerSyncRules.isItem(item) {
                stickers.append(item)
            } else if let list = ChatListSync.parseClock(item) {
                if !lists.contains(list.id) { lists.append(list.id) }
            } else if item == OwnStateRules.profile {
                var p = await profilePayload(for: myKey, intro: false)
                p.version = at
                p.nodes = nil
                p.mailboxes = nil
                p.pushEndpoint = nil
                out += gapOwn(nil, .profile(p))
            } else if item.hasPrefix("contact:") {
                if let e = gapContactEvent(item, at: at) { out += gapOwn(nil, .device(.ownContact(e))) }
            } else if item.hasPrefix("chat:") {
                let rest = String(item.dropFirst("chat:".count))
                let parts = rest.split(separator: ":", maxSplits: 1).map(String.init)
                if parts.count == 2, GroupSync.validItem(parts[1]) {
                    if !groups.contains(parts[0]) { groups.append(parts[0]) }
                } else if parts.count == 2, BroadcastSync.validItem(parts[1]) {
                    if !broadcasts.contains(parts[0]) { broadcasts.append(parts[0]) }
                } else if let colon = rest.lastIndex(of: ":") {
                    let chat = String(rest[..<colon]), field = String(rest[rest.index(after: colon)...])
                    if let (c, payload) = gapChatEvent(chat, field: field, at: at) { out += gapOwn(c, payload) }
                }
            } else if item.hasPrefix("setting:") {
                let key = String(item.dropFirst("setting:".count))
                if AccountSync.isSynced(key), let value = AccountSync.encode(store, key) { settings.append(OwnSetting(key: key, value: value, at: at)) }
            }
        }
        for chunk in stride(from: 0, to: settings.count, by: AccountSync.maxEntries) {
            out += gapOwn(nil, .device(.ownSettings(Array(settings[chunk..<min(chunk + AccountSync.maxEntries, settings.count)]))))
        }
        for id in groups { if let g = gapGroupEvent(id) { out += gapOwn(id, .device(.ownGroup(g))) } }
        for id in broadcasts { if let b = gapBroadcastEvent(id) { out += gapOwn(nil, .device(.ownBroadcast(b))) } }
        for id in lists { if let l = gapListEvent(id) { out += gapOwn(nil, .device(.ownChatList(l))) } }
        for s in stickerGapEvents(stickers) { out += gapOwn(nil, .device(.ownStickers(s))) }
        return out
    }

    private func gapOwn(_ chat: String?, _ payload: Payload) -> [Data] {
        guard let inner = try? payload.encode(), let bytes = try? Payload.device(.own(OwnPayload(chat: chat, inner: inner))).encode() else { return [] }
        return [bytes]
    }

    /// „contact:<Schlüssel>:<Feld>“ → Kontakt-Abgleich mit dem Wert, wie er hier steht.
    private func gapContactEvent(_ item: String, at: Int64) -> OwnContact? {
        let rest = item.dropFirst("contact:".count)
        guard let colon = rest.firstIndex(of: ":") else { return nil }
        let key = String(rest[..<colon]), field = String(rest[rest.index(after: colon)...])
        guard let c = store.contact(key) else { return field == OwnStateRules.saved ? OwnContact(key: key, at: at, saved: false) : nil }
        switch field {
        case OwnStateRules.saved: return OwnContact(key: key, at: at, saved: c.saved, name: c.name)
        case OwnStateRules.alias: return OwnContact(key: key, at: at, alias: c.alias ?? "", name: c.name)
        case OwnStateRules.blocked: return OwnContact(key: key, at: at, blocked: c.blocked, name: c.name)
        case OwnStateRules.verified: return OwnContact(key: key, at: at, verified: c.verified, name: c.name)
        default: return nil
        }
    }

    /// „chat:<ID>:<Feld>“ → Chat-Abgleich (Chat für den Umschlag, Inhalt). Broadcast-Listen tragen die UUID.
    private func gapChatEvent(_ chat: String, field: String, at: Int64) -> (String, Payload)? {
        let local: String
        if chat.isMeshKey || chat.isNetChat || isGroupChat(chat) {
            local = chat
        } else if ChatListSync.validId(chat) {
            local = BroadcastRules.idPrefix + chat
        } else {
            return nil
        }
        let exists: Bool
        if BroadcastRules.isListId(local) {
            exists = store.broadcastList(local) != nil
        } else if GapItems.isGroup(local) {
            exists = isGroupChat(local)
        } else {
            // Gelöschter Einzelchat ohne Neues: gilt als gelöscht (Chats/Messenger+ChatDelete.swift).
            exists = (store.contact(local) != nil || local.isNetChat) && !store.isChatDeleted(local)
        }
        let s = store.chatSettings(local)
        let flags = store.chatFlags()[local]
        switch field {
        case OwnStateRules.pinned: return exists ? (chat, .device(.ownChat(OwnChat(chat: chat, at: at, pinned: s.pinned)))) : nil
        case OwnStateRules.muted: return exists ? (chat, .device(.ownChat(OwnChat(chat: chat, at: at, muted: s.muted)))) : nil
        case OwnStateRules.archived: return exists ? (chat, .device(.ownChat(OwnChat(chat: chat, at: at, archived: s.archived)))) : nil
        case OwnStateRules.favorite: return exists ? (chat, .device(.ownChat(OwnChat(chat: chat, at: at, favorite: flags?.favorite ?? false)))) : nil
        case OwnStateRules.locked: return exists ? (chat, .device(.ownChat(OwnChat(chat: chat, at: at, locked: store.lockedChats().contains(local))))) : nil
        case OwnStateRules.cleared: return (chat, .device(.ownChat(OwnChat(chat: chat, at: at, cleared: at, deleted: !exists))))
        case OwnStateRules.timer:
            guard exists else { return nil }
            return (chat, .timer(groupId: GapItems.isGroup(local) ? local : nil, disappearingMs: s.disappearingMs, at: at))
        default: return nil
        }
    }

    /// Gruppenstand für die eigenen Geräte (mit Einladungsgeheimnis) samt Uhren – unsigniert, nur unter eigenen Geräten.
    private func gapGroupEvent(_ id: String) -> OwnGroup? {
        guard isGroupChat(id), let g = store.group(id), !g.placeholder, !g.anonymous else { return nil }
        var u = groupUpdateOf(g, members: store.groupMembers(id), bans: store.groupBans(id))
        u.invite = g.inviteSecret.flatMap { Data(hex: $0) }
        let images = store.groupImages(id)
        u.avatar = images.avatar
        u.banner = images.banner
        return OwnGroup(group: u, clocks: Array(ItemMerge.clockList(groupClocks(id)).prefix(GroupSync.maxClocks)))
    }

    private func gapBroadcastEvent(_ wire: String) -> OwnBroadcast? {
        guard let list = store.broadcastList(BroadcastRules.idPrefix + wire) else { return nil }
        let prefix = broadcastPrefix(wire)
        var clocks = [String: Int64]()
        for (item, at) in store.ownClocks(prefix: prefix) where BroadcastSync.validItem(String(item.dropFirst(prefix.count))) {
            clocks[String(item.dropFirst(prefix.count))] = at
        }
        let recipients = list.recipients.compactMap { k in Data(hex: k).map { GroupMember(key: $0, name: store.contact(k)?.displayName ?? "") } }
        return OwnBroadcast(id: wire, name: list.name, recipients: recipients, clocks: Array(ItemMerge.clockList(clocks).prefix(BroadcastSync.maxClocks)),
                            createdAt: list.createdAt)
    }

    private func gapListEvent(_ id: String) -> OwnChatList? {
        let state = chatListState(id) ?? ChatListSync.State(name: "", deleted: true)
        let prefix = ChatListSync.clockPrefix(id)
        var clocks = [String: Int64]()
        for (item, at) in store.ownClocks(prefix: prefix) { clocks[String(item.dropFirst(prefix.count))] = at }
        return OwnChatList(id: id, name: state.name, emoji: state.emoji, color: state.color, position: state.position,
                           chats: Array(state.chats.sorted().prefix(ChatListSync.maxChats)), deleted: state.deleted,
                           clocks: ChatListSync.ordered(state, clocks).map { OwnClockInfo(item: $0.0, at: $0.1) })
    }

    func gapDeleteForMe(_ ids: [String]) -> Data {
        gapOwn(nil, .device(.deleteMe(ids: ids))).first ?? Data()
    }

    /// Ereignisse aus einer Runde wie ein Abgleich im Umschlag.
    func gapApplyEvents(_ events: [Data], from peer: String) async {
        guard isOwnDevice(peer) else { return }
        for bytes in events {
            guard case .device(.own(let own)) = try? Payload.decode(bytes) else { continue }
            // Was scheitert, holt die nächste Runde nach.
            try? await onOwn(from: peer, own)
        }
    }
}
