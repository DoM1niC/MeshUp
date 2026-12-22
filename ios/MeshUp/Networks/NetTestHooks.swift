#if DEBUG
import Foundation
import MeshUpCore

/// Nur für UI-Tests (Debug): `-MeshUpNetTestBridge YES` koppelt nach der Einrichtung eine erfundene Bridge (NetTestBridge im Kern)
/// – Gruppe „Familie“, Community „Verein“, Einladung in den „Chor“ – ohne Netz und ohne echte Konten.
enum NetTestHooks {
    @MainActor
    static func start() {
        guard UserDefaults.standard.bool(forKey: "MeshUpNetTestBridge") else { return }
        Task { @MainActor in
            while AppModel.shared.messenger == nil { try? await Task.sleep(nanoseconds: 200_000_000) }
            guard let m = AppModel.shared.messenger, let bridge = try? NetTestBridge(phone: m) else { return }
            Task.detached { await bridge.run() }
        }
    }
}
#endif
