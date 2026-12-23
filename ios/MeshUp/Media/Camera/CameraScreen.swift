import AVFoundation
import MeshUpCore
import SwiftUI
import UIKit

/// Zustand der eigenen Kamera (CameraScreen der App): Sucher, Licht, Zoom und eine laufende Aufnahme.
@MainActor
@Observable
final class CameraModel {
    enum Status { case starting, ready, denied, failed }

    let engine = CameraEngine()
    private(set) var status = Status.starting
    private(set) var info = CameraEngine.Info()
    var mode: CameraMode
    private(set) var flash = PhotoFlash.off
    private(set) var torch = false
    /// Vorn: Licht vom Bildschirm (weißer Rahmen bei voller Helligkeit, beim Foto kurz ganz weiß).
    private(set) var frontLight = false
    private(set) var zoom: CGFloat = 1
    /// Seit wann aufgenommen wird; nil = keine Aufnahme.
    private(set) var recordingSince: Date?
    /// Gedrückt halten im Foto-Modus nimmt gerade auf.
    private(set) var holding = false
    private(set) var capturing = false
    private(set) var screenFlash = false
    private(set) var hint: String?
    private(set) var note: CameraEngine.Take?
    /// Fotos und Videos mit der zuletzt gewählten Kamera (anfangs hinten), die Videonotiz vorn.
    private var mainFront = false
    /// Zwischen Antippen und Beginn der Aufnahme.
    private var starting = false
    private var hintTask: Task<Void, Never>?

    var recording: Bool { recordingSince != nil }
    var light: CameraModes.Light { CameraModes.light(mode, front: info.front, hasFlash: info.hasFlash) }
    /// Der Bildschirm leuchtet.
    var lit: Bool { info.front && frontLight }

    init(mode: CameraMode) { self.mode = mode }

    func open(videos: Bool) async {
        guard await CameraModel.allowed(.video) else {
            status = .denied
            return
        }
        // Fürs Halten-für-Video schon jetzt fragen: Mitten im Halten käme die Frage ungelegen.
        if videos { _ = await CameraModel.allowed(.audio) }
        engine.start(front: CameraModes.startsFront(mode)) { info in Task { @MainActor in self.apply(info) } }
    }

    private static func allowed(_ type: AVMediaType) async -> Bool {
        switch AVCaptureDevice.authorizationStatus(for: type) {
        case .authorized: return true
        case .notDetermined: return await AVCaptureDevice.requestAccess(for: type)
        default: return false
        }
    }

    func close() {
        setBright(false)
        UIApplication.shared.isIdleTimerDisabled = false
        engine.stop()
        SoundSources.shared.release()
    }

    private func apply(_ info: CameraEngine.Info) {
        self.info = info
        status = info.ready ? .ready : .failed
        zoom = 1
        torch = false
        setBright(lit)
    }

    func select(_ mode: CameraMode) {
        guard mode != self.mode, !recording, !starting else { return }
        self.mode = mode
        if torch { toggleTorch() }
        use(front: CameraModes.startsFront(mode) ? true : mainFront)
    }

    private func use(front: Bool) {
        guard front != info.front, info.canSwitch else { return }
        engine.setFront(front) { info in Task { @MainActor in self.apply(info) } }
    }

    func switchCamera() {
        guard !recording, !starting, info.canSwitch else { return }
        let front = !info.front
        if !CameraModes.startsFront(mode) { mainFront = front }
        use(front: front)
    }

    func switchLight() {
        switch light {
        case .none: break
        case .flash: flash = flash.next
        case .torch: toggleTorch()
        case .screen:
            frontLight.toggle()
            setBright(lit)
        }
    }

    private func toggleTorch() {
        torch.toggle()
        engine.setTorch(torch)
    }

