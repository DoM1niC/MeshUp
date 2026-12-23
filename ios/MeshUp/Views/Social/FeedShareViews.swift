import MeshUpCore
import SwiftUI

// ---------------------------------------------------------------- Navigation im Feed

/// Wohin ein Tipp im Feed führt: im Reiter über FeedModel.path, in einem Blatt (Karte im Chat, Kontaktinfo) über dessen eigenen
/// Stapel ([FeedSheet]). nil = Reiter.
private struct FeedOpenKey: EnvironmentKey {
    static let defaultValue: (@MainActor (FeedRoute) -> Void)? = nil
}

extension EnvironmentValues {
    var feedOpen: (@MainActor (FeedRoute) -> Void)? {
        get { self[FeedOpenKey.self] }
        set { self[FeedOpenKey.self] = newValue }
    }
}

extension FeedModel {
    /// [route] öffnen – im Blatt über [sheet], sonst im Reiter (doppelt hintereinander nicht).
    func open(_ route: FeedRoute, sheet: (@MainActor (FeedRoute) -> Void)?) {
        if let sheet { sheet(route) } else if path.last != route { path.append(route) }
    }
}

/// Ziel einer Route im Feed.
struct FeedDestination: View {
    let route: FeedRoute

    var body: some View {
        switch route {
        case .post(let ref): FeedPostView(ref: ref)
        case .person(let key): FeedProfileView(key: key)
        case .people: FeedPeopleView()
        case .tag(let tag): FeedTagView(tag: tag)
        case .settings: FeedSettingsView()
        case .scheduled: FeedScheduledView()
        }
    }
}

extension View {
    /// Die Ziele des Feeds in einem NavigationStack.
    func feedDestinations() -> some View {
        navigationDestination(for: FeedRoute.self) { FeedDestination(route: $0) }
    }
}

/// Feed in einem Blatt außerhalb des Reiters (geteilter Beitrag im Chat, Feed eines Kontakts): eigener Stapel, „Fertig“ schließt.
struct FeedSheet: View {
    let start: FeedRoute
    @State private var path: [FeedRoute] = []
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack(path: $path) {
            FeedDestination(route: start)
                .feedDestinations()
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .chatNotices(bottom: 12)
        .environment(\.feedOpen) { route in
            if route != start && path.last != route { path.append(route) }
        }
    }
}

// ---------------------------------------------------------------- In Chat teilen

/// „In Chat teilen“ (FeedParts der App): Chats wählen, je Chat geht der Link mit der Karte (Verfasser, Text, Bild).
struct FeedShareSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let item: FeedItem
    @State private var selected = Set<String>()
    @State private var sending = false
    @State private var failed = false

    /// Chats, in die man schreiben kann (wie die App): keine gesperrten, archivierten, verlassenen, Pseudonym- und Netz-Chats (dort
    /// gibt es keine Karte) und keine Broadcast-Listen.
    private var chats: [ChatSummary] {
        model.chats.filter { chat in
            !chat.contact.key.isNetChat && !chat.contact.blocked && chat.broadcast == nil && !chat.settings.archived && !AccountModel.shared.isLocked(chat.contact.key)
                && chat.group.map { $0.active && $0.selfKey == nil } ?? true
        }
    }

    var body: some View {
        NavigationStack {
            List(chats, selection: $selected) { chat in
                HStack(spacing: 12) {
                    if let g = chat.group {
                        GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash, size: 36)
                    } else {
                        AvatarView(key: chat.contact.key, name: chat.contact.displayName, size: 36)
                    }
                    Text(chat.contact.displayName).lineLimit(1)
                }
                .tag(chat.contact.key)
            }
            .environment(\.editMode, .constant(.active))
            .overlay { if chats.isEmpty { ContentUnavailableView("Noch keine Chats.", systemImage: "bubble.left.and.bubble.right") } }
            .navigationTitle("Teilen an …")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if sending { ProgressView() } else {
                        Button("Senden") { send() }
                            .disabled(selected.isEmpty)
                            .accessibilityIdentifier("feed.share.send")
                    }
                }
            }
            .alert("Der Beitrag konnte nicht gesendet werden.", isPresented: $failed) { Button("OK") { dismiss() } }
        }
    }

    private func send() {
        sending = true
        let targets = chats.map(\.contact.key).filter(selected.contains)
        Task {
            let ok = await FeedModel.shared.share(item, to: targets)
            sending = false
            if ok { dismiss() } else { failed = true }
        }
    }
}

// ---------------------------------------------------------------- Stimmen einer Umfrage

/// „Stimmen ansehen“ (FeedVotersSheet der App): je Antwort, wer sie gewählt hat – nur am eigenen Beitrag.
struct FeedVotersView: View {
    let item: FeedItem
    let poll: FeedPoll
    @State private var voters: [FeedVoter] = []
    @State private var loaded = false
    @Environment(\.dismiss) private var dismiss
    @Environment(\.feedOpen) private var feedOpen

    var body: some View {
        NavigationStack {
            List {
                if loaded && voters.isEmpty {
                    Text("Noch keine Stimmen").foregroundStyle(.secondary)
                }
                ForEach(poll.options.indices, id: \.self) { i in
                    let chose = voters.filter { FeedRules.chosen($0.choice).contains(i) }
                    if !chose.isEmpty {
                        Section("\(poll.options[i]) · \(chose.count)") {
                            ForEach(chose) { v in
                                Button {
                                    dismiss()
                                    FeedModel.shared.open(.person(v.key), sheet: feedOpen)
                                } label: {
                                    HStack(spacing: 12) {
                                        AvatarView(key: v.key, name: v.name, size: 36)
                                        Text(v.name).lineLimit(1)
                                    }
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Stimmen ansehen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task {
                voters = await FeedModel.shared.voters(item.postId)
                loaded = true
            }
        }
        .presentationDetents([.medium, .large])
    }
}
