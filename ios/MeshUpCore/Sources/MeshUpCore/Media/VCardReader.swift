import Foundation

/// vCard lesen wie VCard.parse der App (2.1, 3.0 und 4.0 – auch mehrere Karten in einem Text). Gelesen wird großzügig, aber
/// begrenzt: höchstens [maxCards] Karten, [maxFields] Felder je Art, gekürzte Texte und Fotos bis [maxPhotoBytes] – Bilder aus dem
/// Netz (PHOTO als Adresse) lädt MeshUp nie nach.
enum VCardReader {
    static let maxCards = 100
    static let maxFields = 30
    static let maxPhotoBytes = 256 * 1024
    private static let maxValue = 500
    private static let maxNote = 4000
    private static let pref = "pref"

    static func parse(_ text: String) -> [ContactShare.Card] {
        var cards = [ContactShare.Card]()
        var current: Builder?
        var depth = 0
        for raw in ContentLines.unfold(text, quotedPrintable: true) {
            guard let line = ContentLines.parse(raw) else { continue }
            let isCard = line.rawValue.trimmingCharacters(in: .whitespaces).uppercased() == "VCARD"
            if line.name == "BEGIN", isCard {
                // Eingebettete Karten (vCard 2.1, AGENT) werden übersprungen.
                depth += 1
                if depth == 1 { current = Builder() }
            } else if line.name == "END", isCard {
                if depth == 1, let card = current?.build() { cards.append(card) }
                depth = max(0, depth - 1)
                if depth == 0 { current = nil }
                if cards.count >= maxCards { return cards }
            } else if depth == 1 {
                current?.add(line)
            }
        }
        return cards
    }

    private struct Builder {
        var fn: String?
        var n: ContactShare.Name?
        var org = [String]()
        var title: String?
        var role: String?
        var nickname: String?
        var phones = [(String?, ContactShare.Field)]()
        var emails = [(String?, ContactShare.Field)]()
        var urls = [(String?, ContactShare.Field)]()
        var addresses = [(String?, ContactShare.Address)]()
        var birthday: String?
        var note: String?
        var photo: Data?
        /// Bezeichnungen nach Apple-Art: „item1.X-ABLabel:Büro“ gilt für „item1.TEL:…“.
        var labels = [String: String]()

        mutating func add(_ line: ContentLine) {
            switch line.name {
            case "FN": fn = clean(line.text)
            case "N":
                let c = line.components
                n = .init(family: c.at(0), given: c.at(1), additional: c.at(2), prefix: c.at(3), suffix: c.at(4))
            case "ORG": org = line.components.map(clean).filter { !$0.isEmpty }
            case "TITLE": title = clean(line.text).nilIfEmpty
            case "ROLE": role = clean(line.text).nilIfEmpty
            case "NICKNAME": nickname = line.text.split(separator: ",", omittingEmptySubsequences: false).first.map { clean(String($0)) }?.nilIfEmpty
            case "TEL": Self.append(&phones, line, phoneValue(line.text))
            case "EMAIL":
                let v = trim(line.text)
                Self.append(&emails, line, v.hasPrefix("mailto:") ? String(v.dropFirst(7)) : v)
            case "URL": Self.append(&urls, line, trim(line.text))
            case "ADR":
                guard addresses.count < maxFields else { return }
                let c = line.components.map { String($0.prefix(maxValue)) }
                let a = ContactShare.Address(poBox: c.at(0), extended: c.at(1), street: c.at(2), locality: c.at(3), region: c.at(4), postalCode: c.at(5),
                                             country: c.at(6), types: types(line))
                if !a.isEmpty { addresses.append((line.group, a)) }
            case "BDAY": birthday = date(line.text)
            case "NOTE": note = String(trim(line.text).prefix(maxNote)).nilIfEmpty
            case "PHOTO": if photo == nil { photo = VCardReader.photo(line) }
            case "X-ABLABEL": if let g = line.group { labels[g] = appleLabel(line.text) }
            default: break
            }
        }

