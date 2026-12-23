import CoreText
import MeshUpCore
import SwiftUI
import UIKit

/// Emojis der App (EmojiCatalog, assets/emoji_de.tsv): Gruppe, Emoji, Name und Stichwörter auf Deutsch – dieselbe Datei liegt
/// im Bundle (project.yml), so findet die Suche dieselben Emojis wie auf Android. Nur, was die Emoji-Schrift darstellen kann.
enum StoryEmojiCatalog {
    struct Entry: Sendable {
        let emoji: String
        let group: Int
        let name: String
        let keywords: [String]
    }

    /// Gruppen in der Reihenfolge der Datei (chat_emoji_group_*).
    @MainActor static let groups: [LocalizedStringKey] = ["Smileys & Personen", "Tiere & Natur", "Essen & Trinken", "Aktivitäten", "Reisen & Orte",
                                               "Objekte", "Symbole", "Flaggen"]

    nonisolated static func load() -> [Entry] {
        guard let url = Bundle.main.url(forResource: "emoji_de", withExtension: "tsv"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        let font = CTFontCreateWithName("AppleColorEmoji" as CFString, 20, nil)
        return text.split(separator: "\n").compactMap { line in
            let p = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            guard p.count >= 4, let group = Int(p[0]), supported(p[1], font) else { return nil }
            return Entry(emoji: p[1], group: group, name: p[3], keywords: p.count > 4 ? p[4].split(separator: "|").map(String.init) : [])
        }
    }

    private nonisolated static func supported(_ emoji: String, _ font: CTFont) -> Bool {
        let units = Array(emoji.utf16)
        var glyphs = [CGGlyph](repeating: 0, count: units.count)
        return CTFontGetGlyphsForCharacters(font, units, &glyphs, units.count)
    }

    /// Suche wie in der Tastatur der App: Name beginnt mit … vor Name enthält … vor Stichwort beginnt mit … vor Stichwort enthält …
    static func search(_ all: [Entry], _ query: String) -> [Entry] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased(with: Locale(identifier: "de"))
        guard !q.isEmpty else { return [] }
        let de = Locale(identifier: "de")
        return all.compactMap { e -> (Int, Entry)? in
            let name = e.name.lowercased(with: de)
            let keys = e.keywords.map { $0.lowercased(with: de) }
            if name.hasPrefix(q) { return (0, e) }
            if name.contains(q) { return (1, e) }
            if keys.contains(where: { $0.hasPrefix(q) }) { return (2, e) }
            if keys.contains(where: { $0.contains(q) }) { return (3, e) }
            return nil
        }
        .enumerated()
        .sorted { $0.element.0 != $1.element.0 ? $0.element.0 < $1.element.0 : $0.offset < $1.offset }
        .map(\.element.1)
    }
}

/// Zuletzt verwendete Emojis, neueste zuerst (EmojiRecents der App) – geteilt mit der Teilen-Erweiterung.
enum StoryEmojiRecents {
    private static let key = "emoji.recent"
    static let max = 32

    static func load() -> [String] { (AppGroup.defaults.string(forKey: key) ?? "").split(separator: " ").map(String.init) }

    static func add(_ emoji: String) {
        let list = ([emoji] + load().filter { $0 != emoji }).prefix(max)
        AppGroup.defaults.set(list.joined(separator: " "), forKey: key)
    }
}

/// „Emojis und Sticker“ im Status-Editor (EmojiPickerSheet mit Reiter „Sticker“ der App): Antippen legt das Emoji bzw. den eigenen
/// Sticker aufs Bild.
struct StoryEmojiPicker: View {
    let stickers: [MySticker]
    let stickerImage: (String) async -> UIImage?
    let pickEmoji: (String) -> Void
    let pickSticker: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var tab = 0

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("Emojis und Sticker", selection: $tab) {
                    Text("Emoji").tag(0)
                    Text("Sticker").tag(1)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal)
                .padding(.bottom, 8)
                if tab == 0 { EmojiCatalogView(pick: pickEmoji) } else { stickerGrid }
            }
            .navigationTitle("Emojis und Sticker")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private var stickerGrid: some View {
        let recent = stickers.filter { $0.usedAt > 0 }.sorted { $0.usedAt > $1.usedAt }
        let rest = stickers.filter { $0.usedAt == 0 }
        return ScrollView {
            if stickers.isEmpty {
                ContentUnavailableView("Noch keine Sticker", systemImage: "face.smiling",
                                       description: Text("Erstelle einen aus einem Foto oder füge ein geteiltes Paket hinzu."))
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 76), spacing: 10)], spacing: 10) {
                    ForEach(recent + rest) { s in
                        Button { pickSticker(s.id) } label: { StoryStickerThumb(id: s.id, load: stickerImage) }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Sticker")
                            .accessibilityIdentifier("story.sticker")
                    }
                }
                .padding()
            }
        }
    }
}

