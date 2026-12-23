import MeshUpCore
import SwiftUI

// ---------------------------------------------------------------- Nachrichteninfo

/// Nachrichteninfo wie bei WhatsApp (MessageInfo.kt): die Nachricht als Blase auf dem Chat-Hintergrund, darunter „Gelesen“ und
/// „Zugestellt“ mit Zeitpunkt, bei Sprachnachrichten „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“; in Gruppen je Mitglied.
/// Dazu der Zustellweg je Empfänger.
struct MessageInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    @State private var info: MessageInfo?
    @State private var net: NetReceiptInfo?
    /// Warum noch nicht zugestellt – je Empfänger, mit dem Stand der Verbindungen.
    @State private var pending = [String: PendingInfo]()
    @State private var pendingAt: Int64 = 0

    private var extraLabel: (single: LocalizedStringKey, group: LocalizedStringKey)? {
        if message.media?.viewOnce != nil { return ("Geöffnet", "Geöffnet von") }
        if message.media?.voice != nil { return ("Abgespielt", "Abgespielt von") }
        return nil
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    MessageRow(preview: message, myKey: model.myKey)
                        .allowsHitTesting(false)
                        .padding(.vertical, 8)
                        .listRowBackground(ChatWallpaperView(chat: message.chat))
                }
                if let net {
                    NetReceiptSections(message: message, info: net)
                } else if let info {
                    if info.group { groupSections(info) } else if let e = info.entries.first { singleSection(e, waiting: info.waitingForPrimary.contains(e.peer)) }
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("Nachrichteninfo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            // Läuft mit, solange die Info offen ist: Zustände, Gründe und „vor 3 Minuten“.
            .task(id: message.status) {
                while !Task.isCancelled {
                    await load()
                    try? await Task.sleep(for: .seconds(5))
                }
            }
        }
    }

    private func load() async {
        net = await ChatsModel.shared.netReceiptInfo(message)
        guard net == nil else { return }
        info = await ChatsModel.shared.info(message)
        guard let m = model.messenger else { return }
        let rows = await m.pendingDeliveries(chat: message.chat, messageId: message.id)
        let links = await m.deliveryLinks()
        pending = PendingInfo.byRecipient(rows, links)
        pendingAt = links.at
    }

    /// Grund, warum die Nachricht bei [e] noch fehlt, samt „seit … · läuft … ab“ (pendingReason in MessageInfo.kt).
    private func reason(_ e: MessageInfo.Entry) -> (text: String, details: String?)? {
        if let p = pending[e.peer] {
            return (DeliveryTexts.reason(p.reason, name: e.name, now: pendingAt), DeliveryTexts.details(p, now: pendingAt))
        }
        return e.status == .failed ? (DeliveryTexts.reason(.expired, name: e.name, now: pendingAt), nil) : nil
    }

    @ViewBuilder
    private func reasonText(_ e: MessageInfo.Entry, font: Font) -> some View {
        if let r = reason(e) {
            VStack(alignment: .leading, spacing: 2) {
                Text(r.text).foregroundStyle(e.status == .failed ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
                if let d = r.details { Text(d).foregroundStyle(.secondary) }
            }
            .font(font)
        } else if e.status == .pending || e.status == .sent {
            Text(e.status == .pending ? "Wird gesendet …" : "Gesendet – noch nicht zugestellt").font(font).foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private func singleSection(_ e: MessageInfo.Entry, waiting: Bool) -> some View {
        Section {
            if let extra = extraLabel, e.receipt.openedAt > 0 || message.media?.opened == true {
                line(extra.single, icon: message.media?.voice != nil ? "mic.fill" : "1.circle", time: e.receipt.openedAt, known: e.receipt.openedAt > 0)
            }
            line("Gelesen", icon: "checkmark.circle.fill", time: e.receipt.readAt, known: e.receipt.readAt > 0 || e.status < .read, reached: e.status >= .read)
            line("Zugestellt", icon: "checkmark.circle", time: e.receipt.deliveredAt, known: e.receipt.deliveredAt > 0 || e.status < .delivered,
                 reached: e.status >= .delivered, route: DeliveryRouteText.text(e.receipt))
            if waiting && e.status < .delivered {
                // Zweitgerät, Empfänger mit älterer Version: geht über das Hauptgerät (devices_waiting_primary_hint).
                Text("Wartet auf dein Hauptgerät – \(e.name) nutzt eine ältere MeshUp-Version. Dein Hauptgerät stellt die Nachricht zu, sobald es online ist.")
                    .font(.footnote).foregroundStyle(.secondary)
            } else if e.status < .delivered {
                reasonText(e, font: .footnote)
            }
        }
    }

    @ViewBuilder
    private func groupSections(_ info: MessageInfo) -> some View {
        let opened = info.entries.filter { $0.receipt.openedAt > 0 }
        let read = info.entries.filter { $0.status >= .read && $0.receipt.openedAt == 0 }
        let delivered = info.entries.filter { $0.status == .delivered }
        let pending = info.entries.filter { $0.status < .delivered }
        if let extra = extraLabel, !opened.isEmpty {
            Section(extra.group) { ForEach(opened) { member($0, time: $0.receipt.openedAt) } }
        }
        if !read.isEmpty { Section("Gelesen von") { ForEach(read) { member($0, time: $0.receipt.readAt) } } }
        if !delivered.isEmpty { Section("Zugestellt an") { ForEach(delivered) { member($0, time: $0.receipt.deliveredAt, route: true) } } }
        if !pending.isEmpty {
            Section("Noch nicht zugestellt") { ForEach(pending) { member($0, time: 0, waiting: info.waitingForPrimary.contains($0.peer)) } }
        }
        if info.entries.isEmpty { Text("Noch keine Zustellinformationen").foregroundStyle(.secondary) }
    }

    private func member(_ e: MessageInfo.Entry, time: Int64, route: Bool = false, waiting: Bool = false) -> some View {
        HStack(spacing: 10) {
            AvatarView(key: e.peer, name: e.name, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(e.name).font(.body)
                if route, let r = DeliveryRouteText.text(e.receipt) { Label(r.text, systemImage: r.icon).font(.caption).foregroundStyle(.secondary) }
                if waiting {
                    Text("Wartet auf dein Hauptgerät").font(.caption).foregroundStyle(.secondary)
                } else if e.status < .delivered {
                    reasonText(e, font: .caption)
                }
            }
            Spacer()
            if time > 0 { Text(InfoTime.text(time)).font(.caption).foregroundStyle(.secondary) }
        }
    }

    private func line(_ title: LocalizedStringKey, icon: String, time: Int64, known: Bool, reached: Bool = true,
                      route: (text: String, icon: String)? = nil) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon).foregroundStyle(reached ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary)).frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body)
                if reached, let route { Label(route.text, systemImage: route.icon).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            Text(!reached ? "–" : (time > 0 ? InfoTime.text(time) : String(localized: "Zeitpunkt nicht bekannt")))
                .font(.subheadline).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Zeitpunkte wie in der Nachrichteninfo der App: „gerade eben“, „vor 5 Minuten“, „Heute, 14:03“, „Gestern, 09:12“, Datum.
enum InfoTime {
    static func text(_ ms: Int64, now: Date = Date()) -> String {
        let date = Date(timeIntervalSince1970: Double(ms) / 1000)
        let seconds = now.timeIntervalSince(date)
        if seconds < 60 { return String(localized: "gerade eben") }
        if seconds < 3600 {
            let m = Int(seconds / 60)
            return m == 1 ? String(localized: "vor 1 Minute") : String(localized: "vor \(m) Minuten")
        }
        let time = date.formatted(date: .omitted, time: .shortened)
        if Calendar.current.isDateInToday(date) { return String(localized: "Heute, \(time)") }
        if Calendar.current.isDateInYesterday(date) { return String(localized: "Gestern, \(time)") }
        return "\(date.formatted(date: .abbreviated, time: .omitted)), \(time)"
    }
}

/// Zustellweg mit Symbol (DeliveryRoute der App): vom Empfänger gemeldet bzw. der eigene beim Übergeben.
enum DeliveryRouteText {
    static func text(_ r: MessageReceipt) -> (text: String, icon: String)? {
        if r.routeVia >= 0 && r.routeVia != RouteInfo.Via.unknown {
            if r.routeVia == RouteInfo.Via.mailbox { return (String(localized: "im Postfach des Mesh-Nodes abgelegt"), "tray.and.arrow.down") }
            if r.routeHops > 1 {
                return (String(localized: "über andere Geräte weitergereicht (\(r.routeHops) Stationen), zuletzt über \(via(r.routeVia))"), "point.3.connected.trianglepath.dotted")
            }
            return (String(localized: "über \(via(r.routeVia))"), icon(r.routeVia))
        }
        if r.sentPath >= 0 && r.sentPath != RouteInfo.Via.unknown {
            if r.sentPath == RouteInfo.Via.mailbox { return (String(localized: "im Postfach des Mesh-Nodes abgelegt"), "tray.and.arrow.down") }
            return (String(localized: "über \(via(r.sentPath))"), icon(r.sentPath))
        }
        return nil
    }

    static func via(_ v: Int) -> String {
        switch v {
        case RouteInfo.Via.wifi: return String(localized: "WLAN")
        case RouteInfo.Via.bluetooth: return String(localized: "Bluetooth")
        case RouteInfo.Via.meshNode: return String(localized: "Mesh-Node (Internet)")
        case RouteInfo.Via.address: return String(localized: "feste Adresse")
        default: return String(localized: "Mesh-Node")
        }
    }

    static func icon(_ v: Int) -> String {
        switch v {
        case RouteInfo.Via.wifi: return "wifi"
        case RouteInfo.Via.bluetooth: return "dot.radiowaves.left.and.right"
        case RouteInfo.Via.address: return "network"
        default: return "server.rack"
        }
    }
}

// ---------------------------------------------------------------- Markierte Nachrichten

/// „Markierte Nachrichten“ (Starred.kt): aller Chats (Hauptmenü bzw. Einstellungen) oder eines Chats (Chat- bzw. Kontaktinfo);
/// Antippen springt zur Nachricht.
struct StarredMessagesView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var chat: String?
    /// Sprung zur Nachricht (im offenen Chat); ohne öffnet die Chatliste den Chat.
    var jump: ((ChatMessage) -> Void)?
    @State private var messages: [ChatMessage] = []
    @State private var loaded = false
    @State private var clearing = false

    var body: some View {
        List {
            ForEach(messages) { m in
                Button {
                    if let jump {
                        jump(m)
                        dismiss()
                    } else {
                        ChatJump.shared.pending[m.chat] = m.id
                        ChatJump.open(m.chat) { dismiss() }
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text(m.outgoing ? String(localized: "Du") : model.name(of: m.sender ?? m.chat)).font(.caption.bold())
                            if chat == nil {
                                Image(systemName: "chevron.right").font(.caption2).foregroundStyle(.secondary)
                                Text(model.name(of: m.chat)).font(.caption.bold())
                            }
                            Spacer()
                            Text(MessageText.time(m.receivedAt)).font(.caption2).foregroundStyle(.secondary)
                        }
                        Text(ChatText.plain(MessageText.preview(m))).lineLimit(4)
                    }
                }
                .buttonStyle(.plain)
                .swipeActions {
                    Button(role: .destructive) {
                        Task {
                            await ChatsModel.shared.setStarred(m, false)
                            messages.removeAll { $0.id == m.id && $0.chat == m.chat }
                        }
                    } label: { Label("Markierung entfernen", systemImage: "star.slash") }
                }
            }
        }
        .overlay {
            if loaded && messages.isEmpty {
                ContentUnavailableView("Keine markierten Nachrichten", systemImage: "star",
                                       description: Text("Halte eine Nachricht gedrückt und wähle „Markieren“, um sie hier wiederzufinden."))
            }
        }
        .navigationTitle("Markierte Nachrichten")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !messages.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button("Alle Markierungen entfernen", systemImage: "star.slash", role: .destructive) { clearing = true }
                    } label: { Image(systemName: "ellipsis.circle") }
                        .accessibilityLabel("Mehr")
                        .accessibilityIdentifier("starred.menu")
                }
            }
        }
        .confirmationDialog("Alle Markierungen entfernen?", isPresented: $clearing, titleVisibility: .visible) {
            Button("Alle Markierungen entfernen", role: .destructive) {
                let all = messages
                messages = []
                Task { await ChatsModel.shared.clearStars(all) }
            }
        } message: {
            Text("Die Nachrichten selbst bleiben erhalten.")
        }
        .task {
            messages = await ChatsModel.shared.starredMessages(chat: chat)
            loaded = true
        }
    }
}


