import MeshUpCore
import SwiftUI
import UIKit

/// „Aus MeshUp teilen“ (share/ShareOut.kt der App): eine Nachricht über das Teilen-Menü von iOS an andere Apps geben.
///
/// Erlaubt: Text, Fotos (mit Bildunterschrift), Sprachnachrichten (Ogg Opus), Dateien und Videos, die ganz auf dem Gerät liegen,
/// Standorte als OpenStreetMap-Link sowie Kontakte und Termine als .vcf bzw. .ics. Nie: Gelöschtes, „Einmal ansehen“,
/// Systemhinweise und Anrufe, Umfragen, Sticker und Sticker-Pakete, Bitten um den Standort.
enum ShareOut {
    /// Kann diese Nachricht überhaupt geteilt werden? Ob eine Datei schon ganz geladen ist, zeigt sich erst beim Teilen.
    static func canShare(_ m: ChatMessage) -> Bool {
        guard !m.deleted, m.kind == .text, m.poll == nil else { return false }
        if let media = m.media {
            if media.viewOnce != nil || media.sticker != nil || media.stickerPack != nil || media.locationRequest != nil { return false }
            if media.voice != nil || media.file != nil || media.location != nil || media.card != nil { return true }
        }
        return m.hasImage || !m.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// Standort als Link, den jede App öffnen kann (ShareOutRules.locationLink).
    static func locationLink(lat: Double, lon: Double) -> String {
        let la = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), lat)
        let lo = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), lon)
        return "https://www.openstreetmap.org/?mlat=\(la)&mlon=\(lo)#map=17/\(la)/\(lo)"
    }

    /// Dateiname für Kontakte bzw. Termin (CardFiles.exportName): ein Name, „3 Kontakte“ bzw. der Titel, höchstens 80 Zeichen.
    static func cardFileName(_ card: MessageMedia.Card, text: String) -> String {
        let names = text.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        let base: String
        if card.isContact {
            base = names.count == 1 ? names[0] : String(localized: "\(names.count) Kontakte")
        } else {
            base = names.first ?? String(localized: "Termin")
        }
        return sanitize(String(base.prefix(80))) + (card.isContact ? ".vcf" : ".ics")
    }

    /// Zeichen, die in Dateinamen stören, werden „_“ (FileTransfers.sanitizeName).
    static func sanitize(_ name: String) -> String {
        let bad = CharacterSet(charactersIn: "/\\:*?\"<>|").union(.controlCharacters)
        let clean = String(name.unicodeScalars.map { bad.contains($0) ? "_" : Character($0) }).trimmingCharacters(in: .whitespaces)
        return clean.isEmpty ? "MeshUp" : clean
    }

    /// Was ins Teilen-Menü geht; nil = jetzt nicht teilbar (Datei noch nicht ganz da, Bild fehlt …).
    static func items(for m: ChatMessage, messenger: Messenger) async -> [Any]? {
        guard canShare(m) else { return nil }
        let caption = m.text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let media = m.media {
            if let location = media.location {
                return ["📍 " + locationLink(lat: location.lat, lon: location.lon)]
            }
            if let card = media.card {
                guard let body = card.vcard ?? card.ics, let url = writeTemp(Data(body.utf8), name: cardFileName(card, text: m.text)) else { return nil }
                return [url]
            }
            if media.voice != nil {
                guard let audio = await messenger.voiceAudio(of: m) else { return nil }
                let name = String(localized: "Sprachnachricht") + " " + stamp(m.sentAt) + ".ogg"
                return writeTemp(audio, name: sanitize(name)).map { [$0] }
            }
            if let file = media.file {
                guard let local = await messenger.fileURL(of: m), let url = linkTemp(local, name: sanitize(file.name)) else { return nil }
                return caption.isEmpty ? [url] : [url, caption]
            }
        }
        if m.hasImage {
            guard let data = await messenger.image(of: m), let url = writeTemp(data, name: "MeshUp " + stamp(m.sentAt) + ".jpg") else { return nil }
            return caption.isEmpty ? [url] : [url, caption]
        }
        return caption.isEmpty ? nil : [m.text]
    }

    /// Öffnet das Teilen-Menü über allem, was gerade zu sehen ist; false, wenn nichts teilbar war.
    @MainActor
    @discardableResult
    static func share(_ m: ChatMessage) async -> Bool {
        guard let messenger = AppModel.shared.messenger, let items = await items(for: m, messenger: messenger) else { return false }
        return present(items)
    }

    /// Was gerade zuoberst zu sehen ist.
    @MainActor
    static var topController: UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        guard var top = (scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.first?.windows.first)?.rootViewController else { return nil }
        while let next = top.presentedViewController, !next.isBeingDismissed { top = next }
        return top
    }

    @MainActor
    @discardableResult
    static func present(_ items: [Any]) -> Bool {
        guard let top = topController, let window = top.view.window else { return false }
        let sheet = UIActivityViewController(activityItems: items, applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = window
        sheet.popoverPresentationController?.sourceRect = CGRect(x: window.bounds.midX, y: window.bounds.midY, width: 0, height: 0)
        sheet.popoverPresentationController?.permittedArrowDirections = []
        top.present(sheet, animated: true)
        return true
    }

    // ---------------------------------------------------------------- Kopien zum Teilen

    /// Eigener Ordner je Teilen unter tmp/share-out; der vorige fliegt dabei raus.
    private static func freshDirectory() -> URL? {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("share-out", isDirectory: true)
        try? FileManager.default.removeItem(at: base)
        let dir = base.appendingPathComponent(UUID().uuidString, isDirectory: true)
        return (try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)) != nil ? dir : nil
    }

    private static func writeTemp(_ data: Data, name: String) -> URL? {
        guard let dir = freshDirectory() else { return nil }
        let url = dir.appendingPathComponent(name)
        return (try? data.write(to: url, options: .completeFileProtection)) != nil ? url : nil
    }

    /// Große Dateien nicht kopieren: fester Verweis unter dem richtigen Namen, sonst eine Kopie.
    private static func linkTemp(_ source: URL, name: String) -> URL? {
        guard let dir = freshDirectory() else { return nil }
        let url = dir.appendingPathComponent(name)
        if (try? FileManager.default.linkItem(at: source, to: url)) != nil { return url }
        return (try? FileManager.default.copyItem(at: source, to: url)) != nil ? url : nil
    }

    private static func stamp(_ ms: Int64) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd HH.mm.ss"
        return f.string(from: Date(timeIntervalSince1970: TimeInterval(ms) / 1000))
    }
}

