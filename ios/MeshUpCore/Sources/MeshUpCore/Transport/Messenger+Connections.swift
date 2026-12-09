import Foundation

/// Schalter unter Einstellungen → Verbindungen (SettingsScreen der App): „Nodes von Kontakten nutzen“ (Gast-Nodes,
/// Transport/GuestNodes.swift), „Postfach auf dem Mesh-Node“ (Engine/Mailbox.swift) und der Proxy (Transport/Proxy.swift).
extension Messenger {
    static let contactNodesSetting = "relay.contactNodes"

    /// „Nodes von Kontakten nutzen“ (contactNodes in der App), Standard an.
    public var contactNodesEnabled: Bool { store.setting(Messenger.contactNodesSetting) != "0" }

    public func setContactNodesEnabled(_ on: Bool) async {
        store.setSetting(Messenger.contactNodesSetting, on ? "1" : "0")
        await relay.replanGuests()
    }

    /// „Postfach auf dem Mesh-Node“ (mailboxEnabled in der App), Standard an.
    public func mailboxEnabled() async -> Bool { await mailbox.isEnabled }

    public func setMailboxEnabled(_ on: Bool) async {
        await mailbox.setEnabled(on)
        emit(.connectivity(await connectionStatus()))
    }

    /// Gerade als Gast verbundene Nodes von Kontakten (Anzeige „als Gast bei …“).
    public func guestNodes() async -> [String] { await relay.guestNodes }

    /// Der Proxy wurde geändert ([ProxyPrefs.save] hat ihn schon wirksam gemacht): alle Verbindungen zu den Nodes trennen – sie
    /// bauen sich gleich über den neuen Weg wieder auf (AppContainer der App).
    public func proxyChanged() async {
        await relay.reconnectAll()
    }

    /// Gast-Nodes planen (aus [start]): alle 30 s und bei [guestsMayChange].
    func startGuestNodes() async {
        await relay.setGuestPlanner { [weak self] in await self?.guestPlan() ?? [:] }
    }

    /// Etwas Neues wartet, ein Chat ist offen oder ein Anruf beginnt: Plan gleich neu, nicht erst im nächsten Takt.
    func guestsMayChange() async {
        await relay.replanGuests()
    }

    /// Wofür die App gerade als Gast an fremde Nodes geht (AppContainer.guestNodePlan der App): Gegenüber im Anruf, im offenen Chat
    /// und mit wartenden Nachrichten, mit denen sie keinen eigenen Node teilt. Die Nodes eines Kontakts kennt die App aus seinem
    /// Profil, seiner Karte und seinen Hinweisen; Gruppenmitglieder ohne gespeicherten Kontakt bleiben außen vor (ihre Nodes speichert
    /// der iOS-Client nicht). Weckrufe schickt iOS nicht selbst – [GuestNodes.Inputs.woken] bleibt leer.
    func guestPlan() async -> [String: Set<String>] {
        guard contactNodesEnabled else { return [:] }
        let allowLocal = configuration.allowLocalNodes
        let blocked = blockedKeys()
        let focus: Set<String> = openChat.map { $0.isMeshKey ? [$0] : [] } ?? []
        let inputs = GuestNodes.Inputs(
            own: await relay.ownNodeKeys,
            calls: await relay.callPeerKeys,
            focus: focus.subtracting(blocked),
            // Für Blockierte nicht als Gast an ihren Node (Tunnel zu ihnen fragt die App ohnehin nicht an).
            pending: store.pendingContent(now: Store.now()).filter { !blocked.contains($0.key) },
            linked: await engine.linkedKeys,
            down: await relay.unreachableGuests,
            now: Store.now()
        )
        let store = self.store
        return GuestNodes.plan(inputs) { key in NodeAddress.clean(store.contact(key)?.nodes ?? [], allowLocal: allowLocal) }
    }
}

extension Store {
    /// Empfänger eigener wartender Umschläge → wann der neueste Inhalt abgelegt wurde (ms); 0 = nur Kleines (Bestätigungen,
    /// Profil, Hinweise) oder schon im Postfach eines Nodes, der den Empfänger selbst weckt (PENDING_DEVICES der App).
    func pendingContent(now: Int64) -> [String: Int64] {
        let rows = (try? db.query("""
            SELECT recipient, MAX(CASE WHEN message_id IS NULL OR message_id = ? OR mailbox = ? THEN 0 ELSE stored_at END) AS latest
            FROM envelopes WHERE expires_at > ? AND \(Store.notStory) GROUP BY recipient
            """, [.text(receiptTag), .int(Int64(MailboxState.deposited)), .int(now)])) ?? []
        var out = [String: Int64]()
        for r in rows {
            guard let key = r.text("recipient"), key.isMeshKey else { continue }
            out[key] = r.int("latest")
        }
        return out
    }
}
