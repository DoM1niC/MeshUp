import Foundation
import os

/// Einstellungen des Notrufs (SettingsRepository der App): Aus, bis man es einschaltet; Notrufe von Kontakten, die einen als
/// Notfallkontakt gewählt haben, kommen trotzdem immer an.
public struct SosSettings: Codable, Equatable, Sendable {
    public var enabled = false
    /// Notfallkontakte (Schlüssel): Sie bekommen den Notruf Ende-zu-Ende, mit Standort.
    public var contacts = [String]()
    /// Notrufe von Fremden aus der Nähe anzeigen.
    public var receiveNearby = true
    /// Notrufe anderer in der Nähe weiterreichen.
    public var relay = true
    /// Vorauswahl beim Auslösen: auch alle Geräte in der Nähe alarmieren.
    public var nearbyDefault = false

    public init() {}

    public var nearbyActive: Bool { enabled && receiveNearby }
    public var relayActive: Bool { enabled && relay }
}

/// Was die App über Notrufe erfährt (Benachrichtigungen, Alarm).
public enum SosEvent: Sendable {
    /// Neuer empfangener Notruf bzw. neuer Stand eines noch nicht angesehenen.
    case alarm(SosRecord, update: Bool)
    /// Ein empfangener Notruf wurde beendet.
    case ended(SosRecord)
    /// Antwort auf den eigenen Notruf.
    case response(name: String, kind: Int)
    /// Eigener oder empfangener Notruf hat sich geändert.
    case changed
}

/// Position beim Auslösen bzw. aus dem Standortdienst.
public struct SosPosition: Sendable, Equatable {
    public var lat: Double
    public var lon: Double
    public var accuracy: Float

    public init(lat: Double, lon: Double, accuracy: Float) {
        self.lat = lat
        self.lon = lon
        self.accuracy = accuracy
    }
}

/// Laufzeit des Notrufs: Flutung, Ratenbegrenzung, Lebenszeichen. Nur vom Messenger-Actor benutzt.
final class SosRuntime: @unchecked Sendable {
    let flood: SosFlood
    var envelopeLog = [String: [Int64]]()
    var lastSent: Int64 = 0
    var nearbyKeys = Set<String>()
    var observer: (@Sendable (SosEvent) -> Void)?
    var loop: Task<Void, Never>?

    init(myKey: String) {
        flood = SosFlood(myKey: myKey)
    }
}

/// Notruf (sos/SosManager.kt): auslösen, mit Standort aktualisieren, beenden – und empfangene Notrufe anzeigen, beantworten und
/// in der Nähe weiterreichen.
///
/// Wege eines Notrufs: an die **Notfallkontakte** Ende-zu-Ende als Payload „sos“ über Umschläge (jeder Stand ersetzt den noch
/// nicht zugestellten vorherigen); nur mit ausdrücklicher Erlaubnis beim Auslösen an **alle Geräte in der Nähe** als signierte
/// Bake (Frame 0x60 über WLAN- und Bluetooth-Verbindungen), die jedes Gerät weiterreicht ([SosFlood]). Empfänger antworten mit „Gesehen“ bzw.
/// „Ich komme“ (Payload „sos-reply“). Den Standort liefert die App ([updateSosLocation]), höchstens alle 30 s; ohne neuen
/// Standort geht spätestens alle 3 Minuten ein Lebenszeichen.
extension Messenger {
    static let sosMinUpdateMs: Int64 = 30_000
    static let sosMaxDurationMs: Int64 = 24 * 3600_000
    static let sosEnvelopeTtlMs: Int64 = 24 * 3600_000
    static let sosReplyTtlMs: Int64 = 6 * 3600_000
    static let sosRecentMs: Int64 = 3600_000
    static let sosKeepMs: Int64 = 7 * 24 * 3600_000
    static let sosStaleMs: Int64 = 2 * 3600_000
    static let sosHeartbeatMs: Int64 = 3 * 60_000
    static let sosMaxEnvelopesPerMinute = 20
    static let sosSettingsKey = "sos.settings"
    private static let sosId = #"^[0-9a-f]{32}$"#
    private static let sosLog = Logger(subsystem: "eu.threedns.meshup.ios", category: "Sos")

