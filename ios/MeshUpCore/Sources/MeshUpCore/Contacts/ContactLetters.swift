import Foundation

/// Lange Kontaktlisten nach Anfangsbuchstaben gliedern (ContactLetters.kt der App): sortiert nach der Sprache des Geräts, Umlaute und
/// Akzente beim Grundbuchstaben (Ä bei A); Namen ohne Buchstaben vorn stehen unter „#“ am Ende. Kurze Listen bleiben ein Abschnitt ohne
/// Titel.
public enum ContactLetters {
    /// Ab so vielen Einträgen gliedern Buchstaben die Liste.
    public static let from = 20
    public static let other = "#"

    public struct Section<Item: Sendable>: Sendable {
        /// nil = ein einziger Abschnitt ohne Titel.
        public let letter: String?
        public let items: [Item]
    }

    /// Abschnitt des Namens: sein erster Buchstabe ohne Akzent, groß; sonst [other].
    public static func letter(_ name: String) -> String {
        guard let first = name.trimmingCharacters(in: .whitespacesAndNewlines).first, first.isLetter else { return other }
        return String(String(first).folding(options: .diacriticInsensitive, locale: nil).prefix(1)).uppercased()
    }

    public static func sorted<T>(_ items: [T], name: (T) -> String) -> [T] {
        items.sorted { a, b in
            name(a).trimmingCharacters(in: .whitespaces).compare(name(b).trimmingCharacters(in: .whitespaces), options: [.caseInsensitive, .diacriticInsensitive],
                                                                 range: nil, locale: .current) == .orderedAscending
        }
    }

    public static func sections<T: Sendable>(_ items: [T], from: Int = ContactLetters.from, name: (T) -> String) -> [Section<T>] {
        let list = sorted(items, name: name)
        if list.isEmpty { return [] }
        if list.count < from { return [Section(letter: nil, items: list)] }
        var order = [String](), groups = [String: [T]]()
        for item in list {
            let key = letter(name(item))
            if groups[key] == nil { order.append(key) }
            groups[key, default: []].append(item)
        }
        return (order.filter { $0 != other } + (groups[other] == nil ? [] : [other])).map { Section(letter: $0, items: groups[$0] ?? []) }
    }
}
