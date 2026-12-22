import MeshUpCore
import SwiftUI
import UIKit

/// Netz-Gruppen und Communitys verwalten: Befehle an die Bridge mit dem Satz zum Ergebnis (nil = ging). Regeln und Ablauf im
/// Kern (Networks/Messenger+NetMembers.swift, Messenger+NetCommunities.swift).
extension NetworksModel {
    private func network(_ chat: String) -> String { networkName(of: chat) ?? NetText.genericNetwork }

    func options(_ chat: String) async -> NetManageOptions {
        await AppModel.shared.messenger?.netManageOptions(chat) ?? NetManageOptions()
    }

    // ---------------------------------------------------------------- Mitglieder

    func memberAction(_ chat: String, member: String, name: String, _ action: NetMembers.Action, reason: String? = nil, revoke: Bool = false) async -> String? {
        guard let m = AppModel.shared.messenger else { return nil }
        let error = await m.netMemberAction(chat, member: member, action, reason: reason)
        await refresh()
        return error.map { NetManageText.failed(action, name: name, error: $0, network: network(chat), revoke: revoke) }
    }

    /// Rolle eines Mitglieds der Community [space] ändern bzw. es entfernen (kick); liefert immer den Satz zum Ergebnis.
    func communityMemberAction(_ space: String, member: String, name: String, _ action: NetMembers.Action) async -> String? {
        guard let m = AppModel.shared.messenger else { return nil }
        let error = await m.netMemberAction(space, member: member, action)
        await refresh()
        if let error {
            guard action == .kick else { return NetManageText.failed(action, name: name, error: error, network: network(space)) }
            return String(localized: "\(name) ließ sich nicht entfernen: \(NetManageText.memberReason(action, error, network: network(space)))")
        }
        switch action {
        case .promote: return String(localized: "\(name) ist jetzt Admin der Community")
        case .demote: return String(localized: "\(name) ist kein Admin der Community mehr")
        case .moderator: return String(localized: "\(name) ist jetzt Moderator der Community")
        case .unmoderator: return String(localized: "\(name) ist kein Moderator der Community mehr")
        case .kick: return String(localized: "\(name) entfernt")
        case .ban, .unban, .invite: return nil
        }
    }

    /// Kontakte einzeln hinzufügen bzw. einladen; wer nicht ging, kommt mit dem Grund zurück.
    func invite(_ chat: String, _ people: [NetPerson]) async -> [(person: NetPerson, text: String)] {
        guard let m = AppModel.shared.messenger else { return [] }
        var failed = [(person: NetPerson, text: String)]()
        for p in people {
            if let e = await m.inviteNetPerson(chat, p) {
                failed.append((p, NetManageText.failed(.invite, name: p.name, error: e, network: network(chat))))
            }
        }
        await refresh()
        return failed
    }

    func invite(_ chat: String, identifier: String) async -> String? {
        guard let m = AppModel.shared.messenger else { return nil }
        let error = await m.inviteNetIdentifier(chat, identifier)
        await refresh()
        return error.map { NetManageText.failed(.invite, name: identifier, error: $0, network: network(chat)) }
    }

    // ---------------------------------------------------------------- Gruppe und Community

    func setGroupSettings(_ chat: String, announce: Bool? = nil, locked: Bool? = nil) async -> String? {
        let error = await AppModel.shared.messenger?.setNetGroupSettings(chat, announce: announce, locked: locked)
        await refresh()
        return error.map { String(localized: "Einstellung nicht geändert: \(NetManageText.reason($0, network: network(chat)))") }
    }

    func setInfo(_ chat: String, name: String?, description: String?) async -> String? {
        let error = await AppModel.shared.messenger?.setNetInfo(chat, name: name, description: description)
        await refresh()
        return error.map { String(localized: "Nicht gespeichert: \(NetManageText.reason($0, network: network(chat)))") }
    }

    /// Neues Bild der Community; nil = entfernen.
    func setPicture(_ chat: String, _ image: UIImage?) async -> String? {
        guard let m = AppModel.shared.messenger else { return nil }
        let data: Data
        if let image {
            guard let jpeg = await Task.detached(operation: { NetworksModel.pictureData(image) }).value else {
                return String(localized: "Bild nicht geändert: \(NetManageText.reason(.tooLarge, network: network(chat)))")
            }
            data = jpeg
        } else {
            data = Data()
        }
        let error = await m.setNetInfo(chat, avatar: data)
        await refresh()
        return error.map { String(localized: "Bild nicht geändert: \(NetManageText.reason($0, network: network(chat)))") }
    }

    /// Quadratisch, höchstens 640 Pixel, JPEG unter der Grenze der Bridge (NetCommunities.avatarBase64 der App).
    nonisolated static func pictureData(_ image: UIImage) -> Data? {
        let side = min(image.size.width * image.scale, image.size.height * image.scale)
        guard side >= 1 else { return nil }
        let target = min(side, CGFloat(NetCommunityRules.avatarSide))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let scale = target / side
        let size = CGSize(width: image.size.width * image.scale * scale, height: image.size.height * image.scale * scale)
        let square = UIGraphicsImageRenderer(size: CGSize(width: target, height: target), format: format).image { _ in
            image.draw(in: CGRect(x: (target - size.width) / 2, y: (target - size.height) / 2, width: size.width, height: size.height))
        }
        for quality in stride(from: 0.88, to: 0.2, by: -0.12) {
            if let data = square.jpegData(compressionQuality: quality), data.count <= NetCommunityRules.maxAvatarBytes { return data }
        }
        return nil
    }

