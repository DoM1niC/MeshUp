import MeshUpCore
import SwiftUI

/// Verlauf eines Chats wie in der App (ChatScreen.kt, ChatItems.kt, FloatingDate.kt): Gruppen von Nachrichten, Datums-Chips zwischen den
/// Tagen, der Ungelesen-Trenner beim Öffnen, Thread-Antworten nur im Thread (unter der Wurzel eine Zusammenfassung), beim Scrollen
/// schwebt oben das Datum der obersten Nachricht, unten ein Pfeil, der die neuen zählt. Beim Hochscrollen kommt Älteres dazu.
struct ChatTimelineList<RowMenu: View>: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @Bindable var extras: ChatExtras
    let showsSenders: Bool
    let menu: (ChatMessage) -> RowMenu
    let reply: (ChatMessage) -> Void
    let edit: (ChatMessage) -> Void
    /// Gruppen: Name bzw. Profilbild angetippt (Kontaktanfrage bzw. Kontakt-Info, Contacts/ContactRequestSheet.swift).
    var senderTap: ((ChatMessage) -> Void)?
    /// Netz-Chats: Hinweis ganz oben angetippt (Info mit der ganzen Erklärung).
    var noticeTap: (() -> Void)?
    /// Thread-Ansicht (Chats/ThreadChatView.swift): nur dessen Antworten, oben die Wurzel mit „N Antworten“.
    var thread: String?
    @State private var cache = TimelineCache()
    @State private var width = UIScreen.main.bounds.width
    @State private var notes = VideoNotePlayback()
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        let items = cache.items(model, names: showsSenders, thread: thread)
        let busy = ChatPreferences.shared.wallpaper(for: chat).image
        let actions = TimelineActions(menu: menu, reply: reply, edit: edit, senderTap: senderTap, jump: { extras.jump = $0 })
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 0) {
                    // Oben angekommen: ältere Nachrichten; die Kennung wechselt mit der ältesten, damit der Anker danach neu erscheint.
                    Color.clear.frame(height: 1).id("top-\(items.first { $0.row != nil }?.id ?? "")")
                        .onAppear { cache.atTop = true; loadOlder() }
                        .onDisappear { cache.atTop = false }
                    if chat.isNetChat, thread == nil, !model.hasOlder { NetHistoryChip(chat: chat) }
                    if extras.loadingOlder { ProgressView().padding(12).accessibilityIdentifier("chat.loadingOlder") }
                    ForEach(items) { item in
                        switch item {
                        case .day(let ms): DateChip(day: ms)
                        case .unread(let n):
                            UnreadSeparator(count: n)
                                .onGeometryChange(for: Bool.self) { g in g.bounds(of: .scrollView).map { $0.minY <= 0 && $0.maxY >= g.size.height } ?? false } action: { cache.unreadVisible = $0 }
                                .onDisappear { cache.unreadVisible = false }
                        case .encryption: EncryptionNotice(chat: chat, tap: noticeTap)
                        case .threadHeader(let n): ThreadHeader(count: n)
                        case .threadRootMissing:
                            Text("Ursprüngliche Nachricht nicht verfügbar").font(.footnote).italic().foregroundStyle(.secondary).padding()
                        case .message(let row):
                            TimelineRow(row: row, chat: chat, extras: extras, showsSenders: showsSenders, width: width, busy: busy, thread: thread, actions: actions)
                                .onAppear { if cache.early.contains(row.id) { loadOlder() } }
                        }
                    }
                    if thread == nil { TypingRow(chat: chat, avatars: showsSenders) }
                    Color.clear.frame(height: 6).id("bottom")
                        .modifier(BottomMarker(end: cache.end))
                }
                .scrollTargetLayout()
            }
            // Die oberste Zeile bleibt stehen, wenn darüber Älteres dazukommt; was SwiftUI hier beim Scrollen meldet, zeichnet nichts neu.
            .scrollPosition(id: Binding(get: { cache.top }, set: { id in
                cache.top = id
                extras.scrolled(day: id.flatMap(cache.day))
            }))
            .defaultScrollAnchor(.bottom)
            .coordinateSpace(.named(BottomMarker.space))
            .scrollDismissesKeyboard(.interactively)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .overlay(alignment: .top) { FloatingDate(extras: extras) }
            .overlay(alignment: .bottomTrailing) {
                ScrollDownButton(extras: extras) { withAnimation { scroll(proxy, to: "bottom", anchor: .bottom) } }
            }
            .safeAreaInset(edge: .top, spacing: 0) {
                if extras.searching { ChatSearchBar(chat: chat, thread: thread, extras: extras) }
            }
            .onChange(of: cache.newest) { old, now in
                guard let now, old?.id != now.id else { return }
                if extras.atBottom || now.outgoing || old == nil {
                    // Beim Öffnen ohne Bewegung, danach gleitet der Verlauf.
                    withAnimation(old == nil ? nil : .snappy(duration: 0.3)) { scroll(proxy, to: "bottom", anchor: .bottom) }
                } else {
                    extras.newBelow += 1
                }
            }
            // Beim Öffnen: zum Ungelesenen, wenn es nicht auf den Bildschirm passt.
            .onChange(of: cache.unreadId, initial: true) { _, id in
                guard let id, thread == nil, !cache.shownUnread, ChatJump.shared.pending[chat] == nil else { return }
                cache.shownUnread = true
                Task { @MainActor in
                    // Erst nach dem Auslegen steht fest, ob der Trenner schon zu sehen ist – dann bleibt der Verlauf unten stehen.
                    try? await Task.sleep(for: .milliseconds(50))
                    guard !cache.unreadVisible else { return }
                    scroll(proxy, to: id, anchor: .top)
                    await settle(proxy)
                }
            }
            .modifier(OverscrollWatch { cache.overscrolled = $0 })
            .modifier(ScrollPhaseWatch(end: cache.end))
            .onAppear { cache.end.start(changed: extras.bottom) { scroll(proxy, to: "bottom", anchor: .bottom) } }
            .task(id: extras.jump) { await jump(proxy) }
            .modifier(ReadingWatch(extras: extras) { bottom in
                guard cache.ready, thread == nil else { return }
                Task { await model.messenger?.setReading(bottom, chat: chat) }
            })
            .task {
                // Erst nach dem Aufbau: Beim ersten Auslegen erscheinen auch Zeilen, die gleich wieder aus dem Bild sind.
                try? await Task.sleep(for: .milliseconds(500))
                cache.ready = true
                cache.end.opened()
                if thread == nil, !extras.atBottom { await model.messenger?.setReading(false, chat: chat) }
                if cache.atTop { loadOlder() }
            }
        }
        .environment(\.chatStarred, ChatsModel.shared.starred)
        .environment(\.chatHighlight, extras.searching ? extras.query : nil)
        // Videonotizen: ein Player für alle, angehalten im Hintergrund (Chats/VideoNoteViews.swift).
        .environment(notes)
        .onChange(of: scenePhase) { _, now in notes.resumed(now == .active) }
        .onDisappear {
            notes.release()
            cache.end.stop()
        }
    }

    /// Vor jedem Sprung die gemerkte oberste Zeile vergessen: Zeichnet sich der Bildschirm währenddessen neu, holte sie den Verlauf sonst
    /// gleich wieder zurück – der Pfeil nach unten blieb dann ohne Wirkung.
    private func scroll(_ proxy: ScrollViewProxy, to id: String, anchor: UnitPoint) {
        cache.top = nil
        cache.end.heads(there: id == "bottom")
        proxy.scrollTo(id, anchor: anchor)
    }

    private func loadOlder() {
        guard cache.ready, !extras.loadingOlder else { return }
        if model.hasOlder {
            extras.loadingOlder = true
            Task {
                _ = await model.loadOlder()
                extras.loadingOlder = false
            }
        } else if chat.isNetChat, thread == nil, let oldest = model.messages.first?.id, cache.askedBridge != oldest {
            // Alles Lokale ist geladen: Die Bridge nach älteren Nachrichten fragen, einmal je ältester Nachricht.
            cache.askedBridge = oldest
            Task { await NetworksModel.shared.requestBackfill(chat) }
        }
    }

    /// Sprung zu einer Nachricht (Suche, Markierte, Zitat …), auch wenn sie noch nicht geladen ist; danach leuchtet sie kurz auf.
    private func jump(_ proxy: ScrollViewProxy) async {
        guard let id = extras.jump else { return }
        guard await model.ensureLoaded(id), let m = model.message(id) else {
            if extras.jump == id { extras.jump = nil }
            return
        }
        // Antworten im Thread stehen nicht im Haupt-Verlauf: den Thread öffnen.
        if thread == nil, let root = m.thread, root != m.id {
            extras.jump = nil
            extras.thread = .init(id: root)
            return
        }
        // Einen Durchlauf warten: Gerade Nachgeladenes kennt die Liste erst danach.
        try? await Task.sleep(for: .milliseconds(60))
        guard extras.jump == id, !Task.isCancelled else { return }
        let row = ChatItems.rowId(of: id, in: cache.items(model, names: showsSenders, thread: thread)) ?? id
        withAnimation(.snappy(duration: 0.35)) { scroll(proxy, to: row, anchor: .center) }
        extras.flash(row)
        extras.jump = nil
        await settle(proxy)
    }

    /// scrollTo achtet nicht auf das Ende des Verlaufs: Bleibt darunter eine Lücke, zurück ans Ende.
    private func settle(_ proxy: ScrollViewProxy) async {
        try? await Task.sleep(for: .milliseconds(400))
        guard cache.overscrolled, !Task.isCancelled else { return }
        withAnimation(.snappy(duration: 0.25)) { scroll(proxy, to: "bottom", anchor: .bottom) }
    }
}

