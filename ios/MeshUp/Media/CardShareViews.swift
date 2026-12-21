import Contacts
import EventKit
import MeshUpCore
import SwiftUI
import UIKit

// ---------------------------------------------------------------- Kontakte: Felder wählen

/// Kontakte aus der Auswahl des Systems als Karten wie DeviceContacts.load der App: alles, was sich teilen lässt (ohne Notizen –
/// die sind privat), Foto als 128-px-Quadrat (CardPhotos.shrink), doppelte Nummern, Adressen und Webseiten nur einmal.
enum ContactCards {
    static func card(_ c: CNContact) -> ContactShare.Card? {
        func has(_ key: String) -> Bool { c.isKeyAvailable(key) }
        let name: ContactShare.Name? = has(CNContactFamilyNameKey) && has(CNContactGivenNameKey) ? {
            let n = ContactShare.Name(family: c.familyName.trimmed, given: c.givenName.trimmed,
                                      additional: has(CNContactMiddleNameKey) ? c.middleName.trimmed : "",
                                      prefix: has(CNContactNamePrefixKey) ? c.namePrefix.trimmed : "",
                                      suffix: has(CNContactNameSuffixKey) ? c.nameSuffix.trimmed : "")
            return [n.prefix, n.given, n.additional, n.family, n.suffix].allSatisfy(\.isEmpty) ? nil : n
        }() : nil
        let organization = has(CNContactOrganizationNameKey) ? c.organizationName.trimmed.orNil : nil
        var phones = [ContactShare.Field]()
        if has(CNContactPhoneNumbersKey) {
            for p in c.phoneNumbers {
                let value = p.value.stringValue.trimmed
                guard !value.isEmpty else { continue }
                let (types, label) = phoneKind(p.label)
                phones.append(.init(value, types: types, label: label))
            }
        }
        var emails = [ContactShare.Field]()
        if has(CNContactEmailAddressesKey) {
            for e in c.emailAddresses {
                let value = (e.value as String).trimmed
                guard !value.isEmpty else { continue }
                let (types, label) = simpleKind(e.label)
                emails.append(.init(value, types: types, label: label))
            }
        }
        var addresses = [ContactShare.Address]()
        if has(CNContactPostalAddressesKey) {
            for a in c.postalAddresses {
                let (types, label) = simpleKind(a.label)
                let v = a.value
                addresses.append(.init(street: v.street.trimmed, locality: v.city.trimmed, region: v.state.trimmed, postalCode: v.postalCode.trimmed,
                                       country: v.country.trimmed, types: types, label: label))
            }
        }
        let urls = has(CNContactUrlAddressesKey) ? c.urlAddresses.map { ($0.value as String).trimmed }.filter { !$0.isEmpty } : []
        // Der Formatierer bricht ab, wenn ihm Felder fehlen – dann der Name aus den Teilen.
        let formatted = c.areKeysAvailable([CNContactFormatter.descriptorForRequiredKeys(for: .fullName)])
            ? CNContactFormatter.string(from: c, style: .fullName)?.trimmed.orNil : nil
        let display = formatted
            ?? name.map { [$0.prefix, $0.given, $0.additional, $0.family, $0.suffix].filter { !$0.isEmpty }.joined(separator: " ") }
            ?? organization ?? phones.first?.value ?? emails.first?.value
        guard let display else { return nil }
        var seenPhones = Set<String>()
        var seenMails = Set<String>()
        var seenUrls = Set<String>()
        return ContactShare.Card(
            formattedName: display, name: name, organization: organization,
            department: has(CNContactDepartmentNameKey) ? c.departmentName.trimmed.orNil : nil,
            title: has(CNContactJobTitleKey) ? c.jobTitle.trimmed.orNil : nil,
            phones: phones.filter { seenPhones.insert($0.value.filter { $0.isNumber || $0 == "+" }).inserted },
            emails: emails.filter { seenMails.insert($0.value.lowercased()).inserted },
            addresses: addresses.filter { !$0.isEmpty }.reduce(into: []) { if !$0.contains($1) { $0.append($1) } },
            urls: urls.filter { seenUrls.insert($0).inserted }.map { ContactShare.Field($0) },
            birthday: has(CNContactBirthdayKey) ? c.birthday.flatMap(birthday) : nil,
            photo: has(CNContactImageDataKey) ? c.imageData.flatMap(shrink) : nil)
    }

