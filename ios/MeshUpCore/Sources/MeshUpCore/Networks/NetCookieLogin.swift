import Foundation

/// Cookie-Login über eine Bridge (Bridge-Link 1.11, cookielogin.v1; networks/CookieLogin.kt der App) – die Regeln ohne
/// Oberfläche: Welche Werte gebraucht werden und woher sie kommen, sagt die Bridge je Feld (NetLoginField.sources). Die
/// Web-Ansicht der App sammelt Cookies und localStorage; Kopfzeilen und Inhalte von Anfragen schneidet ein Skript auf der Seite
/// mit (NetCookieScripts.swift), denn WKWebView zeigt sie der App nicht.
public enum NetCookieLogin {
    public static let cookie = "cookie"
    public static let localStorage = "local_storage"
    public static let requestHeader = "request_header"
    public static let requestBody = "request_body"

    /// Werte je Feld-ID: zuerst das Ergebnis von extractJs ([extracted]), sonst die erste Quelle des Felds mit gültigem Wert.
    public static func collect(_ fields: [NetLoginField], extracted: [String: String] = [:],
                               cookie: (String, String?) -> String?, localStorage: (String) -> String?,
                               captured: [String: String] = [:]) -> [String: String] {
        var out = [String: String]()
        for f in fields {
            if let v = extracted[f.id], !v.isBlank, valid(f, v) {
                out[f.id] = v
                continue
            }
            for s in f.sources {
                let value: String?
                switch s.type {
                case Self.cookie: value = cookie(s.name, s.cookieDomain.flatMap { $0.isBlank ? nil : $0 })
                case Self.localStorage: value = localStorage(s.name)
                case Self.requestHeader, Self.requestBody: value = captured[capturedKey(s.type, s.name, s.requestUrlRegex)]
                default: value = nil
                }
                if let value, !value.isBlank, valid(f, value) {
                    out[f.id] = value
                    break
                }
            }
        }
        return out
    }

    /// Muster des Felds (Regex der Bridge, ganzer Wert); ein unlesbares Muster prüft nichts.
    public static func valid(_ f: NetLoginField, _ value: String) -> Bool {
        guard let pattern = f.pattern, !pattern.isBlank else { return true }
        guard let re = try? NSRegularExpression(pattern: pattern) else { return true }
        let range = NSRange(value.startIndex..., in: value)
        guard let m = re.firstMatch(in: value, options: [.anchored], range: range) else { return false }
        return m.range == range
    }

    /// Pflichtfelder ohne gültigen Wert.
    public static func missing(_ fields: [NetLoginField], _ values: [String: String]) -> [NetLoginField] {
        fields.filter { f in f.required && (values[f.id].map { $0.isBlank || !valid(f, $0) } ?? true) }
    }

    /// Reicht es zum Absenden? Alle Pflichtfelder da – und gibt es keine, wenigstens ein Wert.
    public static func complete(_ fields: [NetLoginField], _ values: [String: String]) -> Bool {
        missing(fields, values).isEmpty && (fields.contains { $0.required } || fields.contains { !(values[$0.id] ?? "").isBlank })
    }

    /// Ist die Seite dort, wo die Bridge die Anmeldung als fertig ansieht (waitForUrl, Regex irgendwo in der Adresse)?
    public static func urlMatches(_ pattern: String?, _ url: String?) -> Bool {
        guard let pattern, !pattern.isBlank else { return true }
        guard let url, !url.isBlank, let re = try? NSRegularExpression(pattern: pattern) else { return false }
        return re.firstMatch(in: url, range: NSRange(url.startIndex..., in: url)) != nil
    }

    /// Cookie-Kopfzeile („a=1; b=2“) → Name → Wert (Wert ab dem ersten „=“).
    public static func parseCookieHeader(_ text: String?) -> [String: String] {
        guard var t = text?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty else { return [:] }
        for prefix in ["Cookie:", "cookie:"] where t.hasPrefix(prefix) { t.removeFirst(prefix.count) }
        var out = [String: String]()
        for part in t.split(separator: ";") {
            guard let eq = part.firstIndex(of: "="), eq != part.startIndex else { continue }
            let name = part[..<eq].trimmingCharacters(in: .whitespaces)
            guard !name.isEmpty, !name.contains(where: \.isWhitespace) else { continue }
            var value = part[part.index(after: eq)...].trimmingCharacters(in: .whitespaces)
            if value.count >= 2, value.hasPrefix("\""), value.hasSuffix("\"") { value = String(value.dropFirst().dropLast()) }
            out[name] = value
        }
        return out
    }

