import Foundation

/// Ergebnis von „Neuer Chat“ im Netz (create_dm).
public enum NetChatStart: Sendable, Equatable {
    case chat(String)
    case failed(NetError)
}

/// Wege zu einem neuen Chat in einem Netz.
public struct NetNewChatOptions: Sendable, Equatable {
    public var contacts = false
    public var phone = false
    public var id = false
    public var idHint: String?
    public var search = false

    public init() {}

    /// Lässt sich so überhaupt ein Chat beginnen?
    public var possible: Bool { contacts || phone || id || search }
}

/// Eigener Status, den das Netz nicht annahm ([delete] = nicht löschte) – Hinweis im Status-Tab.
public struct NetStatusProblem: Sendable, Equatable, Identifiable {
    public var id: String
    /// Netz, bei mehreren eigenen Nummern mit der Nummer („WhatsApp (…2414)“).
    public var target: String
    public var delete: Bool
    public var error: NetError?
}

/// Ergebnis einer Abfrage bei der Bridge (Kontaktliste, Suche, Gruppen einer Community).
public struct NetListResult<T: Sendable & Equatable>: Sendable, Equatable {
    public var items: [T]
    public var error: NetError?
}

/// Verbundene Netze, Teil 2 (networks/Networks.kt, NetStories.kt, NetReceipts.kt, NetSearch.kt, NetCommunities.kt der App):
/// Status aus dem Netz, „gelesen von allen“ in Gruppen, Medien ohne Prüfsummen, Neuer Chat und Suche, Communitys.
extension Messenger {
    static let netFileResult = "file:"
    public static let netContactsTimeout: TimeInterval = 45
    static let netSearchTimeout: TimeInterval = 70
    static let netMediaRequestTimeout: TimeInterval = 90
    /// Medium wiederherstellen (netMediaQueried): so lange nach der Frage ohne Block bzw. Hinweis, je Datei höchstens so oft.
    static let netMediaRestoreWait: TimeInterval = 6
    static let netMediaRestoreEvery: TimeInterval = 600
    static let netMediaRestoreTimeout: TimeInterval = 30
    static let netMaxRestoreChecked = 2000
    /// Feature des Bridge-Links (1.31): Das Gateway stellt vergessene Medien-Angebote wieder her (NetCommand „media_restore“).
    static let netMediaLocate = "medialocate.v1"
    static let netCommunityTimeout: TimeInterval = 70
    static let netContactsFresh: TimeInterval = 600
    static let netOwnKeysFresh: TimeInterval = 60

    // ---------------------------------------------------------------- Medien

    /// Von wem eine Datei kommt, die ein Netz-Chat bzw. Status aus dem Netz lädt: seine Bridge (für den Tunnel).
    func netFileSource(_ chat: String) -> String? {
        guard chat.isNetChat else { return nil }
        return store.netChat(chat)?.bridge
    }

    /// Medium, das die Bridge nicht holen konnte (NetResult „file:<id>“): Fehler merken; „media_expired“ hält den Download an.
    func onNetFileResult(_ fileId: String, _ r: NetResult) {
        let files = self.files
        if r.ok {
            net.mediaProblems[fileId] = nil
            Task { await files.startDownload(fileId) }
        } else {
            let error = r.error ?? NetError(code: "internal")
            net.mediaProblems[fileId] = error
            if error.code == "media_expired" { Task { await files.pauseDownload(fileId) } }
        }
        emit(.changed(chat: nil))
    }

    /// Medien mit Problem (Datei-ID → Fehler der Bridge) für die Hinweise unter den Blasen.
    public func netMediaProblems() -> [String: NetError] { net.mediaProblems }

    /// „Beim Handy nachfordern“ (NetCommand „media_request“): Medium, das der Server des Netzes nicht mehr hat.
    public func requestNetMedia(fileId: String) async -> NetError? {
        guard let row = store.file(fileId), let c = store.netChat(row.chat) else { return NetError(code: "not_found") }
        let r = await netCommand(c.bridge, "media_request", ["fileId": fileId], timeout: Messenger.netMediaRequestTimeout)
        guard let r, r.ok else {
            let error = r?.error ?? NetError(code: "timeout")
            net.mediaProblems[fileId] = error
            emit(.changed(chat: row.chat))
            return error
        }
        net.mediaProblems[fileId] = nil
        await files.startDownload(fileId)
        await refreshWanted()
        emit(.changed(chat: row.chat))
        return nil
    }

