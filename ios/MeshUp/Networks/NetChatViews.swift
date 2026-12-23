import MeshUpCore
import SwiftUI

// Netz-Chats im Chat (ui/chat der App, Netz-Zweige): Hinweis „bis zu deiner Bridge“, Kopfzeile, Einladungen und Sendefehler
// an den Nachrichten, Menü (Blockieren, Verlauf), Chatinfo. ChatView ruft das nur für Chats „x:…“ auf.

/// Zweite Zeile im Chatkopf: online bzw. zuletzt online (presence.v1, solange der Chat offen ist), Teilnehmer, sonst das Netz.
struct NetChatSubtitle: View {
    @State private var nets = NetworksModel.shared
    let chat: String

    var body: some View {
        if let text { Text(text) }
    }

    private var text: String? {
        guard let c = nets.open, c.id == chat else { return nets.badge(for: chat) }
        let network = NetText.networkName(c.network, bridge: nets.bridge(c.bridge))
        if c.isDirect, let p = nets.openPresence {
            if p.online {
                // Steam: „spielt Counter-Strike 2“ statt nur „online“, sonst abwesend bzw. beschäftigt.
                if let game = p.activity, !game.isEmpty { return String(localized: "spielt \(game) · \(network)") }
                if p.status == "away" { return String(localized: "abwesend · \(network)") }
                if p.status == "busy" { return String(localized: "beschäftigt · \(network)") }
                return String(localized: "online · \(network)")
            }
            if p.lastSeen > 0 {
                let date = Date(timeIntervalSince1970: Double(p.lastSeen) / 1000)
                return String(localized: "zuletzt online \(date.formatted(.relative(presentation: .named))) · \(network)")
            }
        }
        if !c.isDirect, c.memberCount > 0 { return String(localized: "\(c.memberCount) Teilnehmer · \(network)") }
        return NetText.via(network)
    }
}

/// Ganz oben im Netz-Chat (NetHistoryState der App): Ältere Nachrichten werden geladen, der Verlauf wird übertragen, oder es gibt keine
/// älteren mehr. Sonst nichts.
struct NetHistoryChip: View {
    let chat: String

    var body: some View {
        let nets = NetworksModel.shared
        let loading = nets.backfills[chat]?.loading == true
        let sync = nets.chats[chat].flatMap { nets.sync[$0.bridge] }.flatMap { $0.active ? $0 : nil }
        if let text = text(loading: loading, sync: sync, done: nets.backfills[chat]?.done == true) {
            HStack(spacing: 8) {
                if loading || sync != nil { ProgressView().controlSize(.mini) }
                Text(text).font(.caption)
            }
            .foregroundStyle(MeshTheme.chat.onSystemChip)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .background(MeshTheme.chat.systemChip, in: Capsule())
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("chat.netHistory")
        }
    }

    private func text(loading: Bool, sync: NetSync?, done: Bool) -> String? {
        if loading { return String(localized: "Ältere Nachrichten werden geladen …") }
        if let sync {
            return sync.chats > 0 ? String(localized: "Verlauf wird übertragen … \(min(sync.chatsDone, sync.chats)) von \(sync.chats) Chats")
                : String(localized: "Verlauf wird übertragen …")
        }
        return done ? String(localized: "Keine älteren Nachrichten im Netz") : nil
    }
}

/// Plakette „über WhatsApp“ in der Chatliste.
struct NetChatBadge: View {
    @State private var nets = NetworksModel.shared
    let chat: String

    var body: some View {
        if chat.isNetChat, let badge = nets.badge(for: chat) {
            Text(badge)
                .font(.caption2)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 5)
                .padding(.vertical, 1)
                .background(Capsule().fill(Color(.tertiarySystemFill)))
                .lineLimit(1)
                .fixedSize()
        }
    }
}

/// Unter einer Nachricht im Netz-Chat: Einladung als Karte (groupinvite.v1) bzw. Hinweis, dass die Bridge sie nicht senden konnte.
struct NetMessageAddons: View {
    @State private var nets = NetworksModel.shared
    let message: ChatMessage

