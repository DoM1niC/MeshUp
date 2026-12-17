import CryptoKit
import Foundation

/// Übertragung zwischen zwei eigenen Geräten (devices/PairProtocol.kt der App): läuft über eine gewöhnliche Mesh-Verbindung
/// (Noise_XX mit den Geräteschlüsseln) in zwei Frame-Typen – PAIR (0x24) mit einer [PairMessage] (CBOR wie kotlinx) und
/// PAIR_DATA (0x25) mit einem Stück einer Datei (`u64 Offset | Bytes`). Ältere Versionen ignorieren beide.
///
/// Gemeinsam für Kopplung und Konto-Umzug ([MoveProtocol]): OFFER (Größe, Schnappschuss, Prüfsummen je Block), ACCEPT (ab hier
/// senden), Datenstücke im Fenster, ACK (empfangen bis; bei Lücke oder falschem Block ab dort neu) und CANCEL mit Grund – für den
/// Umzug, die Kopplung ([PairingPrimary], [PairingSecondary]) und das Nachladen in voller Größe (FETCH, [MediaFetch]).
public enum PairProtocol {
    /// Klartext je PAIR_DATA-Frame – passt in ein Noise-Stück der Verbindung.
    public static let dataChunk = 32 * 1024
    /// So viele Stücke dürfen unbestätigt unterwegs sein.
    static let window = 16
    /// Der Empfänger bestätigt nach so vielen Stücken (und am Ende).
    static let ackEvery = 4
    /// Größte Kopplungsdatei (beim Umzug gilt [MoveProtocol.maxSize]).
    public static let maxSize: Int64 = 4 * 1024 * 1024 * 1024
    /// Prüfsummen: Blöcke von mindestens 1 MiB, große Dateien größere – höchstens [maxBlocks] (OFFER bleibt klein).
    public static let minBlock = 1024 * 1024
    public static let maxBlocks = 512
    /// Kennung eines Schnappschusses (OFFER.sid).
    public static let snapshotSize = 16
    /// Größte Steuernachricht.
    static let maxMessage = 32 * 1024
    /// So lange setzt ein neuer Versuch einen abgebrochenen fort (RESUME_MAX_AGE_MS).
    static let resumeMaxAgeMs: Int64 = 48 * 60 * 60 * 1000

    /// Blockgröße für eine Datei von [size] Byte: ein Vielfaches von [dataChunk], mindestens [minBlock].
    public static func blockSize(_ size: Int64) -> Int {
        let perBlock = (size + Int64(maxBlocks) - 1) / Int64(maxBlocks)
        let chunk = Int64(dataChunk)
        let rounded = (perBlock + chunk - 1) / chunk * chunk
        return Int(max(Int64(minBlock), rounded))
    }

    /// Nachrichtentypen (PairProtocol.Type der App).
    public enum Kind {
        public static let hello = 1
        public static let info = 2
        public static let offer = 3
        public static let accept = 4
        public static let ack = 5
        public static let staged = 6
        public static let list = 7
        public static let done = 8
        public static let cancel = 9
        /// Nachladen (Phase 5a): Ein eigenes Gerät bittet um Fotos und Sprachnachrichten in voller Größe zu den Nachrichten
        /// [PairMessage.ids]. Antwort OFFER (dann wie beim Koppeln: ACCEPT, Daten, am Ende DONE vom Anfragenden) oder gleich DONE,
        /// wenn nichts davon da ist ([MediaFetch], [MediaServe]).
        public static let fetch = 10
        /// Übertragung des Hauptgeräts (Phase 8): 20–26.
        public static let handoverOffer = 20
        public static let handoverQuery = 26

        public static func isHandover(_ t: Int) -> Bool { (handoverOffer...handoverQuery).contains(t) }
    }