    /// Bezeichnung des Adressbuchs → Arten wie in der App; eigene Bezeichnungen bleiben Bezeichnung.
    private static func phoneKind(_ label: String?) -> (Set<String>, String?) {
        switch label {
        case CNLabelPhoneNumberMobile, CNLabelPhoneNumberiPhone: return (["cell"], nil)
        case CNLabelPhoneNumberMain: return (["main"], nil)
        case CNLabelPhoneNumberHomeFax: return (["home", "fax"], nil)
        case CNLabelPhoneNumberWorkFax: return (["work", "fax"], nil)
        case CNLabelPhoneNumberOtherFax: return (["fax"], nil)
        case CNLabelPhoneNumberPager: return (["pager"], nil)
        default: return simpleKind(label)
        }
    }

    private static func simpleKind(_ label: String?) -> (Set<String>, String?) {
        switch label {
        case nil, "": return ([], nil)
        case CNLabelHome: return (["home"], nil)
        case CNLabelWork: return (["work"], nil)
        case CNLabelOther: return (["other"], nil)
        case let l?:
            // Apples eingebaute Bezeichnungen („_$!<School>!$_“) lesbar, eigene so, wie sie sind.
            return ([], l.hasPrefix("_$!<") ? CNLabeledValue<NSString>.localizedString(forLabel: l) : l)
        }
    }

    /// „1990-05-17“, ohne Jahr „--05-17“.
    private static func birthday(_ d: DateComponents) -> String? {
        guard let month = d.month, let day = d.day, (1...12).contains(month), (1...31).contains(day) else { return nil }
        if let year = d.year, year > 0 { return String(format: "%04d-%02d-%02d", year, month, day) }
        return String(format: "--%02d-%02d", month, day)
    }

    /// Mittleres Quadrat, höchstens ContactShare.photoPx, JPEG mit Qualität 80 (CardPhotos.shrink).
    static func shrink(_ data: Data) -> Data? {
        guard let image = UIImage(data: data), image.size.width > 0, image.size.height > 0 else { return nil }
        let shortest = min(image.size.width * image.scale, image.size.height * image.scale)
        let side = min(CGFloat(ContactShare.photoPx), shortest)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let scale = side / min(image.size.width, image.size.height)
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        let rendered = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            image.draw(in: CGRect(x: (side - size.width) / 2, y: (side - size.height) / 2, width: size.width, height: size.height))
        }
        return rendered.jpegData(compressionQuality: 0.8)
    }

    // ---------------------------------------------------------------- Bezeichnungen (Cards.phoneLabel … der App)

    static func phoneLabel(_ f: ContactShare.Field) -> String {
        if let label = f.label { return label }
        let t = f.types
        if t.contains("fax") && t.contains("home") { return String(localized: "Fax privat") }
        if t.contains("fax") && t.contains("work") { return String(localized: "Fax geschäftlich") }
        if t.contains("fax") { return String(localized: "Fax") }
        if t.contains("cell") { return String(localized: "Mobil") }
        if t.contains("pager") { return String(localized: "Pager") }
        if t.contains("main") { return String(localized: "Hauptnummer") }
        return typed(t) ?? String(localized: "Telefon")
    }

    static func emailLabel(_ f: ContactShare.Field) -> String { f.label ?? typed(f.types) ?? String(localized: "E-Mail") }

    static func addressLabel(_ a: ContactShare.Address) -> String { a.label ?? typed(a.types) ?? String(localized: "Adresse") }

    static func urlLabel(_ f: ContactShare.Field) -> String { f.label ?? typed(f.types) ?? String(localized: "Website") }

    private static func typed(_ t: Set<String>) -> String? {
        if t.contains("work") { return String(localized: "Geschäftlich") }
        if t.contains("home") { return String(localized: "Privat") }
        if t.contains("other") { return String(localized: "Sonstige") }
        return nil
    }

    /// „17. Mai 1990“, ohne Jahr „17. Mai“ (birthdayText der App).
    static func birthdayText(_ raw: String) -> String {
        let parts = raw.split(separator: "-", omittingEmptySubsequences: true).compactMap { Int($0) }
        let noYear = raw.hasPrefix("--")
        guard parts.count == (noYear ? 2 : 3) else { return raw }
        var c = DateComponents()
        c.year = noYear ? 2000 : parts[0]
        c.month = parts[parts.count - 2]
        c.day = parts[parts.count - 1]
        guard let date = Calendar(identifier: .gregorian).date(from: c) else { return raw }
        return noYear ? date.formatted(.dateTime.day().month(.wide)) : date.formatted(date: .long, time: .omitted)
    }
}

private extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var orNil: String? { isEmpty ? nil : self }
}

/// Kontakte aus der Auswahl des Systems, bereit für die Vorschau.
struct ContactCardsPick: Identifiable {
    let id = UUID()
    let cards: [ContactShare.Card]
}

/// Gewählte Kontakte vor dem Senden (Vorschau von ShareContactsScreen): je Kontakt Foto, Nummern, E-Mail- und Postanschriften,
/// Firma samt Position, Webseiten und Geburtstag abwählbar.
struct ContactShareSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let cards: [ContactShare.Card]
    @State private var off: [Set<String>]
    @State private var tooLarge = false

    init(cards: [ContactShare.Card]) {
        self.cards = cards
        _off = State(initialValue: Array(repeating: [], count: cards.count))
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("Wähle ab, was du nicht teilen möchtest.").font(.subheadline).foregroundStyle(.secondary)
                }
                ForEach(Array(cards.enumerated()), id: \.offset) { index, c in
                    Section {
                        HStack(spacing: 14) {
                            avatar(c, index)
                            Text(c.formattedName).font(.headline)
                        }
                        if c.photo != nil { field(index, "photo", "photo", String(localized: "Foto"), nil) }
                        ForEach(Array(c.phones.enumerated()), id: \.offset) { i, f in field(index, "p\(i)", "phone", f.value, ContactCards.phoneLabel(f)) }
                        ForEach(Array(c.emails.enumerated()), id: \.offset) { i, f in field(index, "e\(i)", "envelope", f.value, ContactCards.emailLabel(f)) }
                        ForEach(Array(c.addresses.enumerated()), id: \.offset) { i, a in
                            field(index, "a\(i)", "mappin.and.ellipse", a.oneLine, ContactCards.addressLabel(a))
                        }
                        let company = [c.company, c.title].compactMap { $0 }.joined(separator: " · ")
                        if !company.isEmpty { field(index, "org", "building.2", company, String(localized: "Firma")) }
                        ForEach(Array(c.urls.enumerated()), id: \.offset) { i, f in field(index, "u\(i)", "link", f.value, ContactCards.urlLabel(f)) }
                        if let b = c.birthday { field(index, "bday", "gift", ContactCards.birthdayText(b), String(localized: "Geburtstag")) }
                    }
                }
            }
            .navigationTitle(cards.count == 1 ? "Kontakt senden" : "Kontakte senden")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") { send() }.accessibilityIdentifier("contacts.send")
                }
            }
            .alert("Zu groß für eine Nachricht – ohne Fotos oder mit weniger Kontakten versuchen", isPresented: $tooLarge) {
                Button("OK", role: .cancel) {}
            }
        }
    }

    @ViewBuilder
    private func avatar(_ c: ContactShare.Card, _ index: Int) -> some View {
        if let data = c.photo, !off[index].contains("photo"), let image = UIImage(data: data) {
            Image(uiImage: image).resizable().scaledToFill().frame(width: 48, height: 48).clipShape(Circle())
        } else {
            Circle().fill(Color.accentColor.opacity(0.2)).frame(width: 48, height: 48)
                .overlay(Text(String(c.formattedName.prefix(1)).uppercased()).font(.title3.bold()).foregroundStyle(Color.accentColor))
        }
    }

    private func field(_ index: Int, _ key: String, _ icon: String, _ value: String, _ label: String?) -> some View {
        let on = !off[index].contains(key)
        return Button {
            if on { off[index].insert(key) } else { off[index].remove(key) }
        } label: {
            HStack(spacing: 16) {
                Image(systemName: icon).foregroundStyle(.secondary).frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(value).lineLimit(3).foregroundStyle(.primary)
                    if let label { Text(label).font(.caption).foregroundStyle(.secondary) }
                }
                Spacer()
                Image(systemName: on ? "checkmark.circle.fill" : "circle").foregroundStyle(on ? Color.accentColor : .secondary).font(.title3)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("contacts.field.\(index).\(key)")
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func send() {
        let chosen = cards.enumerated().map { $1.filtered(off[$0]) }
        guard let text = ContactShare.prepare(chosen) else {
            tooLarge = true
            return
        }
        Task { await model.sendContacts(vcard: text) }
        dismiss()
    }
}

// ---------------------------------------------------------------- Termin aus dem Kalender

/// „Termin senden“ (ShareEventScreen der App): die kommenden Termine aus dem Kalender (ein Jahr), nach Tagen, mit Suche.
/// Antippen zeigt die Vorschau – bei wiederkehrenden mit „Wiederholung mitsenden“ –, Senden schickt ihn als Termin-Karte.
/// Nach dem Kalender fragt MeshUp erst hier; ohne Zugriff (oder ohne passenden Termin) lässt sich einer selbst eingeben.
struct EventPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var calendar = DeviceCalendar()
    @State private var query = ""
    @State private var chosen: EKEvent?
    @State private var manual = false

    var body: some View {
        NavigationStack {
            Group {
                switch calendar.access {
                case .granted: list
                case .unknown: ProgressView()
                case .ask, .blocked: permission
                }
            }
            .navigationTitle("Termin zum Senden")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(item: $chosen) { e in
                EventSharePreview(event: e, calendar: calendar) { dismiss() }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Button { manual = true } label: { Image(systemName: "square.and.pencil") }
                        .accessibilityLabel("Termin selbst eingeben")
                        .accessibilityIdentifier("event.manual")
                }
            }
            .sheet(isPresented: $manual) { EventComposer { dismiss() } }
        }
        .task { await calendar.start() }
    }

    private var list: some View {
        let all = calendar.events ?? []
        let q = query.trimmingCharacters(in: .whitespaces)
        let shown = q.isEmpty ? all : all.filter { e in
            [e.title, e.location, e.notes].compactMap { $0 }.contains { $0.localizedCaseInsensitiveContains(q) }
        }
        let days = Dictionary(grouping: shown) { Calendar.current.startOfDay(for: $0.startDate) }
        return List {
            if calendar.events == nil {
                HStack { Spacer(); ProgressView(); Spacer() }
            } else if shown.isEmpty {
                Text(all.isEmpty ? "Keine kommenden Termine" : "Keine Treffer").foregroundStyle(.secondary)
            }
            ForEach(days.keys.sorted(), id: \.self) { day in
                Section(Self.dayTitle(day)) {
                    ForEach(days[day] ?? [], id: \.self) { e in
                        Button { chosen = e } label: { EventRow(event: e).contentShape(Rectangle()) }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("event.row")
                    }
                }
            }
        }
        .searchable(text: $query, prompt: "Termine suchen")
    }

    private var permission: some View {
        VStack(spacing: 14) {
            Image(systemName: "calendar").font(.system(size: 48)).foregroundStyle(.secondary)
            Text("Zugriff auf deinen Kalender").font(.title3.bold()).multilineTextAlignment(.center)
            Text(calendar.access == .blocked
                 ? "Der Zugriff wurde abgelehnt. Du kannst ihn in den Einstellungen unter MeshUp → Kalender erlauben."
                 : "Damit du einen Termin senden kannst, braucht MeshUp Lesezugriff auf deinen Kalender. Er wird nur auf diesem Gerät gelesen – hochgeladen wird nichts.")
                .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            if calendar.access == .blocked {
                Button("Einstellungen öffnen") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                .buttonStyle(.borderedProminent)
            } else {
                Button("Zugriff erlauben") { Task { await calendar.request() } }.buttonStyle(.borderedProminent)
            }
            Button("Termin selbst eingeben") { manual = true }.padding(.top, 8)
        }
        .padding(32)
    }

    /// „Heute“, „Morgen“, sonst „Samstag, 10. Oktober“ (mit Jahr, wenn nicht dieses).
    static func dayTitle(_ day: Date) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(day) { return String(localized: "Heute") }
        if cal.isDateInTomorrow(day) { return String(localized: "Morgen") }
        let sameYear = cal.component(.year, from: day) == cal.component(.year, from: Date())
        return sameYear ? day.formatted(.dateTime.weekday(.wide).day().month(.wide)) : day.formatted(.dateTime.weekday(.wide).day().month(.wide).year())
    }
}

