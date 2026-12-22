import AVFoundation
import AVKit
import MeshUpCore
import SwiftUI

/// Anrufbildschirm (CallUi der App): Name, Zustand, im Videoanruf das Bild der Gegenseite und das eigene als verschiebbares
/// kleines Fenster; unten Stumm, Lautsprecher bzw. Audioausgabe, Video, Kamera wechseln, Auflegen – eingehend Annehmen und
/// Ablehnen. Dazu die Hinweise beim Wechsel zu Video. Im Gruppenanruf Kacheln aller Teilnehmer ([GroupCallGrid]) und
/// „Einladen“; im Netz-Anruf „Ton über deine Bridge“.
struct CallView: View {
    @State private var calls = CallController.shared
    @State private var selfOffset = CGSize.zero
    @State private var dragStart = CGSize.zero
    @State private var inviting = false

    var body: some View {
        if let s = calls.state {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                content(s, now: context.date)
            }
            .onAppear { calls.setVisible(true) }
            .onDisappear { calls.setVisible(false) }
        } else {
            Color.black.ignoresSafeArea()
                .onAppear { calls.presented = false }
        }
    }

    private func content(_ s: CallState, now: Date) -> some View {
        ZStack {
            background(s)
            VStack(spacing: 0) {
                header(s, now: now)
                if showsGrid(s) {
                    ScrollView {
                        GroupCallGrid(state: s, myKey: AppModel.shared.myKey, myName: AppModel.shared.myName)
                            .padding(.top, 12)
                    }
                } else {
                    Spacer()
                }
                prompts(s)
                controls(s)
            }
            .padding(.bottom, 24)
            if s.cameraWanted && !showsGrid(s) {
                selfView(s)
            }
        }
        .foregroundStyle(.white)
        // Auswahlfeld „Übertragung starten“ für „Ganzer Bildschirm“ (Calls/ScreenShare.swift), unsichtbar.
        .background(alignment: .topLeading) { BroadcastPickerHost().frame(width: 1, height: 1) }
        .preferredColorScheme(.dark)
        .statusBarHidden(remoteVisible(s))
        .sheet(isPresented: $inviting) { GroupInviteSheet(state: s).preferredColorScheme(nil) }
    }

    /// Gruppenanruf, in dem ich bin: Kacheln statt eines großen Bildes.
    private func showsGrid(_ s: CallState) -> Bool {
        s.group && s.phase != .incoming && s.phase != .ended
    }

    private func remoteVisible(_ s: CallState) -> Bool {
        !s.group && s.video && s.remoteCameraOn && calls.remoteSize != nil && (s.phase == .connected || s.phase == .reconnecting)
    }

    @ViewBuilder
    private func background(_ s: CallState) -> some View {
        if remoteVisible(s) {
            RemoteVideoView(remote: calls.video.remote, size: calls.remoteSize, rotation: calls.remoteRotation)
                .ignoresSafeArea()
        } else {
            LinearGradient(colors: [Color(white: 0.16), Color(white: 0.05)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
                .overlay {
                    if s.video && s.phase == .connected && !s.group {
                        Text(s.remotePaused ? "Video pausiert" : "Kamera aus")
                            .font(.footnote)
                            .foregroundStyle(.white.opacity(0.7))
                            .offset(y: 90)
                    }
                }
        }
    }

    private func header(_ s: CallState, now: Date) -> some View {
        VStack(spacing: 8) {
            HStack {
                Button { calls.presented = false } label: {
                    Image(systemName: "chevron.down").font(.title3.weight(.semibold)).padding(12)
                }
                .accessibilityLabel("Anruf verkleinern")
                Spacer()
                Group {
                    if let bridge = CallText.bridge(s) {
                        Label(bridge, systemImage: "point.3.connected.trianglepath.dotted")
                    } else {
                        Label("Ende-zu-Ende-verschlüsselt", systemImage: "lock.fill")
                    }
                }
                .font(.caption)
                .foregroundStyle(.white.opacity(0.7))
                Spacer()
                Color.clear.frame(width: 44, height: 44)
            }
            if !remoteVisible(s) {
                AvatarView(key: s.conversationId, name: s.name, size: showsGrid(s) ? 56 : 110)
                    .padding(.top, showsGrid(s) ? 0 : 24)
            }
            Text(s.name).font(.title.weight(.semibold)).lineLimit(1).shadow(radius: remoteVisible(s) ? 4 : 0)
            Text(CallText.status(s, now: now))
                .font(.callout)
                .monospacedDigit()
                .foregroundStyle(.white.opacity(0.8))
                .shadow(radius: remoteVisible(s) ? 4 : 0)
            if s.phase == .connected, let via = CallText.detail(s) {
                Text(via).font(.caption).foregroundStyle(.white.opacity(0.6))
            }
            if calls.waitingForOffer && s.phase != .connected {
                ProgressView().tint(.white)
            }
            if s.screenSharing && s.phase == .connected {
                ScreenSharingPill()
            }
        }
        .padding(.horizontal)
    }

    /// Wechsel zu Video: Anfrage beantworten, auf Antwort warten, Hinweise.
    @ViewBuilder
    private func prompts(_ s: CallState) -> some View {
        VStack(spacing: 10) {
            if let notice = calls.notice {
                Text(notice)
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .padding(10)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12))
                    .task(id: notice) {
                        try? await Task.sleep(nanoseconds: 4_000_000_000)
                        if calls.notice == notice { calls.notice = nil }
                    }
            }
            switch s.videoSwitch {
            case .answer:
                VStack(spacing: 10) {
                    Text("\(s.name) möchte zu einem Videoanruf wechseln").font(.subheadline).multilineTextAlignment(.center)
                    HStack(spacing: 16) {
                        Button("Ablehnen") { Task { await calls.answerVideo(false) } }
                            .buttonStyle(.bordered)
                            .accessibilityLabel("Video ablehnen")
                        Button("Wechseln") { Task { await calls.answerVideo(true) } }
                            .buttonStyle(.borderedProminent)
                            .accessibilityLabel("Zu Video wechseln")
                    }
                }
                .padding(14)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
            case .waiting:
                HStack(spacing: 12) {
                    Text("Warte auf \(s.name) …").font(.subheadline)
                    Button("Abbrechen") { Task { await calls.toggleCamera() } }.buttonStyle(.bordered)
                }
                .padding(12)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
            default:
                EmptyView()
            }
            switch s.videoNotice {
            case .declined: noticeText("Video abgelehnt – weiter als Sprachanruf")
            case .expired: noticeText("Keine Antwort – weiter als Sprachanruf")
            case nil: EmptyView()
            }
        }
        .padding(.horizontal)
        .padding(.bottom, 16)
    }

    private func noticeText(_ text: LocalizedStringKey) -> some View {
        Text(text)
            .font(.footnote)
            .padding(10)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12))
    }

    @ViewBuilder
    private func controls(_ s: CallState) -> some View {
        if s.phase == .incoming {
            HStack(spacing: 80) {
                round("phone.down.fill", label: "Ablehnen", tint: .red) { calls.hangUp() }
                round(s.video ? "video.fill" : "phone.fill", label: "Annehmen", tint: .green) { calls.accept() }
            }
        } else if s.phase == .ended {
            Text(CallText.end(s.end, net: s.net)).font(.headline).multilineTextAlignment(.center).padding(.bottom, 40)
        } else {
            VStack(spacing: 22) {
                ZoomStepsPill(state: s)
                HStack(spacing: 22) {
                    toggle(s.muted ? "mic.slash.fill" : "mic.fill", label: s.muted ? "Stummschaltung aufheben" : "Stumm", on: s.muted) {
                        calls.setMuted(!s.muted)
                    }
                    if let bt = calls.bluetooth {
                        AudioRouteButton(label: bt)
                    } else {
                        toggle("speaker.wave.2.fill", label: "Lautsprecher", on: calls.speaker) { calls.setSpeaker(!calls.speaker) }
                    }
                    toggle(s.video ? (s.cameraOn ? "video.fill" : "video.slash.fill") : "video.fill",
                           label: s.video ? (s.cameraOn ? "Kamera ausschalten" : "Kamera einschalten") : "Video",
                           on: s.video ? s.cameraOn : s.videoRequest == .sent) {
                        Task { await calls.toggleCamera() }
                    }
                    if s.cameraWanted {
                        toggle("arrow.triangle.2.circlepath.camera.fill", label: "Kamera wechseln", on: false) {
                            Task { await calls.switchCamera() }
                        }
                    }
                    if showsGrid(s) {
                        toggle("person.badge.plus", label: "Zum Anruf einladen", on: false) { inviting = true }
                    }
                }
                if s.video {
                    // Bildschirm teilen links neben Auflegen; rechts frei, damit Auflegen in der Mitte bleibt.
                    HStack(spacing: 40) {
                        ScreenShareButton(state: s)
                        round("phone.down.fill", label: "Auflegen", tint: .red) { calls.hangUp() }
                        Color.clear.frame(width: 60, height: 60)
                    }
                } else {
                    round("phone.down.fill", label: "Auflegen", tint: .red) { calls.hangUp() }
                }
            }
        }
    }

    private func toggle(_ icon: String, label: LocalizedStringKey, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.title2)
                .frame(width: 60, height: 60)
                .background(Circle().fill(on ? Color.white : Color.white.opacity(0.18)))
                .foregroundStyle(on ? Color.black : Color.white)
        }
        .accessibilityLabel(Text(label))
    }

    private func round(_ icon: String, label: LocalizedStringKey, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.title)
                .frame(width: 72, height: 72)
                .background(Circle().fill(tint))
                .foregroundStyle(.white)
        }
        .accessibilityLabel(Text(label))
    }

    /// Eigenes Bild: kleines Fenster, mit dem Finger zu verschieben (springt in die nächste Ecke).
    private func selfView(_ s: CallState) -> some View {
        GeometryReader { geo in
            let size = CGSize(width: 110, height: 150)
            SelfPreview(session: calls.video.session)
                .frame(width: size.width, height: size.height)
                .clipShape(RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(.white.opacity(0.4), lineWidth: 1))
                .shadow(radius: 6)
                .position(x: geo.size.width - size.width / 2 - 16 + selfOffset.width, y: size.height / 2 + 70 + selfOffset.height)
                .gesture(
                    DragGesture()
                        .onChanged { v in
                            selfOffset = CGSize(width: dragStart.width + v.translation.width, height: dragStart.height + v.translation.height)
                        }
                        .onEnded { _ in
                            // In die nächste Ecke.
                            let left = geo.size.width - size.width - 32 + selfOffset.width < geo.size.width / 2 - size.width / 2
                            let down = selfOffset.height > geo.size.height / 2 - size.height
                            withAnimation(.spring) {
                                selfOffset = CGSize(width: left ? -(geo.size.width - size.width - 32) : 0,
                                                    height: down ? geo.size.height - size.height - 260 : 0)
                            }
                            dragStart = selfOffset
                        }
                )
                .onTapGesture(count: 2) { Task { await calls.switchCamera() } }
                .accessibilityLabel("Eigenes Bild")
        }
    }
}