    /// Bildschirm auf volle Helligkeit bzw. zurück auf die eingestellte.
    private func setBright(_ on: Bool) {
        let screen = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.screen }.first
        guard let screen else { return }
        if on, brightness == nil {
            brightness = screen.brightness
            screen.brightness = 1
        } else if !on, let old = brightness {
            screen.brightness = old
            brightness = nil
        }
    }
    private var brightness: CGFloat?

    func setZoom(_ zoom: CGFloat) {
        engine.setZoom(zoom) { set in Task { @MainActor in self.zoom = set } }
    }

    func show(_ text: String) {
        hint = text
        hintTask?.cancel()
        hintTask = Task {
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled else { return }
            hint = nil
        }
    }

    // ---------------------------------------------------------------- Aufnehmen

    func takePhoto(_ done: @escaping (UIImage) -> Void) {
        guard status == .ready, !capturing, !recording, !starting else { return }
        capturing = true
        Task {
            // Vorn mit Licht: Bildschirm ganz weiß, kurz nachbelichten lassen, dann auslösen.
            if lit {
                screenFlash = true
                try? await Task.sleep(for: .milliseconds(350))
            }
            let data: Data? = await withCheckedContinuation { c in engine.takePhoto(flash: info.front ? .off : flash) { c.resume(returning: $0) } }
            screenFlash = false
            let image = await Task.detached { data.flatMap(UIImage.init(data:)) }.value
            capturing = false
            if let image { done(image) } else { show(String(localized: "Foto fehlgeschlagen")) }
        }
    }

    /// Aufnahme beginnen; [hold] = im Foto-Modus gedrückt gehalten. Ohne Mikrofon (nicht erlaubt bzw. im Gespräch) ohne Ton.
    func record(hold: Bool, _ done: @escaping @MainActor (URL) -> Void) {
        guard status == .ready, !recording, !starting, !capturing else { return }
        let isNote = mode == .videoNote
        let sound = AVCaptureDevice.authorizationStatus(for: .audio) == .authorized && CallController.shared.state == nil
        if !sound { show(String(localized: "Ohne Mikrofonzugriff – das Video hat keinen Ton")) }
        starting = true
        holding = hold
        engine.record(sound: sound, limitMs: isNote ? CameraModes.maxNoteMs : nil) { ok in
            Task { @MainActor in self.began(ok) }
        } done: { take in
            Task { @MainActor in self.finished(take, note: isNote, hold: hold, done) }
        }
    }

    private func began(_ ok: Bool) {
        starting = false
        if ok {
            recordingSince = Date()
            SoundSources.shared.pauseAll()
            UIApplication.shared.isIdleTimerDisabled = true
        } else {
            holding = false
            show(String(localized: "Aufnahme fehlgeschlagen"))
        }
    }

    private func finished(_ take: CameraEngine.Take, note isNote: Bool, hold: Bool, _ done: @MainActor (URL) -> Void) {
        ended()
        guard let url = take.url else { return show(String(localized: "Aufnahme fehlgeschlagen")) }
        guard take.durationMs >= CameraModes.minRecordingMs else {
            try? FileManager.default.removeItem(at: url)
            return show(hold ? String(localized: "Zu kurz – zum Aufnehmen länger halten") : String(localized: "Zu kurz – bitte erneut aufnehmen"))
        }
        if isNote { note = take } else { done(url) }
    }

    private func ended() {
        recordingSince = nil
        holding = false
        starting = false
        UIApplication.shared.isIdleTimerDisabled = false
    }

    /// Beenden und behalten; [drop] = verwerfen.
    func stopRecording(drop: Bool = false) {
        guard recording || starting else { return }
        engine.stopRecording(drop: drop)
        if drop { ended() }
    }

    /// Ein Anruf beginnt: Aufnahme beenden, was da ist, bleibt.
    func callStarted() {
        guard recording else { return }
        stopRecording()
        show(String(localized: "Aufnahme wegen eines Anrufs beendet"))
    }

    func discardNote() {
        if let url = note?.url { try? FileManager.default.removeItem(at: url) }
        note = nil
    }
}