/// Zugriff auf den Kalender und die kommenden Termine (DeviceCalendar der App).
@MainActor @Observable
final class DeviceCalendar {
    enum Access { case unknown, ask, blocked, granted }

    let store = EKEventStore()
    var access = Access.unknown
    var events: [EKEvent]?

    /// Erlaubt → laden; noch nicht gefragt → gleich fragen (wie die App beim Öffnen); sonst der Hinweis.
    func start() async {
        switch EKEventStore.authorizationStatus(for: .event) {
        case .fullAccess:
            access = .granted
            load()
        case .notDetermined:
            await request()
        case .writeOnly:
            access = .ask
        default:
            access = .blocked
        }
    }

    func request() async {
        let granted = (try? await store.requestFullAccessToEvents()) ?? false
        access = granted ? .granted : .blocked
        if granted { load() }
    }

    /// Ab heute ein Jahr, nach Beginn, abgesagte nicht, höchstens 500 (upcoming der App).
    private func load() {
        let from = Calendar.current.startOfDay(for: Date())
        let predicate = store.predicateForEvents(withStart: from, end: from.addingTimeInterval(366 * 86_400), calendars: nil)
        events = Array(store.events(matching: predicate).filter { $0.status != .canceled }.sorted { $0.startDate < $1.startDate }.prefix(500))
    }