/// Suche, „Zuletzt verwendet“ und alle Gruppen – im Status-Editor und für Reaktionen im Feed. [accepts] lässt nur Emojis zu, die
/// dort auch gehen (Reaktionen im Feed: keine Tastenkappen wie 1️⃣).
struct EmojiCatalogView: View {
    var accepts: (String) -> Bool = { _ in true }
    /// Suchfeld in Arbeit bzw. verlassen (Emoji-Fach unter der Eingabe).
    var onSearch: ((Bool) -> Void)?
    let pick: (String) -> Void
    @FocusState private var searching: Bool
    @State private var all: [StoryEmojiCatalog.Entry] = []
    @State private var recents = StoryEmojiRecents.load()
    @State private var query = ""

    private let columns = [GridItem(.adaptive(minimum: 44), spacing: 4)]

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("Emoji suchen", text: $query).focused($searching)
            }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(Color(.tertiarySystemFill), in: Capsule())
                .onChange(of: searching) { _, on in onSearch?(on) }
                .padding(.horizontal)
                .padding(.bottom, 6)
                .accessibilityIdentifier("story.emoji.search")
            ScrollView {
                if !query.trimmingCharacters(in: .whitespaces).isEmpty {
                    let found = StoryEmojiCatalog.search(all, query)
                    if found.isEmpty {
                        Text("Keine Emojis gefunden").foregroundStyle(.secondary).padding(.top, 24)
                    } else {
                        grid(found.map(\.emoji))
                    }
                } else {
                    LazyVStack(alignment: .leading, spacing: 8, pinnedViews: []) {
                        let recents = recents.filter(accepts)
                        if !recents.isEmpty {
                            header("Zuletzt verwendet")
                            grid(recents)
                        }
                        ForEach(StoryEmojiCatalog.groups.indices, id: \.self) { g in
                            let list = all.filter { $0.group == g }.map(\.emoji)
                            if !list.isEmpty {
                                header(StoryEmojiCatalog.groups[g])
                                grid(list)
                            }
                        }
                    }
                }
            }
        }
        .task {
            all = await Task.detached { StoryEmojiCatalog.load() }.value.filter { accepts($0.emoji) }
        }
    }

    private func header(_ title: LocalizedStringKey) -> some View {
        Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(.secondary).padding(.horizontal).padding(.top, 6)
    }

    private func grid(_ list: [String]) -> some View {
        LazyVGrid(columns: columns, spacing: 4) {
            ForEach(Array(list.enumerated()), id: \.offset) { _, e in
                Button {
                    StoryEmojiRecents.add(e)
                    pick(e)
                } label: {
                    Text(e).font(.system(size: 32)).frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("story.emoji")
            }
        }
        .padding(.horizontal, 8)
    }
}

/// Ein beliebiges Emoji wählen (Reaktion im Feed: „Beliebiges Emoji“) – derselbe Katalog wie im Status-Editor, ohne Sticker.
struct EmojiPickerSheet: View {
    let title: LocalizedStringKey
    var accepts: (String) -> Bool = { _ in true }
    let pick: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            EmojiCatalogView(accepts: accepts) { emoji in
                dismiss()
                pick(emoji)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

/// Vorschaubild eines eigenen Stickers.
private struct StoryStickerThumb: View {
    let id: String
    let load: (String) async -> UIImage?
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() } else { Color.secondary.opacity(0.15) }
        }
        .frame(width: 76, height: 76)
        .task(id: id) { image = await load(id) }
    }
}
