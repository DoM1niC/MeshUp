import PhotosUI
import SwiftUI
import UIKit

/// Chat-Hintergrund (Wallpaper.kt): eigenes Bild, sonst Farbe bzw. die Grundfarbe, darüber auf Wunsch das Muster; im dunklen
/// Design abgedunkelt (0–80 %).
struct ChatWallpaperView: View {
    let chat: String?
    @Environment(\.colorScheme) private var scheme
    @State private var prefs = ChatPreferences.shared
    @State private var image: UIImage?
    var preview: Wallpaper?
    var previewImage: UIImage?

    var body: some View {
        let w = preview ?? prefs.wallpaper(for: chat)
        let own = w.color != 0 && !w.image
        let base = own ? Color(argb: w.color) : MeshTheme.chat.wallpaper
        let dim = scheme == .dark && (w.image || own) ? Double(min(80, w.dim)) / 100 : 0
        ZStack {
            base
            if own { Color.black.opacity(dim) }
            if w.image, let img = previewImage ?? image {
                GeometryReader { geo in
                    Image(uiImage: img).resizable().scaledToFill().frame(width: geo.size.width, height: geo.size.height).clipped()
                }
            } else if w.pattern {
                // Auf eigener Farbe: dunkles Muster auf hellem Grund, helles auf dunklem – so dezent wie im Design.
                WallpaperPattern(color: !own ? MeshTheme.chat.doodle : base.isDark || dim > 0.4 ? .white.opacity(0.05) : .black.opacity(0.07))
            }
            if w.image { Color.black.opacity(dim) }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .task(id: "\(chat ?? "-")/\(prefs.imageVersion)/\(w.image)/\(prefs.hasOwnWallpaper(chat ?? ""))") { load(w) }
    }

    private func load(_ w: Wallpaper) {
        guard w.image, previewImage == nil else { image = nil; return }
        let own = chat.map { prefs.hasOwnWallpaper($0) } ?? false
        let url = ChatPreferences.imageURL(own ? chat : nil)
        image = (try? Data(contentsOf: url)).flatMap(UIImage.init(data:))
    }
}

/// Dezentes Kritzelmuster der App (chatWallpaper): Symbole in versetzten Reihen, je Zelle fest „zufällig“ gedreht und verschoben.
struct WallpaperPattern: View {
    let color: Color
    private static let symbols = ["bubble.left", "heart", "star", "camera", "music.note", "cloud", "pawprint", "birthday.cake", "cup.and.saucer",
                                  "face.smiling", "camera.macro", "sun.max", "headphones"]

    var body: some View {
        Canvas { ctx, size in
            let cell: CGFloat = 58, half: CGFloat = 11
            var row: Int32 = 0
            var y = -cell / 2
            while y < size.height + cell {
                var col: Int32 = 0
                var x = row % 2 == 0 ? -cell / 2 : 0
                while x < size.width + cell {
                    let seed = Int(((row &* 73_856_093) ^ (col &* 19_349_663)).magnitude)
                    if let symbol = ctx.resolveSymbol(id: seed % Self.symbols.count) {
                        var place = ctx
                        place.translateBy(x: x + CGFloat(seed / 13 % 14) - 7 + half, y: y + CGFloat(seed / 17 % 14) - 7 + half)
                        place.rotate(by: .degrees(Double(seed / 7 % 50) - 25))
                        place.draw(symbol, at: .zero)
                    }
                    x += cell
                    col += 1
                }
                y += cell * 0.86
                row += 1
            }
        } symbols: {
            ForEach(Self.symbols.indices, id: \.self) { i in
                Image(systemName: Self.symbols[i]).font(.system(size: 18)).foregroundStyle(color).tag(i)
            }
        }
    }
}

extension Color {
    var isDark: Bool {
        let ui = UIColor(self)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        return 0.299 * r + 0.587 * g + 0.114 * b < 0.5
    }
}

/// „Hintergrund“ – Standard (Einstellungen → Darstellung, [chat] nil) oder je Chat (Chat-Design): Bild aus der Mediathek mit
/// dem Zuschneide-Editor (Seitenverhältnis des Bildschirms), Farbe, Muster an/aus, Abdunkeln im dunklen Design; mit Vorschau.
/// „Standard verwenden“ nimmt beim Chat wieder den aus den Einstellungen.
struct WallpaperEditorView: View {
    @Environment(\.dismiss) private var dismiss
    let chat: String?
    @State private var prefs = ChatPreferences.shared
    @State private var draft = Wallpaper()
    @State private var newImage: UIImage?
    @State private var pick: PhotosPickerItem?
    @State private var cropping: IdentifiedImage?
    @State private var loaded = false

    private static let colors: [UInt32] = [0, 0xFFE5_DDD5, 0xFFD9F2_D0, 0xFFDCE8_F5, 0xFFF5_E6CC, 0xFFF3_D9E1, 0xFFE8_E0F5,
                                           0xFF0B_141A, 0xFF1F_2C34, 0xFF2E_3B4E, 0xFF35_2B3D, 0xFF1E_3A2F]