/// Bild der Gegenseite (AVSampleBufferDisplayLayer), gedreht wie gesendet.
struct RemoteVideoView: UIViewRepresentable {
    let remote: RemoteVideo
    let size: CGSize?
    let rotation: Int

    func makeUIView(context: Context) -> RemoteVideoUIView {
        RemoteVideoUIView(layer: remote.layer)
    }

    func updateUIView(_ view: RemoteVideoUIView, context: Context) {
        view.rotation = rotation
        view.setNeedsLayout()
    }
}

final class RemoteVideoUIView: UIView {
    private let video: AVSampleBufferDisplayLayer
    var rotation = 0

    init(layer: AVSampleBufferDisplayLayer) {
        video = layer
        super.init(frame: .zero)
        backgroundColor = .black
        self.layer.addSublayer(layer)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let quarter = (rotation / 90) % 2 != 0
        video.setAffineTransform(.identity)
        video.bounds = CGRect(origin: .zero, size: quarter ? CGSize(width: bounds.height, height: bounds.width) : bounds.size)
        video.position = CGPoint(x: bounds.midX, y: bounds.midY)
        video.setAffineTransform(CGAffineTransform(rotationAngle: CGFloat(rotation) * .pi / 180))
        CATransaction.commit()
    }
}

/// Eigene Kamera als Vorschau (vorn gespiegelt, wie man sich kennt).
struct SelfPreview: UIViewRepresentable {
    let session: AVCaptureSession

