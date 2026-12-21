import AVKit
import MeshUpCore
import Photos
import SwiftUI

/// Videostatus abspielen (StoryViewerScreen der App): lädt die Datei P2P (kleine schon beim Empfang, größere hier auf
/// Antippen), spielt sie mit Ton (abschaltbar), meldet den Fortschritt für den Balken und blättert am Ende weiter. Angehalten,
/// solange man antwortet oder ein Menü offen ist.
struct StoryVideoView: View {
    let story: Story
    let paused: Bool
    @Binding var progress: Double
    let ended: () -> Void
    @State private var url: URL?
    @State private var fileProgress: FileProgress?
    @State private var player: AVPlayer?
    @State private var observer: Any?
    @State private var endObserver: NSObjectProtocol?
    @AppStorage("status.videoMuted") private var muted = false

    var body: some View {
        ZStack {
            if let player {
                VideoPlayer(player: player).disabled(true)
            } else {
                VStack(spacing: 10) {
                    if let p = fileProgress, p.wanted, !p.complete {
                        ProgressView(value: Double(p.have), total: Double(max(1, p.count))).tint(.white).frame(width: 160)
                        Text(p.sources == 0 ? String(localized: "Wartet auf den Verfasser …") : String(localized: "Video wird geladen …")).font(.footnote)
                    } else if fileProgress != nil || story.author == AppModel.shared.myKey {
                        Button {
                            Task { await AppModel.shared.messenger?.startStoryVideoDownload(story.id) }
                        } label: {
                            Label("Video laden (\(ByteCountFormatter.string(fromByteCount: story.file?.size ?? 0, countStyle: .file)))", systemImage: "arrow.down.circle")
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
                .foregroundStyle(.white)
                .padding(16)
                .background(.black.opacity(0.5), in: RoundedRectangle(cornerRadius: 14))
            }
        }
        .overlay(alignment: .topTrailing) {
            Button { muted.toggle(); player?.isMuted = muted } label: {
                Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill").font(.title3).foregroundStyle(.white).padding(10)
            }
            .padding(.top, 70)
            .accessibilityLabel(muted ? "Ton an" : "Ton aus")
            .accessibilityIdentifier("story.sound")
        }
        .accessibilityIdentifier("story.video")
        .task(id: story.id) { await load() }
        .onChange(of: paused) { _, p in if p { player?.pause() } else { player?.play() } }
        .onDisappear { stop() }
    }

    private func load() async {
        guard let m = AppModel.shared.messenger else { return }
        while !Task.isCancelled {
            if let u = await m.storyVideoURL(story.id) {
                start(u)
                return
            }
            fileProgress = await m.storyVideoProgress(story.id)
            try? await Task.sleep(for: .milliseconds(400))
        }
    }

    private func start(_ u: URL) {
        try? AVAudioSession.sharedInstance().setCategory(.playback)
        let p = AVPlayer(url: u)
        p.isMuted = muted
        let total = max(0.1, Double(story.durationMs) / 1000)
        observer = p.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 20), queue: .main) { t in
            let d = p.currentItem?.duration.seconds ?? total
            let length = d.isFinite && d > 0 ? d : total
            MainActor.assumeIsolated { progress = min(1, t.seconds / length) }
        }
        endObserver = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: p.currentItem, queue: .main) { _ in
            MainActor.assumeIsolated { ended() }
        }
        player = p
        url = u
        if !paused { p.play() }
    }

    private func stop() {
        player?.pause()
        if let observer { player?.removeTimeObserver(observer) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        observer = nil
        endObserver = nil
    }

    /// Video in der Mediathek sichern.
    static func save(_ story: Story) async -> Bool {
        guard let url = await AppModel.shared.messenger?.storyVideoURL(story.id) else { return false }
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { return false }
        return (try? await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: .video, fileURL: url, options: nil)
        }) != nil
    }
}
