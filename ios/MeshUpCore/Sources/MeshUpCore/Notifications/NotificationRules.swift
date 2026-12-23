import Foundation

/// Kennungen, Gruppen und Markierungen der Benachrichtigungen – die IDs und Gruppen aus Notifier der App auf iOS übertragen:
/// Eine Android-ID wird zur Kennung (UNNotificationRequest.identifier), eine Android-Gruppe zum threadIdentifier. Die Kennung
/// allein reicht zum Wiederfinden nicht: Die erste Nachricht nach einem Weckruf zeigt die Notification Service Extension unter
/// der Kennung des Weckrufs – darum trägt jede Benachrichtigung ihre Bedeutung auch in userInfo ([ShownNotification]).
public enum NotificationKeys {
    // ---------------------------------------------------------------- userInfo

    public static let chatKey = "chat"
    /// Art: [messageKind] für Nachrichten (aus der Zeit vor dieser Datei, NotificationCleanup).
    public static let kindKey = "kind"
    public static let messageKind = "message"
    /// Nachricht, die die Benachrichtigung zeigt – Gelesen, Löschen und Erwähnungen gelten je Nachricht.
    public static let messageIdKey = "id"
    public static let storyKey = "story"
    public static let missedCallKey = "missedCall"
    public static let sosKey = "sos"
    /// Hinweis aus Feed bzw. Communitys (kodiert wie SocialNotice.messageId: „social:Art:Wer:Verfasser:Beitrag:Eintrag:Einladung“).
    public static let socialKey = "social"
    /// Reaktion auf eine eigene Nachricht: die Nachricht und wer reagiert hat (ReactionNotice).
    public static let reactionKey = "reaction"
    public static let reactorKey = "reactor"
    /// Bitte um den Live-Standort, die das Gegenüber abgelehnt hat (LocationDeclinedNotice).
    public static let locationDeclinedKey = "locDeclined"
    /// Ohne Namen und Text gezeigt (App-Sperre ohne Inhalt, gesperrter Chat) – muss nicht mehr verborgen werden.
    public static let concealedKey = "hidden"
    /// Weckruf des Nodes („t“: „wake“, relay/src/apns.js).
    public static let wakeKey = "t"
    public static let wakeValue = "wake"

    // ---------------------------------------------------------------- Kategorien (Knöpfe richtet die App ein, AppDelegate)

    public static let messageCategory = "message"
    /// Offene Bitte um den Live-Standort: zusätzlich „Teilen · 1 Stunde“.
    public static let locationRequestCategory = "locationRequest"
    /// Reaktion auf eine eigene Nachricht: „Gelesen“.
    public static let reactionCategory = "reaction"

    // ---------------------------------------------------------------- Gruppen (threadIdentifier)

    /// Nachrichten ohne Namen und Text (ID_HIDDEN_MESSAGES bzw. LockedNotifications der App): ein Stapel für alle Chats.
    public static let concealedThread = "~hidden"
    /// Erwähnungen im Status: eigener Stapel (GROUP_ALONE der App) – nicht im Stapel des Chats mit dem Verfasser.
    public static let storyMentionThread = "~status-mentions"
    /// Feed-Hinweise (Messenger.feedEventChat).
    public static let feedThread = Messenger.feedEventChat
    /// Einladungen zu Communitys (wie Messenger.communityEventChat der Communitys-Benachrichtigungen).
    public static let inviteThread = "~community"

    /// Stapel einer Nachricht: je Chat (die Unterhaltung der App), ohne Inhalt alle zusammen.
    public static func messageThread(chat: String, concealed: Bool) -> String { concealed ? concealedThread : chat }

    // ---------------------------------------------------------------- Kennungen

    public static func message(chat: String, id: String) -> String { "\(chat)-\(id)" }
    public static func missedCall(entry: String) -> String { "call-\(entry)" }
    /// Reaktionen: je Chat eine, die nächste ersetzt die vorige (reactionId der App).
    public static func reaction(chat: String) -> String { "reaction-\(chat)" }