    /// Gründe für CANCEL – und für Fehler, die nur eine Seite bemerkt.
    public enum Reason {
        public static let declined = 1
        public static let notPrimary = 2
        public static let limit = 3
        public static let revoked = 4
        public static let foreign = 5
        public static let badProof = 6
        public static let failed = 7
        public static let timeout = 8
        public static let disconnected = 9
        public static let newerVersion = 10
        public static let noSpace = 11
        public static let badList = 12
        /// Abgebrochen (Abbrechen gedrückt): Beide Seiten löschen ihren Teil.
        public static let cancelled = 13
        /// Nur noch über den Mesh-Node verbunden.
        public static let relayOnly = 14
        /// Unterbrochen (Seite verlassen): Beide Seiten behalten ihren Teil.
        public static let paused = 15
        /// ACK: Lücke im Datenstrom oder falscher Block, bitte ab hier neu senden.
        public static let gap = 100

        /// Nach diesen Gründen setzt ein neuer Versuch fort, statt neu zu beginnen.
        public static func resumable(_ reason: Int) -> Bool {
            reason == disconnected || reason == timeout || reason == relayOnly || reason == paused
        }
    }

    public static func encode(_ message: PairMessage) -> Data { message.encode() }

    public static func decode(_ bytes: Data) -> PairMessage? {
        guard !bytes.isEmpty, bytes.count <= maxMessage else { return nil }
        return try? PairMessage.decode(bytes)
    }

    /// PAIR_DATA: `u64 Offset | Bytes`.
    public static func dataFrame(offset: Int64, bytes: Data) -> Data {
        var d = Data(capacity: 8 + bytes.count)
        d.appendBigEndian(UInt64(offset))
        d.append(bytes)
        return d
    }

    public static func parseData(_ body: Data) -> (offset: Int64, bytes: Data)? {
        guard body.count >= 8, body.count <= 8 + dataChunk else { return nil }
        let b = [UInt8](body.prefix(8))
        let raw = b.reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
        guard raw <= UInt64(Int64.max) else { return nil }
        return (Int64(raw), Data(body.dropFirst(8)))
    }
}

/// Eine Steuernachricht (PairMessage der App, CBOR wie kotlinx: Felder in dieser Reihenfolge, Standardwerte fehlen); welche
/// Felder gelten, hängt von [t] ab.
public struct PairMessage: Sendable, Equatable {
    public var t: Int
    /// HELLO: Beweis des Geheimnisses.
    public var mac: Data?
    /// HELLO: Name des Kontos. INFO/HERE: Name des neuen Geräts.
    public var name: String?
    /// INFO/HERE: Art des Geräts (DeviceKind).
    public var kind = 0
    public var proof: Data?
    public var listBody: Data?
    public var listSig: Data?
    /// OFFER: Größe der Datei. ACK: empfangen bis hierher. INFO: Teilstand. ACCEPT: ab hier senden.
    public var size: Int64 = 0
    /// CANCEL: [PairProtocol.Reason]. ACK: [PairProtocol.Reason.gap] bei einer Lücke.
    public var reason = 0
    /// HELLO/INFO: App-Version (zur Anzeige und Fehlersuche).
    public var app: String?
    /// OFFER: Kennung des Schnappschusses. INFO: die des Teilstands.
    public var sid: Data?
    /// OFFER: Zeitpunkt des Schnappschusses (ms).
    public var at: Int64 = 0
    /// OFFER: Blockgröße der Prüfsummen.
    public var block = 0
    /// OFFER: SHA-256 je Block, aneinandergehängt ([PairBlocks]).
    public var hashes: Data?
    /// OFFER: was mitkommt (beim Umzug [MoveProtocol.media]/[MoveProtocol.videos]).
    public var media = 0
    public var ids: [String]?
    public var key: Data?
    public var push: String?
    /// HELLO beim Umzug: Name des alten Handys.
    public var extra: String?
    /// Umzug: NONCE bzw. REVEAL – Zufallszahl der Seite.
    public var nonce: Data?
    /// Umzug, HELLO auf dem Weg per Zahl: Festlegung von A auf seine Zufallszahl.
    public var commit: Data?

