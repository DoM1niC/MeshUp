import Foundation

/// Links in Chat-Texten wie LinkFinder der App (net/Links.kt): mit Schema („https://…“, „meshup://…“), mit „www.“ oder als
/// nackte Domain mit bekannter Endung („3dns.eu“, „example.com/pfad“). Satz- und Anführungszeichen am Ende gehören nicht dazu,
/// eine „)“ nur, wenn sie eine „(“ im Link schließt. Ohne Schema wird „https://“ ergänzt. Stellen in UTF-16.
public enum ChatLinks {
    private static let scheme = try! NSRegularExpression(
        pattern: #"(?<![\p{L}\p{N}+.-])([a-z][a-z0-9+.-]*)://[^\s\p{Z}\p{Cc}\p{Cf}\p{So}<>"]+"#, options: [.caseInsensitive])
    private static let bare = try! NSRegularExpression(
        pattern: #"(?<![\p{L}\p{N}@._/-])((?:[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?\.)+(\p{L}{2,24}))(?![\p{L}\p{N}@-])"#
            + #"(?::\d{1,5})?(?:[/?#][^\s\p{Z}\p{Cc}\p{Cf}\p{So}<>"]*)?"#)
    private static let clickable: Set<String> = ["http", "https", "meshup"]
    private static let trailing = Set(".,!?:;'\"»«“”„‘’‚‹›…".utf16)

    /// Bekannte Endungen: alle Länderkürzel plus gängige allgemeine (wie TLDS der App).
    static let tlds: Set<String> = Set(Locale.Region.isoRegions.map { $0.identifier.lowercased() }.filter { $0.count == 2 && $0.allSatisfy(\.isLetter) })
        .union([
            "uk", "eu", "su",
            "com", "net", "org", "info", "biz", "edu", "gov", "int", "mil", "name", "pro", "mobi", "aero", "asia", "cat",
            "coop", "jobs", "museum", "travel", "app", "dev", "page", "xyz", "online", "site", "website", "web", "shop",
            "store", "tech", "cloud", "blog", "news", "wiki", "live", "digital", "email", "media", "social", "games",
            "design", "agency", "studio", "services", "solutions", "network", "systems", "software", "support", "center",
            "company", "group", "club", "today", "world", "life", "family", "art", "photo", "photography", "music",
            "video", "events", "academy", "school", "berlin", "hamburg", "koeln", "cologne", "bayern", "nrw", "ruhr",
            "saarland", "wien", "tirol", "swiss", "gmbh", "top", "vip", "one", "ltd", "inc", "llc", "eco", "bio",
            "green", "space", "zone", "link", "click", "chat", "love", "fun", "team", "work", "works", "run", "host",
            "hosting", "server", "domains", "codes", "computer", "technology", "consulting", "energy",
            "health", "care", "law", "legal", "bank", "finance", "money", "insurance", "immo", "haus", "auto", "car",
            "bike", "taxi", "hotel", "restaurant", "bar", "pizza", "cafe", "beer", "wine", "kitchen", "garden", "tours",
            "camp", "land", "city", "town", "earth", "global", "international", "foundation", "charity", "ngo", "church",
            "porn", "sex", "xxx", "onion",
        ])

    /// Alle Links, nach Lage sortiert.
    public static func find(_ text: String) -> [TextFormat.Link] {
        let ns = text as NSString
        let whole = NSRange(location: 0, length: ns.length)
        var links = [TextFormat.Link]()
        var schemeRanges = [NSRange]()
        for m in scheme.matches(in: text, range: whole) {
            schemeRanges.append(m.range)
            let sch = ns.substring(with: m.range(at: 1)).lowercased()
            guard clickable.contains(sch) else { continue }
            let raw = trimTrailing(ns.substring(with: m.range))
            let url = sch + String(raw.dropFirst(sch.count))
            if sch != "meshup", !(host(url)?.contains(where: { $0.isLetter || $0.isNumber }) ?? false) { continue }
            links.append(TextFormat.Link(start: m.range.location, end: m.range.location + raw.utf16.count, url: url))
        }
        for m in bare.matches(in: text, range: whole) {
            if schemeRanges.contains(where: { NSLocationInRange(m.range.location, $0) }) { continue }
            let tld = ns.substring(with: m.range(at: 2)).lowercased()
            guard tlds.contains(tld) else { continue }
            let raw = trimTrailing(ns.substring(with: m.range))
            links.append(TextFormat.Link(start: m.range.location, end: m.range.location + raw.utf16.count, url: "https://" + raw))
        }
        return links.sorted { $0.start < $1.start }
    }

    /// Erste Web-Adresse (für die Linkvorschau).
    public static func firstWebURL(_ text: String) -> String? {
        find(text).first { $0.url.lowercased().hasPrefix("http://") || $0.url.lowercased().hasPrefix("https://") }?.url
    }

    static func trimTrailing(_ candidate: String) -> String {
        let u = Array(candidate.utf16)
        var extraParens = u.filter { $0 == 0x29 }.count - u.filter { $0 == 0x28 }.count
        var extraBrackets = u.filter { $0 == 0x5D }.count - u.filter { $0 == 0x5B }.count
        var end = u.count
        loop: while end > 0 {
            let c = u[end - 1]
            if trailing.contains(c) {
                // Satzzeichen: weg.
            } else if c == 0x29 {
                if extraParens > 0 { extraParens -= 1 } else { break loop }
            } else if c == 0x5D {
                if extraBrackets > 0 { extraBrackets -= 1 } else { break loop }
            } else {
                break loop
            }
            end -= 1
        }
        return String(decoding: u[..<end], as: UTF16.self)
    }

    private static func host(_ url: String) -> String? {
        guard let r = url.range(of: "://") else { return nil }
        let rest = url[r.upperBound...]
        let end = rest.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) ?? rest.endIndex
        var hostAndPort = String(rest[..<end])
        if let at = hostAndPort.lastIndex(of: "@") { hostAndPort = String(hostAndPort[hostAndPort.index(after: at)...]) }
        let h = hostAndPort.hasPrefix("[") ? String(hostAndPort.prefix { $0 != "]" }) + "]" : String(hostAndPort.prefix { $0 != ":" })
        let trimmed = h.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        return trimmed.isEmpty ? nil : trimmed
    }
}
