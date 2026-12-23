import Foundation

/// „Erneut senden“ wie in der App (ChatRepository.retry, ui/chat/FailedMessage.kt): Eine eigene Nachricht, deren Umschläge
/// abgelaufen sind bzw. die die Bridge ablehnte, geht noch einmal hinaus – mit derselben ID, damit niemand sie doppelt bekommt,
/// und in Gruppen nur an die Mitglieder, bei denen sie noch nicht ankam. Der Inhalt entsteht neu aus dem, was hier gespeichert
/// ist (Text, Foto, Ton, Datei-Manifest, Karte, Standort, Umfrage, Thread, Erwähnungen, „Einmal ansehen“).
///
/// Unterschied zur App: iOS kennt keinen Platzhalter für Medien, deren Vorbereitung scheiterte (ChatRepository.isUnsent) –
/// Fotos, Videos und Dateien sind hier schon fertig, wenn die Nachricht gespeichert wird.
public enum ResendRules {
    /// Fehlgeschlagen und noch nicht gelöscht – dann zeigt die Blase das rote Ausrufezeichen (ChatRepository.isFailed).
    public static func isFailed(_ m: ChatMessage) -> Bool {
        m.outgoing && !m.deleted && m.status == .failed && m.kind != .system
    }

    /// Lebensdauer beim Empfänger, wie sie beim ersten Senden mitging (expiresInMs); 0 = bleibt.
    public static func expiresInMs(_ m: ChatMessage) -> Int64 {
        m.expiresAt > 0 ? max(1, m.expiresAt - m.receivedAt) : 0
    }
}

/// Ergebnis von [Messenger.resend] (Resend der App): gesendet, wieder gescheitert oder geht nicht mehr (Medium weg, Chat
/// verlassen, Kontakt blockiert).
public enum ResendResult: Sendable, Equatable {
    case sent, failed, gone
}

extension Messenger {
    /// Eigene Nachricht [messageId] in [chat] erneut senden (siehe [ResendRules]).
    public func resend(_ messageId: String, in chat: String) async -> ResendResult {
        guard let m = store.message(messageId, chat: chat), m.outgoing, !m.deleted, m.kind != .system else { return .gone }
        if BroadcastRules.isListId(chat) { return await resendBroadcast(m) }
        if chat.isNetChat { return await resendNet(m) }
        if isGroupChat(chat) { return await resendGroup(m) }
        guard chat.isMeshKey, let c = store.contact(chat), !c.blocked else { return .gone }
        // Schon angekommen: nichts mehr zu tun.
        if m.status >= .delivered { return .sent }
        guard let p = await resendPayload(m) else { return .gone }
        store.deleteOwnEnvelopes(messageTag: m.id)
        store.raiseStatus(chat: chat, ids: [m.id], to: .pending)
        emit(.changed(chat: chat))
        do {
            var ids = try await profileIfNeeded(chat)
            ids.append(try seal(.message(p), to: chat, messageId: m.id))
            await engine.announce(ids)
            await refreshWanted()
            return .sent
        } catch {
            store.raiseStatus(chat: chat, ids: [m.id], to: .failed)
            emit(.changed(chat: chat))
            return .failed
        }
    }

