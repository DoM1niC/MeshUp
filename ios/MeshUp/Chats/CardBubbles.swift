import Contacts
import ContactsUI
import EventKit
import EventKitUI
import MeshUpCore
import SwiftUI
import UniformTypeIdentifiers

/// Gelesene Karten: vCard bzw. ICS wird einmal je Inhalt zerlegt, nicht bei jedem Zeichnen der Blase.
@MainActor
enum CardStore {
    final class Parsed {
        let contacts: [ContactShare.Card]
        let event: Cards.Event?
        init(_ card: MessageMedia.Card) {
            contacts = card.vcard.map(Cards.contacts) ?? []
            event = card.ics.flatMap(Cards.singleEvent)
        }
    }

    private static let cache: NSCache<NSString, Parsed> = {
        let c = NSCache<NSString, Parsed>()
        c.countLimit = 200
        return c
    }()

    static func parsed(_ card: MessageMedia.Card) -> Parsed {
        let key = (card.vcard ?? card.ics ?? "") as NSString
        if let hit = cache.object(forKey: key) { return hit }
        let p = Parsed(card)
        cache.setObject(p, forKey: key)
        return p
    }
}

/// Inhalt einer Karten-Nachricht (CardBubbles.kt der App): Visitenkarte(n) bzw. Termin; Antippen zeigt die Details.
struct CardBubble: View {
    @Environment(\.bubbleMedia) private var frame
    let message: ChatMessage
    let card: MessageMedia.Card
    @State private var details = false
    @State private var adding: CNContact?
    @State private var planning = false

    var body: some View {
        let parsed = CardStore.parsed(card)
        Group {
            if let first = parsed.contacts.first {
                contact(first, parsed.contacts)
            } else if let event = parsed.event {
                EventBubble(event: event, open: { details = true }, add: { planning = true })
            } else {
                VStack(alignment: .leading, spacing: 2) {
                    Text(message.summaryText).font(.subheadline.weight(.semibold)).lineLimit(2)
                    Text("Karte nicht verfügbar").font(.footnote).foregroundStyle(MeshTheme.chat.metaIn)
                }
                .padding(.horizontal, BubbleMetrics.textX).padding(.vertical, BubbleMetrics.textY)
            }
        }
        .frame(width: min(276, frame.full))
        .sheet(isPresented: $details) {
            if let event = parsed.event { EventDetailsSheet(event: event, card: card) } else { ContactDetailsSheet(cards: parsed.contacts, card: card) }
        }
        .sheet(item: Binding(get: { adding.map(IdentifiedContact.init) }, set: { adding = $0?.contact })) { NewContactScreen(contact: $0.contact) }
        .sheet(isPresented: $planning) { if let event = parsed.event { EventEditScreen(event: event).ignoresSafeArea() } }
    }

