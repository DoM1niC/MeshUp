import AVKit
import MeshUpCore
import SwiftUI

/// Video bzw. GIF eines Beitrags (FeedVideo der App): Vorschaubild mit Dauer, Laden mit Fortschritt; fertig geladen läuft es
/// stumm in Schleife („Videos automatisch abspielen“, GIFs immer), Antippen spielt es mit Ton ab – auch schon, während es lädt.
/// Größere Videos laden erst beim Antippen.
struct FeedVideoView: View {
    let item: FeedItem
    let video: FileOffer
    @State private var progress: FileProgress?
    @State private var url: URL?
    @State private var thumb: UIImage?
    @State private var animation: UIImage?
    @State private var playing = false
    private var feed: FeedModel { FeedModel.shared }

    private var isGifFile: Bool { video.mime == FeedRules.gifMime }
    private var loops: Bool { url != nil && (item.gif || feed.media.autoplay) }

    var body: some View {
        Color.black.opacity(0.85)
            .aspectRatio(ratio, contentMode: .fit)
            .overlay {
                if loops, let url {
                    if isGifFile {
                        if let animation { AnimatedImage(image: animation) } else { still }
                    } else {
                        LoopingVideo(url: url)
                    }
                } else {
                    still
                }
            }
            .overlay {
                if url != nil || progress != nil, !item.gif {
                    Image(systemName: "play.circle.fill").font(.system(size: 44)).foregroundStyle(.white).shadow(radius: 3)
                        .opacity(loops ? 0.7 : 1)
                }
            }
            .overlay(alignment: item.gif ? .center : .topTrailing) {
                if url == nil, let id = item.videoFile {
                    FeedDownloadButton(id: id, progress: progress).background(.ultraThinMaterial, in: Circle()).padding(6)
                }
            }
            .overlay(alignment: .bottomLeading) {
                Text(item.gif ? "GIF" : FeedTime.duration(video.durationMs))
                    .font(.caption2.bold()).padding(.horizontal, 5).padding(.vertical, 2)
                    .background(.black.opacity(0.5), in: Capsule()).foregroundStyle(.white)
                    .padding(6)
            }
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
            .onTapGesture {
                if !item.gif {
                    playing = item.videoFile != nil
                } else if url == nil, let id = item.videoFile {
                    Task { await feed.startDownload(id) }
                }
            }
            .feedFile(item.videoFile, $progress, $url)
            .task(id: video.idHex) { thumb = video.thumbnail.flatMap(UIImage.init(data:)) }
            .task(id: url) {
                guard isGifFile, let url, animation == nil else { return }
                animation = await Task.detached { FeedMedia.animation(url) }.value
            }
            .fullScreenCover(isPresented: $playing) { if let id = item.videoFile { VideoScreen(video: .feed(id)) } }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(item.gif ? Text("GIF") : Text("Video abspielen"))
            .accessibilityAddTraits(.isButton)
    }

    @ViewBuilder
    private var still: some View {
        if let thumb { Image(uiImage: thumb).resizable().scaledToFill() }
    }

    private var ratio: CGFloat {
        guard video.width > 0, video.height > 0 else { return 16 / 9 }
        return min(max(CGFloat(video.width) / CGFloat(video.height), 0.6), 2)
    }
}

/// Animiertes Bild (GIF) – SwiftUI selbst spielt UIImage-Animationen nicht ab.
struct AnimatedImage: UIViewRepresentable {
    let image: UIImage

    func makeUIView(context: Context) -> UIImageView {
        let view = UIImageView(image: image)
        view.contentMode = .scaleAspectFill
        view.clipsToBounds = true
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        view.startAnimating()
        return view
    }

    func updateUIView(_ view: UIImageView, context: Context) {
        if view.image !== image { view.image = image }
        view.startAnimating()
    }
}

/// „Laden“/„Pause“ mit Fortschrittsring für eine Feed-Datei (wie DownloadButton im Chat).
struct FeedDownloadButton: View {
    let id: String
    let progress: FileProgress?

    var body: some View {
        if let p = progress, !p.complete {
            Button {
                Task { p.wanted ? await FeedModel.shared.pauseDownload(id) : await FeedModel.shared.startDownload(id) }
            } label: {
                ZStack {
                    Circle().stroke(Color.secondary.opacity(0.3), lineWidth: 3)
                    Circle().trim(from: 0, to: p.fraction).stroke(Color.accentColor, lineWidth: 3).rotationEffect(.degrees(-90))
                    Image(systemName: p.wanted ? "pause.fill" : "arrow.down").font(.caption.bold())
                }
                .frame(width: 32, height: 32)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(p.wanted ? "Laden anhalten" : "Laden")
            .accessibilityValue("\(Int(p.fraction * 100)) %")
        }
    }
}

/// Marke „HD“ an einem Foto, dessen volle Qualität noch fehlt – mit Fortschritt, während sie lädt (feedPhotoPending der App).
struct FeedHDBadge: View {
    let progress: FileProgress?

    var body: some View {
        HStack(spacing: 3) {
            if let p = progress, p.wanted, !p.complete {
                ZStack {
                    Circle().stroke(.white.opacity(0.35), lineWidth: 2)
                    Circle().trim(from: 0, to: max(p.fraction, 0.05)).stroke(.white, lineWidth: 2).rotationEffect(.degrees(-90))
                }
                .frame(width: 10, height: 10)
            }
            Text("HD").font(.caption2.bold())
        }
        .padding(.horizontal, 5)
        .padding(.vertical, 2)
        .background(.black.opacity(0.55), in: Capsule())
        .foregroundStyle(.white)
        .padding(5)
        .accessibilityLabel(progress?.wanted == true ? Text("Volle Qualität lädt")
                                                     : Text("Volle Qualität noch nicht geladen – Foto öffnen, um sie zu laden"))
    }
}

/// Volle Fotos eines Beitrags (Fotos in hoher Qualität): fragt nach, bis alle da sind, und lädt sie verkleinert auf [side].
struct FeedFullPhotos: ViewModifier {
    let files: [String]
    let side: CGFloat
    @Binding var full: [Int: UIImage]
    @Binding var progress: [Int: FileProgress]

    func body(content: Content) -> some View {
        content.task(id: files) {
            while !Task.isCancelled {
                var pending = false
                for (i, id) in files.enumerated() where full[i] == nil {
                    let p = await FeedModel.shared.fileProgress(id)
                    progress[i] = p
                    if p?.complete == true, let url = await FeedModel.shared.fileURL(id) {
                        let side = side
                        full[i] = await Task.detached { FeedMedia.image(url, side: side) }.value
                    } else if p != nil {
                        pending = true
                    }
                }
                if !pending { return }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }
}

extension View {
    /// Stand einer Feed-Datei (Video, GIF) beobachten, bis sie ganz da ist (wie FileProgressModifier im Chat).
    func feedFile(_ id: String?, _ progress: Binding<FileProgress?>, _ url: Binding<URL?>) -> some View {
        task(id: id) {
            guard let id else { return }
            while !Task.isCancelled {
                let p = await FeedModel.shared.fileProgress(id)
                progress.wrappedValue = p
                if p?.complete == true {
                    url.wrappedValue = await FeedModel.shared.fileURL(id)
                    return
                }
                if p == nil { return }
                try? await Task.sleep(nanoseconds: 700_000_000)
            }
        }
    }

    func feedFullPhotos(_ files: [String], side: CGFloat, _ full: Binding<[Int: UIImage]>, _ progress: Binding<[Int: FileProgress]>) -> some View {
        modifier(FeedFullPhotos(files: files, side: side, full: full, progress: progress))
    }
}
