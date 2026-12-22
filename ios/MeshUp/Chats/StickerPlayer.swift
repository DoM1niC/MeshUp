import Accessibility
import MeshUpCore
import SwiftUI
import UIKit

// Die eine Sticker-Ansicht der App: Chat und Thread, Sticker groß, Sticker-Fach und Paketvorschau. Animiertes (Lottie, WebP,
// GIF, APNG – im Kern: Stickers/StickerFrames.swift) spielt im Chat und groß immer, wie in der Android-App: Deren Schalter
// „GIFs automatisch abspielen“ gilt für GIFs, nicht für Sticker. Bei „Bewegung reduzieren“ bzw. abgeschalteten animierten
// Bildern (Bedienungshilfen) steht das Standbild.

/// Woher ein Sticker kommt.
enum StickerSource: Equatable {
    /// Eigene Sammlung.
    case own(String)
    /// Nachricht; das Medium liegt in ihr oder als geladene Datei ([ready] ändert sich mit dem Laden).
    case message(ChatMessage, ready: Bool = true)

    /// Gleiches Medium, gleicher Schlüssel: dieselbe Animation läuft in mehreren Ansichten nur einmal.
    var key: String {
        switch self {
        case .own(let id): return id
        case .message(let m, _): return m.media?.sticker?.id ?? m.media?.file?.fileId ?? "\(m.chat)/\(m.id)"
        }
    }

    var ready: Bool {
        if case .message(_, let ready) = self { return ready }
        return true
    }

    func data() async -> Data? {
        let messenger = await AppModel.shared.messenger
        switch self {
        case .own(let id): return await messenger?.myStickerData(id)
        case .message(let m, _): return await messenger?.stickerData(of: m)
        }
    }
}

/// Gelesene Animationen und Standbilder, mit begrenztem Speicher; gelesen wird außerhalb des Haupt-Threads und je Sticker einmal.
@MainActor
final class StickerCache {
    static let shared = StickerCache()

    private final class Picture {
        let image: CGImage
        let animated: Bool
        init(_ image: CGImage, _ animated: Bool) {
            self.image = image
            self.animated = animated
        }
    }

    private let frames = NSCache<NSString, StickerFrames>()
    private let stills = NSCache<NSString, Picture>()
    private var loading = [String: Task<StickerFrames?, Never>]()

    private init() {
        // Kosten: Bytes der Datei (gelesen etwa das Zehnfache) bzw. Bytes der Pixel.
        frames.totalCostLimit = 6 << 20
        frames.countLimit = 60
        stills.totalCostLimit = 32 << 20
    }

    func frames(_ source: StickerSource) async -> StickerFrames? {
        let key = source.key
        if let f = frames.object(forKey: key as NSString) { return f }
        if let running = loading[key] { return await running.value }
        let task = Task.detached(priority: .userInitiated) { () -> StickerFrames? in
            guard let data = await source.data() else { return nil }
            let f = StickerFrames.load(data)
            if let f { await StickerCache.shared.keep(f, key, cost: data.count) }
            return f
        }
        loading[key] = task
        let f = await task.value
        loading[key] = nil
        return f
    }

    private func keep(_ f: StickerFrames, _ key: String, cost: Int) { frames.setObject(f, forKey: key as NSString, cost: cost) }

    /// Standbild samt der Angabe, ob sich der Sticker bewegt.
    func still(_ source: StickerSource, pixel: Int) async -> (image: CGImage, animated: Bool)? {
        let key = "\(source.key)@\(pixel)" as NSString
        if let p = stills.object(forKey: key) { return (p.image, p.animated) }
        var found: (image: CGImage, animated: Bool)?
        if case .own(let id) = source {
            // Aus der Sammlung: Lottie hat sein Standbild schon – nicht für jede Kachel die ganze Animation lesen.
            guard let m = AppModel.shared.messenger else { return nil }
            found = await Task.detached(priority: .userInitiated) { m.myStickerPicture(id, maxPixel: pixel) }.value
        } else if let f = await frames(source) {
            let image = await Task.detached(priority: .userInitiated) { f.still(maxPixel: pixel) }.value
            found = image.map { ($0, f.isAnimated) }
        }
        guard let found else { return nil }
        stills.setObject(Picture(found.image, found.animated), forKey: key, cost: found.image.bytesPerRow * found.image.height)
        return found
    }
}