    /// Feed: je Art und Beitrag (bzw. ohne Beitrag je Konto) eine – feedId der App, SocialNotice.notificationId.
    public static func feed(kind: Int, about: String) -> String { "feed:\(kind):\(about)" }
    public static func invite(_ id: String) -> String { "invite:\(id)" }

    /// Arten der Feed-Hinweise (Notifier.FEED_* der App).
    public enum FeedKind {
        public static let follow = 0, comment = 1, answer = 2, reaction = 3, mention = 4, request = 5, accepted = 6
        /// Zu einem Beitrag (cancelFeedPost) bzw. zu einem Konto (cancelFeedPerson).
        public static let aboutPost = [comment, answer, reaction, mention]
        public static let aboutPerson = [follow, request, accepted]
    }

    /// Beitrag [postId] geöffnet: Kommentar, Antwort, Reaktion und Erwähnung dazu sind gesehen.
    public static func feedPost(_ postId: String) -> [String] { FeedKind.aboutPost.map { feed(kind: $0, about: postId) } }
    /// Feed von [key] geöffnet: „folgt dir jetzt“, Folge-Anfrage und „angenommen“ sind gesehen.
    public static func feedPerson(_ key: String) -> [String] { FeedKind.aboutPerson.map { feed(kind: $0, about: key) } }

    /// Ersetzt eine neue Fassung die schon gezeigte, ohne erneut zu klingeln? Weitere Reaktionen auf denselben Feed-Beitrag
    /// („Anna und 2 weitere“, setOnlyAlertOnce der App) – geklingelt hat es dafür schon.
    public static func alertsOnce(_ identifier: String) -> Bool {
        identifier.hasPrefix("feed:\(FeedKind.reaction):")
    }
}

/// Was eine gezeigte Benachrichtigung darstellt – aus userInfo, sonst aus der Kennung.
public struct ShownNotification: Sendable, Equatable {
    public enum Kind: Sendable, Equatable {
        /// Nachricht in [chat]; [id] nil = unbekannt (ältere Benachrichtigung, Hinweis einer Gruppe).
        case message(chat: String, id: String?)
        case storyMention(author: String, story: String)
        case missedCall(chat: String, entry: String)
        /// Reaktion von [reactor] auf meine Nachricht [message] in [chat] (ReactionNotice).
        case reaction(chat: String, message: String, reactor: String)
        /// „… hat abgelehnt“ zu meiner Bitte um den Live-Standort (LocationDeclinedNotice).
        case locationDeclined(chat: String)
        /// Feed-Hinweis bzw. Einladung zu einer Community, mit der Kennung, die die App dafür nimmt.
        case feed(kind: Int, about: String)
        case invite(String)
        /// Weckruf ohne Inhalt („Neue Nachricht“), den die Erweiterung nicht ersetzt hat.
        case wake
        /// Notruf, Backup und alles andere: bleibt, wie es ist.
        case other
    }

    public var kind: Kind
    /// Ohne Namen und Text gezeigt.
    public var concealed: Bool
    /// Schon ein paar Sekunden da (frisch gezeigte bleiben – die App kann der neuen Nachricht noch hinterherhinken).
    public var settled: Bool

    public init(kind: Kind, concealed: Bool = false, settled: Bool = true) {
        self.kind = kind
        self.concealed = concealed
        self.settled = settled
    }

