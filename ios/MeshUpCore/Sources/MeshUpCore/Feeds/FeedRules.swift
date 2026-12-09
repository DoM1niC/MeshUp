import Foundation

/// Feed (docs/feeds.md): Beiträge an alle, die einem folgen – eigenständig neben dem Chat. Hier die Regeln ohne Datenbank und
/// Netz (data/Feeds.kt der App); Ablauf und Speicherung in Messenger+Feeds bzw. Store+Feeds.
public enum FeedRules {
    public static let maxText = 2000
    /// Höchstens so viele Erwähnungen je Beitrag.
    public static let maxMentions = 20
    /// So viele eigene Beiträge bekommt ein neuer Follower nachgeliefert.
    static let catchUp = 20
    /// Höchstens so viele IDs je Löschmeldung.
    static let maxDelete = 100
    /// Höchstens so viele Fotos je Beitrag – zusammen in einem Umschlag ([imageBudget]).
    public static let maxImages = 4
    public static let imageBudget = 640 * 1024
    /// Größe eines empfangenen Fotos höchstens (FeedRepository: 700 KB je Foto).
    static let maxReceivedImage = 700 * 1024
    /// Kleines Profilbild an weitergereichten Kommentaren bzw. geteilten Beiträgen höchstens so groß.
    static let maxAuthorAvatar = 8 * 1024
    /// Länge empfangener Videos höchstens (Angabe des Absenders).
    static let maxReceivedVideoMs = 6 * 60_000
    /// Länge eines eigenen Videos höchstens (wie beim Status gekürzt).
    public static let maxVideoMs = 3 * 60_000
    /// Videos bzw. GIFs bis zu dieser Größe laden von selbst, größere beim Abspielen (FeedRepository.AUTO_DOWNLOAD_BYTES).
    static let autoDownloadBytes: Int64 = 30 * 1024 * 1024
    /// „Fotos in hoher Qualität“: Vorschau je Foto im Umschlag höchstens (Feeds.PREVIEW_LIMIT) …
    public static let previewLimit = 64 * 1024
    /// … und das Foto als Datei höchstens (Feeds.MAX_PHOTO_FILE_BYTES).
    public static let maxPhotoFileBytes: Int64 = 16 * 1024 * 1024
    /// GIF als Datei (GifMedia.MIME).
    public static let gifMime = "image/gif"
    public static let maxName = 80
    /// Fremde Beiträge werden nach so vielen Tagen vergessen (FeedPrefs.keepDays, Vorgabe).
    static let keepDays: Int64 = 90

    public static let minPollOptions = 2
    public static let maxPollOptions = 6
    public static let maxPollOption = 80
    /// Laufzeiten zur Auswahl in Tagen; 0 = ohne Ende.
    public static let pollDays = [1, 3, 7, 0]
    static let maxPollDays = 30
    /// Keine Stimme im Netz ([FeedPayload.vote] beim Zurücknehmen) bzw. gespeichert (Maske ≤ 0).
    public static let noVote = -1
    public static let noVotes = 0

    /// Reaktion ohne Angabe: das Herz.
    public static let defaultReaction = "❤️"
    static let maxReactionLength = 16
    static let maxReactionKinds = 24
    static let minTime: Int64 = 1_577_836_800_000
    static let dayMs: Int64 = 24 * 3_600_000
    public static let sharePrefix = "https://meshup.3xd.eu/p/"

    /// Vorsilbe der Feed-Umschläge, die niemanden wecken (Feeds.QUIET_PREFIX).
    static func envelopeTag(_ postId: String) -> String { "feed:" + postId }
    /// Kennung für das, was beim Empfänger einen Hinweis auslöst (Reaktion, Kommentar, Erwähnung, Folgen) – weckt wie eine Nachricht.
    static func noticeTag(_ postId: String) -> String { "feednote:" + postId }