/// Meldet, ob der Verlauf weiter gescrollt ist, als er reicht (ab iOS 18 messbar).
private struct OverscrollWatch: ViewModifier {
    let changed: (Bool) -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollGeometryChange(for: Bool.self) { g in
                // containerSize ist die Höhe zwischen den Leisten (gemessen mit iOS 27).
                g.contentSize.height > g.containerSize.height && g.contentOffset.y + g.contentInsets.top + g.containerSize.height > g.contentSize.height + 4
            } action: { _, now in changed(now) }
        } else {
            content
        }
    }
}

/// Ob der Verlauf unten steht – und hält ihn dort, solange niemand selbst scrollt: Kommt nach dem Öffnen noch Höhe dazu (Angepinntes,
/// Reaktionen, Vorschauen), rückt SwiftUI nicht immer nach, und die letzte Zeile stand halb hinter der Eingabe.
@MainActor
final class ScrollEnd {
    /// So weit darf die letzte Zeile unter dem Rand liegen, ohne dass der Verlauf als hochgescrollt gilt.
    private static let slack = 24
    private var changed: (Bool) -> Void = { _ in }
    private var toEnd: () -> Void = {}
    private var below = 0
    private var gone = false
    private var follows = true
    /// Unterwegs ans Ende (Pfeil, neue Nachricht).
    private var heading = false
    private var moving = false
    private var check: Task<Void, Never>?