    public init(_ t: Int, mac: Data? = nil, name: String? = nil, kind: Int = 0, size: Int64 = 0, reason: Int = 0, app: String? = nil,
                sid: Data? = nil, at: Int64 = 0, block: Int = 0, hashes: Data? = nil, media: Int = 0, extra: String? = nil,
                nonce: Data? = nil, commit: Data? = nil) {
        self.t = t
        self.mac = mac
        self.name = name
        self.kind = kind
        self.size = size
        self.reason = reason
        self.app = app
        self.sid = sid
        self.at = at
        self.block = block
        self.hashes = hashes
        self.media = media
        self.extra = extra
        self.nonce = nonce
        self.commit = commit
    }

    public static func cancel(_ reason: Int) -> PairMessage { PairMessage(PairProtocol.Kind.cancel, reason: reason) }

    func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("t")
        w.int(Int64(t))
        func bytes(_ name: String, _ value: Data?) {
            guard let value else { return }
            w.text(name)
            w.bytes(value)
        }
        func int(_ name: String, _ value: Int64) {
            guard value != 0 else { return }
            w.text(name)
            w.int(value)
        }
        bytes("mac", mac)
        w.optionalText("name", name)
        int("kind", Int64(kind))
        bytes("proof", proof)
        bytes("listBody", listBody)
        bytes("listSig", listSig)
        int("size", size)
        int("reason", Int64(reason))
        w.optionalText("app", app)
        bytes("sid", sid)
        int("at", at)
        int("block", Int64(block))
        bytes("hashes", hashes)
        int("media", Int64(media))
        if let ids {
            w.text("ids")
            w.textList(ids)
        }
        bytes("key", key)
        w.optionalText("push", push)
        w.optionalText("extra", extra)
        bytes("nonce", nonce)
        bytes("commit", commit)
        w.end()
        return w.data
    }

    static func decode(_ data: Data) throws -> PairMessage {
        let o = try KotlinxObject(data: data, context: "pair")
        var m = PairMessage(Int(try o.requiredInt64("t")))
        m.mac = try o.bytes("mac")
        m.name = try o.string("name")
        m.kind = try o.int("kind") ?? 0
        m.proof = try o.bytes("proof")
        m.listBody = try o.bytes("listBody")
        m.listSig = try o.bytes("listSig")
        m.size = try o.int64("size") ?? 0
        m.reason = try o.int("reason") ?? 0
        m.app = try o.string("app")
        m.sid = try o.bytes("sid")
        m.at = try o.int64("at") ?? 0
        m.block = try o.int("block") ?? 0
        m.hashes = try o.bytes("hashes")
        m.media = try o.int("media") ?? 0
        m.ids = try o.stringList("ids")
        m.key = try o.bytes("key")
        m.push = try o.string("push")
        m.extra = try o.string("extra")
        m.nonce = try o.bytes("nonce")
        m.commit = try o.bytes("commit")
        return m
    }
}

/// Prüfsummen einer Datei je Block (PairBlocks der App): SHA-256 über jeden Block von [blockSize] Byte, der letzte kürzer. Der
/// Empfänger prüft jeden Block, sobald er vollständig ist, und zählt nur geprüfte – so übersteht der Teilstand Abbrüche.
public struct PairBlocks: Sendable, Equatable {
    public static let hash = 32
    static let maxBlock = 64 * 1024 * 1024
    private static let buffer = 64 * 1024

    public let size: Int64
    public let blockSize: Int
    public let hashes: Data

    public var count: Int { PairBlocks.blockCount(size, blockSize) }

    func start(_ index: Int) -> Int64 { Int64(index) * Int64(blockSize) }

    func end(_ index: Int) -> Int64 { min(size, start(index) + Int64(blockSize)) }

    func indexOf(_ offset: Int64) -> Int { Int(offset / Int64(blockSize)) }

    func matches(_ index: Int, _ digest: Data) -> Bool {
        guard index >= 0, index < count else { return false }
        let from = hashes.startIndex + index * PairBlocks.hash
        return Crypto.constantTimeEquals(hashes.subdata(in: from..<from + PairBlocks.hash), digest)
    }

    /// Kennzeichen genau dieser Datei – ein Teilstand gehört nur zu derselben.
    public func fingerprint() -> Data { Crypto.sha256(hashes) }

