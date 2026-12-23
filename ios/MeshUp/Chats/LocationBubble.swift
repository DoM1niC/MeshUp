import MapKit
import MeshUpCore
import SwiftUI

/// Kartenausschnitte für die Blasen: einmal als Bild gezeichnet statt je Blase eine laufende Karte (die beim ersten Öffnen eines
/// Chats spürbar bremst und Wischgesten schluckt).
@MainActor
final class MapSnapshots {
    static let shared = MapSnapshots()
    private let cache = NSCache<NSString, UIImage>()
    private var running = [String: Task<UIImage?, Never>]()

    private init() { cache.countLimit = 60 }

    /// Etwa auf 10 m genau: Kleine Bewegungen eines Live-Standorts zeichnen nicht jedes Mal neu.
    private func key(_ lat: Double, _ lon: Double, _ size: CGSize, _ dark: Bool) -> String {
        String(format: "%.4f,%.4f,%d,%d,%d", lat, lon, Int(size.width), Int(size.height), dark ? 1 : 0)
    }

    func cached(_ lat: Double, _ lon: Double, _ size: CGSize, dark: Bool) -> UIImage? { cache.object(forKey: key(lat, lon, size, dark) as NSString) }

    func image(_ lat: Double, _ lon: Double, _ size: CGSize, dark: Bool) async -> UIImage? {
        let k = key(lat, lon, size, dark)
        if let hit = cache.object(forKey: k as NSString) { return hit }
        if let task = running[k] { return await task.value }
        let task = Task { () -> UIImage? in
            let o = MKMapSnapshotter.Options()
            o.region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: lat, longitude: lon), latitudinalMeters: 500, longitudinalMeters: 500)
            o.size = size
            o.traitCollection = UITraitCollection(userInterfaceStyle: dark ? .dark : .light)
            return try? await MKMapSnapshotter(options: o).start().image
        }
        running[k] = task
        let image = await task.value
        running[k] = nil
        if let image { cache.setObject(image, forKey: k as NSString) }
        return image
    }
}

