import AVFoundation
import MeshUpCore
import Observation
import SwiftUI

/// Wiedergabe der Videonotizen eines Chats (VideoNotePlayback der App) – ein einziger Player für alle. Stumm in Schleife läuft die am
/// weitesten sichtbare, nie beim Scrollen; angetippt spielt eine von vorn mit Ton und groß, erneut angetippt hält sie an, am Ende ist sie
/// wieder klein und stumm. Gespielt werden nur fertige bzw. eigene Dateien.
@MainActor
@Observable
final class VideoNotePlayback {
    /// Nachricht, die gerade im Player liegt (läuft oder angehalten).
    private(set) var current: String?
    /// Angetippt: mit Ton und groß.
    private(set) var loud = false
    private(set) var playing = false
    /// Stelle und Länge in Sekunden – nachgeführt nur mit Ton (Ring und Zeit).
    private(set) var position = 0.0
    private(set) var duration = 0.0
    private(set) var player: AVPlayer?

    private struct Spot {
        let share, bottom: Double
        let url: URL
    }

    @ObservationIgnored private var spots = [String: Spot]()
    @ObservationIgnored private var settling: Task<Void, Never>?
    /// Zuletzt gewählte stumme Notiz – nach dem Abspielen mit Ton geht es mit ihr weiter.
    @ObservationIgnored private var chosen: String?
    /// Ließen sich nicht abspielen – laufen nicht noch einmal von selbst an.
    @ObservationIgnored private var failed = Set<String>()
    @ObservationIgnored private var tokens = [NSObjectProtocol]()
    @ObservationIgnored private var clock: Any?
    @ObservationIgnored private var active = true

    /// Eine Notiz hat sich bewegt (Scrollen), ist neu im Bild oder fertig geladen; [share] 0 = nicht mehr zu sehen.
    func moved(_ id: String, share: Double, bottom: Double, url: URL?) {
        if let url, share > 0 { spots[id] = Spot(share: share, bottom: bottom, url: url) } else if spots.removeValue(forKey: id) == nil, current != id { return }
        if !loud { halt() } else if let current, !visible.contains(current) {
            // Weggescrollt: Ton aus, wieder klein.
            quieten()
            halt()
        }
        settle()
    }

    /// App im Vordergrund bzw. nicht.
    func resumed(_ on: Bool) {
        active = on
        if on { settle() } else { halt() }
    }

    /// Antippen: mit Ton von vorn; läuft sie schon mit Ton, anhalten bzw. weiterspielen.
    func tap(_ id: String, url: URL) {
        if let player, current == id, loud {
            if playing { return halt() }
            SoundSources.shared.claim(self, mode: .moviePlayback)
            player.play()
            playing = true
            return
        }
        failed.remove(id)
        bind(id, url, sound: true)
    }

    func release() {
        settling?.cancel()
        for t in tokens { NotificationCenter.default.removeObserver(t) }
        tokens = []
        if let clock { player?.removeTimeObserver(clock) }
        clock = nil
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        let audible = loud
        player = nil
        current = nil
        loud = false
        playing = false
        spots = [:]
        if audible { SoundSources.shared.release() }
    }

    // ---------------------------------------------------------------- Intern

    /// Die unterste zuerst – sie gewinnt bei Gleichstand.
    private var seen: [VideoNotes.Seen] { spots.sorted { $0.value.bottom > $1.value.bottom }.map { .init(id: $0.key, share: $0.value.share) } }
    private var visible: Set<String> { VideoNotes.visible(seen) }