    private func contact(_ first: ContactShare.Card, _ all: [ContactShare.Card]) -> some View {
        let look = MeshTheme.chat
        let single = all.count == 1
        return VStack(spacing: 0) {
            Button { details = true } label: {
                HStack(spacing: 12) {
                    if single {
                        CardAvatar(card: first, size: 48)
                    } else {
                        HStack(spacing: -22) {
                            ForEach(Array(all.prefix(3).enumerated()), id: \.offset) { i, c in
                                CardAvatar(card: c, size: 40)
                                    .overlay(Circle().stroke(message.outgoing ? look.bubbleOut : look.bubbleIn, lineWidth: 2))
                                    .zIndex(Double(i))
                            }
                        }
                    }
                    VStack(alignment: .leading, spacing: 1) {
                        Text(single ? first.formattedName : Cards.label(contact: true, Cards.contactSummary(all)))
                            .font(.callout.weight(.semibold)).foregroundStyle(look.onBubble).lineLimit(2)
                        if single {
                            let work = [first.company, first.title].compactMap { $0 }.joined(separator: " · ")
                            if !work.isEmpty { Text(work).font(.footnote).foregroundStyle(look.metaIn).lineLimit(1) }
                            if let primary = first.primary { Text(primary).font(.subheadline).foregroundStyle(look.onBubble).lineLimit(1) }
                            if first.moreCount > 0 { Text("+\(first.moreCount) weitere").font(.caption).foregroundStyle(look.metaIn) }
                        } else {
                            Text(all.dropFirst().map(\.formattedName).joined(separator: ", ")).font(.footnote).foregroundStyle(look.metaIn).lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 10).padding(.vertical, 8)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .multilineTextAlignment(.leading)
            if !single {
                CardButton(title: String(localized: "Alle ansehen")) { details = true }
            } else if !message.outgoing {
                CardButton(title: String(localized: "Zu Kontakten hinzufügen")) { adding = ContactCards.contact(first) }
            }
        }
    }
}

/// Knopf unten in der Karte, durch eine Linie abgesetzt.
private struct CardButton: View {
    let title: String
    let action: () -> Void

    var body: some View {
        let look = MeshTheme.chat
        VStack(spacing: 0) {
            Rectangle().fill(look.metaIn.opacity(0.22)).frame(height: 0.5)
            Button(action: action) {
                Text(title).font(.subheadline.weight(.medium)).foregroundStyle(look.tickRead).lineLimit(1).minimumScaleFactor(0.8)
                    .frame(maxWidth: .infinity).padding(.vertical, 10).padding(.horizontal, 8)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }
}

/// Rundes Kontaktfoto aus der vCard, sonst Initialen wie bei den eigenen Kontakten.
struct CardAvatar: View {
    let card: ContactShare.Card
    let size: CGFloat
    @State private var photo: UIImage?

    var body: some View {
        Group {
            if let photo {
                Image(uiImage: photo).resizable().scaledToFill().frame(width: size, height: size).clipShape(Circle())
            } else {
                AvatarView(key: "card:" + card.formattedName, name: card.formattedName, size: size)
            }
        }
        .accessibilityHidden(true)
        .task(id: card.photo) {
            guard let data = card.photo else { photo = nil; return }
            // Verkleinert: Ein paar KB PNG können dekodiert über 100 MB groß sein.
            let pixel = size * UIScreen.main.scale
            photo = await Task.detached { ChatImages.decode(data, pixel: pixel) }.value
        }
    }
}

// ---------------------------------------------------------------- Termin

private struct EventBubble: View {
    let event: Cards.Event
    let open: () -> Void
    let add: () -> Void

    var body: some View {
        let look = MeshTheme.chat
        let format = EventFormat()
        VStack(spacing: 0) {
            Button(action: open) {
                HStack(alignment: .top, spacing: 12) {
                    CalendarTile(tile: format.tile(event), width: 54)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(EventTexts.title(event.title)).font(.callout.weight(.semibold)).foregroundStyle(look.onBubble).lineLimit(2)
                        Text(EventTexts.when(event, format)).font(.footnote).foregroundStyle(look.onBubble).fixedSize(horizontal: false, vertical: true)
                        if let (times, place) = format.zoneHint(event) { small("globe", String(localized: "\(times) in \(place)")) }
                        if let l = event.location { small("mappin.and.ellipse", l) }
                        if let r = event.rrule { small("repeat", Cards.repeatText(r)) }
                        if let d = event.description { Text(d).font(.footnote).foregroundStyle(look.metaIn).lineLimit(2) }
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 10).padding(.vertical, 8)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .multilineTextAlignment(.leading)
            CardButton(title: String(localized: "Zum Kalender hinzufügen"), action: add)
        }
    }

    private func small(_ icon: String, _ text: String) -> some View {
        HStack(spacing: 4) {
            Image(systemName: icon).font(.caption2).accessibilityHidden(true)
            Text(text).font(.footnote).lineLimit(1)
        }
        .foregroundStyle(MeshTheme.chat.metaIn)
    }
}

/// Kalenderblatt: Monat im roten Kopf, groß der Tag, darunter der Wochentag.
struct CalendarTile: View {
    let tile: EventFormat.Tile
    let width: CGFloat

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        VStack(spacing: 0) {
            Text(tile.month).font(.caption2.bold()).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.7)
                .frame(maxWidth: .infinity).padding(.vertical, 2.5).background(Color(red: 0.9, green: 0.28, blue: 0.3))
            Text(tile.day).font(.title2.bold()).foregroundStyle(Color.primary)
            Text(tile.weekday).font(.caption2).foregroundStyle(.secondary).lineLimit(1).padding(.bottom, 4)
        }
        .dynamicTypeSize(...DynamicTypeSize.large)
        .frame(width: width)
        .background(Color(.systemBackground))
        .clipShape(shape)
        .overlay(shape.stroke(Color.primary.opacity(0.12), lineWidth: 0.5))
        .accessibilityHidden(true)
    }
}

// ---------------------------------------------------------------- Details

/// Alles aus den Visitenkarten, dazu „Zu Kontakten hinzufügen“, „In MeshUp schreiben“ und „Als .vcf speichern“.
struct ContactDetailsSheet: View {
    @Environment(\.dismiss) private var dismiss
    let cards: [ContactShare.Card]
    let card: MessageMedia.Card
    @State private var adding: CNContact?

    var body: some View {
        NavigationStack {
            List {
                ForEach(Array(cards.enumerated()), id: \.offset) { _, c in ContactDetails(card: c) { adding = ContactCards.contact(c) } }
                Section { SaveCardButton(card: card, title: String(localized: "Als .vcf speichern")) }
            }
            .navigationTitle(cards.count == 1 ? String(localized: "Kontakt") : String(localized: "\(cards.count) Kontakte"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .sheet(item: Binding(get: { adding.map(IdentifiedContact.init) }, set: { adding = $0?.contact })) { NewContactScreen(contact: $0.contact) }
    }
}

private struct ContactDetails: View {
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    let card: ContactShare.Card
    let add: () -> Void

    var body: some View {
        Section {
            HStack(spacing: 14) {
                CardAvatar(card: card, size: 56)
                VStack(alignment: .leading, spacing: 2) {
                    Text(card.formattedName).font(.title3.bold()).lineLimit(3)
                    let work = [card.title, card.company].compactMap { $0 }.joined(separator: " · ")
                    if !work.isEmpty { Text(work).font(.subheadline).foregroundStyle(.secondary) }
                }
            }
            .padding(.vertical, 4)
            ForEach(Array(card.phones.enumerated()), id: \.offset) { _, f in
                HStack {
                    field(f.value, Cards.phoneLabel(f), "phone") { open("tel", f.value) }
                    Button { open("sms", f.value) } label: { Image(systemName: "message.fill") }
                        .buttonStyle(.borderless).accessibilityLabel("SMS schreiben")
                }
            }
            ForEach(Array(card.emails.enumerated()), id: \.offset) { _, f in
                field(f.value, ContactCards.emailLabel(f), "envelope") {
                    var c = URLComponents()
                    c.scheme = "mailto"
                    c.path = f.value
                    if let url = c.url { openURL(url) }
                }
            }
            ForEach(Array(card.addresses.enumerated()), id: \.offset) { _, a in
                field(a.lines.joined(separator: "\n"), ContactCards.addressLabel(a), "mappin.and.ellipse", copy: a.oneLine) { CardLinks.map(a.oneLine).map { openURL($0) } }
            }
            ForEach(Array(card.urls.enumerated()), id: \.offset) { _, f in
                field(f.value, ContactCards.urlLabel(f), "link", action: CardLinks.web(f.value).map { url in { openURL(url) } })
            }
            if card.title == nil, card.phones.isEmpty, card.emails.isEmpty, let company = card.company {
                field(company, String(localized: "Firma"), "building.2")
            }
            if let b = card.birthday { field(ContactCards.birthdayText(b), String(localized: "Geburtstag"), "gift") }
            if let n = card.note { field(n, String(localized: "Notiz"), "note.text") }
            Button(action: add) { Label("Zu Kontakten hinzufügen", systemImage: "person.crop.circle.badge.plus") }
                // Bei MeshUp? Dann darunter „In MeshUp schreiben“ (Chats/CardLookupViews.swift).
                .modifier(CardMeshUpRow(card: card) { dismiss() })
        }
    }

    private func open(_ scheme: String, _ number: String) {
        let digits = number.filter { $0.isASCII && ($0.isNumber || "+*#,;".contains($0)) }
        guard !digits.isEmpty, let safe = digits.addingPercentEncoding(withAllowedCharacters: CharacterSet(charactersIn: "+*0123456789,;")),
              let url = URL(string: "\(scheme):\(safe)") else { return }
        openURL(url)
    }

    @ViewBuilder
    private func field(_ value: String, _ label: String, _ icon: String, copy: String? = nil, action: (() -> Void)? = nil) -> some View {
        let row = HStack(spacing: 14) {
            Image(systemName: icon).foregroundStyle(.secondary).frame(width: 24).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(value).foregroundStyle(action == nil ? AnyShapeStyle(.primary) : AnyShapeStyle(.tint))
                Text(label).font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
        Group {
            if let action { Button(action: action) { row }.buttonStyle(.borderless) } else { row }
        }
        .contextMenu {
            Button {
                UIPasteboard.general.string = copy ?? value
                ChatManage.shared.show(String(localized: "Kopiert"))
            } label: { Label("Kopieren", systemImage: "doc.on.doc") }
        }
    }
}

/// Alles aus dem Termin, dazu „Zum Kalender hinzufügen“ und „Als .ics speichern“.
struct EventDetailsSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    let event: Cards.Event
    let card: MessageMedia.Card
    @State private var planning = false

    var body: some View {
        let format = EventFormat()
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 14) {
                        CalendarTile(tile: format.tile(event), width: 64)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(EventTexts.title(event.title)).font(.title3.bold())
                            Text(EventTexts.when(event, format, long: true)).font(.subheadline)
                        }
                    }
                    .padding(.vertical, 4)
                    if let (times, place) = format.zoneHint(event) { Label(String(localized: "\(times) in \(place)"), systemImage: "globe") }
                    if let l = event.location {
                        Button { if let url = CardLinks.map(l) { openURL(url) } } label: { Label(l, systemImage: "mappin.and.ellipse") }
                    }
                    if let r = event.rrule { Label(Cards.repeatText(r), systemImage: "repeat") }
                    if let u = event.url {
                        if let url = CardLinks.web(u) { Button { openURL(url) } label: { Label(u, systemImage: "link").lineLimit(2) } } else { Label(u, systemImage: "link") }
                    }
                    if let d = event.description { Text(d).textSelection(.enabled) }
                }
                Section {
                    Button { planning = true } label: { Label("Zum Kalender hinzufügen", systemImage: "calendar.badge.plus") }
                    SaveCardButton(card: card, title: String(localized: "Als .ics speichern"))
                }
            }
            .navigationTitle("Termin")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .sheet(isPresented: $planning) { EventEditScreen(event: event).ignoresSafeArea() }
    }
}

/// Karte als .vcf bzw. .ics in „Dateien“ sichern.
private struct SaveCardButton: View {
    let card: MessageMedia.Card
    let title: String
    @State private var exporting = false

    var body: some View {
        let contact = card.vcard != nil
        Button { exporting = true } label: { Label(title, systemImage: "square.and.arrow.down") }
            .fileExporter(isPresented: $exporting, document: CardDocument(text: card.vcard ?? card.ics ?? ""), contentType: contact ? .vCard : .calendarEvent,
                          defaultFilename: name) { result in
                if case .success = result { ChatManage.shared.show(String(localized: "Gespeichert")) }
            }
    }

    private var name: String {
        let parsed = CardStore.parsed(card)
        let raw = parsed.event.map { EventTexts.title($0.title) } ?? (parsed.contacts.count == 1 ? parsed.contacts[0].formattedName : String(localized: "Kontakte"))
        let clean = raw.components(separatedBy: CharacterSet(charactersIn: "/\\:*?\"<>|").union(.newlines)).joined(separator: " ").trimmingCharacters(in: .whitespaces)
        return String((clean.isEmpty ? "MeshUp" : clean).prefix(80))
    }
}

struct CardDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.vCard, .calendarEvent]
    let text: String

    init(text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws { text = configuration.file.regularFileContents.map { String(decoding: $0, as: UTF8.self) } ?? "" }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: Data(text.utf8)) }
}

