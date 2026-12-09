import MeshUpCore
import SwiftUI

/// Wer reagiert bzw. wie abgestimmt hat (Reactions.kt und Polls.kt der App). In Ankündigungsgruppen kommen Reaktionen und
/// Stimmen der anderen Mitglieder nur als Zähler (Community/Tallies.swift): Sie erscheinen je Emoji bzw. Antwort als
/// „N weitere Mitglieder“ mit Gruppensymbol – nie als Person.
enum MessageDetails: Identifiable, Hashable {
    case reactions(String)
    case votes(String)

    var id: String {
        switch self {
        case .reactions(let id): return "r/" + id
        case .votes(let id): return "v/" + id
        }
    }

    var messageId: String {
        switch self {
        case .reactions(let id), .votes(let id): return id
        }
    }

    /// Einträge im Kontextmenü einer Nachricht: „Reaktionen“ bzw. „Stimmen ansehen“, wenn es etwas zu sehen gibt.
    @MainActor @ViewBuilder
    static func menu(for m: ChatMessage, show: @escaping @MainActor (MessageDetails) -> Void) -> some View {
        if !m.reactions.isEmpty {
            Button { show(.reactions(m.id)) } label: { Label("Reaktionen", systemImage: "face.smiling") }
        }
        if m.poll != nil && !m.votes.isEmpty {
            Button { show(.votes(m.id)) } label: { Label("Stimmen ansehen", systemImage: "chart.bar") }
        }
    }

    /// „N weitere Mitglieder“ (chat_reactions_others der App).
    static func others(_ n: Int) -> String {
        n == 1 ? String(localized: "1 weiteres Mitglied") : String(localized: "\(n) weitere Mitglieder")
    }
}

/// Blatt mit den Details; folgt der Nachricht im offenen Chat (neue Reaktionen erscheinen sofort).
struct MessageDetailsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let details: MessageDetails
    let chat: String

    private var message: ChatMessage? { model.messages.first { $0.id == details.messageId } }
    private var me: String { model.chatSelfKey(chat) }

    var body: some View {
        NavigationStack {
            List {
                if let m = message {
                    switch details {
                    case .reactions: reactions(m)
                    case .votes: votes(m)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private var title: String {
        switch details {
        case .reactions:
            let n = message?.reactions.values.filter { !$0.emoji.isEmpty }.count ?? 0
            return n == 1 ? String(localized: "1 Reaktion") : String(localized: "\(n) Reaktionen")
        case .votes: return String(localized: "Abstimmungsdetails")
        }
    }

    private func name(_ key: String) -> String { key == me ? String(localized: "Du") : model.name(of: key) }

    @ViewBuilder
    private func reactions(_ m: ChatMessage) -> some View {
        let split = Tallies.split(m.reactions, me: me)
        ForEach(split.named, id: \.key) { r in
            let mine = r.key == me
            Button {
                if mine { Task { await model.react(r.emoji, to: m) } }
            } label: {
                HStack(spacing: 12) {
                    AvatarView(key: r.key, name: name(r.key), size: 36)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(name(r.key)).fontWeight(.medium)
                        if mine { Text("Zum Entfernen tippen").font(.caption).foregroundStyle(.secondary) }
                    }
                    Spacer()
                    Text(r.emoji).font(.title3)
                }
            }
            .buttonStyle(.plain)
            .disabled(!mine)
            .accessibilityIdentifier(mine ? "reactions.mine" : "reactions.person")
        }
        ForEach(split.others, id: \.emoji) { o in
            HStack(spacing: 12) {
                OthersBadge()
                Text(MessageDetails.others(o.count))
                Spacer()
                Text(o.emoji).font(.title3)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("reactions.others")
        }
    }

    @ViewBuilder
    private func votes(_ m: ChatMessage) -> some View {
        let options = m.poll?.options ?? []
        let counts = m.voteCounts()
        ForEach(Array(options.enumerated()), id: \.offset) { i, option in
            let voters = Tallies.voters(m.votes, option: i, me: me)
            let n = counts.indices.contains(i) ? counts[i] : 0
            Section {
                ForEach(voters.named, id: \.self) { key in
                    HStack(spacing: 12) {
                        AvatarView(key: key, name: name(key), size: 32)
                        Text(name(key)).lineLimit(1)
                    }
                }
                if voters.others > 0 {
                    HStack(spacing: 12) {
                        OthersBadge(size: 32)
                        Text(MessageDetails.others(voters.others))
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("votes.others")
                }
            } header: {
                HStack {
                    Text(option)
                    Spacer()
                    Text(n == 1 ? String(localized: "1 Stimme") : String(localized: "\(n) Stimmen"))
                }
            }
        }
    }
}

/// Gruppensymbol statt Profilbild für „N weitere Mitglieder“.
private struct OthersBadge: View {
    var size: CGFloat = 36

    var body: some View {
        Image(systemName: "person.3.fill")
            .font(.system(size: size * 0.36))
            .foregroundStyle(.secondary)
            .frame(width: size, height: size)
            .background(Circle().fill(Color(.tertiarySystemFill)))
            .accessibilityHidden(true)
    }
}
