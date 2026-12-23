import AVKit
import MeshUpCore
import SwiftUI

/// Woher der Player ein Video bekommt: aus einem Chat oder einem Feed-Beitrag – fertig als Datei, sonst als Strom, während es lädt.
@MainActor
struct PlayableVideo {
    var url: () async -> URL?
    var stream: () async -> FileStream?
    var progress: () async -> FileProgress?

    static func chat(_ message: ChatMessage, _ model: AppModel) -> PlayableVideo {
        PlayableVideo(url: { await model.fileURL(message) }, stream: { await model.mediaStream(message) }, progress: { await model.fileProgress(message) })
    }

    static func feed(_ id: String) -> PlayableVideo {
        PlayableVideo(url: { await FeedModel.shared.fileURL(id) }, stream: { await AppModel.shared.messenger?.feedVideoStream(id) },
                      progress: { await FeedModel.shared.fileProgress(id) })
    }
}

enum PlaybackTexts {
    /// „42 % von 12 MB · 1,2 MB/s“ bzw. „… · warte auf ein Gerät mit der Datei“, solange etwas fehlt.
    static func loading(_ p: FileProgress) -> String {
        let size = ByteCountFormatter.string(fromByteCount: p.size, countStyle: .file)
        let rate = p.sources == 0 ? String(localized: "warte auf ein Gerät mit der Datei")
                                  : ByteCountFormatter.string(fromByteCount: Int64(p.bytesPerSecond), countStyle: .file) + "/s"
        return String(localized: "\(Int(p.fraction * 100)) % von \(size) · \(rate)")
    }

    static func reason(_ problem: FilePlayer.Problem) -> String {
        switch problem {
        case .gone: return String(localized: "Datei gelöscht")
        case .unreadable: return String(localized: "Datei beschädigt")
        case .unsupported: return String(localized: "Format nicht abspielbar")
        case .failed(let text): return text
        }
    }
}

/// Video im Vollbild (VideoPlayerScreen der App): spielt schon, während es lädt – mit Stand des Ladens; Spulen zieht die Stelle vor.
/// Teilen erst, wenn es ganz da ist.
struct VideoScreen: View {
    @Environment(\.dismiss) private var dismiss
    let video: PlayableVideo
    @State private var player: FilePlayer?
    @State private var url: URL?
    @State private var progress: FileProgress?
    @State private var missing = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player {
                VideoPlayer(player: player.player).ignoresSafeArea().accessibilityIdentifier("video.player")
            }
            if let problem = missing ? .gone : player?.problem {
                Text("Video lässt sich nicht abspielen: \(PlaybackTexts.reason(problem))")
                    .multilineTextAlignment(.center)
                    .padding(16)
                    .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 12))
                    .padding(24)
                    .accessibilityIdentifier("video.problem")
            } else if player?.buffering ?? true {
                ProgressView().controlSize(.large).tint(.white).allowsHitTesting(false).accessibilityIdentifier("video.buffering")
            }
        }
        .foregroundStyle(.white)
        .overlay(alignment: .topTrailing) {
            HStack(alignment: .top) {
                if let progress, !progress.complete, url == nil {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(PlaybackTexts.loading(progress)).font(.caption.monospacedDigit())
                        ProgressView(value: progress.fraction).tint(.white)
                    }
                    .padding(8)
                    .background(.black.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("video.loading")
                }
                Spacer(minLength: 0)
                if let url {
                    ShareLink(item: url) { Image(systemName: "square.and.arrow.up.circle.fill") }.accessibilityLabel("Teilen")
                }
                Button { dismiss() } label: { Image(systemName: "xmark.circle.fill") }.accessibilityLabel("Schließen")
            }
            .font(.largeTitle)
            .foregroundStyle(.white)
            .padding()
        }
        .task { await load() }
        .onDisappear {
            player?.close()
            SoundSources.shared.release()
        }
    }

    private func load() async {
        url = await video.url()
        if let url {
            player = FilePlayer(url: url)
        } else if let stream = await video.stream() {
            player = FilePlayer(stream: stream)
        } else {
            missing = true
        }
        // Inzwischen geschlossen: nicht im Hintergrund losspielen.
        guard !Task.isCancelled else {
            player?.close()
            return
        }
        player?.joinSound()
        player?.play()
        while !Task.isCancelled, url == nil, !missing {
            progress = await video.progress()
            if progress?.complete == true { url = await video.url() }
            try? await Task.sleep(for: .milliseconds(500))
        }
    }
}
