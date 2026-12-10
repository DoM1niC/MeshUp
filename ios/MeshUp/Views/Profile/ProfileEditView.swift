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

/// Bild zuschneiden: verschieben und zoomen, bis der Rahmen ([aspect] = Breite/Höhe) sitzt. [title] ersetzt „Profilbild“ bzw.
/// „Banner“ (Gruppenbild, Gruppenbanner, Community); [circle] = runder Rahmen bei 1:1, sonst ein abgerundetes Quadrat.
struct ImageCropView: View {
    let image: UIImage
    let aspect: CGFloat
    var title: String?
    var circle = true
    let done: (UIImage?) -> Void
    @State private var zoom: CGFloat = 1
    @State private var lastZoom: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero

    var body: some View {
        NavigationStack {
            GeometryReader { geo in
                let frame = cropSize(in: geo.size)
                let base = max(frame.width / image.size.width, frame.height / image.size.height)
                let shown = CGSize(width: image.size.width * base * zoom, height: image.size.height * base * zoom)
                ZStack {
                    Color.black
                    Image(uiImage: image)
                        .resizable()
                        .frame(width: shown.width, height: shown.height)
                        .offset(offset)
                    Rectangle()
                        .fill(.black.opacity(0.55))
                        .mask(
                            Rectangle().overlay(
                                Group {
                                    if aspect == 1 && circle {
                                        Circle()
                                    } else if aspect == 1 {
                                        RoundedRectangle(cornerRadius: frame.width * 0.26, style: .continuous)
                                    } else {
                                        Rectangle()
                                    }
                                }
                                .frame(width: frame.width, height: frame.height)
                                .blendMode(.destinationOut)
                            )
                            .compositingGroup()
                        )
                        .allowsHitTesting(false)
                }
                .contentShape(Rectangle())
                .gesture(
                    DragGesture()
                        .onChanged { g in
                            offset = clamp(CGSize(width: lastOffset.width + g.translation.width, height: lastOffset.height + g.translation.height), shown: shown, frame: frame)
                        }
                        .onEnded { _ in lastOffset = offset }
                        .simultaneously(with: MagnifyGesture()
                            .onChanged { g in
                                zoom = min(max(lastZoom * g.magnification, 1), 6)
                            }
                            .onEnded { _ in
                                lastZoom = zoom
                                let s = CGSize(width: image.size.width * base * zoom, height: image.size.height * base * zoom)
                                offset = clamp(offset, shown: s, frame: frame)
                                lastOffset = offset
                            })
                )
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { done(nil) } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Fertig") {
                            // Rahmen in Bildpunkten: Mitte des Bilds minus Verschiebung, Größe des Rahmens durch den Maßstab.
                            let scale = base * zoom
                            let w = frame.width / scale
                            let h = frame.height / scale
                            let x = image.size.width / 2 - offset.width / scale - w / 2
                            let y = image.size.height / 2 - offset.height / scale - h / 2
                            done(ProfileImages.crop(image, to: CGRect(x: x, y: y, width: w, height: h)))
                        }
                    }
                }
            }
            .ignoresSafeArea(edges: .bottom)
            .navigationTitle(title ?? (aspect == 1 ? String(localized: "Profilbild") : String(localized: "Banner")))
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    private func cropSize(in size: CGSize) -> CGSize {
        let width = min(size.width - 32, (size.height - 32) * aspect)
        return CGSize(width: width, height: width / aspect)
    }

    /// Das Bild muss den Rahmen immer ganz füllen.
    private func clamp(_ o: CGSize, shown: CGSize, frame: CGSize) -> CGSize {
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
