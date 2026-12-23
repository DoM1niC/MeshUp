import MeshUpCore
import SwiftUI

/// Einstellungen → Speicher verwalten (StorageScreen der App): Belegung des Geräts, große und weitergeleitete Medien, Medien je
/// Chat, Zwischenspeicher. Gelöscht wird nur auf diesem Gerät; die Nachrichten bleiben.
struct StorageView: View {
    @Environment(AppModel.self) private var model
    @State private var report: StorageReport?
    /// Zwischenspeicher, der gerade geleert werden soll (CacheKind der App; Karten verwaltet iOS selbst).
    private enum Cache { case netAvatars, temporary }
    @State private var confirmCache: Cache?
    @State private var freed: Int64?

    var body: some View {
        Form {
            if let report {
                Section {
                    StorageBar(report: report)
                } footer: {
                    Text("MeshUp belegt \(storageBytes(report.mediaBytes + report.appBytes + report.cacheBytes))")
                }
                Section("Elemente prüfen und löschen") {
                    NavigationLink {
                        StorageItemsView(title: String(localized: "Größer als 5 MB"), filter: .large) { await reload() }
                    } label: {
                        LabeledContent("Größer als 5 MB", value: storageBytes(StorageRules.freed(report.large)))
                    }
                    NavigationLink {
                        StorageItemsView(title: String(localized: "Weitergeleitet"), filter: .forwarded) { await reload() }
                    } label: {
                        LabeledContent("Weitergeleitet", value: storageBytes(StorageRules.freed(report.forwarded)))
                    }
                }
                Section("Chats") {
                    if report.chats.isEmpty {
                        Text("Keine Medien auf diesem Gerät").foregroundStyle(.secondary)
                    }
                    // Gesperrte Chats verraten sich nicht: eine Zeile „Gesperrte Chats“, einzeln erst nach dem Entsperren.
                    let hidden = AccountModel.shared.chatsUnlocked ? [] : report.chats.filter { AccountModel.shared.isLocked($0.chat) }
                    if !hidden.isEmpty {
                        Button {
                            Task { await AccountModel.shared.unlockChats() }
                        } label: {
                            HStack(spacing: 12) {
                                Image(systemName: "lock.fill").frame(width: 32, height: 32)
                                Text("Gesperrte Chats")
                                Spacer()
                                Text(storageBytes(hidden.reduce(0) { $0 + $1.bytes })).foregroundStyle(.secondary)
                            }
                        }
                        .foregroundStyle(.primary)
                    }
                    ForEach(report.chats.filter { c in !hidden.contains { $0.chat == c.chat } }) { c in
                        NavigationLink {
                            StorageItemsView(title: model.name(of: c.chat), filter: .chat(c.chat)) { await reload() }
                        } label: {
                            HStack(spacing: 12) {
                                AvatarView(key: c.chat, name: model.name(of: c.chat), size: 32)
                                Text(model.name(of: c.chat))
                                Spacer()
                                Text(storageBytes(c.bytes)).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                // Feed (Account/FeedStorageSection.swift): Medien der Beiträge, die anderer löschen.
                FeedStorageSection { await reload() }
                Section {
                    if report.netAvatarBytes > 0 {
                        cacheRow("Profilbilder aus Netzen", symbol: "person.crop.circle", bytes: report.netAvatarBytes) { confirmCache = .netAvatars }
                    }
                    cacheRow("Temporäre Dateien", symbol: "clock.arrow.circlepath", bytes: report.cacheBytes) { confirmCache = .temporary }
                } header: {
                    Text("Zwischenspeicher")
                } footer: {
                    Text("Entsteht bei Bedarf neu – Profilbilder aus Netzen brauchen dafür eine Verbindung. Geteiltes, das noch gesendet wird, und Backups bleiben.")
                }
            } else {
                HStack {
                    ProgressView()
                    Text("Wird gezählt …").foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("Speicher verwalten")
        .navigationBarTitleDisplayMode(.inline)
        .task { await reload() }
        .confirmationDialog(confirmCache == .netAvatars ? "Profilbilder aus Netzen leeren?" : "Temporäre Dateien leeren?",
                            isPresented: Binding(get: { confirmCache != nil }, set: { if !$0 { confirmCache = nil } }), titleVisibility: .visible) {
            Button("Leeren", role: .destructive) {
                let cache = confirmCache
                Task {
                    guard let m = model.messenger else { return }
                    freed = cache == .netAvatars ? await m.clearNetAvatars() : await Task.detached { m.clearCache() }.value
                    await reload()
                }
            }
        }
        .alert(freed.map { String(localized: "\(storageBytes($0)) freigegeben") } ?? "", isPresented: Binding(get: { freed != nil }, set: { if !$0 { freed = nil } })) {
            Button("OK", role: .cancel) {}
        }
    }

    private func cacheRow(_ title: LocalizedStringKey, symbol: String, bytes: Int64, clear: @escaping () -> Void) -> some View {
        LabeledContent {
            HStack(spacing: 12) {
                Text(storageBytes(bytes))
                Button("Leeren", action: clear).buttonStyle(.borderless).disabled(bytes == 0)
            }
        } label: {
            Label(title, systemImage: symbol)
        }
    }

    private func reload() async {
        report = await model.messenger?.storageReport()
    }
}

/// Größe zum Anzeigen (z. B. „12,3 MB“).
func storageBytes(_ n: Int64) -> String { n.formatted(.byteCount(style: .file)) }

/// Balken: Medien, übriges MeshUp, andere Apps, frei.
private struct StorageBar: View {
    let report: StorageReport

    var body: some View {
        let total = max(1, Double(report.deviceTotal))
        let media = Double(report.mediaBytes) / total
        let app = Double(report.appBytes + report.cacheBytes) / total
        let free = Double(report.deviceFree) / total
        let other = max(0, 1 - media - app - free)
        VStack(alignment: .leading, spacing: 8) {
            Text("\(storageBytes(report.deviceTotal - report.deviceFree)) von \(storageBytes(report.deviceTotal)) auf dem Gerät belegt").font(.subheadline)
            GeometryReader { geo in
                HStack(spacing: 1) {
                    Rectangle().fill(.tint).frame(width: max(2, geo.size.width * media))
                    Rectangle().fill(.teal).frame(width: max(2, geo.size.width * app))
                    Rectangle().fill(.gray.opacity(0.6)).frame(width: geo.size.width * other)
                    Rectangle().fill(.gray.opacity(0.15))
                }
            }
            .frame(height: 10)
            .clipShape(Capsule())
            HStack(spacing: 12) {
                legend(MeshTheme.accent, "MeshUp-Medien")
                legend(.teal, "MeshUp sonstiges")
                legend(.gray.opacity(0.6), "Apps und sonstiges")
                legend(.gray.opacity(0.15), "Frei")
            }
            .font(.caption2)
            .foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }

    private func legend(_ color: Color, _ title: LocalizedStringKey) -> some View {
        HStack(spacing: 4) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(title)
        }
    }
}

/// Medien einer Auswahl: sortieren, mehrere wählen, löschen.
struct StorageItemsView: View {
    enum Filter: Equatable {
        case large
        case forwarded
        case chat(String)
    }

    let title: String
    let filter: Filter
    let changed: () async -> Void
    @Environment(AppModel.self) private var model
    @State private var items: [StorageItem] = []
    @State private var sort = StorageSort.newest
    @State private var selection = Set<String>()
    @State private var confirm = false

    var body: some View {
        List(selection: $selection) {
            if items.isEmpty {
                Text("Keine Medien auf diesem Gerät").foregroundStyle(.secondary)
            }
            ForEach(StorageRules.sort(items, sort)) { item in
                HStack(spacing: 12) {
                    Image(systemName: icon(item.kind)).frame(width: 28).foregroundStyle(.tint)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.name ?? label(item.kind)).lineLimit(1)
                        Text("\(model.name(of: item.chat)) · \(MessageText.time(item.at))").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Text(storageBytes(item.bytes)).font(.caption).foregroundStyle(.secondary)
                }
                .tag(item.id)
                .selectionDisabled(!item.deletable)
            }
        }
        .environment(\.editMode, .constant(.active))
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker("Sortieren", selection: $sort) {
                        Text("Neueste").tag(StorageSort.newest)
                        Text("Älteste").tag(StorageSort.oldest)
                        Text("Größte").tag(StorageSort.largest)
                    }
                    Button(selection.isEmpty ? "Alle auswählen" : "Auswahl aufheben") {
                        selection = selection.isEmpty ? Set(items.filter(\.deletable).map(\.id)) : []
                    }
                } label: { Image(systemName: "arrow.up.arrow.down") }
                .accessibilityLabel("Sortieren")
            }
            ToolbarItem(placement: .bottomBar) {
                Button(role: .destructive) { confirm = true } label: {
                    Text("Löschen (\(storageBytes(StorageRules.freed(items.filter { selection.contains($0.id) }))))")
                }
                .disabled(selection.isEmpty)
            }
        }
        .confirmationDialog("Löschen?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) { Task { await delete() } }
        } message: {
            Text("\(selection.count) Elemente werden nur auf diesem Gerät gelöscht. Die Nachrichten bleiben im Chat: Fotos als Platzhalter, Videos und Dateien lassen sich von Geräten, die sie noch haben, erneut laden.")
        }
        .task { await load() }
    }

    private func load() async {
        guard let report = await model.messenger?.storageReport() else { return }
        switch filter {
        case .large: items = report.large
        case .forwarded: items = report.forwarded
        case .chat(let chat): items = report.items.filter { $0.chat == chat && $0.kind != nil }
        }
        selection = selection.intersection(items.map(\.id))
    }

    private func delete() async {
        let chosen = items.filter { selection.contains($0.id) }
        _ = await model.messenger?.deleteStorage(chosen)
        selection = []
        await load()
        await changed()
        await model.refresh()
    }

    private func icon(_ kind: StorageItem.Kind?) -> String {
        switch kind {
        case .photo: "photo"
        case .video: "video"
        case .voice: "waveform"
        case .audio: "music.note"
        case .document: "doc"
        case .other, nil: "paperclip"
        }
    }

    private func label(_ kind: StorageItem.Kind?) -> String {
        switch kind {
        case .photo: String(localized: "Foto")
        case .video: String(localized: "Video")
        case .voice: String(localized: "Sprachnachricht")
        case .audio: String(localized: "Audio")
        case .document: String(localized: "Dokument")
        case .other, nil: String(localized: "Datei")
        }
    }
}
