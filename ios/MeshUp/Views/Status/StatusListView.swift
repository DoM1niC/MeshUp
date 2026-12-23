import MeshUpCore
import PhotosUI
import SwiftUI

/// Reiter „Status“ (StoriesScreen der App): oben der eigene Status, darunter neue und angesehene Updates der Kontakte, stumm
/// geschaltete eingeklappt. Neuer Status als Text, aus der Kamera (Foto oder Video), aus der Mediathek oder als Collage („Layout“);
/// sind Status aus einem Netz da, filtern Chips nach „Alle“, „MeshUp“ und je Netz (UpdatesTab der App). Status-Datenschutz oben rechts.
struct StatusListView: View {
    @State private var showText = false
    @State private var showPrivacy = false
    @State private var photoItem: PhotosPickerItem?
    @State private var photo: PhotoData?
    @State private var showMuted = false

    @State private var video: IdentifiedURL?
    /// Kamera für einen Status (Status/StoryEditorApp.swift) und was sie aufgenommen hat.
    @State private var camera: CameraMode?
    @State private var shot: Shot?
    /// Aufnahme, bis die Kamera ganz zu ist – dann öffnet der Editor.
    @State private var taken: Shot?
    /// „Layout“: mehrere Fotos zu einer Collage (Status/StoryCollageView.swift).
    @State private var layoutItems: [PhotosPickerItem] = []
    @State private var collage: CollageItems?
    @State private var filter = StoryFilter.all

    private struct Shot: Identifiable {
        let id = UUID()
        let media: CapturedMedia
    }

    private struct CollageItems: Identifiable {
        let id = UUID()
        let sources: [StoryCollageView.Source]
    }

    private struct PhotoData: Identifiable {
        let id = UUID()
        let data: Data
    }

    private struct IdentifiedURL: Identifiable {
        let id = UUID()
        let url: URL
    }

    private var status: StatusModel { StatusModel.shared }
    private var myKey: String { AppModel.shared.myKey }