/// Eigene Kamera als Vollbild: oben Schließen, Zeit und Licht, unten Galerie, Auslöser und Kamerawechsel, darunter die Modi.
///
/// Foto: antippen; gedrückt halten nimmt solange ein Video auf (hochziehen zoomt). Video: antippen beginnt und beendet. Videonotiz:
/// runder Sucher mit der Frontkamera, höchstens eine Minute, danach die Vorschau zum Ansehen und Senden. Zoom mit zwei Fingern,
/// Antippen stellt scharf, seitlich Wischen wechselt den Modus.
struct CameraScreen: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let modes: [CameraMode]
    /// Name des Chats für die Vorschau der Videonotiz.
    var recipient: String?
    let captured: (CapturedMedia) -> Void
    var noteTaken: ((URL) -> Void)?
    var gallery: (() -> Void)?
    @State private var camera: CameraModel
    @State private var focusAt: CGPoint?
    @State private var zoomStart: CGFloat?

    init(modes: [CameraMode], start: CameraMode = .photo, recipient: String? = nil, captured: @escaping (CapturedMedia) -> Void,
         noteTaken: ((URL) -> Void)? = nil, gallery: (() -> Void)? = nil) {
        let shown = noteTaken == nil ? modes.filter { $0 != .videoNote } : modes
        self.modes = shown
        self.recipient = recipient
        self.captured = captured
        self.noteTaken = noteTaken
        self.gallery = gallery
        _camera = State(initialValue: CameraModel(mode: CameraModes.initial(shown, wanted: start)))
    }

    private var isNote: Bool { camera.mode == .videoNote }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            switch camera.status {
            case .denied: unavailable("Kamera nicht erlaubt", "Erlaube MeshUp die Kamera in den Einstellungen, um Fotos und Videos aufzunehmen.", settings: true)
            case .failed: unavailable("Kamera nicht verfügbar", nil, settings: false)
            default:
                if let note = camera.note, let url = note.url {
                    VideoNoteReview(url: url, limitReached: note.limitReached, recipient: recipient) { camera.discardNote() } send: {
                        noteTaken?(url)
                        dismiss()
                    }
                } else {
                    finder
                    controls
                }
            }
            if camera.screenFlash { Color.white.ignoresSafeArea() }
        }
        .environment(\.colorScheme, .dark)
        .statusBarHidden(!camera.lit)
        .task { await camera.open(videos: modes.contains(.video)) }
        .onDisappear { camera.close() }
        .onChange(of: scenePhase) { _, phase in if phase != .active { camera.stopRecording() } }
        .onChange(of: CallController.shared.state != nil) { _, call in if call { camera.callStarted() } }
        .sensoryFeedback(.impact, trigger: camera.recording)
        .sensoryFeedback(.selection, trigger: camera.mode)
    }

    private func unavailable(_ title: LocalizedStringKey, _ text: LocalizedStringKey?, settings: Bool) -> some View {
        ContentUnavailableView {
            Label(title, systemImage: "camera")
        } description: {
            if let text { Text(text) }
        } actions: {
            if settings, let url = URL(string: UIApplication.openSettingsURLString) {
                Button("Einstellungen öffnen") { UIApplication.shared.open(url) }.prominentButton()
            }
            Button("Schließen") { dismiss() }
        }
    }

    // ---------------------------------------------------------------- Sucher

    private var finder: some View {
        GeometryReader { geo in
            let circle = min(geo.size.width, geo.size.height * 0.55) * 0.86
            ZStack {
                if camera.lit && isNote { Color.white }
                CameraFinder(session: camera.engine.session, front: camera.info.front) { layerPoint, devicePoint in
                    camera.engine.focus(devicePoint)
                    guard !isNote else { return }
                    focusAt = layerPoint
                    Task {
                        try? await Task.sleep(for: .milliseconds(900))
                        if focusAt == layerPoint { focusAt = nil }
                    }
                }
                .frame(width: isNote ? circle : geo.size.width, height: isNote ? circle : geo.size.height)
                .clipShape(isNote ? AnyShape(Circle()) : AnyShape(Rectangle()))
                .overlay { if isNote { noteRing.padding(-7) } }
                .overlay {
                    if let focusAt {
                        Circle().strokeBorder(.white, lineWidth: 2).frame(width: 68, height: 68).position(focusAt).allowsHitTesting(false)
                    }
                }
                .offset(y: isNote ? -36 : 0)
                if camera.lit && !isNote { LightFrame().allowsHitTesting(false) }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .ignoresSafeArea()
        .contentShape(Rectangle())
        .simultaneousGesture(MagnifyGesture().onChanged { g in
            let base = zoomStart ?? camera.zoom
            if zoomStart == nil { zoomStart = base }
            camera.setZoom(base * g.magnification)
        }.onEnded { _ in zoomStart = nil })
        .simultaneousGesture(DragGesture(minimumDistance: 40).onEnded { g in
            guard zoomStart == nil else { return }
            let step = CameraModes.swipe(dx: g.translation.width, dy: g.translation.height, swipe: 64)
            if step != 0 { withAnimation(.snappy) { camera.select(CameraModes.step(modes, from: camera.mode, by: step)) } }
        })
        .accessibilityHidden(true)
    }

    /// Wie viel der einen Minute schon verbraucht ist.
    private var noteRing: some View {
        TimelineView(.animation(minimumInterval: 1 / 15, paused: !camera.recording)) { context in
            let used = camera.recordingSince.map { min(1, context.date.timeIntervalSince($0) * 1000 / Double(CameraModes.maxNoteMs)) } ?? 0
            ZStack {
                Circle().stroke(camera.lit ? Color.black.opacity(0.12) : .white.opacity(0.22), lineWidth: 4)
                Circle().trim(from: 0, to: max(0, used)).stroke(MeshTheme.accent, style: StrokeStyle(lineWidth: 4, lineCap: .round)).rotationEffect(.degrees(-90))
            }
        }
    }

    // ---------------------------------------------------------------- Bedienung

    private var controls: some View {
        VStack(spacing: 0) {
            ZStack {
                if camera.mode != .photo || camera.holding { clock }
                HStack {
                    CameraButton(symbol: "xmark", label: "Kamera schließen") {
                        camera.stopRecording(drop: true)
                        dismiss()
                    }
                    Spacer()
                    if camera.light != .none { lightButton }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            Spacer()
            hint.frame(minHeight: 40)
            HStack {
                Group {
                    if let gallery, !camera.recording {
                        CameraButton(symbol: "photo.on.rectangle", label: "Galerie") {
                            dismiss()
                            gallery()
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                CameraShutter(camera: camera, holdToRecord: camera.mode == .photo && modes.contains(.video), tap: shutter) {
                    camera.record(hold: true, taken)
                }
                Group {
                    if camera.info.canSwitch && !camera.recording {
                        CameraButton(symbol: "arrow.triangle.2.circlepath.camera", label: "Kamera wechseln") { camera.switchCamera() }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .padding(.horizontal, 28)
            .padding(.top, 8)
            if modes.count > 1 {
                modePicker.padding(.top, 18).opacity(camera.recording ? 0 : 1).disabled(camera.recording)
            }
        }
        .padding(.bottom, 12)
    }

    private func taken(_ url: URL) {
        captured(.video(url))
        dismiss()
    }

    private func shutter() {
        if camera.recording {
            camera.stopRecording()
        } else if camera.mode == .photo {
            camera.takePhoto { image in
                captured(.photo(image))
                dismiss()
            }
        } else {
            camera.record(hold: false, taken)
        }
    }

    private var clock: some View {
        TimelineView(.periodic(from: .now, by: 0.25)) { context in
            let text = CameraModes.clock(ms: camera.recordingSince.map { Int(context.date.timeIntervalSince($0) * 1000) } ?? 0)
            Text(text)
                .font(.subheadline.weight(.medium).monospacedDigit())
                .foregroundStyle(.white)
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .background(camera.recording ? Color.red : .black.opacity(0.45), in: Capsule())
                .accessibilityLabel(camera.recording ? "Aufnahme läuft, \(text)" : "\(text)")
        }
    }

    private var lightButton: some View {
        let (symbol, label): (String, LocalizedStringKey) = switch camera.light {
        case .flash:
            switch camera.flash {
            case .off: ("bolt.slash.fill", "Blitz: aus")
            case .on: ("bolt.fill", "Blitz: an")
            case .auto: ("bolt.badge.automatic.fill", "Blitz: automatisch")
            }
        case .screen where camera.mode == .photo:
            camera.frontLight ? ("bolt.fill", "Blitz: an") : ("bolt.slash.fill", "Blitz: aus")
        case .screen:
            camera.frontLight ? ("flashlight.on.fill", "Licht ausschalten") : ("flashlight.off.fill", "Licht einschalten")
        default:
            camera.torch ? ("flashlight.on.fill", "Licht ausschalten") : ("flashlight.off.fill", "Licht einschalten")
        }
        return CameraButton(symbol: symbol, label: label) { camera.switchLight() }
    }

    @ViewBuilder
    private var hint: some View {
        if let text = camera.hint {
            Text(text).font(.footnote).foregroundStyle(.white).multilineTextAlignment(.center)
                .padding(.horizontal, 12).padding(.vertical, 6)
                .background(.black.opacity(0.6), in: Capsule())
                .padding(.horizontal, 24)
        } else if !camera.recording, isNote || (camera.mode == .photo && modes.contains(.video)) {
            Text(isNote ? "Tippen, um eine Videonotiz aufzunehmen" : "Halten für Video, tippen für Foto")
                .font(.footnote).foregroundStyle(.white)
                .padding(.horizontal, 12).padding(.vertical, 6)
                .background(.black.opacity(camera.lit ? 0.6 : 0.25), in: Capsule())
        }
    }

    private var modePicker: some View {
        GlassGroup {
            HStack(spacing: 2) {
                ForEach(modes, id: \.self) { m in
                    Button { withAnimation(.snappy) { camera.select(m) } } label: {
                        Text(m == .video ? "Video" : m == .photo ? "Foto" : "Videonotiz")
                            .font(.subheadline.weight(m == camera.mode ? .semibold : .regular))
                            .foregroundStyle(m == camera.mode ? Color.black : .white)
                            .padding(.horizontal, 14)
                            .frame(height: 36)
                            .background { if m == camera.mode { Capsule().fill(.white) } }
                            .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(m == camera.mode ? .isSelected : [])
                }
            }
            .padding(4)
            .background { if camera.lit { Capsule().fill(.black.opacity(0.45)) } }
            .glassSurface(Capsule())
        }
    }
}

/// Runder Knopf über dem Sucher.
private struct CameraButton: View {
    let symbol: String
    let label: LocalizedStringKey
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(.white)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 46, height: 46)
                .background(.black.opacity(0.35), in: Circle())
                .glassSurface(Circle(), interactive: true)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

/// Auslöser: weißer Ring mit weißem (Foto, Videonotiz) bzw. rotem Kern (Video); beim Aufnehmen ein rotes Quadrat, beim Halten wächst
/// der Ring.
private struct CameraShutter: View {
    let camera: CameraModel
    let holdToRecord: Bool
    let tap: () -> Void
    let hold: () -> Void
    @State private var pressed = false
    @State private var held = false
    @State private var timer: Task<Void, Never>?
    @State private var zoomStart: CGFloat = 1

    private var usable: Bool { camera.recording || (camera.status == .ready && !camera.capturing) }

    var body: some View {
        let square = camera.recording && !camera.holding
        ZStack {
            Circle().strokeBorder(.white, lineWidth: 4)
            RoundedRectangle(cornerRadius: square ? 8 : 31, style: .continuous)
                .fill(camera.recording || camera.holding || camera.mode == .video ? Color.red : .white)
                .frame(width: square ? 30 : 62, height: square ? 30 : 62)
                .scaleEffect(pressed && !camera.recording ? 0.92 : 1)
        }
        .frame(width: 80, height: 80)
        .scaleEffect(camera.holding ? 1.22 : 1)
        .opacity(usable ? 1 : 0.5)
        .animation(.snappy(duration: 0.2), value: camera.recording)
        .animation(.snappy(duration: 0.2), value: camera.holding)
        .animation(.snappy(duration: 0.15), value: pressed)
        .contentShape(Circle())
        .gesture(DragGesture(minimumDistance: 0).onChanged { g in
            if !pressed {
                pressed = true
                held = false
                guard holdToRecord, usable, !camera.recording else { return }
                timer = Task {
                    try? await Task.sleep(for: .milliseconds(350))
                    guard !Task.isCancelled, pressed else { return }
                    held = true
                    zoomStart = camera.zoom
                    hold()
                }
            } else if held {
                // Beim Halten nach oben ziehen: zoomen.
                camera.setZoom(zoomStart * pow(2, max(-1, -g.translation.height / 140)))
            }
        }.onEnded { g in
            timer?.cancel()
            timer = nil
            pressed = false
            if held {
                held = false
                camera.stopRecording()
            } else if usable, hypot(g.translation.width, g.translation.height) < 40 {
                tap()
            }
        })
        .accessibilityElement()
        .accessibilityAddTraits(.isButton)
        .accessibilityLabel(camera.recording ? "Aufnahme beenden" : camera.mode == .photo ? "Foto aufnehmen" : "Aufnahme starten")
        .accessibilityAction { if usable { tap() } }
        .accessibilityIdentifier("camera.shutter")
    }
}

/// Licht vom Bildschirm: weißer Rahmen um den Sucher, nach innen weich auslaufend.
private struct LightFrame: View {
    var body: some View {
        GeometryReader { geo in
            let hole = RoundedRectangle(cornerRadius: 36, style: .continuous)
            let inset = EdgeInsets(top: 110, leading: 14, bottom: 150, trailing: 14)
            ZStack {
                Rectangle().fill(.white)
                    .overlay { hole.padding(inset).blendMode(.destinationOut) }
                    .compositingGroup()
                hole.stroke(.white.opacity(0.7), lineWidth: 24).blur(radius: 16).padding(inset)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }
}

/// Bild der Kamera; Antippen liefert die Stelle in der Ansicht und im Sensorbild.
private struct CameraFinder: UIViewRepresentable {
    let session: AVCaptureSession
    /// Kamera gewechselt: Die Drehung der Vorschau hängt an ihr.
    let front: Bool
    let tapped: (CGPoint, CGPoint) -> Void

    @MainActor
    final class Coordinator: NSObject {
        var tapped: (CGPoint, CGPoint) -> Void = { _, _ in }

        @objc func tap(_ g: UITapGestureRecognizer) {
            guard let view = g.view as? PreviewUIView else { return }
            let at = g.location(in: view)
            tapped(at, view.preview.captureDevicePointConverted(fromLayerPoint: at))
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> PreviewUIView {
        let v = PreviewUIView()
        v.preview.session = session
        v.preview.videoGravity = .resizeAspectFill
        v.addGestureRecognizer(UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tap(_:))))
        return v
    }

    func updateUIView(_ view: PreviewUIView, context: Context) {
        context.coordinator.tapped = tapped
        view.setNeedsLayout()
    }
}
