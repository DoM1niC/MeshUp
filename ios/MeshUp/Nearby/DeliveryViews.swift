import MeshUpCore
import SwiftUI

/// Texte zu den Zustellgründen und Zeitangaben (DeliveryTexts der App).
enum DeliveryTexts {
    static let ttlDays = Int(Envelope.ttlMs / 86_400_000)

    static func reason(_ reason: PendingReason, name: String, now: Int64) -> String {
        switch reason {
        case .connected(let via): return String(localized: "Verbunden über \(self.via(via)) – wird gerade zugestellt")
        case .inMailbox: return String(localized: "Im Postfach des Mesh-Nodes von \(name) abgelegt – kommt an, sobald sich das Handy dort meldet")
        case .waking: return String(localized: "\(name) wird per Push geweckt – kommt an, sobald sich das Handy meldet")
        case .nodeConnecting: return String(localized: "Verbindet sich mit dem Mesh-Node – bis dahin nur über Geräte in der Nähe")
        case .notWakeable:
            return String(localized: "\(name) ist nicht per Push weckbar – kommt an, sobald \(name) MeshUp öffnet oder ein anderes Gerät sie mitbringt")
        case .nodeUnreachable: return String(localized: "Mesh-Node nicht erreichbar – wartet auf ein Gerät in der Nähe")
        case .nodesOff: return String(localized: "Mesh-Nodes ausgeschaltet – wartet auf ein Gerät in der Nähe")
        case .noInternet: return String(localized: "Kein Internet – wartet auf ein Gerät in der Nähe")
        case .expired: return String(localized: "Abgelaufen – nicht angekommen. Du kannst sie erneut senden.")
        }
    }

    static func via(_ via: DeliveryVia) -> String {
        switch via {
        case .wifi: return String(localized: "WLAN")
        case .address: return String(localized: "feste Adresse")
        case .bluetooth: return String(localized: "Bluetooth")
        case .node: return String(localized: "Mesh-Node")
        }
    }

    /// „gerade gesendet“, „seit 5 Min.“, „seit 2 Std.“, „seit 3 Tagen“.
    static func since(_ ms: Int64) -> String {
        switch DeliverySpan.elapsed(ms) {
        case .now: return String(localized: "gerade gesendet")
        case .minutes(let n): return String(localized: "seit \(n) Min.")
        case .hours(let n): return String(localized: "seit \(n) Std.")
        case .days(let n): return n == 1 ? String(localized: "seit 1 Tag") : String(localized: "seit \(n) Tagen")
        }
    }

    /// „läuft in 14 Tagen ab“; nil, wenn schon abgelaufen.
    static func expiresIn(_ ms: Int64) -> String? {
        guard ms > 0 else { return nil }
        switch DeliverySpan.remaining(ms) {
        case .now: return String(localized: "läuft in 1 Min. ab")
        case .minutes(let n): return String(localized: "läuft in \(n) Min. ab")
        case .hours(let n): return String(localized: "läuft in \(n) Std. ab")
        case .days(let n): return n == 1 ? String(localized: "läuft in 1 Tag ab") : String(localized: "läuft in \(n) Tagen ab")
        }
    }

    /// Zweite Zeile: „seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab“.
    static func details(_ info: PendingInfo, now: Int64) -> String {
        [since(now - info.since), info.handedOn ? String(localized: "an andere Geräte mitgegeben") : nil, expiresIn(info.expiresAt - now)]
            .compactMap { $0 }.joined(separator: " · ")
    }

    static func messages(_ n: Int) -> String { n == 1 ? String(localized: "1 Nachricht") : String(localized: "\(n) Nachrichten") }

    static func moreRecipients(_ n: Int) -> String {
        n == 1 ? String(localized: "und 1 weitere Person") : String(localized: "und \(n) weitere Personen")
    }
}

