import Foundation

/// Die Medienfelder einer Nachricht (Payload.Message): Sprachnachricht, Datei-Angebot, Standort, Album, „Einmal ansehen“,
/// Funkspruch, Bitte um den Live-Standort, Karten, Sticker, Sticker-Paket, eigene Emoji. MessagePayload trägt sie als ein Feld
/// ([MessagePayload.media]) und schreibt sie an ihren Stellen in der Deklarationsreihenfolge von Payload.kt:
///
///     … replyTo, [audio, audioDurationMs, waveform, file], forwarded, link, [location], expiresInMs, poll, storyId,
///     [album, viewOnce, radio, locationRequest, vcard, ics], mentions, sharedStory, [sticker], thread, replyFallback,
///     [stickerPack, emojis], communityInvite, groupInvite, tally
public struct MediaFields: Equatable, Sendable {
    /// Sprachnachricht (Opus in Ogg) im Umschlag; [audioDurationMs] > 0 auch bei langen als Datei (VoiceLimits.isVoiceFile).
    public var audio: Data?
    public var audioDurationMs = 0
    /// 64 Balken je ein Byte (VoiceWaveform).
    public var waveform: Data?
    public var file: FileOffer?
    public var location: LocationInfo?
    public var album: AlbumInfo?
    public var viewOnce: ViewOnceMedia?
    /// Aufnahme eines Funkspruchs (Funkgerät) – ältere zeigen sie als Sprachnachricht.
    public var radio = false
    public var locationRequest: LocationRequestInfo?
    /// Eine oder mehrere vCards; [MessagePayload.text] trägt die lesbare Fassung.
    public var vcard: String?
    /// iCalendar mit genau einem VEVENT.
    public var ics: String?
    public var sticker: StickerInfo?
    public var stickerPack: StickerPackShare?
    /// Eigene Emoji eines Netzes (nur vom Gateway).
    public var emojis: [CustomEmoji] = []

    public init() {}

    init(_ o: KotlinxObject) throws {
        audio = try o.bytes("audio")
        audioDurationMs = try o.int("audioDurationMs") ?? 0
        waveform = try o.bytes("waveform")
        file = try o.object("file").map(FileOffer.init)
        location = try o.object("location").map(LocationInfo.init)
        album = try o.object("album").map(AlbumInfo.init)
        viewOnce = try o.object("viewOnce").map(ViewOnceMedia.init)
        radio = try o.bool("radio") ?? false
        locationRequest = try o.object("locationRequest").map(LocationRequestInfo.init)
        vcard = try o.string("vcard")
        ics = try o.string("ics")
        sticker = try o.object("sticker").map(StickerInfo.init)
        stickerPack = try o.object("stickerPack").map(StickerPackShare.init)
        emojis = try CustomEmoji.readList(o.list("emojis"))
    }

    /// Nach replyTo: audio, audioDurationMs, waveform, file.
    func writeAudioAndFile(_ w: inout CBORWriter) {
        w.optionalIntBytes("audio", audio)
        w.optionalInt("audioDurationMs", Int64(audioDurationMs))
        w.optionalIntBytes("waveform", waveform)
        if let file {
            w.text("file")
            file.write(&w)
        }
    }

    /// Nach link: location.
    func writeLocation(_ w: inout CBORWriter) {
        guard let location else { return }
        w.text("location")
        location.write(&w)
    }

    /// Nach storyId: album, viewOnce, radio, locationRequest, vcard, ics.
    func writeAlbumToIcs(_ w: inout CBORWriter) {
        if let album {
            w.text("album")
            album.write(&w)
        }
        if let viewOnce {
            w.text("viewOnce")
            viewOnce.write(&w)
        }
        w.optionalTrue("radio", radio)
        if let locationRequest {
            w.text("locationRequest")
            locationRequest.write(&w)
        }
        w.optionalText("vcard", vcard)
        w.optionalText("ics", ics)
    }

    /// Nach sharedStory: sticker.
    func writeSticker(_ w: inout CBORWriter) {
        guard let sticker else { return }
        w.text("sticker")
        sticker.write(&w)
    }

    /// Nach replyFallback: stickerPack, emojis.
    func writeStickerPackAndEmojis(_ w: inout CBORWriter) {
        if let stickerPack {
            w.text("stickerPack")
            stickerPack.write(&w)
        }
        CustomEmoji.writeField(emojis, &w)
    }

    /// Trägt die Nachricht überhaupt ein Medium (außer einem Foto)?
    public var isEmpty: Bool { self == MediaFields() }
}

/// Bequemer Zugriff auf die Medienfelder, als stünden sie direkt in der Nachricht (wie in Payload.kt).
extension MessagePayload {
    public var audio: Data? {
        get { media.audio }
        set { media.audio = newValue }
    }
    public var audioDurationMs: Int {
        get { media.audioDurationMs }
        set { media.audioDurationMs = newValue }
    }
    public var waveform: Data? {
        get { media.waveform }
        set { media.waveform = newValue }
    }
    public var file: FileOffer? {
        get { media.file }
        set { media.file = newValue }
    }
    public var location: LocationInfo? {
        get { media.location }
        set { media.location = newValue }
    }
    public var album: AlbumInfo? {
        get { media.album }
        set { media.album = newValue }
    }
    public var viewOnce: ViewOnceMedia? {
        get { media.viewOnce }
        set { media.viewOnce = newValue }
    }
    public var radio: Bool {
        get { media.radio }
        set { media.radio = newValue }
    }
    public var locationRequest: LocationRequestInfo? {
        get { media.locationRequest }
        set { media.locationRequest = newValue }
    }
    public var vcard: String? {
        get { media.vcard }
        set { media.vcard = newValue }
    }
    public var ics: String? {
        get { media.ics }
        set { media.ics = newValue }
    }
    public var sticker: StickerInfo? {
        get { media.sticker }
        set { media.sticker = newValue }
    }
    public var stickerPack: StickerPackShare? {
        get { media.stickerPack }
        set { media.stickerPack = newValue }
    }
    public var emojis: [CustomEmoji] {
        get { media.emojis }
        set { media.emojis = newValue }
    }
}
