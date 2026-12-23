import Foundation
import MeshUpCore
import Observation

/// Was das Gerät für die Zeile einer Datei-Nachricht aus der fertigen Datei liest (FileDetails.kt der App): Titel und Interpret von
/// Musik, Namen bzw. Titel einer .vcf- bzw. .ics-Datei. Chatliste, Zitat, Antwortleiste und Angepinntes zeigen dann „🎵 Titel –
/// Interpret“ statt des Dateinamens. Gelesen wird einmal je Datei, gemerkt nur im Speicher.
@MainActor
@Observable
final class FileLabels {
    static let shared = FileLabels()
    private var known = [String: FileDetails]()
    /// Zuletzt versucht: Eine noch nicht ganz geladene Datei wird frühestens nach ein paar Sekunden wieder angesehen.
    @ObservationIgnored private var tried = [String: Date]()

    /// Gemerkt; sonst nil, und das Lesen beginnt im Hintergrund.
    func details(_ m: ChatMessage) -> FileDetails? {
        guard let file = m.media?.file, m.media?.viewOnce == nil, file.readsDetails, m.text.allSatisfy(\.isWhitespace) else { return nil }
        if let d = known[file.fileId] { return d }
        guard tried[file.fileId].map({ $0.timeIntervalSinceNow < -5 }) ?? true else { return nil }
        tried[file.fileId] = Date()
        Task {
            guard let url = await AppModel.shared.fileURL(m) else { return }
            await read(file, url)
        }
        return nil
    }

    /// Die Datei ist da (aus der Blase).
    func loaded(_ file: MessageMedia.FileRef, _ url: URL) async -> FileDetails? {
        if let d = known[file.fileId] { return d }
        return await read(file, url)
    }

    @discardableResult
    private func read(_ file: MessageMedia.FileRef, _ url: URL) async -> FileDetails? {
        // Fertige Dateien ändern sich nicht mehr: Was nichts hergibt, wird nicht noch einmal gelesen.
        tried[file.fileId] = .distantFuture
        var details: FileDetails?
        if Cards.isCardFile(name: file.name, mime: file.mime, size: file.size) {
            let (name, mime) = (file.name, file.mime)
            details = await Task.detached {
                guard let data = try? Data(contentsOf: url), let (summary, card) = Cards.file(data, name: name, mime: mime) else { return nil }
                return FileDetails(contact: card.isContact, cardText: summary)
            }.value
        } else if file.isAudio {
            let tags = await AudioFileInfo.titleAndArtist(url)
            if tags.title != nil || tags.artist != nil { details = FileDetails(title: tags.title, artist: tags.artist) }
        }
        if let details { known[file.fileId] = details }
        return details
    }
}
