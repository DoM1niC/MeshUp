import MeshUpCore
import Observation
import UIKit

/// Status (Stories) für die Oberfläche: laufende Status, stumm geschaltete Verfasser und der Status-Datenschutz. Lädt nach jeder
/// Änderung im Kern nach (AppModel); die Aktionen gehen an den Kern.
@MainActor
@Observable
final class StatusModel {
    static let shared = StatusModel()

    private(set) var stories: [Story] = []
    private(set) var muted: Set<String> = []
    private(set) var privacy = StoryPrivacySettings()
    /// Gerade offener Betrachter (Verfasser und erster Status) – Status-Liste, Kontaktinfo und geteilte Status öffnen ihn.
    var viewer: ViewerTarget?
    /// Gewählter Reiter der App – „Chat öffnen“ im Betrachter wechselt zu den Chats.
    var tab: AppTab = .chats

    enum AppTab: Hashable {
        case chats, status, communities, calls, nearby
    }

    struct ViewerTarget: Identifiable, Equatable {
        let author: String
        let start: String?
        var id: String { author + (start ?? "") }
    }

    /// Alle laufenden Status eines Verfassers, älteste zuerst.
    struct AuthorStories: Identifiable {
        let author: String
        let stories: [Story]
        var id: String { author }
        var latest: Int64 { stories.map(\.createdAt).max() ?? 0 }
        var allViewed: Bool { stories.allSatisfy(\.viewed) }
    }

    private var messenger: Messenger? { AppModel.shared.messenger }
    private var myKey: String { AppModel.shared.myKey }

    func refresh() async {
        guard let m = messenger else { return }
        stories = await m.stories()
        muted = await m.mutedStoryAuthors()
        privacy = await m.storyPrivacy
    }

    // ---------------------------------------------------------------- Listen

    var mine: [Story] { stories.filter { $0.author == myKey } }

    /// Status der Kontakte je Verfasser, neueste zuerst.
    var others: [AuthorStories] {
        Dictionary(grouping: stories.filter { $0.author != myKey }, by: \.author)
            .map { AuthorStories(author: $0.key, stories: $0.value.sorted { $0.createdAt < $1.createdAt }) }
            .sorted { $0.latest > $1.latest }
    }

    func stories(of author: String) -> [Story] { stories.filter { $0.author == author }.sorted { $0.createdAt < $1.createdAt } }

    /// Ring um das Profilbild: neue Status farbig, angesehene grau.
    func ring(for author: String) -> AvatarView.StoryRing {
        let list = stories.filter { $0.author == author }
        if list.isEmpty { return .none }
        if author == myKey { return .seen }
        return list.allSatisfy(\.viewed) ? .seen : .unseen
    }

    /// Geteilter Status hier – unter seiner ID oder als „ID~Absender8“ (SharedStories.resolve); nil = nicht verfügbar.
    func shared(_ id: String) -> Story? {
        stories.first { $0.id == id } ?? stories.filter { $0.id.hasPrefix(id + "~") }.min { $0.createdAt < $1.createdAt }
    }

    /// Status zu einer Antwort: beim Verfasser selbst unter der ID, beim Antwortenden ggf. als „ID~Verfasser8“.
    func replied(_ id: String, author: String) -> Story? {
        stories.first { $0.author == author && ($0.id == id || $0.originalId == id) }
    }

    func open(author: String, start: String? = nil) {
        guard !stories(of: author).isEmpty else { return }
        viewer = ViewerTarget(author: author, start: start)
    }

    // ---------------------------------------------------------------- Aktionen

    func image(_ id: String) async -> UIImage? {
        await messenger?.storyImage(id).flatMap { UIImage(data: $0) }
    }

    /// [mentions] ungekürzt zum Text – der Kern kürzt und rückt die Bereiche mit (Stories.outgoingMentions).
    func postText(_ text: String, background: Int, font: Int, textScale: Float, mentions: [Mention] = [], alsoNet: Bool = false) async throws {
        guard let m = messenger else { return }
        let link = await LinkPreviews.fetch(for: text)
        var draft = StoryDraft.text(text, background: background, font: font, textScale: textScale, link: link)
        draft.mentions = mentions
        let id = try await m.postStory(draft)
        // „Auch als WhatsApp-Status“ (Networks/): danach, ohne darauf zu warten.
        if alsoNet { Task { await NetworksModel.shared.postStory(id) } }
        await refresh()
    }

    /// Foto wie MediaFiles.encodeStory: auf Weiß, längste Seite 1600 px, JPEG ab Qualität 85, bis höchstens 350 KiB.
    func postPhoto(_ data: Data, caption: String, alsoNet: Bool = false) async throws {
        guard let m = messenger, let encoded = await Task.detached(operation: { StoryPhoto.encode(data) }).value else { return }
        let text = caption.trimmingCharacters(in: .whitespacesAndNewlines)
        let link = text.isEmpty ? nil : await LinkPreviews.fetch(for: text)
        let id = try await m.postStory(.photo(encoded.jpeg, width: encoded.width, height: encoded.height, caption: text.isEmpty ? nil : text, link: link))
        if alsoNet { Task { await NetworksModel.shared.postStory(id) } }
        await refresh()
    }

    func delete(_ id: String) async {
        await messenger?.deleteStory(id)
        await refresh()
    }

    func markViewed(_ id: String) async {
        await messenger?.markStoryViewed(id)
    }

    func liked(_ id: String) async -> Bool { await messenger?.storyLiked(id) ?? false }

    func setLiked(_ id: String, _ liked: Bool) async { await messenger?.setStoryLiked(id, liked) }

    func viewers(_ id: String) async -> [StoryViewer] { await messenger?.storyViewers(id) ?? [] }

    func reply(_ id: String, text: String) async -> Bool {
        (try? await messenger?.replyToStory(id, text: text)) != nil
    }

    func share(_ id: String, to chats: [String]) async {
        try? await messenger?.shareStory(id, to: chats, text: String(localized: "Hat einen Status geteilt"))
    }

    func setMuted(_ author: String, _ muted: Bool) async {
        await messenger?.setStoryAuthorMuted(author, muted)
        await refresh()
    }

    func setPrivacy(_ p: StoryPrivacySettings) async {
        await messenger?.setStoryPrivacy(p)
        await refresh()
    }
}

/// Foto eines Status wie MediaFiles.encodeStory: ohne Transparenz auf Weiß, längste Seite höchstens 1600 px, JPEG ab Qualität 85
/// in kleinen Schritten, bis es höchstens 350 KiB groß ist (dann notfalls kleiner).
enum StoryPhoto {
    struct Encoded: Sendable {
        let jpeg: Data
        let width: Int
        let height: Int
    }

    nonisolated static func encode(_ data: Data) -> Encoded? {
        guard let source = UIImage(data: data) else { return nil }
        var side = CGFloat(StoryRules.maxPhotoSide)
        while true {
            let scale = min(1, side / max(source.size.width, source.size.height))
            let size = CGSize(width: (source.size.width * scale).rounded(), height: (source.size.height * scale).rounded())
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.opaque = true
            let image = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(origin: .zero, size: size))
                source.draw(in: CGRect(origin: .zero, size: size))
            }
            var quality = 85
            while quality >= 40 {
                if let jpeg = image.jpegData(compressionQuality: CGFloat(quality) / 100), jpeg.count <= StoryRules.maxPhotoBytes {
                    return Encoded(jpeg: jpeg, width: Int(size.width), height: Int(size.height))
                }
                quality -= 5
            }
            guard side > 400 else { return nil }
            side *= 0.8
        }
    }
}
