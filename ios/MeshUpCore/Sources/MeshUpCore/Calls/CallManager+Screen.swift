import Foundation

/// Zoom der eigenen Kamera und Bildschirm teilen (CallManager.setZoom, onZoomSteps, startScreenShare, stopScreenShare der App).
/// Die Aufnahme selbst macht die App (ReplayKit); hier nur der Stand und das Profil: Beim Teilen läuft statt der Kamera der
/// Bildschirm mit VideoProfile.screen, die Bilder tragen FLAG_SCREEN (die Gegenseite zeigt sie ganz), und die Gegenseite wird
/// neu eingestellt (VIDEO_ON mit neuem Bild).
extension CallManager {
    /// Zoom der eigenen Kamera (CallState.zoom): eine der Stufen – Weitwinkel, Hauptkamera, Tele.
    public func setZoom(_ zoom: Float) async {
        guard let s = state, s.zoom != zoom, zoom.isFinite, zoom > 0 else { return }
        await update { $0.zoom = zoom }
        // Anderer Ausschnitt, womöglich ein anderes Objektiv: wie beim Kamerawechsel mit einem Schlüsselbild weiter.
        media.requestKeyframe()
    }

    /// Die laufende Kamera meldet ihre Zoom-Stufen (App: Calls/CallVideo.swift).
    public func onZoomSteps(_ steps: [Float]) async {
        guard let s = state, s.zoomSteps != steps else { return }
        await update { $0.zoomSteps = steps }
    }

    /// Bildschirm teilen an bzw. aus (nur im Videoanruf, nicht nach dem Ende). Die App meldet aus, wenn die Aufnahme endet.
    public func setScreenSharing(_ on: Bool) async {
        guard let s = state, s.screenSharing != on else { return }
        if on && (!s.video || s.phase == .ended) { return }
        // Gegenseite neu einstellen: anderes Bild, andere Größe.
        cameraAnnounced = nil
        await update { $0.screenSharing = on }
        media.requestKeyframe()
    }
}
