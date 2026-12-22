#if DEBUG
import Foundation

/// Nur für UI-Tests (Debug): „Ada“ schickt einen Lottie-Sticker (Datei wie die App), einen animierten Sticker im Umschlag und ein Foto;
/// dazu bekommt das Telefon eigene Sticker in zwei Paketen. Ohne Netz, siehe Media/PlaybackTestPeer.swift.
extension PlaybackTestPeer {
    public struct Stickers: Sendable {
        public var lottie: Data
        public var animated: Data
        public var photo: URL
        /// Eigene Sticker: je einer in den Paketen „Tiere“ und „Zahlen“; der Lottie-Sticker kommt zu den Favoriten.
        public var own: [Data]

        public init(lottie: Data, animated: Data, photo: URL, own: [Data]) {
            self.lottie = lottie
            self.animated = animated
            self.photo = photo
            self.own = own
        }
    }

    public func run(_ s: Stickers) async throws {
        try await connect()
        for (data, name) in zip(s.own, ["Tiere", "Zahlen"]) {
            let pack = await phone.createStickerPack(name)
            _ = await phone.addMySticker(data, emoji: name == "Tiere" ? "🐱" : "🔢", favorite: false, pack: pack)
        }
        _ = await phone.addMySticker(s.lottie, emoji: "🏀", favorite: true, pack: nil)
        _ = try await peer.sendFile(FileDraft(url: s.photo, name: "Foto.png", mime: "image/png", width: 600, height: 400), to: phone.myKey)
        _ = try await peer.sendSticker(image: s.animated, emoji: "🌈", to: phone.myKey)
        let sticker = try await peer.sendSticker(s.lottie, info: StickerInfo(emoji: "🏀", packName: "Bälle", publisher: "Ada"), still: nil, to: phone.myKey)
        try await deliver()
        // Das Foto lädt sofort; der Lottie-Sticker ist eine Datei und lädt, sobald man ihn sieht.
        let file = peer.store.message(sticker, chat: phone.myKey)?.media?.file?.fileId
        for _ in 0..<600 {
            for id in phone.store.wantedIncompleteFiles() {
                guard let row = peer.store.file(id) else { continue }
                await have(id)
                for i in 0..<row.chunkCount { try await give(row, i) }
            }
            if let file, phone.store.file(file)?.complete == true { return }
            try await Task.sleep(nanoseconds: 200_000_000)
        }
    }
}
#endif