/// „Teilen“ im Menü einer Nachricht; bei Nachrichten, die nicht nach außen dürfen, nichts.
struct ShareOutButton: View {
    let message: ChatMessage
    @State private var failed = false

    var body: some View {
        if ShareOut.canShare(message) {
            Button {
                Task { @MainActor in
                    // Das Menü erst schließen lassen, sonst kann iOS das Teilen-Menü nicht zeigen.
                    try? await Task.sleep(nanoseconds: 350_000_000)
                    if await !ShareOut.share(message) { ShareOutFailure.shared.show() }
                }
            } label: {
                Label("Teilen", systemImage: "square.and.arrow.up")
            }
        }
    }
}

/// Teilen-Knopf in der Großansicht eines Fotos.
struct SharePhotoButton: View {
    let message: ChatMessage

    var body: some View {
        if ShareOut.canShare(message) {
            Button {
                Task { @MainActor in
                    if await !ShareOut.share(message) { ShareOutFailure.shared.show() }
                }
            } label: {
                Image(systemName: "square.and.arrow.up.circle.fill").font(.largeTitle).foregroundStyle(.white)
            }
            .padding()
            .accessibilityLabel("Teilen")
        }
    }
}

/// „Teilen nicht möglich“ als kurzer Hinweis (share_out_failed der App), etwa wenn die Datei noch nicht geladen ist.
@MainActor
@Observable
final class ShareOutFailure {
    static let shared = ShareOutFailure()
    var showing = false

    func show() { showing = true }
}

/// Hinweis an der Wurzel der App (Intents/AppLinks.swift).
struct ShareOutFailureAlert: ViewModifier {
    @State private var failure = ShareOutFailure.shared

    func body(content: Content) -> some View {
        content.alert("Teilen nicht möglich", isPresented: $failure.showing) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Dateien lassen sich erst teilen, wenn sie ganz geladen sind.")
        }
    }
}
