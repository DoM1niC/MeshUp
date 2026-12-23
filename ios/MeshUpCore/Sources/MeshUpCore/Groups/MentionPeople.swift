import Foundation

/// Ein Mitglied, das man erwähnen kann bzw. das in einer Blase erwähnt ist (MentionPerson der App). [label] steht im Text
/// („@Name“) – so heißt das Mitglied in dieser Gruppe (bei Pseudonymen der Name in der Gruppe, nie etwas von der echten Identität);
/// [known] = wie ich die Person selbst kenne (eigener Kontaktname), nil = nicht anders als [label]. [detail] = zweite Zeile in den
/// Vorschlägen (der Name in der Gruppe, wenn ich die Person anders nenne).
public struct MentionPerson: Equatable, Sendable, Identifiable {
    public var id: String
    public var label: String
    public var known: String?
    public var detail: String?
    public var me: Bool
    /// Antippen öffnet die Kontakt-Info – nicht bei anonymen Mitgliedern und nicht bei mir.
    public var openable: Bool
    /// Bild nur für Mitglieder mit eigener Identität (Pseudonyme bleiben ohne).
    public var showsAvatar: Bool

    public init(id: String, label: String, known: String? = nil, detail: String? = nil, me: Bool = false, openable: Bool = true, showsAvatar: Bool = true) {
        self.id = id
        self.label = label
        self.known = known
        self.detail = detail
        self.me = me
        self.openable = openable
        self.showsAvatar = showsAvatar
    }

    /// So steht die Person in den Vorschlägen.
    public var shown: String { known ?? label }
}

/// Wer sich in einer Gruppe erwähnen lässt und welche Vorschläge nach „@“ erscheinen (data/MentionPeople.kt der App).
public enum MentionPeople {
    /// Mitglieder [members] einer Gruppe mit ihren Kontakten [contacts]; [isMine] = eine eigene Identität (Konto bzw. Pseudonym).
    /// Anonyme Mitglieder bleiben beim Namen in der Gruppe, ohne Bild und ohne Kontakt-Info.
    public static func of(_ members: [GroupMemberInfo], contacts: [String: Contact], isMine: (String) -> Bool) -> [String: MentionPerson] {
        var out = [String: MentionPerson]()
        for m in members {
            let me = isMine(m.key)
            let c = m.anonymous ? nil : contacts[m.key]
            var label = m.name.trimmingCharacters(in: .whitespacesAndNewlines)
            if label.isEmpty { label = c?.name.trimmingCharacters(in: .whitespacesAndNewlines) ?? "" }
            if label.isEmpty { label = "~" + m.key.prefix(8) }
            label = MentionEditing.label(label)
            // Wie ich die Person kenne (eigener Name für sie bzw. ihr Profilname) – nur, wenn anders als in der Gruppe.
            let own = c.flatMap { ($0.alias?.isEmpty == false ? $0.alias : nil) ?? ($0.name.isEmpty ? nil : $0.name) }
            let known = own.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || $0 == label ? nil : $0 }
            out[m.key] = MentionPerson(id: m.key, label: label, known: known, detail: known != nil ? label : nil, me: me,
                                       openable: !me && !m.anonymous, showsAvatar: !m.anonymous)
        }
        return out
    }

    /// Mitglieder [members] einer Gruppe in einem Netz mit ihren Kontakten dort [ghosts]; im Zusatz die Nummer bzw. Kennung.
    public static func of(net members: [NetMemberInfo], ghosts: [String: NetGhostInfo], isMine: (String) -> Bool) -> [String: MentionPerson] {
        var out = [String: MentionPerson]()
        for m in members {
            let me = isMine(m.key), g = ghosts[m.key]
            let own = g?.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            var label = m.name.trimmingCharacters(in: .whitespacesAndNewlines)
            if label.isEmpty { label = own }
            if label.isEmpty { label = g.map { ghostLabel($0.remoteId) } ?? "" }
            let detail = g?.identifiers.first.map { $0.hasPrefix("tel:") ? String($0.dropFirst(4)) : $0 }
            out[m.key] = MentionPerson(id: m.key, label: MentionEditing.label(label), known: own.isEmpty || own == label ? nil : own, detail: detail,
                                       me: me, openable: !me)
        }
        return out
    }

    /// Lesbarer Teil einer Ghost-ID („@whatsapp_4915…:bridge…“ → „4915…“), wenn sonst kein Name da ist.
    static func ghostLabel(_ ghostId: String) -> String {
        let local = (ghostId.hasPrefix("@") ? ghostId.dropFirst() : ghostId[...]).prefix { $0 != ":" }
        return local.firstIndex(of: "_").map { String(local[local.index(after: $0)...]) } ?? String(local)
    }

    /// Ein Eintrag der Vorschläge: [person] nil = „alle“.
    public struct Suggestion: Equatable, Sendable, Identifiable {
        public var person: MentionPerson?
        public var id: String { person?.id ?? Mention.all }
    }

    /// Vorschläge zur Suche [query] wie bei WhatsApp: zuerst „alle“ (passt die Suche zu [allLabel]), dann die Mitglieder ohne
    /// mich – erst die, deren Name so beginnt, dann die mit einem Wort, das so beginnt, dann Treffer im Zusatz; je alphabetisch
    /// (ohne Akzente). Leer = keine Liste. [all] = false: ohne „alle“.
    public static func suggestions(_ people: some Collection<MentionPerson>, query: String, allLabel: String, all: Bool = true) -> [Suggestion] {
        let ranked = people.filter { !$0.me }
            .compactMap { p -> (Int, MentionPerson)? in
                let scores = [MentionEditing.match(p.shown, query: query, extra: p.detail), MentionEditing.match(p.label, query: query)].compactMap { $0 }
                return scores.min().map { ($0, p) }
            }
            .sorted { a, b in
                if a.0 != b.0 { return a.0 < b.0 }
                let x = MentionEditing.fold(a.1.shown), y = MentionEditing.fold(b.1.shown)
                return x != y ? x < y : a.1.id < b.1.id
            }
            .map { Suggestion(person: $0.1) }
        let everyone = all && people.contains { !$0.me } && MentionEditing.match(allLabel, query: query) != nil
        return everyone ? [Suggestion(person: nil)] + ranked : ranked
    }
}
