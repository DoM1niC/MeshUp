import Foundation

/// Vorab versiegeln für ein Gerät, das gerade gekoppelt wird (DeviceLists.pairingDevice/syncDevices und
/// PairingManager.begin-/restore-/forgetPairingDevice der App, Mehrgeräte Phase 5b): Ab dem Schnappschuss der Kopplungsdatei
/// bekommt das neue Gerät am Hauptgerät Abgleich und Brücke schon vorab – die Umschläge warten hier, bis es als Zweitgerät
/// läuft (vorher hält sein Übergangs-Kern alles zurück). So kommt nach, was nach dem Schnappschuss am Hauptgerät ankam oder
/// entstand, dazu die laufenden Status (sie stehen nicht in der Kopplungsdatei). Kommt die Kopplung nicht zustande, fallen die
/// Umschläge weg; ein abgebrochener Versuch, der sich fortsetzen lässt, bekommt sie weiter (auch nach einem Neustart).
extension Messenger {
    /// Wer den Abgleich der eigenen Geräte bekommt (syncDevices der App): die anderen eigenen Handys und Tablets und am
    /// Hauptgerät ein Gerät, das gerade gekoppelt wird.
    func syncDevices() -> [String] {
        let others = otherOwnDevices().map(\.key)
        guard let pairing = pairingSyncDevice(others: others) else { return others }
        return others + [pairing]
    }

    /// Gibt es jemanden für den Abgleich ([syncDevices])?
    var hasSyncDevices: Bool { !syncDevices().isEmpty }

    /// Hauptgerät: das Gerät, das gerade gekoppelt wird und (noch) nicht in der Liste steht.
    func pairingSyncDevice(others: [String]? = nil) -> String? {
        guard isPrimary, let pairing = pairings.pairingDevice, pairing != myDevice else { return nil }
        return (others ?? otherOwnDevices().map(\.key)).contains(pairing) ? nil : pairing
    }

    /// Brücke (bridgeIfNeeded) auch an das Gerät, das gerade gekoppelt wird – dort ohne Benachrichtigung (Bridged.quiet).
    /// Liefert den Umschlag.
    func bridgeToPairingDevice(from sender: String, device: String, inner: Data, ttlMs: Int64) -> String? {
        guard let pairing = pairingSyncDevice(),
              let bytes = try? Payload.device(.bridged(from: sender, device: device, inner: inner, features: peerFeatures(sender), quiet: true)).encode()
        else { return nil }
        return try? sealToOwnDevice(bytes, device: pairing, ttlMs: ttlMs)
    }

    /// Ab dem Schnappschuss (gleich danach gebaut, beginPairingDevice der App): [device] bekommt Abgleich und Brücke vorab,
    /// dazu die laufenden Status. Ein früheres Gerät, dessen Kopplungsdatei damit ersetzt ist, verliert seine Umschläge.
    func beginPairingDevice(_ device: String) async {
        guard isPrimary, device != myDevice, !isOwnDevice(device) else { return }
        if let previous = pairings.pairingDevice, previous != device { forgetPairingDevice(previous) }
        pairings.pairingDevice = device
        let ids = shareActiveStoriesWithOwnDevice(device)
        if !ids.isEmpty {
            log.info("Laufende Status an das neue Gerät \(String(device.prefix(8)), privacy: .public) (\(ids.count) Umschläge)")
            await engine.announce(ids)
            await refreshWanted()
        }
        await handOverNetStories(to: device)
    }

    /// Beim Start: Die Kopplungsdatei eines abgebrochenen Versuchs mit [device] liegt noch (restorePairingDevice der App) – es
    /// bekommt weiter vorab, was hier geschieht.
    func restorePairingDevice(_ device: String) {
        guard isPrimary, device != myDevice, !isOwnDevice(device) else { return }
        pairings.pairingDevice = device
        log.info("Kopplung mit \(String(device.prefix(8)), privacy: .public) lässt sich fortsetzen – es bekommt vorab, was seit dem Schnappschuss geschieht")
    }

    /// Kopplung mit [device] endgültig vorbei (forgetPairingDevice der App): Steht es jetzt in der Liste, gilt der normale
    /// Abgleich. Sonst (abgebrochen, abgelehnt, verworfen) sind die vorab versiegelten Umschläge überflüssig – weg damit, sonst
    /// suchte dieses Gerät noch zwei Wochen lang nach dem fremden Schlüssel.
    func forgetPairingDevice(_ device: String) {
        if pairings.pairingDevice == device { pairings.pairingDevice = nil }
        guard !isOwnDevice(device), device != myDevice else { return }
        let dropped = store.deleteEnvelopes(recipient: device)
        if dropped > 0 { log.info("\(dropped) vorab versiegelte Umschläge für \(String(device.prefix(8)), privacy: .public) verworfen") }
    }

    /// Laufende Status an das eigene Gerät [device] (shareActiveWithOwnDevice der App): eigene als eigene (Abgleich), die der
    /// Kontakte über die Brücke ohne Benachrichtigung, samt eigenem „angesehen“ bzw. Like. Nur, was noch mindestens fünf
    /// Minuten läuft; Status aus einem Netz gehen als own-net-story ([handOverNetStories]).
    func shareActiveStoriesWithOwnDevice(_ device: String) -> [String] {
        let now = Store.now()
        var ids = [String]()
        for s in store.stories(now: now) {
            let remaining = s.expiresAt - now
            guard remaining >= StoryRules.minResendMs, s.author == myKey || s.author.isMeshKey, store.netStory(s.id) == nil,
                  var payload = storyPayload(s, remaining: remaining) else { continue }
            payload.id = s.originalId
            guard let inner = try? Payload.status(.story(payload)).encode() else { continue }
            if s.author == myKey {
                let own = OwnPayload(chat: nil, inner: inner, tag: StoryRules.envelopeTag(s.id), push: pushEndpoint)
                if let bytes = try? Payload.device(.own(own)).encode(), let id = try? sealToOwnDevice(bytes, device: device, ttlMs: remaining) {
                    ids.append(id)
                }
                continue
            }
            if let bytes = try? Payload.device(.bridged(from: s.author, device: s.author, inner: inner, quiet: true)).encode(),
               let id = try? sealToOwnDevice(bytes, device: device, ttlMs: remaining) {
                ids.append(id)
            }
            guard s.viewed else { continue }
            let mine = store.storyView(s.id, viewer: myKey)
            let at = (mine?.likedAt ?? 0) > 0 ? mine?.likedAt ?? now : now
            if let view = try? Payload.status(.storyView(storyId: s.originalId, at: at, liked: mine?.liked)).encode(),
               let bytes = try? Payload.device(.own(OwnPayload(chat: s.author, inner: view, push: pushEndpoint))).encode(),
               let id = try? sealToOwnDevice(bytes, device: device, ttlMs: remaining) {
                ids.append(id)
            }
        }
        return ids
    }
}

extension Store {
    /// Eigene Umschläge an Gerät [recipient] verwerfen (deleteOwnForDevice der App); liefert, wie viele.
    func deleteEnvelopes(recipient: String) -> Int {
        do {
            try db.execute("DELETE FROM envelopes WHERE recipient = ?", [.text(recipient)])
            return db.changes
        } catch {
            return 0
        }
    }
}
