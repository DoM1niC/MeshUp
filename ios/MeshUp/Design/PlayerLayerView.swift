import AVFoundation
import SwiftUI

/// Bild eines Players ohne Bedienelemente; bis zum ersten Bild durchsichtig.
struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer
    var gravity = AVLayerVideoGravity.resizeAspectFill

    final class Layered: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        // swiftlint:disable:next force_cast
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }

    func makeUIView(context: Context) -> Layered {
        let v = Layered()
        v.isUserInteractionEnabled = false
        v.playerLayer.videoGravity = gravity
        v.playerLayer.player = player
        return v
    }

    func updateUIView(_ view: Layered, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }

    static func dismantleUIView(_ view: Layered, coordinator: ()) { view.playerLayer.player = nil }
}

/// Video stumm in Schleife (GIF, Vorschau im Feed): lässt die Musik anderer Apps laufen und hält das Display nicht wach.
struct LoopingVideo: View {
    let url: URL
    @Environment(\.scenePhase) private var phase
    @State private var player: AVQueuePlayer?
    @State private var looper: AVPlayerLooper?

    var body: some View {
        ZStack { if let player { PlayerLayerView(player: player) } else { Color.clear } }
            .onAppear {
                if player == nil {
                    let p = AVQueuePlayer()
                    p.isMuted = true
                    p.preventsDisplaySleepDuringVideoPlayback = false
                    looper = AVPlayerLooper(player: p, templateItem: AVPlayerItem(url: url))
                    player = p
                }
                SoundSources.shared.quiet()
                player?.play()
            }
            .onDisappear { player?.pause() }
            .onChange(of: phase) { _, now in if now == .active { player?.play() } }
            .accessibilityHidden(true)
    }
}
