import MeshUpCore
import SwiftUI
import UIKit

/// Erwähnungen beim Schreiben in Gruppen (EmoticonTyping.mentions/insertMention, MentionSuggestions und FieldMentionSuggestions
/// der App): Bereiche wandern beim Tippen mit (MentionEditing.edit – wer in eine Erwähnung hinein löscht, löscht sie ganz),
/// nach „@“ erscheinen Vorschläge (Groups/MentionPeople im Kern, zuerst „@alle“), gewählt wird „@Name “ eingesetzt. Hinaus geht
/// der Text samt Bereichen wie in der App (Mention: ID, Anfang, Länge in UTF-16; „*“ = alle).
@MainActor
@Observable
final class ComposerMentions {
    /// Erwähnungen im aktuellen Text.
    var mentions: [Mention] = []
    /// Schreibmarke (UTF-16); -1 = eine Auswahl.
    var caret = 0
    /// Wen man erwähnen kann (leer = keine Gruppe bzw. nicht geladen).
    var people: [String: MentionPerson] = [:]
    /// Nur in Gruppen, in denen man schreiben darf.
    var enabled = false
    /// Text, zu dem [mentions] passen.
    @ObservationIgnored var basis = ""
    /// Nach dem Einsetzen eines Vorschlags: Schreibmarke für das Feld.
    @ObservationIgnored var pendingCaret: Int?

    /// Bezeichnung für „@alle“ (mention_all der App).
    static var allLabel: String { String(localized: "alle") }

    /// Gruppe [chat]: wen man erwähnen kann laden (nach dem Öffnen und bei jeder neuen Suche nach „@“).
    func load(chat: String, enabled: Bool) async {
        self.enabled = enabled
        guard enabled, let m = AppModel.shared.messenger else {
            people = [:]
            return
        }
        let loaded = await m.mentionPeople(chat)
        if loaded != people { people = loaded }
    }

    /// Angefangene Suche nach „@“ an der Schreibmarke.
    func query(_ text: String) -> MentionEditing.Query? {
        guard enabled, caret >= 0 else { return nil }
        return MentionEditing.query(text, cursor: caret, mentions: mentions)
    }

    func suggestions(_ text: String) -> [MentionPeople.Suggestion] {
        guard let q = query(text) else { return [] }
        return MentionPeople.suggestions(people.values, query: q.text, allLabel: Self.allLabel)
    }

    /// Text von außen gesetzt (Bearbeiten, geleert, Entwurf): Erwähnungen dazu, geprüft gegen den Text.
    func set(_ text: String, mentions: [Mention] = []) {
        self.mentions = Mention.clean(mentions, text: text)
        basis = text
    }

    /// Das Feld zeigt einen neuen Text, den nicht der Nutzer getippt hat: was nicht mehr passt, fällt weg.
    func adopt(_ text: String) {
        guard text != basis else { return }
        let kept = Mention.clean(MentionEditing.edit(old: basis, new: text, mentions: mentions, expand: false).mentions, text: text)
        if kept != mentions { mentions = kept }
        basis = text
    }

    /// Vorschlag [s] statt der angefangenen Suche einsetzen; liefert den neuen Text (das Feld setzt die Schreibmarke dahinter).
    func pick(_ s: MentionPeople.Suggestion, in text: String) -> String? {
        guard let q = query(text) else { return nil }
        let inserted = MentionEditing.insert(text, mentions: mentions, query: q, id: s.id, name: s.person?.label ?? Self.allLabel)
        mentions = inserted.mentions
        basis = inserted.text
        caret = inserted.caret
        pendingCaret = inserted.caret
        return inserted.text
    }

    /// Vor dem Senden: Emoticons ersetzt ([finished] des Eingabefelds) – die Bereiche rücken mit, angebrochene werden Text.
    func finished(_ draft: String, memo: Emoticons.Memo?) -> (text: String, mentions: [Mention]) {
        let text = ComposerField.finished(draft, memo: memo)
        let spans = text == draft ? mentions : MentionEditing.edit(old: draft, new: text, mentions: mentions, expand: false).mentions
        return (text, enabled ? Mention.clean(spans, text: text) : [])
    }
}

/// Vorschläge über dem Eingabefeld bzw. einer Bildunterschrift (MentionSuggestions der App): Bild, Name wie ich die Person kenne,
/// darunter der Name in der Gruppe; „@alle“ mit Hinweis.
struct MentionSuggestionList: View {
    let items: [MentionPeople.Suggestion]
    let pick: (MentionPeople.Suggestion) -> Void

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                ForEach(items) { s in
                    Button { pick(s) } label: { row(s) }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier(s.person == nil ? "chat.mention.all" : "chat.mention.suggestion")
                }
            }
            .padding(.vertical, 6)
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(maxHeight: min(252, CGFloat(items.count) * 56 + 12))
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
        .shadow(color: .black.opacity(0.12), radius: 4, y: 1)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Mitglieder zum Erwähnen")
    }

    private func row(_ s: MentionPeople.Suggestion) -> some View {
        HStack(spacing: 12) {
            if let p = s.person {
                if p.showsAvatar {
                    AvatarView(key: p.id, name: p.shown, size: 40)
                } else {
                    Avatar(name: p.shown, key: p.id, size: 40)
                }
            } else {
                Image(systemName: "person.3.fill")
                    .font(.system(size: 16))
                    .foregroundStyle(MeshTheme.onAccent)
                    .frame(width: 40, height: 40)
                    .background(Circle().fill(MeshTheme.accent))
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(s.person.map(\.shown) ?? "@" + ComposerMentions.allLabel)
                    .font(.body.weight(.medium))
                    .lineLimit(1)
                if let detail = s.person == nil ? String(localized: "Erwähne alle Mitglieder in diesem Chat.") : s.person?.detail {
                    Text(detail).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .contentShape(Rectangle())
    }
}

/// Bildunterschrift mit Erwähnungen im Sendedialog einer Gruppe (FieldMentionSuggestions der App): das Feld des Feeds
/// (MentionTextView) mit Vorschlägen darüber.
struct CaptionMentionField: View {
    @Binding var text: String
    @Binding var mentions: [Mention]
    let people: [String: MentionPerson]
    var placeholder: LocalizedStringKey = "Bildunterschrift"
    var identifier = "send.caption"
    @State private var caret = 0

    private var query: MentionEditing.Query? { MentionEditing.query(text, cursor: caret, mentions: mentions) }

    var body: some View {
        VStack(spacing: 6) {
            if let q = query {
                let items = MentionPeople.suggestions(people.values, query: q.text, allLabel: ComposerMentions.allLabel)
                if !items.isEmpty {
                    MentionSuggestionList(items: items) { s in
                        let inserted = MentionEditing.insert(text, mentions: mentions, query: q, id: s.id, name: s.person?.label ?? ComposerMentions.allLabel)
                        mentions = inserted.mentions
                        caret = inserted.caret
                        text = inserted.text
                    }
                }
            }
            MentionTextView(text: $text, mentions: $mentions, caret: $caret, minHeight: 36, maxHeight: 110, identifier: identifier)
                .padding(.horizontal, 12)
                .overlay(alignment: .leading) {
                    if text.isEmpty {
                        Text(placeholder).foregroundStyle(.tertiary).padding(.leading, 12).allowsHitTesting(false)
                    }
                }
                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 18))
        }
    }
}