/// Standort in der Blase (LocationContent der App): Kartenbild mit Profilbild als Nadel, beim Live-Standort „LIVE“, die Restzeit als
/// Leiste und „Teilen beenden“. Antippen öffnet die Live-Karte.
struct LocationView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.bubbleMedia) private var frame
    @Environment(\.colorScheme) private var scheme
    let message: ChatMessage
    let location: MessageMedia.Location
    @State private var now = Store.now()
    @State private var map: UIImage?
    /// Live-Karte mit diesem Standort (Chats/LiveMap.swift).
    @State private var showMap = false

    var body: some View {
        let look = MeshTheme.chat
        let running = location.isActive(now: now)
        VStack(alignment: .leading, spacing: 0) {
            // Datenschutz → „Kartenausschnitte laden“ aus: keine Karte (sie käme von Apple Karten), nur Antippen öffnet sie.
            Button { showMap = true } label: { preview(running) }
                .buttonStyle(.plain)
                .accessibilityLabel(title(running))
                .accessibilityHint("Öffnet die Karte")
            VStack(alignment: .leading, spacing: 3) {
                Text(title(running)).font(.subheadline.weight(.semibold)).foregroundStyle(look.onBubble)
                ForEach(Array(extra.enumerated()), id: \.offset) { _, line in
                    Text(line).font(.footnote).foregroundStyle(look.onBubble).fixedSize(horizontal: false, vertical: true)
                }
                if running {
                    let total = max(1, location.liveUntil - message.sentAt)
                    ProgressView(value: min(1, max(0, Double(location.liveUntil - now) / Double(total)))).tint(look.tickRead).padding(.vertical, 3)
                        .accessibilityLabel("Verbleibende Zeit")
                }
                Text(status(running)).font(.caption).foregroundStyle(message.outgoing ? look.metaOut : look.metaIn)
            }
            .padding(.horizontal, BubbleMetrics.textX)
            .padding(.top, 6)
            .padding(.bottom, BubbleMetrics.textY)
            if running, message.outgoing {
                Button(role: .destructive) { Task { await model.stopLiveLocation(message) } } label: {
                    Label("Teilen beenden", systemImage: "location.slash").font(.subheadline.weight(.medium)).frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .padding([.horizontal, .bottom], 6)
            }
        }
        .frame(width: size.width)
        .sheet(isPresented: $showMap) { LiveMapView(focus: message) }
        .task(id: location.liveUntil) {
            // Endet der Live-Standort, merkt die Blase das ohne neue Daten; die Restzeit rückt minütlich vor.
            now = Store.now()
            while !Task.isCancelled, location.isActive(now: now) {
                try? await Task.sleep(for: .milliseconds(min(60_000, max(1000, location.liveUntil - now + 500))))
                now = Store.now()
            }
        }
    }

    private var size: CGSize { CGSize(width: min(270, frame.width), height: 150) }
    private var mapAllowed: Bool { AccountModel.shared.privacy.mapPreviews }

    private struct MapKey: Equatable {
        let lat: Double, lon: Double, dark: Bool, allowed: Bool
    }

    private func preview(_ running: Bool) -> some View {
        let ended = location.isLive && !running
        let dark = scheme == .dark
        let image = mapAllowed ? map ?? MapSnapshots.shared.cached(location.lat, location.lon, size, dark: dark) : nil
        return ZStack {
            if let image { Image(uiImage: image).resizable().scaledToFill() } else { MapGrid() }
            LiveMapPin(key: sender, name: senderName, color: ended ? .gray : .accentColor, pulse: false)
                // Die Spitze steht auf dem Punkt.
                .offset(y: -25)
        }
        .frame(width: size.width, height: size.height)
        .saturation(ended ? 0 : 1)
        .opacity(ended ? 0.6 : 1)
        .clipShape(RoundedRectangle(cornerRadius: frame.corner, style: .continuous))
        .overlay(alignment: .topLeading) { if running { LiveBadge().padding(8) } }
        .contentShape(Rectangle())
        .task(id: MapKey(lat: location.lat, lon: location.lon, dark: dark, allowed: mapAllowed)) {
            // Das alte Bild bleibt stehen, bis das neue da ist.
            guard mapAllowed, let new = await MapSnapshots.shared.image(location.lat, location.lon, size, dark: dark), !Task.isCancelled else { return }
            map = new
        }
    }

    private var sender: String { message.outgoing ? model.myKey : message.sender ?? message.chat }
    private var senderName: String { message.outgoing ? String(localized: "Du") : model.name(of: sender) }
    private var networkName: String { NetworksModel.shared.networkName(of: message.chat) ?? String(localized: "der App des Netzes") }

    /// Name und Anschrift bzw. die Beschriftung aus einem Netz.
    private var lines: [String] {
        var out = [String]()
        for part in [location.name, location.address, message.text] {
            for line in (part ?? "").split(whereSeparator: \.isNewline).map({ $0.trimmingCharacters(in: .whitespaces) }) where !line.isEmpty && !out.contains(line) {
                out.append(line)
            }
        }
        return out
    }

    private var extra: [String] {
        // Live-Standort in einem Netz: Die Bridge kennt nur den Anfang, weiter läuft er in dessen App.
        if location.liveInNetwork { return [String(localized: "Hier steht der Startpunkt – wo er jetzt ist, zeigt nur \(networkName) auf dem Handy.")] + lines }
        return location.isLive ? [] : Array(lines.dropFirst())
    }

    private func title(_ running: Bool) -> String {
        if location.liveInNetwork { return String(localized: "Live-Standort (in \(networkName))") }
        if running { return String(localized: "Live-Standort") }
        if location.isLive { return String(localized: "Live-Standort beendet") }
        return lines.first ?? String(localized: "Standort")
    }

    private func status(_ running: Bool) -> String {
        func time(_ ms: Int64) -> String { Date(timeIntervalSince1970: Double(ms) / 1000).formatted(date: .omitted, time: .shortened) }
        let updated = time(location.updatedAt > 0 ? location.updatedAt : message.sentAt)
        if running { return String(localized: "Bis \(time(location.liveUntil)) · aktualisiert \(updated)") }
        if location.isLive { return String(localized: "Stand \(updated)") }
        if location.accuracy > 0 { return String(localized: "Genauigkeit ±\(Int(location.accuracy.rounded())) m") }
        return Self.coordinates(location.lat, location.lon)
    }

    /// „52,52000° N, 13,40500° O“ (coordinatesText der App).
    static func coordinates(_ lat: Double, _ lon: Double) -> String {
        func number(_ v: Double) -> String { abs(v).formatted(.number.precision(.fractionLength(5)).grouping(.never)) }
        let north = lat >= 0 ? String(localized: "N", comment: "Himmelsrichtung Nord") : String(localized: "S", comment: "Himmelsrichtung Süd")
        let east = lon >= 0 ? String(localized: "O", comment: "Himmelsrichtung Ost") : String(localized: "W", comment: "Himmelsrichtung West")
        return "\(number(lat))° \(north), \(number(lon))° \(east)"
    }
}

/// „LIVE“ mit Punkt, ohne Blinken.
private struct LiveBadge: View {
    var body: some View {
        HStack(spacing: 5) {
            Circle().fill(.white).frame(width: 6, height: 6)
            Text("LIVE").font(.caption2.bold()).kerning(0.6)
        }
        .foregroundStyle(.white)
        .padding(.leading, 7).padding(.trailing, 9).padding(.vertical, 4)
        .background(Capsule().fill(Color(red: 0.9, green: 0.22, blue: 0.21)))
        .shadow(radius: 2, y: 1)
        .accessibilityHidden(true)
    }
}

/// Ruhiges Raster, solange (oder falls) kein Kartenbild da ist.
private struct MapGrid: View {
    var body: some View {
        Canvas { context, size in
            var path = Path()
            for x in stride(from: 14.0, to: size.width, by: 28) { path.move(to: CGPoint(x: x, y: 0)); path.addLine(to: CGPoint(x: x, y: size.height)) }
            for y in stride(from: 14.0, to: size.height, by: 28) { path.move(to: CGPoint(x: 0, y: y)); path.addLine(to: CGPoint(x: size.width, y: y)) }
            context.stroke(path, with: .color(.primary.opacity(0.08)), lineWidth: 1)
        }
        .background(Color(.tertiarySystemFill))
    }
}

