import MeshUpCore
import SwiftUI

/// Kontaktanfrage aus einer Gruppe heraus (ui/chat/ContactRequestSheet.kt, data/ContactRequests.kt): Mitglied einer
/// MeshUp-Gruppe angetippt (Name über der Blase, Erwähnung), das kein gespeicherter Kontakt ist – Profilbild, Name wie in der
/// Gruppe, „Nicht in deinen Kontakten“ und darunter „Kontaktanfrage senden“, „Nachricht schreiben“ und „Kontakt-Info“. Alle
/// anderen (gespeichert, blockiert, anonym, ich selbst) bekommen gleich die Kontakt-Info.
struct MemberTap: Identifiable, Equatable {
    let key: String
    let group: String
    var id: String { key }
}

/// Erwähnungen in Blasen als Link (MentionText): Antippen meldet das Mitglied.
enum MemberLink {
    static let scheme = "meshup-member"

    static func url(_ key: String) -> URL? { URL(string: "\(scheme):\(key)") }

    static func key(_ url: URL) -> String? {
        guard url.scheme == scheme else { return nil }
        let key = url.absoluteString.dropFirst(scheme.count + 1)
        return key.isEmpty ? nil : String(key)
    }
}

extension AppModel {
    func offersContactRequest(_ tap: MemberTap) async -> Bool {
        await messenger?.offersContactRequest(tap.key, in: tap.group) ?? false
    }

    /// true = gesendet.
    func sendContactRequest(_ tap: MemberTap) async -> Bool {
        let sent = (try? await messenger?.sendContactRequest(tap.key, in: tap.group)) ?? false
        if sent { await refresh() }
        return sent
    }

    /// „Nachricht schreiben“: Chat mit dem Mitglied (ohne es zu speichern) öffnen.
    func openMemberChat(_ tap: MemberTap) async {
        await messenger?.startChat(withMember: tap.key, in: tap.group)
        pendingChat = tap.key
    }
}

/// Blätter am Gruppen-Chat: erst prüfen, ob die Anfrage angeboten wird, sonst gleich die Kontakt-Info.
struct ContactRequestSheets: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var tapped: MemberTap?
    @State private var request: MemberTap?
    @State private var info: MemberTap?
    @State private var sentTo: String?

    func body(content: Content) -> some View {
        content
            .environment(\.openURL, OpenURLAction { url in
                guard let key = MemberLink.key(url) else { return .systemAction }
                if let group = model.openChat, key != model.myKey { tapped = MemberTap(key: key, group: group) }
                return .handled
            })
            .onChange(of: tapped) { _, tap in
                guard let tap else { return }
                tapped = nil
                Task {
                    if await model.offersContactRequest(tap) { request = tap } else { info = tap }
                }
            }
            .sheet(item: $request) { tap in
                ContactRequestSheet(name: model.name(of: tap.key), key: tap.key) {
                    request = nil
                    Task {
                        if await model.sendContactRequest(tap) { sentTo = model.name(of: tap.key) }
                    }
                } onMessage: {
                    request = nil
                    Task { await model.openMemberChat(tap) }
                } onInfo: {
                    request = nil
                    // Erst schließen, dann das nächste Blatt (MemberSheet: eine Aktion schließt das Blatt erst).
                    Task {
                        try? await Task.sleep(nanoseconds: 350_000_000)
                        info = tap
                    }
                }
            }
            .sheet(item: $info) { tap in
                MemberContactInfo(tap: tap)
            }
            .alert(sentTo.map { String(localized: "Kontaktanfrage an \($0) gesendet") } ?? "", isPresented: Binding(get: { sentTo != nil }, set: { if !$0 { sentTo = nil } })) {
                Button("OK", role: .cancel) { sentTo = nil }
            }
    }
}

/// Kontakt-Info eines Mitglieds (mit aktuellem Stand, ob verifiziert).
private struct MemberContactInfo: View {
    @Environment(AppModel.self) private var model
    let tap: MemberTap
    @State private var contact: Contact?

    var body: some View {
        ContactInfoView(key: tap.key, name: contact?.displayName ?? model.name(of: tap.key), verified: contact?.verified ?? false)
            .task { contact = await model.messenger?.contact(tap.key) }
    }
}

struct ContactRequestSheet: View {
    let name: String
    let key: String
    let onRequest: () -> Void
    let onMessage: () -> Void
    let onInfo: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            AvatarView(key: key, name: name, size: 64)
                .padding(.top, 28)
            Text(name).font(.title3.bold()).lineLimit(1).padding(.top, 10)
            Text("Nicht in deinen Kontakten").font(.subheadline).foregroundStyle(.secondary).padding(.top, 2)
            VStack(spacing: 0) {
                action("Kontaktanfrage senden", "person.badge.plus", id: "member.request", onRequest)
                Divider().padding(.leading, 52)
                action("Nachricht schreiben", "bubble.left", id: "member.message", onMessage)
                Divider().padding(.leading, 52)
                action("Kontakt-Info", "info.circle", id: "member.info", onInfo)
            }
            .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 12))
            .padding(16)
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity)
        .background(Color(.systemGroupedBackground))
        .presentationDetents([.height(340)])
        .presentationDragIndicator(.visible)
    }

    private func action(_ title: LocalizedStringKey, _ icon: String, id: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Label(title, systemImage: icon)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 14)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
    }
}

extension View {
    /// Mitglied angetippt → Kontaktanfrage bzw. Kontakt-Info (Gruppen-Chat).
    func contactRequests(_ tapped: Binding<MemberTap?>) -> some View { modifier(ContactRequestSheets(tapped: tapped)) }
}

/// Hinweis im Chat beim Empfänger einer Kontaktanfrage (ContactRequests.introText): über eine Gruppe, über das Verzeichnis
/// bzw. ohne Herkunft. Der Name steht im Chat schon oben.
enum IntroText {
    static func text(_ systemText: String) -> String? {
        switch ContactRequests.origin(systemText) {
        case .group(let title): return String(localized: "hat dich über die Gruppe „\(title)“ als Kontakt hinzugefügt")
        case .directory: return String(localized: "hat dich über deine Telefonnummer oder E-Mail-Adresse gefunden und als Kontakt hinzugefügt")
        case .plain: return String(localized: "hat dich als Kontakt hinzugefügt")
        case nil: return nil
        }
    }
}
