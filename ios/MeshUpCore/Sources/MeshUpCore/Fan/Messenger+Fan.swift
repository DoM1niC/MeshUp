import Foundation

/// Sammel-Ablage im Kern (docs/plan-sender-keys.md Etappe 1; Outbox.sealDirect und IncomingHandler.openShared der App).
///
/// Absender: Was an mindestens zwei Empfänger geht (Gruppen- und Ankündigungsnachrichten, Steuerinhalte in Gruppen, Gruppenstände,
/// Community-Stände), versiegelt [Messenger.seal] wie bisher je Empfänger – mit `fan: true` merkt es sich den Inhalt zusätzlich
/// einmal als Blob und je Umschlag den kleinen Verweis ([noteFan]); das Postfach legt dann gesammelt ab (Fan/Mailbox+Fan.swift).
/// Nie von Pseudonymen.
///
/// Empfänger: Ein Payload.Shared aus dem Postfach trägt Blob-ID, Schlüssel und Größe des Blobs, der mit dem Eintrag kam, dazu ID
/// und Quittungsgeheimnis des gewöhnlichen Umschlags, den er ersetzt. Der Inhalt gilt wie direkt von diesem Absender; danach ist
/// der gewöhnliche Umschlag zugestellt (Grabstein mit Geheimnis), der Zustellweg meldet ihn samt Quittung (✓✓ beim Absender).
/// Kommt der gewöhnliche doch noch, geht nur DONE zurück (MeshEngine.handleEnvelope).
extension Messenger {
    /// Versteht Payload.Shared und holt Blobs aus dem Postfach (Hello.FEATURE_SHARED_CONTENT).
    static let featureSharedContent = 2048

    /// Beim Start: Eben gesammelt Abgelegtes geht vorerst nicht über Tunnel am Mesh-Node.
    func startFan() async {
        let fans = mailbox.fans
        await engine.setDeferRemote { fans.recentlyFanned($0) }
    }

    /// Sammel-Ablage vorbereiten (aus [seal]): Inhalt [inner] einmal als Blob, je Umschlag [envelope] an [recipient] der kleine
    /// Inhalt mit ID und Quittungsgeheimnis [ackSecret] des gewöhnlichen. Scheitert das, geht der Umschlag eben einzeln.
    /// [wrap]: den kleinen Inhalt einhüllen wie den gewöhnlichen Umschlag an dieses Gerät („md“, Messenger+DeviceRouting).
    func noteFan(_ inner: Data, envelope: Envelope, ackSecret: Data, recipient: String, wrap: ((Data) throws -> Data)? = nil) {
        let fans = mailbox.fans
        guard let content = fans.content(for: inner),
              let pointer = try? Payload.shared(SharedContent.pointer(content.blob, replaces: envelope.id, ack: ackSecret)).encode(),
              let small = try? wrap?(pointer) ?? pointer else {
            log.warning("Sammel-Ablage nicht vorbereitet")
            return
        }
        fans.add(FanStore.Ref(envelopeId: envelope.idHex, content: content.key, device: recipient, payload: small, expiresAt: envelope.expiresAt))
        let box = mailbox
        Task { await box.depositSoon() }
    }

    /// Payload.Shared aus dem Postfach: Blob prüfen (ID, Größe, Schlüssel) und öffnen, den Inhalt verarbeiten wie direkt vom
    /// Absender. Ersetzt er einen gewöhnlichen Umschlag, der schon da war (Grabstein), ist nichts mehr zu tun – der kleine wird
    /// trotzdem quittiert. Nie für Pseudonyme, nie ohne Blob, nie verschachtelt.
    func onShared(_ sender: String, _ s: SharedPayload, arrival: EnvelopeArrival) async throws {
        if let recipient = arrival.recipient, recipient != myKey { return }
        guard let blob = arrival.blob else {
            log.warning("Sammel-Ablage von \(String(sender.prefix(8)), privacy: .public) ohne Blob – verworfen")
            return
        }
        guard let inner = SharedContent.open(s, blob), let content = SharedContent.innerOf(inner) else {
            log.warning("Blob der Sammel-Ablage von \(String(sender.prefix(8)), privacy: .public) passt nicht – verworfen")
            return
        }
        // Der gewöhnliche Umschlag, den sie ersetzt: Zustellweg und Grabstein gelten für ihn.
        var replaced: (id: String, ack: Data)?
        var next = EnvelopeArrival(envelopeId: arrival.envelopeId, via: arrival.via, fromSender: arrival.fromSender, hops: arrival.hops,
                                   expiresAt: arrival.expiresAt, mailbox: arrival.mailbox, ack: arrival.ack)
        if let r = s.replaces, r.count == 16, let ack = s.ack, ack.count == 32 {
            if store.tombstone(r.hex) != nil { return }
            replaced = (r.hex, ack)
            next = EnvelopeArrival(envelopeId: r.hex, via: arrival.via, fromSender: arrival.fromSender, hops: arrival.hops,
                                   expiresAt: arrival.expiresAt, mailbox: arrival.mailbox, ack: ack)
        }
        try await envelopeOpened(sender: sender, payload: inner, arrival: next)
        // Gruppennachricht: dem Absender den Weg samt Quittung melden (Einzelnachrichten meldet onMessage selbst).
        if replaced != nil, case .message(let m) = content, m.groupId != nil, !isMine(sender) { reportRoute(sender, next) }
        // Erst nach der Verarbeitung: Kommt der gewöhnliche Umschlag noch direkt, geht nur die Quittung zurück.
        if let replaced { store.insertTombstone(id: replaced.id, ackSecret: replaced.ack, now: Store.now(), expiresAt: arrival.expiresAt) }
    }

    /// Admins, denen wir unser Postfach genannt haben (shareMailboxWithAdmins) – sie bekommen neue Hinweise mit, auch ohne Profil.
    func hintedAdmins() -> [String] {
        (store.setting("groups.hintedAdmins") ?? "").split(separator: ",").map(String.init).filter { $0.isMeshKey && $0 != myKey }
    }
}