    /// Gruppe: nur an die heutigen Mitglieder, bei denen sie noch nicht ankam (wie ChatRepository.retry).
    private func resendGroup(_ m: ChatMessage) async -> ResendResult {
        let chat = m.chat
        guard let g = store.group(chat), g.active, mayPostInGroup(chat), let keys = senderKeys(of: g), var p = await resendPayload(m) else { return .gone }
        let me = selfKey(of: g)
        let receipts = store.groupReceipts(chat: chat, messageId: m.id)
        let targets = store.groupMembers(chat).map(\.key).filter { $0 != me && $0 != myKey && (receipts[$0] ?? .pending) < .delivered }
        let tag = Messenger.groupEnvelopeTag(chat: chat, messageId: m.id)
        store.deleteOwnEnvelopes(messageTag: tag)
        guard !targets.isEmpty else {
            if receipts.isEmpty { store.raiseStatus(chat: chat, ids: [m.id], to: .read) } else { refreshGroupStatus(chat: chat, messageId: m.id) }
            emit(.changed(chat: chat))
            return .sent
        }
        p.groupId = chat
        if marksTally(g) { p.tally = true }
        if g.anonymous { p.sharedStory = nil }
        store.addGroupReceipts(chat: chat, messageId: m.id, members: targets)
        store.raiseStatus(chat: chat, ids: [m.id], to: .pending)
        emit(.changed(chat: chat))
        var ids = [String]()
        let fan = targets.count >= FanPlan.minItems
        do {
            for r in targets {
                if !g.anonymous { ids += (try? await profileIfNeeded(r)) ?? [] }
                ids.append(try seal(.message(p), to: r, messageId: tag, from: keys, fan: fan))
            }
        } catch {
            store.raiseStatus(chat: chat, ids: [m.id], to: .failed)
            emit(.changed(chat: chat))
            return .failed
        }
        await engine.announce(ids)
        await refreshWanted()
        return .sent
    }

    /// Netz-Chat: dieselbe Sendung (gleiche Kennung) noch einmal an die Bridge – sie erkennt Wiederholungen daran.
    private func resendNet(_ m: ChatMessage) async -> ResendResult {
        let chat = m.chat
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.paired, netMayWrite(chat), var p = await resendPayload(m) else { return .gone }
        let ref = store.netRef(chat: chat, id: m.id)
        let txn = ref?.txn ?? m.id
        p.id = txn
        p.groupId = nil
        p.tally = false
        p.mentions = mentionsToNet(p.mentions, bridge: b)
        p.replyTo = m.replyTo.map { store.netEventId(chat: chat, id: $0) ?? $0 } ?? m.storyId.flatMap { store.netStory($0)?.eventId }
        p.thread = m.thread.map { store.netEventId(chat: chat, id: $0) ?? $0 }
        if !b.has("preview.v1") { p.link = nil }
        store.setNetRef(NetMessageRef(chat: chat, id: m.id, eventId: ref?.eventId, txn: txn, error: nil))
        store.deleteOwnEnvelopes(messageTag: m.id)
        store.raiseStatus(chat: chat, ids: [m.id], to: .pending)
        emit(.changed(chat: chat))
        do {
            try await sendNetPayload(b, c, txn: txn, .message(p), messageId: m.id)
            return .sent
        } catch {
            store.raiseStatus(chat: chat, ids: [m.id], to: .failed)
            emit(.changed(chat: chat))
            return .failed
        }
    }

    /// Rundnachricht: nur die Kopien noch einmal, die nicht ankamen.
    private func resendBroadcast(_ master: ChatMessage) async -> ResendResult {
        var results = [ResendResult]()
        for copy in store.broadcastCopies(master.id) where copy.status == .failed {
            results.append(await resend(copy.copyId, in: copy.recipient))
        }
        emit(.changed(chat: master.chat))
        if results.contains(.sent) { return .sent }
        if results.contains(.failed) { return .failed }
        return .gone
    }