    private var sos: SosRuntime { callRuntime.sos }

    // ---------------------------------------------------------------- Einstellungen und Stand

    public func sosSettings() -> SosSettings {
        guard let text = store.setting(Messenger.sosSettingsKey), let s = try? JSONDecoder().decode(SosSettings.self, from: Data(text.utf8)) else {
            return SosSettings()
        }
        return s
    }

    public func setSosSettings(_ s: SosSettings) {
        var clean = s
        clean.contacts = s.contacts.reduce(into: [String]()) { out, k in if k.isMeshKey && k != myKey && !out.contains(k) { out.append(k) } }
        if let json = try? JSONEncoder().encode(clean) { store.setSetting(Messenger.sosSettingsKey, String(data: json, encoding: .utf8)) }
    }

    /// Ereignisse an die App (Alarm, Ende, Antworten).
    public func setSosObserver(_ f: (@Sendable (SosEvent) -> Void)?) { sos.observer = f }

    /// Der laufende eigene Notruf.
    public func ownSos() -> SosRecord? { store.activeOwnSos() }

    /// Empfangene Notrufe: laufende und die der letzten Stunde.
    public func incomingSos() -> [SosRecord] { store.incomingSos(since: Store.now() - Messenger.sosRecentMs) }

    public func sosRecord(_ id: String) -> SosRecord? { store.sosRecord(id) }

    // ---------------------------------------------------------------- Ablauf

