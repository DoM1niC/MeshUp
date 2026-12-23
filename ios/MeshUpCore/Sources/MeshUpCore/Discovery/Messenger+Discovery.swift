import Foundation

/// Eigene Angaben für „Kontakte finden“ (Einstellungen → Kontakte finden). Gespeichert wird nur die Prüfsumme bzw. die
/// normalisierte Nummer und Adresse auf diesem Gerät; der Node sieht Prüfsummen.
public struct DiscoverySettings: Sendable, Equatable {
    /// E.164 bzw. normalisierte E-Mail; nil = nicht angegeben.
    public var phone: String?
    public var email: String?
    /// Mit Nummer bzw. Adresse auffindbar sein (beim Node eintragen).
    public var discoverable = false
    /// Adressbuch abgleichen (Einwilligung).
    public var contactSync = false
    /// Zuletzt abgeglichen (ms), 0 = nie.
    public var syncedAt: Int64 = 0
}

/// Stand bei einem Node (NodeStatus der App).
public struct DirectoryNodeStatus: Sendable, Equatable, Codable {
    public var registered: [String] = []
    public var taken: [String] = []
    public var expires: Int64 = 0
    public var limited = false
    public var full = false
    public var noAnswer = false
    public var removed = false
}

/// Ergebnis eines Abgleichs.
public struct DirectorySync: Sendable {
    public var matches: [DirectoryMatch]
    public var limited: Bool
    public var answered: Bool
}

/// Kontakte finden (discovery/Discovery.kt): eintragen, erneuern, austragen und nachschlagen bei Mesh-Nodes mit Verzeichnis
/// („dir“ im Handshake) – nur das Hauptgerät trägt ein; das ist auf iOS immer der Fall.
extension Messenger {
    static let directoryTTLSeconds = 30 * 24 * 3600
    static let directoryRenewMs: Int64 = 12 * 3600_000
    static let directoryLookupChunk = 500

    public var discoverySettings: DiscoverySettings {
        var s = DiscoverySettings()
        s.phone = store.setting("discovery.phone")
        s.email = store.setting("discovery.email")
        s.discoverable = store.setting("discovery.discoverable") == "1"
        s.contactSync = store.setting("discovery.contactSync") == "1"
        s.syncedAt = Int64(store.setting("discovery.syncedAt") ?? "") ?? 0
        return s
    }

    /// Letzter Stand je Node (Eintragen, Austragen) – für die Anzeige, auch nach einem Neustart.
    public var directoryStatus: [String: DirectoryNodeStatus] {
        guard let raw = store.setting("discovery.status") else { return [:] }
        return (try? JSONDecoder().decode([String: DirectoryNodeStatus].self, from: Data(raw.utf8))) ?? [:]
    }

    /// Was hinter den Kennungen eines Stands steckt: Prüfsumme → Nummer bzw. Adresse.
    public var directoryLabels: [String: String] {
        let s = discoverySettings
        return Dictionary(zip(discoveryIds, [s.phone, s.email].compactMap { $0 }), uniquingKeysWith: { a, _ in a })
    }

    /// Eigene Kennungen (Prüfsummen), wie sie eingetragen werden.
    var discoveryIds: [String] {
        (store.setting("discovery.ids") ?? "").split(separator: ",").map(String.init)
    }

    /// Nodes, bei denen eingetragen ist – beim Abschalten auszutragen, auch wenn sie gerade fehlen.
    var discoveryNodes: Set<String> {
        Set((store.setting("discovery.nodes") ?? "").split(separator: ",").map(String.init))
    }

    private func setDiscoveryNodes(_ nodes: Set<String>) {
        store.setSetting("discovery.nodes", nodes.isEmpty ? nil : nodes.sorted().joined(separator: ","))
    }