    /// Wie viel von einem Teilstand ([length] Byte, gelesen über [read]) taugt: die Blöcke von vorn bis vor den ersten
    /// unvollständigen oder falschen.
    func verifiedPrefix(_ length: Int64, read: (Int64, Int) throws -> Data) rethrows -> Int64 {
        var index = 0
        while index < count, end(index) <= length {
            var digest = SHA256()
            var pos = start(index)
            while pos < end(index) {
                let chunk = try read(pos, Int(min(Int64(PairBlocks.buffer), end(index) - pos)))
                if chunk.isEmpty { return start(index) }
                digest.update(data: chunk)
                pos += Int64(chunk.count)
            }
            if !matches(index, Data(digest.finalize())) { return start(index) }
            index += 1
        }
        return index == count ? size : start(index)
    }

    static func blockCount(_ size: Int64, _ blockSize: Int) -> Int { Int((size + Int64(blockSize) - 1) / Int64(blockSize)) }

    /// Prüfsummen einer Datei von [size] Byte, gelesen über [read] (Offset, höchstens so viele Bytes).
    public static func of(size: Int64, blockSize: Int? = nil, read: (Int64, Int) throws -> Data) throws -> PairBlocks {
        let block = blockSize ?? PairProtocol.blockSize(size)
        precondition(size > 0 && block > 0)
        let count = blockCount(size, block)
        var hashes = Data(capacity: count * hash)
        for index in 0..<count {
            var digest = SHA256()
            var pos = Int64(index) * Int64(block)
            let end = min(size, pos + Int64(block))
            while pos < end {
                let chunk = try read(pos, Int(min(Int64(buffer), end - pos)))
                guard !chunk.isEmpty else { throw PairFailure(PairProtocol.Reason.failed) }
                digest.update(data: chunk)
                pos += Int64(chunk.count)
            }
            hashes.append(Data(digest.finalize()))
        }
        return PairBlocks(size: size, blockSize: block, hashes: hashes)
    }

    /// Aus OFFER – nil, wenn die Angaben nicht zusammenpassen.
    public static func parse(size: Int64, blockSize: Int, hashes: Data?) -> PairBlocks? {
        guard let hashes, size > 0, blockSize >= PairProtocol.dataChunk, blockSize <= maxBlock else { return nil }
        let count = blockCount(size, blockSize)
        guard count <= PairProtocol.maxBlocks, hashes.count == count * hash else { return nil }
        return PairBlocks(size: size, blockSize: blockSize, hashes: Data(hashes))
    }
}

/// Teilstand am Empfänger für INFO: Schnappschuss und ungefähr, wie viel davon schon da ist.
public struct PairPartial: Sendable, Equatable {
    public var snapshot: Data
    public var have: Int64
}

/// Angebot (OFFER) aus Sicht des Empfängers: Größe, Schnappschuss, Prüfsummen, Inhalt; [have] = davon schon geprüft da.
public struct PairOffer: Sendable, Equatable {
    public var size: Int64
    public var snapshot: Data?
    public var createdAt: Int64
    public var blocks: PairBlocks?
    /// OFFER.media (beim Umzug [MoveOptions.wire]).
    public var media: Int
    public var have: Int64 = 0

    public var remaining: Int64 { max(0, size - have) }

    /// Ein Abbruch lässt sich fortsetzen (Schnappschuss und Prüfsummen bekannt).
    public var resumable: Bool { snapshot != nil && blocks != nil }

    /// Aus OFFER; nil, wenn Größe oder Prüfsummen nicht stimmen. [maxSize]: beim Umzug größer ([MoveProtocol.maxSize]).
    public static func of(_ m: PairMessage, maxSize: Int64 = PairProtocol.maxSize) -> PairOffer? {
        guard m.size > 0, m.size <= maxSize else { return nil }
        var blocks: PairBlocks?
        if m.hashes != nil {
            guard let parsed = PairBlocks.parse(size: m.size, blockSize: m.block, hashes: m.hashes) else { return nil }
            blocks = parsed
        }
        let snapshot = m.sid.flatMap { $0.count == PairProtocol.snapshotSize && blocks != nil ? Data($0) : nil }
        return PairOffer(size: m.size, snapshot: snapshot, createdAt: m.at, blocks: blocks, media: m.media)
    }
}
