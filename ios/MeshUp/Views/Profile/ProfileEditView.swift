import MeshUpCore
import PhotosUI
import SwiftUI

/// Eigenes Profil bearbeiten (ProfileScreen der App): Profilbild (quadratisch zugeschnitten) und Banner (3:1), Name, Info (bis
/// 140 Zeichen) und wer Bild bzw. Info sehen darf.
struct ProfileEditView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var about = ""
    @State private var avatar: ProfileModel.ImageEdit = .keep
    @State private var banner: ProfileModel.ImageEdit = .keep
    @State private var avatarPreview: UIImage?
    @State private var bannerPreview: UIImage?
    @State private var photoVisibility: ProfileVisibility = .everyone
    @State private var aboutVisibility: ProfileVisibility = .everyone
    @State private var avatarItem: PhotosPickerItem?
    @State private var bannerItem: PhotosPickerItem?
    @State private var cropping: CropRequest?
    @State private var saving = false
    @State private var loaded = false

    private struct CropRequest: Identifiable {
        let id = UUID()
        let image: UIImage
        let banner: Bool
    }

    private var myKey: String { AppModel.shared.myKey }

    var body: some View {
        Form {
            Section {
                header
                PhotosPicker(selection: $avatarItem, matching: .images) { Label("Profilbild wählen", systemImage: "person.crop.circle") }
                    .accessibilityIdentifier("profile.avatar")
                if avatarPreview != nil {
                    Button("Profilbild entfernen", role: .destructive) {
                        avatar = .remove
                        avatarPreview = nil
                    }
                }
                PhotosPicker(selection: $bannerItem, matching: .images) { Label("Banner wählen", systemImage: "photo.artframe") }
                if bannerPreview != nil {
                    Button("Banner entfernen", role: .destructive) {
                        banner = .remove
                        bannerPreview = nil
                    }
                }
            }
            Section("Name") {
                TextField("Dein Name", text: $name)
                    .accessibilityIdentifier("profile.name")
            }
            Section {
                TextField("Hey, ich nutze MeshUp!", text: $about, axis: .vertical)
                    .lineLimit(1...4)
                    .onChange(of: about) { _, text in
                        let clean = ProfileRules.about(text)
                        if clean != text { about = clean }
                    }
                    .accessibilityIdentifier("profile.about")
            } header: {
                Text("Info")
            } footer: {
                Text("\(about.utf16.count)/\(ProfileRules.maxAbout)")
            }
            Section {
                Picker("Profilbild", selection: $photoVisibility) { visibilityOptions }
                Picker("Info", selection: $aboutVisibility) { visibilityOptions }
            } header: {
                Text("Datenschutz")
            } footer: {
                Text("Das Profilbild gilt auch für dein Banner. „Meine Kontakte“ sind Personen, die du gespeichert hast. Wer dein Bild nicht mehr sehen darf, verliert es – direkt verbundene Geräte sofort, alle anderen, sobald sie wieder erreichbar sind.")
            }
        }
        .navigationTitle("Profil")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Sichern") { save() }
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || saving)
                    .accessibilityIdentifier("profile.save")
            }
        }
        .onAppear(perform: load)
        .onChange(of: avatarItem) { _, item in pick(item, banner: false) }
        .onChange(of: bannerItem) { _, item in pick(item, banner: true) }
        .sheet(item: $cropping) { request in
            ImageCropView(image: request.image, aspect: request.banner ? 3 : 1) { cropped in
                cropping = nil
                guard let cropped else { return }
                if request.banner {
                    banner = .set(cropped)
                    bannerPreview = cropped
                } else {
                    avatar = .set(cropped)
                    avatarPreview = cropped
                }
            }
        }
    }

    private var header: some View {
        ZStack(alignment: .bottomLeading) {
            Group {
                if let bannerPreview {
                    Image(uiImage: bannerPreview).resizable().scaledToFill()
                } else {
                    Rectangle().fill(Color(.tertiarySystemFill))
                }
            }
            .frame(height: 110)
            .frame(maxWidth: .infinity)
            .clipped()
            Group {
                if let avatarPreview {
                    Image(uiImage: avatarPreview).resizable().scaledToFill()
                } else {
                    Avatar(name: name, key: myKey, size: 76)
                }
            }
            .frame(width: 76, height: 76)
            .clipShape(Circle())
            .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 3))
            .padding(.leading, 12)
            .offset(y: 30)
        }
        .padding(.bottom, 30)
        .listRowInsets(EdgeInsets())
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private var visibilityOptions: some View {
        Text("Alle").tag(ProfileVisibility.everyone)
        Text("Meine Kontakte").tag(ProfileVisibility.contacts)
        Text("Niemand").tag(ProfileVisibility.nobody)
    }

    /// Nur beim ersten Erscheinen – nach Bildauswahl und Zuschnitt bleiben die Änderungen stehen.
    private func load() {
        guard !loaded else { return }
        loaded = true
        let profile = ProfileModel.shared
        name = AppModel.shared.myName
        about = profile.about
        photoVisibility = profile.photoVisibility
        aboutVisibility = profile.aboutVisibility
        avatarPreview = profile.avatar(myKey)
        Task { bannerPreview = await profile.banner(of: myKey) }
    }

    private func pick(_ item: PhotosPickerItem?, banner: Bool) {
        guard let item else { return }
        if banner { bannerItem = nil } else { avatarItem = nil }
        Task {
            guard let data = try? await item.loadTransferable(type: Data.self), let image = UIImage(data: data) else { return }
            cropping = CropRequest(image: image.upright(), banner: banner)
        }
    }

    private func save() {
        saving = true
        Task {
            await ProfileModel.shared.save(name: name, about: about, avatar: avatar, banner: banner, photo: photoVisibility, aboutVisibility: aboutVisibility)
            saving = false
            dismiss()
        }
    }
}

