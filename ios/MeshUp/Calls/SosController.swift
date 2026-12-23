import CoreLocation
import MeshUpCore
import Observation
import UIKit
import UserNotifications

/// Notruf in der App (SosManager, SosService, SosNotifications der App): Einstellungen, eigener Notruf samt Standort, empfangene
/// Notrufe mit Benachrichtigung und Alarm-Ansicht.
@MainActor
@Observable
final class SosController: NSObject, CLLocationManagerDelegate {
    static let shared = SosController()

    private(set) var settings = SosSettings()
    private(set) var own: SosRecord?
    private(set) var incoming = [SosRecord]()
    /// Gerade angezeigter empfangener Notruf (Vollbild).
    var alertId: String?
    /// Auslösen bzw. eigener Notruf (Blatt).
    var showOwn = false
    /// Letzter eigener Standort (für Entfernungen).
    private(set) var here: CLLocation?
    /// Erlaubnis und Ortungsdienste für die Zeile „Standort …“ beim Auslösen.
    private(set) var locationStatus = CLAuthorizationStatus.notDetermined
    private(set) var locationOff = false

    @ObservationIgnored private var messenger: Messenger?
    @ObservationIgnored private let manager = CLLocationManager()
    @ObservationIgnored private var tracking = false
    @ObservationIgnored private var watching = false
    @ObservationIgnored private var oneShot = [CheckedContinuation<CLLocation?, Never>]()

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        locationStatus = manager.authorizationStatus
    }

    var alert: SosRecord? { alertId.flatMap { id in incoming.first { $0.id == id } } }

    func attach(_ m: Messenger) async {
        messenger = m
        settings = await m.sosSettings()
        SosQuickAction.update(enabled: settings.enabled)
        await m.setSosObserver { e in
            Task { @MainActor in await SosController.shared.handle(e) }
        }
        await refresh()
        if own != nil { startTracking() }
        showUnseen()
    }

    func refresh() async {
        guard let m = messenger else { return }
        own = await m.ownSos()
        incoming = await m.incomingSos()
    }

    // ---------------------------------------------------------------- Einstellungen

    func setSettings(_ s: SosSettings) async {
        settings = s
        await messenger?.setSosSettings(s)
        settings = await messenger?.sosSettings() ?? s
        SosQuickAction.update(enabled: settings.enabled)
    }

    func contacts() async -> [Contact] {
        await messenger?.contacts().filter { $0.saved && !$0.blocked }.sorted { $0.displayName.localizedCompare($1.displayName) == .orderedAscending } ?? []
    }

    // ---------------------------------------------------------------- Eigener Notruf

    /// Auslösen: Standort (höchstens 5 s warten), dann an Notfallkontakte und – wenn erlaubt – in die Nähe.
    func trigger(text: String, nearby: Bool) async {
        guard let m = messenger else { return }
        let location = await currentLocation(timeout: 5)
        let position = location.map { SosPosition(lat: $0.coordinate.latitude, lon: $0.coordinate.longitude, accuracy: Float(max(0, $0.horizontalAccuracy))) }
        await m.triggerSos(text: text.isEmpty ? nil : text, nearby: nearby, position: position)
        await refresh()
        startTracking()
    }

    func end() async {
        await messenger?.endSos()
        stopTracking()
        await refresh()
    }

    // ---------------------------------------------------------------- Empfangene

    func respond(_ id: String, kind: Int) async {
        // Aus der Benachrichtigung bei geschlossener App: kurz warten, bis die App geladen ist.
        for _ in 0..<50 where messenger == nil { try? await Task.sleep(for: .milliseconds(200)) }
        await messenger?.respondSos(id, kind: kind)
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["sos-\(id)"])
        await refresh()
    }

    func markSeen(_ id: String) async {
        await messenger?.markSosSeen(id)
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["sos-\(id)"])
        await refresh()
    }

    func close() {
        let id = alertId
        alertId = nil
        // Erst als angesehen merken, dann den nächsten zeigen – sonst käme derselbe gleich wieder.
        Task {
            if let id { await markSeen(id) }
            showUnseen()
        }
    }

    /// Noch nicht angesehene laufende Notrufe zeigen (beim Start, nach dem Schließen des vorigen).
    private func showUnseen() {
        guard alertId == nil, let next = incoming.first(where: { $0.active && $0.seenAt == 0 }) else { return }
        alertId = next.id
    }

    private func handle(_ e: SosEvent) async {
        switch e {
        case .alarm(let r, let update):
            if !update {
                notify(id: "sos-\(r.id)", title: String(localized: "🆘 Notruf von \(r.name)"), body: r.text ?? String(localized: "Braucht Hilfe"), chat: r.senderKey,
                       alarm: r.id)
            }
            await refresh()
            if alertId == nil { alertId = r.id }
        case .ended(let r):
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["sos-\(r.id)"])
            notify(id: "sos-end-\(r.id)", title: String(localized: "Notruf beendet"), body: String(localized: "\(r.name) hat den Notruf beendet"), chat: r.senderKey)
            await refresh()
        case .response(let name, let kind):
            let body = kind == SosReply.coming ? String(localized: "\(name) kommt dir zu Hilfe") : String(localized: "\(name) hat deinen Notruf gesehen")
            notify(id: "sos-reply-\(UUID().uuidString)", title: String(localized: "Notruf"), body: body, chat: nil)
            await refresh()
        case .changed:
            await refresh()
        }
    }

    private func notify(id: String, title: String, body: String, chat: String?, alarm: String? = nil) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        // Kritische Hinweise (Ton trotz Stummschaltung) bräuchten eine eigene Berechtigung von Apple.
        content.sound = .default
        var info = [String: String]()
        if let chat {
            content.threadIdentifier = chat
            info["chat"] = chat
        }
        // Empfangener Notruf: „Gesehen“ und „Ich komme“ gleich aus der Benachrichtigung.
        if let alarm {
            content.categoryIdentifier = SosController.alarmCategory
            info["sos"] = alarm
        }
        content.userInfo = info
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
    }

    nonisolated static let alarmCategory = "sos-alarm"
    nonisolated static let seenAction = "sos-seen"
    nonisolated static let comingAction = "sos-coming"

    /// Für AppDelegate (Kategorien beim Start).
    nonisolated static func alarmNotificationCategory() -> UNNotificationCategory {
        let coming = UNNotificationAction(identifier: comingAction, title: String(localized: "Ich komme"), options: [.foreground])
        let seen = UNNotificationAction(identifier: seenAction, title: String(localized: "Gesehen"), options: [.foreground])
        return UNNotificationCategory(identifier: alarmCategory, actions: [coming, seen], intentIdentifiers: [])
    }

    /// Antwort aus einer Aktion der Benachrichtigung (nil = keine Notruf-Aktion).
    nonisolated static func reply(forAction action: String) -> Int? {
        switch action {
        case seenAction: SosReply.seen
        case comingAction: SosReply.coming
        default: nil
        }
    }

    // ---------------------------------------------------------------- Standort

    /// Laufender eigener Notruf: Standort laufend (auch im Hintergrund) – der Kern schickt höchstens alle 30 s.
    private func startTracking() {
        guard !tracking else { return }
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        tracking = true
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.pausesLocationUpdatesAutomatically = false
        manager.startUpdatingLocation()
    }

    private func stopTracking() {
        guard tracking else { return }
        tracking = false
        if !watching { manager.stopUpdatingLocation() }
        manager.allowsBackgroundLocationUpdates = false
    }

    /// Solange der Auslöser offen ist: Standort laufend, damit er beim Auslösen schon da ist (fragt beim ersten Mal nach der Erlaubnis).
    func watchLocation() {
        guard !watching else { return }
        watching = true
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        manager.startUpdatingLocation()
        Task { locationOff = await Task.detached { !CLLocationManager.locationServicesEnabled() }.value }
    }

    func unwatchLocation() {
        guard watching else { return }
        watching = false
        if !tracking { manager.stopUpdatingLocation() }
    }

    /// „Erlauben“: fragen, solange iOS das noch zulässt, sonst in die Einstellungen der App.
    func grantLocation() {
        if manager.authorizationStatus == .notDetermined {
            manager.requestWhenInUseAuthorization()
        } else if let url = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(url)
        }
    }

    /// Für die Alarm-Ansicht: eigene Position (Entfernung, Richtung).
    func locateMe() {
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        manager.requestLocation()
    }

    var locationAllowed: Bool {
        locationStatus == .authorizedWhenInUse || locationStatus == .authorizedAlways
    }

    private func currentLocation(timeout: TimeInterval) async -> CLLocation? {
        if let here, Date().timeIntervalSince(here.timestamp) < 30 { return here }
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        guard manager.authorizationStatus != .denied, manager.authorizationStatus != .restricted else { return nil }
        return await withCheckedContinuation { c in
            oneShot.append(c)
            manager.requestLocation()
            Task {
                try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
                self.finishOneShot(self.here)
            }
        }
    }

    private func finishOneShot(_ location: CLLocation?) {
        let waiting = oneShot
        oneShot = []
        for c in waiting { c.resume(returning: location) }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        MainActor.assumeIsolated {
            here = location
            finishOneShot(location)
            guard tracking, own != nil, location.horizontalAccuracy >= 0, let m = messenger else { return }
            let p = SosPosition(lat: location.coordinate.latitude, lon: location.coordinate.longitude, accuracy: Float(location.horizontalAccuracy))
            Task {
                let running = await m.updateSosLocation(p)
                if !running { SosController.shared.stopTracking() }
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        MainActor.assumeIsolated { finishOneShot(here) }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        MainActor.assumeIsolated {
            locationStatus = self.manager.authorizationStatus
            if locationAllowed && !oneShot.isEmpty { self.manager.requestLocation() }
            if locationAllowed && (watching || tracking) { self.manager.startUpdatingLocation() }
            Task { locationOff = await Task.detached { !CLLocationManager.locationServicesEnabled() }.value }
        }
    }
}
