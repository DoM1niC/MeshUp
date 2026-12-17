import Foundation

/// Reaktionen und Stimmen in Ankündigungsgruppen (docs/plan-sender-keys.md Etappe 2, data/Tallies.kt der App) – die Regeln ohne
/// Kern, getestet (TalliesTests).
///
/// In Gruppen mit „nur Admins senden“ schicken Mitglieder ihre Reaktion bzw. Stimme nur an die Admins, wenn der Verfasser der
/// Nachricht den Stand verteilt ([routeToAdmins] – gelernt aus seinen markierten Nachrichten, MessagePayload.tally). Der Verfasser
/// sammelt und verteilt entprellt ([TallyDebounce]) einen kleinen Stand an die Mitglieder ohne Admin-Rolle – Zähler je Emoji bzw.
/// Antwort ([Tally]), ohne Namen, per Sammel-Ablage. Wer ihn bekommt (Mitglied, kein Admin), ersetzt damit die Reaktionen bzw.
/// Stimmen der anderen durch Platzhalter ([reactionRows], [voteRows], Schlüssel mit [prefix]) – die Oberfläche zählt wie bisher
/// Einträge, Namen zeigt sie für Platzhalter nicht („N weitere Mitglieder“, [split]). Die eigene Reaktion bleibt echt und sofort
/// sichtbar; ist sie im Stand schon mitgezählt (älter als der Stand), wird sie dort abgezogen.
///
/// Rückwärtsverträglich: Ältere Versionen schicken weiter an alle (neuere nehmen beides an – ein späterer Stand zählt sie mit) und
/// verwerfen den Stand still; ältere Verfasser markieren ihre Nachrichten nicht – dann schicken auch neuere Mitglieder an alle.
public enum Tallies {
    /// Schlüssel der Platzhalter: „#t:“ + laufende Nummer – nie ein echter Schlüssel (die sind Hex).
    public static let prefix = "#t:"
    /// So viele Platzhalter je Nachricht höchstens (eine Gruppe hat höchstens so viele Mitglieder).
    public static let maxRows = 4096
    /// Längstes Emoji im Stand (UTF-16 wie Kotlin).
    static let maxEmoji = 32
    /// Höchstens so viele Emoji bzw. Antworten im Stand (IncomingHandler.MAX_TALLY_EMOJI, Polls.MAX_OPTIONS).
    static let maxTallyEmoji = 64
    static let maxOptions = 12
    /// Stände aus der Zukunft (Uhr des Verfassers) nur bis so weit.
    static let maxSkewMs: Int64 = 24 * 3_600_000

    public static func isSynthetic(_ key: String) -> Bool { key.hasPrefix(prefix) }

    /// Reaktion bzw. Stimme auf eine Nachricht von einem Verfasser mit [authorFeatures] nur an die Admins? In Gruppen mit „nur Admins
    /// senden“, wenn man selbst kein Admin ist, nicht unter Pseudonym, die Nachricht nicht die eigene und ihr Verfasser verteilt
    /// den Stand (FEATURE_ANNOUNCE_TALLY – gelernt aus seinen markierten Nachrichten oder seinem Hello).
    static func routeToAdmins(announce: Bool, iAmAdmin: Bool, anonymous: Bool, outgoing: Bool, authorFeatures: Int) -> Bool {
        announce && !iAmAdmin && !anonymous && !outgoing && authorFeatures & Messenger.featureAnnounceTally != 0
    }

    /// An wen sie dann geht: die Admins – und der Verfasser [author], wenn er Moderator ist ([moderators]; Moderatoren schreiben
    /// auch in solchen Gruppen). Der Verfasser sammelt und verteilt den Stand; ohne ihn bekäme sein Beitrag nie Zähler.
    /// Leer = niemand (dann wie bisher an alle).
    static func recipients(admins: [String], moderators: Set<String>, author: String) -> [String] {
        var seen = Set<String>()
        let extra = moderators.contains(author) && !admins.contains(author) ? [author] : []
        return (admins + extra).filter { seen.insert($0).inserted }
    }

    /// Verteilt dieses Gerät den Stand zu einer eigenen Nachricht? Nur das Hauptgerät des Verfassers, in solchen Gruppen.
    static func distributes(announce: Bool, outgoing: Bool, primary: Bool, anonymous: Bool) -> Bool {
        announce && outgoing && primary && !anonymous
    }

