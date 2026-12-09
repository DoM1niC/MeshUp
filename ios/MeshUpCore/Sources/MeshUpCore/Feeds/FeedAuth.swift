import Foundation

/// Signatur des Verfassers an einem Feed-Beitrag (data/FeedAuth.kt, docs/feeds.md „Signaturen“): Wer einen Beitrag teilt oder
/// einen Kommentar weiterreicht, kann damit weder Inhalt noch Verfasser fälschen.
///
///     sig = XEdDSA(Konto, "MeshUp-feed-post/1" ‖ SHA-256(Felder))
///     Felder = Konto, ID, Zeit, Text, SHA-256 je Foto, SHA-256(Video: ID ‖ Schlüssel ‖ Block-Prüfsummen), Bezug, Bezug (Kommentar)
///              [, "poll", Antworten, Ende [, "multi"]] [, "photos", SHA-256 je Foto-Datei]
///
/// Jedes Feld mit Länge davor (Int32, fehlt es: −1), Zeiten als Int64 – beides Big Endian wie DataOutputStream.
///
/// Annahme (Mehrgeräte, wie GroupAuth): iOS signiert immer als Konto; Signaturen eines Zweitgeräts eines Android-Kontos
/// (`signer` mit Geräteliste) gelten hier nicht als nachgewiesen.
public enum FeedAuth {
    static let label = Data("MeshUp-feed-post/1".utf8)

    /// Was signiert wird – aus den Feldern, wie sie im Beitrag stehen. [author] = Konto (Hex).
    public static func message(author: String, id: String, sentAt: Int64, text: String?, images: [Data], file: FileOffer?,
                               reply: FeedRef?, quote: FeedRef?, poll: FeedPoll? = nil, photos: [FileOffer] = []) -> Data {
        var out = Data()
        func int32(_ v: Int32) { withUnsafeBytes(of: v.bigEndian) { out.append(contentsOf: $0) } }
        func int64(_ v: Int64) { withUnsafeBytes(of: v.bigEndian) { out.append(contentsOf: $0) } }
        func field(_ bytes: Data?) {
            guard let bytes else { return int32(-1) }
            int32(Int32(bytes.count))
            out.append(bytes)
        }
        func ref(_ r: FeedRef?) { field(r.map { Data("\($0.author)/\($0.id)".utf8) }) }
        field(Data(author.lowercased().utf8))
        field(Data(id.utf8))
        int64(sentAt)
        field(text.map { Data($0.utf8) })
        int32(Int32(images.count))
        for i in images { field(Crypto.sha256(i)) }
        field(file.map { Crypto.sha256($0.fileId, $0.key, $0.hashes) })
        ref(reply)
        ref(quote)
        // Erweiterungen nur, wenn es sie gibt – mit einer Marke davor; ohne sie dieselben Bytes wie vor ihrer Einführung.
        if let poll {
            field(Data("poll".utf8))
            int32(Int32(poll.options.count))
            for o in poll.options { field(Data(o.utf8)) }
            int64(poll.endsAt)
            if poll.multi { field(Data("multi".utf8)) }
        }
        if !photos.isEmpty {
            field(Data("photos".utf8))
            int32(Int32(photos.count))
            for p in photos { field(Crypto.sha256(p.fileId, p.key, p.hashes)) }
        }
        return label + Crypto.sha256(out)
    }

    /// Signatur über die signierten Felder von [p] für das Konto [author].
    static func message(author: String, of p: FeedPost) -> Data {
        message(author: author, id: p.id, sentAt: p.sentAt, text: p.text, images: p.allImages, file: p.file, reply: p.reply,
                quote: p.quote, poll: p.poll, photos: p.photos)
    }

    /// Signatur über das Original eines geteilten Beitrags.
    static func message(of b: FeedBoost) -> Data {
        message(author: b.author, id: b.id, sentAt: b.sentAt, text: b.text, images: (b.image.map { [$0] } ?? []) + b.images.map(\.bytes),
                file: b.file, reply: nil, quote: nil, poll: b.poll, photos: b.photos)
    }

    /// Signiert [message] für das Konto [author] (Hex) – nur mit dem Kontoschlüssel selbst (sonst nil).
    public static func sign(author: String, message: Data, keys: KeyPair, random: Data = Crypto.randomBytes(64)) throws -> FeedSignature? {
        guard keys.publicKey.hex == author.lowercased() else { return nil }
        return FeedSignature(sig: try XEdDSA.sign(privateKey: keys.privateKey, message: message, random: random))
    }

    /// Stimmt [auth] für das Konto [author] (Hex) über [message]? Nur Signaturen des Kontos selbst (siehe oben).
    public static func verify(author: String, auth: FeedSignature?, message: Data) -> Bool {
        guard let auth, auth.sig.count == XEdDSA.signatureSize else { return false }
        guard let account = Data(hex: author.lowercased()), account.count == 32 else { return false }
        if let signer = auth.signer, signer != account { return false }
        return XEdDSA.verify(publicKey: account, message: message, signature: auth.sig)
    }
}
