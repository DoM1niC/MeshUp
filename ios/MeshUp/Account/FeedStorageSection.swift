import MeshUpCore
import SwiftUI

/// „Speicher verwalten“ → Feed (ManageStorageScreen der App): was die Medien der Beiträge belegen, davon von anderen; „Löschen“
/// entfernt die Beiträge anderer mit Medien von diesem Gerät (eigene Beiträge und die Kommentare darunter bleiben).
struct FeedStorageSection: View {
    /// Nach dem Löschen: die übrige Zählung neu.
    let changed: () async -> Void
    @State private var usage: FeedUsage?
    @State private var confirm = false

    var body: some View {
        Section {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Medien der Beiträge")
                    Text(usage.map { String(localized: "\(storageBytes($0.bytes)) · davon \(storageBytes($0.foreignBytes)) von anderen") } ?? String(localized: "Wird gezählt …"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("storage.feed")
                Spacer()
                Button("Löschen", role: .destructive) { confirm = true }
                    .buttonStyle(.borderless)
                    .disabled((usage?.foreignPosts ?? 0) == 0)
                    .accessibilityIdentifier("storage.feed.delete")
            }
        } header: {
            Text("Feed")
        } footer: {
            Text("Fotos, Videos, GIFs und Linkbilder der Beiträge im Feed. Löschen entfernt die Beiträge anderer mit Medien von diesem Gerät – eigene Beiträge und die Kommentare darunter bleiben.")
        }
        .task { usage = await FeedModel.shared.storage() }
        .alert("Medien fremder Beiträge löschen?", isPresented: $confirm) {
            Button("Löschen", role: .destructive) {
                Task {
                    _ = await FeedModel.shared.deleteForeignMedia()
                    usage = await FeedModel.shared.storage()
                    await changed()
                }
            }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text(message)
        }
    }

    private var message: String {
        let posts = usage?.foreignPosts ?? 0
        let bytes = storageBytes(usage?.foreignBytes ?? 0)
        return posts == 1
            ? String(localized: "\(posts) Beitrag anderer mit Fotos, Videos oder Linkbildern (\(bytes)) verschwindet von diesem Gerät und kommt nicht von selbst wieder. Eigene Beiträge und die Kommentare darunter bleiben.")
            : String(localized: "\(posts) Beiträge anderer mit Fotos, Videos oder Linkbildern (\(bytes)) verschwinden von diesem Gerät und kommen nicht von selbst wieder. Eigene Beiträge und die Kommentare darunter bleiben.")
    }
}