    /// Zähler je Emoji aus den echten Reaktionen (Platzhalter zählen nicht – der Verfasser hat keine), meiste zuerst, sonst nach
    /// dem Emoji (UTF-16 wie Kotlin).
    static func reactionCounts(_ reactions: [String: ChatMessage.Reaction]) -> [Tally.Count] {
        var counts = [String: Int]()
        for (key, r) in reactions where !isSynthetic(key) && !r.emoji.isEmpty { counts[r.emoji, default: 0] += 1 }
        return counts.sorted { a, b in
            if a.value != b.value { return a.value > b.value }
            return Array(a.key.utf16).lexicographicallyPrecedes(Array(b.key.utf16))
        }.map { Tally.Count(emoji: $0.key, n: $0.value) }
    }

    /// Stimmen je Antwort und Zahl der Abstimmenden (zurückgezogene und Platzhalter zählen nicht).
    static func voteCounts(_ votes: [String: ChatMessage.Vote], optionCount: Int) -> (votes: [Int], voters: Int) {
        let active = votes.filter { !isSynthetic($0.key) && !$0.value.choices.isEmpty }.map { Set($0.value.choices) }
        return ((0..<max(0, optionCount)).map { i in active.filter { $0.contains(i) }.count }, active.count)
    }

    /// Platzhalter-Reaktionen zum Stand [t]: je Emoji so viele wie gezählt – ohne die eigene, wenn sie schon dabei ist ([mine]
    /// älter als der Stand, gleiches Emoji). Höchstens [limit].
    static func reactionRows(_ t: Tally, mine: ChatMessage.Reaction?, limit: Int = maxRows) -> [String: ChatMessage.Reaction] {
        var out = [String: ChatMessage.Reaction]()
        for c in t.reactions {
            guard validEmoji(c.emoji) else { continue }
            let counted = mine.map { $0.emoji == c.emoji && $0.at <= t.at } ?? false
            // Riesige Zahlen kappen, bevor gerechnet wird – mehr als [limit] gibt es ohnehin nicht.
            let n = max(0, min(c.n, limit + 1) - (counted ? 1 : 0))
            for _ in 0..<n {
                if out.count >= limit { return out }
                out[prefix + String(out.count)] = .init(emoji: c.emoji, at: t.at)
            }
        }
        return out
    }

    /// Platzhalter-Stimmen zum Stand [t]: [Tally.voters] Abstimmende, auf die die Zähler je Antwort reihum verteilt werden – so
    /// stimmen beide (Stimmen je Antwort und Zahl der Abstimmenden), auch bei Mehrfachauswahl. Die eigene Stimme (älter als der
    /// Stand) zieht vorher ab. Leer, wenn der Stand nicht zur Umfrage passt.
    static func voteRows(_ t: Tally, mine: ChatMessage.Vote?, optionCount: Int, multiple: Bool, limit: Int = maxRows) -> [String: ChatMessage.Vote] {
        guard t.votes.count == optionCount, !t.votes.contains(where: { $0 < 0 }) else { return [:] }
        // Gekappt wie in reactionRows: mehr als [limit] Abstimmende bzw. Stimmen je Antwort gibt es nicht.
        var counts = t.votes.map { min($0, limit + 1) }
        var voters = max(-1, min(t.voters, limit + 1))
        let own = mine.flatMap { $0.at <= t.at ? Set($0.choices) : nil } ?? []
        if !own.isEmpty {
            for i in own where counts.indices.contains(i) { counts[i] = max(0, counts[i] - 1) }
            voters -= 1
        }
        voters = min(max(voters, 0), limit)
        if voters == 0 { return [:] }
        if !multiple { voters = max(0, min(voters, counts.reduce(0, +))) }
        var choices = Array(repeating: [Int](), count: voters)
        var next = 0
        for (option, n) in counts.enumerated() {
            for _ in 0..<min(n, voters) {
                // Reihum, ohne dieselbe Antwort zweimal beim selben Platzhalter; bei Einfachauswahl je Platzhalter eine.
                var tries = 0
                while (choices[next].contains(option) || (!multiple && !choices[next].isEmpty)) && tries < voters {
                    next = (next + 1) % voters
                    tries += 1
                }
                if tries < voters { choices[next].append(option) }
                next = (next + 1) % voters
            }
        }
        var out = [String: ChatMessage.Vote]()
        for set in choices where !set.isEmpty { out[prefix + String(out.count)] = .init(choices: set.sorted(), at: t.at) }
        return out
    }

