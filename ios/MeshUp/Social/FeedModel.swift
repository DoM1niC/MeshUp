import MeshUpCore
import Observation
import UIKit

/// Feed für die Oberfläche (FeedViewModel der App): Zeitleiste, Leute, Einstellung „Wer darf mir folgen“ und die Zahl neuer
/// Beiträge. Lädt nach, wenn der Kern den Feed meldet (AppModel → [changed]); die Aktionen gehen an den Kern
/// (Feeds/Messenger+Feeds.swift).
@MainActor
@Observable
final class FeedModel {
    static let shared = FeedModel()

    private(set) var items: [FeedItem] = []
    private(set) var people: [FeedPerson] = []
    private(set) var policy: FeedFollowPolicy = .everyone
    /// Welche Hinweise als Benachrichtigung kommen (Feed-Einstellungen).
    private(set) var notify = FeedNotifySettings()
    /// Medien: Fotos in hoher Qualität, Videos automatisch abspielen (Feed-Einstellungen).
    private(set) var media = FeedMediaSettings()
    /// Kontakten automatisch folgen, wie lange Beiträge anderer bleiben (Feed-Einstellungen).
    private(set) var prefs = FeedPrefs()
    private(set) var newCount = 0
    /// Geplante Beiträge, der nächste zuerst (Liste „Geplant“).
    private(set) var scheduled: [FeedScheduledPost] = []
    private(set) var tags: [String] = []
    /// Anzeigenamen der Leute im Feed (Kontakt bzw. mitgeschickter Name).
    private(set) var names: [String: String] = [:]
    /// Gespeicherte Kontakte – an ihnen bietet ein Beitrag „Profil öffnen“ an.
    private(set) var contacts: Set<String> = []
    /// Navigation im Reiter (Beitrag, Profil, Personen, Hashtag).
    var path: [FeedRoute] = []
    /// Aus einer Benachrichtigung geöffnet: zu diesem Kommentar rollen, sobald er da ist (Navigator.feedJump der App).
    var jump: FeedJump?
    /// Status oder Feed oben im Reiter „Aktuelles“ (eine Benachrichtigung wählt den Feed).
    var section: UpdatesSection = .status
    /// Zählt jedes Nachladen – offene Detailansichten laden daran neu (Kommentare, Profil).
    private(set) var revision = 0

    /// Fotos je Beitrag („Verfasser/ID“), einmal dekodiert.
    private var images: [String: [UIImage]] = [:]

    private var messenger: Messenger? { AppModel.shared.messenger }
    var myKey: String { AppModel.shared.myKey }

    /// Meldung aus dem Kern: nur Feed-Ereignisse und „alles“ laden den Feed neu.
    /// [chats]: nur diese haben sich geändert; nil = alles.
    func changed(_ chats: Set<String>?) async {
        if chats?.contains(Messenger.feedEventChat) ?? true { await refresh() }
    }

    func refresh() async {
        guard let m = messenger else { return }
        items = await m.feedTimeline()
        people = await m.feedPeople()
        var named = [String: String]()
        for p in people { named[p.key] = await m.feedName(p.key) }
        names = named
        contacts = Set(await m.contacts().filter(\.saved).map(\.key))
        policy = await m.feedFollowPolicy
        notify = await m.feedNotifySettings
        media = await m.feedMediaSettings
        prefs = await m.feedPrefs
        newCount = await m.newFeedCount()
        scheduled = await m.scheduledFeedPosts()
        tags = await m.feedTopTags()
        revision += 1
        let alive = Set(items.map(\.id))
        images = images.filter { alive.contains($0.key) }
    }

    // ---------------------------------------------------------------- Leute

    var requests: [FeedPerson] { people.filter { $0.requestAt > 0 }.sorted { $0.requestAt > $1.requestAt } }
    var following: [FeedPerson] { people.filter { $0.following != .none } }
    var followers: [FeedPerson] { people.filter(\.follower) }

    func person(_ key: String) -> FeedPerson? { people.first { $0.key == key } }

    func name(_ key: String) -> String { names[key] ?? String(key.prefix(8)) }

    func loadName(_ key: String) async -> String { await messenger?.feedName(key) ?? name(key) }

