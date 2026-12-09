import Foundation

/// Kennungen für „Kontakte finden“ (discovery/DiscoveryIds.kt): Telefonnummer (E.164) bzw. E-Mail, als Argon2id-Prüfsumme
/// (Salz „MeshUp-directory/v1“, 8 MiB, 2 Durchläufe) – der Node sieht nie die Nummer selbst.
public enum DiscoveryIds {
    public static let salt = Data("MeshUp-directory/v1".utf8)
    public static let parameters = Argon2id.Parameters(memoryKiB: 8 * 1024, iterations: 2, parallelism: 1)
    public static let hashBytes = 32

    public static func phoneInput(_ e164: String) -> String { "tel:" + e164 }
    public static func emailInput(_ email: String) -> String { "mail:" + email }

    /// Prüfsumme als 64 Hex-Zeichen.
    public static func hash(_ input: String) -> String {
        Argon2id.hash(password: Data(input.utf8), salt: salt, parameters: parameters, length: hashBytes).hex
    }

    /// E-Mail ohne Leerraum am Rand und klein geschrieben; nil, wenn es keine Adresse ist.
    public static func normalizeEmail(_ raw: String) -> String? {
        let email = javaTrim(raw).lowercased()
        guard email.utf16.count <= 254 else { return nil }
        // [^\s@]+@[^\s@]+\.[^\s@]+ über den ganzen Text (\s wie Java: nur ASCII-Leerraum).
        let scalars = Array(email.unicodeScalars)
        guard let at = scalars.firstIndex(of: "@"), at > 0, scalars.filter({ $0 == "@" }).count == 1,
              !scalars.contains(where: isJavaSpace) else { return nil }
        // Ein Punkt mit mindestens einem Zeichen davor und danach.
        let domain = scalars[(at + 1)...]
        guard domain.dropFirst().dropLast().contains(".") else { return nil }
        return email
    }

    /// Telefonnummer → E.164 nach den einfachen Regeln der App (ohne Androids PhoneNumberUtils): „+“ bzw. „00“ am Anfang oder
    /// Verkehrsausscheidungsziffer weg und Ländervorwahl davor. nil, wenn keine plausible Nummer herauskommt.
    public static func normalizePhone(_ raw: String, countryIso: String?) -> String? {
        var text = String(raw.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false).first ?? "")
        text = String(text.split(separator: ",", maxSplits: 1, omittingEmptySubsequences: false).first ?? "")
        text = javaTrim(text.replacingOccurrences(of: "(0)", with: ""))
        if text.isEmpty || text.contains(where: { $0.isLetter }) { return nil }
        let iso = countryIso.map { javaTrim($0).lowercased() }.flatMap { $0.count == 2 ? $0 : nil }
        let digits = String(text.filter { $0.isASCII && $0.isNumber })
        let candidate: String
        if text.hasPrefix("+") {
            candidate = "+" + digits
        } else if digits.hasPrefix("00") {
            candidate = "+" + digits.dropFirst(2)
        } else {
            guard let iso, let country = countries[iso] else { return nil }
            var national = Substring(digits)
            if let trunk = country.trunk, digits.hasPrefix(trunk) { national = national.dropFirst(trunk.count) }
            candidate = "+" + country.code + national
        }
        return isE164(candidate) ? candidate : nil
    }

    /// „+“ und 7 bis 15 Ziffern, ohne führende Null.
    static func isE164(_ s: String) -> Bool {
        let d = s.dropFirst()
        return s.hasPrefix("+") && (7...15).contains(d.count) && d.allSatisfy { $0.isASCII && $0.isNumber } && d.first != "0"
    }

    static func isJavaSpace(_ c: Unicode.Scalar) -> Bool { [0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D].contains(c.value) }

    /// trim() von Java/Kotlin (CharSequence.trim: Leerraum nach isWhitespace).
    static func javaTrim(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }

    private static let countries: [String: (code: String, trunk: String?)] = {
        var m: [String: (String, String?)] = [:]
        func put(_ code: String, _ trunk: String?, _ isos: String...) { for i in isos { m[i] = (code, trunk) } }
        put("1", "1", "us", "ca")
        put("7", "8", "ru", "kz")
        put("30", nil, "gr")
        put("31", "0", "nl")
        put("32", "0", "be")
        put("33", "0", "fr")
        put("34", nil, "es")
        put("36", "06", "hu")
        put("39", nil, "it")
        put("40", "0", "ro")
        put("41", "0", "ch")
        put("43", "0", "at")
        put("44", "0", "gb")
        put("45", nil, "dk")
        put("46", "0", "se")
        put("47", nil, "no")
        put("48", nil, "pl")
        put("49", "0", "de")
        put("61", "0", "au")
        put("64", "0", "nz")
        put("90", "0", "tr")
        put("91", "0", "in")
        put("351", nil, "pt")
        put("352", nil, "lu")
        put("353", "0", "ie")
        put("358", "0", "fi")
        put("359", "0", "bg")
        put("380", "0", "ua")
        put("381", "0", "rs")
        put("385", "0", "hr")
        put("386", "0", "si")
        put("420", nil, "cz")
        put("421", "0", "sk")
        put("423", nil, "li")
        return m
    }()
}

