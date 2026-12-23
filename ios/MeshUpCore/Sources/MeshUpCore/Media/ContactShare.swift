import Foundation

/// Kontakte teilen mit Auswahl der Felder (ShareContactsScreen und VCard.write der App): je Kontakt Foto, Nummern, E-Mails,
/// Adressen, Firma samt Position, Webseiten und Geburtstag abwählbar; geschrieben als vCard 3.0 wie die App, das Foto
/// (128 px, JPEG – verkleinert die App) als „PHOTO;ENCODING=b;TYPE=JPEG:…“. Passt es nicht in eine Nachricht, gehen die
/// Kontakte ohne Fotos (Cards.prepareContacts).
public enum ContactShare {
    /// Seitenlänge des Fotos beim Teilen (Cards.PHOTO_PX).
    public static let photoPx = 128

    public struct Field: Equatable, Sendable {
        public var value: String
        /// Arten wie in der App: cell, home, work, fax, pager, main, video, text, car (Nummern), home, work (E-Mail, Adresse).
        public var types: Set<String>
        /// Eigene Bezeichnung (X-ABLabel).
        public var label: String?

        public init(_ value: String, types: Set<String> = [], label: String? = nil) {
            self.value = value
            self.types = types
            self.label = label
        }
    }

    public struct Address: Equatable, Sendable {
        public var poBox = ""
        public var extended = ""
        public var street = ""
        public var locality = ""
        public var region = ""
        public var postalCode = ""
        public var country = ""
        public var types: Set<String> = []
        public var label: String?

        public init(poBox: String = "", extended: String = "", street: String = "", locality: String = "", region: String = "",
                    postalCode: String = "", country: String = "", types: Set<String> = [], label: String? = nil) {
            self.poBox = poBox
            self.extended = extended
            self.street = street
            self.locality = locality
            self.region = region
            self.postalCode = postalCode
            self.country = country
            self.types = types
            self.label = label
        }

        /// Zeilen wie auf einem Briefumschlag: Straße, Zusatz, Postfach, „PLZ Ort“, Region, Land.
        public var lines: [String] {
            let city = [postalCode, locality].filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.joined(separator: " ")
            return [street, extended, poBox, city, region, country].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        }

        public var isEmpty: Bool { lines.isEmpty }

        /// Eine Zeile für die Auswahl: „Hauptstr. 1, 10115 Berlin, Deutschland“.
        public var oneLine: String { lines.joined(separator: ", ") }
    }

    public struct Name: Equatable, Sendable {
        public var family = ""
        public var given = ""
        public var additional = ""
        public var prefix = ""
        public var suffix = ""

        public init(family: String = "", given: String = "", additional: String = "", prefix: String = "", suffix: String = "") {
            self.family = family
            self.given = given
            self.additional = additional
            self.prefix = prefix
            self.suffix = suffix
        }

