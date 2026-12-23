import MeshUpCore
import SwiftUI
import UIKit

/// Eingabefeld des Chats (ChatInput.kt, EnterKey.kt, EmoticonTyping.kt der App): wächst bis sechs Zeilen, formatiert live wie
/// bei WhatsApp (Markierungen gedimmt), Fett/Kursiv/Durchgestrichen/Monospace im Menü der Textauswahl, Emoticons werden beim
/// Tippen zu Emojis (Rücktaste holt sie zurück), „Enter zum Senden“ (Einstellungen → Chats): Return sendet, mit einer
/// Hardware-Tastatur Umschalt+Return für einen Zeilenumbruch; ⌘/Ctrl+Return sendet immer. Leeres Feld: Return tut nichts.
struct ComposerField: UIViewRepresentable {
    @Binding var text: String
    @Binding var focused: Bool
    var placeholder: String = String(localized: "Nachricht")
    var identifier = "chat.input"
    /// Erwähnungen in Gruppen (Chats/ComposerMentions.swift); nil = keine.
    var mentions: ComposerMentions?
    /// Zum Einsetzen aus dem Emoji-Fach (Chats/ChatComposer.swift).
    var handle: ComposerHandle?
    /// Bild oder GIF aus Zwischenablage bzw. Tastatur (Daten, GIF); nil = nur Text.
    var onImage: ((Data, Bool) -> Void)?
    /// Senden (Return bzw. ⌘+Return); nil = Return bricht immer um.
    var onSubmit: (() -> Void)?

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> ComposerTextView {
        let view = ComposerTextView()
        view.delegate = context.coordinator
        view.coordinator = context.coordinator
        handle?.view = view
        view.font = UIFont.preferredFont(forTextStyle: .body)
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.isScrollEnabled = false
        view.textContainerInset = UIEdgeInsets(top: 9, left: 10, bottom: 9, right: 10)
        view.textContainer.lineFragmentPadding = 4
        view.accessibilityIdentifier = identifier
        view.accessibilityLabel = placeholder
        view.placeholder.text = placeholder
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.text = text
        context.coordinator.reset(text)
        mentions?.adopt(text)
        view.mentionSpans = mentions?.mentions ?? []
        view.restyle()
        return view
    }

    func updateUIView(_ view: ComposerTextView, context: Context) {
        context.coordinator.parent = self
        if view.text != text {
            view.text = text
            context.coordinator.reset(text)
            mentions?.adopt(text)
            view.mentionSpans = mentions?.mentions ?? []
            view.restyle()
            // Vorschlag eingesetzt: Schreibmarke hinter die Erwähnung.
            if let caret = mentions?.pendingCaret {
                mentions?.pendingCaret = nil
                view.selectedRange = NSRange(location: min(caret, (text as NSString).length), length: 0)
            }
        } else if let m = mentions, m.mentions != view.mentionSpans {
            view.mentionSpans = m.mentions
            view.restyle()
        }
        view.placeholder.isHidden = !text.isEmpty
        view.returnKeyType = ChatPreferences.shared.enterToSend && onSubmit != nil ? .send : .default
        // Nur auf Änderungen der Bindung reagieren: Ein Durchlauf mit dem alten Wert (während die Tastatur kommt) nähme dem
        // Feld sonst gleich wieder den Fokus.
        if focused != context.coordinator.lastFocused {
            context.coordinator.lastFocused = focused
            if focused && !view.isFirstResponder {
                DispatchQueue.main.async { view.becomeFirstResponder() }
            } else if !focused && view.isFirstResponder {
                DispatchQueue.main.async { view.resignFirstResponder() }
            }
        }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: ComposerTextView, context: Context) -> CGSize? {
        let width = proposal.width ?? 280
        let fits = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        let line = uiView.font?.lineHeight ?? 20
        let maxHeight = line * 6 + uiView.textContainerInset.top + uiView.textContainerInset.bottom
        let scroll = fits.height > maxHeight
        if uiView.isScrollEnabled != scroll { DispatchQueue.main.async { uiView.isScrollEnabled = scroll } }
        return CGSize(width: width, height: min(fits.height, maxHeight))
    }

