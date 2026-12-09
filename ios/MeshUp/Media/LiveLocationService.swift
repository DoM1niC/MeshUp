import CoreLocation
import Foundation
import MeshUpCore
import Observation

/// Standort für Nachrichten: einmal die aktuelle Position, und eigene Live-Standorte weiter senden (LocationFixes der App:
/// neue Position, wenn mindestens max(25 m, Genauigkeit) bewegt und 15 s vergangen sind, sonst alle 120 s ein Lebenszeichen).
/// Läuft im Hintergrund weiter (Hintergrundmodus „location“, blauer Hinweis in der Statusleiste), endet von selbst.
@MainActor
@Observable
final class LiveLocationService: NSObject, CLLocationManagerDelegate {
    static let minDistance: CLLocationDistance = 25
    static let minInterval: TimeInterval = 15
    static let heartbeat: TimeInterval = 120

    private let manager = CLLocationManager()
    private(set) var last: CLLocation?
    private(set) var sharing = false
    private var sent = [String: (location: CLLocation, at: Date)]()
    private var oneShot = [CheckedContinuation<CLLocation?, Never>]()
    private weak var model: AppModel?
    private var ticker: Timer?

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
    }

    var authorized: Bool {
        manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways
    }

    /// Aktuelle Position (höchstens 15 s warten); nil = nicht erlaubt bzw. keine.
    func current() async -> CLLocation? {
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        if let last, Date().timeIntervalSince(last.timestamp) < 30 { return last }
        return await withCheckedContinuation { c in
            oneShot.append(c)
            manager.requestLocation()
            Task {
                try? await Task.sleep(nanoseconds: 15_000_000_000)
                self.finishOneShot(self.last)
            }
        }
    }

    private func finishOneShot(_ location: CLLocation?) {
        let waiting = oneShot
        oneShot = []
        for c in waiting { c.resume(returning: location) }
    }

    /// Eigene Live-Standorte (wieder) senden, solange einer läuft.
    func resume(model: AppModel) {
        self.model = model
        guard !sharing else { return }
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        sharing = true
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.pausesLocationUpdatesAutomatically = false
        manager.startUpdatingLocation()
        ticker = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { _ = Task { await self?.tick(nil) } }
        }
    }

    private func stopSharing() {
        sharing = false
        ticker?.invalidate()
        ticker = nil
        sent = [:]
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
    }

    /// Je laufendem Live-Standort: senden, wenn bewegt und genug Zeit vergangen ist bzw. das Lebenszeichen fällig ist.
    private func tick(_ fresh: CLLocation?) async {
        guard sharing, let model else { return }
        let active = await model.activeLiveLocations()
        if active.isEmpty {
            stopSharing()
            return
        }
        guard let location = fresh ?? last else { return }
        let now = Date()
        for s in active {
            if let prev = sent[s.messageId] {
                let moved = location.distance(from: prev.location) >= max(LiveLocationService.minDistance, location.horizontalAccuracy)
                let since = now.timeIntervalSince(prev.at)
                guard (moved && since >= LiveLocationService.minInterval) || since >= LiveLocationService.heartbeat else { continue }
            }
            sent[s.messageId] = (location, now)
            await model.updateLiveLocation(s.messageId, chat: s.chat, location)
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        MainActor.assumeIsolated {
            last = location
            finishOneShot(location)
            Task { await tick(location) }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        MainActor.assumeIsolated { finishOneShot(last) }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        MainActor.assumeIsolated {
            if authorized && !oneShot.isEmpty { self.manager.requestLocation() }
        }
    }
}