/// Ein Eintrag aus dem Adressbuch: Anzeigename und Nummern bzw. Adressen, wie sie dort stehen.
public struct AddressEntry: Sendable, Equatable {
    public var name: String
    public var phones: [String]
    public var emails: [String]

    public init(name: String, phones: [String] = [], emails: [String] = []) {
        self.name = name
        self.phones = phones
        self.emails = emails
    }
}

/// Vorschlag aus dem Adressbuch (unverifiziert); [ambiguous] = mehrere Konten zu einem Eintrag.
public struct DirectoryMatch: Codable, Sendable, Equatable, Identifiable {
    public var key: String
    public var name: String
    public var ambiguous = false
    /// Node, der den Treffer meldete – darüber ist das Konto erreichbar.
    public var node: String?
    public var id: String { key }
}

/// Abgleich (DirectoryMatching der App).
public enum DirectoryMatching {
    /// Eingaben der Prüfsummen je Eintrag (Index); eigene Kennungen und Unbrauchbares fallen weg.
    public static func inputs(_ entries: [AddressEntry], countryIso: String?, own: Set<String> = []) -> [(input: String, entries: [Int])] {
        var order: [String] = []
        var map: [String: [Int]] = [:]
        for (i, e) in entries.enumerated() {
            let phones = e.phones.compactMap { DiscoveryIds.normalizePhone($0, countryIso: countryIso).map(DiscoveryIds.phoneInput) }
            let emails = e.emails.compactMap { DiscoveryIds.normalizeEmail($0).map(DiscoveryIds.emailInput) }
            for input in phones + emails where !own.contains(input) {
                if map[input] == nil { order.append(input) }
                if map[input]?.contains(i) != true { map[input, default: []].append(i) }
            }
        }
        return order.map { ($0, map[$0] ?? []) }
    }

    /// Vorschläge: ein Schlüssel einmal, mit dem alphabetisch ersten Namen; der eigene nie.
    public static func merge(_ entries: [AddressEntry], inputs: [(input: String, entries: [Int])], hashes: [String: String],
                             found: [String: [(key: String, node: String)]], myKey: String) -> [DirectoryMatch] {
        var keysOfEntry: [Int: Set<String>] = [:]
        var entriesOfKey: [String: [Int]] = [:]
        var nodeOfKey: [String: String] = [:]
        var order: [String] = []
        for (input, indices) in inputs {
            let keys = (hashes[input].flatMap { found[$0] } ?? []).filter { $0.key != myKey && $0.key.isMeshKey }
            for k in keys {
                nodeOfKey[k.key] = nodeOfKey[k.key] ?? k.node
                for i in indices {
                    keysOfEntry[i, default: []].insert(k.key)
                    if entriesOfKey[k.key] == nil { order.append(k.key) }
                    if entriesOfKey[k.key]?.contains(i) != true { entriesOfKey[k.key, default: []].append(i) }
                }
            }
        }
        return order.map { key in
            let indices = entriesOfKey[key] ?? []
            let name = indices.map { DiscoveryIds.javaTrim(entries[$0].name) }.filter { !$0.isEmpty }
                .min { $0.caseInsensitiveCompare($1) == .orderedAscending } ?? ""
            return DirectoryMatch(key: key, name: name, ambiguous: indices.contains { (keysOfEntry[$0]?.count ?? 0) > 1 }, node: nodeOfKey[key])
        }.sorted { $0.name.caseInsensitiveCompare($1.name) == .orderedAscending }
    }
}
