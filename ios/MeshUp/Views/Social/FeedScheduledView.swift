import MeshUpCore
import SwiftUI

/// Liste „Geplant“ (FeedProfileScreen der App): geplante Beiträge mit Zeitpunkt, Vorschau, „Jetzt posten“, „Bearbeiten“ (öffnet
/// den Editor mit allem, was geplant ist) und „Löschen“.
struct FeedScheduledView: View {
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        List {
            ForEach(feed.scheduled) { FeedScheduledRow(post: $0) }
        }
        .listStyle(.insetGrouped)
        .overlay {
            if feed.scheduled.isEmpty {
                ContentUnavailableView("Geplant", systemImage: "clock")
            }
        }
        .navigationTitle("Geplant")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Ein geplanter Beitrag: Zeitpunkt (bzw. „Nicht gepostet“ nach zwei Versuchen), Bild des ersten Fotos bzw. Videos, Text und
/// was sonst dranhängt.
struct FeedScheduledRow: View {
    let post: FeedScheduledPost
    @State private var thumb: UIImage?
    @State private var busy = false
    @State private var failed = false
    @State private var editing = false
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if let thumb {
                Image(uiImage: thumb).resizable().scaledToFill()
                    .frame(width: 48, height: 48)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
            }
            VStack(alignment: .leading, spacing: 4) {
                if post.failed {
                    Text("Nicht gepostet – „Jetzt posten“ versucht es erneut.").font(.subheadline.bold()).foregroundStyle(.red)
                } else {
                    Text("Wird gepostet: \(when)").font(.subheadline.bold()).foregroundStyle(.tint)
                }
                if !post.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text(post.text).lineLimit(2)
                }
                if !extras.isEmpty {
                    Text(extras).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                HStack(spacing: 16) {
                    Button("Jetzt posten") {
                        busy = true
                        Task {
                            failed = !(await feed.postScheduledNow(post.id))
                            busy = false
                        }
                    }
                    Button("Bearbeiten") { editing = true }.accessibilityIdentifier("feed.scheduled.edit")
                    Button("Löschen", role: .destructive) { Task { await feed.cancelScheduled(post.id) } }
                    if busy { ProgressView() }
                }
                .buttonStyle(.borderless)
                .disabled(busy)
                .padding(.top, 2)
            }
        }
        .padding(.vertical, 2)
        .task(id: post.thumbnail) {
            guard let url = post.thumbnail else { return }
            thumb = await Task.detached { FeedMedia.image(url, side: 160) }.value
        }
        .alert("Der Beitrag konnte nicht gesendet werden.", isPresented: $failed) { Button("OK") {} }
        .sheet(isPresented: $editing) { FeedComposerView(scheduled: post) }
    }

    private var when: String {
        Date(timeIntervalSince1970: Double(post.sendAt) / 1000).formatted(.dateTime.weekday(.abbreviated).day().month().hour().minute())
    }

    /// Was dranhängt: Fotos, Video bzw. GIF, Umfrage.
    private var extras: String {
        let c = post.content
        var parts = [String]()
        if c.video != nil {
            parts.append(c.gif ? String(localized: "GIF") : String(localized: "Video"))
        } else if c.images.count == 1 {
            parts.append(String(localized: "Foto"))
        } else if c.images.count > 1 {
            parts.append(String(localized: "\(c.images.count) Fotos"))
        }
        if c.hasPoll { parts.append(String(localized: "Umfrage")) }
        return parts.joined(separator: " · ")
    }
}