/// „Mesh-Weiterleitung“ erklärt (aus „In der Nähe“; RelayInfoSheet der App): was mit Nachrichten anderer geschieht und welche
/// eigenen noch unterwegs sind – je Chat mit dem wahrscheinlichen Grund. Antippen öffnet den Chat.
struct RelayInfoSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var nearby = NearbyModel.shared
    @State private var account = AccountModel.shared
    private let maxReasons = 3

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("MeshUp kommt ohne Server aus: Nachrichten reisen direkt von Handy zu Handy – über WLAN oder Bluetooth, über andere MeshUp-Geräte in der Nähe oder über einen Mesh-Node im Internet.")
                }
                Section("Nachrichten für andere") {
                    if !nearby.relayEnabled {
                        Text("Ausgeschaltet – dein Handy reicht keine Nachrichten anderer weiter.")
                    } else {
                        Text(nearby.relay.count == 1 ? String(localized: "Gerade 1 Nachricht (\(storageBytes(nearby.relay.bytes)))")
                             : String(localized: "Gerade \(nearby.relay.count) Nachrichten (\(storageBytes(nearby.relay.bytes)))"))
                    }
                    Text("Dein Handy bewahrt verschlüsselte Nachrichten anderer MeshUp-Nutzer auf und reicht sie weiter, bis sie ankommen. Niemand, auch du nicht, kann sie lesen. Sie werden gelöscht, sobald sie angekommen oder abgelaufen sind.")
                        .font(.footnote).foregroundStyle(.secondary)
                    NavigationLink { StorageView() } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Speicher für Mesh-Weiterleitung")
                            Text("Höchstens \(relayLimitText(nearby.relayLimitMb)) – in den Einstellungen ändern").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
                Section {
                    Text("Was noch nicht angekommen ist, bleibt bis zu \(DeliveryTexts.ttlDays) Tage unterwegs. Kommt es bis dahin nicht an, kannst du es erneut senden. Antippen öffnet den Chat.")
                        .font(.footnote).foregroundStyle(.secondary)
                    if chats.isEmpty {
                        Text("Gerade ist nichts unterwegs – alles ist angekommen.")
                    }
                    ForEach(chats) { chat in
                        Button { open(chat.chat) } label: { row(chat) }
                            .buttonStyle(.plain)
                    }
                    if nearby.otherPending > 0 {
                        Text(nearby.otherPending == 1
                             ? String(localized: "Dazu 1 kleine Meldung (etwa eine Lesebestätigung, dein Profil oder ein Status)")
                             : String(localized: "Dazu \(nearby.otherPending) kleine Meldungen (etwa Lesebestätigungen, dein Profil oder Status)"))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                } header: {
                    Text("Deine Nachrichten unterwegs")
                }
            }
            .navigationTitle("Mesh-Weiterleitung")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task { await nearby.refresh() }
        }
    }

    /// Ausstehendes je Chat – gesperrte Chats nur, solange sie entsperrt sind (sonst verriete die Liste ihre Namen).
    private var chats: [PendingChat] {
        PendingReasons.byChat(nearby.pending).filter { account.chatsUnlocked || !account.locked.contains($0.chat) }
    }

    private func summary(_ chat: String) -> ChatSummary? { AppModel.shared.chats.first { $0.id == chat } }

    private func row(_ chat: PendingChat) -> some View {
        let summary = summary(chat.chat)
        let title = summary?.contact.displayName ?? AppModel.shared.name(of: chat.chat)
        let single = summary?.group == nil && summary?.broadcast == nil
        let now = nearby.links.at
        return HStack(alignment: .top, spacing: 12) {
            ChatAvatarView(id: chat.chat, name: title, size: 44)
            VStack(alignment: .leading, spacing: 2) {
                HStack {
                    Text(title).fontWeight(.medium).lineLimit(1)
                    Spacer()
                    Text(DeliveryTexts.messages(chat.messages)).font(.caption).foregroundStyle(.secondary)
                }
                ForEach(chat.recipients.prefix(maxReasons), id: \.self) { key in
                    let name = single ? title : AppModel.shared.name(of: key)
                    let text = DeliveryTexts.reason(PendingReasons.reason(key, nearby.links), name: name, now: now)
                    Text(single && chat.recipients.count == 1 ? text : "\(name): \(text)").font(.subheadline)
                }
                if chat.recipients.count > maxReasons {
                    Text(DeliveryTexts.moreRecipients(chat.recipients.count - maxReasons)).font(.caption).foregroundStyle(.secondary)
                }
                Text([DeliveryTexts.since(now - chat.oldest), DeliveryTexts.expiresIn(chat.expiresAt - now)].compactMap { $0 }.joined(separator: " · "))
                    .font(.caption).foregroundStyle(.secondary)
            }
            Image(systemName: "chevron.right").font(.caption).foregroundStyle(.tertiary).frame(maxHeight: .infinity)
        }
        .contentShape(Rectangle())
    }

    private func open(_ chat: String) {
        dismiss()
        AppLinks.open(chat: chat)
    }
}