    /// Vorkommen der Serie ab diesem (samt diesem), bis zum Ende einer COUNT-Serie – in Fenstern von knapp vier Jahren, mehr
    /// erlaubt EventKit nicht.
    func remaining(_ e: EKEvent, rule: String, count: Int) -> Int? {
        guard let id = e.eventIdentifier, let start = e.startDate else { return nil }
        let end = start.addingTimeInterval(CalendarShare.countHorizon(rule))
        var from = start
        var n = 0
        while from < end && n < count {
            let to = min(end, from.addingTimeInterval(4 * 365 * 86_400))
            let found = store.events(matching: store.predicateForEvents(withStart: from, end: to, calendars: [e.calendar]))
            n += found.filter { $0.eventIdentifier == id && $0.startDate >= from && $0.startDate < to && $0.startDate >= start }.count
            from = to
        }
        return min(n, count)
    }

    /// Ein gewähltes Vorkommen als Termin zum Senden (toEvent der App): mit [repeat] beginnt die Serie bei diesem Vorkommen,
    /// sonst geht nur dieses eine. Ganztägig als Datum, sonst in der Zone des Termins, ohne Sekunden.
    func toEvent(_ e: EKEvent, repeat: Bool) -> Cards.Event {
        let cal = Calendar.current
        var rrule: String?
        if `repeat`, let r = e.recurrenceRules?.first {
            let rule = CalendarShare.rrule(Self.rule(r), allDay: e.isAllDay)
            let count = r.recurrenceEnd?.occurrenceCount ?? 0
            // Gezählt wird nur bei COUNT (adjusted fragt sonst nicht nach).
            rrule = CalendarShare.adjusted(rule) { count > 0 ? remaining(e, rule: rule, count: count) : nil }
        }
        let title = (e.title ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let location = e.location?.trimmingCharacters(in: .whitespacesAndNewlines).orNil
        let notes = e.notes?.trimmingCharacters(in: .whitespacesAndNewlines).orNil
        if e.isAllDay {
            // Ganztägig als Datum um Mitternacht UTC (so liest Cards ganztägige Termine); EventKit endet am letzten Tag kurz vor
            // Mitternacht, iCalendar zählt den Folgetag (ausschließlich).
            let utcZone = TimeZone(identifier: "UTC") ?? .current
            var utc = Calendar(identifier: .gregorian)
            utc.timeZone = utcZone
            func day(_ d: Date) -> Date { utc.date(from: cal.dateComponents([.year, .month, .day], from: d)) ?? d }
            let start = day(e.startDate)
            let last = day(e.endDate ?? e.startDate)
            let end = utc.date(byAdding: .day, value: 1, to: max(start, last)) ?? start.addingTimeInterval(86_400)
            return Cards.Event(title: title, start: start, end: end, allDay: true, timeZone: utcZone, location: location, description: notes, rrule: rrule)
        }
        func minute(_ d: Date) -> Date { Date(timeIntervalSince1970: (d.timeIntervalSince1970 / 60).rounded(.down) * 60) }
        let start = minute(e.startDate)
        let end = e.endDate.map(minute).flatMap { $0 > start ? $0 : nil }
        return Cards.Event(title: title, start: start, end: end, timeZone: e.timeZone ?? .current, location: location, description: notes, rrule: rrule)
    }

    /// Bausteine der EKRecurrenceRule für CalendarShare.rrule.
    static func rule(_ r: EKRecurrenceRule) -> CalendarShare.Rule {
        let frequency: CalendarShare.Rule.Frequency
        switch r.frequency {
        case .daily: frequency = .daily
        case .weekly: frequency = .weekly
        case .monthly: frequency = .monthly
        case .yearly: frequency = .yearly
        @unknown default: frequency = .daily
        }
        let count = r.recurrenceEnd?.occurrenceCount ?? 0
        return CalendarShare.Rule(
            frequency: frequency, interval: r.interval,
            days: (r.daysOfTheWeek ?? []).map { .init($0.dayOfTheWeek.rawValue, week: $0.weekNumber) },
            daysOfMonth: (r.daysOfTheMonth ?? []).map(\.intValue), months: (r.monthsOfTheYear ?? []).map(\.intValue),
            weeksOfYear: (r.weeksOfTheYear ?? []).map(\.intValue), daysOfYear: (r.daysOfTheYear ?? []).map(\.intValue),
            setPositions: (r.setPositions ?? []).map(\.intValue), firstDayOfWeek: r.firstDayOfTheWeek,
            count: count > 0 ? count : nil, until: count > 0 ? nil : r.recurrenceEnd?.endDate)
    }
}

/// Zeile der Terminliste: Farbe des Kalenders, Titel, Zeit bzw. „ganztägig“ und Ort, Symbol bei Wiederholung.
private struct EventRow: View {
    let event: EKEvent

