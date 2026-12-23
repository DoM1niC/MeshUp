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
    /// Über dem Bild der Gegenseite blenden sich Name und Knöpfe nach fünf Sekunden aus; ein Tipp holt sie zurück.
    @State private var controlsShown = true
    @State private var touched = 0
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver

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
        let shown = controlsShown || !remoteVisible(s)
        return ZStack {
            background(s)
                .contentShape(Rectangle())
                .onTapGesture {
                    guard remoteVisible(s) else { return }
                    withAnimation(.easeInOut(duration: 0.2)) { controlsShown.toggle() }
                }
            VStack(spacing: 0) {
                header(s, now: now)
                    .opacity(shown ? 1 : 0)
                    .allowsHitTesting(shown)
                if showsGrid(s) {
                    ScrollView {
                        GroupCallGrid(state: s, myKey: AppModel.shared.myKey, myName: AppModel.shared.myName)
                            .padding(.top, 12)
                    }
                } else {
                    Spacer().allowsHitTesting(false)
                }
                prompts(s)
                controls(s)
                    .opacity(shown ? 1 : 0)
                    .allowsHitTesting(shown)
                    .simultaneousGesture(TapGesture().onEnded { touched += 1 })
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
        .persistentSystemOverlays(shown ? .automatic : .hidden)
        // Mit VoiceOver bleibt alles stehen, sonst wären die Knöpfe nicht zu finden.
        .task(id: HideKey(remote: remoteVisible(s), shown: controlsShown, touched: touched, voiceOver: voiceOver)) {
            guard remoteVisible(s), !voiceOver else {
                controlsShown = true
                return
            }
            guard controlsShown else { return }
            try? await Task.sleep(for: .seconds(5))
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.4)) { controlsShown = false }
        }
        .sheet(isPresented: $inviting) { GroupInviteSheet(state: s).preferredColorScheme(nil) }
    }

    private struct HideKey: Hashable {
        let remote: Bool
        let shown: Bool
        let touched: Int
        let voiceOver: Bool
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
                        Text(s.videoBlocked ? "Kein Video über Bluetooth – nur Ton" : s.remotePaused ? "Video pausiert" : "Kamera aus")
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
                    Image(systemName: "chevron.down").font(.title3.weight(.semibold)).frame(width: 44, height: 44)
                        .glassSurface(Circle(), interactive: true)
                }
                .buttonStyle(.plain)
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
                if s.phase == .incoming || s.phase == .ended {
                    Color.clear.frame(width: 44, height: 44)
                } else {
                    Button {
                        calls.presented = false
                        AppLinks.open(chat: s.conversationId)
                    } label: {
                        Image(systemName: "bubble.left.fill").font(.body.weight(.semibold)).frame(width: 44, height: 44)
                            .glassSurface(Circle(), interactive: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Chat öffnen")
                    .accessibilityIdentifier("call.openChat")
                }
            }
            if !remoteVisible(s) {
                ChatAvatarView(id: s.conversationId, name: s.name, size: showsGrid(s) ? 56 : 110)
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
            if s.held, s.phase != .ended { heldCard }
            if let notice = calls.notice {
                Text(notice)
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .glassSurface(RoundedRectangle(cornerRadius: 18))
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
                            .quietButton()
                            .accessibilityLabel("Video ablehnen")
                        Button("Wechseln") { Task { await calls.answerVideo(true) } }
                            .prominentButton()
                            .accessibilityLabel("Zu Video wechseln")
                    }
                }
                .padding(16)
                .glassSurface(RoundedRectangle(cornerRadius: 24))
            case .waiting:
                HStack(spacing: 12) {
                    Text("Warte auf \(s.name) …").font(.subheadline)
                    Button("Abbrechen") { Task { await calls.toggleCamera() } }.quietButton()
                }
                .padding(12)
                .glassSurface(RoundedRectangle(cornerRadius: 24))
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
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .glassSurface(Capsule())
    }

    /// iOS hält den Anruf, weil ich ein anderes Gespräch angenommen habe: Hinweis mit „Fortsetzen“.
    private var heldCard: some View {
        VStack(spacing: 14) {
            Image(systemName: "pause.fill").font(.title3).frame(width: 44, height: 44).background(.white.opacity(0.18), in: Circle())
            Text("Gehalten, solange du ein anderes Gespräch führst").font(.headline).multilineTextAlignment(.center)
            Button { calls.resume() } label: { Text("Fortsetzen").frame(maxWidth: .infinity) }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .tint(.green)
                .accessibilityIdentifier("call.resume")
        }
        .padding(20)
        .frame(maxWidth: 420)
        .glassSurface(RoundedRectangle(cornerRadius: 28))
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
                            .accessibilityAddTraits(calls.speaker ? .isSelected : [])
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
                .foregroundStyle(on ? Color.black : Color.white)
                .callButtonSurface(on: on)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
        .sensoryFeedback(.selection, trigger: on)
    }

    private func round(_ icon: String, label: LocalizedStringKey, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.title)
                .frame(width: 72, height: 72)
                .foregroundStyle(.white)
                .glassSurface(Circle(), tint: tint, interactive: true)
        }
        .buttonStyle(.plain)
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

extension View {
    /// Runder Knopf im Anruf: Glas über dem Bild, eingeschaltet weiß gefüllt (wie in der Telefon-App).
    @ViewBuilder
    func callButtonSurface(on: Bool) -> some View {
        if on { background(.white, in: Circle()) } else { glassSurface(Circle(), interactive: true) }
    }
}

