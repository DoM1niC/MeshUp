import CoreLocation
import MapKit
import MeshUpCore
import SwiftUI
import UIKit

/// SOS-Knopf in der Chatliste (nur mit eingeschalteter Notruf-Funktion; rot, solange der eigene Notruf läuft).
struct SosToolbarButton: View {
    @State private var sos = SosController.shared

    var body: some View {
        if sos.settings.enabled || sos.own != nil {
            Button { sos.showOwn = true } label: {
                Text("SOS")
                    .font(.caption.weight(.heavy))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(sos.own != nil ? Color.red : Color.red.opacity(0.8), in: Capsule())
            }
            .accessibilityLabel("Notruf")
            .accessibilityIdentifier("chats.sos")
        }
    }
}

/// Notruf auslösen bzw. – wenn er läuft – Stand, Antworten und Beenden (SosScreen der App).
struct SosView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var sos = SosController.shared
    @State private var text = ""
    @State private var nearby = false
    @State private var askConsent = false
    @State private var confirmEnd = false
    @State private var names = [String: String]()
    @State private var progress = 0.0
    @State private var holdTask: Task<Void, Never>?
    @State private var sending = false
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            Group {
                if let own = sos.own { active(own) } else { trigger }
            }
            .navigationTitle("Notruf")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Schließen") { dismiss() } }
            }
        }
        .task {
            nearby = sos.settings.nearbyDefault
            await loadContacts()
        }
        .onAppear { if sos.own == nil, sos.settings.enabled { sos.watchLocation() } }
        .onDisappear { sos.unwatchLocation() }
        .onChange(of: sos.settings.enabled) { _, on in if on, sos.own == nil { sos.watchLocation() } }
    }

    private func loadContacts() async {
        names = Dictionary(await sos.contacts().map { ($0.key, $0.displayName) }, uniquingKeysWith: { a, _ in a })
        loaded = true
    }

    /// Gewählte Notfallkontakte, die den Notruf auch bekommen (nicht blockiert, noch gespeichert).
    private var usable: [String] { loaded ? sos.settings.contacts.filter { names[$0] != nil } : sos.settings.contacts }

    // ---------------------------------------------------------------- Auslösen

    private var trigger: some View {
        Form {
            if !sos.settings.enabled {
                Section {
                    Text("Schalte die Notruf-Funktion in den Einstellungen ein, um Notfallkontakte zu wählen und im Notfall Hilfe zu rufen.")
                    NavigationLink("Einstellungen öffnen") { SosSettingsView() }
                } header: {
                    Text("Notruf ist ausgeschaltet")
                }
            } else {
                Section {
                    VStack(spacing: 14) {
                        holdButton
                        locationLine
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                } footer: {
                    Text(canSend ? "Zum Auslösen den Knopf 3 Sekunden gedrückt halten" : "Wähle Notfallkontakte oder erlaube, Geräte in der Nähe zu alarmieren")
                        .foregroundStyle(canSend ? AnyShapeStyle(.secondary) : AnyShapeStyle(.red))
                        .frame(maxWidth: .infinity)
                        .multilineTextAlignment(.center)
                }
                Section {
                    TextField("Was ist passiert? (optional)", text: $text, axis: .vertical)
                        .lineLimit(1...4)
                }
                Section {
                    NavigationLink {
                        SosSettingsView().onDisappear { Task { await loadContacts() } }
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Notfallkontakte wählen")
                            Group {
                                if usable.isEmpty {
                                    Text("Noch keine Notfallkontakte gewählt")
                                } else {
                                    Text("Geht an: \(usable.map { names[$0] ?? String($0.prefix(8)) }.joined(separator: ", "))")
                                }
                            }
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                        }
                    }
                    .accessibilityIdentifier("sos.contacts")
                    Toggle("Auch Geräte in der Nähe alarmieren", isOn: Binding(get: { nearby }, set: { on in
                        if on { askConsent = true } else { nearby = false }
                    }))
                } footer: {
                    Text("Alle MeshUp-Geräte in der Nähe (WLAN und Bluetooth) – auch Fremde – sehen deinen Namen, Standort und Text und reichen den Notruf weiter.")
                }
            }
        }
        .modifier(SosNearbyConsent(shown: $askConsent) { nearby = true })
    }

    private var canSend: Bool { !usable.isEmpty || nearby }

    /// Wo ich bin bzw. warum es keinen Standort gibt.
    private var locationLine: some View {
        HStack(spacing: 6) {
            if sos.locationOff {
                Label("Standort ist ausgeschaltet", systemImage: "location.slash")
            } else if !sos.locationAllowed {
                Label("Ohne Standort – Berechtigung fehlt", systemImage: "location.slash")
                Button("Erlauben") { sos.grantLocation() }.buttonStyle(.borderless).fontWeight(.semibold)
            } else if let here = sos.here {
                Label("Standort auf \(Int(max(1, here.horizontalAccuracy))) m genau", systemImage: "location.fill")
            } else {
                Label("Standort wird gesucht …", systemImage: "location")
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
        .accessibilityIdentifier("sos.location")
    }

    private var holdButton: some View {
        ZStack {
            Circle().stroke(Color.red.opacity(0.25), lineWidth: 10)
            Circle().trim(from: 0, to: progress).stroke(Color.red, style: StrokeStyle(lineWidth: 10, lineCap: .round)).rotationEffect(.degrees(-90))
            Circle().fill(canSend ? Color.red : Color.gray).padding(16)
            VStack(spacing: 2) {
                Text("SOS").font(.system(size: 40, weight: .heavy)).foregroundStyle(.white)
                Text("3 Sekunden halten").font(.caption).foregroundStyle(.white.opacity(0.9))
            }
        }
        .frame(width: 180, height: 180)
        .contentShape(Circle())
        .gesture(
            DragGesture(minimumDistance: 0)
                .onChanged { _ in startHold() }
                .onEnded { _ in cancelHold() }
        )
        .accessibilityElement()
        .accessibilityLabel("Notruf auslösen")
        .accessibilityHint("Zum Auslösen den Knopf 3 Sekunden gedrückt halten")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { send() }
        .accessibilityIdentifier("sos.trigger")
    }

    private func startHold() {
        guard holdTask == nil, canSend, !sending else { return }
        UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
        holdTask = Task {
            let start = Date()
            while !Task.isCancelled {
                progress = min(1, Date().timeIntervalSince(start) / 3)
                if progress >= 1 {
                    send()
                    return
                }
                try? await Task.sleep(nanoseconds: 30_000_000)
            }
        }
    }

    private func cancelHold() {
        holdTask?.cancel()
        holdTask = nil
        if !sending { withAnimation { progress = 0 } }
    }

    private func send() {
        guard !sending, canSend else { return }
        sending = true
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
        Task {
            await sos.trigger(text: text, nearby: nearby)
            sending = false
            progress = 0
        }
    }

    // ---------------------------------------------------------------- Läuft

    private func active(_ own: SosRecord) -> some View {
        List {
            Section {
                SosHeader(running: true) {
                    HStack(spacing: 12) {
                        Image(systemName: "sos.circle.fill").font(.system(size: 34))
                        Text("Notruf läuft seit \(CallText.when(own.receivedAt))").font(.title3.bold())
                    }
                    .accessibilityElement(children: .combine)
                    Text("Dein Standort wird alle paar Minuten aktualisiert, bis du den Notruf beendest.").font(.subheadline).opacity(0.92)
                    if let text = own.text { Text("„\(text)“").font(.body) }
                }
            }
            Section {
                if let lat = own.latitude, let lon = own.longitude {
                    SosMap(key: AppModel.shared.myKey, name: AppModel.shared.myName, latitude: lat, longitude: lon, live: true)
                    SosLocated(record: own)
                } else {
                    Text(sos.locationAllowed ? "Standort wird gesucht …" : "Ohne Standort – Berechtigung fehlt").foregroundStyle(.secondary)
                    if !sos.locationAllowed { Button("Erlauben") { sos.grantLocation() } }
                }
            }
            Section {
                if own.direct, !usable.isEmpty {
                    Label(usable.count == 1 ? String(localized: "An 1 Notfallkontakt gesendet") : String(localized: "An \(usable.count) Notfallkontakte gesendet"),
                          systemImage: "person.2")
                }
                if own.nearby { Label("An alle Geräte in der Nähe gesendet", systemImage: "dot.radiowaves.left.and.right") }
            }
            Section("Antworten") {
                if own.responses.isEmpty {
                    Text("Noch keine Antwort").foregroundStyle(.secondary)
                }
                ForEach(own.responses, id: \.key) { SosResponseRow(response: $0) }
            }
            Section {
                Button("Notruf beenden", role: .destructive) { confirmEnd = true }
                    .frame(maxWidth: .infinity)
                    .accessibilityIdentifier("sos.end")
            }
        }
        .confirmationDialog("Notruf beenden?", isPresented: $confirmEnd, titleVisibility: .visible) {
            Button("Beenden", role: .destructive) { Task { await sos.end() } }
        } message: {
            Text("Alle, die ihn bekommen haben, sehen, dass du keine Hilfe mehr brauchst. Dein Standort wird nicht mehr geteilt.")
        }
    }
}

/// Empfangener Notruf im Vollbild (SosAlertActivity der App): wer, seit wann, wo – und „Gesehen“ bzw. „Ich komme“.
struct SosAlertView: View {
    let record: SosRecord
    @State private var sos = SosController.shared
    /// Absender ist ein Kontakt: Chat anbieten (Fremde aus der Nähe haben keinen) und den eigenen Namen für ihn zeigen.
    @State private var contact: Contact?

    private var known: Bool { contact != nil }
    private var name: String { contact?.displayName ?? record.name }

    private var when: String {
        record.active ? String(localized: "Seit \(CallText.when(record.receivedAt))") : String(localized: "Beendet um \(CallText.when(record.endedAt))")
    }

    /// Als Notfallkontakt, aus der Nähe oder über andere Geräte bekommen.
    private var source: String {
        if record.direct { return String(localized: "Du bist Notfallkontakt") }
        return record.hops > 0 ? String(localized: "Aus der Nähe · \(record.hops)-mal weitergereicht") : String(localized: "Aus der Nähe")
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    SosHeader(running: record.active) {
                        HStack(spacing: 14) {
                            AvatarView(key: record.senderKey, name: name, size: 52)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(record.active ? "Notruf" : "Notruf beendet").font(.caption.bold()).textCase(.uppercase).opacity(0.85)
                                Text("\(name) braucht Hilfe").font(.title3.bold())
                            }
                        }
                        .accessibilityElement(children: .combine)
                        Text(verbatim: "\(when) · \(source)").font(.subheadline).opacity(0.92)
                        if let text = record.text { Text("„\(text)“").font(.body.weight(.medium)) }
                    }
                }
                Section {
                    if let lat = record.latitude, let lon = record.longitude {
                        Button { navigate(lat: lat, lon: lon) } label: {
                            SosMap(key: record.senderKey, name: name, latitude: lat, longitude: lon, live: record.active)
                        }
                        .buttonStyle(.plain)
                        .listRowInsets(EdgeInsets())
                        .accessibilityLabel("Navigation")
                        VStack(alignment: .leading, spacing: 2) {
                            if let distance = distanceText(lat: lat, lon: lon) { Text(distance).font(.headline) }
                            SosLocated(record: record)
                        }
                        Button { navigate(lat: lat, lon: lon) } label: { Label("Navigation", systemImage: "arrow.triangle.turn.up.right.diamond") }
                    } else {
                        Text("Kein Standort übermittelt").foregroundStyle(.secondary)
                    }
                    if known {
                        Button {
                            sos.close()
                            AppLinks.open(chat: record.senderKey)
                        } label: { Label("Chat öffnen", systemImage: "bubble.left") }
                            .accessibilityIdentifier("sos.chat")
                    }
                }
                if record.active {
                    Section {
                        if record.response == SosReply.coming {
                            Text("Du hast „Ich komme“ geantwortet")
                        } else {
                            Button { Task { await sos.respond(record.id, kind: SosReply.coming) } } label: { Label("Ich komme", systemImage: "figure.run") }
                                .accessibilityIdentifier("sos.coming")
                            if record.response == SosReply.seen {
                                Text("Du hast „Gesehen“ geantwortet").foregroundStyle(.secondary)
                            } else {
                                Button { Task { await sos.respond(record.id, kind: SosReply.seen) } } label: { Label("Gesehen", systemImage: "eye") }
                            }
                        }
                    }
                } else {
                    Section { Text("Notruf beendet").foregroundStyle(.secondary) }
                }
            }
            .navigationTitle("Notruf")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Schließen") { sos.close() } }
            }
            .onAppear { sos.locateMe() }
            .task { contact = await AppModel.shared.messenger?.contact(record.senderKey) }
        }
    }

    private func distanceText(lat: Double, lon: Double) -> String? {
        guard let here = sos.here else { return nil }
        let there = CLLocation(latitude: lat, longitude: lon)
        let meters = here.distance(from: there)
        let formatted = Measurement(value: meters, unit: UnitLength.meters).formatted(.measurement(width: .abbreviated, usage: .road))
        // Richtung in acht Himmelsrichtungen.
        let dLon = (lon - here.coordinate.longitude) * .pi / 180
        let lat1 = here.coordinate.latitude * .pi / 180
        let lat2 = lat * .pi / 180
        let bearing = atan2(sin(dLon) * cos(lat2), cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)) * 180 / .pi
        let dirs = [String(localized: "nördlich"), String(localized: "nordöstlich"), String(localized: "östlich"), String(localized: "südöstlich"),
                    String(localized: "südlich"), String(localized: "südwestlich"), String(localized: "westlich"), String(localized: "nordwestlich")]
        let index = Int(((bearing + 360).truncatingRemainder(dividingBy: 360) + 22.5) / 45) % 8
        return String(localized: "\(formatted) \(dirs[index]) von dir")
    }

    private func navigate(lat: Double, lon: Double) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(latitude: lat, longitude: lon)))
        item.name = name
        item.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeWalking])
    }
}