    /// Inhalt einer eigenen Nachricht, neu gebaut aus dem Gespeicherten (payloadFor/retryPayload der App); nil = das Medium
    /// ist nicht mehr da (Foto, Ton oder Datei auf diesem Gerät gelöscht).
    func resendPayload(_ m: ChatMessage) async -> MessagePayload? {
        var p = MessagePayload(id: m.id, sentAt: m.sentAt, text: m.text.isEmpty ? nil : m.text, replyTo: m.replyTo,
                               expiresInMs: ResendRules.expiresInMs(m))
        p.forwarded = m.forwarded
        p.link = m.link
        p.poll = m.poll
        p.thread = m.thread
        p.replyFallback = m.thread != nil && m.replyTo == m.thread
        p.mentions = m.mentions
        if let story = m.storyId {
            if m.sharedStory { p.sharedStory = story } else { p.storyId = story }
        }
        let media = m.media
        if let vo = media?.viewOnce {
            // „Einmal ansehen“ (ViewOnce.wrap): das Medium im eigenen Feld, im Text nur der Hinweis für Ältere.
            p.text = Messenger.viewOnceFallback(vo.kind)
            p.mentions = []
            switch vo.kind {
            case .photo:
                guard let jpeg = store.attachment(chat: m.chat, id: m.id, kind: "once") else { return nil }
                p.viewOnce = ViewOnceMedia(image: jpeg, width: vo.width, height: vo.height)
            case .voice:
                guard let audio = store.attachment(chat: m.chat, id: m.id, kind: "once") else { return nil }
                p.viewOnce = ViewOnceMedia(audio: audio, audioDurationMs: vo.durationMs)
            case .video:
                guard let ref = media?.file, var offer = await files.offer(fileId: ref.fileId) else { return nil }
                offer.width = ref.width
                offer.height = ref.height
                offer.durationMs = ref.durationMs
                p.viewOnce = ViewOnceMedia(file: offer)
            }
            return p
        }
        if m.hasImage {
            guard let image = store.image(chat: m.chat, id: m.id) else { return nil }
            p.image = image
            p.imageWidth = m.imageWidth
            p.imageHeight = m.imageHeight
        }
        guard let media else { return p }
        p.sticker = media.sticker
        if let a = media.album { p.album = AlbumInfo(id: a.id, index: a.index) }
        if let voice = media.voice {
            p.audioDurationMs = voice.durationMs
            p.waveform = voice.waveform.isEmpty ? nil : voice.waveform
            p.radio = voice.radio
            if media.file == nil {
                guard let audio = store.attachment(chat: m.chat, id: m.id, kind: "audio") else { return nil }
                p.audio = audio
            }
        }
        if let ref = media.file {
            // Manifest der fertigen Datei (fileOfferFor der App) – Sprachnachricht und Sticker-Paket ohne Vorschaubild.
            guard var offer = await files.offer(fileId: ref.fileId) else { return nil }
            offer.width = ref.width
            offer.height = ref.height
            offer.durationMs = ref.durationMs
            offer.videoNote = ref.videoNote
            offer.gif = ref.gif
            if media.voice == nil && media.stickerPack == nil && ref.thumbnail { offer.thumbnail = thumbnail(of: m) }
            if media.stickerPack == nil { p.file = offer }
        }
        if let l = media.location {
            let now = Store.now()
            p.location = LocationInfo(lat: l.lat, lon: l.lon, accuracy: l.accuracy, liveUntil: l.isActive(now: now) ? l.liveUntil : 0,
                                      requestId: l.requestId, name: l.name, address: l.address)
        }
        if let r = media.locationRequest { p.locationRequest = LocationRequestInfo(until: r.until) }
        if let card = media.card {
            // Karte: vCard bzw. iCalendar ins eigene Feld, im Text die lesbare Fassung für ältere Versionen.
            p.vcard = card.vcard
            p.ics = card.ics
            p.mentions = []
            if let v = card.vcard { p.text = Cards.contactsFallback(Cards.contacts(v)) } else if let e = card.ics.flatMap(Cards.singleEvent) { p.text = Cards.eventFallback(e) }
        }
        if let pack = media.stickerPack {
            guard let data = store.attachment(chat: m.chat, id: m.id, kind: "pack") else { return nil }
            var share = StickerPackShare(data: data)
            if let fileId = pack.fileId {
                guard let offer = await files.offer(fileId: fileId) else { return nil }
                share.file = offer
            }
            p.stickerPack = share
            p.mentions = []
            p.text = StickerRules.fallback(pack.name, count: pack.count)
        }
        return p
    }
}