    /// Nummer und Adresse setzen (schon normalisiert oder roh; nil = keine) und auffindbar sein bzw. nicht. Rechnet die
    /// Prüfsummen (Argon2id, langsam) und bringt die Eintragungen bei allen Verzeichnis-Nodes auf den Stand.
    public func setDiscovery(phone: String?, email: String?, discoverable: Bool, countryIso: String?) async -> [String: DirectoryNodeStatus] {
        let e164 = phone.flatMap { DiscoveryIds.normalizePhone($0, countryIso: countryIso) }
        let mail = email.flatMap { DiscoveryIds.normalizeEmail($0) }
        store.setSetting("discovery.phone", e164)
        store.setSetting("discovery.email", mail)
        store.setSetting("discovery.discoverable", discoverable ? "1" : nil)
        let inputs = [e164.map(DiscoveryIds.phoneInput), mail.map(DiscoveryIds.emailInput)].compactMap { $0 }
        let ids = await Task.detached(priority: .userInitiated) { inputs.map(DiscoveryIds.hash) }.value
        store.setSetting("discovery.ids", ids.isEmpty ? nil : ids.joined(separator: ","))
        emit(.changed(chat: nil))
        return await reconcileDirectory(force: true)
    }

    public func setContactSync(_ on: Bool) {
        store.setSetting("discovery.contactSync", on ? "1" : nil)
        if !on {
            store.setSetting("discovery.matches", nil)
            store.setSetting("discovery.syncedAt", nil)
        }
        emit(.changed(chat: nil))
    }

    /// Verbundene Nodes mit Verzeichnis.
    public func directoryNodes() async -> [String] {
        await relay.connectedNodes.filter { $0.value.features.contains("dir") }.keys.sorted()
    }

    /// Eintragen bzw. erneuern (alle 12 Stunden, TTL 30 Tage) oder austragen. [force] = sofort, sonst nur wenn fällig.
    @discardableResult
    public func reconcileDirectory(force: Bool = false) async -> [String: DirectoryNodeStatus] {
        let s = discoverySettings
        let ids = s.discoverable ? discoveryIds : []
        let last = Int64(store.setting("discovery.renewedAt") ?? "") ?? 0
        var registered = discoveryNodes
        let nodes = await directoryNodes()
        // Ohne Verbindung zu einem Verzeichnis-Node später – sonst gälte das als erneuert.
        guard !nodes.isEmpty else { return [:] }
        // Nichts zu tun: alle Nodes auf dem Stand und die letzte Erneuerung jünger als 12 Stunden.
        let settled = ids.isEmpty ? registered.isDisjoint(with: nodes) : Set(nodes).isSubset(of: registered)
        if !force && settled && Store.now() - last < Self.directoryRenewMs { return [:] }
        var out: [String: DirectoryNodeStatus] = [:]
        for node in nodes {
            if !ids.isEmpty {
                let msg = RelayMessage(["t": "dir-register", "ids": ids, "ttl": Self.directoryTTLSeconds])
                guard let reply = await relay.mailboxCall(node, msg, last: "dir-registered")?.last else {
                    out[node] = DirectoryNodeStatus(noAnswer: true)
                    continue
                }
                let status = DirectoryNodeStatus(registered: reply.strings("ids"), taken: reply.strings("taken"), expires: reply.int64("expires") ?? 0,
                                                 limited: reply.bool("limited") ?? false, full: reply.bool("full") ?? false)
                out[node] = status
                if status.limited { continue }
                if status.registered.isEmpty { registered.remove(node) } else { registered.insert(node) }
            } else if registered.contains(node) {
                guard let reply = await relay.mailboxCall(node, RelayMessage(["t": "dir-remove"]), last: "dir-removed")?.last,
                      reply.bool("limited") != true else {
                    out[node] = DirectoryNodeStatus(noAnswer: true)
                    continue
                }
                registered.remove(node)
                out[node] = DirectoryNodeStatus(removed: true)
            }
        }
        setDiscoveryNodes(registered)
        if !out.isEmpty, let data = try? JSONEncoder().encode(directoryStatus.merging(out) { _, new in new }) {
            store.setSetting("discovery.status", String(decoding: data, as: UTF8.self))
        }
        if out.values.contains(where: { !$0.noAnswer && !$0.limited }) { store.setSetting("discovery.renewedAt", String(Store.now())) }
        return out
    }

