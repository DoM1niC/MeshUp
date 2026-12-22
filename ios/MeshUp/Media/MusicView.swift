import AVFoundation
import MeshUpCore
import SwiftUI

/// Musik (AudioBubble der App): Cover, „Titel – Interpret“ aus den Tags, Wiedergabe mit Leiste und 1×/1,5×/2× – auch schon, während
/// die Datei lädt (Ring um den Knopf); noch nicht angefordert, steht dort „Laden“.
struct MusicView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var cover: UIImage?
    @State private var label: String?
    @State private var player: FilePlayer?
    @State private var problem: FilePlayer.Problem?
    @State private var rate: Float = 1
    /// Stelle, solange man am Regler zieht.
    @State private var seeking: Double?

    private var downloading: Bool { url == nil && progress?.wanted == true && progress?.complete == false }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 10) {
                ZStack {
                    if let cover { Image(uiImage: cover).resizable().scaledToFill() } else { Image(systemName: "music.note").font(.title2).foregroundStyle(.tint) }
                }
                .frame(width: 48, height: 48)
                .background(Color(.tertiarySystemFill))
                .clipShape(RoundedRectangle(cornerRadius: 6))
                VStack(alignment: .leading, spacing: 2) {
                    Text(label ?? MessageMedia.musicTitle(file.name)).font(.subheadline.bold()).lineLimit(2)
                    Text(subtitle).font(.caption.monospacedDigit()).foregroundStyle(.secondary).accessibilityIdentifier("music.state")
                }
                Spacer(minLength: 0)
                if problem != .unsupported, url != nil || downloading { playButton } else if url == nil { DownloadButton(message: message, progress: progress) }
                if player != nil {
                    Button(rate == 1 ? "1×" : (rate == 1.5 ? "1,5×" : "2×")) {
                        rate = rate == 1 ? 1.5 : (rate == 1.5 ? 2 : 1)
                        player?.rate = rate
                    }
                    .font(.caption.bold()).buttonStyle(.bordered).controlSize(.mini)
                }
            }
            if let player, player.duration > 0 {
                Slider(value: Binding(get: { min(seeking ?? player.position, player.duration) }, set: { seeking = $0 }), in: 0...player.duration) { dragging in
                    guard !dragging, let to = seeking else { return }
                    player.seek(to: to)
                    seeking = nil
                }
                .controlSize(.mini)
                .accessibilityLabel("Wiedergabeposition")
                .accessibilityValue(MessageMedia.duration(Int64(player.position * 1000)))
            }
            if downloading, let progress {
                HStack(spacing: 6) {
                    Text(PlaybackTexts.loading(progress)).font(.caption2.monospacedDigit()).foregroundStyle(.secondary).lineLimit(1)
                    Spacer(minLength: 0)
                    Button { Task { await model.pauseDownload(message) } } label: { Image(systemName: "xmark").font(.caption2.bold()) }
                        .buttonStyle(.plain).foregroundStyle(.secondary)
                        .accessibilityLabel("Laden anhalten")
                }
            }
        }
        .frame(minWidth: 230)
        .fileProgress(message, $progress, $url)
        .task(id: url) {
            if cover == nil, let data = await model.thumbnail(message) { cover = UIImage(data: data) }
            if let url {
                let tags = await AudioFileInfo.titleAndArtist(url)
                if let title = tags.title?.trimmingCharacters(in: .whitespaces), !title.isEmpty {
                    label = tags.artist.map { "\(title) – \($0)" } ?? title
                }
            }
        }
        .onChange(of: player?.problem) { _, p in
            guard let p else { return }
            problem = p
            stop()
        }
        .onDisappear { stop() }
    }

    private var playButton: some View {
        let playing = player?.playing == true
        return Button { toggle() } label: {
            ZStack {
                if player?.buffering == true {
                    ProgressView()
                } else {
                    Image(systemName: playing ? "pause.circle.fill" : "play.circle.fill").font(.system(size: 30))
                }
                if downloading, let progress {
                    Circle().stroke(Color.secondary.opacity(0.3), lineWidth: 3)
                    Circle().trim(from: 0, to: progress.fraction).stroke(Color.accentColor, lineWidth: 3).rotationEffect(.degrees(-90))
                }
            }
            .frame(width: 38, height: 38)
            .contentShape(Circle())
        }
        .buttonStyle(.plain).foregroundStyle(.tint)
        .accessibilityLabel(playing ? "Pause" : (downloading ? "Schon während des Ladens abspielen" : "Abspielen"))
        .accessibilityIdentifier("music.play")
    }

    private var subtitle: String {
        switch problem {
        case .unsupported: return String(localized: "Format nicht abspielbar")
        case .some(let p): return String(localized: "Wiedergabe fehlgeschlagen (\(PlaybackTexts.reason(p)))")
        case nil: break
        }
        let known = player.map { $0.duration > 0 ? Int64($0.duration * 1000) : 0 } ?? 0
        let length = known > 0 ? known : Int64(file.durationMs)
        if let player, length > 0 { return MessageMedia.duration(Int64((seeking ?? player.position) * 1000)) + " / " + MessageMedia.duration(length) }
        return length > 0 ? MessageMedia.duration(length) : ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file)
    }

    private func toggle() {
        if let player { return player.playing ? player.pause() : player.play() }
        problem = nil
        Task {
            guard let p = await open(), player == nil else { return }
            try? AVAudioSession.sharedInstance().setCategory(.playback)
            // Am Ende wieder am Anfang, wie in der App.
            p.ended = { stop() }
            p.rate = rate
            player = p
            p.play()
        }
    }

    private func open() async -> FilePlayer? {
        if let url { return FilePlayer(url: url) }
        return await model.mediaStream(message).map { FilePlayer(stream: $0) }
    }

    private func stop() {
        player?.close()
        player = nil
        seeking = nil
    }
}
