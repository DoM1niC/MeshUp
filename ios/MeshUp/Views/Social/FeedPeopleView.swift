import MeshUpCore
import SwiftUI

/// Personen im Feed (FeedPeopleScreen der App): Anfragen, wem ich folge, wer mir folgt, Kontakte zum Folgen, Ausgeblendete,
/// „Wer darf mir folgen“ und der „Folge mir“-Link.
struct FeedPeopleView: View {
    @State private var contacts: [Contact] = []
    @Environment(\.feedOpen) private var feedOpen
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        let muted = feed.people.filter { $0.muted && $0.following != .none }
        List {
            if !feed.requests.isEmpty {
                Section("Möchte dir folgen") {
                    ForEach(feed.requests) { p in
                        HStack {
                            personLabel(p.key)
                            Spacer()
                            Button("Ablehnen") { Task { await feed.answer(p.key, accept: false) } }
                                .buttonStyle(.bordered)
                            Button("Annehmen") { Task { await feed.answer(p.key, accept: true) } }
                                .buttonStyle(.borderedProminent)
                        }
                        .controlSize(.small)
                    }
                }
            }
            Section("Folge ich") {
                if feed.following.isEmpty { Text("Du folgst noch niemandem.").foregroundStyle(.secondary) }
                ForEach(feed.following) { p in
                    row(p.key, detail: p.following == .requested ? String(localized: "Angefragt") : nil)
                        .swipeActions {
                            Button("Nicht mehr folgen", role: .destructive) { Task { await feed.unfollow(p.key) } }
                        }
                }
            }
            Section("Follower") {
                if feed.followers.isEmpty { Text("Dir folgt noch niemand.").foregroundStyle(.secondary) }
                ForEach(feed.followers) { p in
                    row(p.key, detail: nil)
                        .swipeActions {
                            Button("Follower entfernen", role: .destructive) { Task { await feed.removeFollower(p.key) } }
                        }
                }
            }
            if !contacts.isEmpty {
                Section("Kontakte") {
                    ForEach(contacts) { c in
                        HStack {
                            AvatarView(key: c.key, name: c.displayName, size: 36)
                            Text(c.displayName)
                            Spacer()
                            Button("Folgen") { Task { await feed.follow(c.key) } }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                        }
                    }
                }
            }
            if !muted.isEmpty {
                Section("Ausgeblendete") {
                    ForEach(muted) { p in
                        HStack {
                            personLabel(p.key)
                            Spacer()
                            Button("Einblenden") { Task { await feed.setMuted(p.key, false) } }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                        }
                    }
                }
            }
            Section {
                Picker("Wer darf mir folgen", selection: Binding(get: { feed.policy }, set: { p in Task { await feed.setPolicy(p) } })) {
                    Text("Alle").tag(FeedFollowPolicy.everyone)
                    Text("Nur meine Kontakte").tag(FeedFollowPolicy.contacts)
                    Text("Jede Anfrage bestätigen").tag(FeedFollowPolicy.approve)
                }
            } footer: {
                Text("Gilt für neue Anfragen. Wer schon folgt, bleibt; einzeln entfernen unter „Follower“.")
            }
            if let link = feed.followLink {
                Section {
                    QRCodeView(text: link)
                        .frame(width: 180, height: 180)
                        .frame(maxWidth: .infinity)
                    ShareLink(item: String(localized: "Folge mir auf MeshUp: \(link)")) {
                        Label("Link teilen", systemImage: "square.and.arrow.up")
                    }
                } header: {
                    Text("„Folge mir“-Link")
                } footer: {
                    Text("Wer diesen Code scannt oder den Link öffnet, fügt dich in MeshUp hinzu und folgt deinem Feed.")
                }
            }
        }
        .navigationTitle("Personen")
        .task(id: feed.revision) { contacts = await feed.unfollowedContacts() }
    }

    private func personLabel(_ key: String) -> some View {
        HStack {
            AvatarView(key: key, name: feed.name(key), size: 36)
            Text(feed.name(key)).lineLimit(1)
        }
    }

    private func row(_ key: String, detail: String?) -> some View {
        Button { feed.open(.person(key), sheet: feedOpen) } label: {
            HStack {
                personLabel(key)
                Spacer()
                if let detail { Text(detail).font(.caption).foregroundStyle(.secondary) }
                Image(systemName: "chevron.right").font(.caption).foregroundStyle(.tertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
