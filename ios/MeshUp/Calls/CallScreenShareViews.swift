import MeshUpCore
import SwiftUI

/// Zoom-Stufen der eigenen Kamera wie in der Kamera-App: „0,5× · 1× · 2× · 3×“ – Weitwinkel, Hauptkamera, Ausschnitt bzw.
/// Tele, je nachdem, was die laufende Kamera hergibt (ZoomSteps der App). Ohne Auswahl bzw. beim Teilen des Bildschirms nichts.
struct ZoomStepsPill: View {
    let state: CallState
    @State private var calls = CallController.shared

    static func shown(_ s: CallState) -> Bool {
        s.cameraWanted && !s.videoBlocked && !s.screenSharing && s.phase != .ended && s.zoomSteps.count > 1
    }

    var body: some View {
        if Self.shown(state) {
            let current = CameraZoom.nearest(state.zoomSteps, zoom: state.zoom)
            HStack(spacing: 4) {
                ForEach(state.zoomSteps, id: \.self) { step in
                    let on = step == current
                    let label = CameraZoom.label(step)
                    Button {
                        Task { await calls.setZoom(step) }
                    } label: {
                        Text(verbatim: label)
                            .font(.caption.weight(on ? .bold : .medium))
                            .frame(width: 40, height: 40)
                            .background(Circle().fill(on ? Color.white : Color.clear))
                            .foregroundStyle(on ? Color.black : Color.white)
                    }
                    .accessibilityLabel(Text("Zoom \(label)"))
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(4)
            .background(Capsule().fill(Color.black.opacity(0.45)))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("call.zoom")
        }
    }
}

/// „Bildschirm teilen“ bzw. „Teilen beenden“ (ShareScreenButton der App): im Videoanruf, erst im Gespräch. Mit
/// Broadcast-Erweiterung zur Wahl „Nur MeshUp“ oder „Ganzer Bildschirm“.
struct ScreenShareButton: View {
    let state: CallState
    @State private var choosing = false

    private var enabled: Bool { state.video && !state.videoBlocked && state.phase == .connected }

    var body: some View {
        Button {
            if state.screenSharing {
                ScreenShare.shared.stop()
            } else if ScreenShare.shared.broadcastAvailable {
                choosing = true
            } else {
                ScreenShare.shared.startInApp()
            }
        } label: {
            Image(systemName: state.screenSharing ? "rectangle.on.rectangle.slash" : "rectangle.on.rectangle")
                .font(.title2)
                .frame(width: 60, height: 60)
                .background(Circle().fill(state.screenSharing ? Color.white : Color.white.opacity(0.18)))
                .foregroundStyle(state.screenSharing ? Color.black : Color.white)
        }
        .disabled(!enabled && !state.screenSharing)
        .opacity(enabled || state.screenSharing ? 1 : 0.4)
        .accessibilityLabel(Text(state.screenSharing ? "Teilen beenden" : "Bildschirm teilen"))
        .accessibilityIdentifier("call.shareScreen")
        .confirmationDialog("Bildschirm teilen", isPresented: $choosing, titleVisibility: .visible) {
            Button("Nur MeshUp") { ScreenShare.shared.startInApp() }
            Button("Ganzer Bildschirm") {
                // Erst den Dialog schließen lassen, dann das Auswahlfeld des Systems.
                Task {
                    try? await Task.sleep(nanoseconds: 400_000_000)
                    ScreenShare.shared.startBroadcast()
                }
            }
            Button("Abbrechen", role: .cancel) {}
        }
    }
}

/// „Du teilst deinen Bildschirm · Teilen beenden“ über dem Anrufbildschirm (ScreenSharingPill der App).
struct ScreenSharingPill: View {
    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "rectangle.on.rectangle").font(.footnote)
            Text("Du teilst deinen Bildschirm").font(.subheadline)
            Button("Teilen beenden") { ScreenShare.shared.stop() }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color(red: 1, green: 0.54, blue: 0.5))
                .padding(.horizontal, 8)
                .padding(.vertical, 4)
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .padding(.vertical, 6)
        .background(Capsule().fill(Color.black.opacity(0.55)))
    }
}
