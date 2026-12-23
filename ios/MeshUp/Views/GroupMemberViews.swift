import MeshUpCore
import SwiftUI

/// Angetipptes Mitglied einer Gruppe (Gruppeninfo, Name über der Blase, Erwähnung).
struct GroupMemberTarget: Identifiable, Equatable {
    let key: String
    let group: String
    var id: String { group + "/" + key }
}

extension View {
    /// Mitglied angetippt ([target]): Wer in einer MeshUp-Gruppe kein gespeicherter Kontakt ist, bekommt erst das Blatt mit
    /// „Kontaktanfrage senden“ (ContactRequests im Kern), alle anderen gleich die Kontakt-Info; man selbst und anonyme Mitglieder
    /// nichts. [leave] schließt vorher, was über dem Chat liegt (etwa die Gruppeninfo), bevor „Nachricht schreiben“ den Chat öffnet.
    func groupMemberSheets(_ target: Binding<GroupMemberTarget?>, leave: @escaping () -> Void = {}) -> some View {
        modifier(GroupMemberSheets(target: target, leave: leave))
    }

    /// Verlauf eines Chats bzw. Threads: Name über der Blase ([target]) und Erwähnungen öffnen das Mitglied – in einer Gruppe eines
    /// verbundenen Netzes dessen Blatt mit „Nachricht an …“.
    func chatMembers(_ target: Binding<GroupMemberTarget?>, chat: String, title: String, enabled: Bool, leave: @escaping () -> Void = {}) -> some View {
        modifier(ChatMembers(target: target, chat: chat, title: title, enabled: enabled, leave: leave))
    }

    /// Erwähnungen mit meshup-member:-Link (Chats/FormattedText.swift) öffnen das Mitglied; andere Links wie gewohnt.
    func mentionTaps(_ open: ((String) -> Void)?) -> some View { modifier(MentionTaps(open: open)) }
}

/// Ohne Verzweigung um den Inhalt: Ob ein Chat Absender zeigt, steht erst kurz nach dem Öffnen fest – ein zweiter Zweig baute dann den
/// ganzen Verlauf neu auf.
private struct MentionTaps: ViewModifier {
    @Environment(\.openURL) private var outer
    let open: ((String) -> Void)?
    @State private var links = MentionLinks()

    func body(content: Content) -> some View {
        links.open = open
        links.outer = outer
        return content.environment(\.openURL, links.action)
    }
}

/// Immer dieselbe Aktion: Eine neue zeichnete bei jedem Durchlauf alle Blasen mit Links neu.
@MainActor
private final class MentionLinks {
    var open: ((String) -> Void)?
    var outer: OpenURLAction?
    private(set) lazy var action = OpenURLAction { [weak self] url in
        guard let self else { return .systemAction }
        if let open, let key = MemberLink.key(url) {
            open(key)
        } else if let outer {
            outer(url)
        } else {
            return .systemAction
        }
        return .handled
    }
}

/// Link einer Erwähnung auf ein Mitglied („meshup-member:<Schlüssel>“) – nur innerhalb der App.
enum MemberLink {
    static let scheme = "meshup-member"

    static func url(_ key: String) -> URL? {
        key.addingPercentEncoding(withAllowedCharacters: .alphanumerics).flatMap { URL(string: scheme + ":" + $0) }
    }

    static func key(_ url: URL) -> String? {
        guard url.scheme == scheme else { return nil }
        let raw = url.absoluteString.dropFirst(scheme.count + 1)
        return String(raw).removingPercentEncoding.flatMap { $0.isEmpty ? nil : $0 }
    }
}

private struct ChatMembers: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var target: GroupMemberTarget?
    let chat: String
    let title: String
    let enabled: Bool
    let leave: () -> Void

    func body(content: Content) -> some View {
        content
            .groupMemberSheets(Binding(get: { target.flatMap { $0.key.isNetChat ? nil : $0 } }, set: { target = $0 }), leave: leave)
            .netMemberSheet(Binding(get: { target.flatMap { $0.key.isNetChat ? net($0.key) : nil } }, set: { if $0 == nil { target = nil } }), close: leave)
            .mentionTaps(enabled ? { target = GroupMemberTarget(key: $0, group: chat) } : nil)
    }

    private func net(_ key: String) -> NetMemberTarget { NetMemberTarget(chat: chat, group: title, key: key, name: model.name(of: key)) }
}