        /// „Dr. Max Peter Mustermann jr.“
        public var display: String {
            [prefix, given, additional, family, suffix].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }.joined(separator: " ")
        }
    }

    /// Ein Kontakt zum Teilen (ContactCard der App).
    public struct Card: Equatable, Sendable {
        public var formattedName: String
        public var name: Name?
        public var organization: String?
        public var department: String?
        public var title: String?
        public var phones: [Field] = []
        public var emails: [Field] = []
        public var addresses: [Address] = []
        public var urls: [Field] = []
        /// „1990-05-17“ bzw. ohne Jahr „--05-17“.
        public var birthday: String?
        public var note: String?
        /// JPEG, schon verkleinert.
        public var photo: Data?

        public init(formattedName: String, name: Name? = nil, organization: String? = nil, department: String? = nil, title: String? = nil,
                    phones: [Field] = [], emails: [Field] = [], addresses: [Address] = [], urls: [Field] = [], birthday: String? = nil,
                    note: String? = nil, photo: Data? = nil) {
            self.formattedName = formattedName
            self.name = name
            self.organization = organization
            self.department = department
            self.title = title
            self.phones = phones
            self.emails = emails
            self.addresses = addresses
            self.urls = urls
            self.birthday = birthday
            self.note = note
            self.photo = photo
        }

        /// Firma und Abteilung in einer Zeile.
        public var company: String? {
            let s = [organization, department].compactMap { $0 }.joined(separator: ", ")
            return s.trimmingCharacters(in: .whitespaces).isEmpty ? nil : s
        }

        /// Erste Nummer bzw. E-Mail-Adresse – für die Karte im Chat.
        public var primary: String? { (phones.first ?? emails.first)?.value }

        /// Wie viele Nummern, Adressen und Webseiten außer [primary] noch darin stecken („+2 weitere“).
        public var moreCount: Int { max(0, phones.count + emails.count + addresses.count + urls.count - (primary != nil ? 1 : 0)) }

        /// Ohne die abgewählten Felder ([off]: „photo“, „p0“ = erste Nummer, „e0“, „a0“, „u0“, „org“, „bday“).
        public func filtered(_ off: Set<String>) -> Card {
            var c = self
            c.phones = phones.enumerated().filter { !off.contains("p\($0.offset)") }.map(\.element)
            c.emails = emails.enumerated().filter { !off.contains("e\($0.offset)") }.map(\.element)
            c.addresses = addresses.enumerated().filter { !off.contains("a\($0.offset)") }.map(\.element)
            c.urls = urls.enumerated().filter { !off.contains("u\($0.offset)") }.map(\.element)
            if off.contains("org") {
                c.organization = nil
                c.department = nil
                c.title = nil
            }
            if off.contains("bday") { c.birthday = nil }
            if off.contains("photo") { c.photo = nil }
            return c
        }
    }

    // ---------------------------------------------------------------- Schreiben

    private static let phoneTypes = ["cell": "CELL", "home": "HOME", "work": "WORK", "fax": "FAX", "pager": "PAGER", "main": "MAIN", "video": "VIDEO",
                                     "text": "TEXT", "car": "CAR"]
    private static let mailTypes = ["home": "HOME", "work": "WORK"]
    private static let typeOrder = ["cell", "home", "work", "fax", "pager", "main", "video", "text", "car"]

    /// vCard 3.0 wie VCard.write der App (Zeilen gefaltet, CRLF).
    public static func write(_ cards: [Card]) -> String {
        var lines = [String]()
        for c in cards {
            lines.append("BEGIN:VCARD")
            lines.append("VERSION:3.0")
            // N ist in 3.0 Pflicht; ohne Aufteilung steht der ganze Name als Vorname da (wie bei WhatsApp).
            let n = c.name ?? Name(given: c.formattedName)
            lines.append("N:" + [n.family, n.given, n.additional, n.prefix, n.suffix].map(Cards.escape).joined(separator: ";"))
            lines.append("FN:" + Cards.escape(c.formattedName))
            if c.organization != nil || c.department != nil {
                lines.append("ORG:" + ([c.organization ?? ""] + (c.department.map { [$0] } ?? [])).map(Cards.escape).joined(separator: ";"))
            }
            if let t = c.title { lines.append("TITLE:" + Cards.escape(t)) }
            var item = 0
            func typed(_ name: String, _ f: Field, _ types: [String]) {
                let params = types.isEmpty ? "" : ";TYPE=" + types.joined(separator: ",")
                if let label = f.label {
                    item += 1
                    lines.append("item\(item).\(name)\(params):" + Cards.escape(f.value))
                    lines.append("item\(item).X-ABLabel:" + Cards.escape(label))
                } else {
                    lines.append("\(name)\(params):" + Cards.escape(f.value))
                }
            }
            for f in c.phones {
                let types = sorted(f.types).compactMap { phoneTypes[$0] }
                typed("TEL", f, types.isEmpty ? ["VOICE"] : types)
            }
            for f in c.emails { typed("EMAIL", f, ["INTERNET"] + sorted(f.types).compactMap { mailTypes[$0] }) }
            for a in c.addresses {
                let types = sorted(a.types).compactMap { mailTypes[$0] }
                let value = [a.poBox, a.extended, a.street, a.locality, a.region, a.postalCode, a.country].map(Cards.escape).joined(separator: ";")
                let params = types.isEmpty ? "" : ";TYPE=" + types.joined(separator: ",")
                if let label = a.label {
                    item += 1
                    lines.append("item\(item).ADR\(params):\(value)")
                    lines.append("item\(item).X-ABLabel:" + Cards.escape(label))
                } else {
                    lines.append("ADR\(params):\(value)")
                }
            }
            for f in c.urls { typed("URL", f, []) }
            if let b = c.birthday { lines.append("BDAY:\(b)") }
            if let note = c.note { lines.append("NOTE:" + Cards.escape(note)) }
            if let photo = c.photo {
                let type = MediaSniffer.imageMime(photo).map { String($0.split(separator: "/").last ?? "jpeg").uppercased() } ?? "JPEG"
                lines.append("PHOTO;ENCODING=b;TYPE=\(type):" + photo.base64EncodedString())
            }
            lines.append("END:VCARD")
        }
        return lines.map(Cards.fold).joined(separator: "\r\n") + (lines.isEmpty ? "" : "\r\n")
    }

    /// Arten in fester Reihenfolge (die App hält sie in der Reihenfolge des Adressbuchs).
    private static func sorted(_ types: Set<String>) -> [String] {
        types.sorted { (typeOrder.firstIndex(of: $0) ?? 99, $0) < (typeOrder.firstIndex(of: $1) ?? 99, $1) }
    }

    /// Kontakte zum Senden (Cards.prepareContacts): höchstens Cards.maxContacts, notfalls ohne Fotos, damit sie in eine Nachricht
    /// passen; nil = leer oder zu groß.
    public static func prepare(_ cards: [Card]) -> String? {
        let chosen = Array(cards.prefix(Cards.maxContacts))
        guard !chosen.isEmpty else { return nil }
        var text = write(chosen)
        if text.utf8.count > Cards.maxCardBytes { text = write(chosen.map { var c = $0; c.photo = nil; return c }) }
        return text.utf8.count > Cards.maxCardBytes ? nil : text
    }
}
