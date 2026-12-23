import MeshUpCore
import SwiftUI

/// Was Kontaktinfo, Gruppeninfo und die Info eines Netz-Chats gemeinsam haben (ContactInfoScreen, GroupScreens und NetInfoScreen der
/// App): die Knopfreihe unter dem Namen, der Streifen mit den neuesten Medien, markierte Nachrichten und die Einstellungen des Chats.

// ---------------------------------------------------------------- Knöpfe

/// Große Knöpfe unter dem Namen – Nachricht, Anrufen, Video, Suchen, Hinzufügen –, so wie in Kontakte auf dem iPhone. Es steht nur da,
/// was in diesem Chat geht.
struct ChatInfoButtons: View {
    let chat: String
    /// Netz-Gruppen und Gruppen haben kein „Nachricht“ und (über die Info) keine Anrufe.
    var direct = true
    /// Ohne Chat (Netz-Kontakt, dem noch nie geschrieben wurde) gibt es nichts zu durchsuchen.
    var searchable = true
    var add: (() -> Void)?
    let leave: () -> Void
    @State private var calls = (voice: false, video: false)

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            if direct {
                button("Nachricht", "message.fill", id: "info.message") { ChatJump.open(chat, leave: leave) }
                if calls.voice { button("Anrufen", "phone.fill", id: "info.call") { call(video: false) } }
                if calls.video { button("Video", "video.fill", id: "info.video") { call(video: true) } }
            }
            if searchable { button("Suchen", "magnifyingglass", id: "info.search") { ChatJump.open(chat, search: true, leave: leave) } }
            if let add { button("Hinzufügen", "person.badge.plus", id: "info.add", run: add) }
        }
        .buttonStyle(InfoButtonStyle())
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .task(id: chat) { await load() }
    }

    private func button(_ title: LocalizedStringKey, _ symbol: String, id: String, run: @escaping () -> Void) -> some View {
        Button(action: run) {
            VStack(spacing: 5) {
                Image(systemName: symbol).font(.title3).frame(height: 24)
                Text(title).font(.caption).lineLimit(1).minimumScaleFactor(0.7)
            }
        }
        .accessibilityIdentifier(id)
    }

    /// Die Bridge selbst ist kein Gesprächspartner; bei Blockierten geht kein Anruf.
    private func load() async {
        guard direct, let m = AppModel.shared.messenger else { return }
        if chat.isNetChat {
            calls = (await m.netCallable(chat), await m.netVideoCallable(chat))
        } else {
            let usable = m.store.netBridge(chat)?.paired != true && chat != m.myKey
            let blocked = await m.contact(chat)?.blocked == true
            calls = (usable && !blocked, usable && !blocked)
        }
    }

    private func call(video: Bool) {
        ChatJump.after(leave) { Task { await CallController.shared.start(chat, video: video) } }
    }
}

private struct InfoButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(MeshTheme.accent)
            .frame(maxWidth: .infinity, minHeight: 58)
            .padding(.horizontal, 4)
            .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.6 : 1)
    }
}

// ---------------------------------------------------------------- Medien und Markierte

/// „Medien, Links und Doks“ mit Zahl und den neuesten Fotos und Videos, darunter „Markierte Nachrichten“.
struct ChatInfoContent: View {
    let chat: String
    let title: String
    /// Zu einer Nachricht springen: schließt die Info und zeigt sie im Chat.
    let leave: () -> Void
    @State private var count = 0
    @State private var starred = 0
    @State private var strip = [ChatMessage]()
    @State private var sheet: Sheet?
    @State private var lightbox: ChatMediaView.LightboxStart?
    @Namespace private var lightboxSpace

    private enum Sheet: String, Identifiable {
        case media, starred
        var id: String { rawValue }
    }

    var body: some View {
        Section {
            Button { sheet = .media } label: {
                InfoValueRow("Medien, Links und Doks", symbol: "photo.on.rectangle", value: count > 0 ? "\(count)" : String(localized: "Keine"))
            }
            .accessibilityIdentifier("info.media")
            // An einer Zeile, nicht am Abschnitt – dort hinge jedes Blatt an jeder Zeile.
            .task(id: AppModel.shared.chats.first { $0.id == chat }?.last?.id) { await load() }
            .task(id: ChatsModel.shared.starred) { await load() }
            .sheet(item: $sheet, onDismiss: { Task { await load() } }) { s in
                switch s {
                case .media: ChatMediaView(chat: chat, title: title) { jump($0.id) }
                case .starred:
                    NavigationStack {
                        StarredMessagesView(chat: chat) { jump($0.id) }
                            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { sheet = nil } } }
                    }
                }
            }
            .fullScreenCover(item: $lightbox) { start in
                ChatLightbox(chat: chat, startId: start.id) { m in
                    lightbox = nil
                    jump(m.id)
                }
                .environment(\.lightboxSpace, lightboxSpace)
            }
            if !strip.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: 6) {
                        ForEach(strip) { m in
                            Button { lightbox = .init(id: m.id) } label: {
                                GalleryCell(message: m).frame(width: 88, height: 88).clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .lightboxSource(m.id)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 16)
                }
                .environment(\.lightboxSpace, lightboxSpace)
                .frame(height: 88)
                .padding(.vertical, 10)
                .listRowInsets(EdgeInsets())
            }
            Button { sheet = .starred } label: {
                InfoValueRow("Markierte Nachrichten", symbol: "star", value: starred > 0 ? "\(starred)" : String(localized: "Keine"))
            }
            .accessibilityIdentifier("info.starred")
        }
        .foregroundStyle(Color.primary)
    }

    private func load() async {
        guard let store = AppModel.shared.messenger?.store else { return }
        let chat = chat
        let found = await Task.detached { (store.mediaCount(chat: chat), store.starredCount(chat: chat), store.mediaStrip(chat: chat)) }.value
        (count, starred, strip) = found
    }

    /// Erst das innere Blatt, dann die Info, dann im Chat springen – nacheinander, sonst bleibt eins stehen.
    private func jump(_ id: String) {
        ChatJump.after({ sheet = nil }) {
            ChatJump.shared.pending[chat] = id
            ChatJump.open(chat, leave: leave)
        }
    }
}