/// Aus fremden Karten nur Webadressen und Karten-Suchen öffnen, nie andere Schemata.
enum CardLinks {
    static func web(_ raw: String) -> URL? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: s.contains("://") ? s : "https://" + s), let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
              url.host()?.isEmpty == false else { return nil }
        return url
    }

    static func map(_ place: String) -> URL? {
        var c = URLComponents(string: "https://maps.apple.com/")
        c?.queryItems = [URLQueryItem(name: "q", value: place)]
        return c?.url
    }
}

// ---------------------------------------------------------------- Kontakte und Kalender des Systems

struct IdentifiedContact: Identifiable {
    let contact: CNContact
    var id: String { contact.identifier }
}

/// Kontakt aus der Karte zeigen – „Neuer Kontakt“ bzw. „Zu Kontakt hinzufügen“ bietet das System selbst an.
struct NewContactScreen: UIViewControllerRepresentable {
    let contact: CNContact

    func makeUIViewController(context: Context) -> UINavigationController {
        let vc = CNContactViewController(forUnknownContact: contact)
        vc.contactStore = CNContactStore()
        vc.allowsActions = true
        let dismiss = context.environment.dismiss
        vc.navigationItem.leftBarButtonItem = UIBarButtonItem(systemItem: .close, primaryAction: UIAction { _ in dismiss() })
        return UINavigationController(rootViewController: vc)
    }