    var body: some View {
        HStack(spacing: 14) {
            RoundedRectangle(cornerRadius: 2).fill(Color(cgColor: event.calendar?.cgColor ?? UIColor.tintColor.cgColor)).frame(width: 4, height: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(EventTexts.title(event.title)).font(.headline).foregroundStyle(.primary).lineLimit(1)
                Text([time, event.location?.orNil].compactMap { $0 }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            if event.hasRecurrenceRules { Image(systemName: "repeat").font(.caption).foregroundStyle(.secondary) }
        }
    }

    private var time: String {
        if event.isAllDay { return String(localized: "ganztägig") }
        let cal = Calendar.current
        let t = Date.FormatStyle(date: .omitted, time: .shortened)
        guard let start = event.startDate, let end = event.endDate else { return "" }
        if cal.isDate(start, inSameDayAs: end) { return start.formatted(t) + "–" + end.formatted(t) }
        return start.formatted(t) + " – " + end.formatted(.dateTime.day().month(.abbreviated)) + ", " + end.formatted(t)
    }
}

/// Vorschau vor dem Senden: so, wie der Termin ankommt; wiederkehrende wahlweise mit der Wiederholung (EventPreview der App).
private struct EventSharePreview: View {
    @Environment(AppModel.self) private var model
    let event: EKEvent
    let calendar: DeviceCalendar
    let sent: () -> Void
    @State private var repeatOn: Bool
    @State private var prepared: Cards.Event?

    init(event: EKEvent, calendar: DeviceCalendar, sent: @escaping () -> Void) {
        self.event = event
        self.calendar = calendar
        self.sent = sent
        _repeatOn = State(initialValue: event.hasRecurrenceRules)
    }

    var body: some View {
        List {
            if let ev = prepared {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(EventTexts.title(ev.title)).font(.title3.bold())
                        if let start = ev.start {
                            Text(Cards.whenText(start: start, end: ev.end, allDay: ev.allDay, timeZone: .current)
                                 + (ev.allDay ? " · " + String(localized: "ganztägig") : ""))
                                .font(.subheadline)
                        }
                        if let l = ev.location { Label(l, systemImage: "mappin.and.ellipse").font(.subheadline) }
                        if let r = ev.rrule { Label(EventTexts.repeatText(r), systemImage: "repeat").font(.subheadline) }
                        if let d = ev.description { Text(d).font(.subheadline).foregroundStyle(.secondary).lineLimit(8) }
                    }
                    .padding(.vertical, 4)
                }
            } else {
                HStack { Spacer(); ProgressView(); Spacer() }
            }
            if event.hasRecurrenceRules {
                Toggle("Wiederholung mitsenden", isOn: $repeatOn).accessibilityIdentifier("event.repeat")
            }
        }
        .navigationTitle("Termin senden")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Senden") {
                    guard let ev = prepared else { return }
                    Task { await model.sendEvent(ev) }
                    sent()
                }
                .disabled(prepared == nil)
                .accessibilityIdentifier("event.send")
            }
        }
        .task(id: repeatOn) { prepared = calendar.toEvent(event, repeat: repeatOn) }
    }
}

