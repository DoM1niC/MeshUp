import MeshUpCore
import PhotosUI
import SwiftUI

/// Reiter „Status“ (StoriesScreen der App): oben der eigene Status, darunter neue und angesehene Updates der Kontakte, stumm
/// geschaltete eingeklappt. Neuer Status als Text oder Foto; Status-Datenschutz oben rechts.
struct StatusListView: View {
    @State private var showText = false
    @State private var showPrivacy = false
    @State private var photoItem: PhotosPickerItem?
    @State private var photo: PhotoData?
    @State private var showMuted = false

    @State private var video: IdentifiedURL?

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
        let others = status.others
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
                }
                if others.isEmpty {
                    Text("Noch keine Updates von deinen Kontakten")
                        .foregroundStyle(.secondary)
                }
                if !recent.isEmpty {
                    Section("Neueste Updates") { ForEach(recent) { row($0) } }
                }
                if !viewed.isEmpty {
                    Section("Angesehene Updates") { ForEach(viewed) { row($0) } }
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
            .toolbar {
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

    private var myRow: some View {
        let mine = status.mine
        return Button {
            if mine.isEmpty { showText = true } else { status.open(author: myKey) }
        } label: {
            HStack(spacing: 12) {
                AvatarView(key: myKey, name: AppModel.shared.myName, size: 52, ring: status.ring(for: myKey))
                    .overlay(alignment: .bottomTrailing) {
                        if mine.isEmpty {
                            Image(systemName: "plus.circle.fill").foregroundStyle(.white, .tint).font(.title3)
                        }
                    }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Mein Status").font(.headline).foregroundStyle(.primary)
                    if let last = mine.last {
                        Text(Date(timeIntervalSince1970: Double(last.createdAt) / 1000), format: .relative(presentation: .named)).font(.subheadline).foregroundStyle(.secondary)
                    } else {
                        Text("Tippen, um Status hinzuzufügen").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .accessibilityIdentifier("status.mine")
    }

    private func row(_ group: StatusModel.AuthorStories) -> some View {
        Button { status.open(author: group.author) } label: {
            HStack(spacing: 12) {
                AvatarView(key: group.author, name: AppModel.shared.name(of: group.author), size: 52, ring: status.ring(for: group.author))
                VStack(alignment: .leading, spacing: 2) {
                    Text(AppModel.shared.name(of: group.author)).font(.headline).foregroundStyle(.primary)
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