/// Audioausgabe wählen (Bluetooth, AirPods, Lautsprecher) – das System-Auswahlfeld.
struct AudioRouteButton: View {
    let label: String

    var body: some View {
        RoutePicker()
            .frame(width: 60, height: 60)
            .callButtonSurface(on: false)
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

/// Leiste „Zurück zum Anruf“, solange der Anrufbildschirm verkleinert ist (OngoingCallBar.kt der App): Name und Dauer, stumm,
/// auflegen. Ab iOS 26.1 sitzt sie als Zusatz über den Reitern ([plain]: das System zeichnet die Fläche), davor und im Chat (dort
/// ohne Reiter) oben.
struct OngoingCallBar: View {
    var plain = false
    @State private var calls = CallController.shared

    var body: some View {
        if let s = calls.state, !calls.presented {
            if plain {
                content(s)
            } else {
                content(s)
                    .padding(.vertical, 6)
                    .glassSurface(Capsule(), interactive: true)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
            }
        }
    }

    private func content(_ s: CallState) -> some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            HStack(spacing: 10) {
                Image(systemName: s.video ? "video.fill" : "phone.fill")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 30, height: 30)
                    .background(.green.gradient, in: Circle())
                VStack(alignment: .leading, spacing: 0) {
                    Text(s.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(CallText.banner(s, now: context.date)).font(.caption).monospacedDigit().foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
                // Anfrage, zu Video zu wechseln, auch in der verkleinerten Leiste beantworten.
                if !s.video, s.videoRequest == .received, s.phase != .ended {
                    Button("Ablehnen") { Task { await calls.answerVideo(false) } }.buttonStyle(.bordered).controlSize(.small)
                    Button("Wechseln") { Task { await calls.answerVideo(true) } }.buttonStyle(.borderedProminent).controlSize(.small)
                } else if s.phase != .ended {
                    Button { calls.setMuted(!s.muted) } label: {
                        Image(systemName: s.muted ? "mic.slash.fill" : "mic.fill")
                            .foregroundStyle(s.muted ? AnyShapeStyle(.red) : AnyShapeStyle(.primary))
                            .frame(width: 36, height: 36)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(s.muted ? "Stummschaltung aufheben" : "Stumm")
                    .accessibilityIdentifier("call.bar.mute")
                    Button { calls.hangUp() } label: {
                        Image(systemName: "phone.down.fill").font(.system(size: 13)).foregroundStyle(.white).frame(width: 36, height: 30).background(.red, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Auflegen")
                    .accessibilityIdentifier("call.bar.hangUp")
                }
            }
            .padding(.horizontal, 12)
            .contentShape(Rectangle())
            .onTapGesture { calls.presented = true }
            .accessibilityElement(children: .contain)
            .accessibilityAction(named: "Zurück zum Anruf") { calls.presented = true }
            .accessibilityIdentifier("call.bar")
        }
    }
}

extension View {
    /// Laufender Anruf als Zusatz über den Reitern (ab iOS 26.1), dazu zieht sich die Reiterleiste beim Lesen zusammen – an der TabView.
    @ViewBuilder
    func callAccessory() -> some View {
        if #available(iOS 26.1, *) { modifier(CallAccessory()) } else { self }
    }

    /// Im Chat gibt es keine Reiter: dort steht die Leiste des laufenden Anrufs oben (davor zeigt sie [callScreen] überall).
    @ViewBuilder
    func callBarWithoutTabs() -> some View {
        if #available(iOS 26.1, *) { topBar { OngoingCallBar() } } else { self }
    }
}

@available(iOS 26.1, *)
private struct CallAccessory: ViewModifier {
    @State private var calls = CallController.shared

    func body(content: Content) -> some View {
        content
            .tabBarMinimizeBehavior(.onScrollDown)
            .tabViewBottomAccessory(isEnabled: calls.state != nil && !calls.presented) { OngoingCallBar(plain: true) }
    }
}

/// Laufende Notrufe anderer (SosAlertsBanner der App): rot über allem, bis sie enden – antippen öffnet sie wieder.
private struct SosAlertsBanner: View {
    @State private var sos = SosController.shared

    var body: some View {
        VStack(spacing: 0) {
            ForEach(sos.incoming.filter(\.active).prefix(3)) { r in
                Button { sos.alertId = r.id } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "sos").font(.title3.weight(.heavy))
                        VStack(alignment: .leading, spacing: 0) {
                            Text("Notruf von \(r.name)").font(.subheadline.bold()).lineLimit(1)
                            Text(r.text ?? CallText.when(r.receivedAt)).font(.caption).opacity(0.9).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        Text("Ansehen").font(.subheadline.weight(.semibold))
                    }
                    .foregroundStyle(.white)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(.red)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("sos.banner")
            }
        }
    }
}

extension View {
    /// Anrufe über der App: laufende Notrufe und (vor iOS 26.1) die Leiste „Zurück zum Anruf“ oben, Anrufbildschirm als Vollbild, Hinweise.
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
            .safeAreaInset(edge: .top, spacing: 0) {
                VStack(spacing: 0) {
                    SosAlertsBanner()
                    if #unavailable(iOS 26.1) { OngoingCallBar() }
                }
            }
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
