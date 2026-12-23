import MeshUpCore
import SwiftUI

extension Color {
    /// ARGB mit Vorzeichen wie Kotlins Int (Hintergrund eines Textstatus); durchsichtig = die erste Farbe der Palette.
    init(storyARGB value: Int) {
        var u = UInt32(bitPattern: Int32(truncatingIfNeeded: value))
        if u >> 24 == 0 { u = UInt32(bitPattern: Int32(truncatingIfNeeded: StoryRules.backgrounds[0])) }
        self.init(.sRGB, red: Double((u >> 16) & 0xFF) / 255, green: Double((u >> 8) & 0xFF) / 255, blue: Double(u & 0xFF) / 255,
                  opacity: Double(u >> 24) / 255)
    }
}

extension Color {
    /// Schrift und Symbole auf einem Textstatus (StoryContrast.textColor): weiß, auf hellem Grund (etwa Gelb aus WhatsApp) dunkel.
    static func storyInk(on background: Int) -> Color {
        StoryContrast.isLight(background) ? Color(red: 0x1C / 255, green: 0x1C / 255, blue: 0x1C / 255) : .white
    }
}

/// Textstatus wie TextStoryLayout der App: Text (weiß, auf Hellem dunkel) mittig auf dem Hintergrund, Größe nach Länge (bis 40 Zeichen 38 pt, bis 120
/// 30, bis 300 24, sonst 19) mal der gewählten Größe, dann kleiner, bis er passt. [compact] = kleine Vorschau.
struct TextStoryView: View {
    let text: String
    let background: Int
    let font: Int
    var textScale: Float = 1
    var compact = false
    /// Im Betrachter: formatiert, mit Links und Erwähnungen (Status/StoryMentionText.swift) in der Schrift des Status.
    var rich: (((Font.Weight?) -> Font) -> AttributedString)?

    var body: some View {
        ZStack {
            Color(storyARGB: background)
            Group {
                if let rich { Text(rich { TextStoryView.font(font, size: size, weight: $0) }) } else { Text(text) }
            }
                .font(TextStoryView.font(font, size: size))
                .lineSpacing(size * 0.2)
                .foregroundStyle(Color.storyInk(on: background))
                .tint(Color.storyInk(on: background))
                .multilineTextAlignment(.center)
                .minimumScaleFactor(0.2)
                .padding(.horizontal, compact ? 6 : 32)
                .padding(.vertical, compact ? 6 : 96)
        }
    }

    private var size: CGFloat {
        let n = text.count
        let base: CGFloat = n <= 40 ? 38 : n <= 120 ? 30 : n <= 300 ? 24 : 19
        return (compact ? base * 0.3 : base) * CGFloat(StoryRules.textScale(textScale))
    }

    /// Schriften (StoryViewerScreen): 0 normal, 1 mit Serifen, 2 Handschrift.
    /// [weight]: andere Stärke (Erwähnungen im Betrachter), nil = die der Schrift.
    static func font(_ font: Int, size: CGFloat, weight: Font.Weight? = nil) -> Font {
        switch font {
        case 1: return .system(size: size, weight: weight ?? .regular, design: .serif)
        case 2: return .custom("BradleyHandITCTT-Bold", size: size)
        default: return .system(size: size, weight: weight ?? .medium)
        }
    }
}

/// Kleine Vorschau eines Status (Antwort-Zitat, geteilter Status): Foto bzw. Vorschaubild oder der Textstatus.
struct StoryPreview: View {
    let story: Story
    @State private var image: UIImage?

    var body: some View {
        Group {
            if story.kind == StoryKind.text {
                TextStoryView(text: story.text ?? "", background: story.background, font: story.font, textScale: story.textScale, compact: true)
            } else if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Rectangle().fill(Color(.tertiarySystemFill))
            }
        }
        .overlay {
            if story.kind == StoryKind.video { Image(systemName: "play.fill").foregroundStyle(.white).shadow(radius: 2) }
        }
        .task(id: story.id) {
            if story.kind != StoryKind.text && story.hasImage { image = await StatusModel.shared.image(story.id) }
        }
    }
}

/// Antwort auf einen Status in der Blase: Vorschau und „Status“ – angetippt öffnet er sich, solange es ihn gibt.
struct StoryQuote: View {
    let storyId: String
    let author: String
    let outgoing: Bool

    var body: some View {
        let story = StatusModel.shared.replied(storyId, author: author)
        Button {
            if let story { StatusModel.shared.open(author: story.author, start: story.id) }
        } label: {
            HStack(spacing: 6) {
                Rectangle().fill(.tint).frame(width: 3)
                VStack(alignment: .leading, spacing: 1) {
                    Text(outgoing ? "Status von \(AppModel.shared.name(of: author))" : "Dein Status").font(.caption.bold()).foregroundStyle(.tint)
                    Text(story.map(StoryQuote.summary) ?? String(localized: "Status nicht mehr verfügbar"))
                        .font(.caption).lineLimit(2).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                if let story {
                    StoryPreview(story: story).frame(width: 36, height: 48).clipShape(RoundedRectangle(cornerRadius: 4))
                }
            }
            .padding(6)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 8))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("message.storyQuote")
    }

    static func summary(_ s: Story) -> String {
        switch s.kind {
        case StoryKind.image: return s.text.flatMap { $0.isEmpty ? nil : "📷 " + $0 } ?? String(localized: "📷 Foto")
        case StoryKind.video: return s.text.flatMap { $0.isEmpty ? nil : "🎥 " + $0 } ?? String(localized: "🎥 Video")
        default: return s.text ?? ""
        }
    }
}

/// Geteilter Status in der Blase (SharedBubble der App): Vorschau des Status, wie er hier liegt – sonst „nicht verfügbar“, ohne
/// den Verfasser zu nennen.
struct SharedStoryCard: View {
    let storyId: String

    var body: some View {
        let story = StatusModel.shared.shared(storyId)
        Button {
            if let story { StatusModel.shared.open(author: story.author, start: story.id) }
        } label: {
            HStack(spacing: 10) {
                if let story {
                    StoryPreview(story: story).frame(width: 54, height: 72).clipShape(RoundedRectangle(cornerRadius: 6))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(story.author == AppModel.shared.myKey ? String(localized: "Dein Status") : String(localized: "Status von \(AppModel.shared.name(of: story.author))"))
                            .font(.subheadline.bold())
                        Text(StoryQuote.summary(story)).font(.caption).lineLimit(2).foregroundStyle(.secondary)
                        Text("Status ansehen").font(.caption.bold()).foregroundStyle(.tint)
                    }
                } else {
                    Image(systemName: "circle.dashed").font(.title).foregroundStyle(.secondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Status nicht verfügbar").font(.subheadline.bold())
                        Text("Abgelaufen, gelöscht oder nicht für dich freigegeben").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(8)
            .frame(minWidth: 220)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .disabled(story == nil)
        .accessibilityIdentifier("message.sharedStory")
    }
}
