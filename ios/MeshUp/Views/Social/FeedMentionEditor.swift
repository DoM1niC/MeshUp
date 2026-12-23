import MeshUpCore
import SwiftUI
import UIKit

/// Text mit Erwähnungen (FeedComposeScreen der App): Bereiche wandern beim Tippen mit (MentionEditing.edit) – wer in eine
/// Erwähnung hinein löscht, löscht sie ganz –, Erwähnungen sind hervorgehoben. Ein UITextView, weil SwiftUI vor iOS 18 die
/// Schreibmarke nicht liefert; sie braucht es für die Vorschläge nach „@“ ([MentionSuggestions]).
struct MentionTextView: UIViewRepresentable {
    @Binding var text: String
    @Binding var mentions: [Mention]
    /// Schreibmarke (UTF-16).
    @Binding var caret: Int
    var minHeight: CGFloat = 96
    var maxHeight: CGFloat = 300
    var identifier = "feed.compose.text"
    /// Ändert sich der Wert, bekommt das Feld den Fokus („Antworten“ unter einem Kommentar).
    var focusToken = 0

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.backgroundColor = .clear
        view.adjustsFontForContentSizeCategory = true
        view.textContainerInset = UIEdgeInsets(top: 8, left: 0, bottom: 8, right: 0)
        view.textContainer.lineFragmentPadding = 0
        view.delegate = context.coordinator
        view.accessibilityIdentifier = identifier
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        context.coordinator.apply(text, mentions: mentions, caret: caret, to: view)
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.parent = self
        if context.coordinator.focusToken != focusToken {
            context.coordinator.focusToken = focusToken
            view.becomeFirstResponder()
        }
        if view.text != text || context.coordinator.shown != mentions {
            // Von außen gefüllt (Entwurf, Inhalt aus dem Chat, Bearbeiten): Schreibmarke ans Ende wie in der App.
            let filled = view.text.isEmpty && !text.isEmpty
            context.coordinator.apply(text, mentions: mentions, caret: filled ? (text as NSString).length : caret, to: view)
        }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite, width > 0 else { return nil }
        let fit = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        return CGSize(width: width, height: min(max(fit.height, minHeight), maxHeight))
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: MentionTextView
        /// Die zuletzt dargestellten Erwähnungen.
        var shown: [Mention] = []
        var focusToken: Int
        private var applying = false

        init(_ parent: MentionTextView) {
            self.parent = parent
            focusToken = parent.focusToken
        }

        private static var plain: [NSAttributedString.Key: Any] {
            [.font: UIFont.preferredFont(forTextStyle: .body), .foregroundColor: UIColor.label]
        }

        func apply(_ text: String, mentions: [Mention], caret: Int?, to view: UITextView) {
            applying = true
            defer { applying = false }
            let out = NSMutableAttributedString(string: text, attributes: Self.plain)
            let body = UIFont.preferredFont(forTextStyle: .body)
            let bold = body.fontDescriptor.withSymbolicTraits(.traitBold).map { UIFont(descriptor: $0, size: 0) } ?? body
            for m in Mention.clean(mentions, text: text) {
                out.addAttributes([.foregroundColor: UIColor.tintColor, .font: bold], range: NSRange(location: m.start, length: m.length))
            }
            view.attributedText = out
            view.typingAttributes = Self.plain
            if let caret { view.selectedRange = NSRange(location: min(max(caret, 0), out.length), length: 0) }
            shown = mentions
        }

        func textViewDidChange(_ view: UITextView) {
            guard !applying else { return }
            let new = view.text ?? ""
            let caret = view.selectedRange.location
            // Während der Eingabe zusammengesetzter Zeichen (Vorschlagsleiste, Kana …) nichts neu setzen.
            let composing = view.markedTextRange != nil
            let change = MentionEditing.edit(old: parent.text, new: new, mentions: parent.mentions, caret: caret, expand: !composing)
            let next = change.caret ?? caret
            parent.mentions = change.mentions
            parent.text = change.text
            parent.caret = next
            if !composing && (change.text != new || change.mentions != shown) { apply(change.text, mentions: change.mentions, caret: next, to: view) }
        }

        func textViewDidChangeSelection(_ view: UITextView) {
            guard !applying else { return }
            // Hinter einer Erwähnung weiterschreiben: gewöhnlicher Text, nicht hervorgehoben.
            view.typingAttributes = Self.plain
            if parent.caret != view.selectedRange.location { parent.caret = view.selectedRange.location }
        }
    }
}

/// Vorschläge nach „@“ (FeedComposeScreen der App): Follower, deren Name zur Suche passt (Anfang vor Wortanfang), höchstens fünf.
/// Nur Follower – Erwähnungen anderer fielen beim Posten weg (sie bekommen den Beitrag nicht).
struct MentionSuggestions: View {
    let query: MentionEditing.Query
    let pick: (FeedPerson, String) -> Void
    private var feed: FeedModel { FeedModel.shared }

    static let limit = 5

    var body: some View {
        let ranked = feed.followers
            .compactMap { p -> (FeedPerson, String, Int)? in
                let name = feed.name(p.key)
                return MentionEditing.match(name, query: query.text).map { (p, name, $0) }
            }
            .sorted { $0.2 != $1.2 ? $0.2 < $1.2 : $0.1.localizedCaseInsensitiveCompare($1.1) == .orderedAscending }
            .prefix(Self.limit)
        ForEach(Array(ranked), id: \.0.key) { p, name, _ in
            Button { pick(p, name) } label: {
                HStack(spacing: 10) {
                    AvatarView(key: p.key, name: name, size: 30)
                    Text(name).foregroundStyle(Color.primary).lineLimit(1)
                }
            }
            .accessibilityIdentifier("feed.mention.suggestion")
        }
    }
}

/// Text und Erwähnungen eines Beitrags im Composer bzw. beim Bearbeiten (mit Vorschlägen).
struct MentionField: View {
    @Binding var text: String
    @Binding var mentions: [Mention]
    var placeholder: LocalizedStringKey = "Schreib etwas …"
    var identifier = "feed.compose.text"
    @State private var caret = 0

    private var query: MentionEditing.Query? { MentionEditing.query(text, cursor: caret, mentions: mentions) }

    var body: some View {
        MentionTextView(text: $text, mentions: $mentions, caret: $caret, identifier: identifier)
            .overlay(alignment: .topLeading) {
                if text.isEmpty {
                    Text(placeholder).foregroundStyle(.tertiary).padding(.top, 8).allowsHitTesting(false)
                }
            }
        if let query {
            MentionSuggestions(query: query) { person, name in
                let inserted = MentionEditing.insert(text, mentions: mentions, query: query, id: person.key, name: name)
                mentions = inserted.mentions
                caret = inserted.caret
                text = inserted.text
            }
        }
    }
}
