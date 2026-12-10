import MeshUpCore
import SwiftUI

// ---------------------------------------------------------------- Geteilter Beitrag im Chat

/// Linkvorschau einer Nachricht: ein geteilter Feed-Beitrag als eigene Karte, sonst die gewöhnliche (LinkCard).
struct MessageLinkContent: View {
    let message: ChatMessage

    var body: some View {
        if let url = FeedShareCard.url(of: message) {
            FeedShareCard(url: url, link: message.link)
        } else if let link = message.link {
            LinkCard(link: link)
        }
    }
}

/// Geteilter Feed-Beitrag im Chat (FeedShareCard der App): „Beitrag im Feed“, das Bild, Verfasser und Text; antippen öffnet den
/// Beitrag. Leerer Titel = der Beitrag wurde gelöscht.
struct FeedShareCard: View {
    let url: String
    let link: LinkPreview?
    @State private var open = false

    /// Link eines geteilten Beitrags an [message] (Vorschau bzw. der Text selbst), sonst nil.
    static func url(of message: ChatMessage) -> String? {
        let raw = message.link?.url ?? message.text.trimmingCharacters(in: .whitespacesAndNewlines)
        return FeedRules.parseShareUrl(raw) != nil ? raw : nil
    }

    /// Steht im Text nur der Link? Dann zeigt die Blase nur die Karte.
    static func hidesText(_ message: ChatMessage) -> Bool {
        guard let url = url(of: message) else { return false }
        return message.text.trimmingCharacters(in: .whitespacesAndNewlines) == url
    }

    /// Vorschau in der Chatliste: steht nur der Link eines geteilten Beitrags im Text, „Beitrag im Feed“ (wie die App).
    nonisolated static func preview(_ message: ChatMessage) -> String? {
        FeedRules.parseShareUrl(message.text.trimmingCharacters(in: .whitespacesAndNewlines)) != nil ? String(localized: "Beitrag im Feed") : nil
    }

    private var gone: Bool { link?.title == "" }

    var body: some View {
        Button { if !gone { open = true } } label: {
            VStack(alignment: .leading, spacing: 0) {
                Label("Beitrag im Feed", systemImage: "newspaper")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.tint)
                    .padding(.horizontal, 10)
                    .padding(.top, 8)
                    .padding(.bottom, 6)
                if let data = link?.image, let image = UIImage(data: data) {
                    Color.clear
                        .aspectRatio(min(max(image.size.width / max(image.size.height, 1), 1), 2.4), contentMode: .fit)
                        .overlay { Image(uiImage: image).resizable().scaledToFill() }
                        .clipped()
                }
                VStack(alignment: .leading, spacing: 3) {
                    if let title = link?.title, !title.isEmpty { Text(title).font(.subheadline.bold()).lineLimit(1) }
                    if let text = link?.description { Text(text).font(.subheadline).lineLimit(6) }
                    Text(gone ? "Dieser Beitrag ist nicht mehr verfügbar" : "Beitrag ansehen")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(gone ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tint))
                        .padding(.top, 4)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 8)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10))
            .clipShape(RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("feed.shareCard")
        .sheet(isPresented: $open) {
            if let ref = FeedRules.parseShareUrl(url) { FeedSheet(start: .post(ref)) }
        }
    }
}

// ---------------------------------------------------------------- Feed im Profil eines Kontakts

/// Eine Zeile „Feed“ in der Kontaktinfo (FeedProfileSection der App): Stand („Folgt dir“, „Beiträge“ …) und rechts Folgen;
/// antippen öffnet seinen Feed.
struct FeedContactRow: View {
    let key: String
    @State private var posts = 0
    @State private var open = false
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        let person = feed.person(key)
        let following = person?.following ?? FeedPerson.Following.none
        HStack(spacing: 12) {
            Button { open = true } label: {
                HStack(spacing: 12) {
                    Image(systemName: "newspaper").foregroundStyle(.tint).frame(width: 28)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Feed").foregroundStyle(.primary)
                        Text(subtitle(person, following: following)).font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("contact.feed")
            switch following {
            case .none:
                Button("Folgen") { Task { await feed.follow(key) } }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .accessibilityIdentifier("contact.feed.follow")
            case .requested, .following:
                Menu(following == .requested ? "Angefragt" : "Folge ich") {
                    Button("Nicht mehr folgen", role: .destructive) { Task { await feed.unfollow(key) } }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
        }
        .task(id: feed.revision) { posts = await feed.posts(of: key).count }
        .sheet(isPresented: $open) { FeedSheet(start: .person(key)) }
    }

    private func subtitle(_ person: FeedPerson?, following: FeedPerson.Following) -> String {
        if person?.follower == true { return String(localized: "Folgt dir") }
        if posts == 0 && following == .none { return String(localized: "Folge, um neue Beiträge zu sehen.") }
        if posts == 0 { return String(localized: "Noch keine Beiträge.") }
        return String(localized: "Beiträge")
    }
}
