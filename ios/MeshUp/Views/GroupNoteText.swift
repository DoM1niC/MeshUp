import MeshUpCore
import SwiftUI

/// Hinweise im Gruppenverlauf („Anna hat Bea hinzugefügt“) als Satz in der Sprache des Geräts – die Texte entsprechen den
/// data_sys_*-Texten der Android-App. Der Kern speichert sie als „group:{JSON}“ (GroupNote).
enum GroupNoteText {
    /// Satz zu einer Systemnachricht; nil, wenn sie kein Gruppenhinweis ist.
    static func text(_ raw: String) -> String? {
        // Hinweise aus verbundenen Netzen („net:…“, Networks/NetText.swift).
        if let net = NetText.notice(raw) { return net }
        // Aus einem Android-Backup oder -Umzug: schon ein fertiger Satz (Devices/Room/AndroidMessages.swift).
        if let note = AndroidNote.text(raw) { return note }
        return GroupNote.decode(raw).map(text) ?? SocialNoteText.text(raw)
    }

    static func text(_ note: GroupNote) -> String {
        let by = label(note.by ?? "")
        let names = note.names.map(label).joined(separator: ", ")
        let first = note.names.first.map(label) ?? ""
        let group = note.text ?? ""
        switch note.kind {
        case .createdYou: return String(localized: "Du hast die Gruppe „\(group)“ erstellt")
        case .addedYou: return String(localized: "\(by) hat dich zur Gruppe „\(group)“ hinzugefügt")
        case .joinedYou: return String(localized: "Du bist der Gruppe „\(group)“ beigetreten")
        case .renamed: return String(localized: "\(by) hat den Gruppennamen in „\(group)“ geändert")
        case .renamedYou: return String(localized: "Du hast den Gruppennamen in „\(group)“ geändert")
        case .iconChanged: return String(localized: "\(by) hat das Gruppenbild geändert")
        case .iconRemoved: return String(localized: "\(by) hat das Gruppenbild entfernt")
        case .iconChangedYou: return String(localized: "Du hast das Gruppenbild geändert")
        case .iconRemovedYou: return String(localized: "Du hast das Gruppenbild entfernt")
        case .pinAdmins: return String(localized: "\(by) hat festgelegt, dass nur Admins Nachrichten anpinnen dürfen.")
        case .pinAll: return String(localized: "\(by) hat festgelegt, dass alle Mitglieder Nachrichten anpinnen dürfen.")
        case .pinAdminsYou: return String(localized: "Du hast festgelegt, dass nur Admins Nachrichten anpinnen dürfen.")
        case .pinAllYou: return String(localized: "Du hast festgelegt, dass alle Mitglieder Nachrichten anpinnen dürfen.")
        case .description: return String(localized: "\(by) hat die Gruppenbeschreibung geändert")
        case .descriptionRemoved: return String(localized: "\(by) hat die Gruppenbeschreibung entfernt")
        case .descriptionYou: return String(localized: "Du hast die Gruppenbeschreibung geändert")
        case .descriptionRemovedYou: return String(localized: "Du hast die Gruppenbeschreibung entfernt")
        case .announceOn: return String(localized: "\(by) hat eingestellt, dass nur Admins Nachrichten senden können")
        case .announceOff: return String(localized: "\(by) hat eingestellt, dass alle Mitglieder Nachrichten senden können")
        case .announceOnYou: return String(localized: "Du hast eingestellt, dass nur Admins Nachrichten senden können")
        case .announceOffYou: return String(localized: "Du hast eingestellt, dass alle Mitglieder Nachrichten senden können")
        case .callsOn: return String(localized: "\(by) hat Gruppenanrufe eingeschaltet")
        case .callsOff: return String(localized: "\(by) hat Gruppenanrufe ausgeschaltet")
        case .callsOnYou: return String(localized: "Du hast Gruppenanrufe eingeschaltet")
        case .callsOffYou: return String(localized: "Du hast Gruppenanrufe ausgeschaltet")
        case .moderatorOn: return String(localized: "\(by) hat \(first) zum Moderator gemacht")
        case .moderatorOff: return String(localized: "\(by) hat \(first) als Moderator entfernt")
        case .moderatorOnMe: return String(localized: "\(by) hat dich zum Moderator gemacht")
        case .moderatorOffMe: return String(localized: "\(by) hat dich als Moderator entfernt")
        case .moderatorOnYou: return String(localized: "Du hast \(first) zum Moderator gemacht")
        case .moderatorOffYou: return String(localized: "Du hast \(first) als Moderator entfernt")
        case .membersAdded: return String(localized: "\(by) hat \(names) hinzugefügt")
        case .membersAddedYou: return String(localized: "Du hast \(names) hinzugefügt")
        case .membersRemoved: return String(localized: "\(by) hat \(names) entfernt")
        case .membersRemovedBanned: return String(localized: "\(by) hat \(names) entfernt und gesperrt")
        case .membersBanned: return String(localized: "\(by) hat \(names) gesperrt")
        case .memberUnbanned: return String(localized: "\(by) hat die Sperre für \(first) aufgehoben")
        case .memberRemovedYou: return String(localized: "Du hast \(names) entfernt")
        case .memberRemovedBannedYou: return String(localized: "Du hast \(names) entfernt und gesperrt")
        case .memberBannedYou: return String(localized: "Du hast \(names) gesperrt")
        case .memberUnbannedYou: return String(localized: "Du hast die Sperre für \(first) aufgehoben")
        case .memberJoinedLink: return String(localized: "\(first) ist über den Einladungslink beigetreten")
        case .memberLeft: return String(localized: "\(first) hat die Gruppe verlassen")
        case .leftYou: return String(localized: "Du hast die Gruppe verlassen")
        case .joinRequested: return String(localized: "Beitrittsanfrage gesendet — du wirst aufgenommen, sobald ein Admin erreichbar ist.")
        case .joinRequestedAnonymous:
            return String(localized: "Du trittst anonym als „\(group)“ bei. Beitrittsanfrage gesendet — du wirst aufgenommen, sobald ein Admin erreichbar ist.")
        case .joinRejectedBanned: return String(localized: "Beitritt abgelehnt — du bist in dieser Gruppe gesperrt.")
        case .joinRejectedFull: return String(localized: "Beitritt abgelehnt — diese Community ist voll.")
        case .joinRejectedCommunity: return String(localized: "Beitritt abgelehnt — der Admin konnte nicht bestätigen, dass du in der Community bist.")
        case .joinRejectedInvalidLink: return String(localized: "Beitritt abgelehnt — der Einladungslink ist ungültig oder wurde zurückgesetzt.")
        case .admissionNotConfirmed:
            return String(localized: "Ein Admin hat deine Aufnahme nicht bestätigt — wer dich aufgenommen hat, ist in dieser Gruppe kein Moderator mehr. Du bist nicht in der Gruppe.")
        case .stateConflict:
            return String(localized: "Widersprüchlichen Gruppenstand von \(by) nicht übernommen – laut deinem Stand ist \(by) kein Admin, und der Admin, von dem dein Stand kommt, ist es in seinem nicht. Wer die Gruppe wirklich verwaltet, klärt ihr am besten direkt.")
        case .pseudonymFromOtherDevice:
            let name = group.isEmpty ? String(localized: "Anonym") : group
            return String(localized: "Anonym als „\(name)“ von deinem anderen Gerät übernommen – frühere Nachrichten bleiben dort.")
        }
    }