    public init(identifier: String, userInfo: [AnyHashable: Any], settled: Bool = true) {
        self.settled = settled
        concealed = userInfo[NotificationKeys.concealedKey] as? Bool ?? false
        let chat = userInfo[NotificationKeys.chatKey] as? String
        if let chat, let story = userInfo[NotificationKeys.storyKey] as? String {
            kind = .storyMention(author: chat, story: story)
        } else if let chat, userInfo[NotificationKeys.kindKey] as? String == NotificationKeys.messageKind {
            // Hinweise einer Gruppe („note-…“) sind keine gespeicherten Nachrichten.
            let id = (userInfo[NotificationKeys.messageIdKey] as? String).flatMap { $0.hasPrefix("note-") ? nil : $0 }
            kind = .message(chat: chat, id: id)
        } else if let chat, let message = userInfo[NotificationKeys.reactionKey] as? String, let reactor = userInfo[NotificationKeys.reactorKey] as? String {
            kind = .reaction(chat: chat, message: message, reactor: reactor)
        } else if let chat, userInfo[NotificationKeys.locationDeclinedKey] != nil {
            kind = .locationDeclined(chat: chat)
        } else if let chat, let entry = userInfo[NotificationKeys.missedCallKey] as? String {
            kind = .missedCall(chat: chat, entry: entry)
        } else if let social = userInfo[NotificationKeys.socialKey] as? String, let k = ShownNotification.social(social) {
            kind = k
        } else if userInfo[NotificationKeys.wakeKey] as? String == NotificationKeys.wakeValue {
            kind = .wake
        } else {
            kind = ShownNotification.parse(identifier)
        }
    }

    /// Hinweis aus Feed bzw. Communitys aus seiner Kodierung (SocialNotice): Art 20 = Einladung.
    static func social(_ raw: String) -> Kind? {
        let parts = raw.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 7, parts[0] == "social", let kind = Int(parts[1]), !parts[2].isEmpty else { return nil }
        if kind == 20 { return .invite(parts[6].isEmpty ? parts[2] : parts[6]) }
        return .feed(kind: kind, about: parts[4].isEmpty ? parts[2] : parts[4])
    }

    /// Nur aus der Kennung (Feed und Einladungen, deren userInfo nichts sagt).
    static func parse(_ identifier: String) -> Kind {
        if identifier.hasPrefix("invite:") { return .invite(String(identifier.dropFirst("invite:".count))) }
        if identifier.hasPrefix("feed:") {
            let parts = identifier.split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false)
            if parts.count == 3, let kind = Int(parts[1]), !parts[2].isEmpty { return .feed(kind: kind, about: String(parts[2])) }
        }
        return .other
    }

    /// Die Kennungen, unter denen die App den Feed-Hinweis zeigt (zum Vergleich mit [NotificationKeys.feedPost]).
    public var feedIdentifier: String? {
        if case .feed(let kind, let about) = kind { return NotificationKeys.feed(kind: kind, about: about) }
        return nil
    }
}

/// Einstellungen der Benachrichtigungen, geteilt mit der Notification Service Extension (App Group): Benachrichtigungen an/aus
/// (Einstellungen → Benachrichtigungen) und – mit App-Sperre – „Inhalt in Benachrichtigungen anzeigen“
/// (SettingsRepository.hideNotificationContent der App).
public struct NotificationPrefs: Sendable, Equatable {
    public var enabled = true
    public var appLock = false
    public var showContent = true

    /// App-Sperre ohne Inhalt: Benachrichtigungen ohne Namen und Text.
    public var hideContent: Bool { appLock && !showContent }

    public static let enabledKey = "notifications"
    public static let showContentKey = "notificationContent"
    /// Abbild der App-Sperre (die App hält sie in ihren eigenen Einstellungen, die Erweiterung liest nur die App Group).
    public static let appLockKey = "notificationsAppLock"

    public init(enabled: Bool = true, appLock: Bool = false, showContent: Bool = true) {
        self.enabled = enabled
        self.appLock = appLock
        self.showContent = showContent
    }

    public init(defaults: UserDefaults) {
        enabled = defaults.object(forKey: Self.enabledKey) as? Bool ?? true
        appLock = defaults.bool(forKey: Self.appLockKey)
        showContent = defaults.object(forKey: Self.showContentKey) as? Bool ?? true
    }

    public func save(to defaults: UserDefaults) {
        defaults.set(enabled, forKey: Self.enabledKey)
        defaults.set(appLock, forKey: Self.appLockKey)
        defaults.set(showContent, forKey: Self.showContentKey)
    }

    /// Was sich beim Wechsel von [old] auf [new] für schon Gezeigtes ändert (Notifier: clearShown der App).
    public enum Change: Sendable, Equatable {
        /// Benachrichtigungen ausgeschaltet.
        case switchedOff
        /// „Inhalt verbergen“ eingeschaltet (App-Sperre ohne Inhalt).
        case contentHidden
    }