    private var atEnd: Bool { !gone && below < Self.slack }

    func start(changed: @escaping (Bool) -> Void, toEnd: @escaping () -> Void) {
        self.changed = changed
        self.toEnd = toEnd
        report()
    }

    /// Der Verlauf ist weg: auch die Rückrufe loslassen, sie halten ihn sonst fest.
    func stop() {
        rest()
        changed = { _ in }
        toEnd = {}
    }

    /// So viele Punkte liegt die letzte Zeile unter dem Rand.
    func measured(_ below: Int) {
        self.below = below
        report()
    }

    /// Nach einem Sprung ohne Bewegung kommt die Zeile womöglich mit demselben Maß zurück – das allein meldet SwiftUI nicht.
    func marker(shown: Bool) {
        gone = !shown
        report()
    }

    func heads(there: Bool) {
        heading = there
        follows = there
    }

    func phase(byHand: Bool, moving now: Bool) {
        moving = now
        if byHand { heading = false }
        if now, !heading { follows = false }
        if !now {
            heading = false
            report()
        }
    }

    /// Bis iOS 17 ist nicht zu erkennen, wer scrollt: Da folgt der Verlauf nur, während er sich aufbaut.
    func opened() {
        if #available(iOS 18.0, *) { return }
        moving = true
        follows = false
    }

    private func rest() {
        check?.cancel()
        check = nil
    }

    private func report() {
        if atEnd {
            rest()
            if !moving {
                follows = true
                heading = false
            }
            changed(true)
        } else if !follows {
            changed(false)
        } else if check == nil {
            check = Task {
                // Kurz warten: Vielleicht rückt der Verlauf von selbst nach, oder jemand beginnt gerade zu scrollen.
                try? await Task.sleep(for: .milliseconds(80))
                guard !Task.isCancelled else { return }
                if follows, !atEnd, !moving {
                    toEnd()
                    try? await Task.sleep(for: .milliseconds(300))
                    guard !Task.isCancelled else { return }
                }
                check = nil
                // Noch unterwegs ans Ende: Die Ankunft meldet sich selbst.
                guard !atEnd, !(follows && moving) else { return }
                follows = false
                changed(false)
            }
        }
    }
}

/// Letzte Zeile des Verlaufs. Gemessen an ihrer Lage – der Stapel behält sie auch noch, wenn sie knapp außerhalb steht, onDisappear käme
/// zu spät.
private struct BottomMarker: ViewModifier {
    nonisolated static let space = "timeline"
    let end: ScrollEnd

