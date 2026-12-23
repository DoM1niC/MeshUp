import MeshUpCore
import SwiftUI
import UIKit

/// Schriften des Textstatus als UIFont (TextStoryView.font): 0 normal, 1 mit Serifen, 2 Handschrift.
enum StoryTextFont {
    static func uiFont(_ font: Int, size: CGFloat) -> UIFont {
        switch font {
        case 1:
            let base = UIFont.systemFont(ofSize: size, weight: .regular)
            return base.fontDescriptor.withDesign(.serif).map { UIFont(descriptor: $0, size: size) } ?? base
        case 2:
            return UIFont(name: "BradleyHandITCTT-Bold", size: size) ?? .systemFont(ofSize: size, weight: .medium)
        default:
            return .systemFont(ofSize: size, weight: .medium)
        }
    }
}

/// Text eines Status im Betrachter (StoryViewerScreen der App): formatiert, Links antippbar, Erwähnungen hervorgehoben – unter
/// dem Namen, unter dem ich die Person kenne (Mentions.display), ich selbst in der Akzentfarbe. Antippen einer Erwähnung öffnet
/// die Kontakt-Info (nur gespeicherte Kontakte, nie ich).
enum StoryMentionText {
    /// Erwähnungen, die der Betrachter kennt: ich oder Personen aus [people]; der Text mit den Namen, unter denen ich sie kenne.
    static func shown(_ story: Story, people: [String: MentionPerson], myKey: String) -> MentionEditing.Shown {
        let text = story.text ?? ""
        let known = Mention.clean(story.mentions, text: text).filter { $0.id == myKey || people[$0.id] != nil }
        return MentionEditing.display(text, known) { id in id == myKey ? nil : people[id]?.known }
    }

    /// Wie storyText der App: Links und Erwähnungen in der Textfarbe [color] (Links unterstrichen, Erwähnungen halbfett), ich
    /// selbst fett und mit 16 % hinterlegt. [font] liefert die Schrift des Status in einer Stärke (nil = die eigene). Die Linkfarbe
    /// setzt der Betrachter mit `.tint(color)`.
    @MainActor
    static func attributed(_ story: Story, people: [String: MentionPerson], myKey: String, color: Color = .white,
                           font: (Font.Weight?) -> Font) -> AttributedString {
        let s = shown(story, people: people, myKey: myKey)
        // Eigener Status: niemand ist „ich“ hervorgehoben (wie outgoing in MentionLookup).
        let me = story.author == myKey ? "" : myKey
        var out = ChatText.attributed(s.text, mentions: s.mentions, myKey: me, font: font(nil), accent: color, memberLinks: true)
        for run in out.runs {
            if run.link?.scheme == MemberLink.scheme {
                out[run.range].font = font(.semibold)
            } else if run.foregroundColor == color && String(out[run.range].characters) != "▍" {
                // „Ich“ trägt die Akzentfarbe (hier die Textfarbe); die Zitatstriche „▍“ ebenso, sie bleiben wie sie sind.
                out[run.range].font = font(.bold)
                out[run.range].backgroundColor = color.opacity(0.16)
            }
        }
        return out
    }
}

/// Wen ein Status erwähnt (für den Betrachter) und wer davon antippbar ist.
@MainActor
@Observable
final class StoryMentionPeople {
    private(set) var people: [String: MentionPerson] = [:]

    func load(_ story: Story?) async {
        guard let story, !story.mentions.isEmpty, let m = AppModel.shared.messenger else {
            if !people.isEmpty { people = [:] }
            return
        }
        let loaded = await m.storyMentionNames(story.mentions.map(\.id))
        if loaded != people { people = loaded }
    }

    /// Erwähnung [key] antippen: nur gespeicherte, nicht blockierte Kontakte.
    func openable(_ key: String) -> Bool { people[key]?.openable == true }
}

/// Kontakt-Info zu einer Erwähnung im Status.
struct StoryMentionTarget: Identifiable {
    let key: String
    var id: String { key }
}
