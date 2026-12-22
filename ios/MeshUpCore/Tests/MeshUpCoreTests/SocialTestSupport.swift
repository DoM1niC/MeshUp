import Foundation
import XCTest
@testable import MeshUpCore

/// Mehrere Kerne ohne Netz für Broadcast-Listen, Feed und Communitys (wie in GroupMessengerTests): Umschläge des einen werden
/// beim anderen geöffnet, so läuft der echte Code.
struct SocialPeer {
    let keys: KeyPair
    let core: Messenger
    var key: String { core.myKey }

    static func make(_ name: String) async throws -> SocialPeer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
        await core.setProfileName(name)
        return SocialPeer(keys: keys, core: core)
    }

    /// Gegenseitig als gespeicherte Kontakte.
    static func befriend(_ peers: [SocialPeer]) async {
        for a in peers {
            for b in peers where a.key != b.key {
                _ = await a.core.ensureContact(b.key, name: await b.core.profileName)
                a.core.store.saveContactFlag(b.key)
            }
        }
    }
}

extension MessengerConfiguration {
    /// Test: Dateien laden von selbst wie im WLAN, egal an welchem Netz dieser Rechner hängt (Media/AutoDownload.swift).
    func unmetered() -> MessengerConfiguration {
        var c = self
        c.metered = false
        return c
    }
}

extension Store {
    /// Test: Kontakt als gespeichert markieren.
    func saveContactFlag(_ key: String) {
        try? db.execute("UPDATE contacts SET saved = 1 WHERE key = ?", [.text(key)])
    }
}

enum SocialNet {
    /// Alle wartenden Umschläge von [from] an [to] öffnen und zustellen; beim Absender gelten sie danach als zugestellt.
    @discardableResult
    static func deliver(_ from: SocialPeer, _ to: SocialPeer, file: StaticString = #filePath, line: UInt = #line) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            XCTAssertEqual(opened.senderKey.hex, from.key, file: file, line: line)
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try? await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    /// Zustellen, bis zwischen [peers] nichts mehr wartet.
    static func settle(_ peers: [SocialPeer], file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<12 {
            var moved = 0
            for a in peers { for b in peers where a.key != b.key { moved += try await deliver(a, b, file: file, line: line) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe", file: file, line: line)
    }

    /// Umschläge von [from] an [to] verwerfen (nicht zugestellt).
    static func drop(_ from: SocialPeer, _ to: SocialPeer) {
        for e in from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()) { from.core.store.deleteEnvelope(e.id) }
    }
}