    /// Nach diesen gewünschten Dateien wurde gerade gefragt (FileTransfers). Kommt für ein Medium aus einem Netz-Chat danach
    /// nichts – kein Block, kein Hinweis des Gateways –, kennt das Gateway das Angebot nicht mehr: Früher vergaß es Angebote,
    /// die 30 Tage niemand abgerufen hatte, und alte Bilder blieben für immer bei 0 %. Dann stellt es das Angebot wieder her
    /// (restoreNetMedia). Je Datei höchstens alle netMediaRestoreEvery geprüft (Networks.mediaQueried der App).
    func netMediaQueried(_ ids: [String]) {
        let now = Date()
        let due = ids.filter { id in
            now.timeIntervalSince(net.restoreChecked[id] ?? .distantPast) >= Messenger.netMediaRestoreEvery
                && store.file(id)?.chat.isNetChat == true
        }
        guard !due.isEmpty else { return }
        if net.restoreChecked.count > Messenger.netMaxRestoreChecked { net.restoreChecked.removeAll() }
        for id in due { net.restoreChecked[id] = now }
        Task { [weak self] in
            // So lange hat das Gateway Zeit zu antworten (erster Block bzw. „abgelaufen“).
            try? await Task.sleep(nanoseconds: UInt64(Messenger.netMediaRestoreWait * 1_000_000_000))
            for id in due { await self?.restoreNetMedia(id) }
        }
    }

    /// Angebot für das Medium [fileId] beim Gateway wiederherstellen (NetCommand „media_restore“, Bridge-Link 1.31): Datei-ID,
    /// Schlüssel und Größe aus dem eigenen Angebot, dazu Chat und Nachricht – die Bridge nennt die Adresse des Mediums neu,
    /// danach lädt es wie gewohnt. Nur, wenn noch nichts angekommen ist und das Gateway kein Problem gemeldet hat.
    func restoreNetMedia(_ fileId: String) async {
        guard net.mediaProblems[fileId] == nil, let row = store.file(fileId), row.wanted, !row.complete, !row.own,
              let c = store.netChat(row.chat), store.netBridge(c.bridge)?.has(Messenger.netMediaLocate) == true else { return }
        if ((await files.progress(fileId))?.have ?? row.haveCount) > 0 { return }
        let args: [String: Any] = [
            "fileId": fileId, "chatId": c.remoteId, "eventId": row.messageId, "key": row.key.hex,
            "size": row.size, "chunkSize": row.chunkSize, "name": row.name, "mime": row.mime,
        ]
        guard let r = await netCommand(c.bridge, "media_restore", args, timeout: Messenger.netMediaRestoreTimeout) else { return }
        if r.ok {
            guard Messenger.netData(r)?["state"] as? String == "restored" else { return }
            log.info("Medium \(String(fileId.prefix(8)), privacy: .public) beim Gateway wiederhergestellt")
            await files.startDownload(fileId)
        } else if r.error?.code == "no_such_event" {
            // Die Nachricht bzw. ihr Medium gibt es bei der Bridge nicht mehr: sagen statt für immer 0 %.
            net.mediaProblems[fileId] = r.error
            emit(.changed(chat: row.chat))
        }
    }

    // ---------------------------------------------------------------- Gruppen: blau erst, wenn alle gelesen haben

    /// Man selbst bei einer Bridge: das eigene Konto und eigene weitere Nummern (andere Logins) als x:-IDs.
    func netOwnKeys(_ b: NetBridge) -> Set<String> {
        if let cached = net.ownKeys[b.key], Date().timeIntervalSince(cached.at) < Messenger.netOwnKeysFresh { return cached.keys }
        let logins = store.netLogins(b.key)
        var keys: Set<String> = [myKey]
        for (network, ghost) in NetReceiptRules.ownLoginGhosts(logins) { keys.insert(NetIds.ghost(b.key, network, ghost)) }
        let phones = Set(NetReceiptRules.ownPhoneIdentifiers(logins))
        if !phones.isEmpty {
            for g in store.netGhosts(bridge: b.key) where g.identifiers.contains(where: phones.contains) { keys.insert(g.id) }
        }
        net.ownKeys[b.key] = (Date(), keys)
        return keys
    }

    /// Mitglieder einer Netz-Gruppe nach einem NetChat: seit wann sie beim „gelesen von allen“ zählen (NetReceipts.joinedAt).
    func updateNetMemberJoins(_ c: NetChatInfo) {
        let members = c.members.map(\.key)
        guard !members.isEmpty else { return }
        let previous = store.netMemberJoins(chat: c.id)
        let joins = NetReceiptRules.joinedAt(previous: previous, members: members, mark: store.newestMessageTime(chat: c.id))
        if joins != previous { store.setNetMemberJoins(chat: c.id, joins) }
    }

    /// Lesebestätigung eines Mitglieds einer Netz-Gruppe bis zur Nachricht [m]: Lesestand vorrücken, eigene Nachrichten blau,
    /// soweit alle gelesen haben, die beim Senden schon dabei waren – ohne einen selbst und eigene weitere Nummern. Kennt die
    /// App keine Mitglieder: gelesen, sobald einer gelesen hat.
    func onNetGroupRead(_ b: NetBridge, _ c: NetChatInfo, reader: String, message m: ChatMessage, at: Int64) {
        guard NetIds.isGhostId(reader) || reader.hasPrefix("@") else { return }
        let readerKey = NetIds.ghost(b.key, c.network, reader)
        let own = netOwnKeys(b)
        guard !own.contains(readerKey) else { return }
        store.advanceNetReadMark(chat: c.id, NetReadMark(member: readerKey, upTo: m.receivedAt, messageId: m.id,
                                                          readAt: NetReceiptRules.timeOf(at, now: Store.now())))
        let pending = store.netUnreadOwn(chat: c.id, upTo: m.receivedAt, limit: NetReceiptRules.maxMessages)
        guard !pending.isEmpty else { return }
        let joins = store.netMemberJoins(chat: c.id).filter { !own.contains($0.key) }
        if joins.isEmpty {
            store.markNetOwnRead(chat: c.id, upTo: m.receivedAt)
            return
        }
        var marks = [String: Int64]()
        for mark in store.netReadMarks(chat: c.id) { marks[mark.member] = mark.upTo }
        if let newest = NetReceiptRules.newestReadByAll(pending, readByAll: { NetReceiptRules.readByAll($0, joins: joins, marks: marks) }) {
            store.markNetOwnRead(chat: c.id, upTo: newest)
        }
    }