    /// Erst wenn sich einen Moment nichts mehr bewegt.
    private func settle() {
        settling?.cancel()
        settling = Task {
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }
            choose()
        }
    }

    private func choose() {
        chosen = VideoNotes.autoplay(seen.filter { !failed.contains($0.id) }, scrolling: false)
        guard active, !loud else { return }
        guard let chosen, let spot = spots[chosen] else { return halt() }
        if chosen != current || player == nil {
            bind(chosen, spot.url, sound: false)
        } else if !playing {
            SoundSources.shared.quiet()
            player?.play()
            playing = true
        }
    }

    private func bind(_ id: String, _ url: URL, sound: Bool) {
        let p = player ?? create()
        if current != id {
            for t in tokens { NotificationCenter.default.removeObserver(t) }
            let item = AVPlayerItem(url: url)
            let center = NotificationCenter.default
            tokens = [
                center.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
                    MainActor.assumeIsolated { self?.ended() }
                },
                center.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
                    MainActor.assumeIsolated { self?.broken() }
                },
            ]
            p.replaceCurrentItem(with: item)
            duration = 0
        } else {
            p.seek(to: .zero, toleranceBefore: .zero, toleranceAfter: .zero)
        }
        current = id
        position = 0
        if sound { withAnimation(.snappy(duration: 0.3)) { loud = true } } else { loud = false }
        apply(p)
        p.play()
        playing = true
    }

    /// Stumm in Schleife ohne die Musik anderer Apps anzuhalten bzw. mit Ton, einmal.
    private func apply(_ p: AVPlayer) {
        p.isMuted = !loud
        p.preventsDisplaySleepDuringVideoPlayback = loud
        if loud { SoundSources.shared.claim(self, mode: .moviePlayback) } else { SoundSources.shared.quiet() }
    }

    private func create() -> AVPlayer {
        let p = AVPlayer()
        p.actionAtItemEnd = .pause
        SoundSources.shared.register(self, playing: { [weak self] in self.map { $0.loud && $0.playing } ?? false }, pause: { [weak self] in self?.halt() })
        clock = p.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.08, preferredTimescale: 600), queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time) }
        }
        player = p
        return p
    }

    private func tick(_ time: CMTime) {
        if player?.currentItem?.status == .failed { return broken() }
        guard loud, playing, time.seconds.isFinite else { return }
        position = time.seconds
        if let length = player?.currentItem?.duration.seconds, length.isFinite, length > 0, duration != length { duration = length }
    }

    private func halt() {
        guard playing else { return }
        player?.pause()
        playing = false
    }

    private func quieten() {
        guard loud else { return }
        withAnimation(.snappy(duration: 0.3)) { loud = false }
        player?.isMuted = true
        SoundSources.shared.release()
    }

    private func ended() {
        guard let player else { return }
        if loud {
            playing = false
            quieten()
            player.seek(to: .zero)
            if current == chosen, active {
                apply(player)
                player.play()
                playing = true
            }
        } else if playing {
            player.seek(to: .zero)
            player.play()
        }
    }

    private func broken() {
        guard let id = current else { return }
        failed.insert(id)
        halt()
        quieten()
        player?.replaceCurrentItem(with: nil)
        current = nil
    }
}

/// Videonotiz im Chat (VideoNoteBubble der App): großer Kreis ohne Blase mit dünnem Rand in der Blasenfarbe, unten mittig die Dauer. Läuft
/// stumm in Schleife, wenn der Chat sie wählt; angetippt wird sie etwas größer, spielt mit Ton von vorn, und außen läuft ein Ring. Ohne
/// Verlauf darum (Nachrichteninfo) öffnet Antippen das Video.
struct VideoNoteView: View {
    @Environment(AppModel.self) private var model
    @Environment(VideoNotePlayback.self) private var playback: VideoNotePlayback?
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var spot = Spot(share: 0, bottom: 0)
    @State private var opened = false

    private struct Spot: Equatable {
        let share, bottom: Double
    }

    /// Platz für den Ring außen um den Kreis.
    private static let ring: CGFloat = 5

    static var diameter: CGFloat {
        let screen = UIScreen.main.bounds
        return VideoNotes.diameter(width: screen.width, height: screen.height)
    }

