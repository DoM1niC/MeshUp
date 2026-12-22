import ImageIO
import MeshUpCore
import PhotosUI
import SwiftUI
import UIKit

/// „Layout“ wie bei WhatsApp (StoryCollageScreen der App): 2 bis 6 Fotos als Collage im Hochformat 9:16. Layout unten wählen,
/// jedes Foto im Feld ziehen und zoomen, lange drücken und auf ein anderes Feld ziehen tauscht. „Fertig“ rechnet das Bild
/// (1080 × 1920, Geometrie im Kern: Status/StoryCollage.swift) und öffnet es im Status-Editor.
struct StoryCollageView: View {
    /// Woher die Fotos kommen: aus der Mediathek oder als fertige Bilddaten (UI-Tests, Status/StatusTestHooks.swift).
    enum Source: Sendable {
        case picker(PhotosPickerItem)
        case data(Data)
    }

    let sources: [Source]
    @Environment(\.dismiss) private var dismiss
    @State private var photos: [UIImage]?
    @State private var layout = 0
    /// Welches Foto in welchem Feld liegt (Tauschen) und wie es darin liegt.
    @State private var order: [Int] = []
    @State private var pans: [Collage.Pan] = []
    @State private var dragFrom = -1
    @State private var dragAt = CGPoint.zero
    @State private var lastDrag = CGSize.zero
    @State private var lastZoom: CGFloat = 1
    @State private var saving = false
    @State private var failed = false
    @State private var result: UIImage?

    private var layouts: [[Collage.Cell]] { Collage.layouts(photos?.count ?? 0) }
    private var cells: [Collage.Cell] { layouts.isEmpty ? [] : layouts[min(layout, layouts.count - 1)] }

    var body: some View {
        if let result {
            PhotoStoryComposer(image: result)
        } else {
            collage
        }
    }

