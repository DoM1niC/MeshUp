import Intents
import MeshUpCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Was beide Teilen-Erweiterungen gemeinsam haben (share/ShareRules der App): höchstens 30 Teile, Vorauswahl aus einem
/// Vorschlag im Teilen-Menü (Direct Share) und das Posten als eigener Status.
enum ShareAdditions {
    /// ShareRules.MAX_ITEMS – wie bei Alben im Chat.
    static let maxItems = 30

    /// Chat, den iOS im Teilen-Menü vorgeschlagen hat (INSendMessageIntent aus Intents/ConversationDonations.swift).
    static func suggestedChat(_ context: NSExtensionContext?) -> String? {
        (context?.intent as? INSendMessageIntent)?.conversationIdentifier
    }
}

/// Eigener Status aus geteilten Inhalten (ShareScreen.openStatus): in „Mein Status“ der Teilen-Erweiterung nur Text oder Fotos
/// ohne Editor; „Als Status teilen“ (StatusShareViewController) nimmt auch Videos und öffnet je den Status-Editor. Dateien gehen
/// nie. Mehrere Fotos werden mehrere Status, der Text ist die Bildunterschrift des ersten.
enum StatusPosting {
    /// ShareRules.canPostStatus ohne Videos.
    static func canPost(text: String, photos: Int, others: Int) -> Bool {
        others == 0 && (photos > 0 || !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }

    /// Postet und liefert, wie viele Status es geworden sind. Fotos: je eines ein Status (nacheinander, wie im Status-Editor der
    /// App) mit seiner Bildunterschrift aus [captions]; fehlt sie, trägt das erste Foto [text].
    @discardableResult
    static func post(text: String, photos: [Data], captions: [String] = [], background: Int = StoryRules.backgrounds[0],
                     with m: Messenger) async -> Int {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if photos.isEmpty {
            guard !text.isEmpty else { return 0 }
            let link = await LinkPreviews.fetch(for: text)
            return (try? await m.postStory(.text(text, background: background, link: link))) != nil ? 1 : 0
        }
        var posted = 0
        for (i, data) in photos.prefix(ShareAdditions.maxItems).enumerated() {
            guard let photo = await Task.detached(operation: { StatusPosting.encode(data) }).value else { continue }
            let own = i < captions.count ? captions[i].trimmingCharacters(in: .whitespacesAndNewlines) : ""
            let caption = !own.isEmpty ? own : (i == 0 && !text.isEmpty ? text : nil)
            var link: LinkPreview?
            if let caption { link = await LinkPreviews.fetch(for: caption) }
            if (try? await m.postStory(.photo(photo.jpeg, width: photo.width, height: photo.height, caption: caption, link: link))) != nil {
                posted += 1
            }
        }
        return posted
    }

    /// Wie StoryPhoto der App (MediaFiles.encodeStory): Transparenz auf Weiß, dann längste Seite 1600 px, bis 350 KiB.
    nonisolated static func encode(_ data: Data) -> PhotoEncoder.Encoded? {
        guard let source = UIImage(data: data), source.size.width > 0, source.size.height > 0 else { return nil }
        let scale = min(1, CGFloat(StoryRules.maxPhotoSide) / max(source.size.width, source.size.height))
        let size = CGSize(width: (source.size.width * scale).rounded(), height: (source.size.height * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let flat = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            source.draw(in: CGRect(origin: .zero, size: size))
        }
        guard let jpeg = flat.jpegData(compressionQuality: 0.95) else { return nil }
        return PhotoEncoder.encode(jpeg)
    }

    /// Farbe eines Texthintergrunds (ARGB mit Vorzeichen).
    static func color(_ argb: Int) -> Color {
        let v = UInt32(bitPattern: Int32(truncatingIfNeeded: argb))
        return Color(red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
    }
}

/// Zeile „Mein Status“ oben in der Auswahl der Chats (ShareScreen: StatusRow).
struct StatusShareRow: View {
    @Binding var isOn: Bool
    let possible: Bool

    var body: some View {
        Button {
            if possible { isOn.toggle() }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "circle.dashed")
                    .font(.title2)
                    .foregroundStyle(possible ? Color.accentColor : .secondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Mein Status").foregroundStyle(possible ? .primary : .secondary)
                    Text(possible ? "Als eigenen Status posten" : "Als Status gehen auf dem iPhone nur Text und Fotos")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                if possible {
                    Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(isOn ? Color.accentColor : .secondary)
                }
            }
        }
        .disabled(!possible)
        .onChange(of: possible) { _, now in if !now { isOn = false } }
    }
}