    /// Einen empfangenen Stand annehmen? Nur neuere als der zuletzt angenommene ([lastAt], 0 = keiner) und nicht aus der Zukunft.
    static func newer(_ t: Tally, lastAt: Int64, now: Int64) -> Bool { t.at > lastAt && t.at <= now + maxSkewMs }

    /// Zeit des zuletzt angenommenen Stands zu [m] (die Platzhalter tragen sie); 0 = keiner.
    static func lastAt(_ m: ChatMessage) -> Int64 {
        let reactions = m.reactions.filter { isSynthetic($0.key) }.map(\.value.at)
        let votes = m.votes.filter { isSynthetic($0.key) }.map(\.value.at)
        return (reactions + votes).max() ?? 0
    }

    /// Wie IncomingHandler.onReaction: nicht leer, höchstens [maxEmoji] UTF-16-Einheiten, keine Buchstaben (je UTF-16-Einheit wie
    /// Kotlins Char.isLetter – Zeichen außerhalb der BMP sind dort nie Buchstaben).
    static func validEmoji(_ emoji: String) -> Bool {
        guard !emoji.isEmpty, emoji.utf16.count <= maxEmoji else { return false }
        return !emoji.unicodeScalars.contains { s in
            guard s.value <= 0xFFFF else { return false }
            switch s.properties.generalCategory {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: return true
            default: return false
            }
        }
    }

    // ---------------------------------------------------------------- Oberfläche

    /// Für die Reaktions-Details: echte Reaktionen (Schlüssel, Emoji – der eigene [me] zuerst) und je Emoji die Zahl der Platzhalter
    /// („N weitere Mitglieder“, meiste zuerst). Platzhalter erscheinen nie als Person.
    public static func split(_ reactions: [String: ChatMessage.Reaction], me: String) -> (named: [(key: String, emoji: String)], others: [(emoji: String, count: Int)]) {
        let named = reactions.filter { !isSynthetic($0.key) && !$0.value.emoji.isEmpty }
            .sorted { a, b in
                if (a.key == me) != (b.key == me) { return a.key == me }
                return a.value.at > b.value.at
            }
            .map { (key: $0.key, emoji: $0.value.emoji) }
        let others = reactionCountsOfPlaceholders(reactions).map { (emoji: $0.emoji, count: $0.n) }
        return (named, others)
    }

    /// Für die Stimmen-Details einer Antwort [option]: echte Abstimmende (der eigene [me] zuerst, sonst neueste zuerst) und die Zahl
    /// der Platzhalter.
    public static func voters(_ votes: [String: ChatMessage.Vote], option: Int, me: String) -> (named: [String], others: Int) {
        let chosen = votes.filter { $0.value.choices.contains(option) }
        let named = chosen.filter { !isSynthetic($0.key) }
            .sorted { a, b in
                if (a.key == me) != (b.key == me) { return a.key == me }
                return a.value.at > b.value.at
            }
            .map(\.key)
        return (named, chosen.count - named.count)
    }

    private static func reactionCountsOfPlaceholders(_ reactions: [String: ChatMessage.Reaction]) -> [Tally.Count] {
        var counts = [String: Int]()
        for (key, r) in reactions where isSynthetic(key) && !r.emoji.isEmpty { counts[r.emoji, default: 0] += 1 }
        return counts.sorted { a, b in a.value != b.value ? a.value > b.value : Array(a.key.utf16).lexicographicallyPrecedes(Array(b.key.utf16)) }
            .map { Tally.Count(emoji: $0.key, n: $0.value) }
    }
}

/// Entprellen beim Verfasser (Tallies.Debounce der App): Nach der ersten Änderung zu einer Nachricht [delayMs] warten (weitere
/// kommen mit), danach frühestens [gapMs] nach dem letzten Stand. Ohne Uhr und Tasks, damit es sich prüfen lässt – der Kern plant
/// ([Messenger.tallyChanged]). Nur im Speicher: Ging ein Stand verloren (Neustart), bringt ihn die nächste Reaktion; er ist ja
/// immer vollständig.
struct TallyDebounce: Sendable {
    static let defaultDelayMs: Int64 = 20_000
    static let defaultGapMs: Int64 = 60_000
    static let maxTracked = 2_000

    var delayMs = TallyDebounce.defaultDelayMs
    var gapMs = TallyDebounce.defaultGapMs
    /// Geplant: Schlüssel → Marke (eine spätere Planung macht eine ältere ungültig).
    private(set) var pending = [String: Int]()
    private var lastSent = [String: Int64]()
    private var counter = 0