/// Sticker in einer Größe; [playing] = Animiertes spielt. Lässt er sich nicht zeigen, steht sein Emoji da.
struct StickerView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.displayScale) private var scale
    let source: StickerSource
    let side: CGFloat
    var playing = false
    /// Kleiner Punkt an animierten Stickern, wo sie stillstehen (Sticker-Fach).
    var marksAnimated = false
    /// Ersatz, solange bzw. falls es kein Bild gibt: Vorschaubild der Nachricht, Emoji.
    var placeholder: UIImage?
    var emoji: String?
    @State private var still: CGImage?
    @State private var animated = false
    @State private var frames: StickerFrames?
    @State private var failed = false

    private var pixel: Int { min(1024, Int((side * scale).rounded(.up))) }
    private var moves: Bool { playing && !reduceMotion && Self.animatedImages && !StickerTestSwitch.still }
    /// Bedienungshilfen → Bewegung → „Animierte Bilder“ (ab iOS 18).
    private static var animatedImages: Bool { if #available(iOS 18.0, *) { AccessibilitySettings.animatedImagesEnabled } else { true } }

    var body: some View {
        ZStack {
            // Ohne Standbild ist auch in der Bewegung nichts zu sehen – dann lieber Vorschaubild oder Emoji.
            if moves, let still, let frames, frames.isAnimated {
                StickerLayer(key: source.key, frames: frames, pixel: pixel, first: still)
            } else if let still {
                Image(decorative: still, scale: scale).resizable().scaledToFit()
            } else if let placeholder {
                Image(uiImage: placeholder).resizable().scaledToFit()
            } else if failed || !source.ready {
                Text(emoji ?? "🙂").font(.system(size: side * 0.42))
            }
        }
        .frame(width: side, height: side)
        .overlay(alignment: .bottomTrailing) {
            if marksAnimated && animated {
                Circle().fill(Color.accentColor).frame(width: 8, height: 8).padding(3).accessibilityHidden(true)
            }
        }
        .task(id: Load(key: source.key, pixel: pixel, moves: moves, ready: source.ready)) { await load() }
    }

    private struct Load: Equatable {
        var key: String
        var pixel: Int
        var moves: Bool
        var ready: Bool
    }

    private func load() async {
        guard source.ready else { return }
        if let s = await StickerCache.shared.still(source, pixel: pixel) {
            still = s.image
            animated = s.animated
        }
        if moves { frames = await StickerCache.shared.frames(source) }
        failed = still == nil
    }
}

/// Startargumente der UI-Tests.
enum StickerTestSwitch {
    /// Animationen stehen lassen wie bei „Bewegung reduzieren“.
    static let still: Bool = {
        #if DEBUG
        return UserDefaults.standard.bool(forKey: "MeshUpStickerStill")
        #else
        return false
        #endif
    }()
}

private struct StickerLayer: UIViewRepresentable {
    let key: String
    let frames: StickerFrames
    let pixel: Int
    let first: CGImage?

    func makeUIView(context: Context) -> StickerLayerView {
        let view = StickerLayerView()
        view.isUserInteractionEnabled = false
        view.layer.contentsGravity = .resizeAspect
        view.layer.contents = first
        return view
    }

    func updateUIView(_ view: StickerLayerView, context: Context) {
        view.show(StickerStage.RunKey(sticker: key, pixel: pixel), frames)
    }

    static func dismantleUIView(_ view: StickerLayerView, coordinator: ()) { view.hide() }
}

/// Zeigt die Bilder eines Laufs, solange sie im Fenster ist.
final class StickerLayerView: UIView {
    private var wanted: (key: StickerStage.RunKey, frames: StickerFrames)?

    func show(_ key: StickerStage.RunKey, _ frames: StickerFrames) {
        guard wanted?.key != key else { return }
        hide()
        wanted = (key, frames)
        if window != nil { StickerStage.shared.add(self, key, frames) }
    }

    func hide() {
        if let wanted { StickerStage.shared.remove(self, wanted.key) }
        wanted = nil
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard let wanted else { return }
        if window != nil { StickerStage.shared.add(self, wanted.key, wanted.frames) } else { StickerStage.shared.remove(self, wanted.key) }
    }

    /// Gerade zu sehen? Bubbles knapp außerhalb behält die Liste im Fenster.
    var onScreen: Bool {
        guard let window, !isHidden, bounds.width > 0 else { return false }
        return convert(bounds, to: window).intersects(window.bounds)
    }
}

/// Taktgeber aller laufenden Sticker: eine Uhr für alle, gezeichnet wird im Hintergrund, höchstens zwei Bilder zugleich. Was nicht
/// zu sehen ist, wird nicht gezeichnet; im Hintergrund und ohne laufende Sticker steht die Uhr. Gleiche Sticker teilen sich einen Lauf.
@MainActor
final class StickerStage: NSObject {
    static let shared = StickerStage()

    struct RunKey: Hashable {
        var sticker: String
        var pixel: Int
    }

    @MainActor
    private final class Run {
        let frames: StickerFrames
        let views = NSHashTable<StickerLayerView>.weakObjects()
        var start = CACurrentMediaTime()
        var shown = -1
        var image: CGImage?
        var drawing = false
        /// Gleitender Mittelwert der Zeichenzeit; wer dauernd zu lange braucht, bleibt stehen.
        var cost = 0.0
        var drawn = 0
        var stopped = false

        init(_ frames: StickerFrames) { self.frames = frames }
    }

    /// Länger darf ein Bild im Schnitt nicht brauchen.
    private static let maxCost = 0.15
    private static let maxDrawing = 2

    private var runs = [RunKey: Run]()
    private var drawing = 0
    private var link: CADisplayLink?
    private var active = true
    private let queue = DispatchQueue(label: "eu.threedns.meshup.stickers", qos: .userInitiated, attributes: .concurrent)