    func makeUIView(context: Context) -> PreviewUIView {
        let v = PreviewUIView()
        v.preview.session = session
        v.preview.videoGravity = .resizeAspectFill
        return v
    }

    func updateUIView(_ view: PreviewUIView, context: Context) {}
}

final class PreviewUIView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    // swiftlint:disable:next force_cast
    var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    private var coordinator: AVCaptureDevice.RotationCoordinator?
    private var observation: NSKeyValueObservation?

    override func layoutSubviews() {
        super.layoutSubviews()
        // Aufrecht wie der Bildschirm: Drehung vom Koordinator der aktiven Kamera.
        let device = (preview.session?.inputs.first as? AVCaptureDeviceInput)?.device
        if let device, coordinator?.device != device {
            let c = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: preview)
            coordinator = c
            observation = c.observe(\.videoRotationAngleForHorizonLevelPreview, options: [.initial, .new]) { [weak self] c, _ in
                let angle = c.videoRotationAngleForHorizonLevelPreview
                DispatchQueue.main.async {
                    if let connection = self?.preview.connection, connection.isVideoRotationAngleSupported(angle) {
                        connection.videoRotationAngle = angle
                    }
                }
            }
        }
    }
}

/// Audioausgabe wählen (Bluetooth, AirPods, Lautsprecher) – das System-Auswahlfeld.
struct AudioRouteButton: View {
    let label: String

