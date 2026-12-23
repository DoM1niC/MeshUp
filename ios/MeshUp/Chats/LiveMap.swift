import CoreLocation
import MapKit
import MeshUpCore
import SwiftUI

// Live-Karte wie in der App (ui/location/MapPeople.kt, LocationScreens.kt): alle, die gerade ihren Live-Standort mit
// dir teilen (aus allen Chats und Gruppen), dazu die eigene Freigabe – mit „aktualisiert vor …“ und Entfernung.
// Antippen zentriert und verfolgt die Person, veraltete Positionen werden grau. Geöffnet über die Standort-Nachricht
// oder „Live-Standorte“ in der Chatliste, solange jemand teilt.

/// Eine Person bzw. ein Standort auf der Karte und in der Liste darunter (MapPerson).
struct LiveMapPerson: Identifiable, Equatable {
    enum Freshness: Int { case live, stale, fixed, ended }

    /// „me“, „live:<Schlüssel>“ oder „msg:<Nachricht>“.
    var id: String
    var messageId: String
    var chat: String
    var key: String
    var own: Bool
    var location: MessageMedia.Location
    var freshness: Freshness
    var focused = false
    /// Eigene Freigaben: in wie vielen Chats gerade geteilt wird.
    var shares = 1

    var coordinate: CLLocationCoordinate2D { .init(latitude: location.lat, longitude: location.lon) }
    var updatedAt: Int64 { location.updatedAt }

    /// Live-Standorte melden sich alle zwei Minuten; nach fünf ohne Nachricht gelten sie als veraltet.
    static let staleAfterMs: Int64 = 5 * 60_000

    /// Wer auf die Karte kommt: die geöffnete Standort-Nachricht (auch fest oder beendet) und alle laufenden
    /// Live-Standorte – je Person nur die neueste Position, eigene Freigaben zusammengefasst. Reihenfolge: geöffneter
    /// Standort, dann laufende, veraltete, feste; die eigene zuletzt.
    static func build(focus: ChatMessage?, live: [LiveLocationPin], now: Int64, name: (String) -> String) -> [LiveMapPerson] {
        let running = live.filter { $0.location.isActive(now: now) }
        var people = [String: LiveMapPerson]()
        let own = running.filter(\.outgoing)
        if let latest = own.max(by: { $0.location.updatedAt < $1.location.updatedAt }) {
            var p = person("me", latest.messageId, latest.chat, latest.who, true, latest.location, now)
            p.shares = own.count
            p.location.liveUntil = own.map(\.location.liveUntil).max() ?? latest.location.liveUntil
            people[p.id] = p
        }
        for (key, rows) in Dictionary(grouping: running.filter { !$0.outgoing }, by: \.who) {
            guard let latest = rows.max(by: { $0.location.updatedAt < $1.location.updatedAt }) else { continue }
            people["live:" + key] = person("live:" + key, latest.messageId, latest.chat, key, false, latest.location, now)
        }
        if let f = focus, let l = f.media?.location {
            // Ein laufender Live-Standort gehört zu seiner Person; sonst ein eigener Eintrag.
            let key = f.outgoing ? "" : (f.sender ?? f.chat)
            let liveId: String? = l.isActive(now: now) ? (f.outgoing ? "me" : "live:" + key) : nil
            if let liveId, people[liveId] != nil {
                people[liveId]?.focused = true
            } else {
                var p = person("msg:" + f.id, f.id, f.chat, key, f.outgoing, l, now)
                if p.location.updatedAt == 0 { p.location.updatedAt = f.receivedAt }
                p.focused = true
                people[p.id] = p
            }
        }
        return people.values.sorted {
            if $0.focused != $1.focused { return $0.focused }
            if $0.own != $1.own { return !$0.own }
            if $0.freshness != $1.freshness { return $0.freshness.rawValue < $1.freshness.rawValue }
            return name($0.key).localizedCaseInsensitiveCompare(name($1.key)) == .orderedAscending
        }
    }

    private static func person(_ id: String, _ messageId: String, _ chat: String, _ key: String, _ own: Bool,
                               _ l: MessageMedia.Location, _ now: Int64) -> LiveMapPerson {
        let freshness: Freshness
        if l.liveUntil == 0 { freshness = .fixed }
        else if l.liveUntil <= now { freshness = .ended }
        else if !own && now - l.updatedAt > staleAfterMs { freshness = .stale }
        else { freshness = .live }
        return LiveMapPerson(id: id, messageId: messageId, chat: chat, key: key, own: own, location: l, freshness: freshness)
    }
}

/// Eigener Standort für die Entfernung und den blauen Punkt – nur mit erteilter Berechtigung, nur solange die Karte offen ist.
@MainActor
@Observable
final class LiveMapLocator: NSObject, CLLocationManagerDelegate {
    private(set) var location: CLLocation?
    private let manager = CLLocationManager()

    var allowed: Bool {
        let s = manager.authorizationStatus
        return s == .authorizedWhenInUse || s == .authorizedAlways
    }

