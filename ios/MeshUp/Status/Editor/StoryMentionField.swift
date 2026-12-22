import MeshUpCore
import SwiftUI
import UIKit

/// Eingabe mit Erwähnungen für Status (StoryMentionOutput, StoryMentionSuggestions der App): Bildunterschrift im Editor und Text
/// eines Textstatus. Bereiche wandern beim Tippen mit (MentionEditing.edit), Erwähnungen stehen in der Schriftfarbe, fett und leicht
/// hinterlegt – lesbar auf Fotos und auf jedem Hintergrund. Auch in der Teilen-Erweiterung, darum ohne AppModel.
struct StoryMentionField: UIViewRepresentable {
    @Binding var text: String
    @Binding var mentions: [Mention]
    /// Schreibmarke (UTF-16).
    @Binding var caret: Int
    var font: UIFont = .systemFont(ofSize: 16)
    var color: UIColor = .white
    var alignment: NSTextAlignment = .natural
    /// Höchstens so viele UTF-16-Einheiten (Stories.MAX_TEXT).
    var maxLength = StoryRules.maxText
    var minHeight: CGFloat = 22
    var maxHeight: CGFloat = 96
    var identifier = "story.caption"
    /// Beim Erscheinen gleich mit Tastatur.
    var focus = false

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.tintColor = color
        view.keyboardAppearance = .dark
        view.autocapitalizationType = .sentences
        view.delegate = context.coordinator
        view.accessibilityIdentifier = identifier
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        context.coordinator.apply(text, mentions: mentions, caret: caret, to: view)
        if focus { DispatchQueue.main.async { view.becomeFirstResponder() } }
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let c = context.coordinator
        let restyle = c.parent.font != font || c.parent.color != color || c.parent.alignment != alignment
        c.parent = self
        view.tintColor = color
        if restyle || view.text != text || c.shown != mentions {
            c.apply(text, mentions: mentions, caret: view.text.isEmpty && !text.isEmpty ? (text as NSString).length : caret, to: view)
        }
        view.isScrollEnabled = c.height(view, width: view.bounds.width) > maxHeight
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite, width > 0 else { return nil }
        return CGSize(width: width, height: min(max(context.coordinator.height(uiView, width: width), minHeight), maxHeight))
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: StoryMentionField
        var shown: [Mention] = []
        private var applying = false

        init(_ parent: StoryMentionField) { self.parent = parent }

        private var plain: [NSAttributedString.Key: Any] {
            let p = NSMutableParagraphStyle()
            p.alignment = parent.alignment
            return [.font: parent.font, .foregroundColor: parent.color, .paragraphStyle: p]
        }

        func height(_ view: UITextView, width: CGFloat) -> CGFloat {
            view.sizeThatFits(CGSize(width: max(width, 1), height: .greatestFiniteMagnitude)).height
        }

        func apply(_ text: String, mentions: [Mention], caret: Int?, to view: UITextView) {
            applying = true
            defer { applying = false }
            let out = NSMutableAttributedString(string: text, attributes: plain)
            let bold = parent.font.fontDescriptor.withSymbolicTraits(.traitBold).map { UIFont(descriptor: $0, size: parent.font.pointSize) } ?? parent.font
            for m in Mention.clean(mentions, text: text) {
                out.addAttributes([.font: bold, .backgroundColor: parent.color.withAlphaComponent(0.2)], range: NSRange(location: m.start, length: m.length))
            }
            view.attributedText = out
            view.typingAttributes = plain
            if let caret { view.selectedRange = NSRange(location: min(max(caret, 0), out.length), length: 0) }
            shown = mentions
        }

        func textView(_ view: UITextView, shouldChangeTextIn range: NSRange, replacementText replacement: String) -> Bool {
            let length = (view.text as NSString).length - range.length + (replacement as NSString).length
            return length <= parent.maxLength || (replacement as NSString).length == 0
        }

        func textViewDidChange(_ view: UITextView) {
            guard !applying else { return }
            let new = view.text ?? ""
            let caret = view.selectedRange.location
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
            view.typingAttributes = plain
            if parent.caret != view.selectedRange.location { parent.caret = view.selectedRange.location }
        }
    }
}

/// Vorschläge zur angefangenen Erwähnung (StoryMentionSuggestions): wer den Status sehen darf, ohne „@alle“. Leer = nichts.
struct StoryMentionSuggestions: View {
    let text: String
    let caret: Int
    let mentions: [Mention]
    let people: [String: MentionPerson]
    /// Bild einer Person (Schlüssel, Name); nil = Anfangsbuchstabe.
    var avatar: (@MainActor (String, String) -> AnyView)?
    let pick: (MentionEditing.Inserted) -> Void

    var body: some View {
        if let q = MentionEditing.query(text, cursor: caret, mentions: mentions) {
            let items = MentionPeople.suggestions(people.values, query: q.text, allLabel: "", all: false).compactMap(\.person)
            if !items.isEmpty {
                ScrollView {
                    LazyVStack(spacing: 0) {
                        ForEach(items) { p in
                            Button {
                                pick(MentionEditing.insert(text, mentions: mentions, query: q, id: p.id, name: p.label))
                            } label: { row(p) }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("story.mention.suggestion")
                        }
                    }
                    .padding(.vertical, 6)
                }
                .scrollBounceBehavior(.basedOnSize)
                .frame(maxHeight: min(212, CGFloat(items.count) * 52 + 12))
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
                .environment(\.colorScheme, .dark)
            }
        }
    }

    private func row(_ p: MentionPerson) -> some View {
        HStack(spacing: 12) {
            if let avatar { avatar(p.id, p.shown) } else { initials(p.shown) }
            VStack(alignment: .leading, spacing: 1) {
                Text(p.shown).font(.body.weight(.medium)).lineLimit(1)
                if let detail = p.detail { Text(detail).font(.footnote).foregroundStyle(.secondary).lineLimit(1) }
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .contentShape(Rectangle())
    }

    private func initials(_ name: String) -> some View {
        Text(String(name.prefix(1)).uppercased())
            .font(.headline)
            .foregroundStyle(.white)
            .frame(width: 36, height: 36)
            .background(Circle().fill(Color.gray.opacity(0.6)))
    }
}