    var body: some View {
        RoutePicker()
            .frame(width: 60, height: 60)
            .background(Circle().fill(Color.white.opacity(0.18)))
            .accessibilityLabel(Text("Audioausgabe: \(label)"))
    }

    private struct RoutePicker: UIViewRepresentable {
        func makeUIView(context: Context) -> AVRoutePickerView {
            let v = AVRoutePickerView()
            v.tintColor = .white
            v.activeTintColor = .white
            v.prioritizesVideoDevices = false
            return v
        }

        func updateUIView(_ view: AVRoutePickerView, context: Context) {}
    }
}

/// Leiste „Zurück zum Anruf“ über der App, solange der Anrufbildschirm verkleinert ist.
struct OngoingCallBar: View {
    @State private var calls = CallController.shared

    var body: some View {
        if let s = calls.state, !calls.presented {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                HStack(spacing: 10) {
                    Image(systemName: s.video ? "video.fill" : "phone.fill")
                    Text(s.name).fontWeight(.semibold).lineLimit(1)
                    Text(CallText.banner(s, now: context.date)).monospacedDigit().lineLimit(1)
                    Spacer()
                    // Anfrage, zu Video zu wechseln, auch in der verkleinerten Leiste beantworten.
                    if !s.video, s.videoRequest == .received, s.phase != .ended {
                        Button("Ablehnen") { Task { await calls.answerVideo(false) } }
                            .buttonStyle(.bordered).tint(.white).controlSize(.small)
                        Button("Wechseln") { Task { await calls.answerVideo(true) } }
                            .buttonStyle(.borderedProminent).tint(.white.opacity(0.3)).controlSize(.small)
                    }
                    if s.phase != .ended {
                        Button { calls.hangUp() } label: {
                            Image(systemName: "phone.down.fill").padding(6).background(Circle().fill(.red))
                        }
                        .accessibilityLabel("Auflegen")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Color.green.gradient)
                .contentShape(Rectangle())
                .onTapGesture { calls.presented = true }
                .accessibilityAddTraits(.isButton)
                .accessibilityHint("Zurück zum Anruf")
            }
        }
    }
}

extension View {
    /// Anrufe über der App: Leiste „Zurück zum Anruf“ oben, Anrufbildschirm als Vollbild, Hinweise.
    func callScreen() -> some View {
        modifier(CallScreenModifier())
    }
}

private struct CallScreenModifier: ViewModifier {
    @State private var calls = CallController.shared
    @State private var sos = SosController.shared

    func body(content: Content) -> some View {
        content
            // Notruf (Calls/SosView): auslösen bzw. eigener, empfangener im Vordergrund.
            .sheet(isPresented: $sos.showOwn) { SosView() }
            .sheet(item: Binding(get: { sos.alert }, set: { if $0 == nil { sos.close() } })) { r in
                SosAlertView(record: r).interactiveDismissDisabled()
            }
            .safeAreaInset(edge: .top, spacing: 0) { OngoingCallBar() }
            .fullScreenCover(isPresented: $calls.presented) { CallView() }
            .sheet(isPresented: Binding(get: { calls.groupStart != nil }, set: { if !$0 { calls.groupStart = nil } })) {
                if let groupId = calls.groupStart { GroupCallStartSheet(groupId: groupId) }
            }
            .alert("Anruf", isPresented: Binding(get: { calls.notice != nil && !calls.presented }, set: { if !$0 { calls.notice = nil } })) {
                Button("OK", role: .cancel) { calls.notice = nil }
            } message: {
                Text(calls.notice ?? "")
            }
    }
}