    func createCommunity(_ target: NetCommunityTarget, name: String, description: String) async -> (id: String?, error: String?) {
        guard let m = AppModel.shared.messenger else { return (nil, nil) }
        let result = await m.createNetCommunity(target, name: name, description: description)
        await AppModel.shared.refresh()
        await refresh()
        switch result {
        case .success(let id): return (id, nil)
        case .failure(let e): return (nil, String(localized: "Community ließ sich nicht erstellen: \(NetManageText.reason(e, network: target.name))"))
        }
    }

    func createGroup(space: String, name: String, participants: [NetPerson]) async -> (id: String?, error: String?) {
        guard let m = AppModel.shared.messenger else { return (nil, nil) }
        let result = await m.createNetGroup(space: space, name: name, participants: participants)
        await AppModel.shared.refresh()
        await refresh()
        switch result {
        case .success(let id): return (id, nil)
        case .failure(let e): return (nil, String(localized: "Gruppe ließ sich nicht erstellen: \(NetManageText.reason(e, network: network(space)))"))
        }
    }

    /// Gruppe der Community hinzufügen bzw. aus ihr nehmen; liefert den Satz zum Ergebnis.
    func setLinked(space: String, group: NetChatInfo, _ linked: Bool) async -> String? {
        let error = await AppModel.shared.messenger?.setNetGroupLinked(space: space, group: group.id, linked)
        await refresh()
        guard let error else { return linked ? String(localized: "„\(group.title)“ gehört jetzt zur Community") : nil }
        let reason = NetManageText.reason(error, network: network(space))
        return linked ? String(localized: "„\(group.title)“ ließ sich nicht hinzufügen: \(reason)")
            : String(localized: "„\(group.title)“ ließ sich nicht entfernen: \(reason)")
    }

    func inviteLink(_ space: String, reset: Bool = false) async -> (link: NetInviteLink?, error: String?) {
        guard let m = AppModel.shared.messenger else { return (nil, nil) }
        switch await m.netInviteLink(space, reset: reset) {
        case .success(let link): return (link, nil)
        case .failure(let e): return (nil, String(localized: "Einladungslink nicht verfügbar: \(NetManageText.reason(e, network: network(space)))"))
        }
    }

    /// Einladung in eine Community annehmen bzw. ablehnen; nil = ging.
    func answer(_ invite: NetSpaceInvite, accept: Bool) async -> String? {
        let error = await AppModel.shared.messenger?.answerNetSpaceInvite(invite.id, accept: accept)
        await refresh()
        guard let error else { return nil }
        if case .refused(let e) = error { return NetText.errorText(e) }
        return NetText.errorText(code: nil)
    }

    /// Chat öffnen; steht ein Blatt davor, erst schließen – dann wechselt die Chatliste.
    func openChat(_ chat: String, closing close: (() -> Void)? = nil) {
        guard let close else { return AppModel.shared.pendingChat = chat }
        close()
        Task {
            try? await Task.sleep(for: .milliseconds(450))
            AppModel.shared.pendingChat = chat
        }
    }

    // ---------------------------------------------------------------- Schalter

    func setMediaAuto(_ on: Bool) async {
        await AppModel.shared.messenger?.setNetMediaAuto(on)
        await refresh()
    }

    func setPresence(_ on: Bool) async {
        await AppModel.shared.messenger?.setNetPresence(on)
        await refresh()
    }
}

extension View {
    /// Kurzer Hinweis zu einem Ergebnis (die Snackbar der App) als Meldung über der Ansicht, auch in Blättern.
    func netNotice(_ text: Binding<String?>) -> some View {
        alert(text.wrappedValue ?? "", isPresented: Binding(get: { text.wrappedValue != nil }, set: { if !$0 { text.wrappedValue = nil } })) {
            Button("OK", role: .cancel) { text.wrappedValue = nil }
        }
    }
}

/// „Netz-Chats“ in „Verbundene Netze“: Medien sofort laden, Online-Status austauschen (gelten für alle Netze, wie in der App).
struct NetOptionsSection: View {
    @State private var nets = NetworksModel.shared
    @State private var account = AccountModel.shared

    var body: some View {
        if nets.bridges.contains(where: \.paired) {
            let hidden = !account.privacy.canSeeOnline
            Section("Netz-Chats") {
                Toggle(isOn: Binding(get: { nets.mediaAuto }, set: { on in Task { await nets.setMediaAuto(on) } })) {
                    label("Medien sofort laden", nets.mediaAuto
                        ? String(localized: "Fotos, Videos und Dateien aus Netz-Chats laden wie in MeshUp-Chats (bis 50 MB).")
                        : String(localized: "Erst auf Antippen – bis dahin holt auch die Bridge nichts aus dem Netz."))
                }
                .accessibilityIdentifier("networks.mediaAuto")
                if !nets.presenceNetworks.isEmpty {
                    let name = nets.presenceNetworks.joined(separator: "/")
                    Toggle(isOn: Binding(get: { nets.presenceOn && !hidden }, set: { on in Task { await nets.setPresence(on) } })) {
                        label("Online-Status austauschen", hidden
                            ? String(localized: "Dein Online-Status ist in den Datenschutz-Einstellungen für niemanden sichtbar – deshalb tauscht MeshUp ihn auch mit \(name) nicht aus.")
                            : String(localized: "Solange du in MeshUp einen \(name)-Chat offen hast, sehen deine Kontakte dich bei \(name) als online – und dein Handy zeigt so lange keine \(name)-Benachrichtigungen. Ausgeschaltet siehst du den Online-Status der anderen auch nicht."))
                    }
                    .disabled(hidden)
                    .accessibilityIdentifier("networks.presence")
                }
            }
        }
    }

    private func label(_ title: LocalizedStringKey, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            Text(text).font(.caption).foregroundStyle(.secondary)
        }
    }
}