    /// Wer in einer Netz-Gruppe bis wohin gelesen hat (für „Gelesen von“).
    public func netReadMarks(chat: String) -> [NetReadMark] { store.netReadMarks(chat: chat) }

    // ---------------------------------------------------------------- Status aus dem Netz

    /// Ereignis im Status-Chat: Status eines Kontakts → bei den Status ablegen; eigener ohne txn (im Netz gepostet) → als eigener
    /// Status; gelöscht → weg. Anderes zeigt der Status-Chat nicht – er steht nicht in der Chatliste.
    func onNetStatusEvent(_ b: NetBridge, _ chat: NetChatInfo, _ e: NetEvent, _ inner: Payload?, sender: String) async {
        let network = e.network.isEmpty ? chat.network : e.network
        switch inner {
        case .status(.story(let p))?:
            // Echo eines eigenen, über MeshUp gesendeten Status (txn = Status-ID): mit der Ereignis-ID verknüpfen.
            if sender == myKey, let txn = e.txn {
                linkNetStorySend(chat: chat.id, txn: txn, eventId: e.eventId)
                return
            }
            receiveNetStory(b, author: sender, network: network, chat: chat.id, eventId: e.eventId, at: e.at, p)
        case .delete(let ids)?:
            let gone = ids.prefix(StoryRules.maxDeleteIds).map { NetStoryRules.storyId(bridge: b.key, eventId: $0) }.filter { store.story($0) != nil }
            guard !gone.isEmpty else { return }
            store.deleteStories(gone)
            store.purgeNetStories()
            emit(.changed(chat: nil))
        default:
            break
        }
    }

    /// Status eines Kontakts im Netz (StoryRepository.receiveNet): 24 Stunden ab der Zeit des Netzes, ohne Benachrichtigung.
    /// Fotos über 600 KiB und Videos kommen als Datei-Angebot: Bis die Datei da ist, steht hier ihr Vorschaubild (Fotos lädt sonst der
    /// Betrachter beim Ansehen).
    func receiveNetStory(_ b: NetBridge, author: String, network: String, chat: String, eventId: String, at: Int64, _ p: StoryPayload) {
        let now = Store.now()
        let expiresAt = NetStoryRules.expiresAt(at, now: now)
        guard expiresAt > now, !eventId.isEmpty, eventId.count <= 255 else { return }
        let id = NetStoryRules.storyId(bridge: b.key, eventId: eventId)
        guard store.story(id) == nil else { return }
        let text = p.text.map { ProfileRules.prefixUTF16($0, StoryRules.maxText) }
        var image: Data?
        var file: StoryFile?
        switch p.kind {
        case StoryKind.image:
            if let bytes = p.image, bytes.count <= StoryRules.maxReceivedImage {
                image = bytes
            } else if let offer = p.file, offer.mime.hasPrefix("image/") {
                file = offer
                image = offer.thumbnail.flatMap { $0.count <= StoryRules.maxThumbnail ? $0 : nil }
            } else {
                return
            }
        case StoryKind.video:
            guard let offer = p.file, offer.mime.hasPrefix("video/") else { return }
            file = offer
            image = offer.thumbnail.flatMap { $0.count <= StoryRules.maxThumbnail ? $0 : nil }
        case StoryKind.text:
            guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        default:
            return
        }
        let sentAt = (1...now).contains(at) ? at : now
        var s = Story(id: id, author: author, kind: p.kind, createdAt: sentAt, sentAt: sentAt, expiresAt: expiresAt)
        s.text = text
        s.background = NetStoryRules.background(p.background)
        s.font = NetStoryRules.font(p.font)
        s.textScale = StoryRules.textScale(p.textScale)
        s.width = min(max(p.width, 0), 10_000)
        s.height = min(max(p.height, 0), 10_000)
        s.durationMs = max(p.durationMs, 0)
        s.file = file
        s.link = StoryRules.link(p.link, text: text)
        // Eigene gelten als gesehen (kein Ring „neu“).
        s.viewed = author == myKey
        store.purgeExpiredStories(now: now)
        guard store.insertStory(s, image: image) else { return }
        store.setNetStory(NetStoryLink(storyId: id, bridge: b.key, chat: chat, eventId: eventId, network: network))
        if let file { registerStoryVideo(file, author: author, id: id, netChat: chat) }
        emit(.changed(chat: nil))
        // Profilbild des Verfassers für die Statusliste holen, falls es fehlt.
        if author != myKey, let uri = store.netGhost(author)?.avatar, store.avatar(of: author) == nil {
            fetchNetAvatar(b.key, uri: uri, owners: [author])
        }
    }