    /// Text vor dem Senden: getippte Emoticons, die noch dastehen, ersetzen (wenn eingeschaltet).
    static func finished(_ text: String, memo: Emoticons.Memo?) -> String {
        guard ChatPreferences.shared.emoticons else { return text }
        return Emoticons.finish(Emoticons.Value(text), memo ?? Emoticons.fresh(text)).value.text
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: ComposerField
        private var value = Emoticons.Value("")
        private(set) var memo = Emoticons.Memo()
        /// Nächste Änderung war nicht getippt (Einfügen).
        var other = false
        /// Zuletzt angewandter bzw. gemeldeter Fokus.
        var lastFocused = false

        init(_ parent: ComposerField) { self.parent = parent }

        func reset(_ text: String) {
            value = Emoticons.Value(text)
            memo = Emoticons.fresh(text)
            ComposerMemo.current = memo
        }

        func textViewDidBeginEditing(_ textView: UITextView) {
            lastFocused = true
            if !parent.focused { parent.focused = true }
        }

        func textViewDidEndEditing(_ textView: UITextView) {
            lastFocused = false
            if parent.focused { parent.focused = false }
        }

        func textView(_ textView: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
            if text == "\n", ChatPreferences.shared.enterToSend, let submit = parent.onSubmit, !(textView as? ComposerTextView)!.shiftReturn {
                if !textView.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { submit() }
                return false
            }
            return true
        }

        func textViewDidChange(_ textView: UITextView) {
            guard let view = textView as? ComposerTextView else { return }
            let sel = textView.selectedRange
            let new = Emoticons.Value(textView.text, sel.location, sel.location + sel.length)
            if ChatPreferences.shared.emoticons || !memo.keep.isEmpty {
                let step = Emoticons.edit(value, new, memo, other: other || !ChatPreferences.shared.emoticons)
                memo = step.memo
                value = step.value
                if step.value.text != new.text {
                    textView.text = step.value.text
                    textView.selectedRange = NSRange(location: step.value.selectionStart, length: step.value.selectionEnd - step.value.selectionStart)
                }
            } else {
                value = new
            }
            other = false
            trackMentions(textView)
            ComposerMemo.current = memo
            view.restyle()
            view.placeholder.isHidden = !textView.text.isEmpty
            parent.text = textView.text
            view.invalidateIntrinsicContentSize()
        }

        /// Erwähnungen wandern mit (EmoticonTyping.trackMentions der App); wer in eine hinein löscht, löscht sie ganz.
        private func trackMentions(_ textView: UITextView) {
            guard let m = parent.mentions, let view = textView as? ComposerTextView else { return }
            let now = textView.text ?? ""
            let sel = textView.selectedRange
            // Während der Eingabe zusammengesetzter Zeichen (Vorschlagsleiste, Kana …) nichts ganz löschen.
            let composing = textView.markedTextRange != nil
            let change = MentionEditing.edit(old: m.basis, new: now, mentions: m.mentions, caret: sel.length == 0 ? sel.location : nil, expand: !composing)
            if change.text != now {
                textView.text = change.text
                let caret = min(change.caret ?? 0, (change.text as NSString).length)
                textView.selectedRange = NSRange(location: caret, length: 0)
                // Für die Emoticons wie Eingefügtes: was dasteht, bleibt.
                let v = Emoticons.Value(change.text, caret, caret)
                memo = Emoticons.edit(value, v, memo, other: true).memo
                value = v
            }
            if m.mentions != change.mentions { m.mentions = change.mentions }
            m.basis = change.text
            let after = textView.selectedRange
            m.caret = after.length == 0 ? after.location : -1
            view.mentionSpans = change.mentions
        }

        func textViewDidChangeSelection(_ textView: UITextView) {
            if let m = parent.mentions, textView.text == m.basis {
                let r = textView.selectedRange
                let caret = r.length == 0 ? r.location : -1
                if m.caret != caret { m.caret = caret }
            }
            let sel = textView.selectedRange
            let new = Emoticons.Value(textView.text, sel.location, sel.location + sel.length)
            // Beim Tippen meldet UIKit die Auswahl vor dem Text: Geänderter Text gehört textViewDidChange (sonst sähe der
            // Vergleich dort keine Änderung und kein Emoticon würde ersetzt).
            guard new.text == value.text else { return }
            memo = Emoticons.edit(value, new, memo).memo
            value = new
        }

        func textView(_ textView: UITextView, editMenuForTextIn range: NSRange, suggestedActions: [UIMenuElement]) -> UIMenu? {
            guard range.length > 0 else { return nil }
            let items: [(String, String, String)] = [
                (String(localized: "Fett"), "*", "bold"), (String(localized: "Kursiv"), "_", "italic"),
                (String(localized: "Durchgestrichen"), "~", "strikethrough"), (String(localized: "Monospace"), "```", "chevron.left.forwardslash.chevron.right"),
            ]
            let format = UIMenu(title: String(localized: "Formatieren"), image: UIImage(systemName: "textformat"), children: items.map { title, mark, icon in
                UIAction(title: title, image: UIImage(systemName: icon)) { [weak self, weak textView] _ in
                    guard let self, let textView else { return }
                    let r = textView.selectedRange
                    let edit = TextFormat.toggle(textView.text, r.location, r.location + r.length, marker: mark)
                    self.other = true
                    textView.text = edit.text
                    textView.selectedRange = NSRange(location: edit.selectionStart, length: edit.selectionEnd - edit.selectionStart)
                    self.textViewDidChange(textView)
                }
            })
            return UIMenu(children: suggestedActions + [format])
        }
    }
}

