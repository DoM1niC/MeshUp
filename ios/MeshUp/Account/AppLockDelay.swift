import MeshUpCore
import SwiftUI

/// „Automatisch sperren“ der App-Sperre (applock_after der App): wann AppModel.scenePhaseChanged sperrt. Die Regel steht in
/// MeshUpCore (Privacy/AppLockPolicy.swift); hier nur die Uhr (läuft im Ruhezustand des Geräts weiter) und die Einstellung.
@MainActor
enum AppLockTimer {
    private static let key = "appLockAfterMs"
    private static var policy = AppLockPolicy()
    private static let start = ContinuousClock.now

    /// Gewählte Frist in ms (0 = sofort) – nur auf diesem Gerät, wie in der App.
    static var afterMs: Int64 {
        get { AppLockPolicy.clamp(Int64(UserDefaults.standard.integer(forKey: key))) }
        set { UserDefaults.standard.set(Int(AppLockPolicy.clamp(newValue)), forKey: key) }
    }

    /// Vordergrund bzw. Hintergrund: true = jetzt sperren.
    static func shouldLock(active: Bool, enabled: Bool) -> Bool {
        let now = Int64((ContinuousClock.now - start) / .milliseconds(1))
        return active ? policy.onForeground(now: now, enabled: enabled, afterMs: afterMs)
            : policy.onBackground(now: now, enabled: enabled, afterMs: afterMs)
    }
}

/// Einstellungen → App-Sperre: „Automatisch sperren“, nur mit eingeschalteter Sperre.
struct AppLockDelayPicker: View {
    @Environment(AppModel.self) private var model
    @State private var after = AppLockTimer.afterMs

    var body: some View {
        if model.lockSetting {
            Picker("Automatisch sperren", selection: $after) {
                Text("Sofort").tag(Int64(0))
                Text("Nach 1 Minute").tag(Int64(60_000))
                Text("Nach 30 Minuten").tag(Int64(1_800_000))
            }
            .accessibilityIdentifier("settings.appLockAfter")
            .onChange(of: after) { _, v in AppLockTimer.afterMs = v }
        }
    }
}
