import AVKit
import MeshUpCore
import SwiftUI

// Video zuschneiden (Sendedialog, Feed, Teilen-Erweiterung).

enum VideoTrim {
    /// Ausschnitt ohne Umwandlung herausschneiden (umgewandelt wird danach je Qualitätsstufe).
    static func export(_ url: URL, range: ClosedRange<Double>) async throws -> URL {
        let asset = AVURLAsset(url: url)
        guard let session = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetPassthrough) else {
            throw MediaError(String(localized: "Video ließ sich nicht schneiden"))
        }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("trim-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let out = dir.appendingPathComponent(url.deletingPathExtension().lastPathComponent + ".mov")
        session.timeRange = CMTimeRange(start: CMTime(seconds: range.lowerBound, preferredTimescale: 600),
                                        end: CMTime(seconds: range.upperBound, preferredTimescale: 600))
        if #available(iOS 18, *) {
            do { try await session.export(to: out, as: .mov) } catch { throw MediaError(String(localized: "Video ließ sich nicht schneiden")) }
        } else {
            session.outputURL = out
            session.outputFileType = .mov
            await session.export()
            guard session.status == .completed else { throw MediaError(String(localized: "Video ließ sich nicht schneiden")) }
        }
        return out
    }

    static func time(_ s: Double) -> String {
        let t = Int(s.rounded())
        return String(format: "%d:%02d", t / 60, t % 60)
    }
}

/// „Video zuschneiden“: Video spielt die Auswahl in Schleife, darunter ein Filmstreifen mit zwei Griffen; oben
/// „0:12 – 1:42 · 1:30“. Die Griffe sind für VoiceOver Regler mit Zeitangabe.
struct VideoTrimView: View {
    @Environment(\.dismiss) private var dismiss
    let url: URL
    let initial: ClosedRange<Double>?
    let done: (ClosedRange<Double>?) -> Void
    @State private var duration: Double = 0
    @State private var start: Double = 0
    @State private var end: Double = 0
    @State private var frames: [UIImage] = []
    @State private var player = AVPlayer()
    @State private var loop: Any?
    @State private var dragStart: (Double, Double)?

    init(url: URL, range: ClosedRange<Double>?, done: @escaping (ClosedRange<Double>?) -> Void) {
        self.url = url
        self.initial = range
        self.done = done
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                VideoPlayer(player: player).frame(maxHeight: .infinity)
                Text("\(VideoTrim.time(start)) – \(VideoTrim.time(end)) · \(VideoTrim.time(end - start))")
                    .font(.subheadline.monospacedDigit()).foregroundStyle(.white)
                GeometryReader { geo in
                    let w = geo.size.width
                    let x0 = duration > 0 ? w * start / duration : 0
                    let x1 = duration > 0 ? w * end / duration : w
                    ZStack(alignment: .leading) {
                        HStack(spacing: 0) {
                            ForEach(frames.indices, id: \.self) { i in
                                Image(uiImage: frames[i]).resizable().scaledToFill().frame(width: w / CGFloat(max(1, frames.count)), height: 52).clipped()
                            }
                        }
                        .frame(width: w, height: 52, alignment: .leading)
                        .background(Color.gray.opacity(0.3))
                        Rectangle().fill(.black.opacity(0.6)).frame(width: max(0, x0), height: 52)
                        Rectangle().fill(.black.opacity(0.6)).frame(width: max(0, w - x1), height: 52).offset(x: x1)
                        RoundedRectangle(cornerRadius: 4).strokeBorder(.yellow, lineWidth: 3)
                            .frame(width: max(0, x1 - x0), height: 52).offset(x: x0)
                            .contentShape(Rectangle())
                            .gesture(DragGesture().onChanged { g in
                                let base = dragStart ?? (start, end)
                                if dragStart == nil { dragStart = (start, end) }
                                let len = base.1 - base.0
                                let d = g.translation.width / w * duration
                                let s = min(max(0, base.0 + d), duration - len)
                                start = s
                                end = s + len
                            }.onEnded { _ in dragStart = nil; restart() })
                        handle(x: x0, label: "Anfang", value: $start, other: end, isStart: true, width: w)
                        handle(x: x1, label: "Ende", value: $end, other: start, isStart: false, width: w)
                    }
                }
                .frame(height: 52)
                .padding(.horizontal, 20)
                .padding(.bottom, 20)
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle("Video zuschneiden")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        player.pause()
                        done(start <= 0.05 && end >= duration - 0.05 ? nil : start...end)
                        dismiss()
                    }
                }
            }
            .task { await load() }
            .onDisappear { player.pause() }
        }
    }

    private func handle(x: CGFloat, label: LocalizedStringKey, value: Binding<Double>, other: Double, isStart: Bool, width: CGFloat) -> some View {
        Capsule().fill(.yellow).frame(width: 14, height: 64)
            .offset(x: x - 7)
            .gesture(DragGesture().onChanged { g in
                let t = min(max(0, g.location.x / width * duration), duration)
                value.wrappedValue = isStart ? min(t, other - 1) : max(t, other + 1)
                player.seek(to: CMTime(seconds: value.wrappedValue, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
            }.onEnded { _ in restart() })
            .accessibilityElement()
            .accessibilityLabel(label)
            .accessibilityValue(VideoTrim.time(value.wrappedValue))
            .accessibilityAdjustableAction { dir in
                let step = 1.0
                let v = value.wrappedValue + (dir == .increment ? step : -step)
                value.wrappedValue = isStart ? min(max(0, v), other - 1) : max(min(duration, v), other + 1)
                restart()
            }
    }

    private func load() async {
        let asset = AVURLAsset(url: url)
        duration = (try? await asset.load(.duration).seconds) ?? 0
        start = initial?.lowerBound ?? 0
        end = initial?.upperBound ?? duration
        player.replaceCurrentItem(with: AVPlayerItem(asset: asset))
        restart()
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 160, height: 160)
        var out = [UIImage]()
        let n = 8
        for i in 0..<n {
            let t = CMTime(seconds: duration * (Double(i) + 0.5) / Double(n), preferredTimescale: 600)
            if let cg = try? await generator.image(at: t).image { out.append(UIImage(cgImage: cg)) }
        }
        frames = out
    }

    /// Auswahl in Schleife spielen.
    private func restart() {
        if let loop { player.removeTimeObserver(loop) }
        let s = start, e = end
        player.seek(to: CMTime(seconds: s, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        loop = player.addBoundaryTimeObserver(forTimes: [NSValue(time: CMTime(seconds: e, preferredTimescale: 600))], queue: .main) { [player] in
            player.seek(to: CMTime(seconds: s, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        player.play()
    }
}