    func start() {
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        guard allowed else { return }
        location = manager.location
        manager.startUpdatingLocation()
    }

    func stop() { manager.stopUpdatingLocation() }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let last = locations.last else { return }
        MainActor.assumeIsolated { location = last }
    }
}

/// Die Karte: Profilbild-Nadeln, Puls für laufende Live-Standorte, Genauigkeitskreis, eigener Standort als blauer Punkt.
struct LiveMapView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Die Standort-Nachricht, mit der die Karte geöffnet wurde (nil = Übersicht „Live-Standorte“).
    var focus: ChatMessage?
    @State private var chats = ChatsModel.shared
    @State private var locator = LiveMapLocator()
    @State private var position: MapCameraPosition = .automatic
    /// Verfolgte Person: die Karte bleibt auf ihr, bis man selbst verschiebt.
    @State private var follow: String?
    @State private var now = Store.now()
    @State private var stopAsk = false

    var body: some View {
        let people = LiveMapPerson.build(focus: focus, live: chats.live, now: now, name: name)
        NavigationStack {
            Map(position: $position, interactionModes: .all) {
                if locator.allowed { UserAnnotation() }
                ForEach(people) { p in
                    if p.location.accuracy > 15 {
                        MapCircle(center: p.coordinate, radius: CLLocationDistance(p.location.accuracy))
                            .foregroundStyle(tint(p).opacity(0.14))
                            .stroke(tint(p).opacity(0.5), lineWidth: 1)
                    }
                    Annotation(title(p), coordinate: p.coordinate, anchor: .bottom) {
                        LiveMapPin(key: p.own ? model.myKey : p.key, name: title(p), color: tint(p), pulse: p.freshness == .live)
                            .onTapGesture { select(p) }
                    }
                    .annotationTitles(.hidden)
                }
            }
            .mapControls {
                MapUserLocationButton()
                MapCompass()
                MapScaleView()
            }
            .onMapCameraChange(frequency: .onEnd) { context in
                // Selbst verschoben: nicht mehr verfolgen.
                if let id = follow, let p = people.first(where: { $0.id == id }),
                   CLLocation(latitude: p.location.lat, longitude: p.location.lon)
                       .distance(from: CLLocation(latitude: context.region.center.latitude, longitude: context.region.center.longitude)) > 150 {
                    follow = nil
                }
            }
            .safeAreaInset(edge: .bottom) { list(people) }
            .navigationTitle(focus == nil ? String(localized: "Live-Standorte") : String(localized: "Standort"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if people.count > 1 {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Alle zeigen") {
                            follow = nil
                            withAnimation { position = .automatic }
                        }
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") { dismiss() }.accessibilityIdentifier("livemap.done")
                }
            }
            .confirmationDialog("Live-Standort nicht mehr teilen?", isPresented: $stopAsk, titleVisibility: .visible) {
                Button("Teilen beenden", role: .destructive) { Task { await stopOwn() } }
            }
        }
        .onAppear {
            locator.start()
            if let first = people.first(where: \.focused) {
                follow = first.id
                position = .region(MKCoordinateRegion(center: first.coordinate, latitudinalMeters: 800, longitudinalMeters: 800))
            }
        }
        .onDisappear { locator.stop() }
        .task {
            await ChatsModel.shared.changed(nil)
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(15))
                now = Store.now()
            }
        }
        .onChange(of: people) { _, people in
            // Verfolgen: Marker gleiten, die Karte zieht mit.
            guard let id = follow, let p = people.first(where: { $0.id == id }) else { return }
            withAnimation(.easeInOut(duration: 0.8)) { position = .camera(MapCamera(centerCoordinate: p.coordinate, distance: 1500)) }
        }
    }

    private func list(_ people: [LiveMapPerson]) -> some View {
        VStack(spacing: 0) {
            if people.isEmpty {
                ContentUnavailableView("Gerade teilt niemand seinen Live-Standort", systemImage: "location.slash",
                                       description: Text("Live-Standorte aus allen Chats und Gruppen erscheinen hier."))
                    .padding(.vertical, 8)
            } else {
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(people) { p in
                            row(p)
                            if p.id != people.last?.id { Divider().padding(.leading, 64) }
                        }
                    }
                }
                .frame(maxHeight: min(CGFloat(people.count) * 66 + 8, 260))
            }
        }
        .glassSurface(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .padding(.horizontal, 10)
        .padding(.bottom, 6)
    }

    private func row(_ p: LiveMapPerson) -> some View {
        HStack(spacing: 12) {
            AvatarView(key: p.own ? model.myKey : p.key, name: title(p), size: 40)
                .grayscale(p.freshness == .live || p.freshness == .fixed ? 0 : 1)
            VStack(alignment: .leading, spacing: 2) {
                Text(title(p)).font(.subheadline.bold())
                Text(status(p)).font(.caption).foregroundStyle(p.freshness == .stale ? .orange : .secondary)
            }
            Spacer()
            if let d = distance(p) {
                Text(d).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            }
            if p.own && p.freshness == .live {
                Button("Beenden", role: .destructive) { stopAsk = true }
                    .buttonStyle(.bordered).controlSize(.small)
                    .accessibilityIdentifier("livemap.stop")
            } else {
                Button { openInMaps(p) } label: { Image(systemName: "map") }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("In Karten-App öffnen")
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(follow == p.id ? MeshTheme.accent.opacity(0.10) : .clear)
        .contentShape(Rectangle())
        .onTapGesture { select(p) }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("livemap.person")
    }

    private func select(_ p: LiveMapPerson) {
        follow = p.id
        withAnimation(.easeInOut(duration: 0.6)) {
            position = .camera(MapCamera(centerCoordinate: p.coordinate, distance: 1500))
        }
    }

    private func name(_ key: String) -> String { key.isEmpty ? String(localized: "Du") : model.name(of: key) }

    private func title(_ p: LiveMapPerson) -> String { p.own ? String(localized: "Du") : name(p.key) }

    private func tint(_ p: LiveMapPerson) -> Color {
        switch p.freshness {
        case .live: return p.own ? .blue : MeshTheme.accent
        case .fixed: return .red
        case .stale, .ended: return .gray
        }
    }

    private func status(_ p: LiveMapPerson) -> String {
        let ago = Self.ago(p.updatedAt, now: now)
        switch p.freshness {
        case .live:
            let until = Date(timeIntervalSince1970: Double(p.location.liveUntil) / 1000).formatted(date: .omitted, time: .shortened)
            if p.own && p.shares > 1 { return String(localized: "Teilst in \(p.shares) Chats · bis \(until)") }
            return String(localized: "Live · aktualisiert \(ago) · bis \(until)")
        case .stale: return String(localized: "Veraltet · zuletzt \(ago)")
        case .fixed: return p.location.address ?? p.location.name ?? String(localized: "Standort · \(ago)")
        case .ended: return String(localized: "Live-Standort beendet")
        }
    }

    static func ago(_ ms: Int64, now: Int64) -> String {
        guard ms > 0 else { return "" }
        if now - ms < 60_000 { return String(localized: "gerade eben") }
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .short
        return f.localizedString(for: Date(timeIntervalSince1970: Double(ms) / 1000), relativeTo: Date(timeIntervalSince1970: Double(now) / 1000))
    }

    private func distance(_ p: LiveMapPerson) -> String? {
        guard !p.own, let me = locator.location else { return nil }
        let meters = me.distance(from: CLLocation(latitude: p.location.lat, longitude: p.location.lon))
        return Measurement(value: meters, unit: UnitLength.meters)
            .formatted(.measurement(width: .abbreviated, usage: .road, numberFormatStyle: .number.precision(.fractionLength(0...1))))
    }

    private func openInMaps(_ p: LiveMapPerson) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: p.coordinate))
        item.name = title(p)
        item.openInMaps()
    }

    private func stopOwn() async {
        let now = Store.now()
        for pin in chats.live where pin.outgoing && pin.location.isActive(now: now) {
            await model.messenger?.stopLiveLocation(pin.messageId, in: pin.chat)
        }
        await ChatsModel.shared.changed(nil)
    }
}