    func follow(_ key: String) async { await messenger?.follow(key) }
    func unfollow(_ key: String) async { await messenger?.unfollow(key) }
    func removeFollower(_ key: String) async { await messenger?.removeFollower(key) }
    func answer(_ key: String, accept: Bool) async { await messenger?.answerFollowRequest(key, accept: accept) }
    func setMuted(_ key: String, _ muted: Bool) async {
        await messenger?.setFeedMuted(key, muted)
        if muted { ChatManage.shared.show(String(localized: "Beiträge im Feed ausgeblendet")) }
    }
    func setPolicy(_ policy: FeedFollowPolicy) async { await messenger?.setFeedFollowPolicy(policy) }
    func setNotify(_ notify: FeedNotifySettings) async { await messenger?.setFeedNotifySettings(notify) }
    func setMedia(_ media: FeedMediaSettings) async { await messenger?.setFeedMediaSettings(media) }
    func setPrefs(_ prefs: FeedPrefs) async { await messenger?.setFeedPrefs(prefs) }
    /// Aus dem Feed blockieren: als Kontakt blockiert, seine Beiträge verschwinden hier.
    func block(_ key: String) async { await messenger?.blockFeedAuthor(key) }

    /// Gespeicherte Kontakte, denen ich noch nicht folge – zum Folgen aus der Leute-Liste.
    func unfollowedContacts() async -> [Contact] {
        guard let m = messenger else { return [] }
        let followed = Set(following.map(\.key))
        return await m.contacts().filter { $0.saved && !$0.blocked && !followed.contains($0.key) && $0.key != myKey }
            .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    /// „Folge mir“-Link: die eigene Kontaktkarte mit f=1.
    var followLink: String? {
        guard var card = AppModel.shared.card else { return nil }
        card.follow = true
        return card.toUri()
    }

    // ---------------------------------------------------------------- Lesen

    func markSeen() async {
        guard newCount > 0 else { return }
        await messenger?.markFeedSeen()
    }

    func item(_ ref: FeedRef) async -> FeedItem? { await messenger?.feedItem(ref) }
    func comments(_ ref: FeedRef) async -> [FeedItem] { await messenger?.feedComments(ref) ?? [] }
    func posts(of key: String) async -> [FeedItem] { await messenger?.feedPosts(of: key) ?? [] }
    func search(_ query: String) async -> [FeedItem] { await messenger?.searchFeed(query) ?? [] }
    func likers(_ id: String) async -> [FeedLiker] { await messenger?.feedLikers(id) ?? [] }
    func voters(_ id: String) async -> [FeedVoter] { await messenger?.feedVoters(id) ?? [] }

    /// Angefangener neuer Beitrag (nur Text).
    func draft() async -> String { await messenger?.feedDraft() ?? "" }
    func saveDraft(_ text: String) async { await messenger?.saveFeedDraft(text) }

    /// „In Chat teilen“ (shareMessage der App): je Chat eine Nachricht mit dem Link und der Karte (Verfasser, Text, Bild klein –
    /// das erste Foto, sonst das Vorschaubild des Videos bzw. das Linkbild). false = ging bei mindestens einem Chat nicht.
    func share(_ item: FeedItem, to chats: [String]) async -> Bool {
        guard let m = messenger else { return false }
        let picture = item.imageCount > 0 ? await images(item).first : (item.video?.thumbnail ?? item.link?.image).flatMap(UIImage.init(data:))
        let image = picture.flatMap(LinkPreviews.small)
        let message = FeedRules.share(item, image: image)
        var ok = true
        for chat in chats {
            do { _ = try await m.send(OutgoingMessage(text: message.text, link: message.link), to: chat) } catch { ok = false }
        }
        return ok
    }

    // ---------------------------------------------------------------- Speicher

    func storage() async -> FeedUsage { await messenger?.feedStorage() ?? FeedUsage() }
    func deleteForeignMedia() async -> Int { await messenger?.deleteForeignFeedMedia() ?? 0 }

    /// Fotos eines Beitrags (geteilt: die des Originals), dekodiert und gemerkt.
    func images(_ item: FeedItem) async -> [UIImage] {
        if let cached = images[item.id] { return cached }
        guard let m = messenger else { return [] }
        let data = await m.feedImages(item.ref)
        let decoded = await Task.detached { data.compactMap { UIImage(data: $0) } }.value
        images[item.id] = decoded
        return decoded
    }

    // ---------------------------------------------------------------- Schreiben

    /// Neuer Beitrag bzw. Kommentar. Fotos werden für den Umschlag verkleinert (zusammen höchstens FeedRules.imageBudget); mit
    /// „Fotos in hoher Qualität“ reist im Umschlag je Foto nur eine Vorschau, das Foto selbst als Datei (FeedMedia.highQuality).
    func post(text: String, photos: [Data] = [], poll: FeedPoll? = nil, reply: FeedRef? = nil, quote: FeedRef? = nil, mentions: [Mention] = []) async -> Bool {
        guard let m = messenger else { return false }
        let picked = Array(photos.prefix(FeedRules.maxImages))
        guard let prepared = await preparePhotos(picked) else { return false }
        defer { FeedMedia.remove(prepared.files.map(\.url)) }
        // Linkvorschau wie im Chat (LinkPreviews), nur an Beiträgen ohne Fotos.
        let link = picked.isEmpty && reply == nil ? await LinkPreviews.fetch(for: text) : nil
        do {
            try await m.postToFeed(text: text, images: prepared.images, link: link, reply: reply, quote: quote, mentions: mentions, poll: poll,
                                   photos: prepared.files)
            return true
        } catch {
            return false
        }
    }

    /// Fotos für einen Beitrag: verkleinert für den Umschlag, mit „Fotos in hoher Qualität“ nur als Vorschau und dazu je Foto die
    /// Datei (temporär – wer sie bekommt, räumt sie weg). nil, wenn eins nicht taugt.
    private func preparePhotos(_ picked: [Data]) async -> (images: [(data: Data, width: Int, height: Int)], files: [FileDraft])? {
        let hq = media.hqPhotos && !picked.isEmpty
        let limit = hq ? FeedRules.previewLimit : FeedRules.imageLimit(picked.count)
        let encoded = await Task.detached { picked.compactMap { FeedPhotos.encode($0, maxBytes: limit) } }.value
        guard encoded.count == picked.count else { return nil }
        let files = hq ? await Task.detached { FeedMedia.highQuality(picked) }.value : []
        guard !hq || files.count == picked.count else { return nil }
        return (encoded.map { (data: $0.jpeg, width: $0.width, height: $0.height) }, files)
    }

    /// Neuer Beitrag mit einem Video bzw. GIF (FeedMedia.video bzw. .gif hat es vorbereitet); gepostet geht die Kopie weg (der
    /// Kern hat seine eigene), sonst bleibt sie für einen neuen Versuch.
    func postVideo(text: String, video: FileDraft, poll: FeedPoll? = nil, reply: FeedRef? = nil, quote: FeedRef? = nil,
                   mentions: [Mention] = []) async -> Bool {
        guard let m = messenger,
              (try? await m.postVideoToFeed(text: text, video: video, reply: reply, quote: quote, mentions: mentions, poll: poll)) != nil else { return false }
        FeedMedia.remove([video.url])
        return true
    }

    // ---------------------------------------------------------------- Geplante Beiträge

    /// Beitrag für [date] planen. Anders als Android werden Fotos schon jetzt vorbereitet wie beim Posten (Vorschau, Datei in
    /// voller Qualität), ein Video ist es schon; der Kern legt Kopien ab und postet zum Zeitpunkt. Die Umfrage geht als
    /// Antworten und Laufzeit mit – sie zählt ab dem Posten.
    /// [replaces]: Bearbeiten mit neuen Medien – der geplante Beitrag mit dieser ID fällt weg, sobald der neue steht. [keepVideo]:
    /// das Video ist die Kopie des geplanten Beitrags (bleibt dem Kern).
    func schedule(text: String, photos: [Data] = [], video: FileDraft? = nil, mentions: [Mention] = [], pollOptions: [String] = [], pollDays: Int = 0,
                  pollMulti: Bool = false, at date: Date, replaces: String? = nil, keepVideo: Bool = false) async -> Bool {
        guard let m = messenger else { return false }
        let picked = video != nil ? [] : Array(photos.prefix(FeedRules.maxImages))
        guard let prepared = await preparePhotos(picked) else { return false }
        defer { FeedMedia.remove(prepared.files.map(\.url)) }
        let at = Int64(date.timeIntervalSince1970 * 1000)
        guard (try? await m.scheduleFeedPost(text: text, at: at, images: prepared.images, photos: prepared.files, video: video, mentions: mentions,
                                             pollOptions: pollOptions, pollDays: pollDays, pollMulti: pollMulti, replaces: replaces)) != nil else { return false }
        if let video, !keepVideo { FeedMedia.remove([video.url]) }
        ChatManage.shared.show(String(localized: "Beitrag geplant."))
        return true
    }

    /// Geplanten Beitrag zum Bearbeiten laden (nil: gibt es nicht mehr bzw. wird gerade gepostet).
    func scheduledDraft(_ id: String) async -> FeedScheduledDraft? { await messenger?.scheduledFeedDraft(id) }

    /// Geplanten Beitrag an Ort und Stelle ändern – Fotos bzw. Video bleiben ([keepMedia]) oder fallen weg.
    func updateScheduled(_ id: String, text: String, mentions: [Mention], pollOptions: [String], pollDays: Int, pollMulti: Bool, at date: Date,
                         keepMedia: Bool) async -> Bool {
        await messenger?.updateScheduledFeedPost(id, text: text, at: Int64(date.timeIntervalSince1970 * 1000), mentions: mentions,
                                                 pollOptions: pollOptions, pollDays: pollDays, pollMulti: pollMulti, keepMedia: keepMedia) ?? false
    }

    func cancelScheduled(_ id: String) async { await messenger?.cancelScheduledFeedPost(id) }

    /// „Jetzt posten“; false = ging nicht (er bleibt in der Liste).
    func postScheduledNow(_ id: String) async -> Bool { await messenger?.postScheduledFeedNow(id) ?? false }

    // ---------------------------------------------------------------- Dateien (Video, GIF, Fotos in hoher Qualität)

    func fileProgress(_ id: String) async -> FileProgress? { await messenger?.feedFileProgress(id) }
    func fileURL(_ id: String) async -> URL? { await messenger?.feedFileURL(id) }
    func startDownload(_ id: String) async { await messenger?.startFeedDownload(id) }
    func pauseDownload(_ id: String) async { await messenger?.pauseFeedDownload(id) }

    func boost(_ item: FeedItem, comment: String?) async -> Bool { await messenger?.boostInFeed(item.ref, comment: comment) != nil }
    func delete(_ item: FeedItem) async { await messenger?.deleteFeedPost(item.postId) }
    func removeComment(_ item: FeedItem) async { await messenger?.removeFeedComment(item.ref) }
    func edit(_ item: FeedItem, text: String, mentions: [Mention] = []) async -> Bool {
        await messenger?.editFeedPost(item.postId, text: text, mentions: mentions) ?? false
    }
    func react(_ item: FeedItem, emoji: String?) async { await messenger?.reactInFeed(item.ref, emoji: emoji) }

    func vote(_ item: FeedItem, index: Int) async {
        guard let poll = item.poll else { return }
        await messenger?.voteInFeed(item.ref, mask: FeedRules.toggle(item.myVote, index: index, multi: poll.multi))
    }

    func endPoll(_ item: FeedItem) async { await messenger?.endFeedPoll(item.postId) }
}

/// Wahl oben im Reiter „Aktuelles“.
enum UpdatesSection: Hashable {
    case status, feed
}

/// Sprung in einem Beitrag; ohne [item] an den Anfang.
struct FeedJump: Equatable {
    let post: FeedRef
    let item: FeedRef?
}

/// Ziele der Navigation im Feed.
enum FeedRoute: Hashable {
    case post(FeedRef)
    case person(String)
    case people
    case tag(String)
    case settings
    case scheduled
}

/// Fotos für Feed-Beiträge: wie im Chat (PhotoEncoder), dann so lange kleiner, bis es in den Anteil des Beitrags passt
/// (FeedRules.imageLimit – bei vier Fotos je 160 KiB).
enum FeedPhotos {
    static func encode(_ data: Data, maxBytes: Int) -> PhotoEncoder.Encoded? {
        guard var encoded = PhotoEncoder.encode(data) else { return nil }
        var side = CGFloat(max(encoded.width, encoded.height))
        var quality: CGFloat = 0.75
        while encoded.jpeg.count > maxBytes {
            guard side > 320, let source = UIImage(data: encoded.jpeg) else { return nil }
            side *= 0.85
            quality = max(quality - 0.05, 0.5)
            let scale = min(1, side / max(source.size.width, source.size.height))
            let size = CGSize(width: (source.size.width * scale).rounded(), height: (source.size.height * scale).rounded())
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            let image = UIGraphicsImageRenderer(size: size, format: format).image { _ in source.draw(in: CGRect(origin: .zero, size: size)) }
            guard let jpeg = image.jpegData(compressionQuality: quality) else { return nil }
            encoded = PhotoEncoder.Encoded(jpeg: jpeg, width: Int(size.width), height: Int(size.height))
        }
        return encoded
    }
}