    var body: some View {
        let look = MeshTheme.chat
        let mine = playback?.current == message.id
        let loud = mine && playback?.loud == true
        let side = Self.diameter * (loud ? VideoNotes.expandedScale : 1)
        let chip = look.bubble(outgoing: message.outgoing)
        ZStack {
            ZStack {
                Color.black.opacity(0.55)
                if let thumb { Image(uiImage: thumb).resizable().scaledToFill() }
                if mine, let player = playback?.player { PlayerLayerView(player: player) }
                if loud, playback?.playing == false {
                    Image(systemName: "play.fill").font(.title).foregroundStyle(.white).padding(16).background(.black.opacity(0.45), in: Circle())
                }
                if url == nil, let progress, !progress.complete {
                    DownloadButton(message: message, progress: progress).padding(8).background(.ultraThinMaterial, in: Circle())
                }
            }
            .frame(width: side, height: side)
            .clipShape(Circle())
            .overlay { Circle().strokeBorder(chip, lineWidth: 3) }
            .overlay(alignment: .bottom) {
                MediaPill(text: clock(loud), symbol: mine && !loud && playback?.playing == true ? "speaker.slash.fill" : nil).padding(.bottom, 14)
            }
            if loud, let playback {
                let length = playback.duration > 0 ? playback.duration * 1000 : Double(file.durationMs)
                Circle().inset(by: 1.5).stroke(chip.opacity(0.6), lineWidth: 3)
                Circle().inset(by: 1.5).trim(from: 0, to: VideoNotes.progress(positionMs: Int64(playback.position * 1000), durationMs: Int64(length)))
                    .stroke(look.unreadBadge, style: .init(lineWidth: 3, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
        }
        .frame(width: side + Self.ring * 2, height: side + Self.ring * 2)
        .contentShape(Circle())
        .onTapGesture { tap() }
        .fileProgress(message, $progress, $url)
        .task(id: message.id) { if let data = await model.thumbnail(message) { thumb = UIImage(data: data) } }
        .onGeometryChange(for: Spot.self) { g in
            guard let view = g.bounds(of: .scrollView) else { return Spot(share: 0, bottom: 0) }
            // In Schritten von vier Punkten: Das reicht, um Scrollen zu erkennen.
            return Spot(share: (VideoNotes.share(offset: 0, size: g.size.height, viewportStart: view.minY, viewportEnd: view.maxY) * 100).rounded() / 100,
                        bottom: (-view.minY / 4).rounded() * 4)
        } action: { now in
            spot = now
            playback?.moved(message.id, share: now.share, bottom: now.bottom, url: url)
        }
        .onChange(of: url) { _, now in playback?.moved(message.id, share: spot.share, bottom: spot.bottom, url: now) }
        // Zurück aus einem Thread o. Ä.: Die Lage ist unverändert, der Chat hat sie aber vergessen.
        .onAppear { if spot.share > 0 { playback?.moved(message.id, share: spot.share, bottom: spot.bottom, url: url) } }
        .onDisappear { playback?.moved(message.id, share: 0, bottom: 0, url: nil) }
        .fullScreenCover(isPresented: $opened) { VideoScreen(video: .chat(message, model)) }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityLabel("Videonotiz, \(MessageMedia.duration(Int64(file.durationMs)))")
        .accessibilityHint(loud && playback?.playing == true ? "Anhalten" : "Mit Ton abspielen")
        .accessibilityAction { tap() }
        .accessibilityIdentifier("message.videoNote")
    }

    private func clock(_ loud: Bool) -> String {
        if url == nil, let progress, !progress.complete {
            return progress.wanted ? "\(Int(progress.fraction * 100)) %" : ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file)
        }
        return MessageMedia.duration(VideoNotes.clockMs(loud: loud, positionMs: Int64((playback?.position ?? 0) * 1000), durationMs: Int64(file.durationMs)))
    }

    private func tap() {
        guard let url else {
            guard let progress, !progress.complete else { return }
            Task { progress.wanted ? await model.pauseDownload(message) : await model.startDownload(message) }
            return
        }
        if let playback { playback.tap(message.id, url: url) } else { opened = true }
    }
}
