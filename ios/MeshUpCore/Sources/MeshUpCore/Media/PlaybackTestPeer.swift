#if DEBUG
import Foundation

/// Nur für UI-Tests (Debug): „Ada“, ein zweiter Kern im selben Programm, schickt ein Video, Musik, ein GIF und einen Videostatus –
/// ohne Netz. Die Umschläge gehen direkt von Postfach zu Postfach, die Blöcke der Dateien kommen nach und nach: erst der Anfang und das
/// Ende, nach einer Pause der Rest. So lässt sich das Abspielen während des Ladens in der Oberfläche prüfen.
public actor PlaybackTestPeer {
    public struct Media: Sendable {
        public var movie: URL
        public var music: URL
        public var gif: URL
        public var thumbnail: Data
        public var width: Int
        public var height: Int
        public var durationMs: Int

        public init(movie: URL, music: URL, gif: URL, thumbnail: Data, width: Int, height: Int, durationMs: Int) {
            self.movie = movie
            self.music = music
            self.gif = gif
            self.thumbnail = thumbnail
            self.width = width
            self.height = height
            self.durationMs = durationMs
        }
    }

    let phone: Messenger
    let peer: Messenger

    public init(phone: Messenger) throws {
        self.phone = phone
        peer = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
    }

    /// [first] = Anteil der Blöcke, der gleich kommt; nach [pause] Sekunden der Rest, einer je [every] Sekunden.
    public func run(_ media: Media, first: Double = 0.5, pause: Double, every: Double) async throws {
        try await connect()
        _ = try await peer.sendFile(FileDraft(url: media.gif, name: "Katze.gif", mime: "image/gif", thumbnail: media.thumbnail, width: 200, height: 200), to: phone.myKey)
        _ = try await peer.sendFile(FileDraft(url: media.music, name: "Lied.wav", mime: "audio/x-wav", durationMs: media.durationMs), to: phone.myKey)
        _ = try await peer.sendFile(FileDraft(url: media.movie, name: "Film.mov", mime: "video/quicktime", thumbnail: media.thumbnail, width: media.width,
                                              height: media.height, durationMs: media.durationMs), to: phone.myKey)
        _ = try await peer.postStory(.video(media.movie, mime: "video/quicktime", width: media.width, height: media.height, durationMs: media.durationMs,
                                            thumbnail: media.thumbnail, caption: "Urlaub"))
        try await deliver()
        // Das Angebot des Videostatus wird erst nach dem Status übernommen.
        while phone.store.wantedIncompleteFiles().count < 4 { try await Task.sleep(nanoseconds: 100_000_000) }
        var rest = [(String, Int)]()
        for id in phone.store.wantedIncompleteFiles() {
            guard let row = peer.store.file(id) else { continue }
            await have(id)
            let head = max(1, Int(Double(row.chunkCount) * first))
            for i in 0..<row.chunkCount { if i < head || i == row.chunkCount - 1 { try await give(row, i) } else { rest.append((id, i)) } }
        }
        try await Task.sleep(nanoseconds: UInt64(pause * 1_000_000_000))
        for i in Set(rest.map(\.1)).sorted() {
            for (id, _) in rest.filter({ $0.1 == i }) { if let row = peer.store.file(id) { try await give(row, i) } }
            try await Task.sleep(nanoseconds: UInt64(every * 1_000_000_000))
        }
    }

    /// „Ada“ und das Telefon kennen sich.
    func connect() async throws {
        await phone.setMobileAutoDownload(Set(AutoDownload.Kind.allCases))
        await peer.setProfileName("Ada")
        try await phone.addContact(await peer.contactCard())
        try await peer.addContact(await phone.contactCard())
    }

    /// Alles, was „Ada“ geschickt hat, landet im Postfach des Telefons.
    func deliver() async throws {
        // Ohne Banner: Das läge im Test über der Oberfläche.
        phone.store.updateChatSettings(peer.myKey) { $0.mutedUntil = Int64.max / 2 }
        // Alle Umschläge, auch den mit dem Status (der ginge nie ins Postfach).
        guard let phoneKey = Data(hex: phone.myKey) else { return }
        for e in peer.store.envelopeIds(tag: EnvelopeCrypto.tagFor(phoneKey).hex, now: Store.now()).compactMap(peer.store.envelope) {
            peer.store.deleteEnvelope(e.id)
            let opened = try await phone.openFromTestPeer(e.data)
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await phone.envelopeOpened(sender: peer.myKey, payload: opened, arrival: arrival)
        }
    }

    /// „Ada“ hat Datei [id] ganz.
    func have(_ id: String) async {
        guard let bytes = Data(hex: id) else { return }
        await phone.files.frame(from: peer.myKey, type: FrameType.fileHave, body: FileFrames.packHave([(bytes, true, Data())]))
    }

    func give(_ row: Store.FileRow, _ index: Int) async throws {
        guard let id = Data(hex: row.fileId), let url = await peer.files.localURL(row.fileId) else { return }
        let input = try FileHandle(forReadingFrom: url)
        defer { try? input.close() }
        try input.seek(toOffset: UInt64(index) * UInt64(row.chunkSize))
        let plain = try input.read(upToCount: row.chunkSize) ?? Data()
        let sealed = try FileCrypto.seal(key: row.key, fileId: id, index: index, plain: plain)
        await phone.files.frame(from: peer.myKey, type: FrameType.fileChunk, body: FileFrames.packChunk(id, index: index, sealed))
    }
}

extension Messenger {
    /// Umschlag von „Ada“ öffnen (der Schlüssel bleibt im Kern).
    fileprivate func openFromTestPeer(_ data: Data) throws -> Data { try EnvelopeCrypto.open(identity, try Envelope.decode(data)).payload }
}
#endif