/// Uhr bzw. Haken an einer eigenen, noch nicht zugestellten Nachricht antippen (MessageBubble der App): „Warum noch nicht
/// zugestellt?“ – der wahrscheinliche Grund je Empfänger.
struct PendingTap: ViewModifier {
    let message: ChatMessage
    @State private var open = false

    func body(content: Content) -> some View {
        if message.outgoing && !message.deleted && (message.status == .pending || message.status == .sent) && !message.chat.isNetChat {
            content
                .contentShape(Rectangle())
                .onTapGesture { open = true }
                .accessibilityAddTraits(.isButton)
                .accessibilityHint("Warum noch nicht zugestellt?")
                .sheet(isPresented: $open) { PendingMessageSheet(message: message) }
        } else {
            content
        }
    }
}

/// Blatt zu einer noch nicht zugestellten Nachricht (PendingMessageSheet der App): im Einzelchat der Grund für den Empfänger, in
/// Gruppen je Mitglied, das sie noch nicht hat; aktualisiert sich, solange es offen ist.
struct PendingMessageSheet: View {
    let message: ChatMessage
    @Environment(\.dismiss) private var dismiss
    @State private var rows = [PendingEnvelope]()
    @State private var links = DeliveryLinks(own: OwnLink(internet: true, nodes: .off), at: 0)
    @State private var loaded = false
    private let maxShown = 20

    var body: some View {
        NavigationStack {
            List {
                if rows.isEmpty && loaded {
                    Text(arrived ? "Inzwischen angekommen." : "Wird noch vorbereitet oder gerade verschickt.")
                }
                ForEach(entries.prefix(maxShown), id: \.key) { key, info in
                    let name = single ? AppModel.shared.name(of: message.chat) : AppModel.shared.name(of: key)
                    HStack(alignment: .top, spacing: 12) {
                        if !single { AvatarView(key: key, name: name, size: 40) }
                        VStack(alignment: .leading, spacing: 2) {
                            if !single { Text(name).fontWeight(.medium).lineLimit(1) }
                            Text(DeliveryTexts.reason(info.reason, name: name, now: links.at))
                            Text(DeliveryTexts.details(info, now: links.at)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                if entries.count > maxShown {
                    Text(DeliveryTexts.moreRecipients(entries.count - maxShown)).font(.caption).foregroundStyle(.secondary)
                }
                Section {
                    Text("Ohne Server reisen Nachrichten direkt, über Geräte in der Nähe oder über einen Mesh-Node – bis zu \(DeliveryTexts.ttlDays) Tage lang.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            .navigationTitle(arrived && rows.isEmpty ? "Zugestellt" : "Noch nicht zugestellt")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task {
                while !Task.isCancelled {
                    await load()
                    try? await Task.sleep(nanoseconds: 5_000_000_000)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private var single: Bool { !(AppModel.shared.chats.first { $0.id == message.chat }.map { $0.group != nil || $0.broadcast != nil } ?? false) }

    /// Kam sie an, während das Blatt offen ist: das sagen, statt „wird vorbereitet“.
    private var arrived: Bool {
        let current = AppModel.shared.message(message.id)?.status ?? message.status
        return current == .delivered || current == .read
    }

    private var entries: [(key: String, value: PendingInfo)] {
        PendingInfo.byRecipient(rows, links).sorted { ($0.value.since, $0.key) < ($1.value.since, $1.key) }
    }

    private func load() async {
        guard let m = AppModel.shared.messenger else { return }
        rows = await m.pendingDeliveries(chat: message.chat, messageId: message.id)
        links = await m.deliveryLinks()
        loaded = true
    }
}

extension PendingInfo {
    /// Je Empfänger der älteste noch wartende Umschlag (rememberPendingInfos der App).
    static func byRecipient(_ rows: [PendingEnvelope], _ links: DeliveryLinks) -> [String: PendingInfo] {
        var infos = [String: PendingInfo]()
        for row in rows {
            let info = PendingReasons.info(row, links)
            if let old = infos[row.recipient], old.since <= info.since { continue }
            infos[row.recipient] = info
        }
        return infos
    }
}

extension View {
    /// „Warum noch nicht zugestellt?“ an den Haken einer eigenen Nachricht.
    func pendingTap(_ message: ChatMessage) -> some View { modifier(PendingTap(message: message)) }
}