/// Texte zu Terminen wie Cards.repeatText der App.
enum EventTexts {
    static func title(_ t: String?) -> String {
        let s = (t ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return s.isEmpty ? String(localized: "(Ohne Titel)") : s
    }

    /// „Wöchentlich am Mo., Mi.“, „Alle 2 Wochen, 3-mal“, „Jährlich bis 01.01.30“.
    static func repeatText(_ rrule: String) -> String {
        var parts = [String: String]()
        for p in rrule.uppercased().split(separator: ";") {
            let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
            if kv.count == 2 { parts[kv[0]] = kv[1] }
        }
        let n = max(1, Int(parts["INTERVAL"] ?? "") ?? 1)
        var text: String
        switch parts["FREQ"] {
        case "DAILY": text = n == 1 ? String(localized: "Täglich") : String(localized: "Alle \(n) Tage")
        case "WEEKLY":
            let base = n == 1 ? String(localized: "Wöchentlich") : String(localized: "Alle \(n) Wochen")
            let codes = CalendarShare.dayCodes
            let symbols = Calendar.current.shortWeekdaySymbols
            let days = (parts["BYDAY"] ?? "").split(separator: ",").compactMap { code -> String? in
                codes.firstIndex(of: String(code.suffix(2))).map { symbols[$0] }
            }
            text = days.isEmpty ? base : String(localized: "\(base) am \(days.joined(separator: ", "))")
        case "MONTHLY": text = n == 1 ? String(localized: "Monatlich") : String(localized: "Alle \(n) Monate")
        case "YEARLY": text = n == 1 ? String(localized: "Jährlich") : String(localized: "Alle \(n) Jahre")
        default: return String(localized: "Wiederholt sich")
        }
        if let count = parts["COUNT"].flatMap({ Int($0) }) { text = String(localized: "\(text), \(count)-mal") }
        if let until = parts["UNTIL"]?.prefix(8), until.count == 8 {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.dateFormat = "yyyyMMdd"
            if let d = f.date(from: String(until)) { text = String(localized: "\(text) bis \(d.formatted(date: .numeric, time: .omitted))") }
        }
        return text
    }
}