    func updateUIViewController(_ controller: UINavigationController, context: Context) {}
}

/// Termin in den Kalender übernehmen: Bearbeiten-Ansicht des Systems (braucht seit iOS 17 keinen Kalenderzugriff).
struct EventEditScreen: UIViewControllerRepresentable {
    let event: Cards.Event

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let store = EKEventStore()
        let vc = EKEventEditViewController()
        vc.eventStore = store
        vc.event = CalendarImport.event(event, store: store)
        vc.editViewDelegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ controller: EKEventEditViewController, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, @preconcurrency EKEventEditViewDelegate {
        func eventEditViewController(_ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction) {
            controller.dismiss(animated: true)
        }
    }
}

/// Termin aus einer Karte für EventKit (CardIntents.insertEvent der App): Zeitzone, Wiederholung und Link gehen mit.
enum CalendarImport {
    static func event(_ event: Cards.Event, store: EKEventStore) -> EKEvent {
        let e = EKEvent(eventStore: store)
        e.title = event.title
        if let start = event.start {
            let end = event.effectiveEnd ?? start
            if event.allDay {
                // Ganztägig steht als Mitternacht UTC da (Ende ausschließlich), EventKit will Tage in der eigenen Zone (Ende einschließlich).
                let first = localDay(start)
                e.isAllDay = true
                e.startDate = first
                e.endDate = max(first, localDay(end.addingTimeInterval(-86_400)))
            } else {
                e.startDate = start
                e.endDate = max(start, end)
                e.timeZone = event.floating ? nil : event.timeZone
            }
        }
        e.location = event.location
        e.notes = event.description
        e.url = event.url.flatMap(CardLinks.web)
        if let r = event.rrule.flatMap({ rule($0, allDay: event.allDay) }) { e.addRecurrenceRule(r) }
        return e
    }

