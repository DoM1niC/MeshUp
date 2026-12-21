import MeshUpCore
import SwiftUI

/// „Listen ordnen“ (ChatListOrderScreen der App): alle Chips nach „Alle“ – eingebaute Filter, Netze und eigene Listen – in
/// einer Reihenfolge, am Griff verschiebbar; mit dem Auge blendet man eingebaute und Netze aus bzw. ein. Gilt auf allen eigenen
/// Geräten (Listen über ihren Abgleich, eingebaute und Netze über die Konto-Einstellungen).
struct ChatFilterOrderView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Netze mit Chats (nur sie haben einen Chip).
    let networks: [String]
    @State private var chats = ChatsModel.shared

    var body: some View {
        let order = ChatFilterOrder.order(chats.lists.map { ($0.id, Int64($0.position)) }, stored: chats.filters.positions, networks: networks)
        NavigationStack {
            List {
                Section {
                    ForEach(Array(order.enumerated()), id: \.element) { index, key in
                        row(key)
                            .accessibilityAction(named: Text("Nach oben")) { if index > 0 { move(order, from: index, to: index - 1) } }
                            .accessibilityAction(named: Text("Nach unten")) { if index < order.count - 1 { move(order, from: index, to: index + 1) } }
                    }
                    .onMove { from, to in
                        var wanted = order
                        wanted.move(fromOffsets: from, toOffset: to)
                        commit(wanted)
                    }
                } footer: {
                    Text("Ziehe einen Filter, ein Netz oder eine Liste am Griff an seinen Platz; mit dem Auge blendest du Ungelesen, Favoriten, Gruppen oder ein Netz aus. Bei einem Netz verschwindet nur der Chip – seine Chats bleiben unter „Alle“. „Alle“ steht immer vorn. Reihenfolge und Ausgeblendetes gelten auf allen deinen Handys und am Computer.")
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Listen ordnen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
            }
        }
    }

    @ViewBuilder private func row(_ key: String) -> some View {
        let name = ChatListFilter.title(key)
        let fixed = ChatFilterOrder.isFixed(key)
        let network = ChatFilterOrder.networkOf(key)
        let off = fixed && chats.filters.hidden.contains(key)
        let list = chats.lists.first { $0.id == key }
        HStack(spacing: 12) {
            Group {
                if let list {
                    if list.emoji.isEmpty { Circle().fill(ChatListColors.color(list.color)).frame(width: 12, height: 12) } else { Text(list.emoji) }
                } else {
                    Image(systemName: icon(key)).foregroundStyle(.secondary)
                }
            }
            .frame(width: 28, alignment: .leading)
            VStack(alignment: .leading, spacing: 2) {
                Text(name).lineLimit(1)
                Text(subtitle(key, off: off, network: network, list: list)).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            }
            .opacity(off ? 0.55 : 1)
            Spacer()
            if fixed {
                Button {
                    Task {
                        await model.messenger?.setChatFilterHidden(key, !off)
                        await chats.changed(nil)
                    }
                } label: {
                    Image(systemName: off ? "eye.slash" : "eye").foregroundStyle(.secondary)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("„\(name)“ anzeigen"))
                .accessibilityValue(off ? Text("Aus") : Text("An"))
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("order.row")
    }

    private func icon(_ key: String) -> String {
        switch key {
        case ChatFilterOrder.unread: return "envelope.badge"
        case ChatFilterOrder.favorites: return "heart"
        case ChatFilterOrder.groups: return "person.3"
        default: return "point.3.connected.trianglepath.dotted"
        }
    }

    private func subtitle(_ key: String, off: Bool, network: String?, list: ChatList?) -> String {
        if off { return network != nil ? String(localized: "Ausgeblendet – Chats unter „Alle“") : String(localized: "Ausgeblendet") }
        if ChatFilterOrder.isBuiltin(key) { return String(localized: "Voreingestellt") }
        if let network {
            let n = model.chats.filter { NetworksModel.shared.chats[$0.id]?.network == network && !chats.hidden.contains($0.id) }.count
            if n == 0 { return String(localized: "Netz") }
            return n == 1 ? String(localized: "Netz · 1 Chat") : String(localized: "Netz · \(n) Chats")
        }
        let n = list?.chats.count ?? 0
        return n == 1 ? String(localized: "1 Chat") : String(localized: "\(n) Chats")
    }

    private func move(_ order: [String], from: Int, to: Int) {
        var wanted = order
        wanted.swapAt(from, to)
        commit(wanted)
    }

    private func commit(_ wanted: [String]) {
        Task {
            await model.messenger?.reorderChatFilters(wanted, networks: networks)
            await chats.changed(nil)
        }
    }
}