        private static func append(_ list: inout [(String?, ContactShare.Field)], _ line: ContentLine, _ value: String) {
            guard !value.isEmpty, list.count < maxFields else { return }
            list.append((line.group, .init(String(value.prefix(maxValue)), types: types(line))))
        }

        func build() -> ContactShare.Card? {
            let tel = unique(preferred(phones.map(labelled))) { digits($0.value) }.map(withoutPref)
            let mail = unique(preferred(emails.map(labelled))) { $0.value.lowercased() }.map(withoutPref)
            let web = unique(urls.map(labelled)) { $0.value }.map(withoutPref)
            let adr = addresses.map { group, address in
                var a = address
                if let label = labelOf(group) {
                    if let types = appleTypes[label.lowercased()] { a.types.formUnion(types) } else { a.label = label }
                }
                a.types.remove(pref)
                return a
            }
            let name = n.flatMap { $0.display.isEmpty ? nil : $0 }
            guard let display = fn?.nilIfEmpty ?? name?.display ?? nickname ?? org.first ?? tel.first?.value ?? mail.first?.value else { return nil }
            return ContactShare.Card(
                formattedName: String(display.prefix(maxValue)), name: name, organization: org.first.map { String($0.prefix(maxValue)) },
                department: String(org.dropFirst().joined(separator: ", ").prefix(maxValue)).nilIfEmpty, title: (title ?? role).map { String($0.prefix(maxValue)) },
                phones: tel, emails: mail, addresses: adr, urls: web, birthday: birthday, note: note, photo: photo)
        }

        private func labelOf(_ group: String?) -> String? {
            group.flatMap { labels[$0] }.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 }
        }

        /// Apples Standard-Bezeichnungen („_$!<Mobile>!$_“) werden zu Arten, eigene bleiben Bezeichnung.
        private func labelled(_ entry: (String?, ContactShare.Field)) -> ContactShare.Field {
            var f = entry.1
            guard let label = labelOf(entry.0) else { return f }
            if let types = appleTypes[label.lowercased()] { f.types.formUnion(types) } else { f.label = label }
            return f
        }

        /// Bevorzugte zuerst, sonst die Reihenfolge der Karte.
        private func preferred(_ list: [ContactShare.Field]) -> [ContactShare.Field] {
            list.filter { $0.types.contains(pref) } + list.filter { !$0.types.contains(pref) }
        }

        private func unique(_ list: [ContactShare.Field], _ key: (ContactShare.Field) -> String) -> [ContactShare.Field] {
            var seen = Set<String>()
            return list.filter { seen.insert(key($0)).inserted }
        }

