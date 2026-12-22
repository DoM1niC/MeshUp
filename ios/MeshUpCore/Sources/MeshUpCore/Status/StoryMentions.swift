import Foundation

// Erwähnungen in Status wie bei WhatsApp (StoryMentions.kt, Stories.outgoingMentions der App): In der Bildunterschrift bzw. im
// Textstatus schlägt „@“ alle vor, die den Status sehen dürfen (Status-Datenschutz); hinaus gehen nur sie, ohne „@alle“. Im
// Betrachter stehen Erwähnte unter dem Namen, unter dem ich sie kenne (Mentions.display).

extension StoryRules {
    /// Text und Erwähnungen eines eigenen Status (Stories.outgoingMentions): außen Leerraum weg und höchstens [maxText] lang – die
    /// Bereiche rücken mit –, erwähnt bleibt nur, wer in [audience] steht, ohne „@alle“, höchstens [maxMentions]. Leer: nil.
    public static func outgoingMentions(_ text: String?, _ mentions: [Mention], audience: Set<String>) -> (text: String?, mentions: [Mention]) {
        let t = MentionEditing.trimmed(text ?? "", mentions, maxLength: maxText)
        guard !t.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return (nil, []) }
        return (t.text, Mention.clean(t.mentions.filter { $0.id != Mention.all && audience.contains($0.id) }, text: t.text, max: maxMentions))
    }
}

extension MentionEditing {
    /// Text zur Anzeige mit den Bereichen darin.
    public struct Shown: Equatable, Sendable {
        public var text: String
        public var mentions: [Mention]
    }

    /// Anzeige (Mentions.display): Statt des gesendeten Namens steht der, unter dem man die Person selbst kennt ([nameOf], nil = wie
    /// gesendet); die Bereiche und alles dahinter rücken mit. Namen mit Zeilenumbruch oder Markierungszeichen der Formatierung
    /// bleiben außen vor – sie könnten den Rest des Texts verformen.
    public static func display(_ text: String, _ mentions: [Mention], nameOf: (String) -> String?) -> Shown {
        guard !mentions.isEmpty else { return Shown(text: text, mentions: mentions) }
        let units = Array(text.utf16)
        var out = [UInt16]()
        var shown = [Mention]()
        var pos = 0
        for m in mentions.sorted(by: { $0.start < $1.start }) {
            // Auch ungeprüfte Bereiche (leer, rückwärts, übergelaufen) dürfen hier nichts werfen.
            if m.start < pos || m.length <= 0 || m.start >= units.count || m.length > units.count - m.start { continue }
            out += units[pos..<m.start]
            let name = nameOf(m.id).map(label).flatMap { n in n.utf16.contains { $0 == 0x0A || TextFormat.markChars.contains($0) } ? nil : n }
            let piece = name.map { Array(("@" + $0).utf16) } ?? Array(units[m.start..<(m.start + m.length)])
            shown.append(Mention(id: m.id, start: out.count, length: piece.count))
            out += piece
            pos = m.start + m.length
        }
        out += units[pos...]
        return Shown(text: String(decoding: out, as: UTF16.self), mentions: shown)
    }
}

extension Messenger {
    /// Wen man in einem eigenen Status erwähnen kann (StoriesViewModel.mentionable): wer ihn sehen darf, mit dem Namen, unter dem
    /// ich die Person kenne.
    public func storyMentionPeople() -> [String: MentionPerson] { storyPeople(storyRecipients()) }

    /// Erwähnte in einem Status (StoriesViewModel.mentionPeople) – mit dem Namen, unter dem ich sie kenne; Antippen öffnet nur
    /// gespeicherte Kontakte. Ich selbst bin nicht dabei.
    public func storyMentionNames(_ ids: [String]) -> [String: MentionPerson] {
        var seen = Set<String>()
        return storyPeople(ids.filter { $0 != myKey && seen.insert($0).inserted })
    }

    private func storyPeople(_ keys: [String]) -> [String: MentionPerson] {
        var out = [String: MentionPerson]()
        for key in keys {
            guard let c = store.contact(key) else { continue }
            let name = c.displayName
            let label = MentionEditing.label(name)
            out[key] = MentionPerson(id: key, label: label, known: name == label ? nil : name, openable: c.saved && !c.blocked)
        }
        return out
    }
}