/// Roter Kopf eines laufenden Notrufs, grau nach dem Ende.
private struct SosHeader<Content: View>: View {
    let running: Bool
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content }
            .foregroundStyle(running ? AnyShapeStyle(.white) : AnyShapeStyle(.primary))
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, alignment: .leading)
            .listRowBackground(running ? Color(red: 0.78, green: 0.1, blue: 0.12) : Color(uiColor: .secondarySystemGroupedBackground))
    }
}

/// Kartenausschnitt mit Profilbild-Nadel; folgt dem gemeldeten Standort.
private struct SosMap: View {
    let key: String
    let name: String
    let latitude: Double
    let longitude: Double
    let live: Bool

    var body: some View {
        let point = CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
        Map(position: .constant(.region(MKCoordinateRegion(center: point, latitudinalMeters: 800, longitudinalMeters: 800))), interactionModes: []) {
            Annotation(name, coordinate: point, anchor: .bottom) { LiveMapPin(key: key, name: name, color: live ? .red : .gray, pulse: live) }
                .annotationTitles(.hidden)
        }
        .allowsHitTesting(false)
        .frame(height: 220)
        .contentShape(Rectangle())
        .listRowInsets(EdgeInsets())
    }
}

/// „Standort vor 3 Minuten · ±20 m“.
private struct SosLocated: View {
    let record: SosRecord