        private func withoutPref(_ f: ContactShare.Field) -> ContactShare.Field {
            var out = f
            out.types.remove(pref)
            return out
        }
    }

    /// Arten aus TYPE (auch „TYPE=cell,voice“, mehrfach oder nackt wie in 2.1) und PREF (4.0), klein geschrieben.
    private static func types(_ line: ContentLine) -> Set<String> {
        var out = Set<String>()
        for t in (line.params["TYPE"] ?? []).flatMap({ $0.split(separator: ",") }) {
            var type = t.trimmingCharacters(in: .whitespaces).lowercased()
            if type.hasPrefix("x-") { type = String(type.dropFirst(2)) }
            if type.isEmpty || ignoredTypes.contains(type) { continue }
            out.insert(type == "mobile" || type == "iphone" ? "cell" : type)
        }
        if line.param("PREF") != nil { out.insert(pref) }
        return out
    }

    /// Ohne Aussage für die Anzeige.
    private static let ignoredTypes: Set<String> = ["voice", "x400", "msg", "dom", "intl", "postal", "parcel", "internet", "aol", "applelink", "attmail", "cis",
                                                    "eworld", "ibmmail", "mcimail", "powershare", "prodigy", "tlx"]

    private static let appleTypes: [String: Set<String>] = [
        "mobile": ["cell"], "iphone": ["cell"], "home": ["home"], "work": ["work"], "main": ["main"], "homefax": ["home", "fax"],
        "workfax": ["work", "fax"], "otherfax": ["fax"], "pager": ["pager"], "other": ["other"], "homepage": ["home"],
    ]

    /// „_$!<Mobile>!$_“ → „Mobile“; eigene Bezeichnungen bleiben, wie sie sind.
    private static func appleLabel(_ raw: String) -> String {
        var s = trim(raw)
        if s.hasPrefix("_$!<") { s = String(s.dropFirst(4)) }
        if s.hasSuffix(">!$_") { s = String(s.dropLast(4)) }
        return trim(s)
    }

    /// „tel:+49-170-123;ext=5“ → „+49-170-123 ext. 5“.
    private static func phoneValue(_ raw: String) -> String {
        var v = trim(raw)
        if v.hasPrefix("tel:") { v = trim(String(v.dropFirst(4))) }
        guard let ext = v.range(of: ";ext=", options: .caseInsensitive), ext.lowerBound > v.startIndex else { return v }
        return v[..<ext.lowerBound] + " ext. " + v[ext.upperBound...]
    }

    /// Ziffern (und führendes +) einer Nummer – zum Erkennen doppelter Einträge.
    private static func digits(_ number: String) -> String {
        String(number.enumerated().filter { $0.element.isNumber || ($0.element == "+" && $0.offset == 0) }.map(\.element))
    }

    /// Geburtstag: „1990-01-31“, „19900131“ (auch mit Uhrzeit) oder ohne Jahr „--0131“ bzw. „--01-31“.
    private static func date(_ raw: String) -> String? {
        let v = trim(raw).split(separator: "T", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        func valid(_ month: Substring, _ day: Substring) -> Bool { (1...12).contains(Int(month) ?? 0) && (1...31).contains(Int(day) ?? 0) }
        if let m = v.wholeMatch(of: /([0-9]{4})-?([0-9]{2})-?([0-9]{2})/) {
            guard valid(m.2, m.3) else { return nil }
            // Apple schreibt für „ohne Jahr“ 1604 (X-APPLE-OMIT-YEAR).
            return m.1 == "1604" ? "--\(m.2)-\(m.3)" : "\(m.1)-\(m.2)-\(m.3)"
        }
        if let m = v.wholeMatch(of: /--([0-9]{2})-?([0-9]{2})/), valid(m.1, m.2) { return "--\(m.1)-\(m.2)" }
        return nil
    }

    /// Eingebettetes Foto: Base64 (2.1/3.0) oder data:-Adresse (4.0); Adressen im Netz nie.
    private static func photo(_ line: ContentLine) -> Data? {
        let v = line.rawValue.trimmingCharacters(in: .whitespaces)
        var encoded: Substring?
        if v.prefix(5).lowercased() == "data:" {
            guard let comma = v.firstIndex(of: ","), v[..<comma].lowercased().contains("base64") else { return nil }
            encoded = v[v.index(after: comma)...]
        } else if let encoding = line.param("ENCODING")?.uppercased(), encoding == "B" || encoding == "BASE64" {
            encoded = v[...]
        }
        guard let encoded else { return nil }
        // Wie der MIME-Leser von Java: fremde Zeichen zählen nicht, fehlendes „=“ am Ende macht nichts.
        var clean = encoded.utf8.filter { ($0 >= 48 && $0 <= 57) || ($0 >= 65 && $0 <= 90) || ($0 >= 97 && $0 <= 122) || $0 == 43 || $0 == 47 }
        while clean.count % 4 != 0 { clean.append(UInt8(ascii: "=")) }
        guard let data = Data(base64Encoded: Data(clean)), (1...maxPhotoBytes).contains(data.count), MediaSniffer.imageMime(data) != nil else { return nil }
        return data
    }

    private static func trim(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }

    private static func clean(_ s: String) -> String { trim(s.replacingOccurrences(of: "\n", with: " ")) }
}

private extension [String] {
    func at(_ i: Int) -> String { i < count ? self[i].trimmingCharacters(in: .whitespacesAndNewlines) : "" }
}
