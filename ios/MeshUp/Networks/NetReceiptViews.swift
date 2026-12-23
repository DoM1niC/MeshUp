import MeshUpCore
import SwiftUI

/// Nachrichteninfo in einem Netz-Chat (MessageInfo.kt, netInfoItems): nur, was das Netz über die Bridge meldet – was es nicht meldet,
/// steht als Hinweis darunter.
struct NetReceiptSections: View {
    let message: ChatMessage
    let info: NetReceiptInfo
    @Environment(AppModel.self) private var model
    @State private var nets = NetworksModel.shared

    private var sendError: String? {
        model.messenger?.store.netSendError(chat: message.chat, id: message.id).map { NetText.errorText(code: $0) }
    }

    private var network: String { nets.networkName(of: message.chat) ?? NetText.genericNetwork }

    var body: some View {
        switch info.state {
        case .sending:
            Section { line("Wird gesendet …", icon: "clock", value: String(localized: "Wartet auf die Bridge")) } footer: { hints }
        case .failed:
            Section { line("Nicht gesendet", icon: "exclamationmark.circle", value: sendError ?? "–", failed: true) } footer: { hints }
        case .sent where !info.group:
            Section {
                if info.openedAt > 0 { line("Abgespielt", icon: "mic.fill", value: InfoTime.text(info.openedAt)) }
                if info.showRead { line("Gelesen", icon: "checkmark.circle.fill", value: time(info.readAt, unknown: info.readTimeUnknown)) }
                if info.showDelivered { line("Zugestellt", icon: "checkmark.circle", value: time(info.deliveredAt, unknown: info.deliveredTimeUnknown)) }
                line("Gesendet", icon: "checkmark", value: InfoTime.text(info.sentAt))
            } footer: { hints }
        case .sent:
            if !info.openedBy.isEmpty { people("Abgespielt von", info.openedBy, \.openedAt) }
            if !info.readBy.isEmpty { people("Gelesen von", info.readBy, \.readAt) }
            if info.readByUnknown {
                Section("Gelesen von") { Text("Von wem und wann, ist nicht bekannt").foregroundStyle(.secondary) }
            }
            if !info.deliveredTo.isEmpty { people("Zugestellt an", info.deliveredTo, \.deliveredAt) }
            Section { line("Gesendet", icon: "checkmark", value: InfoTime.text(info.sentAt)) } footer: { hints }
        }
    }

    private func time(_ at: Int64, unknown: Bool) -> String {
        if unknown { return String(localized: "Zeitpunkt nicht bekannt") }
        return at > 0 ? InfoTime.text(at) : "–"
    }

    private func people(_ title: LocalizedStringKey, _ list: [MessageReceipt], _ at: KeyPath<MessageReceipt, Int64>) -> some View {
        Section(title) {
            ForEach(list, id: \.peer) { r in
                let name = model.groups.names[r.peer] ?? String(localized: "Unbekannt")
                HStack(spacing: 10) {
                    AvatarView(key: r.peer, name: name, size: 36)
                    Text(name)
                    Spacer()
                    Text(InfoTime.text(r[keyPath: at])).font(.caption).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }

    private func line(_ title: LocalizedStringKey, icon: String, value: String, failed: Bool = false) -> some View {
        LabeledContent {
            Text(value).font(.subheadline)
        } label: {
            Label { Text(title) } icon: { Image(systemName: icon).foregroundStyle(failed ? AnyShapeStyle(.red) : AnyShapeStyle(.tint)) }
        }
        .accessibilityElement(children: .combine)
    }

    private var hints: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Über \(network)")
            ForEach(info.hints, id: \.self) { Text(text($0)) }
        }
    }

    private func text(_ hint: NetReceiptInfo.Hint) -> String {
        switch hint {
        case .nothingYet: String(localized: "\(network) hat noch keine Zustellung gemeldet.")
        case .nobodyRead: String(localized: "\(network) hat noch keine Lesebestätigung gemeldet.")
        case .noGroupDelivery: String(localized: "\(network) meldet in Gruppen nur, wer gelesen hat – nicht, an wen zugestellt wurde.")
        case .noPlayed: String(localized: "Ob und wann die Sprachnachricht abgespielt wurde, gibt die Bridge aus \(network) nicht weiter.")
        case .readReceiptsOff: String(localized: "Deine Lesebestätigungen sind aus – dann siehst du auch keine von anderen.")
        }
    }
}