    /// Adressbuch abgleichen: Prüfsummen rechnen (langsam), bei allen Verzeichnis-Nodes nachschlagen (je 500), Vorschläge
    /// speichern. [progress] bekommt (fertig, gesamt) der Prüfsummen.
    public func syncAddressBook(_ entries: [AddressEntry], countryIso: String?, progress: @escaping @Sendable (Int, Int) -> Void = { _, _ in }) async -> DirectorySync {
        let s = discoverySettings
        let own = Set([s.phone.map(DiscoveryIds.phoneInput), s.email.map(DiscoveryIds.emailInput)].compactMap { $0 })
        let inputs = DirectoryMatching.inputs(entries, countryIso: countryIso, own: own)
        let list = inputs.map(\.input)
        let hashed: [String] = await Task.detached(priority: .userInitiated) {
            var out: [String] = []
            for (i, input) in list.enumerated() {
                out.append(DiscoveryIds.hash(input))
                progress(i + 1, list.count)
            }
            return out
        }.value
        let hashes = Dictionary(zip(list, hashed), uniquingKeysWith: { a, _ in a })
        var found: [String: [(key: String, node: String)]] = [:]
        var answered = hashes.isEmpty
        var limited = false
        let unique = Array(Set(hashed)).sorted()
        for node in await directoryNodes() {
            for start in stride(from: 0, to: unique.count, by: Self.directoryLookupChunk) {
                let chunk = Array(unique[start..<min(unique.count, start + Self.directoryLookupChunk)])
                guard let reply = await relay.mailboxCall(node, RelayMessage(["t": "dir-lookup", "ids": chunk]), last: "dir-result")?.last else { break }
                answered = true
                for m in (reply.fields["matches"] as? [[String: Any]]) ?? [] {
                    if let id = m["id"] as? String, let key = m["key"] as? String { found[id, default: []].append((key, node)) }
                }
                if reply.bool("limited") == true {
                    limited = true
                    if reply.fields["retryAfter"] != nil { break }
                }
            }
        }
        let matches = DirectoryMatching.merge(entries, inputs: inputs, hashes: hashes, found: found, myKey: myKey)
        if answered {
            store.setSetting("discovery.matches", String(decoding: (try? JSONEncoder().encode(matches)) ?? Data(), as: UTF8.self))
            store.setSetting("discovery.syncedAt", String(Store.now()))
            emit(.changed(chat: nil))
        }
        return DirectorySync(matches: matches, limited: limited, answered: answered)
    }

    /// Gespeicherte Vorschläge des letzten Abgleichs (ohne die, die schon Kontakt sind).
    public func directoryMatches() -> [DirectoryMatch] {
        guard let text = store.setting("discovery.matches"), let list = try? JSONDecoder().decode([DirectoryMatch].self, from: Data(text.utf8)) else { return [] }
        return list.filter { store.contact($0.key)?.saved != true }
    }

    /// Kontaktanfrage an einen Vorschlag (unverifiziert, „über das Verzeichnis“): erreichbar über den Node des Treffers.
    public func addDirectoryMatch(_ match: DirectoryMatch) async throws -> String {
        guard match.key.isMeshKey, match.key != myKey else { throw ProtocolError("Ungültiger Schlüssel") }
        var c = store.contact(match.key) ?? Contact(key: match.key, name: String(match.name.prefix(Messenger.maxName)), saved: true, createdAt: Store.now())
        let wasSaved = c.saved && store.contact(match.key) != nil
        c.saved = true
        c.blocked = false
        if c.nodes.isEmpty, let node = match.node { c.nodes = [node] }
        store.upsert(c)
        if !wasSaved {
            var profile = await profilePayload(for: c.key, intro: true)
            profile.viaDirectory = true
            let id = try seal(.profile(profile), to: c.key, messageId: nil)
            if var sent = store.contact(c.key) {
                sent.profileSentVersion = profileVersion
                store.upsert(sent)
            }
            await engine.announce([id])
            await refreshWanted()
        }
        await contactsChanged()
        emit(.changed(chat: c.key))
        return c.key
    }
}
