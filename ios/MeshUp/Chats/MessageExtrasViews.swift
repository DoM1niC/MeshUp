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
        let time = date.clock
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
            if r.sentPath == RouteInfo.Via.relayed { return (String(localized: "über andere Geräte weitergereicht"), "point.3.connected.trianglepath.dotted") }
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
    /// Auswählen: mehrere Markierungen auf einmal entfernen.
    @State private var selecting = false
    @State private var selection = Set<String>()

    var body: some View {
        List(selection: $selection) {
            ForEach(messages, id: \.starKey) { m in
                Group {
                    if selecting {
                        StarredRow(message: m, withChat: chat == nil)
                    } else {
                        Button { open(m) } label: { StarredRow(message: m, withChat: chat == nil) }
                            .buttonStyle(.plain)
                            .contextMenu {
                                Button("Markierung entfernen", systemImage: "star.slash") { unstar([m]) }
                                Button("Auswählen", systemImage: "checkmark.circle") {
                                    selection = [m.starKey]
                                    withAnimation { selecting = true }
                                }
                            }
                    }
                }
                .swipeActions {
                    Button(role: .destructive) { unstar([m]) } label: { Label("Markierung entfernen", systemImage: "star.slash") }
                }
            }
        }
        .listStyle(.plain)
        .environment(\.editMode, .constant(selecting ? .active : .inactive))
        .overlay {
            if loaded && messages.isEmpty {
                ContentUnavailableView("Keine markierten Nachrichten", systemImage: "star",
                                       description: Text("Halte eine Nachricht gedrückt und wähle „Markieren“, um sie hier wiederzufinden."))
            }
        }
        .navigationTitle(selecting ? String(localized: "\(selection.count) ausgewählt") : String(localized: "Markierte Nachrichten"))
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(selecting)
        .toolbar {
            if selecting {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { stop() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { unstar(messages.filter { selection.contains($0.starKey) }) } label: { Image(systemName: "star.slash") }
                        .disabled(selection.isEmpty)
                        .accessibilityLabel("Markierung entfernen")
                        .accessibilityIdentifier("starred.unstar")
                }
            } else if !messages.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button("Auswählen", systemImage: "checkmark.circle") { withAnimation { selecting = true } }
                        Button("Alle Markierungen entfernen", systemImage: "star.slash", role: .destructive) { clearing = true }
                    } label: { Image(systemName: "ellipsis.circle") }
                        .accessibilityLabel("Mehr")
                        .accessibilityIdentifier("starred.menu")
                }
            }
        }
        .confirmationDialog("Alle Markierungen entfernen?", isPresented: $clearing, titleVisibility: .visible) {
            Button("Alle Markierungen entfernen", role: .destructive) { unstar(messages) }
        } message: {
            Text("Die Nachrichten selbst bleiben erhalten.")
        }
        .task {
            messages = await ChatsModel.shared.starredMessages(chat: chat)
            loaded = true
        }
    }

    private func open(_ m: ChatMessage) {
        if let jump {
            jump(m)
            dismiss()
        } else {
            ChatJump.shared.pending[m.chat] = m.id
            ChatJump.open(m.chat) { dismiss() }
        }
    }

    private func unstar(_ gone: [ChatMessage]) {
        let keys = Set(gone.map(\.starKey))
        withAnimation { messages.removeAll { keys.contains($0.starKey) } }
        stop()
        Task { await ChatsModel.shared.clearStars(gone) }
    }

    private func stop() {
        selection = []
        withAnimation { selecting = false }
    }
}

private extension ChatMessage {
    /// Netz-Nachrichten verschiedener Chats können gleich heißen.
    var starKey: String { chat + "|" + id }
}

