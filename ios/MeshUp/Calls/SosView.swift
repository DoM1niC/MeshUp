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
        .alert("Standort mit Fremden teilen?", isPresented: $askConsent) {
            Button("Zustimmen") { nearby = true }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Dein Notruf erreicht dann auch Menschen, die du nicht kennst: Alle MeshUp-Geräte in der Nähe sehen deinen Namen, deinen Standort und deinen Text, bis du den Notruf beendest, und reichen ihn an weitere Geräte weiter. Er ist signiert, damit niemand ihn verfälschen kann.")
        }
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
                Label("Notruf läuft seit \(CallText.when(own.startedAt))", systemImage: "sos.circle.fill")
                    .foregroundStyle(.red)
                    .font(.headline)
                if own.hasLocation {
                    Text("Standort auf \(Int(own.accuracy)) m genau")
                } else {
                    Text(sos.locationAllowed ? "Standort wird gesucht …" : "Ohne Standort – Berechtigung fehlt").foregroundStyle(.secondary)
                }
                if !usable.isEmpty { Text("An \(usable.count) Notfallkontakte gesendet").foregroundStyle(.secondary) }
                if own.nearby { Text("An alle Geräte in der Nähe gesendet").foregroundStyle(.secondary) }
            } footer: {
                Text("Dein Standort wird alle paar Minuten aktualisiert, bis du den Notruf beendest.")
            }
            Section("Antworten") {
                if own.responses.isEmpty {
                    Text("Noch keine Antwort").foregroundStyle(.secondary)
                }
                ForEach(own.responses, id: \.key) { r in
                    LabeledContent(r.name, value: r.kind == SosReply.coming ? String(localized: "kommt") : String(localized: "hat ihn gesehen"))
                }
            }
            Section {
                Button("Notruf beenden", role: .destructive) { confirmEnd = true }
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
    /// Absender ist ein Kontakt: Chat anbieten (Fremde aus der Nähe haben keinen).
    @State private var known = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("\(record.name) braucht Hilfe").font(.title2.bold())
                        if let text = record.text { Text(text) }
                        Text(record.active ? "Seit \(CallText.when(record.startedAt))" : "Beendet um \(CallText.when(record.endedAt))")
                            .foregroundStyle(.secondary)
                        Text(record.direct ? "Du bist Notfallkontakt" : "Aus der Nähe").font(.footnote).foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)
                }
                Section {
                    if let lat = record.latitude, let lon = record.longitude {
                        let point = CLLocationCoordinate2D(latitude: lat, longitude: lon)
                        Map(initialPosition: .region(MKCoordinateRegion(center: point, latitudinalMeters: 800, longitudinalMeters: 800))) {
                            Marker(record.name, systemImage: "sos", coordinate: point).tint(.red)
                        }
                        .frame(height: 220)
                        .listRowInsets(EdgeInsets())
                        if let distance = distanceText(lat: lat, lon: lon) { Text(distance) }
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
            .task { known = await AppModel.shared.messenger?.contact(record.senderKey) != nil }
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
        item.name = record.name
        item.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeWalking])
    }
}

/// Einstellungen des Notrufs: einschalten, Notfallkontakte, Notrufe aus der Nähe.
struct SosSettingsView: View {
    @State private var sos = SosController.shared
    @State private var contacts = [Contact]()

    var body: some View {
        Form {
            Section {
                Toggle("Notruf-Funktion verwenden", isOn: binding(\.enabled))
                    .accessibilityIdentifier("settings.sos.enabled")
            } footer: {
                Text("Zeigt den SOS-Knopf in der Chatliste, alarmiert im Notfall deine Notfallkontakte und auf Wunsch Geräte in der Nähe. Notrufe von Kontakten, die dich als Notfallkontakt gewählt haben, erreichen dich immer.")
            }
            if sos.settings.enabled {
                Section {
                    if contacts.isEmpty { Text("Noch keine gespeicherten Kontakte").foregroundStyle(.secondary) }
                    ForEach(contacts, id: \.key) { c in
                        Toggle(c.displayName, isOn: Binding(get: { sos.settings.contacts.contains(c.key) }, set: { on in
                            var s = sos.settings
                            if on { s.contacts.append(c.key) } else { s.contacts.removeAll { $0 == c.key } }
                            Task { await sos.setSettings(s) }
                        }))
                    }
                } header: {
                    Text("Notfallkontakte")
                } footer: {
                    Text("Sie bekommen deinen Notruf Ende-zu-Ende verschlüsselt, mit deinem Standort, bis du ihn beendest.")
                }
                Section {
                    Toggle("Notrufe aus der Nähe anzeigen", isOn: binding(\.receiveNearby))
                    Toggle("Notrufe weiterreichen", isOn: binding(\.relay))
                    Toggle("Standardmäßig auch Geräte in der Nähe", isOn: binding(\.nearbyDefault))
                } header: {
                    Text("Notrufe aus der Nähe")
                } footer: {
                    Text("Ohne deine Zustimmung geht ein Notruf nur an deine Notfallkontakte. Geräte in der Nähe alarmierst du nur, wenn du es beim Auslösen erlaubst; Fremde sehen dann deinen Namen, Standort und Text.")
                }
            }
        }
        .navigationTitle("Notruf")
        .task { contacts = await sos.contacts() }
    }

    private func binding(_ path: WritableKeyPath<SosSettings, Bool>) -> Binding<Bool> {
        Binding(get: { sos.settings[keyPath: path] }, set: { v in
            var s = sos.settings
            s[keyPath: path] = v
            Task { await sos.setSettings(s) }
        })
    }
}