    func body(content: Content) -> some View {
        content
            // In Schritten statt nur ja/nein: Verschluckt SwiftUI eine Meldung, berichtigt die nächste das Ergebnis.
            .onGeometryChange(for: Int.self) { g in
                guard let visible = g.bounds(of: .named(Self.space)) else { return 0 }
                return Int(min(max(-visible.maxY, 0), 240) / 8) * 8
            } action: { end.measured($0) }
            .onAppear { end.marker(shown: true) }
            .onDisappear { end.marker(shown: false) }
    }
}

private struct ScrollPhaseWatch: ViewModifier {
    let end: ScrollEnd

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollPhaseChange { _, now in end.phase(byHand: now.isScrolling && now != .animating, moving: now.isScrolling) }
        } else {
            content
        }
    }
}

/// Wer weiter oben liest, hat das Neue unten noch nicht gesehen (LiveRead der App). Beobachtet selbst: Der Verlauf zeichnet sich beim
/// Verlassen des Endes nicht neu.
private struct ReadingWatch: ViewModifier {
    let extras: ChatExtras
    let changed: (Bool) -> Void

    func body(content: Content) -> some View {
        content.onChange(of: extras.atBottom) { _, bottom in changed(bottom) }
    }
}

/// Aktionen des Verlaufs, die der Bildschirm darum stellt.
struct TimelineActions<RowMenu: View> {
    let menu: (ChatMessage) -> RowMenu
    let reply: (ChatMessage) -> Void
    let edit: (ChatMessage) -> Void
    let senderTap: ((ChatMessage) -> Void)?
    let jump: (String) -> Void
}

/// Gebaute Einträge des Verlaufs, bis sich wirklich etwas ändert – der Bildschirm zeichnet sich auch beim Tippen und Scrollen neu. Dazu, was
/// die Liste sich beim Scrollen merkt (unbeobachtet: es soll nichts neu zeichnen).
@MainActor
final class TimelineCache {
    private struct Key: Equatable {
        let version: Int
        let names, complete: Bool
        let thread: String?
        let day: Date
    }

    struct Newest: Equatable {
        let id: String
        let outgoing: Bool
    }

    private var key: Key?
    private var built = [ChatItem]()
    private var days = [String: Int64]()
    /// Die ersten Zeilen: Sind sie zu sehen, wird schon nachgeladen.
    private(set) var early = Set<String>()
    private(set) var newest: Newest?
    /// Zeile des Trenners.
    private(set) var unreadId: String?
    /// Oberste sichtbare Zeile.
    var top: String?
    var atTop = false
    var ready = false
    var shownUnread = false
    let end = ScrollEnd()
    /// Der Trenner ist ganz zu sehen; der Verlauf ist über sein Ende hinaus gescrollt.
    var unreadVisible = false
    var overscrolled = false
    /// Älteste Nachricht, bei der die Bridge schon nach älteren gefragt wurde.
    var askedBridge: String?

    func items(_ model: AppModel, names: Bool, thread: String?) -> [ChatItem] {
        // „Heute“ wird um Mitternacht „Gestern“.
        let k = Key(version: model.historyVersion, names: names, complete: !model.hasOlder, thread: thread, day: Calendar.current.startOfDay(for: Date()))
        if k == key { return built }
        key = k
        let messages = model.messages
        let unread = thread == nil ? model.openUnread : nil
        built = messages.isEmpty && (!model.historyLoaded || thread != nil) ? [] : ChatItems.build(messages, names: names, unread: unread?.count ?? 0, firstUnread: unread?.oldest, complete: k.complete, thread: thread)
        days = [:]
        early = []
        unreadId = nil
        var day: Int64 = 0
        for item in built {
            switch item {
            case .day(let ms): day = ms
            case .unread: unreadId = item.id
            case .message(let row): if early.count < 10 { early.insert(row.id) }
            default: break
            }
            days[item.id] = day
        }
        newest = built.last?.row.map { Newest(id: $0.parts.last?.id ?? $0.id, outgoing: $0.message.outgoing) }
        return built
    }

    func day(_ id: String) -> Int64? { days[id].flatMap { $0 == 0 ? nil : $0 } }
}

/// Eine Nachricht im Verlauf mit Gesten: Menü, Wischen, Auswahl, Aufleuchten nach einem Sprung. Eigene Ansicht, damit ein Wechsel der
/// Auswahl oder des Aufleuchtens nur die sichtbaren Zeilen neu zeichnet.
struct TimelineRow<RowMenu: View>: View {
    @Environment(AppModel.self) private var model
    let row: ChatItem.Row
    let chat: String
    let extras: ChatExtras
    let showsSenders: Bool
    let width: CGFloat
    let busy: Bool
    let thread: String?
    let actions: TimelineActions<RowMenu>