    public static func change(from old: NotificationPrefs, to new: NotificationPrefs) -> Change? {
        if old.enabled && !new.enabled { return .switchedOff }
        if !old.hideContent && new.hideContent { return .contentHidden }
        return nil
    }
}

/// Der Stand, nach dem sich gezeigte Benachrichtigungen richten – aus der Datenbank (Messenger.notificationFacts) bzw. in Tests
/// von Hand.
public struct NotificationFacts: Sendable, Equatable {
    public struct Chat: Sendable, Equatable {
        public var muted = false
        public var unread = 0
        /// Gesperrter Chat (Privacy/ChatLock.swift).
        public var locked = false

        public init(muted: Bool = false, unread: Int = 0, locked: Bool = false) {
            self.muted = muted
            self.unread = unread
            self.locked = locked
        }
    }

    public struct Message: Sendable, Equatable {
        public var read = false
        /// Gelöscht (für alle bzw. für mich) oder abgelaufen.
        public var gone = false
        /// Ich bin gemeint – persönlich oder mit „@alle“ (MentionNotifications der App).
        public var mentionsMe = false
        /// Vom Absender bearbeitet: der Text, wie ihn die Benachrichtigung zeigen soll – und in Gruppen, wer schrieb.
        public var edited: String?
        public var author: String?

        public init(read: Bool = false, gone: Bool = false, mentionsMe: Bool = false, edited: String? = nil, author: String? = nil) {
            self.read = read
            self.gone = gone
            self.mentionsMe = mentionsMe
            self.edited = edited
            self.author = author
        }

        /// Neuer Text für eine Benachrichtigung, die [shown] zeigt; nil = stimmt schon. In Gruppen kann der Name vorn stehen
        /// („Anna: …“) – dann bleibt er.
        public func update(shown: String) -> String? {
            guard let edited, !edited.isEmpty else { return nil }
            let named = author.map { $0 + ": " }
            let new = named.map { shown.hasPrefix($0) ? $0 + edited : edited } ?? edited
            return new == shown ? nil : new
        }
    }

    /// Chats in der Liste; fehlt einer, ist er weg (gelöscht, verlassen) bzw. der Kontakt blockiert.
    public var chats: [String: Chat] = [:]
    /// Die Liste ist bekannt (leer gelesen heißt sonst: nichts wegnehmen, was fehlt).
    public var chatsKnown = true
    /// Blockierte Kontakte.
    public var blocked: Set<String> = []
    /// Nachrichten nach [key]; fehlt eine, gibt es sie hier nicht (mehr).
    public var messages: [String: Message] = [:]
    /// Reaktionen, die noch stehen ([reactionKey]): auf eine Nachricht, die es noch gibt.
    public var reactions: Set<String> = []
    /// Status, deren Erwähnung erledigt ist: angesehen, gelöscht, abgelaufen oder vom Blockierten.
    public var settledStories: Set<String> = []
    /// Offener Chat – nur, solange die App vorn ist.
    public var openChat: String?
    /// Die App ist vorn (ein Weckruf ist dann abgeholt).
    public var appActive = false
    /// Frühester Zeitpunkt (ms), zu dem sich daran etwas von selbst ändert (Status bzw. selbstlöschende Nachricht läuft ab).
    public var nextChange: Int64?

    public init() {}

    public static func key(chat: String, id: String) -> String { chat + "\u{1F}" + id }
    public static func reactionKey(chat: String, id: String, reactor: String) -> String { key(chat: chat, id: id) + "\u{1F}" + reactor }
}

/// Was mit einer gezeigten Benachrichtigung geschieht.
public enum NotificationAction: Sendable, Equatable {
    case keep
    case remove
    /// Durch dieselbe ohne Namen und Text ersetzen – still (verpasster Anruf: auch ohne Bild und Knöpfe).
    case conceal
}

