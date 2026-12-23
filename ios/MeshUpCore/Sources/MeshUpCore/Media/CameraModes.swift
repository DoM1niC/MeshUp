import Foundation

/// Modi der eigenen Kamera in der Reihenfolge unten („Video · Foto · Videonotiz“, ui/camera/CameraModes.kt der App).
public enum CameraMode: Sendable, Hashable, CaseIterable, Identifiable {
    case video, photo, videoNote

    public var id: Self { self }
}

/// Blitz beim Foto: aus, an, automatisch – der Knopf schaltet reihum.
public enum PhotoFlash: Sendable, Hashable, CaseIterable {
    case off, on, auto

    public var next: PhotoFlash {
        switch self {
        case .off: return .on
        case .on: return .auto
        case .auto: return .off
        }
    }
}

/// Regeln der Kamera ohne Gerät – prüfbar: welche Modi es wo gibt, Wechsel per Wischen, was der Lichtknopf schaltet, Zeitanzeige.
public enum CameraModes {
    /// Was der Knopf oben rechts schaltet: nichts, den Blitz, die Taschenlampe oder vorn das Licht vom Bildschirm.
    public enum Light: Sendable, Equatable { case none, flash, torch, screen }

    /// Videonotizen: höchstens eine Minute; kürzere Aufnahmen gelten als Versehen (VideoNote der App).
    public static let maxNoteMs = 60_000
    public static let minRecordingMs = 1_000

    /// Modi für einen Chat: Foto immer, Video und Videonotiz nur, wenn Videos dort gehen.
    public static func forChat(videos: Bool, notes: Bool) -> [CameraMode] {
        (videos ? [.video] : []) + [.photo] + (videos && notes ? [.videoNote] : [])
    }

    /// Status: Foto und Video (die Längenregeln gelten danach im Editor).
    public static let status: [CameraMode] = [.video, .photo]

    /// Gewünschter Startmodus, wenn es ihn hier gibt – sonst Foto bzw. der erste.
    public static func initial(_ modes: [CameraMode], wanted: CameraMode) -> CameraMode {
        modes.contains(wanted) ? wanted : modes.contains(.photo) ? .photo : modes.first ?? .photo
    }

    /// Nach links gewischt ([step] = +1) bzw. nach rechts (−1): der Nachbar in der Reihe, am Rand bleibt es.
    public static func step(_ modes: [CameraMode], from current: CameraMode, by step: Int) -> CameraMode {
        guard let i = modes.firstIndex(of: current) else { return current }
        return modes[min(max(0, i + step), modes.count - 1)]
    }

    /// Videonotizen nimmt man mit der Frontkamera auf, Fotos und Videos mit der hinteren.
    public static func startsFront(_ mode: CameraMode) -> Bool { mode == .videoNote }

    /// Vorn in jedem Modus Licht vom Bildschirm (weißer Rahmen bei voller Helligkeit); hinten nur mit LED: beim Foto der Blitz,
    /// sonst die Taschenlampe.
    public static func light(_ mode: CameraMode, front: Bool, hasFlash: Bool) -> Light {
        if front { return .screen }
        guard hasFlash else { return .none }
        return mode == .photo ? .flash : .torch
    }

    /// Zeit in der Pille oben: „00:05“, ab einer Stunde „1:02:03“.
    public static func clock(ms: Int) -> String {
        let s = max(0, ms) / 1000
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%02d:%02d", s / 60, s % 60)
    }

    /// Waagerecht deutlich weiter als [swipe] und klar mehr als senkrecht: −1 nach rechts, +1 nach links, sonst 0.
    public static func swipe(dx: Double, dy: Double, swipe: Double) -> Int {
        guard abs(dx) >= swipe, abs(dx) > abs(dy) * 1.5 else { return 0 }
        return dx < 0 ? 1 : -1
    }
}