    /// Bestätigung im Status-Chat: eigener Status auf einem anderen Gerät angesehen bzw. jemand hat einen eigenen angesehen.
    func onNetStatusReceipt(_ b: NetBridge, _ chat: String, _ r: NetReceipt) {
        let id = store.netStorySend(chat: chat, eventId: r.upTo)?.storyId ?? NetStoryRules.storyId(bridge: b.key, eventId: r.upTo)
        guard let s = store.story(id) else { return }
        if NetIds.isOwner(r.reader, owner: b.owner) || r.reader == "self" {
            if s.author != myKey, store.markStoryViewed(id) { emit(.changed(chat: nil)) }
        } else if !r.delivered, NetIds.isGhostId(r.reader), s.author == myKey {
            let network = store.netChat(chat)?.network ?? "net"
            let viewer = NetIds.ghost(b.key, network, r.reader)
            guard !netOwnKeys(b).contains(viewer) else { return }
            let now = Store.now()
            let merged = StoryRules.mergeView(store.storyView(id, viewer: viewer), viewer: viewer, at: NetReceiptRules.timeOf(r.at, now: now), liked: nil, now: now)
            store.upsertStoryView(id, merged)
            emit(.changed(chat: nil))
        }
    }

    /// Status aus dem Netz angesehen: genau diesen als „gesehen“ melden (NetRead im Status-Chat) – nur mit eigenen
    /// Lesebestätigungen, wie bei WhatsApp. false = kein Status aus dem Netz.
    func markNetStoryViewed(_ s: Story) async -> Bool {
        guard let link = store.netStory(s.id) else { return s.author.isNetChat }
        guard acceptsReceipts, let c = store.netChat(link.chat), let b = store.netBridge(c.bridge), b.paired else { return true }
        await sendToBridge(b.key, .read(NetRead(chatId: c.remoteId, eventId: link.eventId, at: Store.now())))
        return true
    }

    /// Antwort auf einen Status aus dem Netz: als Nachricht mit Status-Zitat in den Einzelchat mit dem Verfasser – gibt es ihn
    /// noch nicht, legt die Bridge ihn an (create_dm mit der Ghost-ID).
    func replyToNetStory(_ s: Story, text: String) async throws -> String {
        guard store.netStory(s.id) != nil, let chat = await netDirectChat(with: s.author) else {
            throw ProtocolError("Kein Chat mit dem Verfasser im Netz")
        }
        var draft = OutgoingMessage(text: text)
        draft.storyId = s.id
        return try await send(draft, to: chat)
    }

    /// Eigenen, im Netz geposteten Status löschen – auch im Netz (NetSend mit Delete im Status-Chat). false = keiner aus dem
    /// Netz; ging ein eigener MeshUp-Status auch ins Netz, verschwindet er dort ebenfalls (MeshUp löscht ihn danach selbst).
    func deleteNetStory(_ id: String) async -> Bool {
        guard let link = store.netStory(id) else {
            await deleteNetStorySends(id)
            return false
        }
        store.deleteStories([id])
        store.purgeNetStories()
        emit(.changed(chat: nil))
        if let c = store.netChat(link.chat) { await sendNetStatusDelete(c, eventId: link.eventId) }
        return true
    }

    /// Eigener MeshUp-Status, der auch ins Netz ging: dort über jede Nummer löschen, über die er ankam.
    private func deleteNetStorySends(_ id: String) async {
        let sends = store.netStorySends(story: id)
        guard !sends.isEmpty else { return }
        store.deleteNetStorySends(story: id)
        for s in sends {
            guard let ev = s.eventId, let c = store.netChat(s.chat) else { continue }
            await sendNetStatusDelete(c, eventId: ev)
        }
    }

    /// Löschung eines eigenen Status im Status-Chat [c]; lehnt die Bridge ab, sagt es ein Hinweis ([onNetStatusAck]).
    private func sendNetStatusDelete(_ c: NetChatInfo, eventId: String) async {
        guard let b = store.netBridge(c.bridge), b.paired else { return }
        let txn = UUID().uuidString.lowercased()
        net.statusDeletes[txn] = c.network
        do {
            try await sendNetPayload(b, c, txn: txn, .delete(ids: [eventId]), messageId: nil)
        } catch {
            net.statusDeletes[txn] = nil
        }
    }

    /// Bridge entkoppelt: ihre Status verschwinden.
    func forgetNetStories(bridge: String) {
        let ids = store.forgetNetStories(bridge: bridge)
        if !ids.isEmpty { store.deleteStories(ids) }
    }

    /// Status aus einem Netz: Netz und Bridge (für die Plakette „über WhatsApp“); nil = MeshUp-Status.
    public func netStory(_ id: String) -> NetStoryLink? { store.netStory(id) }