/// Offene Benachrichtigungen folgen dem Stand (Notifier der App, Benachrichtigungen d6d61dec) – reine Logik, die App führt sie
/// aus (Notifications/NotificationCleanup.swift):
/// - Nachrichten gehen, sobald sie gelesen, gelöscht oder abgelaufen sind, der Chat offen, weg oder blockiert ist; ein
///   stummgeschalteter Chat (hier oder in einem Netz) behält nur, wo ich erwähnt bin.
/// - Erwähnungen im Status gehen, wenn er angesehen, gelöscht oder abgelaufen ist.
/// - Verpasste Anrufe gehen mit dem Öffnen des Chats und dem Blockieren.
/// - Reaktionen gehen, wenn sie zurückgenommen sind, die Nachricht weg ist, der Chat offen, stummgeschaltet, gesperrt, weg
///   oder blockiert ist; ohne Inhalt (App-Sperre) und bei ausgeschalteten Benachrichtigungen ganz (die App zeigt sie dann nicht).
/// - Benachrichtigungen aus: Was Namen und Text zeigt, geht – beim Ausschalten auch verpasste Anrufe, Feed und Einladungen.
/// - Ohne Inhalt (App-Sperre) bzw. im gesperrten Chat: Nachrichten still ohne Namen und Text, verpasste Anrufe ohne Namen und
///   Knöpfe; Erwähnungen im Status gehen. Beim Einschalten gehen auch Feed und Einladungen (sie stehen in der App).
public enum NotificationRules {
    public static func action(_ n: ShownNotification, facts: NotificationFacts, prefs: NotificationPrefs,
                              change: NotificationPrefs.Change? = nil) -> NotificationAction {
        switch n.kind {
        case .message(let chat, let id):
            guard prefs.enabled, chat != facts.openChat, !facts.blocked.contains(chat) else { return .remove }
            guard let c = facts.chats[chat] else { return facts.chatsKnown ? .remove : .keep }
            if let id {
                guard let m = facts.messages[NotificationFacts.key(chat: chat, id: id)], !m.read, !m.gone else { return .remove }
                if c.muted && !m.mentionsMe { return .remove }
            } else {
                if c.muted || (c.unread == 0 && n.settled) { return .remove }
            }
            return (prefs.hideContent || c.locked) && !n.concealed ? .conceal : .keep
        case .reaction(let chat, let id, let reactor):
            guard prefs.enabled, !prefs.hideContent, chat != facts.openChat, !facts.blocked.contains(chat), !facts.blocked.contains(reactor) else { return .remove }
            guard let c = facts.chats[chat] else { return facts.chatsKnown ? .remove : .keep }
            if c.muted || c.locked { return .remove }
            return facts.reactions.contains(NotificationFacts.reactionKey(chat: chat, id: id, reactor: reactor)) ? .keep : .remove
        case .locationDeclined(let chat):
            guard prefs.enabled, !prefs.hideContent, chat != facts.openChat, !facts.blocked.contains(chat) else { return .remove }
            guard let c = facts.chats[chat] else { return facts.chatsKnown ? .remove : .keep }
            return c.muted || c.locked ? .remove : .keep
        case .storyMention(_, let story):
            guard prefs.enabled, !facts.settledStories.contains(story) else { return .remove }
            return prefs.hideContent && !n.concealed ? .remove : .keep
        case .missedCall(let chat, _):
            // Neue verpasste Anrufe kommen auch bei ausgeschalteten Benachrichtigungen (wie notifyMissedCall der App).
            guard change != .switchedOff, chat != facts.openChat, !facts.blocked.contains(chat) else { return .remove }
            let locked = facts.chats[chat]?.locked ?? false
            return (prefs.hideContent || locked) && !n.concealed ? .conceal : .keep
        case .feed, .invite:
            // Beim Wechsel weg; neue kommen nur, wenn sie dürfen (die App fragt vor dem Zeigen).
            return change == nil ? .keep : .remove
        case .wake:
            return !prefs.enabled || (facts.appActive && n.settled) ? .remove : .keep
        case .other:
            return .keep
        }
    }
}