// ---------------------------------------------------------------- Threads

/// Alle Threads eines Chats (Threads.kt): neueste Aktivität zuerst, „Alle Threads“ / „Meine Threads“.
struct ThreadsListView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String
    let open: (String) -> Void
    @State private var threads: [ThreadSummary] = []
    /// Wurzeln je ID, auch aus dem noch nicht geladenen Verlauf.
    @State private var roots: [String: ChatMessage] = [:]
    @State private var mine = false

    var body: some View {
        NavigationStack {
            List {
                Picker("Threads", selection: $mine) {
                    Text("Alle Threads").tag(false)
                    Text("Meine Threads").tag(true)
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
                ForEach(threads.filter { !mine || $0.mine }) { t in
                    Button {
                        open(t.root)
                        dismiss()
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            if let root = roots[t.root] {
                                Text(ChatText.plain(root.summaryText)).font(.subheadline.bold()).lineLimit(2)
                            } else {
                                Text("Ursprüngliche Nachricht nicht verfügbar").font(.subheadline).italic().foregroundStyle(.secondary)
                            }
                            ThreadSummaryRow(summary: t, name: senderName) { open(t.root); dismiss() }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .overlay {
                if threads.filter({ !mine || $0.mine }).isEmpty {
                    ContentUnavailableView("Threads", systemImage: "bubble.left.and.text.bubble.right",
                                           description: Text(mine ? "Du hast hier noch in keinem Thread geschrieben." : "Noch keine Threads. Halte eine Nachricht gedrückt und wähle „Im Thread antworten“."))
                }
            }
            .navigationTitle("Threads")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task {
                let all = await ChatsModel.shared.allThreads(chat)
                let found = await model.messenger?.messages(chat: chat, ids: all.map(\.root)) ?? []
                roots = Dictionary(found.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
                threads = all
            }
        }
    }

    private func senderName(_ m: ChatMessage) -> String { m.outgoing ? String(localized: "Du") : model.name(of: m.sender ?? m.chat) }
}

// ---------------------------------------------------------------- Suche im Chat

/// Suche im offenen Chat mit Treffer-Navigation (▲▼, „3 von 12“) über den ganzen Verlauf, auch den noch nicht geladenen; Treffer sind in
/// den Blasen hervorgehoben.
struct ChatSearchBar: View {
    @Environment(AppModel.self) private var model
    let chat: String
    var thread: String?
    @Bindable var extras: ChatExtras
    @FocusState private var focused: Bool

    private struct Key: Equatable {
        let query: String
        let version: Int
    }

    var body: some View {
        let hits = extras.hits
        HStack(spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("Im Chat suchen", text: $extras.query)
                    .focused($focused)
                    .submitLabel(.search)
                    .autocorrectionDisabled()
                    .onSubmit { step(-1) }
                    .accessibilityIdentifier("chat.search")
                if !extras.query.isEmpty {
                    Text(hits.isEmpty ? String(localized: "Keine Treffer") : String(localized: "\(min(extras.hitIndex, hits.count - 1) + 1) von \(hits.count)"))
                        .font(.caption).foregroundStyle(.secondary).monospacedDigit().fixedSize()
                }
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
            .glassSurface(Capsule())
            HStack(spacing: 0) {
                Button { step(-1) } label: { Image(systemName: "chevron.up").frame(width: 40, height: 44).contentShape(Rectangle()) }
                    .disabled(hits.isEmpty).accessibilityLabel("Vorheriger Treffer")
                Button { step(1) } label: { Image(systemName: "chevron.down").frame(width: 40, height: 44).contentShape(Rectangle()) }
                    .disabled(hits.isEmpty).accessibilityLabel("Nächster Treffer")
            }
            .glassSurface(Capsule(), interactive: true)
            Button(action: close) { Image(systemName: "xmark").frame(width: 44, height: 44).contentShape(Circle()) }
                .glassSurface(Circle(), interactive: true)
                .accessibilityLabel("Fertig")
        }
        .buttonStyle(.plain)
        .fontWeight(.medium)
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .onAppear { focused = true }
        .task(id: Key(query: extras.query, version: model.historyVersion)) { await search() }
    }

    private func search() async {
        let q = extras.query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { extras.hits = []; return }
        try? await Task.sleep(for: .milliseconds(200))
        guard !Task.isCancelled, let m = model.messenger else { return }
        let hits = Array(await m.searchIds(q, chat: chat, thread: thread).reversed())
        guard !Task.isCancelled, hits != extras.hits else { return }
        // Neue Nachricht im Chat: beim gezeigten Treffer bleiben, sonst zum neuesten.
        let shown = extras.hits.indices.contains(extras.hitIndex) ? extras.hits[extras.hitIndex] : nil
        extras.hits = hits
        if let shown, let i = hits.firstIndex(of: shown) {
            extras.hitIndex = i
        } else {
            extras.hitIndex = max(0, hits.count - 1)
            if let last = hits.last { extras.jump = last }
        }
    }

    private func close() {
        extras.searching = false
        extras.query = ""
        extras.hits = []
    }

    /// Treffer sind älteste zuerst; ▲ geht zu älteren.
    private func step(_ d: Int) {
        let n = extras.hits.count
        guard n > 0 else { return }
        extras.hitIndex = (extras.hitIndex + d + n) % n
        extras.jump = extras.hits[extras.hitIndex]
    }
}