    var body: some View {
        if message.chat.isNetChat {
            if let invite = nets.openExtras.invites[message.id] {
                NetInviteCard(message: message, invite: invite)
            } else if let link = nets.inviteLink(in: message) {
                NetInviteLinkButton(chat: message.chat, link: link)
            }
            if let fileId = message.media?.file?.fileId, let problem = nets.mediaProblems[fileId] {
                NetMediaProblemRow(fileId: fileId, problem: problem, outgoing: message.outgoing)
            }
            if message.outgoing, let error = nets.openExtras.errors[message.id] {
                Label(String(localized: "Nicht gesendet: \(NetText.errorText(code: error))"), systemImage: "exclamationmark.circle")
                    .font(.caption)
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .padding(.horizontal, 12)
            }
        }
    }
}

/// „Gruppe beitreten“ unter einer Nachricht mit Einladungslink (NetInviteUi.kt der App).
private struct NetInviteLinkButton: View {
    @State private var nets = NetworksModel.shared
    let chat: String
    let link: String
    @State private var joining = false
    @State private var result: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Button {
                joining = true
                Task {
                    let r = await nets.join(chat: chat, link: link)
                    joining = false
                    result = r.text
                    if let chat = r.chat { AppLinks.open(chat: chat) }
                }
            } label: {
                Label(joining ? String(localized: "Trete bei …") : String(localized: "Gruppe beitreten"), systemImage: "person.2.badge.plus")
            }
            .quietButton()
            .controlSize(.small)
            .disabled(joining)
            .accessibilityIdentifier("message.netInviteLink")
            if let result { Text(result).font(.caption).foregroundStyle(.secondary) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 12)
    }
}

/// Medium, das die Bridge nicht holen konnte: Grund und – wenn es nicht mehr auf dem Server ist – „Beim Handy nachfordern“.
private struct NetMediaProblemRow: View {
    @State private var nets = NetworksModel.shared
    let fileId: String
    let problem: NetError
    let outgoing: Bool
    @State private var requesting = false
    @State private var failure: String?

    var body: some View {
        VStack(alignment: outgoing ? .trailing : .leading, spacing: 4) {
            Label(failure ?? NetText.mediaError(problem), systemImage: "exclamationmark.icloud")
                .font(.caption)
                .foregroundStyle(.secondary)
            if problem.code == "media_expired" {
                Button(requesting ? String(localized: "Wird angefordert …") : String(localized: "Beim Handy nachfordern")) {
                    requesting = true
                    Task {
                        failure = await nets.requestMedia(fileId)
                        requesting = false
                    }
                }
                .font(.caption.bold())
                .disabled(requesting)
            }
        }
        .frame(maxWidth: .infinity, alignment: outgoing ? .trailing : .leading)
        .padding(.horizontal, 12)
        .accessibilityIdentifier("message.netMediaProblem")
    }
}

/// Einladung in eine Gruppe bzw. Community des Netzes mit „Beitreten“.
private struct NetInviteCard: View {
    @State private var nets = NetworksModel.shared
    let message: ChatMessage
    let invite: NetGroupInvite
    @State private var joining = false
    @State private var result: String?

    var body: some View {
        let network = nets.networkName(of: message.chat) ?? NetText.genericNetwork
        let expired = invite.expiresAt > 0 && invite.expiresAt < Store.now()
        VStack(alignment: .leading, spacing: 6) {
            Text(invite.parent ? String(localized: "Einladung zur \(network)-Community") : String(localized: "Einladung zur \(network)-Gruppe"))
                .font(.caption.bold())
                .foregroundStyle(.secondary)
            Text(invite.name?.isEmpty == false ? invite.name! : String(localized: "Gruppe")).font(.headline)
            if let caption = invite.caption, !caption.isEmpty { Text(caption).font(.subheadline) }
            if expired {
                Text("Abgelaufen – bitte um eine neue Einladung").font(.caption).foregroundStyle(.secondary)
            } else if invite.expiresAt > 0 {
                let date = Date(timeIntervalSince1970: Double(invite.expiresAt) / 1000)
                Text("Gültig bis \(date.formatted(date: .abbreviated, time: .shortened))").font(.caption).foregroundStyle(.secondary)
            }
            if message.outgoing {
                Text("Deine Einladung").font(.caption).foregroundStyle(.secondary)
            } else {
                Button {
                    joining = true
                    Task {
                        let r = await nets.join(chat: message.chat, messageId: message.id)
                        joining = false
                        result = r.text
                        if let chat = r.chat { AppLinks.open(chat: chat) }
                    }
                } label: {
                    Text(expired ? String(localized: "Abgelaufen") : (joining ? String(localized: "Trete bei …") : String(localized: "Beitreten")))
                        .frame(maxWidth: .infinity)
                }
                .prominentButton()
                .disabled(expired || joining)
            }
            if let result { Text(result).font(.caption).foregroundStyle(.secondary) }
        }
        .padding(12)
        .frame(maxWidth: 320, alignment: .leading)
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
        .frame(maxWidth: .infinity, alignment: message.outgoing ? .trailing : .leading)
        .accessibilityIdentifier("message.netInvite")
    }
}