/// Zugriff auf das Eingabefeld von außen, solange es zu sehen ist.
@MainActor
final class ComposerHandle {
    weak var view: ComposerTextView?
}

/// Gedächtnis der Emoticons des Eingabefelds (für das Ersetzen beim Senden).
@MainActor
enum ComposerMemo {
    static var current: Emoticons.Memo?
}

final class ComposerTextView: UITextView {
    weak var coordinator: ComposerField.Coordinator?
    let placeholder = UILabel()
    /// Erwähnungen, die hervorgehoben werden (wie in der Blase).
    var mentionSpans: [Mention] = []
    /// Umschalt+Return einer Hardware-Tastatur: Zeilenumbruch statt Senden.
    fileprivate var shiftReturn = false

    override init(frame: CGRect, textContainer: NSTextContainer?) {
        super.init(frame: frame, textContainer: textContainer)
        placeholder.font = UIFont.preferredFont(forTextStyle: .body)
        placeholder.adjustsFontForContentSizeCategory = true
        placeholder.textColor = .placeholderText
        placeholder.translatesAutoresizingMaskIntoConstraints = false
        placeholder.isAccessibilityElement = false
        addSubview(placeholder)
        NSLayoutConstraint.activate([
            placeholder.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 14),
            placeholder.topAnchor.constraint(equalTo: topAnchor, constant: 9),
        ])
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if action == #selector(paste(_:)), coordinator?.parent.onImage != nil, UIPasteboard.general.hasImages { return true }
        return super.canPerformAction(action, withSender: sender)
    }

    override func paste(_ sender: Any?) {
        let board = UIPasteboard.general
        // Bild bzw. GIF (auch von einer Tastatur) geht gleich hinaus wie auf Android; mit Text dabei gewinnt der Text.
        if let take = coordinator?.parent.onImage, !board.hasStrings {
            if let gif = board.data(forPasteboardType: "com.compuserve.gif") { return take(gif, true) }
            for type in ["public.jpeg", "public.png", "public.heic", "org.webmproject.webp"] {
                if let data = board.data(forPasteboardType: type) { return take(data, false) }
            }
            if let data = board.image?.jpegData(compressionQuality: 0.95) { return take(data, false) }
        }
        coordinator?.other = true
        super.paste(sender)
    }

    /// Aus dem Emoji-Fach: an der Schreibmarke einsetzen (ersetzt eine Auswahl).
    func insert(_ s: String) {
        let old = text as NSString
        let r = NSRange(location: min(selectedRange.location, old.length), length: min(selectedRange.length, old.length - min(selectedRange.location, old.length)))
        text = old.replacingCharacters(in: r, with: s)
        selectedRange = NSRange(location: r.location + (s as NSString).length, length: 0)
        coordinator?.textViewDidChange(self)
    }

    /// Rücktaste des Emoji-Fachs: ein ganzes Zeichen vor der Schreibmarke (bzw. die Auswahl).
    func eraseBackward() {
        let old = text as NSString
        var r = selectedRange
        guard r.location + r.length <= old.length, r.location > 0 || r.length > 0 else { return }
        if r.length == 0 { r = old.rangeOfComposedCharacterSequence(at: r.location - 1) }
        text = old.replacingCharacters(in: r, with: "")
        selectedRange = NSRange(location: r.location, length: 0)
        coordinator?.textViewDidChange(self)
    }

    override var keyCommands: [UIKeyCommand]? {
        var list = super.keyCommands ?? []
        let newline = UIKeyCommand(input: "\r", modifierFlags: .shift, action: #selector(insertNewline))
        newline.wantsPriorityOverSystemBehavior = true
        list.append(newline)
        for flags in [UIKeyModifierFlags.command, .control] {
            let send = UIKeyCommand(input: "\r", modifierFlags: flags, action: #selector(sendNow))
            send.wantsPriorityOverSystemBehavior = true
            list.append(send)
        }
        return list
    }

    @objc private func insertNewline() {
        shiftReturn = true
        insertText("\n")
        shiftReturn = false
    }

    @objc private func sendNow() {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        coordinator?.parent.onSubmit?()
    }

    /// Live-Vorschau der Formatierung: Inhalt fett/kursiv/…, Markierungen gedimmt; Text und Auswahl bleiben.
    func restyle() {
        let storage = textStorage
        let full = NSRange(location: 0, length: storage.length)
        let base = UIFont.preferredFont(forTextStyle: .body)
        storage.beginEditing()
        storage.setAttributes([.font: base, .foregroundColor: UIColor.label], range: full)
        if storage.length > 0, text.utf16.contains(where: { TextFormat.markChars.contains($0) || $0 == 0x3E || $0 == 0x2D }) {
            let parsed = TextFormat.parse(text)
            for span in parsed.spans {
                let r = NSRange(location: span.start, length: span.end - span.start)
                guard r.location + r.length <= storage.length, r.length > 0 else { continue }
                storage.enumerateAttribute(.font, in: r) { value, sub, _ in
                    let font = (value as? UIFont) ?? base
                    var traits = font.fontDescriptor.symbolicTraits
                    switch span.style {
                    case .bold: traits.insert(.traitBold)
                    case .italic: traits.insert(.traitItalic)
                    case .mono, .code: traits.insert(.traitMonoSpace)
                    case .strike: break
                    }
                    let descriptor = font.fontDescriptor.withSymbolicTraits(traits) ?? font.fontDescriptor
                    let styled = span.style == .mono || span.style == .code
                        ? UIFont.monospacedSystemFont(ofSize: base.pointSize, weight: traits.contains(.traitBold) ? .bold : .regular)
                        : UIFont(descriptor: descriptor, size: base.pointSize)
                    storage.addAttribute(.font, value: styled, range: sub)
                }
                if span.style == .strike { storage.addAttribute(.strikethroughStyle, value: NSUnderlineStyle.single.rawValue, range: r) }
            }
            for m in parsed.markers where m.end <= storage.length && m.end > m.start {
                storage.addAttribute(.foregroundColor, value: UIColor.tertiaryLabel, range: NSRange(location: m.start, length: m.end - m.start))
            }
        }
        for m in Mention.clean(mentionSpans, text: text) where m.start + m.length <= storage.length {
            storage.addAttribute(.foregroundColor, value: UIColor.tintColor, range: NSRange(location: m.start, length: m.length))
        }
        storage.endEditing()
        typingAttributes = [.font: base, .foregroundColor: UIColor.label]
    }
}