    /// Alle laufenden Status aus Netzen (Status-ID → Verknüpfung).
    public func netStoryLinks() -> [String: NetStoryLink] {
        Dictionary(store.netStories().map { ($0.storyId, $0) }, uniquingKeysWith: { a, _ in a })
    }

    /// Namen von Kontakten im Netz (x:-IDs → Name) – etwa für die Verfasser von Status.
    public func netGhostNames(_ ids: Set<String>) -> [String: String] {
        var out = [String: String]()
        for id in ids where id.isNetChat {
            if let name = store.netGhost(id)?.name, !name.isEmpty { out[id] = name }
        }
        return out
    }

    // ---------------------------------------------------------------- Eigene Status auch ins Netz

    /// Ziele für eigene Status (Networks.statusTargets): je Bridge und Netz, das Status senden darf, mit den Logins, die
    /// senden können – meist keins oder eins (WhatsApp über die eigene Bridge).
    public func netStatusTargets() -> [NetStatusTarget] {
        let logins = store.netLogins()
        return store.netBridges().flatMap { b -> [NetStatusTarget] in
            b.networks.compactMap { n -> NetStatusTarget? in
                let own = logins.filter { $0.bridge == b.key && $0.network == n.id }
                guard NetStoryRules.canSend(paired: b.paired, features: b.features, networkCaps: n.caps, loginStates: own.map(\.state)) else {
                    return nil
                }
                var seen = Set<String>()
                let ids = own.filter { NetStoryRules.loginCanSend($0.state) }.map(\.login).filter { seen.insert($0).inserted }
                return NetStatusTarget(bridge: b.key, network: n.id, name: n.displayName.nilIfEmpty ?? n.id.capitalized, logins: ids)
            }
        }
    }

    /// Eigenen Status auch als Status im Netz (Schalter „Auch als WhatsApp-Status“, Networks.postStatus): über jede eigene
    /// Nummer in deren Status-Chat, die erste Sendung mit der Status-ID als Kennung, jede weitere mit Zusatz. Bestätigung
    /// und Echo verknüpfen die Ereignis-ID (Löschen, Aufrufe). Wer ihn dort sieht, bestimmt die Status-Privatsphäre des
    /// Netzes. Die Linkvorschau geht nur mit Text-Status und nur an Bridges mit statuspreview.v1 mit. false = nirgends hin.
    @discardableResult
    public func postNetStory(_ id: String) async -> Bool {
        guard let s = store.story(id), s.author == myKey, store.netStory(id) == nil else { return false }
        let remaining = s.expiresAt - Store.now()
        guard remaining > 0, let payload = storyPayload(s, remaining: remaining) else { return false }
        var chats = Set<String>()
        var sent = false
        for target in netStatusTargets() {
            guard let b = store.netBridge(target.bridge) else { continue }
            for login in target.logins {
                guard let chat = await netStatusChat(target, login: login) else {
                    addNetStatusProblem(b, network: target.network, login: login, delete: false, error: NetError(code: "timeout"))
                    continue
                }
                guard chats.insert(chat.id).inserted else { continue }
                let txn = NetStoryRules.statusTxn(id, suffix: chats.count == 1 ? nil : login)
                store.addNetStorySend(NetStorySend(storyId: id, chat: chat.id, txn: txn, eventId: nil))
                var p = payload
                if p.kind != StoryKind.text || !b.has(NetStoryRules.previewFeature) { p.link = nil }
                do {
                    try await sendNetPayload(b, chat, txn: txn, .status(.story(p)), messageId: nil)
                    sent = true
                } catch {
                    store.deleteNetStorySends(story: id, chat: chat.id)
                    log.warning("Status nicht an die Bridge versiegelt: \(error.localizedDescription, privacy: .public)")
                }
            }
        }
        if sent { emit(.changed(chat: nil)) }
        return sent
    }

    /// Status-Chat einer eigenen Nummer im Netz – schon gemeldet oder auf Anfrage angelegt (NetCommand „status_chat“ mit
    /// login). Ältere Bridges überlesen login: dann der ihres Standard-Logins ([postNetStory] schickt in jeden Chat nur einmal).
    private func netStatusChat(_ t: NetStatusTarget, login: String) async -> NetChatInfo? {
        let known = store.netChats(bridge: t.bridge).filter { $0.kind == NetStoryRules.kindStatus && $0.network == t.network }
        if let c = NetStoryRules.statusChatFor(known, login: login, loginCount: t.logins.count) { return c }
        guard let r = await netCommand(t.bridge, "status_chat", ["network": t.network, "login": login]), r.ok,
              let data = Messenger.netData(r), let chatId = (data["chatId"] as? String)?.nilIfEmpty else {
            log.warning("Status-Chat bei der Bridge nicht angelegt")
            return nil
        }
        let id = NetIds.chat(t.bridge, chatId)
        let named = (data["login"] as? String)?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        var c = store.netChat(id) ?? NetChatInfo(id: id, bridge: t.bridge, remoteId: chatId, network: t.network, kind: NetStoryRules.kindStatus,
                                                  title: t.name, createdAt: Store.now())
        if c.login == nil { c.login = named }
        if c != store.netChat(id) { store.upsertNetChat(c) }
        return c
    }

