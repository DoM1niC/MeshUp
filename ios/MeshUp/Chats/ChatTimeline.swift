import MeshUpCore
import SwiftUI

/// Verlauf eines Chats wie in der App (ChatItems.kt, FloatingDate.kt): Datums-Chips zwischen den Tagen, der Ungelesen-Trenner
/// beim Öffnen, Thread-Antworten nur im Thread (unter der Wurzel eine Zusammenfassung), beim Scrollen schwebt oben das Datum
/// der obersten Nachricht, unten ein Pfeil, der die neuen zählt.
enum TimelineItem: Identifiable {
    case day(Date)
    case unread(Int)
    case message(ChatMessage)

    var id: String {
        switch self {
        case .day(let d): return "day-\(Int(d.timeIntervalSince1970))"
        case .unread: return "unread"
        case .message(let m): return m.id
        }
    }

    /// Einträge der Haupt-Timeline bzw. eines Threads ([thread]: nur dessen Antworten). [unread]: so viele eingehende waren beim
    /// Öffnen ungelesen (Trenner davor).
    static func build(_ messages: [ChatMessage], unread: Int, thread: String? = nil) -> [TimelineItem] {
        let calendar = Calendar.current
        let shown = messages.filter { m in
            if let thread { return m.thread == thread && m.id != thread }
            return m.thread == nil || m.thread == m.id
        }
        var unreadFrom: String?
        if unread > 0 {
            let incoming = shown.filter { !$0.outgoing && $0.kind != .system }
            if incoming.count >= unread { unreadFrom = incoming[incoming.count - unread].id } else { unreadFrom = incoming.first?.id }
        }
        var out = [TimelineItem]()
        var lastDay: Date?
        for m in shown {
            let day = calendar.startOfDay(for: Date(timeIntervalSince1970: Double(m.receivedAt) / 1000))
            if day != lastDay {
                out.append(.day(day))
                lastDay = day
            }
            if m.id == unreadFrom { out.append(.unread(unread)) }
            out.append(.message(m))
        }
        return out
    }

    /// „Heute“, „Gestern“, Wochentag in dieser Woche, sonst das Datum (wie der Datums-Chip der App).
    static func label(_ day: Date) -> String {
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
    let day: Date

    var body: some View {
        Text(TimelineItem.label(day))
            .font(.caption.weight(.medium))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(Capsule().fill(.regularMaterial))
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity)
            .accessibilityAddTraits(.isHeader)
    }
}

struct UnreadSeparator: View {
    let count: Int

    var body: some View {
        Text(count == 1 ? String(localized: "1 ungelesene Nachricht") : String(localized: "\(count) ungelesene Nachrichten"))
            .font(.caption.weight(.semibold))
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 5)
            .background(Color(.secondarySystemGroupedBackground).opacity(0.85))
            .padding(.vertical, 6)
    }
}

// ---------------------------------------------------------------- Schwebendes Datum

/// Oberste sichtbare Nachricht (Lage und Tag) – über alle Zeilen zusammengefasst.
struct TopRowKey: PreferenceKey {
    static let defaultValue: TopRow? = nil
    static func reduce(value: inout TopRow?, nextValue: () -> TopRow?) {
        guard let next = nextValue() else { return }
        if let v = value, v.minY <= next.minY { return }
        value = next
    }
}

struct TopRow: Equatable {
    let minY: CGFloat
    let day: Date
}

extension View {
    /// Meldet Lage und Tag einer Zeile im Verlauf (für das schwebende Datum); nur sichtbare Zeilen zählen.
    func timelineRow(_ m: ChatMessage) -> some View {
        background(GeometryReader { proxy in
            let frame = proxy.frame(in: .named("timeline"))
            Color.clear.preference(key: TopRowKey.self, value: frame.maxY > 0
                ? TopRow(minY: frame.minY, day: Calendar.current.startOfDay(for: Date(timeIntervalSince1970: Double(m.receivedAt) / 1000)))
                : nil)
        })
    }
}

/// Datum der obersten Nachricht, solange gescrollt wird (danach blendet es aus).
struct FloatingDate: View {
    let day: Date?
    let visible: Bool

    var body: some View {
        if let day, visible {
            Text(TimelineItem.label(day))
                .font(.caption.weight(.medium))
                .foregroundStyle(.secondary)
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(Capsule().fill(.regularMaterial))
                .padding(.top, 6)
                .transition(.opacity)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }
}

/// Pfeil nach unten mit der Zahl neuer Nachrichten, solange man weiter oben liest.
struct ScrollDownButton: View {
    let count: Int
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "chevron.down")
                .font(.body.weight(.semibold))
                .frame(width: 40, height: 40)
                .background(Circle().fill(.regularMaterial).shadow(radius: 2))
                .overlay(alignment: .topTrailing) {
                    if count > 0 {
                        Text("\(count)")
                            .font(.caption2.bold())
                            .foregroundStyle(.white)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Capsule().fill(.tint))
                            .offset(x: 6, y: -6)
                    }
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(count > 0 ? String(localized: "Nach unten, \(count) neue") : String(localized: "Nach unten"))
        .accessibilityIdentifier("chat.scrollDown")
    }
}

