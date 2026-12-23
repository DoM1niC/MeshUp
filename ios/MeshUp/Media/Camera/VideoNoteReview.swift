import AVFoundation
import SwiftUI

/// Videonotiz vor dem Senden (VideoNoteReview der App): rundes Video mit Ton zum Ansehen (Antippen spielt und hält an, der Ring
/// zeigt die Stelle), oben Verwerfen nach Rückfrage und die Dauer, unten Empfänger und Senden.
struct VideoNoteReview: View {
    let url: URL
    let limitReached: Bool
    let recipient: String?
    let discard: () -> Void
    let send: () -> Void
    @State private var player = AVPlayer()
    @State private var playing = false
    @State private var position = 0.0
    @State private var duration = 0.0
    @State private var observer: Any?
    @State private var confirm = false

    var body: some View {
        ZStack {
            GeometryReader { geo in
                let circle = min(geo.size.width, geo.size.height * 0.55) * 0.86
                Button(action: toggle) {
                    PlayerLayerView(player: player)
                        .frame(width: circle, height: circle)
                        .clipShape(Circle())
                        .overlay {
                            if !playing {
                                Image(systemName: "play.fill").font(.system(size: 32)).foregroundStyle(.white)
                                    .frame(width: 72, height: 72).glassSurface(Circle())
                            }
                        }
                        .overlay {
                            Circle().trim(from: 0, to: duration > 0 ? min(1, position / duration) : 0)
                                .stroke(MeshTheme.accent, style: StrokeStyle(lineWidth: 4, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                                .padding(-7)
                        }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(playing ? "Videonotiz anhalten" : "Videonotiz abspielen")
                .position(x: geo.size.width / 2, y: geo.size.height / 2 - 36)
            }
            .ignoresSafeArea()
            VStack(spacing: 6) {
                ZStack {
                    Text(VideoTrim.time(playing || position > 0 ? position : duration))
                        .font(.headline.monospacedDigit()).foregroundStyle(.white)
                    HStack {
                        Button { confirm = true } label: {
                            Image(systemName: "xmark").font(.system(size: 18, weight: .medium)).foregroundStyle(.white)
                                .frame(width: 46, height: 46).glassSurface(Circle(), interactive: true).contentShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Verwerfen")
                        .confirmationDialog("Videonotiz verwerfen?", isPresented: $confirm, titleVisibility: .visible) {
                            Button("Verwerfen", role: .destructive) {
                                stop()
                                discard()
                            }
                            Button("Behalten", role: .cancel) {}
                        }
                        Spacer()
                    }
                }
                if limitReached {
                    Text("Videonotizen sind höchstens eine Minute lang").font(.caption).foregroundStyle(.white.opacity(0.8))
                }
                Spacer()
                HStack {
                    if let recipient {
                        Label(recipient, systemImage: "person.fill").font(.subheadline).foregroundStyle(.white).lineLimit(1)
                            .padding(.horizontal, 14).padding(.vertical, 9)
                            .glassSurface(Capsule())
                            .accessibilityLabel("An \(recipient)")
                    }
                    Spacer()
                    Button {
                        stop()
                        send()
                    } label: { RoundGlyph(symbol: "arrow.up") }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Videonotiz senden")
                        .accessibilityIdentifier("camera.note.send")
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        .task { await load() }
        .onDisappear { stop() }
        .onReceive(NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification)) { note in
            guard note.object as? AVPlayerItem === player.currentItem else { return }
            playing = false
            position = 0
            player.seek(to: .zero)
        }
    }

    private func load() async {
        player.replaceCurrentItem(with: AVPlayerItem(url: url))
        duration = (try? await AVURLAsset(url: url).load(.duration).seconds) ?? 0
        guard observer == nil else { return }
        observer = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 20), queue: .main) { time in
            MainActor.assumeIsolated { if playing { position = time.seconds } }
        }
    }

    private func toggle() {
        playing.toggle()
        if playing { player.play() } else { player.pause() }
    }

    private func stop() {
        player.pause()
        playing = false
        if let observer { player.removeTimeObserver(observer) }
        observer = nil
    }
}

/// Bild eines Players ohne Bedienelemente.
private struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer

    final class Layered: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        // swiftlint:disable:next force_cast
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }

    func makeUIView(context: Context) -> Layered {
        let v = Layered()
        v.playerLayer.videoGravity = .resizeAspectFill
        v.playerLayer.player = player
        return v
    }

    func updateUIView(_ view: Layered, context: Context) { view.playerLayer.player = player }
}