    private override init() {
        super.init()
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(pause), name: UIApplication.didEnterBackgroundNotification, object: nil)
        center.addObserver(self, selector: #selector(resume), name: UIApplication.willEnterForegroundNotification, object: nil)
        center.addObserver(self, selector: #selector(powerChanged), name: .NSProcessInfoPowerStateDidChange, object: nil)
    }

    func add(_ view: StickerLayerView, _ key: RunKey, _ frames: StickerFrames) {
        let run = runs[key] ?? Run(frames)
        runs[key] = run
        run.views.add(view)
        if let image = run.image { view.layer.contents = image }
        updateLink()
    }

    func remove(_ view: StickerLayerView, _ key: RunKey) {
        guard let run = runs[key] else { return }
        run.views.remove(view)
        if run.views.allObjects.isEmpty { runs[key] = nil }
        updateLink()
    }

    @objc private func pause() {
        active = false
        updateLink()
    }

    @objc private func resume() {
        active = true
        updateLink()
    }

    @objc private nonisolated func powerChanged() { Task { @MainActor in self.setRate() } }

    private func setRate() {
        let rate: Float = ProcessInfo.processInfo.isLowPowerModeEnabled ? 15 : Float(StickerFrames.maxRate)
        link?.preferredFrameRateRange = CAFrameRateRange(minimum: min(10, rate), maximum: rate, preferred: rate)
    }

    private func updateLink() {
        let needed = active && runs.values.contains { !$0.stopped }
        if needed, link == nil {
            let l = CADisplayLink(target: self, selector: #selector(tick))
            l.add(to: .main, forMode: .common)
            link = l
            setRate()
        } else if !needed, let l = link {
            l.invalidate()
            link = nil
        }
    }

    @objc private func tick() {
        let now = CACurrentMediaTime()
        for (key, run) in runs where !run.drawing && !run.stopped && drawing < Self.maxDrawing {
            guard run.views.allObjects.contains(where: \.onScreen) else { continue }
            let index = run.frames.index(at: now - run.start)
            guard index != run.shown else { continue }
            run.drawing = true
            drawing += 1
            let frames = run.frames
            queue.async {
                let begin = CACurrentMediaTime()
                let image = frames.image(index, maxPixel: key.pixel)
                let took = CACurrentMediaTime() - begin
                DispatchQueue.main.async { MainActor.assumeIsolated { self.finish(run, index, image, took) } }
            }
        }
    }

    private func finish(_ run: Run, _ index: Int, _ image: CGImage?, _ took: Double) {
        drawing -= 1
        run.drawing = false
        run.shown = index
        run.drawn += 1
        run.cost = run.drawn == 1 ? took : run.cost * 0.8 + took * 0.2
        if let image {
            run.image = image
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            for view in run.views.allObjects { view.layer.contents = image }
            CATransaction.commit()
        }
        if run.drawn >= 8 && run.cost > Self.maxCost {
            run.stopped = true
            updateLink()
        }
    }
}

/// Sticker in der Blase (Chat und Thread), im Umschlag oder als Datei. Eine Datei lädt von selbst, sobald man sie sieht
/// (bis 2 MB wie in der App); bis dahin steht das Vorschaubild bzw. das Emoji. Antippen öffnet ihn groß.
struct StickerImage: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var placeholder: UIImage?
    /// Nur einmal von selbst: Wer das Laden anhält, bei dem bleibt es angehalten.
    @State private var asked = false
    @State private var detail = false
    private static let autoLoad: Int64 = 2 * 1024 * 1024

    private var ready: Bool { message.hasImage || url != nil }

    var body: some View {
        StickerView(source: .message(message, ready: ready), side: 160, playing: true, placeholder: placeholder, emoji: message.media?.sticker?.emoji)
            .contentShape(Rectangle())
            .onTapGesture { detail = true }
            .accessibilityElement()
            .accessibilityLabel(MessageMedia.stickerLabel(message.media?.sticker))
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("chat.sticker")
            .accessibilityAction { detail = true }
            .overlay(alignment: .bottomTrailing) {
                if !ready, let progress, !progress.complete {
                    if progress.wanted { ProgressView().controlSize(.small).padding(6) } else { DownloadButton(message: message, progress: progress) }
                }
            }
            .background { if !message.hasImage { Color.clear.fileProgress(message, $progress, $url) } }
            .sheet(isPresented: $detail) { StickerDetailSheet(message: message, ready: ready, placeholder: placeholder) }
            .task(id: message.id) {
                guard !message.hasImage, let data = await model.thumbnail(message) else { return }
                placeholder = await Task.detached { StillImage.decode(data, maxPixel: 512).map { UIImage(cgImage: $0) } }.value
            }
            .onChange(of: progress) { _, p in
                guard let p, !p.complete, !p.wanted, !asked, p.size <= Self.autoLoad else { return }
                asked = true
                Task { await model.startDownload(message) }
            }
    }
}