    var body: some View {
        Form {
            Section {
                ZStack(alignment: .bottom) {
                    ChatWallpaperView(chat: chat, preview: draft, previewImage: newImage)
                    VStack(spacing: 6) {
                        bubble("Hallo! 👋", outgoing: false)
                        bubble("So sieht dein Chat aus.", outgoing: true)
                    }
                    .padding(12)
                }
                .frame(height: 240)
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .listRowInsets(EdgeInsets())
            }
            Section {
                PhotosPicker(selection: $pick, matching: .images) { Label("Bild wählen", systemImage: "photo") }
                if draft.image {
                    Button(role: .destructive) {
                        draft.image = false
                        newImage = nil
                    } label: { Label("Bild entfernen", systemImage: "trash") }
                }
            }
            Section("Farbe") {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 6), spacing: 10) {
                    ForEach(Self.colors, id: \.self) { c in
                        Button {
                            draft.color = c
                            draft.image = false
                            newImage = nil
                        } label: {
                            Circle()
                                .fill(c == 0 ? MeshTheme.chat.wallpaper : Color(argb: c))
                                .overlay(Circle().strokeBorder(draft.color == c && !draft.image ? MeshTheme.accent : Color.secondary.opacity(0.3), lineWidth: draft.color == c && !draft.image ? 3 : 1))
                                .overlay { if c == 0 { Text("Std").font(.caption2).foregroundStyle(.secondary) } }
                                .frame(width: 38, height: 38)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(c == 0 ? String(localized: "Standardfarbe") : String(localized: "Farbe"))
                    }
                }
                ColorPicker("Eigene Farbe", selection: Binding(
                    get: { draft.color == 0 ? MeshTheme.chat.wallpaper : Color(argb: draft.color) },
                    set: { draft.color = $0.argb | 0xFF00_0000; draft.image = false; newImage = nil }
                ), supportsOpacity: false)
            }
            Section {
                Toggle("Muster", isOn: $draft.pattern).disabled(draft.image)
                VStack(alignment: .leading) {
                    Text("Im dunklen Design abdunkeln: \(draft.dim) %")
                    Slider(value: Binding(get: { Double(draft.dim) }, set: { draft.dim = Int($0) }), in: 0...80, step: 5)
                }
            } footer: {
                Text("Gilt nur auf diesem Gerät, für helles und dunkles Design.")
            }
            if let chat, prefs.hasOwnWallpaper(chat) {
                Section {
                    Button("Standard verwenden") {
                        prefs.setWallpaper(nil, for: chat)
                        dismiss()
                    }
                }
            }
        }
        .navigationTitle(chat == nil ? "Chat-Hintergrund" : "Hintergrund")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) { Button("Sichern", action: save) }
        }
        .onAppear {
            guard !loaded else { return }
            loaded = true
            draft = prefs.wallpaper(for: chat)
            if let chat, !prefs.hasOwnWallpaper(chat) { draft.image = false; if prefs.wallpaper.image { draft.color = 0 } }
        }
        .onChange(of: pick) { _, item in
            guard let item else { return }
            Task {
                if let data = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: data) { cropping = IdentifiedImage(image: img) }
                pick = nil
            }
        }
        .fullScreenCover(item: $cropping) { item in
            let screen = UIScreen.main.bounds.size
            CropEditorView(image: item.image, fixedAspect: screen.width / max(1, screen.height), title: "Hintergrund zuschneiden") { result in
                newImage = result
                draft.image = true
            }
        }
    }

    private func bubble(_ text: LocalizedStringKey, outgoing: Bool) -> some View {
        HStack {
            if outgoing { Spacer() }
            Text(text)
                .font(.subheadline)
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(RoundedRectangle(cornerRadius: 16).fill(outgoing ? MeshTheme.accent.opacity(0.25) : Color(.secondarySystemGroupedBackground)))
            if !outgoing { Spacer() }
        }
    }

    private func save() {
        var w = draft
        if let newImage {
            w.image = prefs.storeImage(newImage, for: chat)
        } else if w.image, let chat, !prefs.hasOwnWallpaper(chat) {
            // Bild des Standards übernehmen: kopieren, damit der Chat sein eigenes hat.
            if let data = try? Data(contentsOf: ChatPreferences.imageURL(nil)), let img = UIImage(data: data) { w.image = prefs.storeImage(img, for: chat) }
        }
        if !w.image {
            let hadImage = chat.map { prefs.hasOwnWallpaper($0) && prefs.wallpaper(for: $0).image } ?? prefs.wallpaper.image
            if hadImage { prefs.removeImage(for: chat) }
        }
        if let chat { prefs.setWallpaper(w, for: chat) } else { prefs.wallpaper = w }
        dismiss()
    }
}

/// UIImage für .fullScreenCover(item:).
struct IdentifiedImage: Identifiable {
    let id = UUID()
    let image: UIImage
}