    /// Von Hand eingefügte Cookies: Kopfzeile, Tabelle der Entwicklerwerkzeuge (Name⇥Wert …), cookies.txt (sieben Spalten) und
    /// JSON-Exporte ([{"name":…,"value":…}] bzw. {"name": "value"}).
    public static func parsePasted(_ text: String?) -> [String: String] {
        guard let t = text?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty else { return [:] }
        if t.hasPrefix("[") || t.hasPrefix("{"), let parsed = parseJSON(t) { return parsed }
        let lines = t.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: CharacterSet(charactersIn: "\r")) }
            .filter { !$0.isBlank && !$0.hasPrefix("# ") && !$0.hasPrefix("#\t") }
        if lines.contains(where: { $0.contains("\t") }) {
            var out = [String: String]()
            for line in lines {
                var l = line
                if l.hasPrefix("#HttpOnly_") { l.removeFirst("#HttpOnly_".count) }
                let cols = l.components(separatedBy: "\t")
                let trimmed = cols.map { $0.trimmingCharacters(in: .whitespaces) }
                if cols.count == 7, trimmed[4].allSatisfy({ $0.isNumber || $0 == "-" }) {
                    out[trimmed[5]] = trimmed[6]
                } else if cols.count >= 2, !trimmed[0].isEmpty, trimmed[0].lowercased() != "name" {
                    out[trimmed[0]] = trimmed[1]
                }
            }
            return out.filter { !$0.key.isEmpty }
        }
        return parseCookieHeader(lines.joined(separator: "; "))
    }

    private static func parseJSON(_ text: String) -> [String: String]? {
        guard let any = try? JSONSerialization.jsonObject(with: Data(text.utf8)) else { return nil }
        var out = [String: String]()
        if let list = any as? [Any] {
            for item in list {
                guard let o = item as? [String: Any], let name = o["name"] as? String, let value = o["value"] as? String else { continue }
                out[name] = value
            }
        } else if let o = any as? [String: Any] {
            for (k, v) in o { if let s = v as? String { out[k] = s } }
        } else {
            return nil
        }
        return out
    }

    /// Werte aus dem Formular „von Hand“: je Feld der Eintrag dort, sonst aus den eingefügten Cookies (über die Namen der
    /// Quellen des Felds, sonst seine ID).
    public static func fromManual(_ fields: [NetLoginField], perField: [String: String], pasted: [String: String]) -> [String: String] {
        var out = [String: String]()
        for f in fields {
            if let typed = perField[f.id]?.trimmingCharacters(in: .whitespacesAndNewlines), !typed.isEmpty {
                out[f.id] = typed
                continue
            }
            let names = f.sources.filter { $0.type == Self.cookie || $0.type == Self.localStorage }.map(\.name) + [f.id]
            if let value = names.lazy.compactMap({ pasted[$0] }).first(where: { !$0.isBlank }) { out[f.id] = value }
        }
        return out
    }

    /// Für die Anleitung „von Hand“: woher ein Feld kommt (Cookie-Namen mit Domain, localStorage-Schlüssel, Kopfzeile).
    public static func describeSources(_ f: NetLoginField) -> [(type: String, text: String)] {
        f.sources.filter { [Self.cookie, Self.localStorage, Self.requestHeader].contains($0.type) }.map { s in
            let domain = (s.cookieDomain ?? "").trimmingCharacters(in: .whitespaces)
            return (s.type, domain.isEmpty ? s.name : "\(s.name) (\(domain.drop { $0 == "." }))")
        }
    }

    /// Werte in der Reihenfolge der Felder (für NetLoginSubmit.cookies). Nennt die Bridge keine Felder (älteres Gateway), alles
    /// Gefundene, wie es ist.
    public static func ordered(_ fields: [NetLoginField], _ values: [String: String]) -> [NetKeyValue] {
        if fields.isEmpty { return values.sorted { $0.key < $1.key }.map { NetKeyValue(key: $0.key, value: $0.value) } }
        return fields.compactMap { f in values[f.id].map { NetKeyValue(key: f.id, value: $0) } }
    }
}

private extension String {
    var isBlank: Bool { trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}
