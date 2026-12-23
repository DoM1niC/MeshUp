import MeshUpCore
import SwiftUI

/// Musik und andere Tondateien (AudioBubble der App): Cover, Titel und Interpret, Abspielen – auch schon, während die Datei lädt (Ring im
/// Knopf) –, Leiste zum Spulen mit Zeit und Tempo, darunter Typ und Größe mit „Speichern“ und „Teilen“. Gespielt wird im [MusicPlayer] der
/// App: läuft beim Verlassen des Chats weiter und steht auf dem Sperrbildschirm.
struct MusicView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.bubbleMedia) private var frame
    let message: ChatMessage
    let file: MessageMedia.FileRef
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var cover: UIImage?
    @State private var title: String?
    @State private var artist: String?

    private var music: MusicPlayer { MediaModel.shared.music }
    private var downloading: Bool { url == nil && progress?.wanted == true && progress?.complete == false }

    var body: some View {
        let look = MeshTheme.chat
        let meta = message.outgoing ? look.metaOut : look.metaIn
        let active = music.message?.id == message.id
        let player = active ? music.player : nil
        let broken = music.unplayable.contains(file.fileId)
        let known = player.map { $0.duration > 0 ? $0.duration : nil } ?? nil
        let duration = known ?? Double(file.durationMs) / 1000
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                ZStack {
                    if let cover { Image(uiImage: cover).resizable().scaledToFill() } else {
                        look.unreadBadge.opacity(0.16)
                        Image(systemName: "music.note").font(.title2).foregroundStyle(look.unreadBadge)
                    }
                }
                .frame(width: 52, height: 52)
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title ?? MessageMedia.musicTitle(file.name)).font(.subheadline.weight(.semibold)).lineLimit(artist == nil ? 2 : 1)
                    if let artist { Text(artist).font(.footnote).foregroundStyle(meta).lineLimit(1) }
                }
                Spacer(minLength: 0)
            }
            HStack(spacing: 10) {
                if broken {
                    if let url { ShareLink(item: url) { circle("square.and.arrow.up") }.buttonStyle(.plain).accessibilityLabel("Teilen") } else { circle("music.note") }
                } else if url != nil || downloading {
                    PlayCircle(playing: player?.playing == true, ring: downloading ? progress?.fraction ?? 0 : nil,
                               waiting: active && (music.opening || player?.buffering == true),
                               label: downloading && player?.playing != true ? String(localized: "Schon während des Ladens abspielen") : nil) { music.toggle(message) }
                        .accessibilityIdentifier("music.play")
                } else {
                    Button { Task { await model.startDownload(message) } } label: { circle("arrow.down") }
                        .buttonStyle(.plain).accessibilityLabel("Laden").disabled(progress == nil)
                }
                VStack(alignment: .leading, spacing: 0) {
                    let at = player?.position ?? 0
                    SeekBar(progress: duration > 0 ? at / duration : 0, loaded: url != nil ? 1 : progress?.fraction ?? 0, played: look.unreadBadge,
                            rest: look.unreadBadge.opacity(0.32), enabled: !broken && (url != nil || downloading) && duration > 0,
                            value: MessageMedia.duration(Int64(at * 1000))) { music.seek(message, to: $0) }
                    HStack {
                        Text(broken ? String(localized: "Format nicht abspielbar") : time(player, duration))
                            .font(.caption2.monospacedDigit()).foregroundStyle(meta).accessibilityIdentifier("music.state")
                        Spacer(minLength: 4)
                        if active { RateChip(rate: music.rate) { music.cycleRate() } }
                    }
                    .frame(minHeight: active ? 26 : 14)
                }
            }
            HStack(spacing: 14) {
                Text(downloading ? progress.map(PlaybackTexts.loading) ?? "" : details)
                    .font(.caption2.monospacedDigit()).foregroundStyle(meta).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                if downloading {
                    Button { Task { await model.pauseDownload(message) } } label: { small("xmark") }.accessibilityLabel("Laden anhalten")
                } else if let url {
                    Button { Task { await MediaSave.save([message]) } } label: { small("square.and.arrow.down") }.accessibilityLabel("Speichern")
                    ShareLink(item: url) { small("square.and.arrow.up") }.accessibilityLabel("Teilen")
                }
            }
            .buttonStyle(.plain)
            .foregroundStyle(meta)
        }
        .frame(width: min(300, max(230, frame.full - BubbleMetrics.textX * 2)))
        .fileProgress(message, $progress, $url)
        .task(id: url) {
            if cover == nil, let data = await model.thumbnail(message) { cover = UIImage(data: data) }
            guard let url, let tags = await FileLabels.shared.loaded(file, url) else { return }
            title = tags.title
            artist = tags.artist
        }
    }

    private var details: String {
        AudioTypes.label(name: file.name, mime: file.mime) + " · " + ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file)
    }

    private func time(_ player: FilePlayer?, _ duration: Double) -> String {
        let length = MessageMedia.duration(Int64(duration * 1000))
        guard let player else { return duration > 0 ? length : "" }
        let at = MessageMedia.duration(Int64(player.position * 1000))
        return duration > 0 ? at + " / " + length : at
    }

    private func circle(_ symbol: String) -> some View {
        Image(systemName: symbol).font(.system(size: 17, weight: .semibold)).foregroundStyle(MeshTheme.chat.unreadBadge)
            .frame(width: 44, height: 44)
            .background(MeshTheme.chat.unreadBadge.opacity(0.16), in: Circle())
            .contentShape(Circle())
    }

    private func small(_ symbol: String) -> some View { Image(systemName: symbol).font(.footnote).frame(width: 28, height: 28).contentShape(Rectangle()) }
}