    private var collage: some View {
        VStack(spacing: 0) {
            HStack {
                Button { dismiss() } label: {
                    Image(systemName: "chevron.left").font(.title3.weight(.semibold)).foregroundStyle(.white)
                        .frame(width: 40, height: 40).background(.white.opacity(0.12), in: Circle())
                }
                .accessibilityLabel("Schließen")
                Spacer()
                Button(action: done) {
                    if saving { ProgressView().tint(.black) } else { Text("Fertig").font(.headline) }
                }
                .foregroundStyle(.black)
                .padding(.horizontal, 18)
                .padding(.vertical, 9)
                .background(.white, in: Capsule())
                .disabled(photos == nil || saving || cells.isEmpty)
                .accessibilityIdentifier("story.collage.done")
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            GeometryReader { geo in
                let width = min(geo.size.width, geo.size.height * 9 / 16)
                let height = width * 16 / 9
                ZStack {
                    if let photos, !cells.isEmpty {
                        canvas(photos, w: width, h: height)
                    } else {
                        ProgressView().tint(.white)
                    }
                }
                .frame(width: geo.size.width, height: geo.size.height)
            }
            .padding(.horizontal, 8)
            Text("Ziehen und zoomen zum Ausrichten · Lange drücken und ziehen zum Tauschen")
                .font(.caption)
                .foregroundStyle(.white.opacity(0.6))
                .multilineTextAlignment(.center)
                .padding(.top, 10)
                .padding(.horizontal, 16)
            // Passen alle Layouts, stehen sie mittig, sonst lässt sich die Reihe schieben.
            ViewThatFits(in: .horizontal) {
                layoutRow
                ScrollView(.horizontal, showsIndicators: false) { layoutRow }
            }
        }
        .background(Color.black.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .task { await load() }
        .alert("Collage konnte nicht erstellt werden", isPresented: $failed) { Button("OK") { if (photos?.count ?? 0) < Collage.minPhotos { dismiss() } } }
    }

    private var layoutRow: some View {
        HStack(spacing: 10) {
            ForEach(layouts.indices, id: \.self) { i in
                layoutButton(layouts[i], selected: i == layout) { choose(i) }
                    .accessibilityLabel("Layout \(i + 1) von \(layouts.count)")
                    .accessibilityAddTraits(i == layout ? .isSelected : [])
                    .accessibilityIdentifier("story.collage.layout")
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 14)
    }

    private func canvas(_ photos: [UIImage], w: CGFloat, h: CGFloat) -> some View {
        let target = dragFrom >= 0 ? Collage.hit(cells, w: w, h: h, x: dragAt.x, y: dragAt.y) : -1
        return ZStack(alignment: .topLeading) {
            Color.black
            ForEach(cells.indices, id: \.self) { i in
                let box = Collage.box(cells[i], w: w, h: h)
                if order.indices.contains(i), photos.indices.contains(order[i]) {
                    let image = photos[order[i]]
                    let dst = Collage.place(box, iw: image.size.width, ih: image.size.height, pan: pans.indices.contains(i) ? pans[i] : Collage.Pan())
                    Image(uiImage: image)
                        .resizable()
                        .frame(width: dst.width, height: dst.height)
                        .offset(x: dst.minX - box.minX, y: dst.minY - box.minY)
                        .frame(width: box.width, height: box.height, alignment: .topLeading)
                        .clipped()
                        .opacity(i == dragFrom ? 0.45 : 1)
                        .overlay {
                            if i == target && target != dragFrom { Rectangle().stroke(.white, lineWidth: 3) }
                        }
                        .contentShape(Rectangle())
                        .offset(x: box.minX, y: box.minY)
                        .gesture(swapGesture(i, w: w, h: h))
                        .simultaneousGesture(panGesture(i, box: box, image: image))
                        .simultaneousGesture(zoomGesture(i, box: box, image: image))
                        .accessibilityIdentifier("story.collage.cell")
                }
            }
        }
        .frame(width: w, height: h)
        .clipShape(RoundedRectangle(cornerRadius: 4))
        .coordinateSpace(name: "collage")
    }

    /// Lange drücken und ziehen: zwei Felder tauschen ihre Fotos (beide wieder mittig).
    private func swapGesture(_ i: Int, w: CGFloat, h: CGFloat) -> some Gesture {
        LongPressGesture(minimumDuration: 0.5)
            .sequenced(before: DragGesture(minimumDistance: 0, coordinateSpace: .named("collage")))
            .onChanged { value in
                if case .second(true, let drag) = value {
                    if dragFrom < 0 {
                        dragFrom = i
                        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                    }
                    if let drag { dragAt = drag.location }
                }
            }
            .onEnded { _ in
                guard dragFrom >= 0 else { return }
                let target = Collage.hit(cells, w: w, h: h, x: dragAt.x, y: dragAt.y)
                if target >= 0 && target != dragFrom, order.indices.contains(target) {
                    order.swapAt(dragFrom, target)
                    pans[dragFrom] = Collage.Pan()
                    pans[target] = Collage.Pan()
                }
                dragFrom = -1
            }
    }

    private func panGesture(_ i: Int, box: CGRect, image: UIImage) -> some Gesture {
        DragGesture(minimumDistance: 4)
            .onChanged { v in
                guard dragFrom < 0, pans.indices.contains(i) else { return }
                let dx = v.translation.width - lastDrag.width
                let dy = v.translation.height - lastDrag.height
                lastDrag = v.translation
                pans[i] = Collage.gesture(pans[i], cell: box, iw: image.size.width, ih: image.size.height, dx: dx, dy: dy, zoom: 1)
            }
            .onEnded { _ in lastDrag = .zero }
    }

    private func zoomGesture(_ i: Int, box: CGRect, image: UIImage) -> some Gesture {
        MagnifyGesture()
            .onChanged { v in
                guard dragFrom < 0, pans.indices.contains(i), lastZoom > 0 else { return }
                let z = v.magnification / lastZoom
                lastZoom = v.magnification
                pans[i] = Collage.gesture(pans[i], cell: box, iw: image.size.width, ih: image.size.height, dx: 0, dy: 0, zoom: z)
            }
            .onEnded { _ in lastZoom = 1 }
    }

    /// Ein Layout zur Wahl: seine Felder als kleines Symbol, gewählt weiß hinterlegt.
    private func layoutButton(_ cells: [Collage.Cell], selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Canvas { ctx, size in
                for c in cells {
                    let r = CGRect(x: c.left * size.width + 1, y: c.top * size.height + 1,
                                   width: (c.right - c.left) * size.width - 2, height: (c.bottom - c.top) * size.height - 2)
                    ctx.stroke(Path(roundedRect: r, cornerRadius: 2), with: .color(selected ? .black : .white), lineWidth: 1.6)
                }
            }
            .frame(width: 20, height: 28)
            .frame(width: 56, height: 56)
            .background(selected ? Color.white : Color.white.opacity(0.08), in: Circle())
        }
        .buttonStyle(.plain)
    }

    private func choose(_ i: Int) {
        guard i != layout else { return }
        layout = i
        pans = pans.map { _ in Collage.Pan() }
    }

    private func load() async {
        guard photos == nil else { return }
        let side: CGFloat = sources.count <= 3 ? 1600 : 1200
        var loaded = [UIImage]()
        for source in sources.prefix(Collage.maxPhotos) {
            let data: Data?
            switch source {
            case .picker(let item): data = try? await item.loadTransferable(type: Data.self)
            case .data(let bytes): data = bytes
            }
            if let data,
               let image = await Task.detached(operation: { StoryCollageRender.decode(data, side: side).map(Box.init) }).value?.image {
                loaded.append(image)
            }
        }
        order = Array(loaded.indices)
        pans = loaded.map { _ in Collage.Pan() }
        photos = loaded
        if loaded.count < Collage.minPhotos { failed = true }
    }

    private func done() {
        guard let photos, !saving else { return }
        saving = true
        let chosen = cells
        let placement = order
        let lies = pans
        let sources = photos.map(Box.init)
        Task {
            let image = await Task.detached { StoryCollageRender.render(chosen, sources.map(\.image), order: placement, pans: lies).map(Box.init) }.value
            saving = false
            if let image { result = image.image } else { failed = true }
        }
    }

    private struct Box: @unchecked Sendable { let image: UIImage }
}

/// Fotos laden und die Collage rechnen (renderCollage der App).
enum StoryCollageRender {
    /// Foto aufrecht, längste Seite höchstens [side] px.
    nonisolated static func decode(_ data: Data, side: CGFloat) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                                        kCGImageSourceThumbnailMaxPixelSize: side]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
    }

    /// Das fertige Bild: jedes Foto in seinem Feld wie in der Vorschau, dazwischen schwarze Linien.
    nonisolated static func render(_ cells: [Collage.Cell], _ photos: [UIImage], order: [Int], pans: [Collage.Pan]) -> UIImage? {
        guard !cells.isEmpty else { return nil }
        let w = CGFloat(Collage.width)
        let h = CGFloat(Collage.height)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: w, height: h), format: format).image { ctx in
            UIColor.black.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
            for (i, cell) in cells.enumerated() {
                guard order.indices.contains(i), photos.indices.contains(order[i]) else { continue }
                let photo = photos[order[i]]
                let box = Collage.box(cell, w: w, h: h)
                let dst = Collage.place(box, iw: photo.size.width, ih: photo.size.height, pan: pans.indices.contains(i) ? pans[i] : Collage.Pan())
                ctx.cgContext.saveGState()
                ctx.cgContext.clip(to: box)
                photo.draw(in: dst)
                ctx.cgContext.restoreGState()
            }
        }
    }
}
