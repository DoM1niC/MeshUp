import MeshUpCore
import PhotosUI
import SwiftUI

/// Foto wählen und zuschneiden (Fotos → ImageCropView): [aspect] 1 = quadratisch (Gruppenbild, Community), 3 = Banner;
/// [circle] = runder Rahmen (Gruppenbild), sonst ein abgerundetes Quadrat (Community). [picked] bekommt den Ausschnitt.
struct CroppedPhotoPicker<Label: View>: View {
    let aspect: CGFloat
    let title: String
    var circle = true
    let picked: (UIImage) -> Void
    @ViewBuilder let label: () -> Label
    @State private var item: PhotosPickerItem?
    @State private var picking = false
    @State private var cropping: CropImage?

    private struct CropImage: Identifiable {
        let id = UUID()
        let image: UIImage
    }

    var body: some View {
        // Knopf + photosPicker statt PhotosPicker { label }: dessen Label-Closure ist Sendable und verträgt kein generisches Label.
        Button { picking = true } label: { label() }
            .photosPicker(isPresented: $picking, selection: $item, matching: .images)
            .onChange(of: item) { _, value in
                guard let value else { return }
                item = nil
                Task {
                    guard let data = try? await value.loadTransferable(type: Data.self), let image = UIImage(data: data) else { return }
                    cropping = CropImage(image: image.upright())
                }
            }
            .sheet(item: $cropping) { c in
                ImageCropView(image: c.image, aspect: aspect, title: title, circle: circle) { cropped in
                    cropping = nil
                    if let cropped { picked(cropped) }
                }
            }
    }
}

/// Ein Bild groß ansehen (Gruppenbild, Banner, Bild einer Community) – im Fotobetrachter des Feeds.
struct ViewedImage: Identifiable {
    let id = UUID()
    let image: UIImage
}

extension View {
    /// Zeigt [image] bildschirmfüllend, solange es gesetzt ist.
    func imageViewer(_ image: Binding<ViewedImage?>) -> some View {
        fullScreenCover(item: image) { v in FeedPhotoViewer(images: [v.image], start: 0) }
    }
}

/// Kopf der Gruppeninfo: Banner (wenn eins da ist) und Gruppenbild – antippen zeigt sie groß; Admins ändern bzw. entfernen beide
/// mit Zuschneiden (GroupScreens der App: EditableProfileHeader bzw. ProfileHeader).
struct GroupInfoImages: View {
    @Environment(AppModel.self) private var model
    let group: GroupInfo
    let avatar: Data?
    let isAdmin: Bool
    @State private var banner: UIImage?
    @State private var viewer: ViewedImage?

    var body: some View {
        VStack(spacing: 10) {
            if let banner {
                Image(uiImage: banner)
                    .resizable()
                    .scaledToFill()
                    .frame(maxWidth: .infinity)
                    .frame(height: 120)
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .contentShape(Rectangle())
                    .onTapGesture { viewer = ViewedImage(image: banner) }
                    .accessibilityLabel("Gruppenbanner")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("group.banner")
            }
            GroupAvatarView(id: group.id, name: group.name, hash: group.avatarHash, size: 96, data: avatar)
                .offset(y: banner == nil ? 0 : -40)
                .padding(.bottom, banner == nil ? 0 : -40)
                .onTapGesture {
                    if let image = avatar.flatMap(UIImage.init(data:)) { viewer = ViewedImage(image: image) }
                }
                .accessibilityAddTraits(avatar == nil ? [] : .isButton)
        }
        .task(id: group.bannerHash) {
            banner = group.bannerHash == nil ? nil : await model.groupBanner(group.id).flatMap(UIImage.init(data:))
        }
        .imageViewer($viewer)
    }
}

/// Bild und Banner der Gruppe ändern bzw. entfernen (nur Admins).
struct GroupImageControls: View {
    @Environment(AppModel.self) private var model
    let group: GroupInfo
    let hasAvatar: Bool

    var body: some View {
        HStack(spacing: 8) {
            CroppedPhotoPicker(aspect: 1, title: String(localized: "Gruppenbild zuschneiden")) { image in
                Task { await model.setGroupAvatar(group.id, image: image) }
            } label: { Text("Bild ändern") }
            CroppedPhotoPicker(aspect: 3, title: String(localized: "Gruppenbanner zuschneiden")) { image in
                Task { await model.setGroupBanner(group.id, image: image) }
            } label: { Text("Banner ändern") }
                .accessibilityIdentifier("group.bannerChange")
            if hasAvatar || group.bannerHash != nil {
                Menu {
                    if hasAvatar {
                        Button(role: .destructive) { Task { await model.setGroupAvatar(group.id, photo: nil) } } label: { Label("Bild entfernen", systemImage: "trash") }
                    }
                    if group.bannerHash != nil {
                        Button(role: .destructive) { Task { await model.setGroupBanner(group.id, image: nil) } } label: { Label("Banner entfernen", systemImage: "trash") }
                    }
                } label: { Image(systemName: "ellipsis").frame(minHeight: 16) }
                    .accessibilityLabel("Bild oder Banner entfernen")
            }
        }
        .buttonBorderShape(.capsule)
        .buttonStyle(.bordered)
        .font(.footnote)
    }
}
