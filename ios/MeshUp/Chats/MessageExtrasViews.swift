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

    private var extraLabel: (single: LocalizedStringKey, group: LocalizedStringKey)? {
        if message.media?.viewOnce != nil { return ("Geöffnet", "Geöffnet von") }
        if message.media?.voice != nil { return ("Abgespielt", "Abgespielt von") }
        return nil
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    MessageRow(message: message, quoted: nil, myKey: model.myKey) { _ in }
                        .allowsHitTesting(false)
                        .padding(.vertical, 8)
                        .listRowBackground(ChatWallpaperView(chat: message.chat))
                }
                if let info {
                    if info.group { groupSections(info) } else if let e = info.entries.first { singleSection(e) }
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("Nachrichteninfo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task(id: message.status) { info = await ChatsModel.shared.info(message) }
        }
    }

    @ViewBuilder
    private func singleSection(_ e: MessageInfo.Entry) -> some View {
        Section {
            if let extra = extraLabel, e.receipt.openedAt > 0 || message.media?.opened == true {
                line(extra.single, icon: message.media?.voice != nil ? "mic.fill" : "1.circle", time: e.receipt.openedAt, known: e.receipt.openedAt > 0)
            }
            line("Gelesen", icon: "checkmark.circle.fill", time: e.receipt.readAt, known: e.receipt.readAt > 0 || e.status < .read, reached: e.status >= .read)
            line("Zugestellt", icon: "checkmark.circle", time: e.receipt.deliveredAt, known: e.receipt.deliveredAt > 0 || e.status < .delivered,
                 reached: e.status >= .delivered, route: DeliveryRouteText.text(e.receipt))
            if e.status == .pending || e.status == .sent {
                Text(e.status == .pending ? "Wird gesendet …" : "Gesendet – noch nicht zugestellt").font(.footnote).foregroundStyle(.secondary)
            } else if e.status == .failed {
                Text("Abgelaufen – nicht angekommen. Du kannst sie erneut senden.").font(.footnote).foregroundStyle(.red)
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
        if !pending.isEmpty { Section("Noch nicht zugestellt") { ForEach(pending) { member($0, time: 0) } } }
        if info.entries.isEmpty { Text("Noch keine Zustellinformationen").foregroundStyle(.secondary) }
    }

    private func member(_ e: MessageInfo.Entry, time: Int64, route: Bool = false) -> some View {
        HStack(spacing: 10) {
            AvatarView(key: e.peer, name: e.name, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(e.name).font(.body)
                if route, let r = DeliveryRouteText.text(e.receipt) { Label(r.text, systemImage: r.icon).font(.caption).foregroundStyle(.secondary) }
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

    var body: some View {
        List {
            ForEach(messages) { m in
                Button {
                    if let jump { jump(m) } else { model.pendingChat = m.chat }
                    dismiss()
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
        .task {
            messages = await ChatsModel.shared.starredMessages(chat: chat)
            loaded = true
        }
    }
}

// ---------------------------------------------------------------- Reaktionen

/// Übersicht, wer wie reagiert hat (Reactions.kt): Reiter „Alle“ und je Emoji; die eigene lässt sich antippen und zurücknehmen.
struct ReactionsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    @State private var filter: String?

    var body: some View {
        let grouped = Dictionary(grouping: message.reactions, by: { $0.value.emoji })
        let emojis = grouped.keys.sorted { (grouped[$0]?.count ?? 0) > (grouped[$1]?.count ?? 0) }
        NavigationStack {
            List {
                Picker("Reaktion", selection: $filter) {
                    Text("Alle \(message.reactions.count)").tag(String?.none)
                    ForEach(emojis, id: \.self) { e in Text("\(e) \(grouped[e]?.count ?? 0)").tag(String?.some(e)) }
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
                ForEach(message.reactions.sorted { $0.value.at > $1.value.at }.filter { filter == nil || $0.value.emoji == filter }, id: \.key) { key, r in
                    HStack {
                        AvatarView(key: key, name: model.name(of: key), size: 36)
                        VStack(alignment: .leading) {
                            Text(model.name(of: key))
                            if key == model.myKey { Text("Zum Entfernen antippen").font(.caption).foregroundStyle(.secondary) }
                        }
                        Spacer()
                        Text(r.emoji).font(.title2)
                    }
                    .contentShape(Rectangle())
                    .onTapGesture {
                        guard key == model.myKey else { return }
                        Task {
                            await model.react(r.emoji, to: message)
                            dismiss()
                        }
                    }
                }
            }
            .navigationTitle("Reaktionen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

/// Weitere Emojis für eine Reaktion (über die sechs schnellen hinaus).
struct ReactionPicker: View {
    @Environment(\.dismiss) private var dismiss
    let pick: (String) -> Void
    @State private var text = ""
    private static let emojis = ["👍", "❤️", "😂", "😮", "😢", "🙏", "👏", "🔥", "🎉", "😍", "🤔", "😅", "😊", "🙌", "💯", "😎", "🤣", "😘",
                                 "👎", "😡", "😱", "🥳", "🤝", "💪", "✅", "❌", "👀", "🙈", "🤗", "😴", "🤯", "🥺", "😬", "🤷", "💔", "⭐"]

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 6), spacing: 14) {
                    ForEach(Self.emojis, id: \.self) { e in
                        Button(e) {
                            pick(e)
                            dismiss()
                        }
                        .font(.largeTitle)
                    }
                }
                .padding()
                TextField("Anderes Emoji", text: $text)
                    .textFieldStyle(.roundedBorder)
                    .padding(.horizontal)
                    .onSubmit {
                        let e = text.trimmingCharacters(in: .whitespaces)
                        guard EmojiOnly.count(e, max: 1) == 1 else { return }
                        pick(e)
                        dismiss()
                    }
            }
            .navigationTitle("Reagieren")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } } }
        }
        .presentationDetents([.medium])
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
                            if let root = model.messages.first(where: { $0.id == t.root }) {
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
            .task { threads = await ChatsModel.shared.allThreads(chat) }
        }
    }

    private func senderName(_ m: ChatMessage) -> String { m.outgoing ? String(localized: "Du") : model.name(of: m.sender ?? m.chat) }
}

/// Ein Thread als eigener Unterchat (Threads.kt): Kopf „Thread“ mit dem Chatnamen, ganz oben die Wurzel, „N Antworten“, die
/// Antworten und ein Eingabefeld, das im Thread antwortet. Ansehen liest die Antworten (Lesebestätigungen an die Absender).
struct ThreadView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String
    let root: String
    let title: String
    var showInChat: (() -> Void)?
    @State private var draft = ""
    @State private var focused = false
    @State private var replyTo: ChatMessage?

    private var rootMessage: ChatMessage? { model.messages.first { $0.id == root } }
    private var replies: [ChatMessage] { model.messages.filter { $0.thread == root && $0.id != root } }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 4) {
                            if let r = rootMessage {
                                MessageRow(message: r, quoted: nil, myKey: model.myKey, sender: r.outgoing ? nil : model.senderName(r)) { choices in
                                    Task { await model.vote(r, choices: choices) }
                                }
                            } else {
                                Text("Ursprüngliche Nachricht nicht verfügbar").font(.footnote).italic().foregroundStyle(.secondary).padding()
                            }
                            Text(replies.count == 1 ? String(localized: "1 Antwort") : String(localized: "\(replies.count) Antworten"))
                                .font(.caption.bold()).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 6)
                            ForEach(TimelineItem.build(model.messages, unread: 0, thread: root)) { item in
                                switch item {
                                case .day(let d): DateChip(day: d)
                                case .unread(let n): UnreadSeparator(count: n)
                                case .message(let m):
                                    let quoted = m.replyTo.flatMap { id in id == root ? nil : model.messages.first { $0.id == id } }
                                    MessageRow(message: m, quoted: quoted, myKey: model.myKey, sender: m.outgoing ? nil : model.senderName(m),
                                               quotedSender: quoted.map(model.senderName)) { choices in Task { await model.vote(m, choices: choices) } }
                                        .id(m.id)
                                        .swipeToReply(reply: { replyTo = m; focused = true }, edit: nil)
                                        .contextMenu {
                                            Button { replyTo = m; focused = true } label: { Label("Antworten", systemImage: "arrowshape.turn.up.left") }
                                            Button { UIPasteboard.general.string = m.text } label: { Label("Kopieren", systemImage: "doc.on.doc") }
                                        }
                                }
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 8)
                    }
                    .defaultScrollAnchor(.bottom)
                    .onChange(of: replies.last?.id) { _, id in
                        if let id { withAnimation { proxy.scrollTo(id, anchor: .bottom) } }
                        Task { await ChatsModel.shared.markThreadRead(chat, root: root) }
                    }
                }
                if let r = replyTo {
                    HStack {
                        Rectangle().fill(.tint).frame(width: 3)
                        Text(ChatText.plain(r.summaryText)).font(.caption).lineLimit(1).foregroundStyle(.secondary)
                        Spacer()
                        Button { replyTo = nil } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                            .accessibilityLabel("Abbrechen")
                    }
                    .frame(height: 36)
                    .padding(.horizontal, 12)
                    .background(.bar)
                }
                if model.groupComposerNotice(chat) == nil {
                    HStack(alignment: .bottom, spacing: 8) {
                        ComposerField(text: $draft, focused: $focused, placeholder: String(localized: "Im Thread antworten"), identifier: "thread.input") { send() }
                            .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
                        Button(action: send) { Image(systemName: "arrow.up.circle.fill").font(.system(size: 34)) }
                            .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            .accessibilityLabel("Senden")
                            .accessibilityIdentifier("thread.send")
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .background(.bar)
                }
            }
            .background(ChatWallpaperView(chat: chat).ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    VStack(spacing: 0) {
                        Text("Thread").font(.headline)
                        Text(title).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                ToolbarItem(placement: .cancellationAction) { Button("Fertig") { dismiss() } }
                if let showInChat {
                    ToolbarItem(placement: .primaryAction) {
                        Button { showInChat(); dismiss() } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                    }
                }
            }
            .task {
                ChatsModel.shared.openThread = root
                await ChatsModel.shared.markThreadRead(chat, root: root)
            }
            .onDisappear { ChatsModel.shared.openThread = nil }
        }
    }

    private func send() {
        let text = ComposerField.finished(draft, memo: ComposerMemo.current)
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        draft = ""
        // Echte Antwort im Thread oder – ohne – der Rückfall auf die Wurzel für Geräte ohne Threads (replyFallback).
        let reply = replyTo?.id ?? root
        replyTo = nil
        Task { await model.send(text, replyTo: reply, thread: root) }
    }
}

