import Foundation

/// Sammel-Ablage im Postfach (mesh/Mailbox.kt: fanOut, Node-Fähigkeit `fan`, docs/plan-sender-keys.md Etappe 1): Umschläge mit
/// demselben Inhalt an mehrere Empfänger (Gruppe, Stand), deren Postfach-Hinweis es erlaubt ([MailboxHint.shared]), gehen in
/// **einer** Anfrage je Node (mbox-fan): einmal der Blob, je Empfänger ein kleiner Umschlag ([sealShared]) – und das sofort, nicht
/// erst nach einer Minute: Wer am Node ist, hört „neu“ und holt gleich ab, statt dass ein Tunnel je Empfänger den ganzen Inhalt
/// trägt. Alles andere wie bisher einzeln (Mailbox.deposit). Nie von Pseudonymen (deren Umschläge haben keinen Verweis).
extension Mailbox {
    /// Bald ablegen (nach dem Versiegeln einer Sammel-Ablage) – höchstens ein Auftrag zugleich.
    func depositSoon() {
        guard soon == nil else { return }
        soon = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 300_000_000)
            await self?.runSoon()
        }
    }

    private func runSoon() async {
        soon = nil
        await deposit(beforeSleep: false)
    }

    /// Sammel-Ablagen ([FanPlan]): je Inhalt und Node eine Anfrage – der Blob einmal, je Empfänger der kleine Umschlag. Liefert die
    /// Zahl der abgelegten Umschläge (✓ wie bei einzelnen Ablagen); was nicht ging, legt deposit danach einzeln ab bzw. später.
    func fanOut(nodes: [String: NodeInfo], linked: Set<String>) async -> Int {
        // Läuft schon (das Postfach ist ein Actor, die Anfragen warten): nicht doppelt ablegen.
        guard !fanning else { return 0 }
        let refs = fans.liveRefs()
        guard !refs.isEmpty else { return 0 }
        let now = Date()
        let fanNodes = Set(nodes.filter { $0.value.fan != nil && (pausedUntil[$0.key] ?? .distantPast) <= now }.keys)
        guard !fanNodes.isEmpty else { return 0 }
        fanning = true
        defer { fanning = false }
        let nowMs = Store.now()
        var picks = [FanPlan.Pick]()
        var tags = [String: String?]()
        for (device, list) in Dictionary(grouping: refs, by: \.device) where !linked.contains(device) {
            guard let contact = store.contact(device), !contact.blocked, contact.mailboxes.contains(where: \.shared) else { continue }
            for ref in list {
                guard (retryAt[ref.envelopeId] ?? .distantPast) <= now else { continue }
                guard let e = store.envelope(ref.envelopeId) else {
                    // Schon zugestellt bzw. abgelaufen: Verweis weg.
                    fans.done(ref.envelopeId, viaFan: false)
                    continue
                }
                guard e.mailbox == MailboxState.open, e.expiresAt > nowMs, e.recipient == device else { continue }
                guard let p = FanPlan.pick(envelopeId: e.id, device: device, ref: ref, hints: contact.mailboxes, fanNodes: fanNodes) else { continue }
                picks.append(p)
                tags[e.id] = e.messageId
            }
        }
        var done = 0
        for group in FanPlan.groups(picks) {
            let nodeName = group[0].hint.node
            guard (pausedUntil[nodeName] ?? .distantPast) <= Date(), let limits = nodes[nodeName]?.fan,
                  let content = fans.content(group[0].content) else { continue }
            if content.blob.data.count > limits.blob { continue }
            // Kleine Umschläge versiegeln – nur für Empfänger, die gerade nicht direkt verbunden sind.
            var entries = [(pick: FanPlan.Pick, item: [String: Any])]()
            for p in group {
                if await engine.hasLink(p.device) { continue }
                guard let ref = fans.ref(p.envelopeId), let env = sealShared(ref, now: Store.now()) else { continue }
                if limits.env > 0 && env.count > limits.env { continue }
                let item: [String: Any] = [
                    "id": p.hint.id.hex, "label": p.hint.label.hex, "token": p.hint.token.hex, "env": env.base64EncodedString(),
                    "wake": FanRules.wakes(tags[p.envelopeId] ?? nil),
                ]
                entries.append((p, item))
            }
            guard entries.count >= FanPlan.minItems else { continue }
            let blob = content.blob.data.base64EncodedString()
            let sizes = entries.map { (try? JSONSerialization.data(withJSONObject: $0.item).count) ?? Int.max / 2 }
            for range in FanPlan.chunks(sizes: sizes, blobChars: blob.count, limit: limits.message, maxItems: limits.items) {
                let part = Array(entries[range])
                let withData = RelayMessage(["t": "mbox-fan", "items": part.map(\.item), "blob": blob])
                let byId = RelayMessage(["t": "mbox-fan", "items": part.map(\.item), "blobId": content.blob.id.hex])
                // Hat der Node den Blob schon (frühere Anfrage), genügt seine ID; fehlt er dort doch, noch einmal mit Daten.
                let known = fans.hasBlob(content.key, on: nodeName)
                var reply = await relay.mailboxCall(nodeName, known ? byId : withData, last: "mbox-fanned")?.last
                if known && reply?.string("blob") == "missing" { reply = await relay.mailboxCall(nodeName, withData, last: "mbox-fanned")?.last }
                guard let answer = reply else {
                    pausedUntil[nodeName] = Date().addingTimeInterval(60)
                    break
                }
                if ["stored", "duplicate"].contains(answer.string("blob") ?? "") { fans.markBlob(content.key, on: nodeName) }
                let status = (answer.fields["status"] as? [Any]) ?? []
                let wakes = (answer.fields["wake"] as? [Any]) ?? []
                var paused = false
                for (i, entry) in part.enumerated() {
                    let s = i < status.count ? status[i] as? String : nil
                    let w = i < wakes.count ? wakes[i] as? Bool ?? false : false
                    let id = entry.pick.envelopeId
                    switch FanRules.outcome(s, wake: w, now: Date(), retryAfter: answer.int("retryAfter")) {
                    case .deposited(let state):
                        store.setMailbox(id, state)
                        retryAt[id] = nil
                        fans.done(id, viaFan: true)
                        done += 1
                        await onDeposited?(id)
                    case .retry(let at):
                        // Zu groß bzw. vom Node nicht anzunehmen: dann eben einzeln (der Verweis fällt weg).
                        if at == .distantFuture { fans.done(id, viaFan: false) } else { retryAt[id] = at }
                    case .forget:
                        log.info("Ein Postfach auf \(nodeName, privacy: .public) gilt nicht mehr")
                        if var c = store.contact(entry.pick.device) {
                            c.mailboxes.removeAll { $0.node == nodeName }
                            store.upsert(c)
                        }
                    case .pause(let at):
                        pausedUntil[nodeName] = at
                        paused = true
                    }
                }
                if paused { break }
            }
        }
        if done > 0 { log.info("\(done) Umschläge per Sammel-Ablage abgelegt") }
        return done
    }

    /// Der kleine Umschlag zu [ref] an dessen Empfänger (frisch versiegelt, gilt so lange wie der gewöhnliche) – nil, wenn der
    /// gewöhnliche gleich abläuft (Outbox.sealShared).
    func sealShared(_ ref: FanStore.Ref, now: Int64) -> Data? {
        let ttl = ref.expiresAt - now
        guard ttl >= FanRules.minSharedTtlMs, let key = Data(hex: ref.device), key.count == 32 else { return nil }
        guard let sealed = try? EnvelopeCrypto.seal(sender: engine.identity, recipientKey: key, payload: ref.payload, createdAt: now, ttlMs: ttl) else {
            return nil
        }
        // Zufälliger Start-Hop wie bei jedem eigenen Umschlag.
        return sealed.envelope.withHops(Int.random(in: 0..<4)).encode()
    }
}