    var body: some View {
        let m = row.message
        let can = model.openAbilities
        let quoted = m.replyTo.flatMap(model.message)
        VStack(spacing: 0) {
            // Eigener Schlüssel im Chat: in einer anonymen Gruppe das Pseudonym (AppModel+Groups.chatSelfKey).
            MessageRow(row: row, quoted: quoted, myKey: model.chatSelfKey(chat),
                       sender: row.showSender ? model.senderName(m) : nil,
                       quotedSender: quoted.map(name),
                       avatars: showsSenders, memberLinks: showsSenders, width: width, busy: busy,
                       thread: summary,
                       actions: bubbleActions(m)) {
                if !extras.selecting { actions.menu(m) }
            }
            NetMessageAddons(message: m)
            // Matrix-Gruppen: wer bis hier gelesen hat (Chats/ReadMarksViews.swift).
            if chat.isNetChat { NetReadMarksRow(chat: chat, ids: row.ids) }
        }
        .padding(.horizontal, 10)
        .padding(.top, row.first ? 6 : 1)
        .padding(.bottom, 1)
        .background { if extras.flashed == row.id { MeshTheme.chat.selection.transition(.opacity) } }
        .swipeToReply(reply: extras.selecting || !can.canReply(m) || model.chatNotice(chat, inThread: thread != nil) != nil ? nil : { actions.reply(m) },
                      edit: !extras.selecting && ChatPreferences.shared.swipeToEdit && can.canEdit(m) ? { actions.edit(m) } : nil)
        // Auswahl mehrerer Nachrichten: Antippen schaltet um (Chats/MessageSelection.swift).
        .messageSelection(m, parts: row.parts, extras: extras)
        .transition(.opacity)
    }

    private func name(_ m: ChatMessage) -> String { m.outgoing ? String(localized: "Du") : model.senderName(m) }

    /// Zusammenfassung des Threads (nur in der Haupt-Timeline) – beim Album die des Teils, der Wurzel ist.
    private var summary: ThreadSummary? {
        guard thread == nil else { return nil }
        let threads = ChatsModel.shared.threads
        return (row.parts.isEmpty ? [row.message] : row.parts).lazy.compactMap { threads[$0.id] }.first { $0.replies > 0 }
    }

    private func bubbleActions(_ m: ChatMessage) -> MessageActions {
        // Beim Album gilt eine Reaktion dem Teil, auf dem die eigene schon sitzt.
        let mine = row.parts.first { $0.reactions[model.chatSelfKey(chat)] != nil } ?? m
        return MessageActions(
            vote: { choices in Task { await model.vote(m, choices: choices) } },
            sender: actions.senderTap.map { tap in { tap(m) } },
            react: { e in Task { await model.react(e, to: mine) } },
            details: { extras.reactions = row.parts.first { !$0.reactions.isEmpty } ?? m },
            addReaction: { extras.picker = mine },
            forward: { extras.forwarding = .init(messages: row.parts.isEmpty ? [m] : row.parts) },
            quote: m.replyTo.map { id in { actions.jump(id) } },
            openThread: { extras.thread = .init(id: summary?.root ?? m.id) },
            senderName: name)
    }
}

// ---------------------------------------------------------------- Chips

enum DayLabel {
    /// „Heute“, „Gestern“, Wochentag in dieser Woche, sonst das Datum (wie der Datums-Chip der App).
    static func text(_ ms: Int64) -> String {
        let day = Date(timeIntervalSince1970: Double(ms) / 1000)
        let calendar = Calendar.current
        if calendar.isDateInToday(day) { return String(localized: "Heute") }
        if calendar.isDateInYesterday(day) { return String(localized: "Gestern") }
        if let days = calendar.dateComponents([.day], from: day, to: calendar.startOfDay(for: Date())).day, days < 7 {
            return day.formatted(.dateTime.weekday(.wide))
        }
        if calendar.component(.year, from: day) == calendar.component(.year, from: Date()) {
            return day.formatted(.dateTime.day().month(.wide))
        }
        return day.formatted(.dateTime.day().month(.wide).year())
    }
}

struct DateChip: View {
    let day: Int64

    var body: some View {
        let look = MeshTheme.chat
        Text(DayLabel.text(day))
            .font(.caption.weight(.medium))
            .foregroundStyle(look.onDateChip)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .background(look.dateChip, in: Capsule())
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity)
            .accessibilityAddTraits(.isHeader)
    }
}

struct UnreadSeparator: View {
    let count: Int