// ---------------------------------------------------------------- Suche im Chat

/// Suche im offenen Chat mit Treffer-Navigation (▲▼, „3 von 12“); Treffer sind in den Blasen hervorgehoben.
struct ChatSearchBar: View {
    @Binding var query: String
    let hits: [String]
    @Binding var index: Int
    let jump: (String) -> Void
    let close: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
            TextField("Im Chat suchen", text: $query)
                .focused($focused)
                .submitLabel(.search)
                .autocorrectionDisabled()
                .onSubmit { step(-1) }
                .accessibilityIdentifier("chat.search")
            if !query.isEmpty {
                Text(hits.isEmpty ? String(localized: "Keine Treffer") : String(localized: "\(index + 1) von \(hits.count)"))
                    .font(.caption).foregroundStyle(.secondary).monospacedDigit()
            }
            Button { step(-1) } label: { Image(systemName: "chevron.up") }.disabled(hits.isEmpty).accessibilityLabel("Vorheriger Treffer")
            Button { step(1) } label: { Image(systemName: "chevron.down") }.disabled(hits.isEmpty).accessibilityLabel("Nächster Treffer")
            Button("Fertig", action: close)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(.bar)
        .onAppear { focused = true }
        .onChange(of: hits) { _, h in
            index = max(0, h.count - 1)
            if let last = h.last { jump(last) }
        }
    }

    /// Treffer sind älteste zuerst; ▲ geht zu älteren.
    private func step(_ d: Int) {
        guard !hits.isEmpty else { return }
        index = (index + d + hits.count) % hits.count
        jump(hits[index])
    }
}