    /// Name aus einem Hinweis: eigene Identität („dich“), anonyme mit Kennzeichen.
    static func label(_ s: String) -> String {
        if s == GroupNote.me { return String(localized: "dich") }
        if s.hasPrefix(GroupNote.anonymousPrefix) {
            let name = String(s.dropFirst(GroupNote.anonymousPrefix.count))
            return String(localized: "\(name.isEmpty ? String(localized: "Anonym") : name) (anonym)")
        }
        return s
    }

    /// Vorschau in der Chatliste: in Gruppen mit Absender („Anna: Hallo“).
    static func preview(_ chat: ChatSummary, _ last: ChatMessage) -> String {
        let text = MessageText.preview(last)
        guard chat.group != nil, last.kind != .system else { return text }
        if last.outgoing { return String(localized: "Du: \(text)") }
        guard let sender = chat.group?.lastSender, !sender.isEmpty else { return text }
        return "\(sender): \(text)"
    }
}

/// Farbe eines Absenders im Gruppenverlauf – fest am Schlüssel, damit jeder überall gleich aussieht.
enum SenderColor {
    static func color(for key: String) -> Color {
        let hue = Double(key.utf8.reduce(0) { ($0 &* 31 &+ Int($1)) & 0xffff } % 360) / 360
        return Color(hue: hue, saturation: 0.65, brightness: 0.68)
    }
}

/// Text einer Nachricht mit Erwähnungen („@Anna“, Bereiche in UTF-16 wie in der App) – fett, eigene zusätzlich in der Akzentfarbe.
/// Mit links sind Erwähnungen einzelner Mitglieder antippbar (meshup-member:, View.mentionTaps in GroupMemberViews.swift).
enum MentionText {
    static func attributed(_ m: ChatMessage, myKey: String, links: Bool = false) -> AttributedString {
        var out = AttributedString(m.text)
        let utf16 = m.text.utf16.count
        for mention in m.mentions where mention.start >= 0 && mention.length > 0 && mention.start + mention.length <= utf16 {
            let lower = String.Index(utf16Offset: mention.start, in: m.text)
            let upper = String.Index(utf16Offset: mention.start + mention.length, in: m.text)
            guard let range = Range<AttributedString.Index>(lower..<upper, in: out) else { continue }
            out[range].font = .body.bold()
            if mention.id == myKey || mention.id == Mention.all { out[range].foregroundColor = .accentColor }
            // Andere Mitglieder antippbar: Kontaktanfrage bzw. Kontakt-Info (Views/GroupMemberViews.swift).
            else if links, mention.id.isMeshKey, let url = MemberLink.url(mention.id) { out[range].link = url }
        }
        return out
    }
}