    /// Bestätigung im Status-Chat: eigener Status angekommen (Ereignis-ID verknüpfen) bzw. abgelehnt (bleibt nur in MeshUp)
    /// oder Löschung abgelehnt (bleibt im Netz) – beides mit Hinweis. false = kein Status-Chat.
    func onNetStatusAck(_ b: NetBridge, _ a: NetAck, txn: String) -> Bool {
        let chat = NetIds.chat(b.key, a.chatId)
        guard let c = store.netChat(chat), c.kind == NetStoryRules.kindStatus else { return false }
        let deleting = net.statusDeletes.removeValue(forKey: txn)
        if a.ok {
            if deleting == nil, let ev = a.eventId?.nilIfEmpty { linkNetStorySend(chat: chat, txn: txn, eventId: ev) }
        } else if deleting != nil {
            log.warning("Status im Netz nicht gelöscht: \(a.error?.code ?? "?", privacy: .public)")
            addNetStatusProblem(b, network: c.network, login: c.login, delete: true, error: a.error)
        } else if store.netStorySend(txn: txn, chat: chat) != nil {
            log.warning("Status von der Bridge abgelehnt: \(a.error?.code ?? "?", privacy: .public)")
            store.deleteNetStorySends(story: NetStoryRules.storyOfTxn(txn), chat: chat)
            addNetStatusProblem(b, network: c.network, login: c.login, delete: false, error: a.error)
            emit(.changed(chat: nil))
        }
        return true
    }

    /// Eigener Status ist im Status-Chat [chat] angekommen (Bestätigung bzw. Echo): Ereignis-ID merken.
    private func linkNetStorySend(chat: String, txn: String, eventId: String) {
        let story = NetStoryRules.storyOfTxn(txn)
        guard !eventId.isEmpty, eventId.count <= 255, let s = store.story(story), s.author == myKey, store.netStory(story) == nil else { return }
        let changed = store.netStorySends(story: story).contains { $0.chat == chat }
            ? store.linkNetStorySend(story: story, chat: chat, eventId: eventId)
            : store.addNetStorySend(NetStorySend(storyId: story, chat: chat, txn: txn, eventId: eventId))
        if changed { emit(.changed(chat: nil)) }
    }

    private func addNetStatusProblem(_ b: NetBridge, network: String, login: String?, delete: Bool, error: NetError?) {
        let name = b.network(network)?.displayName.nilIfEmpty ?? network.capitalized
        let own = store.netLogins(b.key).filter { $0.network == network }
        var target = name
        if let label = NetLoginLabel.label(login, network: network, logins: own) { target += " (\(label))" }
        net.statusProblems.append(NetStatusProblem(id: UUID().uuidString, target: target, delete: delete, error: error))
        if net.statusProblems.count > 8 { net.statusProblems.removeFirst(net.statusProblems.count - 8) }
        emit(.changed(chat: nil))
    }

    /// Hinweise zu eigenen Status im Netz abholen (danach vergessen).
    public func takeNetStatusProblems() -> [NetStatusProblem] {
        defer { net.statusProblems.removeAll() }
        return net.statusProblems
    }

    /// Eigene Status, die auch ins Netz gingen (Status-ID → Netze, für „Auch auf WhatsApp“).
    public func netStorySendNetworks() -> [String: [String]] {
        var out = [String: [String]]()
        for s in store.netStorySends() {
            guard let c = store.netChat(s.chat) else { continue }
            let name = store.netBridge(c.bridge)?.network(c.network)?.displayName.nilIfEmpty ?? c.network.capitalized
            if !(out[s.storyId]?.contains(name) ?? false) { out[s.storyId, default: []].append(name) }
        }
        return out
    }

    // ---------------------------------------------------------------- Einzelchats, Kontaktliste, Suche

    /// Einzelchat im Netz mit dem Kontakt [ghost] (x:-ID) – vorhanden oder neu über die Bridge (create_dm); nil = keiner möglich.
    public func netDirectChat(with ghost: String) async -> String? {
        guard let tag = NetIds.tagOf(ghost), let b = store.netBridge(tag: tag) else { return nil }
        if let c = store.netChats(bridge: b.key).first(where: { $0.isDirect && $0.peer == ghost }) { return c.id }
        let g = store.netGhost(ghost)
        guard let remote = g?.remoteId ?? NetIds.ghostIdOf(ghost) else { return nil }
        let network = g?.network ?? NetIds.networkOf(remote) ?? "net"
        if case .chat(let id) = await startNetChat(bridge: b.key, network: network, identifier: remote, name: g?.name) { return id }
        return nil
    }

