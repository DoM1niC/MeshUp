import AppIntents
import MeshUpCore

/// Ein Chat für App Intents – Auswahl im Chat-Widget, „Chat öffnen“ und „Nachricht senden“ in Kurzbefehlen und Siri. Gelesen
/// aus dem Schnappschuss, den die App für die Widgets schreibt (WidgetSnapshot): keine Datenbank, gleich in App und Widget.
/// Die Datei gehört zu App und Widget-Erweiterung.
struct ChatEntity: AppEntity, Identifiable, Sendable {
    static let typeDisplayRepresentation = TypeDisplayRepresentation(name: "Chat")
    static let defaultQuery = ChatEntityQuery()

    let id: String
    let title: String
    let group: Bool

    init(id: String, title: String, group: Bool) {
        self.id = id
        self.title = title
        self.group = group
    }

    init(_ chat: WidgetSnapshot.Chat) {
        self.init(id: chat.id, title: chat.title, group: chat.group)
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(title)", subtitle: group ? "Gruppe" : nil, image: .init(systemName: group ? "person.3.fill" : "person.crop.circle"))
    }
}

struct ChatEntityQuery: EntityStringQuery {
    init() {}

    private var chats: [WidgetSnapshot.Chat] { (WidgetSnapshot.load() ?? .empty).chats }

    func entities(for identifiers: [ChatEntity.ID]) async throws -> [ChatEntity] {
        let all = chats
        return identifiers.compactMap { id in all.first { $0.id == id }.map(ChatEntity.init) }
    }

    func entities(matching string: String) async throws -> [ChatEntity] {
        let q = string.trimmingCharacters(in: .whitespaces)
        return chats.filter { q.isEmpty || $0.title.localizedCaseInsensitiveContains(q) }.map(ChatEntity.init)
    }

    func suggestedEntities() async throws -> [ChatEntity] {
        chats.map(ChatEntity.init)
    }
}

/// Links in die App (Widgets, Kurzbefehle): meshup://chat?id=…, meshup://new-chat, meshup://new-status, meshup://open.
enum AppLinkURL {
    static func chat(_ id: String) -> URL {
        var c = URLComponents()
        c.scheme = "meshup"
        c.host = "chat"
        c.queryItems = [URLQueryItem(name: "id", value: id)]
        return c.url ?? open
    }

    static let open = URL(string: "meshup://open")!
    static let newChat = URL(string: "meshup://new-chat")!
    static let newStatus = URL(string: "meshup://new-status")!
}