extension Messenger {
    /// Gelöscht, bevor sie ankam: Die wartenden Umschläge der Nachrichten [ids] gehen gar nicht erst hinaus (ChatRepository.deleteForMe,
    /// applyDeletedForEveryone) – sonst bekäme, wer offline war, sie noch.
    func withdrawEnvelopes(_ ids: [String], chat: String) {
        for id in ids {
            store.deleteOwnEnvelopes(messageTag: isGroupChat(chat) ? Messenger.groupEnvelopeTag(chat: chat, messageId: id) : id)
            store.deleteOwnRelays(messageId: id)
        }
    }
}

extension Store {
    /// Weitergaben des Hauptgeräts für diese Nachricht (Devices/Store+OwnSync.swift).
    func deleteOwnRelays(messageId: String) {
        try? db.execute("DELETE FROM envelopes WHERE id IN (SELECT envelope_id FROM own_relays WHERE message_id = ?)", [.text(messageId)])
        try? db.execute("DELETE FROM own_relays WHERE message_id = ?", [.text(messageId)])
    }

    /// Eigene Umschläge einer Nachricht ([messageTag]: ID bzw. Kennung der Gruppennachricht) – vor dem erneuten Senden, damit
    /// nichts Altes doppelt hinausgeht.
    func deleteOwnEnvelopes(messageTag: String) {
        try? db.execute("DELETE FROM envelopes WHERE message_id = ?", [.text(messageTag)])
    }
}

extension Messenger {
    /// Jünger als das vor dem Start: Die Teilen-Erweiterung kann gerade noch versiegeln.
    static let interruptedGraceMs: Int64 = 2 * 60_000
    /// So weit zurück wird gesucht – Älteres ist ohnehin abgelaufen.
    static let interruptedWindowMs: Int64 = 30 * 24 * 3_600_000

    /// Nach dem Start (ChatRepository.failInterruptedSends der App): Nachrichten, deren Versand mittendrin abbrach – iOS beendete die
    /// App zwischen dem Eintrag im Chat und dem Versiegeln –, stehen als „nicht gesendet“ da, mit „Erneut senden“, statt für immer
    /// als ausstehend. Nur im Vordergrund-Kern (die Erweiterungen laufen neben der App) und ohne weitere eigene Geräte: Was ein
    /// anderes Gerät noch zustellt, hat hier keinen Umschlag.
    func failInterruptedSends(now: Int64 = Store.now()) {
        guard !configuration.background, isPrimary, !store.listedDevices(myKey).contains(where: { $0.key != myDevice }) else { return }
        var n = 0
        for m in store.interruptedSends(since: now - Messenger.interruptedWindowMs, before: now - Messenger.interruptedGraceMs)
        where isGroupChat(m.chat) || m.chat.isMeshKey {
            store.raiseStatus(chat: m.chat, ids: [m.id], to: .failed)
            emit(.changed(chat: m.chat))
            n += 1
        }
        if n > 0 { log.info("\(n) beim letzten Mal nicht fertig gesendete Nachrichten") }
    }
}

extension Store {
    /// Eigene Nachrichten aus [since]…[before], die noch ausstehen, obwohl kein Umschlag mehr für sie wartet (InterruptedSql der App).
    /// Rundnachrichten und Netz-Chats führen ihren Stand anders.
    func interruptedSends(since: Int64, before: Int64) -> [(chat: String, id: String)] {
        ((try? db.query("""
            SELECT m.chat AS chat, m.id AS id FROM messages m
            WHERE m.outgoing = 1 AND m.deleted = 0 AND m.status = ? AND m.kind = ? AND m.received_at BETWEEN ? AND ?
              AND m.id NOT IN (SELECT message_id FROM envelopes WHERE message_id IS NOT NULL)
              AND m.chat || '/' || m.id NOT IN (SELECT message_id FROM envelopes WHERE message_id IS NOT NULL)
            """, [.int(Int64(MessageStatus.pending.rawValue)), .int(Int64(MessageKind.text.rawValue)), .int(since), .int(before)])) ?? [])
            .compactMap { r in r.text("chat").flatMap { chat in r.text("id").map { (chat, $0) } } }
    }
}