/// Was nach dem Blatt „Kontaktanfrage senden“ geschieht.
enum GroupMemberNext: Equatable {
    case info(GroupMemberTarget)
    case chat(GroupMemberTarget)
}

private struct GroupMemberSheets: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var target: GroupMemberTarget?
    let leave: () -> Void
    @State private var request: GroupMemberTarget?
    @State private var info: GroupMemberTarget?
    @State private var next: GroupMemberNext?

    func body(content: Content) -> some View {
        content
            .onChange(of: target) { _, t in
                guard let t else { return }
                target = nil
                Task {
                    switch await model.groupMemberTap(t.key, in: t.group) {
                    case .none: break
                    case .request: request = t
                    case .info: info = t
                    }
                }
            }
            .sheet(item: $request, onDismiss: afterRequest) { t in
                ContactRequestSheet(target: t, name: model.name(of: t.key)) { action in
                    next = action
                    request = nil
                }
            }
            .sheet(item: $info) { t in
                ContactInfoView(key: t.key, name: model.name(of: t.key), verified: model.chats.first { $0.id == t.key }?.contact.verified ?? false,
                                leave: leave)
            }
    }

    private func afterRequest() {
        let action = next
        next = nil
        switch action {
        case .info(let t):
            info = t
        case .chat(let t):
            leave()
            // Erst wenn die Blätter zu sind – sonst bleibt der neue Chat darunter.
            Task {
                try? await Task.sleep(for: .milliseconds(450))
                model.openDirectChat(t.key, from: t.group)
            }
        case nil:
            break
        }
    }
}

/// Mitglied einer MeshUp-Gruppe angetippt, das kein gespeicherter Kontakt ist (ContactRequestSheet der App): Bild, Name wie in
/// der Gruppe, „Nicht in deinen Kontakten“ und darunter „Kontaktanfrage senden“ (speichert den Kontakt und stellt sich vor, mit
/// der Gruppe als Herkunft), „Nachricht schreiben“ und „Kontakt-Info“.
struct ContactRequestSheet: View {
    @Environment(AppModel.self) private var model
    let target: GroupMemberTarget
    let name: String
    let done: (GroupMemberNext?) -> Void
    @State private var sent = false
    @State private var failed = false
    @State private var busy = false

    var body: some View {
        List {
            Section {
                VStack(spacing: 6) {
                    AvatarView(key: target.key, name: name, size: 72)
                    Text(name).font(.title3.bold()).multilineTextAlignment(.center)
                    Text("Nicht in deinen Kontakten").font(.subheadline).foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
            }
            Section {
                if sent {
                    Label("Kontaktanfrage an \(name) gesendet", systemImage: "checkmark.circle.fill")
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("member.requestSent")
                } else {
                    Button {
                        busy = true
                        Task {
                            sent = await model.sendContactRequest(target.key, in: target.group)
                            failed = !sent
                            busy = false
                            if sent {
                                try? await Task.sleep(for: .seconds(1.5))
                                done(nil)
                            }
                        }
                    } label: {
                        Label("Kontaktanfrage senden", systemImage: "person.badge.plus")
                    }
                    .disabled(busy)
                    .accessibilityIdentifier("member.request")
                }
                if failed { Text("Hat nicht geklappt").font(.footnote).foregroundStyle(.red) }
                Button { done(.chat(target)) } label: {
                    Label("Nachricht schreiben", systemImage: "bubble.left")
                }
                .accessibilityIdentifier("member.message")
                Button { done(.info(target)) } label: {
                    Label("Kontakt-Info", systemImage: "info.circle")
                }
                .accessibilityIdentifier("member.info")
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// Suchfeld „Mitglieder suchen“ über der Mitgliederliste (MemberSearchField der App, ab MemberSearch.minMembers Mitgliedern):
/// filtert live beim Tippen, das Kreuz leert es.
struct MemberSearchField: View {
    @Binding var query: String

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
            TextField("Mitglieder suchen", text: Binding(get: { query }, set: { query = MemberSearch.clean($0) }))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .accessibilityIdentifier("group.memberSearch")
            if !query.isEmpty {
                Button { query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Abbrechen")
            }
        }
    }
}