    var body: some View {
        TimelineView(.periodic(from: .now, by: 20)) { context in
            let ago = String(localized: "Standort \(SosTime.ago(record.locatedAt, now: context.date))")
            Text(verbatim: record.accuracy > 0 ? "\(ago) · ±\(SosTime.distance(Double(record.accuracy)))" : ago)
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
    }
}

private struct SosResponseRow: View {
    let response: SosResponse

    var body: some View {
        let coming = response.kind == SosReply.coming
        HStack(spacing: 12) {
            Image(systemName: coming ? "figure.run" : "checkmark").foregroundStyle(coming ? AnyShapeStyle(.red) : AnyShapeStyle(.tint)).frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: "\(response.name) \(coming ? String(localized: "kommt") : String(localized: "hat ihn gesehen"))")
                TimelineView(.periodic(from: .now, by: 20)) { Text(SosTime.ago(response.at, now: $0.date)).font(.footnote).foregroundStyle(.secondary) }
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Zeiten und Strecken im Notruf: „gerade eben“, „vor 3 Minuten“, „vor 2 Stunden“ (agoText der App).
private enum SosTime {
    static func ago(_ ms: Int64, now: Date) -> String {
        let minutes = Int(max(0, now.timeIntervalSince1970 - Double(ms) / 1000) / 60)
        if minutes < 1 { return String(localized: "gerade eben") }
        if minutes < 60 { return minutes == 1 ? String(localized: "vor 1 Minute") : String(localized: "vor \(minutes) Minuten") }
        let hours = minutes / 60
        return hours == 1 ? String(localized: "vor 1 Stunde") : String(localized: "vor \(hours) Stunden")
    }

    static func distance(_ meters: Double) -> String {
        Measurement(value: meters, unit: UnitLength.meters).formatted(.measurement(width: .abbreviated, usage: .road))
    }
}

/// Einstellungen des Notrufs: einschalten, Notfallkontakte, Notrufe aus der Nähe.
struct SosSettingsView: View {
    @State private var sos = SosController.shared
    @State private var contacts = [Contact]()
    @State private var askConsent = false

    var body: some View {
        Form {
            Section {
                // Ein laufender eigener Notruf lässt sich nicht einfach abschalten – erst beenden.
                Toggle("Notruf-Funktion verwenden", isOn: binding(\.enabled))
                    .disabled(sos.settings.enabled && sos.own != nil)
                    .accessibilityIdentifier("settings.sos.enabled")
            } footer: {
                if sos.settings.enabled, sos.own != nil {
                    Text("Dein Notruf läuft noch. Beende ihn, bevor du die Funktion ausschaltest.")
                } else {
                Text("Zeigt den SOS-Knopf in der Chatliste, alarmiert im Notfall deine Notfallkontakte und auf Wunsch Geräte in der Nähe. Notrufe von Kontakten, die dich als Notfallkontakt gewählt haben, erreichen dich immer.")
                }
            }
            if sos.settings.enabled {
                Section {
                    if contacts.isEmpty { Text("Noch keine gespeicherten Kontakte").foregroundStyle(.secondary) }
                    ForEach(contacts, id: \.key) { c in
                        Toggle(isOn: Binding(get: { sos.settings.contacts.contains(c.key) }, set: { on in
                            var s = sos.settings
                            if on { s.contacts.append(c.key) } else { s.contacts.removeAll { $0 == c.key } }
                            Task { await sos.setSettings(s) }
                        })) {
                            HStack(spacing: 12) {
                                AvatarView(key: c.key, name: c.displayName, size: 36)
                                Text(c.displayName)
                            }
                        }
                    }
                } header: {
                    Text("Notfallkontakte")
                } footer: {
                    Text("Sie bekommen deinen Notruf Ende-zu-Ende verschlüsselt, mit deinem Standort, bis du ihn beendest.")
                }
                Section {
                    Toggle(isOn: binding(\.receiveNearby)) {
                        described("Notrufe aus der Nähe anzeigen", "Notrufe von Fremden in WLAN- und Bluetooth-Reichweite. Notrufe deiner Kontakte kommen immer an.")
                    }
                    Toggle(isOn: binding(\.relay)) {
                        described("Notrufe weiterreichen", "Dein Gerät gibt Notrufe anderer an Geräte in der Nähe weiter (signiert und begrenzt). Es sieht dabei deren Namen und Standort.")
                    }
                    Toggle(isOn: Binding(get: { sos.settings.nearbyDefault }, set: { on in
                        if on { askConsent = true } else { binding(\.nearbyDefault).wrappedValue = false }
                    })) {
                        described("Standardmäßig auch Geräte in der Nähe",
                                  "„Auch Geräte in der Nähe alarmieren“ ist beim Auslösen schon eingeschaltet. Du kannst es jedes Mal noch ändern.")
                    }
                } header: {
                    Text("Notrufe aus der Nähe")
                } footer: {
                    Text("Ohne deine Zustimmung geht ein Notruf nur an deine Notfallkontakte. Geräte in der Nähe alarmierst du nur, wenn du es beim Auslösen erlaubst; Fremde sehen dann deinen Namen, Standort und Text.")
                }
            }
        }
        .navigationTitle("Notruf")
        .modifier(SosNearbyConsent(shown: $askConsent) { binding(\.nearbyDefault).wrappedValue = true })
        .task { contacts = await sos.contacts() }
    }

    private func described(_ title: LocalizedStringKey, _ text: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            Text(text).font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func binding(_ path: WritableKeyPath<SosSettings, Bool>) -> Binding<Bool> {
        Binding(get: { sos.settings[keyPath: path] }, set: { v in
            var s = sos.settings
            s[keyPath: path] = v
            Task { await sos.setSettings(s) }
        })
    }
}

/// Notrufe auch an Fremde in der Nähe: nur nach ausdrücklicher Zustimmung (NearbyConsentDialog der App).
private struct SosNearbyConsent: ViewModifier {
    @Binding var shown: Bool
    let agree: () -> Void

    func body(content: Content) -> some View {
        content.alert("Standort mit Fremden teilen?", isPresented: $shown) {
            Button("Zustimmen", action: agree)
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Dein Notruf erreicht dann auch Menschen, die du nicht kennst: Alle MeshUp-Geräte in der Nähe sehen deinen Namen, deinen Standort und deinen Text, bis du den Notruf beendest, und reichen ihn an weitere Geräte weiter. Er ist signiert, damit niemand ihn verfälschen kann.")
        }
    }
}