    /// Änderung an [key] zur Zeit [now]: nil = schon geplant; sonst so lange warten, dann [fire] mit der Marke.
    mutating func changed(_ key: String, now: Int64) -> (waitMs: Int64, token: Int)? {
        guard pending[key] == nil else { return nil }
        let wait = max(delayMs, lastSent[key].map { $0 + gapMs - now } ?? delayMs)
        counter += 1
        pending[key] = counter
        if lastSent.count > TallyDebounce.maxTracked { lastSent = lastSent.filter { now - $0.value <= gapMs } }
        return (wait, counter)
    }

    /// Fällig: true = jetzt senden (die Marke gilt noch); [now] gilt dann als Zeit des letzten Stands.
    mutating func fire(_ key: String, token: Int, now: Int64) -> Bool {
        guard pending[key] == token else { return false }
        pending[key] = nil
        lastSent[key] = now
        return true
    }
}

// ---------------------------------------------------------------- Speicher

extension Store {
    /// Stand [t] zur Nachricht [messageId] in [chat] annehmen (IncomingHandler.onTally): Reaktionen und – solange die Umfrage läuft –
    /// Stimmen der anderen durch Platzhalter ersetzen, die eigenen ([me]) bleiben. In einem Zug; false = älter bzw. unbekannt.
    func applyTally(chat: String, messageId: String, me: String, _ t: Tally, limit: Int, now: Int64) -> Bool {
        (try? db.transaction {
            guard let m = message(messageId, chat: chat), Tallies.newer(t, lastAt: Tallies.lastAt(m), now: now) else { return false }
            var reactions = Tallies.reactionRows(t, mine: m.reactions[me], limit: limit)
            if let mine = m.reactions[me] { reactions[me] = mine }
            var votes = m.votes
            // Beendet: Der Endstand (PollClose, mit Namen) gilt.
            if let poll = m.poll, !m.pollClosed {
                votes = Tallies.voteRows(t, mine: m.votes[me], optionCount: poll.options.count, multiple: poll.multiple, limit: limit)
                if let own = m.votes[me] { votes[me] = own }
            }
            try db.execute("UPDATE messages SET reactions = ?, votes = ? WHERE chat = ? AND id = ?",
                           [Store.tallyJSON(reactions), Store.tallyJSON(votes), .text(chat), .text(messageId)])
            return true
        }) ?? false
    }

    private static func tallyJSON<T: Encodable>(_ value: T) -> V {
        guard let data = try? JSONEncoder().encode(value) else { return .null }
        return .text(String(decoding: data, as: UTF8.self))
    }
}

// ---------------------------------------------------------------- Kern

extension Messenger {
    /// Eigene Nachrichten in [g] markieren (ChatRepository.deliver)? Als Admin in einer Gruppe mit „nur Admins senden“, nie unter
    /// einem Pseudonym – dann sammelt dieses Gerät Reaktionen und Stimmen dazu und verteilt den Stand.
    func marksTally(_ g: GroupInfo) -> Bool {
        g.announce && !g.anonymous && store.groupMembers(g.id).contains { $0.key == myKey && $0.admin }
    }

    /// Markierte Ankündigung von [author] (MessagePayload.tally): Er verteilt den Stand – merken, auch ohne direkte Verbindung
    /// (ein späteres Hello gilt wieder ganz). Nie unter einem Pseudonym.
    func learnTallyAuthor(_ author: String) {
        let known = peerFeatures(author)
        guard author.isMeshKey, author != myKey, known & Messenger.featureAnnounceTally == 0 else { return }
        notePeerFeatures(author, known | Messenger.featureAnnounceTally)
    }

    /// Reaktion bzw. Stimme auf [messageId] in Gruppe [chat] nur an diese (ChatRepository.tallyRecipients); nil = wie bisher an alle.
    func tallyRecipients(chat: String, messageId: String) -> [String]? {
        guard let g = store.group(chat), g.announce, let m = store.message(messageId, chat: chat), !m.outgoing, let author = m.sender else { return nil }
        let members = store.groupMembers(chat)
        let me = selfKey(of: g)
        guard Tallies.routeToAdmins(announce: g.announce, iAmAdmin: members.contains { $0.key == me && $0.admin }, anonymous: g.anonymous,
                                    outgoing: m.outgoing, authorFeatures: peerFeatures(author)) else { return nil }
        let moderators = Set(members.filter { $0.moderator && !$0.admin }.map(\.key))
        let to = Tallies.recipients(admins: members.filter(\.admin).map(\.key), moderators: moderators, author: author)
        return to.isEmpty ? nil : to
    }