/// Nadel mit Profilbild; laufende Live-Standorte pulsieren.
struct LiveMapPin: View {
    let key: String
    let name: String
    let color: Color
    let pulse: Bool
    @State private var beat = false

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                if pulse {
                    Circle().fill(color.opacity(0.35))
                        .frame(width: 44, height: 44)
                        .scaleEffect(beat ? 1.6 : 1)
                        .opacity(beat ? 0 : 0.8)
                }
                AvatarView(key: key, name: name, size: 36)
                    .padding(3)
                    .background(Circle().fill(color))
            }
            Image(systemName: "triangle.fill")
                .font(.system(size: 10))
                .foregroundStyle(color)
                .rotationEffect(.degrees(180))
                .offset(y: -3)
        }
        .onAppear {
            guard pulse else { return }
            withAnimation(.easeOut(duration: 1.6).repeatForever(autoreverses: false)) { beat = true }
        }
        .accessibilityElement()
        .accessibilityLabel(name)
    }
}

/// „Live-Standorte“ oben in der Chatliste, solange jemand teilt (Hook in ChatListView).
struct LiveMapListAdditions: ViewModifier {
    @State private var chats = ChatsModel.shared
    @State private var show = false

    func body(content: Content) -> some View {
        content
            .toolbar {
                if chats.live.contains(where: { $0.location.isActive(now: Store.now()) }) {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { show = true } label: { Image(systemName: "location.circle") }
                            .accessibilityLabel("Live-Standorte")
                            .accessibilityIdentifier("chats.liveMap")
                    }
                }
            }
            .sheet(isPresented: $show) { LiveMapView() }
    }
}