    /// Neuer Chat mit einer Telefonnummer bzw. Kennung bzw. einem Kontakt der Liste: Die Bridge legt ihn an (create_dm); der Chat
    /// steht gleich da, NetChat ergänzt ihn.
    public func startNetChat(bridge: String, network: String, identifier: String, name: String? = nil,
                             timeout: TimeInterval = Messenger.netContactsTimeout) async -> NetChatStart {
        let ident = identifier.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !ident.isEmpty else { return .failed(NetError(code: "bad_request")) }
        guard let r = await netCommand(bridge, "create_dm", ["identifier": ident], timeout: timeout) else { return .failed(NetError(code: "timeout")) }
        guard r.ok else { return .failed(r.error ?? NetError(code: "unknown")) }
        let data = Messenger.netData(r)
        guard let chatId = (data?["chatId"] as? String), !chatId.isEmpty else { return .failed(NetError(code: "not_found")) }
        let id = NetIds.chat(bridge, chatId)
        if store.netChat(id) == nil {
            let peer = (data?["ghostId"] as? String).map { NetIds.ghost(bridge, network, $0) }
            var c = NetChatInfo(id: id, bridge: bridge, remoteId: chatId, network: network, kind: "dm",
                                title: name.map { String($0.prefix(Messenger.maxName)) } ?? peer.flatMap { store.netGhost($0)?.name } ?? network,
                                createdAt: Store.now())
            c.peer = peer
            store.upsertNetChat(c)
            emit(.changed(chat: id))
        }
        return .chat(id)
    }

    /// Kontaktliste des Netzes laut Bridge (NetCommand „contacts“), zehn Minuten im Speicher; Namen und Kennungen landen bei
    /// den Kontakten im Netz. Netze ohne Kontaktliste (caps.contacts: false) fragt die App gar nicht erst.
    public func netContacts(bridge: String, network: String, refresh: Bool = false) async -> NetListResult<NetPerson> {
        let key = "\(bridge)|\(network)"
        if !refresh, let book = net.contactBooks[key], Date().timeIntervalSince(book.at) < Messenger.netContactsFresh {
            return NetListResult(items: book.people, error: nil)
        }
        if let b = store.netBridge(bridge), (NetCommunityRules.json(b.network(network)?.caps)?["contacts"] as? Bool) == false {
            return NetListResult(items: [], error: NetError(code: "unsupported"))
        }
        let r = await netCommand(bridge, "contacts", network.isEmpty ? nil : ["network": network], timeout: Messenger.netContactsTimeout)
        guard let r else { return NetListResult(items: net.contactBooks[key]?.people ?? [], error: NetError(code: "timeout")) }
        guard r.ok else {
            if r.error?.code == "unsupported" { net.contactBooks[key] = (Date(), []) }
            return NetListResult(items: [], error: r.error ?? NetError(code: "unknown"))
        }
        let people = NetSearchRules.parse(Messenger.netData(r)?["contacts"] as? [Any], bridge: bridge, network: network)
            .sorted { $0.name.lowercased() < $1.name.lowercased() }
        rememberNetPeople(people)
        net.contactBooks[key] = (Date(), people)
        saveNetContacts(people, bridge: bridge, network: network)
        return NetListResult(items: people, error: nil)
    }

    /// Zustände eines Kontos, das neu verbunden werden muss.
    static let netLoggedOut: Set<String> = ["BAD_CREDENTIALS", "LOGGED_OUT", "DELETED"]

    /// Die Kontaktliste bleibt gespeichert: für die Auswahl beim Teilen und Weiterleiten, auch in der Teilen-Erweiterung und ohne Bridge.
    private func saveNetContacts(_ people: [NetPerson], bridge: String, network: String) {
        let json = (try? JSONEncoder().encode(people)).flatMap { String(data: $0, encoding: .utf8) }
        let key = Messenger.netBookKey(bridge, network)
        if store.setting(key) != json { store.setSetting(key, json) }
    }

    func savedNetContacts(bridge: String, network: String) -> [NetPerson] {
        if let book = net.contactBooks["\(bridge)|\(network)"] { return book.people }
        return store.setting(Messenger.netBookKey(bridge, network)).flatMap { try? JSONDecoder().decode([NetPerson].self, from: Data($0.utf8)) } ?? []
    }

    static func netBookKey(_ bridge: String, _ network: String) -> String { "net.book.\(bridge)|\(network)" }