    /// Reaktionen bzw. Stimmen zur Nachricht [m] haben sich geändert: Ist es eine eigene in einer Ankündigungsgruppe, den Stand
    /// entprellt an die Mitglieder schicken – nur das Hauptgerät (IncomingHandler: local.isPrimary), die Reaktionen erreichen jedes
    /// eigene Gerät.
    func tallyChanged(_ m: ChatMessage) {
        guard let g = store.group(m.chat), Tallies.distributes(announce: g.announce, outgoing: m.outgoing, primary: isPrimary, anonymous: g.anonymous) else { return }
        let key = Messenger.groupEnvelopeTag(chat: m.chat, messageId: m.id)
        guard let (wait, token) = tallyDebounce.changed(key, now: Store.now()) else { return }
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(max(0, wait)) * 1_000_000)
            await self?.tallyDue(key, token: token)
        }
    }

    private func tallyDue(_ key: String, token: Int) async {
        guard tallyDebounce.fire(key, token: token, now: Store.now()), let (chat, id) = Messenger.groupEnvelopeTag(key) else { return }
        await sendTally(chat: chat, messageId: id)
    }

    /// Alles Geplante sofort schicken (Tests, statt 20 s zu warten).
    func flushTallies() async {
        for (key, token) in tallyDebounce.pending { await tallyDue(key, token: token) }
    }

    /// Stand zur eigenen Nachricht [messageId] an die Mitglieder ohne Admin-Rolle (ChatRepository.sendTally) – Admins bekommen die
    /// Reaktionen selbst und behalten die Namen. Ab zwei Empfängern per Sammel-Ablage.
    func sendTally(chat: String, messageId: String) async {
        guard let g = store.group(chat), g.active, g.announce, !g.anonymous,
              let m = store.message(messageId, chat: chat), m.outgoing, !m.deleted else { return }
        let counts = m.poll.map { Tallies.voteCounts(m.votes, optionCount: $0.options.count) } ?? (votes: [], voters: 0)
        let t = Tally(messageId: Messenger.wireId(messageId), groupId: chat, at: Store.now(), reactions: Tallies.reactionCounts(m.reactions),
                      votes: counts.votes, voters: counts.voters)
        let members = store.groupMembers(chat).filter { !$0.admin }.map(\.key)
        guard !members.isEmpty else { return }
        let ids = sealToGroup(.community(.tally(t)), groupId: chat, only: members)
        guard !ids.isEmpty else { return }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Stand einer Ankündigung (IncomingHandler.onTally): nur vom Verfasser der Nachricht, der dort Admin bzw. Moderator ist, nur in
    /// einer Gruppe mit „nur Admins senden“, in der man selbst unter der Hauptidentität und kein Admin ist (Admins bekommen die
    /// Reaktionen selbst, mit Namen). Ersetzt die Reaktionen bzw. Stimmen der anderen durch Platzhalter; ältere Stände nicht.
    func onTally(_ sender: String, _ t: Tally) {
        guard t.messageId.range(of: Messenger.groupMessageIdPattern, options: .regularExpression) != nil,
              t.reactions.count <= Tallies.maxTallyEmoji, t.votes.count <= Tallies.maxOptions,
              GroupStateCodec.isValidGroupId(t.groupId), let g = store.group(t.groupId), g.active, g.announce, !g.anonymous else { return }
        // Gleiche ID eines anderen Absenders liegt unter „id~absender“.
        let candidates = [t.messageId, "\(t.messageId)~\(sender.prefix(8))"].compactMap { store.message($0, chat: t.groupId) }
        guard let m = candidates.first(where: { $0.sender == sender && !$0.outgoing }), !m.deleted, m.kind != .system else { return }
        let members = store.groupMembers(t.groupId)
        guard members.contains(where: { $0.key == sender && ($0.admin || $0.moderator) }),
              !members.contains(where: { $0.key == myKey && $0.admin }) else { return }
        let limit = min(max(members.count, 1), Tallies.maxRows)
        if store.applyTally(chat: t.groupId, messageId: m.id, me: myKey, t, limit: limit, now: Store.now()) { emit(.changed(chat: t.groupId)) }
    }
}