/// Bild zuschneiden (ImageCropper der App): verschieben und zoomen, bis der Rahmen ([aspect] = Breite/Höhe) sitzt; Doppeltippen setzt
/// zurück, der Knopf unten dreht um 90°. [title] ersetzt „Profilbild“ bzw. „Banner“ (Gruppenbild, Gruppenbanner, Community);
/// [circle] = runder Rahmen bei 1:1, sonst ein abgerundetes Quadrat.
struct ImageCropView: View {
    let aspect: CGFloat
    var title: String?
    var circle: Bool
    let done: (UIImage?) -> Void
    @State private var image: UIImage
    @State private var zoom: CGFloat = 1
    @State private var lastZoom: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero
    @State private var frame: CGSize = .zero

    init(image: UIImage, aspect: CGFloat, title: String? = nil, circle: Bool = true, done: @escaping (UIImage?) -> Void) {
        self.aspect = aspect
        self.title = title
        self.circle = circle
        self.done = done
        _image = State(initialValue: image)
    }

    private var round: Bool { aspect == 1 && circle }

    private var shape: AnyShape {
        if round { return AnyShape(Circle()) }
        return AnyShape(RoundedRectangle(cornerRadius: aspect == 1 ? frame.width * 0.26 : 8, style: .continuous))
    }

