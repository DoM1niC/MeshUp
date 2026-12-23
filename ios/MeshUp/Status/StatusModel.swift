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
    /// Verfasser, deren Status in die Liste gehören: gespeicherte Kontakte und Kontakte in anderen Netzen.
    private var visible: Set<String> = []
    /// Zählt jede Aktualisierung – der Betrachter lädt daran Aufrufe und Likes nach.
    private(set) var revision = 0
    /// Eigene Videos, die gerade umgewandelt werden (0…1 je Video).
    private var uploads: [UUID: Double] = [:]
    /// „Wird gesendet … 40 %“ (StoryRepository.uploading); nil = nichts unterwegs.
    var uploading: Double? { uploads.values.min() }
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
        /// Wer in der Liste danach bzw. davor steht – dorthin läuft der Betrachter weiter (StoryLists.queueAfter/queueBefore).
        var next: [String] = []
        var past: [String] = []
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
        let authors = await m.visibleStoryAuthors()
        let list = await m.stories()
        let quiet = await m.mutedStoryAuthors()
        privacy = await m.storyPrivacy
        visible = authors
        stories = list
        muted = quiet
        revision += 1
    }

    // ---------------------------------------------------------------- Listen

    var mine: [Story] { stories.filter { $0.author == myKey } }

    /// Status der Kontakte je Verfasser, neueste zuerst.
    var others: [AuthorStories] {
        Dictionary(grouping: stories.filter { $0.author != myKey && visible.contains($0.author) }, by: \.author)
            .map { AuthorStories(author: $0.key, stories: $0.value.sorted { $0.createdAt < $1.createdAt }) }
            .sorted { $0.latest > $1.latest }
    }

    func stories(of author: String) -> [Story] { stories.filter { $0.author == author }.sorted { $0.createdAt < $1.createdAt } }

    /// Ring um das Profilbild: ein Bogen je Status, neue farbig, angesehene grau (StoryLists.rings) – nur gespeicherte Kontakte.
    /// Stummgeschaltete bekommen außerhalb der Statusliste ([list]) keinen: Er machte wieder auf sie aufmerksam.
    func ring(for author: String, list: Bool = false) -> AvatarView.StoryRing {
        let own = author == myKey
        guard own || (visible.contains(author) && (list || !muted.contains(author))) else { return .none }
        let current = stories(of: author)
        return current.isEmpty ? .none : .stories(current.map(\.viewed), own: own)
    }

    /// Verfasser zu einem Chat: der Kontakt, im Einzelchat eines Netzes das Gegenüber dort; Gruppen und Listen haben keinen.
    func author(ofChat chat: String) -> String {
        guard chat.isNetChat, let c = NetworksModel.shared.chats[chat], c.isDirect, let peer = c.peer else { return chat }
        return peer
    }

    /// Geteilter Status hier – unter seiner ID oder als „ID~Absender8“ (SharedStories.resolve); nil = nicht verfügbar.
    func shared(_ id: String) -> Story? {
        stories.first { $0.id == id } ?? stories.filter { $0.id.hasPrefix(id + "~") }.min { $0.createdAt < $1.createdAt }
    }

    /// Status zu einer Antwort: beim Verfasser selbst unter der ID, beim Antwortenden ggf. als „ID~Verfasser8“.
    func replied(_ id: String, author: String) -> Story? {
        stories.first { $0.author == author && ($0.id == id || $0.originalId == id) }
    }

    /// [among]: die Liste, aus der heraus geöffnet wird – danach geht es mit dem nächsten daraus weiter.
    func open(author: String, start: String? = nil, among: [String] = []) {
        guard !stories(of: author).isEmpty else { return }
        viewer = ViewerTarget(author: author, start: start, next: StoryLists.queueAfter(among, author), past: StoryLists.queueBefore(among, author))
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

    /// Aus dem Editor. Ein Video wird erst umgewandelt – das dauert: im Hintergrund, mit Fortschritt an „Mein Status“ ([uploading]); der
    /// Editor schließt gleich. Fotos gehen sofort hinaus, Fehler zeigt dann noch der Editor.
    func post(_ out: StoryEditorOutput) async throws {
        guard let m = messenger else { return }
        guard case .video = out.media else { return try await post(out, with: m, progress: nil) }
        let upload = UUID()
        uploads[upload] = 0
        Task {
            do {
                try await post(out, with: m) { p in
                    Task { @MainActor in if StatusModel.shared.uploads[upload] != nil { StatusModel.shared.uploads[upload] = min(1, max(0, p)) } }
                }
            } catch {
                ChatManage.shared.show(String(localized: "Status konnte nicht gesendet werden"))
            }
            uploads[upload] = nil
        }
    }

    private func post(_ out: StoryEditorOutput, with m: Messenger, progress: (@Sendable (Double) -> Void)?) async throws {
        let id = try await StoryEditorPost.post(out, with: m, progress: progress)
        // „Auch als WhatsApp-Status“ (Networks/): danach, ohne darauf zu warten.
        if out.alsoNet { Task { await NetworksModel.shared.postStory(id) } }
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

    /// Eigener, im Netz geposteter Status: über welche eigene Nummer („…2414“) – nur bei mehreren Logins des Netzes.
    func netAccount(_ id: String) async -> String? { await messenger?.netStoryAccount(id) }

    func setLiked(_ id: String, _ liked: Bool) async { await messenger?.setStoryLiked(id, liked) }

    func viewers(_ id: String) async -> [StoryViewer] { await messenger?.storyViewers(id) ?? [] }

    func reply(_ id: String, text: String) async -> Bool {
        (try? await messenger?.replyToStory(id, text: text)) != nil
    }

    func share(_ id: String, to chats: [String]) async {
        guard let result = await messenger?.shareStory(id, to: chats, text: String(localized: "Hat einen Status geteilt")) else { return }
        if !result.available {
            ChatManage.shared.show(String(localized: "Status nicht verfügbar"))
        } else if result.skipped > 0 {
            ChatManage.shared.show(result.skipped == 1 ? String(localized: "In 1 Chat nicht geteilt") : String(localized: "In \(result.skipped) Chats nicht geteilt"))
        } else {
            ChatManage.shared.show(result.sent == 1 ? String(localized: "Status geteilt") : String(localized: "In \(result.sent) Chats geteilt"))
        }
    }

    /// Noch nicht angesehene Status anderer; stummgeschaltete zählen nicht.
    var hasNew: Bool { others.contains { !$0.allViewed && !muted.contains($0.author) } }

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