    var body: some View {
        let look = MeshTheme.chat
        Text(count == 1 ? String(localized: "1 ungelesene Nachricht") : String(localized: "\(count) ungelesene Nachrichten"))
            .font(.caption.weight(.semibold))
            .foregroundStyle(look.tickRead)
            .padding(.horizontal, 14)
            .padding(.vertical, 5)
            .background(look.dateChip, in: Capsule())
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Ganz oben, wenn alles geladen ist: wie weit die Verschlüsselung reicht.
struct EncryptionNotice: View {
    let chat: String
    var tap: (() -> Void)?

    var body: some View {
        if chat.isNetChat {
            let nets = NetworksModel.shared
            let name = nets.open.map { NetText.networkName($0.network, bridge: nets.bridge($0.bridge)) } ?? String(localized: "das Netz")
            SystemChip(text: String(localized: "Über \(name): Die MeshUp-Verschlüsselung reicht bis zu deiner Bridge. Tippe für Details."), icon: "point.3.connected.trianglepath.dotted")
                .onTapGesture { tap?() }
                .accessibilityAddTraits(tap == nil ? [] : .isButton)
        } else {
            SystemChip(text: String(localized: "Nachrichten und Anrufe sind Ende-zu-Ende-verschlüsselt und gehen direkt von Gerät zu Gerät — es gibt keinen Server, der sie speichert oder mitliest."), icon: "lock")
        }
    }
}

/// „N Antworten“ unter der Wurzel eines Threads (ChatItems.ThreadHeader der App).
struct ThreadHeader: View {
    let count: Int

    var body: some View {
        HStack(spacing: 10) {
            Text(count == 1 ? String(localized: "1 Antwort") : String(localized: "\(count) Antworten"))
                .font(.caption.bold())
                .foregroundStyle(MeshTheme.chat.metaIn)
                .fixedSize()
                .accessibilityIdentifier("thread.replies")
            Rectangle().fill(MeshTheme.chat.metaIn.opacity(0.3)).frame(height: 1)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
}

// ---------------------------------------------------------------- Tippen

/// Wer gerade tippt bzw. aufnimmt: eingehende Blase mit drei hüpfenden Punkten am Ende des Verlaufs.
struct TypingRow: View {
    @Environment(AppModel.self) private var model
    let chat: String
    let avatars: Bool

    var body: some View {
        if let typing = model.typing[chat] {
            TypingBubble(recording: typing.contains(where: \.recording))
                .padding(.leading, avatars ? BubbleMetrics.gutter : 0)
                .padding(.horizontal, 10)
                .padding(.top, 6)
                .frame(maxWidth: .infinity, alignment: .leading)
                .transition(.opacity.combined(with: .scale(scale: 0.8, anchor: .bottomLeading)))
        }
    }
}

struct TypingBubble: View {
    @Environment(\.accessibilityReduceMotion) private var still
    /// Nimmt eine Sprachnachricht auf: vor den Punkten das pulsierende rote Mikro.
    var recording = false

    var body: some View {
        let look = MeshTheme.chat
        HStack(spacing: 8) {
            if recording { RecordingMic() }
            dots(look)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(look.bubbleIn, in: BubbleMetrics.shape(outgoing: false, first: true, last: true))
        .accessibilityElement()
        .accessibilityLabel(recording ? "nimmt Sprachnachricht auf" : "schreibt …")
        .accessibilityIdentifier("chat.typing")
    }

    private func dots(_ look: ChatLook) -> some View {
        TimelineView(.animation(minimumInterval: 1 / 30, paused: still)) { context in
            let t = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.2)
            HStack(spacing: 5) {
                ForEach(0..<3, id: \.self) { i in
                    let lift = max(0, 1 - abs(t - 0.2 - Double(i) * 0.15) / 0.2)
                    Circle().fill(look.metaIn).frame(width: 7, height: 7).opacity(0.45 + 0.55 * lift).offset(y: -4 * lift)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Schwebendes Datum, Pfeil

/// Datum der obersten Nachricht, solange gescrollt wird (danach blendet es aus). Liest den Zustand selbst: Der Verlauf darunter zeichnet
/// sich beim Scrollen nicht neu.
struct FloatingDate: View {
    let extras: ChatExtras

    var body: some View {
        if let day = extras.topDay, extras.scrolling, !extras.atBottom {
            Text(DayLabel.text(day))
                .font(.caption.weight(.medium))
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .glassSurface(Capsule())
                .padding(.top, 8)
                .transition(.opacity)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }
}

/// Pfeil nach unten mit der Zahl neuer Nachrichten, solange man weiter oben liest.
struct ScrollDownButton: View {
    let extras: ChatExtras
    let action: () -> Void

    var body: some View {
        let count = extras.newBelow
        ZStack {
            if !extras.atBottom {
                Button {
                    action()
                    extras.newBelow = 0
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.body.weight(.semibold))
                        .frame(width: 44, height: 44)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .glassSurface(Circle(), interactive: true)
                .overlay(alignment: .topTrailing) {
                    if count > 0 {
                        Text("\(count)")
                            .font(.caption2.bold())
                            .foregroundStyle(MeshTheme.chat.onUnreadBadge)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(MeshTheme.chat.unreadBadge, in: Capsule())
                            .offset(x: 4, y: -6)
                    }
                }
                .accessibilityLabel(count > 0 ? String(localized: "Nach unten, \(count) neue") : String(localized: "Nach unten"))
                .accessibilityIdentifier("chat.scrollDown")
                .padding(12)
                .transition(.scale.combined(with: .opacity))
            }
        }
        .animation(.snappy(duration: 0.2), value: extras.atBottom)
    }
}

// ---------------------------------------------------------------- Wischen

/// Nach rechts wischen = antworten, bei eigenen nach links = bearbeiten (Einstellungen → Chats), wie bei WhatsApp.
struct SwipeActions: ViewModifier {
    let reply: (() -> Void)?
    let edit: (() -> Void)?
    /// Bricht iOS die Geste ab (Scrollen, Menü), springt der Wert von selbst zurück – onEnded kommt dann nicht.
    @GestureState(resetTransaction: Transaction(animation: .spring(duration: 0.25))) private var offset: CGFloat = 0

    private static let reach: CGFloat = 60

    private func shift(_ g: DragGesture.Value) -> CGFloat? {
        guard abs(g.translation.width) > abs(g.translation.height) * 1.6, !ScrubArea.active else { return nil }
        let dx = g.translation.width
        if dx > 0, reply != nil { return min(dx, 80) }
        if dx < 0, edit != nil { return max(dx, -80) }
        return nil
    }

    func body(content: Content) -> some View {
        let armed = abs(offset) >= Self.reach
        content
            .offset(x: offset)
            .background(alignment: offset > 0 ? .leading : .trailing) {
                if abs(offset) > 12 {
                    Image(systemName: offset > 0 ? "arrowshape.turn.up.left.fill" : "pencil")
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(MeshTheme.chat.onDateChip)
                        .frame(width: 32, height: 32)
                        .background(MeshTheme.chat.dateChip, in: Circle())
                        .opacity(min(1, abs(offset) / Self.reach))
                        .scaleEffect(armed ? 1.1 : 0.9)
                        .padding(.horizontal, 10)
                }
            }
            .sensoryFeedback(trigger: armed) { _, now in now ? .impact(weight: .medium) : nil }
            .simultaneousGesture(
                DragGesture(minimumDistance: 24)
                    .updating($offset) { g, state, _ in if let dx = shift(g) { state = dx } }
                    .onEnded { g in
                        guard let dx = shift(g), abs(dx) >= Self.reach else { return }
                        if dx > 0 { reply?() } else { edit?() }
                    }
            )
    }
}

extension View {
    func swipeToReply(reply: (() -> Void)?, edit: (() -> Void)?) -> some View { modifier(SwipeActions(reply: reply, edit: edit)) }
}

// ---------------------------------------------------------------- Threads

/// Unter der Wurzel eines Threads (wie bei Element): Symbol, „3 Antworten“, Name und Vorschau der letzten Antwort, Zeit, Punkt
/// für Ungelesenes; Antippen öffnet den Thread.
struct ThreadSummaryRow: View {
    let summary: ThreadSummary
    let name: (ChatMessage) -> String
    let open: () -> Void

    var body: some View {
        let look = MeshTheme.chat
        Button(action: open) {
            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 6) {
                    Image(systemName: "bubble.left.and.text.bubble.right").font(.caption)
                    Text(ThreadTexts.replies(summary.replies)).font(.footnote.weight(.semibold))
                    if summary.unread > 0 {
                        Circle().frame(width: 8, height: 8)
                        Text("\(summary.unread) ungelesen").font(.caption)
                    }
                    Spacer(minLength: 8)
                    if let last = summary.last { Text(MessageText.time(last.receivedAt)).font(.caption2).foregroundStyle(look.metaIn) }
                }
                .foregroundStyle(look.unreadBadge)
                if let last = summary.last {
                    HStack(spacing: 6) {
                        AvatarView(key: last.outgoing ? AppModel.shared.myKey : last.sender ?? last.chat, name: name(last), size: 20)
                        Text(name(last)).font(.footnote.weight(.medium)).foregroundStyle(look.onBubble).layoutPriority(1)
                        Text(ChatText.plain(last.summaryText)).font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            .lineLimit(1)
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(look.dateChip, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .frame(minWidth: 200, maxWidth: 320, alignment: .leading)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint("Thread öffnen")
        .accessibilityIdentifier("thread.summary")
    }
}

enum ThreadTexts {
    static func replies(_ n: Int) -> String { n == 1 ? String(localized: "1 Antwort") : String(localized: "\(n) Antworten") }
}

// ---------------------------------------------------------------- Anrufe im Verlauf

/// Anruf im Verlauf als Kachel (CallContent der App): Richtung, „Verpasster Sprachanruf“ bzw. Dauer, rechts der Hörer –
/// Antippen ruft zurück (nach einem Videoanruf per Video). Nur in Einzelchats; sonst bleibt es beim Hinweis.
struct CallBubble: View {
    let message: ChatMessage
    let call: (status: CallStatus, video: Bool, durationSec: Int, group: Bool)

    /// Kontakte und Gruppen (Gruppe: dem laufenden Anruf beitreten, sonst „Gruppenanruf starten“ – CallController.callBack).
    private var canCallBack: Bool { !BroadcastRules.isListId(message.chat) }
    /// „Anna anrufen?“ – ein versehentlicher Tipp im Verlauf ruft niemanden an.
    @State private var confirm: Bool?

    private func callBack() {
        guard canCallBack else { return }
        guard message.chat.isNetChat else {
            // Gruppen fragen selbst, wen man anruft.
            if AppModel.shared.openGroup(message.chat) != nil { Task { await CallController.shared.callBack(message.chat, video: call.video) } } else { confirm = call.video }
            return
        }
        // Anruf aus einem anderen Netz: über die Bridge zurückrufen, sonst nur am Handy.
        Task {
            guard let m = AppModel.shared.messenger else { return }
            if await m.netCallable(message.chat) {
                confirm = call.video ? await m.netVideoCallable(message.chat) : false
            } else {
                let net = NetworksModel.shared.networkName(of: message.chat) ?? String(localized: "der App des Netzes")
                ChatManage.shared.show(String(localized: "Anrufe über \(net) gehen in diesem Chat nur am Handy."))
            }
        }
    }

    var body: some View {
        let missed = call.status == .missed || call.status == .declined || call.status == .failed
        let look = MeshTheme.chat
        let tone = missed && !message.outgoing ? look.missed : look.tickRead
        VStack(alignment: message.outgoing ? .trailing : .leading, spacing: 3) {
            Button(action: callBack) {
                HStack(spacing: 10) {
                    Image(systemName: missed && !message.outgoing ? "phone.arrow.down.left" : message.outgoing ? "phone.arrow.up.right" : "phone.arrow.down.left")
                        .foregroundStyle(tone)
                        .frame(width: 40, height: 40)
                        .background(Circle().fill(tone.opacity(0.16)))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(CallText.chat(message.text, outgoing: message.outgoing, withDuration: false)?.dropFirst(2).description ?? "").font(.subheadline.weight(.medium)).foregroundStyle(look.onBubble)
                        Text(call.durationSec > 0 ? CallText.duration(call.durationSec)
                             : message.chat.isNetChat ? NetText.via(NetworksModel.shared.networkName(of: message.chat) ?? String(localized: "das Netz"))
                             : canCallBack ? String(localized: "Tippen zum Zurückrufen") : String(localized: "Anruf"))
                            .font(.caption).foregroundStyle(look.metaIn)
                    }
                    Spacer(minLength: 8)
                    if canCallBack { Image(systemName: call.video ? "video" : "phone").foregroundStyle(look.tickRead) }
                }
                .padding(8)
                .frame(minWidth: 220, maxWidth: 300)
                .background(look.bubble(outgoing: message.outgoing), in: BubbleMetrics.shape(outgoing: message.outgoing, first: true, last: true))
            }
            .buttonStyle(.plain)
            .accessibilityHint(canCallBack ? String(localized: "Zurückrufen") : "")
            .accessibilityIdentifier("call.back")
            // Uhrzeit darunter wie bei jeder Nachricht; Häkchen gibt es bei Anrufen nicht.
            Text(Date(timeIntervalSince1970: Double(message.receivedAt) / 1000).clock)
                .font(.caption2).monospacedDigit().foregroundStyle(look.metaIn).padding(.horizontal, 4)
        }
        .frame(maxWidth: .infinity, alignment: message.outgoing ? .trailing : .leading)
        .alert("\(AppModel.shared.openContact?.displayName ?? AppModel.shared.name(of: message.chat)) anrufen?",
               isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { video in
            Button("Abbrechen", role: .cancel) {}
            Button("Anrufen") { Task { await CallController.shared.callBack(message.chat, video: video) } }
        } message: { video in
            Text(video ? "Videoanruf starten." : "Sprachanruf starten.")
        }
    }
}