// ---------------------------------------------------------------- Wischen

/// Nach rechts wischen = antworten, bei eigenen nach links = bearbeiten (Einstellungen → Chats), wie bei WhatsApp.
struct SwipeActions: ViewModifier {
    let reply: (() -> Void)?
    let edit: (() -> Void)?
    @State private var offset: CGFloat = 0
    @State private var fired = false

    func body(content: Content) -> some View {
        content
            .offset(x: offset)
            .background(alignment: offset > 0 ? .leading : .trailing) {
                if abs(offset) > 12 {
                    Image(systemName: offset > 0 ? "arrowshape.turn.up.left.fill" : "pencil")
                        .foregroundStyle(.secondary)
                        .opacity(min(1, abs(offset) / 60))
                        .padding(.horizontal, 8)
                }
            }
            .simultaneousGesture(
                DragGesture(minimumDistance: 24)
                    .onChanged { g in
                        guard abs(g.translation.width) > abs(g.translation.height) * 1.6 else { return }
                        let dx = g.translation.width
                        if dx > 0, reply != nil { offset = min(dx, 80) } else if dx < 0, edit != nil { offset = max(dx, -80) }
                        if abs(offset) >= 60 && !fired {
                            fired = true
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        }
                    }
                    .onEnded { _ in
                        if fired { if offset > 0 { reply?() } else { edit?() } }
                        fired = false
                        withAnimation(.spring(duration: 0.25)) { offset = 0 }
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
        Button(action: open) {
            HStack(spacing: 8) {
                Image(systemName: "bubble.left.and.text.bubble.right").foregroundStyle(.tint)
                VStack(alignment: .leading, spacing: 1) {
                    Text(summary.replies == 1 ? String(localized: "1 Antwort") : String(localized: "\(summary.replies) Antworten"))
                        .font(.caption.bold()).foregroundStyle(.tint)
                    if let last = summary.last {
                        Text("\(name(last)): \(ChatText.plain(last.summaryText))").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                Spacer(minLength: 4)
                if let last = summary.last { Text(MessageText.time(last.receivedAt)).font(.caption2).foregroundStyle(.secondary) }
                if summary.unread > 0 { Circle().fill(.tint).frame(width: 8, height: 8) }
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 12))
            .frame(maxWidth: 320, alignment: .leading)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("thread.summary")
    }
}

// ---------------------------------------------------------------- Anrufe im Verlauf

/// Anruf im Verlauf als Kachel (CallContent der App): Richtung, „Verpasster Sprachanruf“ bzw. Dauer, rechts der Hörer –
/// Antippen ruft zurück (nach einem Videoanruf per Video). Nur in Einzelchats; sonst bleibt es beim Hinweis.
struct CallBubble: View {
    let message: ChatMessage
    let call: (status: CallStatus, video: Bool, durationSec: Int, group: Bool)

    /// Kontakte und Gruppen (Gruppe: dem laufenden Anruf beitreten, sonst „Gruppenanruf starten“ – CallController.callBack).
    private var canCallBack: Bool {
        !message.chat.isNetChat && !BroadcastRules.isListId(message.chat)
    }

    var body: some View {
        let missed = call.status == .missed || call.status == .declined || call.status == .failed
        let tone: Color = missed && !message.outgoing ? .red : .accentColor
        HStack {
            if message.outgoing { Spacer(minLength: 48) }
            Button {
                guard canCallBack else { return }
                Task { await CallController.shared.callBack(message.chat, video: call.video) }
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: missed && !message.outgoing ? "phone.arrow.down.left" : message.outgoing ? "phone.arrow.up.right" : "phone.arrow.down.left")
                        .foregroundStyle(tone)
                        .frame(width: 40, height: 40)
                        .background(Circle().fill(tone.opacity(0.16)))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(CallText.chat(message.text, outgoing: message.outgoing)?.dropFirst(2).description ?? "").font(.subheadline.weight(.medium))
                        Text(call.durationSec > 0 ? CallText.duration(call.durationSec)
                             : canCallBack ? String(localized: "Tippen zum Zurückrufen") : Date(timeIntervalSince1970: Double(message.sentAt) / 1000).formatted(date: .omitted, time: .shortened))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 8)
                    if canCallBack { Image(systemName: call.video ? "video" : "phone").foregroundStyle(.tint) }
                }
                .padding(8)
                .frame(minWidth: 220)
                .background(RoundedRectangle(cornerRadius: 14).fill(Color(.secondarySystemGroupedBackground)))
            }
            .buttonStyle(.plain)
            .accessibilityHint(canCallBack ? String(localized: "Zurückrufen") : "")
            .accessibilityIdentifier("call.back")
            if !message.outgoing { Spacer(minLength: 48) }
        }
    }
}
