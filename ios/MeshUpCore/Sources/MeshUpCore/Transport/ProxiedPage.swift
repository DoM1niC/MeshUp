import Foundation

/// Linkvorschau, solange ein Proxy eingestellt ist ([NetProxy]): LinkPresentation lädt selbst und ginge am Proxy vorbei. Dann lädt
/// die App die Seite über eine Sitzung mit Proxy ([NetProxy.session], ohne Ausweichen auf direkt) und liest Titel und Vorschaubild
/// aus den Open-Graph-Angaben bzw. <title> – wie die App (net/LinkPreviews.kt). Das Bild verkleinert die App (LinkPreviews.swift).
public enum ProxiedPage {
    public static let timeout: TimeInterval = 4
    /// Mehr als den Kopf der Seite braucht es nicht.
    static let maxPage = 512 * 1024
    static let maxImage = 2 * 1024 * 1024

    /// Titel und Bilddaten (unverändert) der Seite [url]; nil, wenn sie nichts davon hergibt oder nicht lädt.
    public static func preview(_ url: URL, session: URLSession = NetProxy.session()) async -> (title: String?, image: Data?)? {
        guard let page = await load(url, session: session, limit: maxPage) else { return nil }
        let html = String(decoding: page, as: UTF8.self)
        let title = meta(html, "og:title") ?? meta(html, "twitter:title") ?? titleTag(html)
        var image: Data?
        if let src = meta(html, "og:image") ?? meta(html, "twitter:image"), let imageURL = URL(string: src, relativeTo: url)?.absoluteURL,
           imageURL.scheme == "https" || imageURL.scheme == "http" {
            image = await load(imageURL, session: session, limit: maxImage)
        }
        guard title != nil || image != nil else { return nil }
        return (title, image)
    }

    private static func load(_ url: URL, session: URLSession, limit: Int) async -> Data? {
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.setValue("text/html,image/*;q=0.9,*/*;q=0.5", forHTTPHeaderField: "Accept")
        guard let (data, response) = try? await session.data(for: request), ((response as? HTTPURLResponse)?.statusCode ?? 0) < 400,
              data.count <= limit else { return nil }
        return data
    }

    /// Inhalt von <meta property|name="[name]" content="…"> (Reihenfolge der Attribute beliebig).
    static func meta(_ html: String, _ name: String) -> String? {
        let pattern = #"<meta\s+[^>]*(?:property|name)\s*=\s*["']"# + NSRegularExpression.escapedPattern(for: name) + #"["'][^>]*>"#
        guard let tagRange = html.range(of: pattern, options: [.regularExpression, .caseInsensitive]) else { return nil }
        let tag = html[tagRange]
        guard let content = tag.range(of: #"content\s*=\s*("[^"]*"|'[^']*')"#, options: [.regularExpression, .caseInsensitive]) else { return nil }
        let value = tag[content].drop { $0 != "\"" && $0 != "'" }.dropFirst().dropLast()
        return clean(String(value))
    }

    static func titleTag(_ html: String) -> String? {
        guard let range = html.range(of: #"<title[^>]*>[^<]*</title>"#, options: [.regularExpression, .caseInsensitive]) else { return nil }
        let tag = html[range]
        guard let open = tag.firstIndex(of: ">"), let close = tag.range(of: "</", options: .backwards) else { return nil }
        return clean(String(tag[tag.index(after: open)..<close.lowerBound]))
    }

    private static func clean(_ s: String) -> String? {
        var out = s
        for (entity, char) in [("&quot;", "\""), ("&#39;", "'"), ("&apos;", "'"), ("&lt;", "<"), ("&gt;", ">"), ("&nbsp;", " "), ("&amp;", "&")] {
            out = out.replacingOccurrences(of: entity, with: char)
        }
        out = out.trimmingCharacters(in: .whitespacesAndNewlines)
        return out.isEmpty ? nil : String(out.prefix(300))
    }
}