/// Eine markierte Nachricht (StarredItem der App): wer ▸ wo und wann, darunter die Nachricht als kleine Blase – mit Vorschaubild.
private struct StarredRow: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let withChat: Bool
    @State private var picture: UIImage?

    private var visual: Bool { GalleryMedia.isVisual(message) }

    private var senderName: String { message.outgoing ? model.myName : model.name(of: message.sender ?? message.chat) }

    private var title: String {
        let you = String(localized: "Du")
        let sender = message.outgoing ? you : senderName
        guard withChat else { return sender }
        let group = model.chats.first { $0.id == message.chat }.map { $0.group != nil } ?? (message.sender != nil)
        return "\(sender) ▸ \(group || message.outgoing ? model.name(of: message.chat) : you)"
    }

    var body: some View {
        let look = MeshTheme.chat
        HStack(alignment: .top, spacing: 12) {
            AvatarView(key: message.outgoing ? model.myKey : message.sender ?? message.chat, name: senderName, size: 36)
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Spacer(minLength: 8)
                    Text(MessageText.time(message.receivedAt)).font(.caption).foregroundStyle(.secondary)
                }
                VStack(alignment: .leading, spacing: 4) {
                    if visual { thumbnail }
                    let line = MessageLine.parts(message)
                    let text = visual ? message.text : line.text
                    if !text.isEmpty {
                        HStack(alignment: .firstTextBaseline, spacing: 6) {
                            if !visual, let symbol = line.symbol { Image(systemName: symbol).foregroundStyle(look.metaIn).accessibilityHidden(true) }
                            Text(ChatText.plain(text)).foregroundStyle(look.onBubble).lineLimit(6)
                        }
                        .padding(.horizontal, 6)
                    }
                    HStack(spacing: 3) {
                        Image(systemName: "star.fill").font(.system(size: 9)).accessibilityLabel("Markiert")
                        Text(Date(timeIntervalSince1970: Double(message.receivedAt) / 1000).clock).font(.caption2)
                    }
                    .foregroundStyle(message.outgoing ? look.metaOut : look.metaIn)
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .padding(.horizontal, 6)
                }
                .padding(4)
                .padding(.vertical, 2)
                .background(message.outgoing ? look.bubbleOut : look.bubbleIn, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(.quaternary))
                .frame(maxWidth: 320, alignment: .leading)
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private var thumbnail: some View {
        let file = message.media?.file
        let ratio = BubbleMetrics.ratio(file?.width ?? message.imageWidth, file?.height ?? message.imageHeight, fallback: 1.4)
        return Color(.tertiarySystemFill)
            .aspectRatio(min(max(ratio, 0.75), 1.9), contentMode: .fit)
            .frame(maxHeight: 220)
            .overlay { if let picture { Image(uiImage: picture).resizable().scaledToFill() } }
            .overlay {
                if GalleryMedia.isVideo(message) {
                    Image(systemName: "play.fill").font(.title3).foregroundStyle(.white).frame(width: 44, height: 44).background(.black.opacity(0.5), in: Circle())
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
            .task(id: message.starKey) { picture = await ChatImages.shared.preview(message, side: 240) }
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
    @State private var loaded = false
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
                        row(t)
                    }
                    .buttonStyle(.plain)
                }
            }
            .overlay {
                if loaded, threads.filter({ !mine || $0.mine }).isEmpty {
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
                loaded = true
            }
        }
    }

    /// Wurzel mit Absender, Zahl der Antworten und letzte Antwort; ungelesene als Zahl (ThreadListItem der App).
    private func row(_ t: ThreadSummary) -> some View {
        let root = roots[t.root]
        let look = MeshTheme.chat
        return HStack(alignment: .top, spacing: 14) {
            AvatarView(key: root.map { $0.outgoing ? model.myKey : $0.sender ?? $0.chat } ?? t.root, name: root.map(senderName) ?? "?", size: 44)
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text(root.map(senderName) ?? String(localized: "Thread")).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Spacer(minLength: 8)
                    if let last = t.last {
                        Text(MessageText.time(last.receivedAt)).font(.caption)
                            .foregroundStyle(t.unread > 0 ? AnyShapeStyle(look.unreadBadge) : AnyShapeStyle(.secondary))
                    }
                }
                if let root {
                    Text(ChatText.plain(root.summaryText)).font(.subheadline).lineLimit(2)
                } else {
                    Text("Ursprüngliche Nachricht nicht verfügbar").font(.subheadline).italic().foregroundStyle(.secondary)
                }
                HStack(spacing: 5) {
                    Label(ThreadTexts.replies(t.replies), systemImage: "bubble.left.and.text.bubble.right").foregroundStyle(look.unreadBadge).layoutPriority(1)
                    if let last = t.last { Text(verbatim: "· \(senderName(last)): \(ChatText.plain(last.summaryText))").foregroundStyle(.secondary) }
                    Spacer(minLength: 0)
                    if t.unread > 0 {
                        Text(verbatim: "\(t.unread)").font(.caption2.bold()).foregroundStyle(look.onUnreadBadge)
                            .padding(.horizontal, 6).padding(.vertical, 2).background(look.unreadBadge, in: Capsule())
                            .accessibilityLabel("\(t.unread) ungelesen")
                    }
                }
                .font(.caption)
                .lineLimit(1)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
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