/// Zeile mit Symbol, Titel, Wert und Pfeil.
struct InfoValueRow: View {
    let title: LocalizedStringKey
    let symbol: String
    let value: String

    init(_ title: LocalizedStringKey, symbol: String, value: String) {
        self.title = title
        self.symbol = symbol
        self.value = value
    }

    var body: some View {
        HStack {
            Label(title, systemImage: symbol)
            Spacer(minLength: 8)
            Text(value).foregroundStyle(.secondary)
            Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
        }
        .contentShape(Rectangle())
    }
}

// ---------------------------------------------------------------- Einstellungen des Chats

/// Stummschalten, Status stummschalten, selbstlöschende Nachrichten, Favorit, Hintergrund und „Chat sperren“.
struct ChatInfoSettings: View {
    @Environment(AppModel.self) private var model
    let chat: String
    /// Status von … stummschalten (nur gespeicherte Kontakte).
    var storyAuthor: String?
    /// Selbstlöschende Nachrichten: im Einzelchat jeder, in Gruppen die Admins.
    var timer = false
    /// Broadcast-Listen bekommen nichts: kein Stummschalten, kein Favorit.
    var incoming = true
    @State private var flags = ChatsModel.shared
    @State private var account = AccountModel.shared
    @State private var prefs = ChatPreferences.shared
    @State private var stored = ChatSettings()
    @State private var wallpaper = false

    private var settings: ChatSettings { model.openChat == chat ? model.openSettings : model.chats.first { $0.id == chat }?.settings ?? stored }

    var body: some View {
        let favorite = flags.isFavorite(chat)
        Section {
            if incoming {
                Toggle(isOn: Binding(get: { settings.muted }, set: { on in change { $0.mutedUntil = on ? Int64.max / 2 : 0 } })) {
                    NetCaptionLabel("Stummschalten", String(localized: "Keine Benachrichtigungen aus diesem Chat"), icon: "bell.slash")
                }
                .accessibilityIdentifier("info.mute")
            }
            if let storyAuthor {
                Toggle(isOn: Binding(get: { StatusModel.shared.muted.contains(storyAuthor) }, set: { on in
                    Task { await StatusModel.shared.setMuted(storyAuthor, on) }
                })) {
                    NetCaptionLabel("Status stummschalten", String(localized: "Neue Status erscheinen nicht oben in der Liste"), icon: "circle.dashed")
                }
                .accessibilityIdentifier("info.muteStatus")
            }
            if timer {
                Picker(selection: Binding(get: { settings.disappearingMs }, set: { ms in
                    Task {
                        try? await model.messenger?.setTimer(ms, in: chat)
                        await model.refresh()
                        await load()
                    }
                })) {
                    ForEach(TimerChoice.all, id: \.ms) { Text($0.title).tag($0.ms) }
                } label: {
                    Label("Selbstlöschende Nachrichten", systemImage: "timer")
                }
                .accessibilityIdentifier("info.timer")
            }
            if incoming {
                Button {
                    Task {
                        await model.messenger?.showChat(chat)
                        await flags.setFavorite(chat, !favorite)
                        await flags.changed(nil)
                    }
                } label: {
                    Label(favorite ? "Aus Favoriten entfernen" : "Zu Favoriten hinzufügen", systemImage: favorite ? "heart.fill" : "heart")
                }
                .accessibilityIdentifier("info.favorite")
            }
            Button { wallpaper = true } label: { InfoValueRow("Hintergrund", symbol: "paintbrush", value: wallpaperText) }
                .accessibilityIdentifier("info.wallpaper")
                .task(id: chat) { await load() }
                .sheet(isPresented: $wallpaper) {
                    NavigationStack {
                        WallpaperEditorView(chat: chat)
                            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { wallpaper = false } } }
                    }
                }
            Toggle(isOn: Binding(get: { account.isLocked(chat) }, set: { on in Task { await account.setLocked(chat, on) } })) {
                NetCaptionLabel("Chat sperren", String(localized: "Steht dann nicht mehr in der Chatliste und öffnet sich nur mit Face ID oder Code"), icon: "lock")
            }
            .accessibilityIdentifier("info.lock")
        }
        .foregroundStyle(Color.primary)
    }

    private var wallpaperText: String {
        guard prefs.hasOwnWallpaper(chat) else { return String(localized: "Standard") }
        let w = prefs.wallpaper(for: chat)
        if w.image { return String(localized: "Eigenes Bild") }
        return w.color != 0 ? String(localized: "Eigene Farbe") : String(localized: "Angepasst")
    }

    private func load() async { stored = await model.messenger?.chatSettings(chat) ?? stored }

    private func change(_ edit: @escaping @Sendable (inout ChatSettings) -> Void) {
        Task {
            await model.updateChat(chat, edit)
            await load()
        }
    }
}

/// „Chat exportieren“ (Account/ChatExportSheet.swift).
struct ChatExportButton: View {
    let chat: String
    @State private var exporting = false

    var body: some View {
        Button { exporting = true } label: { Label("Chat exportieren", systemImage: "square.and.arrow.up") }
            .foregroundStyle(Color.primary)
            .accessibilityIdentifier("info.export")
            .sheet(isPresented: $exporting) { ChatExportSheet(chat: chat) }
    }
}
