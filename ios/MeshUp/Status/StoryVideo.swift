import AVKit
import MeshUpCore
import SwiftUI

/// Videostatus abspielen (StoryViewerScreen der App): spielt gleich beim Öffnen, auch während die Datei noch lädt (kleine laden schon
/// beim Empfang, größere hier), mit Ton (abschaltbar), meldet den Fortschritt für den Balken und blättert am Ende weiter – ebenso,
/// wenn es sich nicht abspielen lässt. Angehalten, solange man antwortet oder ein Menü offen ist.
struct StoryVideoView: View {
    let story: Story
    let paused: Bool
    @Binding var progress: Double
    let ended: () -> Void
    @State private var fileProgress: FileProgress?
    @State private var player: FilePlayer?
    /// Ton aus/an schaltet der Kopf des Betrachters ([StorySoundButton]) – gilt für alle folgenden.
    @AppStorage(StorySoundButton.key) private var muted = false

    /// Bis zum ersten Bild bleibt das Vorschaubild darunter zu sehen.
    private var started: Bool { (player?.duration ?? 0) > 0 }

    var body: some View {
        ZStack {
            if let player {
                VideoPlayer(player: player.player).disabled(true).opacity(started ? 1 : 0)
            }
            if waiting {
                VStack(spacing: 10) {
                    ProgressView().tint(.white)
                    if let p = fileProgress, !p.complete {
                        ProgressView(value: p.fraction).tint(.white).frame(width: 160)
                        Text(p.sources == 0 ? String(localized: "Wartet auf den Verfasser …") : String(localized: "Video wird geladen …")).font(.footnote)
                    }
                }
                .foregroundStyle(.white)
                .padding(16)
                .background(.black.opacity(0.5), in: RoundedRectangle(cornerRadius: 14))
                .allowsHitTesting(false)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("story.video.loading")
            }
        }
        .accessibilityIdentifier("story.video")
        .task(id: story.id) { await load() }
        .onChange(of: muted) { _, m in
            player?.player.isMuted = m
            if !m, let player, player.playing { SoundSources.shared.claim(player, mode: .moviePlayback) }
        }
        .onChange(of: paused) { _, p in if p { player?.pause() } else { player?.play() } }
        .onChange(of: player?.position) { _, at in
            guard let at, let player else { return }
            let length = player.duration > 0 ? player.duration : max(0.1, Double(story.durationMs) / 1000)
            progress = min(1, at / length)
        }
        .onChange(of: player?.problem) { _, problem in if problem != nil { ended() } }
        .onDisappear { stop() }
    }

    private var waiting: Bool { !started || player?.buffering == true }

    private func load() async {
        guard let m = AppModel.shared.messenger else { return }
        stop()
        fileProgress = nil
        while !Task.isCancelled {
            // Das Angebot wird erst nach dem Status übernommen – einen Moment später ist es da.
            if player == nil, let p = await open(m) {
                guard !Task.isCancelled else { return p.close() }
                start(p)
            }
            fileProgress = await m.storyVideoProgress(story.id)
            if player != nil, fileProgress?.complete == true { return }
            try? await Task.sleep(for: .milliseconds(400))
        }
    }

    private func open(_ m: Messenger) async -> FilePlayer? {
        if let url = await m.storyVideoURL(story.id) { return FilePlayer(url: url, interval: 0.05) }
        return await m.storyVideoStream(story.id).map { FilePlayer(stream: $0, interval: 0.05) }
    }

    private func start(_ p: FilePlayer) {
        p.player.isMuted = muted
        p.joinSound()
        if muted { SoundSources.shared.quiet() }
        p.ended = ended
        player = p
        if !paused { p.play() }
    }

    private func stop() {
        guard player != nil else { return }
        player?.close()
        player = nil
        SoundSources.shared.release()
    }
}

/// Ton der Videostatus aus bzw. an.
struct StorySoundButton: View {
    static let key = "status.videoMuted"
    @AppStorage(StorySoundButton.key) private var muted = false

    var body: some View {
        Button { muted.toggle() } label: {
            Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill").contentTransition(.symbolEffect(.replace))
        }
        .accessibilityLabel(muted ? "Ton an" : "Ton aus")
        .accessibilityIdentifier("story.sound")
    }
}
