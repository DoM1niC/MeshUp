import MeshUpCore
import SwiftUI

/// Kontaktinfo (ContactInfoScreen der App): Banner, großes Profilbild (antippen zeigt sie groß bzw. den Status), Name, Kurz-ID,
/// „zuletzt online“, Knöpfe für Nachricht, Anrufe und Suche, Info, Medien, Feed, Einstellungen des Chats, Verschlüsselung, Geräte
/// und Gruppen. Bild und Info zeigt nur, was der Kontakt für uns freigegeben hat.
struct ContactInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let key: String
    let name: String
    let verified: Bool
    /// Schließt, was unter der Info liegt (Gruppeninfo, Status), wenn sie in einen Chat führt.
    var leave: () -> Void = {}
    @State private var banner: UIImage?
    @State private var showSafety = false
    @State private var viewing: ViewedImage?
    /// Geräte, gemeinsame Gruppen, leeren, blockieren, löschen, „Namen ändern“ (Contacts/ContactInfoExtras.swift).
    @State private var extras = ContactInfoExtras()

    private var about: String { ProfileModel.shared.about(of: key) }
    private var photo: UIImage? { ProfileModel.shared.avatar(key) }
    private var ring: AvatarView.StoryRing { StatusModel.shared.ring(for: key) }
    private var own: Bool { key == model.myKey }
    private var title: String { extras.contact?.displayName ?? name }

    private func close() {
        dismiss()
        leave()
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    header
                    names
                    if !own { ChatInfoButtons(chat: key, leave: close) }
                }
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                if !about.isEmpty || extras.unsaved {
                    Section {
                        if !about.isEmpty {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(about).textSelection(.enabled)
                                Text("Info").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        if extras.unsaved {
                            Button { Task { await extras.save(key, name: name) } } label: {
                                Label("Zu Kontakten hinzufügen", systemImage: "person.badge.plus")
                            }
                            .accessibilityIdentifier("contact.save")
                        }
                    }
                }
                if !own { ChatInfoContent(chat: key, title: title, leave: close) }
                // Feed des Kontakts (FeedProfileSection der App): Folgen, Antippen öffnet seine Beiträge.
                if FeedRules.validKey(key) && !own {
                    Section { FeedContactRow(key: key) }
                }
                if !own { ChatInfoSettings(chat: key, storyAuthor: extras.contact?.saved == true ? key : nil, timer: true) }
                Section {
                    Button { showSafety = true } label: {
                        NetCaptionLabel("Verschlüsselung", String(localized: "Nachrichten und Anrufe sind Ende-zu-Ende-verschlüsselt. Tippe zum Verifizieren."),
                                        icon: isVerified ? "checkmark.seal.fill" : "lock.shield")
                    }
                    .foregroundStyle(Color.primary)
                    .accessibilityIdentifier("contact.safety")
                    if !extras.devices.isEmpty {
                        LabeledContent {
                            Text(ContactInfoExtras.summary(extras.devices))
                        } label: {
                            Label("Geräte", systemImage: "laptopcomputer.and.iphone")
                        }
                        .accessibilityIdentifier("contact.devices")
                    }
                } footer: {
                    Text(key)
                        .font(.system(.caption2, design: .monospaced))
                        .textSelection(.enabled)
                }
                ContactInfoSections(key: key, name: title, extras: extras, close: close)
            }
            .navigationTitle("Kontaktinfo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
            }
            .sheet(isPresented: $showSafety) { SafetyNumberView(key: key, name: title) }
            .imageViewer($viewing)
            .contactInfoExtras(key: key, name: title, extras: extras, close: close)
            .task(id: ProfileModel.shared.profiles[key]?.bannerHash) { banner = await ProfileModel.shared.banner(of: key) }
        }
    }

    private var isVerified: Bool { extras.contact?.verified ?? verified }

    // ---------------------------------------------------------------- Kopf

    private var header: some View {
        VStack(spacing: 0) {
            Button { viewing = banner.map { ViewedImage(image: $0) } } label: {
                Group {
                    if let banner {
                        Image(uiImage: banner).resizable().scaledToFill()
                    } else {
                        Rectangle().fill(MeshTheme.accent.opacity(0.18).gradient)
                    }
                }
                .frame(height: 130)
                .frame(maxWidth: .infinity)
                .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .allowsHitTesting(banner != nil)
            .accessibilityLabel("Banner ansehen")
            .accessibilityHidden(banner == nil)
            avatar
                .background(Circle().fill(Color(.systemGroupedBackground)).padding(-4))
                .offset(y: -52)
                .padding(.bottom, -52)
        }
        .listRowInsets(EdgeInsets())
    }

    /// Mit laufendem Status und Profilbild fragt ein Menü, was man sehen will; sonst geht gleich auf, was da ist.
    @ViewBuilder
    private var avatar: some View {
        let picture = AvatarView(key: key, name: title, size: 104, ring: ring)
        if ring != .none, let photo {
            Menu {
                Button(action: openStory) { Label("Status ansehen", systemImage: "circle.dashed") }
                Button { viewing = ViewedImage(image: photo) } label: { Label("Profilbild ansehen", systemImage: "person.crop.circle") }
            } label: { picture }
            .accessibilityLabel("Status oder Profilbild ansehen")
            .accessibilityIdentifier("contact.avatar")
        } else {
            Button { if ring != .none { openStory() } else { viewing = photo.map { ViewedImage(image: $0) } } } label: { picture }
                .buttonStyle(.plain)
                .allowsHitTesting(ring != .none || photo != nil)
                .accessibilityLabel(ring != .none ? "Status ansehen" : "Profilbild ansehen")
                .accessibilityHidden(ring == .none && photo == nil)
                .accessibilityIdentifier("contact.avatar")
        }
    }

    /// Der Betrachter liegt über allem (RootView) – erst öffnen, wenn dieses Blatt weg ist.
    private func openStory() {
        ChatJump.after(close) { StatusModel.shared.open(author: key) }
    }

    private var names: some View {
        VStack(spacing: 3) {
            HStack(spacing: 6) {
                Text(title).font(.title2.bold()).multilineTextAlignment(.center)
                if isVerified {
                    Image(systemName: "checkmark.seal.fill").foregroundStyle(.green).accessibilityLabel("Bestätigt")
                }
            }
            if let c = extras.contact, let alias = c.alias, !alias.isEmpty, !c.name.isEmpty, alias != c.name {
                Text("~\(c.name)").font(.subheadline).foregroundStyle(.secondary)
            }
            if let id = ShortId.text(key) {
                Text(id).font(.system(.subheadline, design: .monospaced)).foregroundStyle(.secondary).textSelection(.enabled)
                    .accessibilityLabel("Kurz-ID \(id)")
                    .accessibilityIdentifier("contact.shortId")
            }
            if model.isOnline(key) {
                Text("online").font(.subheadline).foregroundStyle(.secondary)
            } else if let seen = AccountModel.shared.lastSeenText(extras.contact) {
                Text(seen).font(.subheadline).foregroundStyle(.secondary)
            }
            if let peer = NearbyModel.shared.peers.first(where: { $0.account == key }) {
                Text("In der Nähe · \(peer.via)").font(.footnote).foregroundStyle(.green)
            }
        }
        .frame(maxWidth: .infinity)
    }
}

/// Kurz-ID eines Kontos wie in der App (formatShortId): „1A2B 3C4D 5E6F 7A8B“.
enum ShortId {
    static func text(_ key: String) -> String? {
        guard key.isMeshKey, let data = Data(hex: key) else { return nil }
        let id = Array(shortIdOf(data).uppercased())
        return stride(from: 0, to: id.count, by: 4).map { String(id[$0..<min($0 + 4, id.count)]) }.joined(separator: " ")
    }
}