    /// Beim Start: laufenden eigenen Notruf wieder aufnehmen, Lebenszeichen und Aufräumen.
    func startSos() async {
        await restoreOwnSos()
        sos.loop?.cancel()
        sos.loop = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 15_000_000_000)
                guard let self else { return }
                await self.sosTick()
            }
        }
    }

    func stopSos() {
        sos.loop?.cancel()
        sos.loop = nil
    }

    /// Alle 15 s: Lebenszeichen fällig? Verstummte empfangene schließen, alte löschen.
    func sosTick() async {
        let now = Store.now()
        if let own = store.activeOwnSos() {
            if now - own.startedAt > Messenger.sosMaxDurationMs {
                await endSos()
            } else if now - sos.lastSent >= Messenger.sosHeartbeatMs {
                var again = own
                again.seq += 1
                again.updatedAt = now
                store.upsertSos(again)
                await sendSos(again)
            }
        }
        var closed = false
        for a in store.activeIncomingSos() where now - a.updatedAt > Messenger.sosStaleMs || now - a.receivedAt > Messenger.sosMaxDurationMs {
            var r = a
            r.endedAt = now
            store.upsertSos(r)
            closed = true
        }
        store.deleteOldSos(before: now - Messenger.sosKeepMs)
        if closed { sos.observer?(.changed) }
    }

    // ---------------------------------------------------------------- Eigener Notruf

    /// Notruf auslösen: an die Notfallkontakte und – nur wenn [nearby] (ausdrücklich erlaubt) – an alle Geräte in der Nähe.
    /// Liefert die ID (läuft schon einer: dessen).
    @discardableResult
    public func triggerSos(text: String?, nearby: Bool, position: SosPosition?) async -> String {
        if let active = store.activeOwnSos() { return active.id }
        let now = Store.now()
        let contacts = emergencyContacts()
        let r = SosRecord(id: SosAlert.newId(), senderKey: myKey, name: sosOwnName(), own: true,
                          text: Messenger.cleanSos(text, SosBeacon.maxText), startedAt: now, receivedAt: now, updatedAt: now,
                          latitude: position?.lat, longitude: position?.lon, accuracy: position?.accuracy ?? 0,
                          locatedAt: position != nil ? now : 0, direct: !contacts.isEmpty, nearby: nearby)
        store.upsertSos(r)
        await sendSos(r)
        Messenger.sosLog.info("Notruf \(r.id.prefix(8), privacy: .public) ausgelöst: \(contacts.count) Notfallkontakte\(nearby ? ", Geräte in der Nähe" : "", privacy: .public)")
        sos.observer?(.changed)
        return r.id
    }

    /// Neuer Standort: an alle Empfänger, höchstens alle 30 s (der erste sofort). false = kein eigener Notruf läuft.
    @discardableResult
    public func updateSosLocation(_ p: SosPosition, force: Bool = false) async -> Bool {
        guard var a = store.activeOwnSos() else { return false }
        let now = Store.now()
        let first = a.latitude == nil
        a.latitude = p.lat
        a.longitude = p.lon
        a.accuracy = p.accuracy
        a.locatedAt = now
        a.updatedAt = now
        if !force && !first && now - sos.lastSent < Messenger.sosMinUpdateMs {
            store.upsertSos(a)
            return true
        }
        a.seq += 1
        store.upsertSos(a)
        await sendSos(a)
        sos.observer?(.changed)
        return true
    }

    /// Notruf beenden: Alle Empfänger erfahren es, der Standort wird nicht mehr geteilt.
    public func endSos() async {
        guard var a = store.activeOwnSos() else { return }
        let now = Store.now()
        a.seq += 1
        a.endedAt = now
        a.updatedAt = now
        store.upsertSos(a)
        await sendSos(a)
        Messenger.sosLog.info("Notruf \(a.id.prefix(8), privacy: .public) beendet")
        sos.observer?(.changed)
    }

    /// Stand an die Notfallkontakte (Umschläge) und, falls erlaubt, an alle in der Nähe (Flutung). Updates gehen an die jetzigen
    /// Notfallkontakte, das Ende an alle, die den Notruf je bekommen haben.
    private func sendSos(_ a: SosRecord) async {
        let now = Store.now()
        sos.lastSent = now
        let current = emergencyContacts()
        var record = a
        let merged = a.recipients + current.filter { !a.recipients.contains($0) }
        if merged != a.recipients {
            record.recipients = merged
            store.upsertSos(record)
        }
        let ended = a.endedAt > 0
        let contacts = ended ? merged.filter { store.contact($0)?.blocked != true } : current
        let alert = SosAlert(id: a.id, startedAt: a.startedAt, seq: a.seq, at: now, lat: a.latitude, lon: a.longitude, accuracy: a.accuracy,
                             locatedAt: a.locatedAt, text: a.text, ended: ended, nearby: a.nearby)
        if !contacts.isEmpty {
            // Nur der neueste Stand zählt: noch nicht zugestellte ältere ersetzen.
            let tag = "sos:\(a.id)"
            store.deleteUnsentEnvelopes(messageId: tag)
            var ids = [String]()
            for c in contacts {
                if let id = try? seal(.call(.sos(alert)), to: c, messageId: tag, ttlMs: Messenger.sosEnvelopeTtlMs) { ids.append(id) }
            }
            await engine.announce(ids)
        }
        if a.nearby, let beacon = sosBeacon(a, sentAt: now) {
            let bytes = sos.flood.originate(beacon)
            let sent = await sendNearby(bytes, except: nil)
            Messenger.sosLog.info("Notruf \(a.id.prefix(8), privacy: .public) (Stand \(a.seq)) an \(sent) Geräte in der Nähe")
        }
    }

    private func sosBeacon(_ a: SosRecord, sentAt: Int64) -> SosBeacon? {
        guard let id = Data(hex: a.id) else { return nil }
        let b = SosBeacon(id: id, key: identity.publicKey, name: Messenger.cleanSos(a.name, SosBeacon.maxName) ?? "", startedAt: a.startedAt,
                          seq: a.seq, sentAt: sentAt, lat: a.latitude, lon: a.longitude, accuracy: a.accuracy,
                          locatedAt: max(0, a.locatedAt), text: a.text, ended: a.endedAt > 0)
        return try? b.signed(privateKey: identity.privateKey)
    }

    /// Nach einem Neustart: Ein laufender eigener Notruf geht weiter an neue Verbindungen in der Nähe.
    private func restoreOwnSos() async {
        guard let a = store.activeOwnSos() else { return }
        if Store.now() - a.startedAt > Messenger.sosMaxDurationMs {
            await endSos()
            return
        }
        if a.nearby, let beacon = sosBeacon(a, sentAt: a.updatedAt) { _ = sos.flood.originate(beacon) }
    }

    private func emergencyContacts() -> [String] {
        sosSettings().contacts.filter { $0 != myKey && store.contact($0)?.blocked != true }
    }

    private func sosOwnName() -> String {
        profileName.isEmpty ? String(myKey.prefix(8)) : profileName
    }

    /// An alle Verbindungen in der Nähe (WLAN, Bluetooth), außer [except]; liefert, an wie viele.
    private func sendNearby(_ bytes: Data, except: String?) async -> Int {
        var n = 0
        for key in await engine.linkedKeys where key != except {
            guard let kind = await engine.transport(to: key), kind != .relay else { continue }
            if await engine.sendFrame(to: key, CallFrame.sos, bytes) { n += 1 }
        }
        return n
    }

    // ---------------------------------------------------------------- Flutung (Frame 0x60)

    /// Bake von [peer] – nur über Verbindungen in der Nähe.
    func onSosFrame(from peer: String, kind: TransportKind, body: Data) async {
        guard kind != .relay else { return }
        switch sos.flood.receive(peer: peer, body) {
        case .accepted(let beacon, let forward, _):
            if sosSettings().relayActive, let forward { _ = await sendNearby(forward, except: peer) }
            await onBeacon(beacon)
        case .dropped(let reason):
            if ![.duplicate, .outdated, .own].contains(reason) {
                Messenger.sosLog.debug("Notruf von \(peer.prefix(8), privacy: .public) verworfen: \(String(describing: reason), privacy: .public)")
            }
        }
    }

    /// Neue Verbindungen in der Nähe bekommen die laufenden Notrufe nachgereicht; weggefallene vergessen ihren Eimer.
    func sosPeersChanged(_ keys: Set<String>) async {
        var nearby = Set<String>()
        for key in keys {
            if let kind = await engine.transport(to: key), kind != .relay { nearby.insert(key) }
        }
        let added = nearby.subtracting(sos.nearbyKeys)
        for gone in sos.nearbyKeys.subtracting(nearby) { sos.flood.forget(gone) }
        sos.nearbyKeys = nearby
        guard !added.isEmpty else { return }
        let relay = sosSettings().relayActive
        let replay = sos.flood.replay().filter { relay || SosBeacon.decode($0)?.key.hex == myKey }
        guard !replay.isEmpty else { return }
        for key in added {
            for bytes in replay { await engine.sendFrame(to: key, CallFrame.sos, bytes) }
        }
    }

    private func onBeacon(_ b: SosBeacon) async {
        let key = b.key.hex
        guard key != myKey else { return }
        let contact = store.contact(key)
        if contact?.blocked == true { return }
        // Notrufe von Kontakten kommen immer an, die von Fremden nur mit eingeschalteter Funktion.
        if contact?.saved != true && !sosSettings().nearbyActive { return }
        applySos(id: b.idHex, sender: key, claimedName: b.name, seq: b.seq, startedAt: b.startedAt, lat: b.lat, lon: b.lon,
                 accuracy: b.accuracy, text: b.text, ended: b.ended, direct: false, hops: b.hops)
    }

    // ---------------------------------------------------------------- Notfallkontakt (Umschlag)

    /// Notruf Ende-zu-Ende von [sender] (ich bin dort Notfallkontakt).
    func onContactSos(_ sender: String, _ p: SosAlert) {
        guard p.id.range(of: Messenger.sosId, options: .regularExpression) != nil, sosAllowed(sender) else { return }
        let contact = store.contact(sender)
        if contact?.blocked == true { return }
        if contact?.saved != true && !sosSettings().nearbyActive { return }
        let valid = p.lat.map { (-90...90).contains($0) } == true && p.lon.map { (-180...180).contains($0) } == true
        let accuracy = p.accuracy.isFinite ? min(max(p.accuracy, 0), 100_000) : 0
        applySos(id: p.id, sender: sender, claimedName: "", seq: max(0, p.seq), startedAt: p.startedAt, lat: valid ? p.lat : nil,
                 lon: valid ? p.lon : nil, accuracy: accuracy, text: p.text, ended: p.ended, direct: true, hops: 0)
    }

    /// Einen Stand übernehmen (aus Umschlag oder Flutung, beide mit geprüftem Absender).
    private func applySos(id: String, sender: String, claimedName: String, seq: Int, startedAt: Int64, lat: Double?, lon: Double?,
                          accuracy: Float, text: String?, ended: Bool, direct: Bool, hops: Int) {
        guard sender != myKey else { return }
        let existing = store.sosRecord(id)
        // Eine ID gehört dem, der sie zuerst benutzt hat.
        if let existing, existing.senderKey != sender || existing.own { return }
        let now = Store.now()
        let contact = store.contact(sender)
        let name = contact?.displayName ?? Messenger.cleanSos(claimedName, SosBeacon.maxName) ?? existing?.name ?? String(sender.prefix(8))
        if let existing, seq <= existing.seq {
            // Derselbe Stand auf anderem Weg: nur vermerken, woher er (auch) kam.
            var merged = existing
            merged.direct = existing.direct || direct
            merged.nearby = existing.nearby || !direct
            if !direct { merged.hops = min(existing.hops, hops) }
            if merged != existing { store.upsertSos(merged) }
            return
        }
        let hasLocation = lat != nil && lon != nil
        var r = SosRecord(id: id, senderKey: sender, name: name, own: false, text: Messenger.cleanSos(text, SosBeacon.maxText), startedAt: startedAt,
                          receivedAt: existing?.receivedAt ?? now, updatedAt: now)
        r.seq = seq
        r.latitude = hasLocation ? lat : existing?.latitude
        r.longitude = hasLocation ? lon : existing?.longitude
        r.accuracy = hasLocation ? accuracy : existing?.accuracy ?? 0
        r.locatedAt = hasLocation ? now : existing?.locatedAt ?? 0
        r.endedAt = ended ? (existing.map { $0.endedAt > 0 ? $0.endedAt : now } ?? now) : 0
        r.direct = (existing?.direct ?? false) || direct
        r.nearby = (existing?.nearby ?? false) || !direct
        r.hops = !direct ? min(existing?.hops ?? hops, hops) : existing?.hops ?? 0
        r.response = existing?.response ?? 0
        r.seenAt = existing?.seenAt ?? 0
        store.upsertSos(r)
        if existing == nil && !ended {
            Messenger.sosLog.info("Notruf \(id.prefix(8), privacy: .public) von \(sender.prefix(8), privacy: .public)\(direct ? " (Notfallkontakt)" : " (Nähe, \(hops) Hops)", privacy: .public)")
            sos.observer?(.alarm(r, update: false))
            if contact != nil { sosChatNote(sender, "sos:started:\(name)") }
        } else if ended, let existing, existing.endedAt == 0 {
            // Nur das Ende eines Notrufs, den man gesehen hat, ist eine Nachricht wert.
            sos.observer?(.ended(r))
            if contact != nil { sosChatNote(sender, "sos:ended:\(name)") }
        } else if !ended && r.seenAt == 0 {
            sos.observer?(.alarm(r, update: true))
        }
        sos.observer?(.changed)
    }

    /// Eintrag im Chat mit dem Absender (Kontakt), damit der Notruf auch im Verlauf steht (Calls/CallText in der App).
    private func sosChatNote(_ sender: String, _ text: String) {
        let now = Store.now()
        let m = ChatMessage(id: "sos-\(now)-\(Int.random(in: 0..<1000))", chat: sender, outgoing: false, kind: .system, text: text, sentAt: now,
                            receivedAt: now, status: .delivered, read: false, replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        if store.insert(m) { emit(.changed(chat: sender)) }
    }

    // ---------------------------------------------------------------- Antworten

    /// „Gesehen“ ([SosReply.seen]) bzw. „Ich komme“ ([SosReply.coming]) an die Person in Not.
    public func respondSos(_ id: String, kind: Int) async {
        guard kind == SosReply.seen || kind == SosReply.coming, var a = store.sosRecord(id), !a.own else { return }
        let now = Store.now()
        let previous = a.response
        a.response = max(a.response, kind)
        if a.seenAt == 0 { a.seenAt = now }
        store.upsertSos(a)
        sos.observer?(.changed)
        guard previous < kind else { return }
        if let envelope = try? seal(.call(.sosReply(id: id, kind: kind, at: now, name: sosOwnName())), to: a.senderKey, messageId: nil,
                                    ttlMs: Messenger.sosReplyTtlMs) {
            await engine.announce([envelope])
        }
        Messenger.sosLog.info("Antwort \(kind) auf Notruf \(id.prefix(8), privacy: .public)")
    }

    /// Alarm angesehen: Ton aus, ohne zu antworten.
    public func markSosSeen(_ id: String) {
        guard var a = store.sosRecord(id), !a.own, a.seenAt == 0 else { return }
        a.seenAt = Store.now()
        store.upsertSos(a)
        sos.observer?(.changed)
    }

    /// Antwort auf meinen Notruf – auch von Fremden aus der Nähe.
    func onSosReply(_ sender: String, id: String, kind: Int, name: String) {
        guard id.range(of: Messenger.sosId, options: .regularExpression) != nil, kind == SosReply.seen || kind == SosReply.coming,
              var a = store.sosRecord(id) else { return }
        let now = Store.now()
        guard a.own, a.endedAt == 0 || now - a.endedAt <= Messenger.sosRecentMs, sosAllowed(sender) else { return }
        let contact = store.contact(sender)
        if contact?.blocked == true { return }
        let shown = contact?.displayName ?? Messenger.cleanSos(name, SosBeacon.maxName) ?? String(sender.prefix(8))
        if let old = a.responses.first(where: { $0.key == sender }), old.kind >= kind { return }
        a.responses.removeAll { $0.key == sender }
        a.responses.append(SosResponse(key: sender, name: shown, kind: kind, at: now))
        store.upsertSos(a)
        sos.observer?(.response(name: shown, kind: kind))
        sos.observer?(.changed)
        Messenger.sosLog.info("Antwort \(kind) von \(sender.prefix(8), privacy: .public) auf meinen Notruf")
    }

    /// Höchstens 20 Notruf-Umschläge je Absender und Minute.
    private func sosAllowed(_ sender: String) -> Bool {
        let now = Store.now()
        var log = (sos.envelopeLog[sender] ?? []).filter { now - $0 <= 60_000 }
        guard log.count < Messenger.sosMaxEnvelopesPerMinute else {
            sos.envelopeLog[sender] = log
            return false
        }
        log.append(now)
        sos.envelopeLog[sender] = log
        if sos.envelopeLog.count > 256 { sos.envelopeLog = sos.envelopeLog.filter { !$0.value.isEmpty } }
        return true
    }

    /// Steuerzeichen raus (Zeilenumbruch bleibt), auf [max] Zeichen kürzen; leer = nil.
    static func cleanSos(_ text: String?, _ max: Int) -> String? {
        guard let text else { return nil }
        // Wie Char.isISOControl: U+0000–U+001F und U+007F–U+009F.
        let filtered = String(String.UnicodeScalarView(text.unicodeScalars.filter { $0 == "\n" || !($0.value < 0x20 || (0x7f...0x9f).contains($0.value)) }))
        let trimmed = filtered.trimmingCharacters(in: .whitespacesAndNewlines)
        var out = ""
        for ch in trimmed {
            if out.utf16.count + String(ch).utf16.count > max { break }
            out.append(ch)
        }
        return out.isEmpty ? nil : out
    }
}
