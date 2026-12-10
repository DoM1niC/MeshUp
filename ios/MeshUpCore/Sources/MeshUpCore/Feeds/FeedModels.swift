import Foundation

/// Was dieses Gerät über den Feed eines Kontos weiß (FeedPersonEntity der App): folge ich ihm, folgt er mir, hat er gefragt.
public struct FeedPerson: Sendable, Equatable, Identifiable {
    public enum Following: Int, Sendable {
        case none = 0
        /// Folgen angefragt – noch nicht bestätigt (nachgelieferte Beiträge kommen trotzdem an).
        case requested = 1
        case following = 2
    }

    public var key: String
    public var following: Following = .none
    public var followingAt: Int64 = 0
    public var follower = false
    public var followerAt: Int64 = 0
    /// In der eigenen Zeitleiste ausgeblendet (nur auf diesem Gerät).
    public var muted = false
    /// Offene Folge-Anfrage (Folgen nur nach Bestätigung); 0 = keine.
    public var requestAt: Int64 = 0
    /// Name und kleines Profilbild für Konten, die hier kein Kontakt sind (von dem, der weiterreicht bzw. teilt).
    public var name: String?
    public var avatar: Data?

    public var id: String { key }

    public init(key: String) { self.key = key }
}

/// Wer mir folgen darf (Einstellung „Folgen“ der App).
public enum FeedFollowPolicy: Int, Sendable, CaseIterable {
    case everyone = 0
    case contacts = 1
    case approve = 2
}

/// Ein Beitrag für die Oberfläche: Inhalt, Verfasser, Zahlen und der eigene Stand.
public struct FeedItem: Sendable, Equatable, Identifiable {
    public var author: String
    public var postId: String
    public var authorName: String
    public var at: Int64
    public var mine: Bool
    /// Text (bei einem geteilten Beitrag der des Originals).
    public var text: String?
    /// Geteilt: eigener Satz dazu, Original (Verfasser, Name, ID, Zeit).
    public var comment: String?
    public var boost: Boosted?
    public var reply: FeedRef?
    public var quote: FeedRef?
    /// Verfasser des Kommentars, auf den dieser antwortet (Name).
    public var quoteName: String?
    public var imageCount: Int
    public var width: Int
    public var height: Int
    public var link: LinkPreview?
    /// Video bzw. GIF als Manifest: Vorschaubild, Maße und Dauer.
    public var video: FileOffer?
    /// Die Datei dazu (Messenger.feedFileProgress/feedFileURL); nil = nicht angenommen – dann bleibt das Vorschaubild.
    public var videoFile: String?
    /// GIF: läuft stumm in Schleife.
    public var gif: Bool
    /// Fotos in hoher Qualität: je Foto die Datei (Reihenfolge der Fotos); leer = nur die Fotos aus dem Umschlag.
    public var photoFiles: [String]
    public var poll: FeedPoll?
    public var pollCounts: [Int]
    public var pollVoters: Int
    public var myVote: Int
    public var pollEnded: Bool
    public var likes: Int
    public var replies: Int
    public var reactions: [FeedStats.Reaction]
    public var myReaction: String?
    public var edited: Bool
    public var mentions: [Mention]
    /// Signatur des Verfassers liegt vor und stimmt (nur dann lässt sich teilen).
    public var signed: Bool
    /// Weitergereicht von (Verfasser des kommentierten Beitrags).
    public var via: String?
    /// Teilen geht bei fremden, signierten Beiträgen (mit Video bzw. Fotos in hoher Qualität erst, wenn sie hier ganz liegen).
    public var canBoost: Bool

    public struct Boosted: Sendable, Equatable {
        public var author: String
        public var name: String
        public var id: String
        public var sentAt: Int64
    }

    public var id: String { author + "/" + postId }
    /// Beitrag, dem Reaktionen und Kommentare gelten (bei einem geteilten das Original).
    public var target: FeedRef { boost.map { FeedRef(author: $0.author, id: $0.id) } ?? FeedRef(author: author, id: postId) }
    public var ref: FeedRef { FeedRef(author: author, id: postId) }
    public var isComment: Bool { reply != nil }
}

/// Wer reagiert hat (nur am eigenen Beitrag bekannt).
public struct FeedLiker: Sendable, Equatable, Identifiable {
    public var key: String
    public var name: String
    public var emoji: String
    public var at: Int64
    public var id: String { key }
}