// ---------------------------------------------------------------- Bitte um den Live-Standort

/// „Du hast um den Live-Standort gebeten“ mit Stand (wartet, geteilt, abgelehnt, abgelaufen) bzw. „Anna möchte deinen Live-Standort
/// sehen“ mit „Ablehnen“ und „Teilen“, solange die Bitte offen ist (LocationRequestBubble.kt).
struct LocationRequestView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.bubbleMedia) private var frame
    let message: ChatMessage
    let request: MessageMedia.LocationRequest
    @State private var now = Store.now()
    @State private var choose = false
    @State private var locating = false

    var body: some View {
        let look = MeshTheme.chat
        let open = request.answer == MessageMedia.LocationRequest.open && request.until > now
        let meta = message.outgoing ? look.metaOut : look.metaIn
        let (icon, text) = status(open)
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: "location.circle.fill").font(.system(size: 36)).symbolRenderingMode(.hierarchical)
                    .foregroundStyle(open ? look.tickRead : meta).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(look.onBubble).fixedSize(horizontal: false, vertical: true)
                    Label(text, systemImage: icon).labelStyle(CompactLabel()).font(.footnote)
                        .foregroundStyle(request.answer == MessageMedia.LocationRequest.shared ? look.tickRead : meta)
                }
                Spacer(minLength: 0)
            }
            if !message.outgoing, open, model.chatNotice(message.chat) == nil {
                if locating {
                    HStack(spacing: 8) { ProgressView(); Text("Standort wird bestimmt …").font(.footnote).foregroundStyle(meta) }.frame(maxWidth: .infinity)
                } else {
                    HStack(spacing: 8) {
                        Button { Task { await model.declineLocationRequest(message) } } label: { Text("Ablehnen").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
                        Button { choose = true } label: { Text("Teilen").frame(maxWidth: .infinity) }.prominentButton()
                    }
                    .lineLimit(1)
                    .buttonBorderShape(.capsule)
                }
            }
        }
        .frame(width: min(256, frame.full - 2 * BubbleMetrics.textX))
        .task(id: request) {
            now = Store.now()
            while !Task.isCancelled, request.answer == MessageMedia.LocationRequest.open, request.until > now {
                try? await Task.sleep(for: .milliseconds(min(60_000, max(1000, request.until - now + 500))))
                now = Store.now()
            }
        }
        .confirmationDialog("Live-Standort teilen", isPresented: $choose, titleVisibility: .visible) {
            ForEach(LiveDuration.all, id: \.ms) { d in Button(d.title) { share(d.ms) } }
        }
    }

    private func share(_ ms: Int64) {
        locating = true
        Task {
            defer { locating = false }
            guard let location = await MediaModel.shared.live.current() else {
                MediaModel.shared.error = String(localized: "Kein Standort – ist der Zugriff erlaubt?")
                return
            }
            await model.sendLocation(location, liveForMs: ms, requestId: message.id, in: message.chat)
        }
    }

    private var title: String {
        message.outgoing ? String(localized: "Du hast um den Live-Standort gebeten") : String(localized: "\(model.name(of: message.sender ?? message.chat)) möchte deinen Live-Standort sehen")
    }

    private func status(_ open: Bool) -> (String, String) {
        switch request.answer {
        case MessageMedia.LocationRequest.shared:
            return ("checkmark.circle.fill", message.outgoing ? String(localized: "Live-Standort geteilt") : String(localized: "Du hast deinen Live-Standort geteilt"))
        case MessageMedia.LocationRequest.declined:
            return ("nosign", message.outgoing ? String(localized: "Abgelehnt") : String(localized: "Du hast abgelehnt"))
        default:
            guard open else { return ("clock.badge.xmark", String(localized: "Abgelaufen")) }
            let end = Date(timeIntervalSince1970: Double(request.until) / 1000)
            let time = end.formatted(date: .omitted, time: .shortened)
            let until = Calendar.current.isDateInToday(end) ? time : String(localized: "morgen, \(time)")
            return ("hourglass", message.outgoing ? String(localized: "Wartet auf Antwort · bis \(until)") : String(localized: "Gilt bis \(until)"))
        }
    }
}

private struct CompactLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 4) { configuration.icon.imageScale(.small); configuration.title.fixedSize(horizontal: false, vertical: true) }
    }
}

/// Dauern für den Live-Standort (15 min, 1 h, 8 h wie die App).
struct LiveDuration: Sendable {
    let ms: Int64
    let title: String

    static let all = [
        LiveDuration(ms: 15 * 60_000, title: String(localized: "15 Minuten")),
        LiveDuration(ms: 3600_000, title: String(localized: "1 Stunde")),
        LiveDuration(ms: 8 * 3600_000, title: String(localized: "8 Stunden")),
    ]
}