    public static func validId(_ id: String) -> Bool { id.range(of: #"^[A-Za-z0-9-]{1,64}$"#, options: .regularExpression) != nil }
    public static func validKey(_ key: String) -> Bool { key.range(of: #"^[0-9a-f]{64}$"#, options: .regularExpression) != nil }

    /// Größe, die ein Foto höchstens haben darf, wenn [count] Fotos in den Beitrag sollen.
    public static func imageLimit(_ count: Int) -> Int { imageBudget / min(max(count, 1), maxImages) }

    // MARK: Videos und Fotos als Dateien

    /// Angebot eines Videos bzw. GIFs am Beitrag (video/…, die GIF-Datei oder ein stummer Clip als GIF) – dann gibt es keine Fotos.
    public static func isVideoOffer(_ offer: FileOffer) -> Bool { offer.mime.hasPrefix("video/") || offer.mime == gifMime || offer.gif }

    /// GIF: läuft stumm in Schleife.
    public static func isGif(_ offer: FileOffer) -> Bool { offer.mime == gifMime || offer.gif }

    /// Fotos in hoher Qualität (Feeds.photoOffersFit): genau ein Angebot je Foto, höchstens [maxImages], jedes ein Bild bis
    /// [maxPhotoFileBytes], keine ID doppelt – sonst bleiben die Fotos aus dem Umschlag alles.
    public static func photoOffersFit(_ offers: [FileOffer], images: Int) -> Bool {
        !offers.isEmpty && offers.count == images && images <= maxImages
            && offers.allSatisfy { $0.mime.hasPrefix("image/") && (1...maxPhotoFileBytes).contains($0.size) }
            && Set(offers.map(\.fileId)).count == offers.count
    }

    // MARK: Umfragen

    /// Maske aus den gewählten Antworten (Nummern ab 0); was nicht passt, fällt weg.
    public static func maskOf(_ options: [Int]) -> Int {
        options.filter { (0..<maxPollOptions).contains($0) }.reduce(0) { $0 | (1 << $1) }
    }

    /// Die gewählten Antworten einer gespeicherten Stimme, aufsteigend; leer = keine.
    public static func chosen(_ mask: Int) -> [Int] {
        mask <= 0 ? [] : (0..<maxPollOptions).filter { mask & (1 << $0) != 0 }
    }

    /// Stimme nach einem Tipp auf Antwort [index]: Einfachauswahl wechselt bzw. nimmt zurück, Mehrfachauswahl schaltet um.
    public static func toggle(_ mask: Int, index: Int, multi: Bool) -> Int {
        let bit = 1 << index
        let now = max(mask, 0)
        return multi ? now ^ bit : (now == bit ? noVotes : bit)
    }

    /// Stimme aus dem Netz als Maske – nil, wenn sie nicht zur Umfrage mit [count] Antworten passt.
    public static func voteMask(option: Int, options: [Int], multi: Bool, count: Int) -> Int? {
        guard count > 0 else { return nil }
        let picked = multi && !options.isEmpty ? options : (option != noVote ? [option] : [])
        if picked.contains(where: { !(0..<count).contains($0) }) || Set(picked).count != picked.count { return nil }
        if !multi && (options.count > 1 || options.count == 1 && options[0] != option) { return nil }
        return maskOf(picked)
    }

    /// Umfrage aus dem Editor: Antworten getrimmt (Zeilenumbrüche werden Leerzeichen), leere fallen weg, je höchstens
    /// [maxPollOption] Zeichen. nil, wenn danach nicht 2 bis 6 bleiben. [days] = Laufzeit ab [now] (0 = ohne Ende).
    public static func newPoll(_ options: [String], days: Int, now: Int64, multi: Bool = false) -> FeedPoll? {
        let clean = options.map { o -> String in
            let flat = o.replacingOccurrences(of: "\n", with: " ").replacingOccurrences(of: "\r", with: " ").kotlinTrimmed
            return ProfileRules.prefixUTF16(flat, maxPollOption).kotlinTrimmed
        }.filter { !$0.isEmpty }
        guard (minPollOptions...maxPollOptions).contains(clean.count) else { return nil }
        return FeedPoll(options: clean, endsAt: days > 0 ? now + Int64(min(days, maxPollDays)) * dayMs : 0, multi: multi)
    }

    /// Empfangene Umfrage: nur unverändert brauchbar oder gar nicht – die Signatur gilt für genau diese Antworten.
    public static func validPoll(_ raw: FeedPoll?) -> FeedPoll? {
        guard var p = raw, (minPollOptions...maxPollOptions).contains(p.options.count), p.endsAt >= 0 else { return nil }
        let fine = p.options.allSatisfy {
            !$0.kotlinTrimmed.isEmpty && $0.utf16.count <= maxPollOption && $0 == $0.kotlinTrimmed && !$0.contains("\n") && !$0.contains("\r")
        }
        guard fine else { return nil }
        if p.closedAt < 0 { p.closedAt = 0 }
        return p
    }

    /// Ist die Umfrage zu Ende? Abgelaufen ([endsAt], 0 = ohne Ende) oder vorzeitig beendet ([closedAt] > 0).
    public static func pollEnded(endsAt: Int64, now: Int64, closedAt: Int64 = 0) -> Bool {
        closedAt > 0 || (endsAt >= 1 && endsAt <= now)
    }

    /// Nimmt der Verfasser eine Stimme an? Nur solange die Umfrage mit [options] Antworten läuft.
    public static func acceptVote(options: Int, endsAt: Int64, now: Int64, closedAt: Int64 = 0) -> Bool {
        options > 0 && !pollEnded(endsAt: endsAt, now: now, closedAt: closedAt)
    }

    /// Stimmen je Antwort aus den einzelnen Stimmen (Masken).
    public static func tally(options: Int, votes: [Int]) -> [Int] {
        var counts = [Int](repeating: 0, count: max(options, 0))
        for v in votes { for i in chosen(v) where i < counts.count { counts[i] += 1 } }
        return counts
    }

    /// Stand nach dem Wechsel meiner Stimme von [old] auf [new] – bis der Verfasser neu zählt.
    public static func switchVote(_ counts: [Int], old: Int, new: Int) -> [Int] {
        let before = Set(chosen(old)), after = Set(chosen(new))
        return counts.enumerated().map { i, c in max(c - (before.contains(i) ? 1 : 0) + (after.contains(i) ? 1 : 0), 0) }
    }

    public static func switchVoters(_ voters: Int, old: Int, new: Int) -> Int {
        max(voters - (old > 0 ? 1 : 0) + (new > 0 ? 1 : 0), 0)
    }

    /// Wie viele abgestimmt haben: Einfachauswahl = Summe; Mehrfachauswahl = genannte Zahl, mindestens die meistgewählte Antwort.
    public static func voters(_ counts: [Int], voters: Int, multi: Bool) -> Int {
        multi ? max(voters, counts.max() ?? 0) : counts.reduce(0, +)
    }

    /// Anteil der Antwort [index] (0…1) an [total].
    public static func share(_ counts: [Int], index: Int, total: Int? = nil) -> Double {
        let t = total ?? counts.reduce(0, +)
        guard t > 0, index >= 0, index < counts.count else { return 0 }
        return min(max(Double(counts[index]) / Double(t), 0), 1)
    }

    // MARK: Reaktionen

    /// Brauchbares Emoji einer Reaktion ([raw] nil bzw. Unsinn = Herz): kurz, ohne Leerraum, Buchstaben, Ziffern und „=“.
    public static func reaction(_ raw: String?) -> String {
        guard let t = raw?.kotlinTrimmed, !t.isEmpty, t.utf16.count <= maxReactionLength else { return defaultReaction }
        let bad = t.unicodeScalars.contains { s in
            s.properties.isWhitespace || CharacterSet.letters.contains(s) || CharacterSet.decimalDigits.contains(s) || s == "="
        }
        return bad ? defaultReaction : t
    }

    /// Reaktionen je Emoji, häufigste zuerst, höchstens 24 Arten (FeedStats.reactions).
    static func topReactions(_ counts: [String: Int]) -> [FeedStats.Reaction] {
        counts.filter { $0.value > 0 }.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }
            .prefix(maxReactionKinds).map { FeedStats.Reaction(emoji: $0.key, count: $0.value) }
    }

    /// Stand nach meinem Wechsel von [old] auf [new] (nil = keine Reaktion) – bis der Verfasser neu zählt.
    public static func switchReaction(_ stored: [FeedStats.Reaction], old: String?, new: String?) -> [FeedStats.Reaction] {
        var list = stored
        func add(_ emoji: String, _ d: Int) {
            if let i = list.firstIndex(where: { $0.emoji == emoji }) { list[i].count += d } else { list.append(.init(emoji: emoji, count: d)) }
        }
        if let old { add(old, -1) }
        if let new { add(new, 1) }
        return list.filter { $0.count > 0 }
    }

    // MARK: Hashtags

    private static let tagPattern = try! NSRegularExpression(pattern: #"(?<![\p{L}\p{N}_#])#([\p{L}\p{N}_]{2,50})"#)

    /// Stellen der Hashtags in [text]: Bereich samt „#“ und das Tag klein geschrieben, ohne „#“.
    public static func tagRanges(_ text: String) -> [(range: Range<String.Index>, tag: String)] {
        let ns = text as NSString
        return tagPattern.matches(in: text, range: NSRange(location: 0, length: ns.length)).compactMap { m in
            guard let r = Range(m.range, in: text), let t = Range(m.range(at: 1), in: text) else { return nil }
            return (r, text[t].lowercased())
        }
    }

    /// Hashtags in [text], klein geschrieben, je einmal, in der Reihenfolge des Texts.
    public static func tags(_ text: String?) -> [String] {
        guard let text else { return [] }
        var seen = Set<String>()
        return tagRanges(text).map(\.tag).filter { seen.insert($0).inserted }
    }

    /// Die häufigsten Hashtags über [texts] (je Beitrag einmal), häufigste zuerst.
    public static func topTags(_ texts: [String?], limit: Int) -> [String] {
        var counts: [String: Int] = [:]
        for t in texts { for tag in tags(t) { counts[tag, default: 0] += 1 } }
        return counts.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(limit).map(\.key)
    }

    /// Hashtags für die Datenbank: „ a b “ mit Leerzeichen außen (LIKE ‘% a %’); nil = keine.
    static func encodeTags(_ tags: [String]) -> String? { tags.isEmpty ? nil : " " + tags.joined(separator: " ") + " " }

    /// Suchmuster für LIKE: Sonderzeichen entschärft (ESCAPE '\\').
    static func likePattern(_ query: String) -> String {
        "%" + query.kotlinTrimmed.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "%", with: "\\%")
            .replacingOccurrences(of: "_", with: "\\_") + "%"
    }

    // MARK: Empfang

    public static func cleanText(_ text: String?) -> String? {
        guard let text else { return nil }
        let t = ProfileRules.prefixUTF16(text.kotlinTrimmed, maxText)
        return t.kotlinTrimmed.isEmpty ? nil : t
    }

    /// Zeit eines empfangenen Beitrags: die Uhr des Verfassers, aber nie in der Zukunft und nie vor 2020.
    public static func clampTime(_ sentAt: Int64, now: Int64) -> Int64 { sentAt >= minTime && sentAt <= now ? sentAt : now }

    /// Linkvorschau geprüft wie an Nachrichten und Status.
    static func link(_ raw: LinkPreview?, text: String?) -> LinkPreview? { StoryRules.link(raw, text: text) }

    /// Wie ein empfangener Beitrag einzuordnen ist.
    public enum Incoming: Equatable, Sendable {
        /// Beitrag, geteilter Beitrag oder Kommentar von jemandem, dem ich folge.
        case followed
        /// Kommentar unter einem meiner Beiträge – von wem auch immer (nicht blockiert); wird weitergereicht.
        case commentOnMine
        /// Kommentar eines Dritten, weitergereicht vom Verfasser des kommentierten Beitrags, dem ich folge.
        case relayed
        /// Nicht für mich bestimmt bzw. nicht erlaubt.
        case drop
    }

    /// Einordnung von [p] von [sender]. [following]: folge ich [sender]? (Auch „angefragt“ zählt.) [me] = mein Konto.
    public static func classify(_ p: FeedPost, sender: String, me: String, following: Bool) -> Incoming {
        if !validId(p.id) || sender == me { return .drop }
        if let r = p.reply, !validKey(r.author) || !validId(r.id) { return .drop }
        if let b = p.boost, p.reply != nil || !validKey(b.author) || !validId(b.id) { return .drop }
        if let q = p.quote, p.reply == nil || !validKey(q.author) || !validId(q.id) { return .drop }
        if let relayedFor = p.author {
            if !validKey(relayedFor.key) || relayedFor.key == sender || relayedFor.key == me { return .drop }
            if p.reply == nil || p.reply?.author != sender || p.boost != nil { return .drop }
            return following ? .relayed : .drop
        }
        if !hasContent(p) { return .drop }
        if p.reply?.author == me { return .commentOnMine }
        return following ? .followed : .drop
    }

    /// Hat der Beitrag etwas zu zeigen? Ein geteilter braucht den Inhalt des Originals, sonst Text, Bild oder Video.
    public static func hasContent(_ p: FeedPost) -> Bool {
        if let b = p.boost { return !(b.text ?? "").kotlinTrimmed.isEmpty || b.image != nil || b.file != nil }
        return !(p.text ?? "").kotlinTrimmed.isEmpty || p.image != nil || p.file != nil
    }

    /// Die spätere Änderung gewinnt.
    public static func newer(_ at: Int64, than knownAt: Int64) -> Bool { at > 0 && at > knownAt }

    /// Zeitpunkt der nächsten eigenen Änderung: jetzt, aber immer nach der letzten.
    public static func nextAt(last: Int64, now: Int64) -> Int64 { max(now, last + 1) }

    // MARK: Teilen in den Chat

    public static func shareUrl(author: String, id: String) -> String { sharePrefix + author + "/" + id }

    /// Der Beitrag hinter einem geteilten Link oder nil.
    public static func parseShareUrl(_ url: String) -> FeedRef? {
        guard url.hasPrefix(sharePrefix) else { return nil }
        var rest = String(url.dropFirst(sharePrefix.count))
        if let i = rest.firstIndex(of: "?") { rest = String(rest[..<i]) }
        if let i = rest.firstIndex(of: "#") { rest = String(rest[..<i]) }
        let parts = rest.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 2, validKey(parts[0]), validId(parts[1]) else { return nil }
        return FeedRef(author: parts[0], id: parts[1])
    }
}

extension String {
    /// Wie Kotlins trim(): entfernt Zeichen ≤ U+0020 sowie Unicode-Leerraum an beiden Enden.
    var kotlinTrimmed: String { trimmingCharacters(in: .whitespacesAndNewlines.union(.controlCharacters)) }
}