    var body: some View {
        let all = status.others
        // Filter nur, solange Status aus einem Netz da sind; ist das Netz weg, wieder „Alle“.
        let networks = StoryLists.networks(all.map(\.author))
        let active = StoryLists.valid(filter, networks: networks)
        let others = all.filter { StoryLists.matches($0.author, active) }
        let muted = others.filter { status.muted.contains($0.author) }
        let recent = others.filter { !status.muted.contains($0.author) && !$0.allViewed }
        let viewed = others.filter { !status.muted.contains($0.author) && $0.allViewed }
        NavigationStack {
            List {
                Section {
                    myRow
                    Button { showText = true } label: { Label("Textstatus", systemImage: "textformat") }
                        .accessibilityIdentifier("status.newText")
                    PhotosPicker(selection: $photoItem, matching: .any(of: [.images, .videos])) {
                        Label("Foto- oder Videostatus", systemImage: "photo")
                    }
                    .accessibilityIdentifier("status.newPhoto")
                    if ChatCameraFlow.available {
                        Button { camera = .photo } label: { Label("Kamera", systemImage: "camera") }
                            .accessibilityIdentifier("status.camera")
                        Button { camera = .video } label: { Label("Video", systemImage: "video") }
                            .accessibilityIdentifier("status.video")
                    }
                    PhotosPicker(selection: $layoutItems, maxSelectionCount: Collage.maxPhotos, matching: .images) {
                        Label("Layout", systemImage: "square.grid.2x2")
                    }
                    .accessibilityIdentifier("status.layout")
                    #if DEBUG
                    testRows
                    #endif
                }
                if !networks.isEmpty { filterChips(networks, active: active, authors: all.map(\.author)) }
                if all.isEmpty {
                    Text("Noch keine Updates von deinen Kontakten")
                        .foregroundStyle(.secondary)
                }
                if !recent.isEmpty {
                    Section("Neueste Updates") { ForEach(recent) { row($0, among: recent) } }
                }
                if !viewed.isEmpty {
                    Section("Angesehene Updates") { ForEach(viewed) { row($0, among: viewed) } }
                }
                if !muted.isEmpty {
                    Section {
                        if showMuted { ForEach(muted) { row($0).opacity(0.6) } }
                    } header: {
                        Button { showMuted.toggle() } label: {
                            HStack {
                                Text("Stummgeschaltet (\(muted.count))")
                                Spacer()
                                Text(showMuted ? "Ausblenden" : "Anzeigen")
                            }
                        }
                    }
                }
            }
            .navigationTitle("Status")
            .navigationBarTitleDisplayMode(.inline)
            // „Gespeichert“, „Weitergeleitet“ … auch, wenn der Betrachter schon zu ist.
            .chatNotices(bottom: 12)
            .toolbar {
                UpdatesPicker()
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showPrivacy = true } label: { Image(systemName: "lock") }
                        .accessibilityLabel("Status-Datenschutz")
                }
            }
            .refreshable { await status.refresh() }
            // Abgelaufene verschwinden auch ohne neue Ereignisse (24 h ab Empfang).
            .task {
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(60))
                    await status.refresh()
                }
            }
            .sheet(isPresented: $showPrivacy) { StoryPrivacyView() }
            .modifier(NetStatusAdditions())
            .fullScreenCover(isPresented: $showText) { TextStoryComposer() }
            .fullScreenCover(item: $photo) { PhotoStoryComposer(data: $0.data) }
            // Videostatus (Status/StoryVideo.swift).
            .fullScreenCover(item: $video) { VideoStoryComposer(url: $0.url) }
            .fullScreenCover(item: $camera, onDismiss: {
                shot = taken
                taken = nil
            }) { mode in
                CameraScreen(modes: CameraModes.status, start: mode) { taken = Shot(media: $0) }
            }
            .fullScreenCover(item: $shot) { s in
                switch s.media {
                case .photo(let image): PhotoStoryComposer(image: image)
                case .video(let url): VideoStoryComposer(url: url)
                }
            }
            .fullScreenCover(item: $collage) { StoryCollageView(sources: $0.sources) }
            .onChange(of: layoutItems) { _, items in
                guard !items.isEmpty else { return }
                layoutItems = []
                // Ein Foto allein geht gleich in den Editor.
                if items.count >= Collage.minPhotos {
                    collage = CollageItems(sources: items.map { .picker($0) })
                } else if let item = items.first {
                    Task { if let data = try? await item.loadTransferable(type: Data.self) { photo = PhotoData(data: data) } }
                }
            }
            .onChange(of: photoItem) { _, item in
                guard let item else { return }
                photoItem = nil
                Task {
                    if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                        if let movie = try? await item.loadTransferable(type: PickedMovie.self) { video = IdentifiedURL(url: movie.url) }
                    } else if let data = try? await item.loadTransferable(type: Data.self) {
                        photo = PhotoData(data: data)
                    }
                }
            }
        }
    }

    #if DEBUG
    /// Nur für UI-Tests (Status/StatusTestHooks.swift): erzeugte Fotos und ein erzeugtes Video statt Mediathek und Kamera.
    @ViewBuilder private var testRows: some View {
        if StatusTestHooks.photos > 0 {
            Button {
                let data = (0..<StatusTestHooks.photos).map(StatusTestHooks.photo)
                if data.count >= Collage.minPhotos { collage = CollageItems(sources: data.map { .data($0) }) } else { photo = PhotoData(data: data[0]) }
            } label: { Label { Text(verbatim: "Testfotos") } icon: { Image(systemName: "photo.stack") } }
            .accessibilityIdentifier("status.testPhotos")
        }
        if StatusTestHooks.video {
            Button {
                Task {
                    let start = Date()
                    do {
                        video = IdentifiedURL(url: try await StatusTestHooks.makeVideo())
                        NSLog("StatusTestHooks: Testvideo nach %.1f s", Date().timeIntervalSince(start))
                    } catch { NSLog("StatusTestHooks: Testvideo fehlgeschlagen: %@", "\(error)") }
                }
            } label: { Label { Text(verbatim: "Testvideo") } icon: { Image(systemName: "film") } }
            .accessibilityIdentifier("status.testVideo")
        }
    }
    #endif

    /// Chips über der Liste: „Alle“, „MeshUp“ und je Netz mit seinem Namen.
    private func filterChips(_ networks: [String], active: StoryFilter, authors: [String]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip(String(localized: "Alle"), active == .all) { filter = .all }
                chip(String(localized: "MeshUp"), active == .meshup) { filter = .meshup }
                ForEach(networks, id: \.self) { n in
                    let name = authors.first { StoryLists.network(ofAuthor: $0) == n }.flatMap { NetworksModel.shared.networkName(ofGhost: $0) } ?? n.capitalized
                    chip(name, active == .network(n)) { filter = .network(n) }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 4)
        }
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
        .accessibilityIdentifier("status.filters")
    }

    private func chip(_ label: String, _ selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            FilterChipLabel(title: Text(label), selected: selected)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("status.filter")
    }

    private var myRow: some View {
        let mine = status.mine
        let uploading = status.uploading
        return Button {
            if mine.isEmpty { showText = true } else { status.open(author: myKey) }
        } label: {
            HStack(spacing: 12) {
                AvatarView(key: myKey, name: AppModel.shared.myName, size: 52, ring: uploading == nil ? status.ring(for: myKey) : .none)
                    .scaleEffect(uploading == nil ? 1 : 0.84)
                    .overlay { if let uploading { uploadRing(uploading) } }
                    .overlay(alignment: .bottomTrailing) {
                        if mine.isEmpty && uploading == nil {
                            Image(systemName: "plus.circle.fill").foregroundStyle(.white, .tint).font(.title3)
                        }
                    }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Mein Status").font(.headline).foregroundStyle(Color.primary)
                    if let uploading {
                        Text("Wird gesendet … \(Int(uploading * 100)) %").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                    } else if let last = mine.last {
                        Text(Date(timeIntervalSince1970: Double(last.createdAt) / 1000), format: .relative(presentation: .named)).font(.subheadline).foregroundStyle(.secondary)
                    } else {
                        Text("Tippen, um Status hinzuzufügen").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
        }
        // Ruhige Zeile wie die der Kontakte, nicht in der Akzentfarbe.
        .foregroundStyle(Color.primary, Color.secondary)
        .accessibilityIdentifier("status.mine")
    }

    /// Fortschritt eines eigenen Videos, das gerade umgewandelt wird, um das Profilbild.
    private func uploadRing(_ progress: Double) -> some View {
        ZStack {
            Circle().stroke(Color(.systemGray5), lineWidth: 3)
            Circle().trim(from: 0, to: max(0.02, progress))
                .stroke(.tint, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(.linear(duration: 0.25), value: progress)
        }
        .padding(1.5)
        .accessibilityHidden(true)
    }

    /// [among]: der Abschnitt – nach dem letzten Status geht es mit dem nächsten Kontakt daraus weiter (Stummgeschaltete einzeln).
    private func row(_ group: StatusModel.AuthorStories, among: [StatusModel.AuthorStories] = []) -> some View {
        Button { status.open(author: group.author, among: among.map(\.author)) } label: {
            HStack(spacing: 12) {
                AvatarView(key: group.author, name: AppModel.shared.name(of: group.author), size: 52, ring: status.ring(for: group.author, list: true))
                VStack(alignment: .leading, spacing: 2) {
                    Text(AppModel.shared.name(of: group.author)).font(.headline).foregroundStyle(Color.primary)
                    Text(Date(timeIntervalSince1970: Double(group.latest) / 1000), format: .relative(presentation: .named)).font(.subheadline).foregroundStyle(.secondary)
                    // Kontakt im Netz: Plakette „über WhatsApp“.
                    if let net = NetworksModel.shared.networkName(ofGhost: group.author) {
                        Text(NetText.via(net)).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .contextMenu {
            Button(status.muted.contains(group.author) ? "Stummschaltung aufheben" : "Stummschalten") {
                let author = group.author
                let muted = status.muted.contains(author)
                Task { await status.setMuted(author, !muted) }
            }
        }
        .accessibilityIdentifier("status.row")
    }
}