    /// Was „Neuer Chat“ im Netz anbietet (Networks.newChatPossible): Kontaktliste, Telefonnummer, Kennung, Suche.
    public func netNewChatOptions(bridge: String, network: String) -> NetNewChatOptions {
        guard let b = store.netBridge(bridge) else { return NetNewChatOptions() }
        let caps = NetCommunityRules.json(b.network(network)?.caps)
        var o = NetNewChatOptions()
        o.contacts = caps?["contacts"] as? Bool ?? true
        o.phone = caps?["lookupPhone"] as? Bool ?? ((b.network(network)?.loginFlows ?? []).contains { $0.id.lowercased().contains("phone") }
            || store.netGhosts(bridge: bridge).contains { $0.network == network && $0.identifiers.contains { $0.hasPrefix("tel:") } })
        o.id = caps?["lookupId"] as? Bool ?? false
        o.idHint = (caps?["idHint"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        o.search = netSearchable(bridge: bridge, network: network)
        return o
    }

    /// Kann die Bridge im Netz mehr finden als die Kontaktliste (search.v1 und caps.search)?
    public func netSearchable(bridge: String, network: String) -> Bool {
        guard let b = store.netBridge(bridge), b.has(NetSearchRules.feature) else { return false }
        return (NetCommunityRules.json(b.network(network)?.caps)?["search"] as? Bool) == true
    }

    /// Nutzer im Netz suchen (NetCommand „search_users“); zu kurze Suche: leer, ohne zu fragen.
    public func searchNet(bridge: String, network: String, query: String) async -> NetListResult<NetPerson> {
        guard let q = NetSearchRules.clean(query) else { return NetListResult(items: [], error: nil) }
        guard let r = await netCommand(bridge, NetSearchRules.command, ["network": network, "query": q], timeout: Messenger.netSearchTimeout) else {
            return NetListResult(items: [], error: NetError(code: "timeout"))
        }
        guard r.ok else { return NetListResult(items: [], error: r.error ?? NetError(code: "unknown")) }
        let hits = NetSearchRules.parse(Messenger.netData(r)?["results"] as? [Any], bridge: bridge, network: network, limit: NetSearchRules.maxResults)
        rememberNetPeople(hits)
        return NetListResult(items: hits, error: nil)
    }

    /// Chat mit einem Kontakt der Liste ([searchHit] false: Nummer bzw. ID im Netz) bzw. einem Treffer der Suche (Ghost-ID): der
    /// schon bestehende Einzelchat, sonst über create_dm.
    public func startNetChat(with p: NetPerson, searchHit: Bool = false, timeout: TimeInterval = Messenger.netContactsTimeout) async -> NetChatStart {
        if let chat = p.chatId, store.netChat(chat) != nil { return .chat(chat) }
        if let c = store.netChats(bridge: p.bridge).first(where: { $0.isDirect && $0.peer == p.id }) { return .chat(c.id) }
        return await startNetChat(bridge: p.bridge, network: p.network, identifier: searchHit ? p.ghostId : NetSearchRules.identifier(p), name: p.name,
                                  timeout: timeout)
    }

    /// Namen, Kennungen und Bilder neuer Kontakte merken (vorhandene behalten ihren Stand).
    private func rememberNetPeople(_ people: [NetPerson]) {
        for p in people {
            var g = NetGhostInfo(id: p.id, bridge: p.bridge, network: p.network, remoteId: p.ghostId)
            g.name = p.name
            g.avatar = p.avatar
            g.identifiers = p.identifiers
            g.isBot = p.isBot
            store.insertNetGhostIfMissing(g)
        }
    }

    /// Profilbild eines Kontakts im Netz holen, wenn es fehlt (sobald seine Zeile zu sehen ist).
    public func ensureNetAvatar(_ id: String) {
        guard store.avatar(of: id) == nil, let g = store.netGhost(id), let uri = g.avatar else { return }
        fetchNetAvatar(g.bridge, uri: uri, owners: [id])
    }

    // ---------------------------------------------------------------- Communitys

    /// Gruppen einer Community laut Bridge (community_groups) – beigetretene und die übrigen; nur mit community.v1.
    public func netCommunityGroups(space: String) async -> NetListResult<NetCommunityGroup> {
        guard let c = store.netChat(space), let b = store.netBridge(c.bridge), b.has(NetCommunityRules.feature) else {
            return NetListResult(items: [], error: NetError(code: "unsupported"))
        }
        guard let r = await netCommand(b.key, NetCommunityRules.groupsCommand, ["chatId": c.remoteId], timeout: Messenger.netCommunityTimeout) else {
            return NetListResult(items: [], error: NetError(code: "timeout"))
        }
        guard r.ok else { return NetListResult(items: [], error: r.error ?? NetError(code: "unknown")) }
        return NetListResult(items: NetCommunityRules.parseGroups(Messenger.netData(r), bridge: b.key), error: nil)
    }

    /// Kann ich nicht beigetretenen Gruppen der Community beitreten (community_join laut caps.communityCmds)?
    public func netCanJoinCommunityGroups(space: String) -> Bool {
        guard let c = store.netChat(space), let b = store.netBridge(c.bridge) else { return false }
        return NetCommunityRules.canJoin(features: b.features, networkCaps: b.network(c.network)?.caps)
    }

    /// Einer Gruppe der Community beitreten (community_join); liefert den Chat bzw. den Fehler.
    public func joinNetCommunityGroup(space: String, group: String) async -> NetChatStart {
        guard let c = store.netChat(space) else { return .failed(NetError(code: "not_found")) }
        guard let r = await netCommand(c.bridge, NetCommunityRules.joinCommand, ["parent": c.remoteId, "id": group], timeout: Messenger.netCommunityTimeout) else {
            return .failed(NetError(code: "timeout"))
        }
        guard r.ok else { return .failed(r.error ?? NetError(code: "unknown")) }
        guard let chatId = Messenger.netData(r)?["chatId"] as? String, !chatId.isEmpty else { return .failed(NetError(code: "not_found")) }
        return .chat(NetIds.chat(c.bridge, chatId))
    }
}