    var body: some View {
        NavigationStack {
            GeometryReader { geo in
                ZStack {
                    Color.black
                    if frame != .zero {
                        let shown = shown(zoom)
                        Image(uiImage: image)
                            .resizable()
                            .frame(width: shown.width, height: shown.height)
                            .offset(offset)
                            .accessibilityHidden(true)
                        Rectangle()
                            .fill(.black.opacity(0.55))
                            .mask(Rectangle().overlay(shape.frame(width: frame.width, height: frame.height).blendMode(.destinationOut)).compositingGroup())
                            .allowsHitTesting(false)
                        ZStack {
                            if !round { thirds }
                            shape.stroke(.white, lineWidth: 1.5)
                        }
                        .frame(width: frame.width, height: frame.height)
                        .allowsHitTesting(false)
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture(count: 2) { withAnimation(.snappy) { reset() } }
                .gesture(move)
                .onChange(of: geo.size, initial: true) { _, size in
                    frame = cropSize(in: size)
                    reset()
                }
            }
            .background(.black)
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 12) {
                    Text("Ziehen zum Verschieben · Zwei Finger zum Zoomen").font(.footnote).foregroundStyle(.white.opacity(0.7))
                    Button { turn() } label: {
                        Image(systemName: "rotate.right").font(.title3).foregroundStyle(.white).frame(width: 48, height: 48).glassSurface(Circle(), interactive: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Drehen")
                    .accessibilityIdentifier("crop.rotate")
                }
                .padding(.bottom, 8)
                .frame(maxWidth: .infinity)
                .background(.black)
            }
            .navigationTitle(title ?? (aspect == 1 ? String(localized: "Profilbild zuschneiden") : String(localized: "Banner zuschneiden")))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { done(nil) } }
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { finish() } }
            }
            .toolbarBackground(.black, for: .navigationBar)
            .toolbarColorScheme(.dark, for: .navigationBar)
        }
        .preferredColorScheme(.dark)
    }

    /// Drittel-Linien helfen beim Ausrichten.
    private var thirds: some View {
        Path { p in
            for i in 1...2 {
                let x = frame.width * CGFloat(i) / 3
                p.move(to: CGPoint(x: x, y: 0))
                p.addLine(to: CGPoint(x: x, y: frame.height))
                let y = frame.height * CGFloat(i) / 3
                p.move(to: CGPoint(x: 0, y: y))
                p.addLine(to: CGPoint(x: frame.width, y: y))
            }
        }
        .stroke(.white.opacity(0.35), lineWidth: 1)
        .clipShape(shape)
    }

    private var move: some Gesture {
        DragGesture()
            .onChanged { g in offset = clamp(CGSize(width: lastOffset.width + g.translation.width, height: lastOffset.height + g.translation.height)) }
            .onEnded { _ in lastOffset = offset }
            .simultaneously(with: MagnifyGesture()
                .onChanged { g in
                    zoom = min(max(lastZoom * g.magnification, 1), 6)
                    // Beim Verkleinern gleich nachrücken – der Rahmen bleibt immer gefüllt.
                    offset = clamp(offset)
                }
                .onEnded { _ in
                    lastZoom = zoom
                    lastOffset = offset
                })
    }

    private func reset() {
        zoom = 1
        lastZoom = 1
        offset = .zero
        lastOffset = .zero
    }

    private func turn() {
        guard let cg = image.cgImage else { return }
        // Aufrecht gespeicherte Bilder (upright): eine Vierteldrehung im Uhrzeigersinn, neu gezeichnet.
        image = UIImage(cgImage: cg, scale: image.scale, orientation: .right).upright()
        reset()
    }

    private func finish() {
        guard frame != .zero else { return done(nil) }
        // Rahmen in Bildpunkten: Mitte des Bilds minus Verschiebung, Größe des Rahmens durch den Maßstab.
        let scale = base * zoom
        let w = frame.width / scale
        let h = frame.height / scale
        let x = image.size.width / 2 - offset.width / scale - w / 2
        let y = image.size.height / 2 - offset.height / scale - h / 2
        done(ProfileImages.crop(image, to: CGRect(x: x, y: y, width: w, height: h)))
    }

    /// Kleinster Maßstab, bei dem das Bild den Rahmen füllt.
    private var base: CGFloat { max(frame.width / max(1, image.size.width), frame.height / max(1, image.size.height)) }

    private func shown(_ zoom: CGFloat) -> CGSize { CGSize(width: image.size.width * base * zoom, height: image.size.height * base * zoom) }

    private func cropSize(in size: CGSize) -> CGSize {
        let width = max(1, min(size.width - 32, (size.height - 32) * aspect))
        return CGSize(width: width, height: width / aspect)
    }

    /// Das Bild muss den Rahmen immer ganz füllen.
    private func clamp(_ o: CGSize) -> CGSize {
        let shown = shown(zoom)
        let maxX = max(0, (shown.width - frame.width) / 2)
        let maxY = max(0, (shown.height - frame.height) / 2)
        return CGSize(width: min(max(o.width, -maxX), maxX), height: min(max(o.height, -maxY), maxY))
    }
}

extension UIImage {
    /// Aufrecht neu gezeichnet (EXIF-Ausrichtung angewandt), damit Zuschnitt in Bildpunkten stimmt.
    func upright() -> UIImage {
        guard imageOrientation != .up else { return self }
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in draw(in: CGRect(origin: .zero, size: size)) }
    }
}