/// Einträge im Menü „Mehr“ eines Netz-Chats (statt Sicherheitsnummer und MeshUp-Blockieren).
struct NetChatMenuItems: View {
    @State private var nets = NetworksModel.shared
    let chat: String
    @Binding var showInfo: Bool
    @Binding var confirmBlock: Bool

    var body: some View {
        Button { showInfo = true } label: { Label("Chatinfo", systemImage: "info.circle") }
        Button { Task { await nets.requestBackfill(chat) } } label: { Label("Ältere Nachrichten laden", systemImage: "clock.arrow.circlepath") }
        if let c = nets.open, c.id == chat, c.isDirect, nets.bridge(c.bridge)?.has("block.v1") == true {
            if c.blocked {
                Button { Task { nets.message = await nets.setBlocked(chat, false) } } label: { Label("Freigeben", systemImage: "hand.raised.slash") }
            } else {
                Button(role: .destructive) { confirmBlock = true } label: { Label("Blockieren", systemImage: "hand.raised") }
            }
        }
    }
}

/// Bestätigung „Blockieren“ im Netz (mit „Auch melden“).
struct NetBlockConfirmation: ViewModifier {
    @State private var nets = NetworksModel.shared
    let chat: String
    @Binding var isPresented: Bool
    /// Wohin der Fehlersatz geht; nil = Meldung über dem Chat.
    var notice: Binding<String?>?

    func body(content: Content) -> some View {
        let network = nets.networkName(of: chat) ?? NetText.genericNetwork
        let name = nets.chats[chat]?.title ?? nets.open?.title ?? ""
        let dialog = content
            .confirmationDialog(String(localized: "\(name) blockieren?"), isPresented: $isPresented, titleVisibility: .visible) {
                Button("Blockieren", role: .destructive) { block() }
                Button("Blockieren und melden", role: .destructive) { block(report: true) }
            } message: {
                Text("Blockierte Kontakte können dich bei \(network) nicht mehr anrufen oder dir Nachrichten senden. Das gilt auch in der App von \(network).")
            }
        if let notice { dialog.netNotice(notice) } else { dialog.netMessages() }
    }

    private func block(report: Bool = false) {
        Task {
            let text = await nets.setBlocked(chat, true, report: report)
            if let notice { notice.wrappedValue = text } else { nets.message = text }
        }
    }
}

/// An der Wurzel der App: Kopplungslink aus einem Link (meshup://bridge?…) bestätigen.
struct NetRootAdditions: ViewModifier {
    @State private var nets = NetworksModel.shared
    @State private var result: String?

    func body(content: Content) -> some View {
        let link = nets.incomingLink.flatMap { BridgeLink.parse($0) }
        content
            .confirmationDialog(String(localized: "Bridge „\(link?.name ?? "")“ koppeln?"), isPresented: Binding(
                get: { nets.incomingLink != nil }, set: { if !$0 { nets.incomingLink = nil } }), titleVisibility: .visible) {
                Button("Bridge koppeln") {
                    guard let text = nets.incomingLink else { return }
                    nets.incomingLink = nil
                    Task {
                        await nets.pair(text)
                        result = nets.message
                        nets.message = nil
                    }
                }
            } message: {
                Text("Mit einer eigenen Bridge liest und beantwortest du Chats aus anderen Messengern in MeshUp. Die MeshUp-Verschlüsselung reicht bis zu deiner Bridge, ab dort gilt die des jeweiligen Netzes.")
            }
            .alert(result ?? "", isPresented: Binding(get: { result != nil }, set: { if !$0 { result = nil } })) {
                Button("OK", role: .cancel) { result = nil }
            }
    }
}
