import Foundation
import MeshUpCore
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

    /// Zum Senden: Videos H.264/MP4 in Standardqualität (geht das nicht, unverändert), sonst wie „Dokument“ in der App.
    static func prepare(_ url: URL) async -> FileDraft? {
        if UTType(filenameExtension: url.pathExtension)?.conforms(to: .movie) == true,
           let draft = try? await VideoEncoder.prepare(url, level: .medium) {
            return draft
        }
        return await DocumentFiles.prepare(url)
    }
}