    private static func localDay(_ utc: Date) -> Date {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = .gmt
        let day = c.dateComponents([.year, .month, .day], from: utc)
        c.timeZone = .current
        return c.date(from: day) ?? utc
    }

    /// RRULE → EKRecurrenceRule; unbekannte Teile (etwa BYHOUR) → nil, dann ein einzelner Termin statt einer falschen Serie.
    static func rule(_ rrule: String, allDay: Bool) -> EKRecurrenceRule? {
        var parts = [String: String]()
        for p in rrule.uppercased().split(separator: ";") {
            let kv = p.split(separator: "=", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
            if kv.count == 2 { parts[kv[0]] = kv[1] }
        }
        let known: Set = ["FREQ", "INTERVAL", "BYDAY", "BYMONTHDAY", "BYMONTH", "BYWEEKNO", "BYYEARDAY", "BYSETPOS", "WKST", "COUNT", "UNTIL"]
        guard Set(parts.keys).isSubset(of: known) else { return nil }
        let frequency: EKRecurrenceFrequency
        switch parts["FREQ"] {
        case "DAILY": frequency = .daily
        case "WEEKLY": frequency = .weekly
        case "MONTHLY": frequency = .monthly
        case "YEARLY": frequency = .yearly
        default: return nil
        }
        func numbers(_ key: String) -> [NSNumber]? {
            let n = (parts[key] ?? "").split(separator: ",").compactMap { Int($0) }.filter { $0 != 0 }.map { NSNumber(value: $0) }
            return n.isEmpty ? nil : n
        }
        let days = (parts["BYDAY"] ?? "").split(separator: ",").compactMap { code -> EKRecurrenceDayOfWeek? in
            guard let i = CalendarShare.dayCodes.firstIndex(of: String(code.suffix(2))), let day = EKWeekday(rawValue: i + 1) else { return nil }
            let week = Int(code.dropLast(2)) ?? 0
            // Wochennummern gelten nur monatlich und jährlich, sonst wirft EventKit eine Ausnahme.
            return week != 0 && (frequency == .monthly || frequency == .yearly) && abs(week) <= 53 ? EKRecurrenceDayOfWeek(day, weekNumber: week) : EKRecurrenceDayOfWeek(day)
        }
        var end: EKRecurrenceEnd?
        if let count = parts["COUNT"].flatMap({ Int($0) }), count > 0 {
            end = EKRecurrenceEnd(occurrenceCount: count)
        } else if let raw = parts["UNTIL"], let until = until(raw) {
            end = EKRecurrenceEnd(end: until)
        }
        return EKRecurrenceRule(recurrenceWith: frequency, interval: max(1, Int(parts["INTERVAL"] ?? "") ?? 1), daysOfTheWeek: frequency == .daily || days.isEmpty ? nil : days,
                                daysOfTheMonth: frequency == .monthly ? numbers("BYMONTHDAY") : nil, monthsOfTheYear: frequency == .yearly ? numbers("BYMONTH") : nil,
                                weeksOfTheYear: frequency == .yearly ? numbers("BYWEEKNO") : nil, daysOfTheYear: frequency == .yearly ? numbers("BYYEARDAY") : nil,
                                setPositions: days.isEmpty && numbers("BYMONTHDAY") == nil ? nil : numbers("BYSETPOS"), end: end)
    }

    private static func until(_ raw: String) -> Date? {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = raw.hasSuffix("Z") ? .gmt : .current
        // Nur ein Datum: Dieser Tag gehört noch dazu.
        if raw.count == 8 { f.dateFormat = "yyyyMMdd"; return f.date(from: raw)?.addingTimeInterval(86_399) }
        f.dateFormat = raw.hasSuffix("Z") ? "yyyyMMdd'T'HHmmss'Z'" : "yyyyMMdd'T'HHmmss"
        return f.date(from: raw)
    }
}
