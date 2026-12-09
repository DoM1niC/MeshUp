import Foundation
import MeshUpCore
import UIKit
import UniformTypeIdentifiers

/// Dateien und Videos aus dem Teilen-Menü (Erweiterung MeshUpShare): erkennen, in eine eigene Kopie laden, fürs Senden
/// vorbereiten (Videos wie in der App umgewandelt, Rest unverändert mit Vorschaubild bzw. Cover). Liefern kann sie danach die
/// App selbst – Datei und Manifest liegen im gemeinsamen Bereich.
@MainActor
enum SharedFiles {
    /// Typ, unter dem [provider] als Datei kommt; nil = Foto, Link oder Text (das erledigt die Erweiterung wie bisher).
    static func fileType(_ provider: NSItemProvider) -> UTType? {
        let types = provider.registeredContentTypes
        // Fotos und Web-Links (Safari bringt dazu manchmal Archive bzw. Property-Listen mit) bleiben, wie sie sind.
        if types.contains(where: { $0.conforms(to: .image) || ($0.conforms(to: .url) && !$0.conforms(to: .fileURL)) }) { return nil }
        if let movie = types.first(where: { $0.conforms(to: .movie) }) { return movie }
        return types.first { t in
            guard t.conforms(to: .data), !t.conforms(to: .url) else { return false }
            // Kontakte und Termine sind Text, gehen aber als Karte (sendFile erkennt .vcf/.ics).
            return !t.conforms(to: .text) || t.conforms(to: .vCard) || t.conforms(to: .calendarEvent)
        }
    }

    /// Eigene Kopie der Datei (die vom System gilt nur im Rückruf).
    static func load(_ provider: NSItemProvider, type: UTType) async -> URL? {
        let suggestedName = provider.suggestedName
        return await withCheckedContinuation { (c: CheckedContinuation<URL?, Never>) in
            _ = provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { url, _ in
                guard let url else { return c.resume(returning: nil) }
                var name = url.lastPathComponent
                if let suggested = suggestedName, !suggested.isEmpty {
                    let ext = url.pathExtension.isEmpty ? (type.preferredFilenameExtension ?? "") : url.pathExtension
                    name = (suggested as NSString).pathExtension.isEmpty && !ext.isEmpty ? "\(suggested).\(ext)" : suggested
                }
                let dir = FileManager.default.temporaryDirectory.appendingPathComponent("share-\(UUID().uuidString)", isDirectory: true)
                let target = dir.appendingPathComponent(name)
                do {
                    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                    try FileManager.default.copyItem(at: url, to: target)
                    c.resume(returning: target)
                } catch {
                    c.resume(returning: nil)
                }
            }
        }
    }

    /// Zum Senden: Videos H.264/MP4 in der gewählten Qualität ([level], „Original“ unverändert; geht das Umwandeln nicht, ebenfalls
    /// unverändert), sonst wie „Dokument“ in der App. [caption] = Bildunterschrift.
    static func prepare(_ url: URL, level: PhotoQuality.Level = .medium, caption: String = "") async -> FileDraft? {
        if isMovie(url), let draft = try? await VideoEncoder.prepare(url, level: level, caption: caption) {
            return draft
        }
        var draft = await DocumentFiles.prepare(url)
        draft?.caption = caption
        return draft
    }

    /// Foto in Originalqualität als Datei (PickedMedia.prepare mit ORIGINAL): unverändert, mit Vorschaubild und Maßen.
    static func originalPhoto(_ data: Data, type: UTType, caption: String) -> FileDraft? {
        let ext = type.preferredFilenameExtension ?? "jpg"
        let name = "IMG_\(Date().formatted(.iso8601.year().month().day().dateSeparator(.omitted)))_\(UUID().uuidString.prefix(6)).\(ext)"
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("share-\(UUID().uuidString)", isDirectory: true)
        let url = dir.appendingPathComponent(name)
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try data.write(to: url)
        } catch {
            return nil
        }
        let image = UIImage(data: data)
        return FileDraft(url: url, name: name, mime: type.preferredMIMEType ?? "image/jpeg", caption: caption,
                         thumbnail: image.flatMap { PhotoQuality.thumbnail($0) },
                         width: image.map { Int($0.size.width * $0.scale) } ?? 0, height: image.map { Int($0.size.height * $0.scale) } ?? 0)
    }

    static func isMovie(_ url: URL) -> Bool {
        UTType(filenameExtension: url.pathExtension)?.conforms(to: .movie) == true
    }
}
