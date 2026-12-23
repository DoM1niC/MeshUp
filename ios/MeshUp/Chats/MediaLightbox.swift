import MeshUpCore
import SwiftUI
import UIKit

/// Großansicht wie bei WhatsApp (MediaViewerScreen der App): alle Fotos und Videos des Chats, seitlich durchwischen – auch durch
/// ein Album; Zoomen (zwei Finger, Doppeltippen). Oben Absender und Zeit, Weiterleiten; unten Bildunterschrift, Reaktionen und
/// „Antworten“ mit ❤️ 😂 und weiteren; dazu Teilen, In Fotos sichern, „Festlegen als …“ (Profilbild, Profilbanner, Gruppenbild,
/// Gruppenbanner, Hintergrund), Details, Im Chat zeigen. Öffnet nie ein anderes Medium als das angetippte (LightboxRules).
struct ChatLightbox: View {
    let chat: String
    let startId: String
    /// Schon bekannte Medien, älteste zuerst (Medienübersicht); sonst alle Fotos und Videos des Chats, auch aus dem noch nicht geladenen
    /// Verlauf.
    var known: [ChatMessage]?
    let showInChat: (ChatMessage) -> Void
    @Environment(\.lightboxSpace) private var space
    @State private var items: [ChatMessage]?
    @State private var shown: String?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let items { MediaLightbox(items: items, startId: startId, chat: chat, showInChat: showInChat) { shown = $0 } }
        }
        // Beim Schließen schrumpft das gerade gezeigte Medium an seinen Platz im Chat zurück.
        .modifier(LightboxZoom(id: shown ?? startId, space: space))
        // Leisten und Glasflächen dunkel, auch im hellen Design.
        .preferredColorScheme(.dark)
        .task {
            if let known {
                items = known
                return
            }
            var all = Array(await ChatsModel.shared.mediaMessages(chat).filter(LightboxRules.shows).reversed())
            // Mehr Medien als die Liste fasst: das Angetippte und seine Umgebung stehen im Geladenen.
            if !all.contains(where: { $0.id == startId }) { all = AppModel.shared.messages.filter(LightboxRules.shows) }
            items = all
        }
    }
}

/// Die Großansicht selbst über [items] (älteste zuerst).
struct MediaLightbox: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let items: [ChatMessage]
    let startId: String
    let chat: String?
    let showInChat: (ChatMessage) -> Void
    var turned: (String) -> Void = { _ in }
    @State private var current: String = ""
    @State private var details: MediaDetails?
    @State private var choosing = false
    @State private var cropping: Cropping?
    @State private var forwarding: ChatMessage?
    @State private var fileReady = false
    @State private var toast: String?

    struct Cropping: Identifiable {
        let target: SetAsTarget
        let image: UIImage
        var id: Int { target.rawValue }
    }

    /// Die gezeigte Nachricht, so wie sie gerade im Chat steht (Reaktionen, gelöscht …).
    private var message: ChatMessage? {
        guard let item = items.first(where: { $0.id == current }) else { return nil }
        return model.openChat == item.chat ? model.message(item.id) ?? item : item
    }

    var body: some View {
        NavigationStack {
            TabView(selection: $current) {
                ForEach(items) { m in
                    LightboxPage(message: m).tag(m.id)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .background(Color.black.ignoresSafeArea())
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let m = message { LightboxCaptionAndReply(message: m, canReply: chat != nil) { dismiss() } }
            }
            .modifier(LightboxBars())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { toolbar }
            // Weiß statt Akzentfarbe: auf Schwarz und auf dem Bild sicher lesbar.
            .tint(.white)
            .overlay(alignment: .center) {
                if let toast {
                    Text(toast).font(.footnote).padding(.horizontal, 14).padding(.vertical, 8)
                        .glassSurface(Capsule())
                        .accessibilityIdentifier("lightbox.toast")
                        .task {
                            try? await Task.sleep(for: .seconds(2))
                            self.toast = nil
                        }
                }
            }
            .sheet(item: $details) { MediaDetailsView(details: $0) }
            .sheet(isPresented: $choosing) {
                SetAsChoices(targets: SetAsRules.targets(inChat: chat != nil, groupAdmin: groupAdmin)) { target in
                    choosing = false
                    guard let m = message else { return }
                    Task {
                        guard let image = await GalleryMedia.image(m) else {
                            toast = String(localized: "Das Foto lässt sich nicht öffnen")
                            return
                        }
                        try? await Task.sleep(nanoseconds: 350_000_000)
                        cropping = Cropping(target: target, image: image)
                    }
                }
                .presentationDetents([.medium, .large])
            }
            .sheet(item: $forwarding) { m in ForwardTargetsSheet(message: m) }
            .fullScreenCover(item: $cropping) { c in
                CropEditorView(image: c.image, fixedAspect: aspect(c.target.shape), title: SetAsTexts.cropTitle(c.target)) { cut in
                    Task { toast = await SetImageAs.apply(c.target, cut, chat: chat) ? SetAsTexts.done(c.target) : String(localized: "Festlegen hat nicht geklappt") }
                }
            }
            .task(id: current) {
                if !current.isEmpty { turned(current) }
                guard let m = message else { return }
                let url = m.media?.file == nil ? nil : await model.fileURL(m)
                fileReady = m.media?.file == nil || url != nil
            }
            .onAppear {
                // Nie ein anderes Medium als das angetippte: fehlt es, gleich wieder zu.
                if current.isEmpty {
                    if LightboxRules.pageOf(items.map(\.id), startId) == nil { dismiss() } else { current = startId }
                }
            }
        }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .cancellationAction) {
            Button { dismiss() } label: { Label("Schließen", systemImage: "xmark").labelStyle(.iconOnly) }
        }
        ToolbarItem(placement: .principal) {
            if let m = message {
                VStack(spacing: 0) {
                    Text(m.outgoing ? String(localized: "Du") : model.senderName(m)).font(.subheadline.bold()).foregroundStyle(.white).lineLimit(1)
                    Text(Date(timeIntervalSince1970: Double(m.receivedAt) / 1000).dayAndClock())
                        .font(.caption).foregroundStyle(.white.opacity(0.8))
                }
                .accessibilityElement(children: .combine)
            }
        }
        ToolbarItem(placement: .primaryAction) {
            if let m = message, SelectionRules.isForwardable(m) {
                Button { forwarding = m } label: { Image(systemName: "arrowshape.turn.up.right") }
                    .accessibilityLabel("Weiterleiten")
            }
        }
        ToolbarItemGroup(placement: .bottomBar) {
            if let m = message {
                if ShareOut.canShare(m) {
                    Button { Task { if await !ShareOut.share(m) { ShareOutFailure.shared.show() } } } label: { Image(systemName: "square.and.arrow.up") }
                        .accessibilityLabel("Teilen")
                }
                Spacer()
                Button {
                    Task { toast = await GalleryMedia.saveToPhotos(m) ? String(localized: "In Fotos gesichert") : String(localized: "Sichern nicht möglich") }
                } label: { Image(systemName: "square.and.arrow.down") }
                    .accessibilityLabel("In Fotos sichern")
                Spacer()
                Menu {
                    if !GalleryMedia.isVideo(m) && SetAsRules.offered(animated: m.media?.file?.gif == true, viewOnce: m.media?.viewOnce != nil,
                                                                       sticker: m.media?.sticker != nil, deleted: m.deleted, fileReady: fileReady) {
                        Button { choosing = true } label: { Label("Festlegen als …", systemImage: "photo.badge.checkmark") }
                    }
                    Button { Task { details = await GalleryMedia.details(m) } } label: { Label("Details", systemImage: "info.circle") }
                    Button { showInChat(m) } label: { Label("Im Chat zeigen", systemImage: "text.bubble") }
                } label: { Image(systemName: "ellipsis.circle") }
                    .accessibilityLabel("Mehr")
                    .accessibilityIdentifier("lightbox.more")
            }
        }
    }

    /// Bild und Banner der Gruppe nur für Admins einer aktiven MeshUp-Gruppe.
    private var groupAdmin: Bool {
        guard let chat, let g = model.openGroup(chat) else { return false }
        return SetAsRules.canEditGroup(group: true, network: chat.isNetChat, active: g.active, admin: model.groups.isAdmin)
    }

    private func aspect(_ shape: CropShape) -> CGFloat {
        switch shape {
        case .avatar: return 1
        case .banner: return CGFloat(ProfileRules.bannerWidth) / CGFloat(ProfileRules.bannerHeight)
        case .wallpaper:
            let screen = UIScreen.main.bounds.size
            return screen.width / max(1, screen.height)
        }
    }
}

/// Unten in der Großansicht: Bildunterschrift, Reaktionen der Nachricht und „Antworten“ mit ❤️ 😂 und „+“ (MediaReplyBar der App).
/// Gesendet wird als Antwort auf das Medium (im Thread, wenn es dort steht); danach geht die Großansicht zu.
private struct LightboxCaptionAndReply: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let canReply: Bool
    let replied: () -> Void
    @State private var text = ""
    @State private var picker = false
    @FocusState private var focused: Bool

    private var mine: String? { message.reactions[model.chatSelfKey(message.chat)]?.emoji }

    var body: some View {
        VStack(spacing: 8) {
            if !message.text.isEmpty && !message.deleted {
                Text(ChatText.plain(message.text))
                    .font(.subheadline)
                    .foregroundStyle(.white)
                    .lineLimit(4)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .glassSurface(RoundedRectangle(cornerRadius: 20, style: .continuous))
                    .padding(.horizontal, 10)
                    .accessibilityIdentifier("lightbox.caption")
            }
            if !message.reactions.isEmpty {
                let all = message.reactions.values.map(\.emoji)
                HStack(spacing: 4) {
                    Text(Array(Set(all)).sorted().prefix(3).joined())
                    if all.count > 1 { Text("\(all.count)").foregroundStyle(.white.opacity(0.8)) }
                }
                .font(.footnote)
                .padding(.horizontal, 10)
                .padding(.vertical, 3)
                .background(Capsule().fill(Color.white.opacity(0.15)))
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.horizontal, 12)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Reaktionen")
                .accessibilityValue(all.joined())
            }
            if canReply && !message.deleted && message.kind != .system {
                HStack(spacing: 4) {
                    TextField("", text: $text, prompt: Text("Antworten").foregroundStyle(.white.opacity(0.5)), axis: .vertical)
                        .lineLimit(1...4)
                        .foregroundStyle(.white)
                        .focused($focused)
                        .submitLabel(.send)
                        .onSubmit(send)
                        .padding(.vertical, 12)
                        .accessibilityIdentifier("lightbox.reply")
                    if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        ForEach(["❤️", "😂"], id: \.self) { e in
                            Button { Task { await model.react(e, to: message) } } label: {
                                Text(e).font(.title3).frame(width: 40, height: 40)
                                    .background(Circle().fill(mine == e ? Color.white.opacity(0.18) : .clear))
                            }
                            .accessibilityLabel(e)
                        }
                        Button { picker = true } label: { Image(systemName: "face.smiling").font(.title3).foregroundStyle(.white).frame(width: 40, height: 40) }
                            .accessibilityLabel("Weitere Reaktionen")
                    } else {
                        Button(action: send) {
                            Image(systemName: "arrow.up.circle.fill").font(.system(size: 32)).foregroundStyle(MeshTheme.accent)
                        }
                        .accessibilityLabel("Senden")
                        .accessibilityIdentifier("lightbox.send")
                    }
                }
                .padding(.leading, 18)
                .padding(.trailing, 6)
                .glassSurface(RoundedRectangle(cornerRadius: 26, style: .continuous))
                .padding(.horizontal, 10)
            }
        }
        .padding(.bottom, 6)
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: $picker) { EmojiPickerSheet(title: "Reagieren") { e in Task { await model.react(e, to: message) } }.tint(MeshTheme.accent) }
    }

    private func send() {
        let t = ComposerField.finished(text, memo: nil).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        text = ""
        let m = message
        Task {
            await model.send(t, replyTo: m.id, thread: m.thread == m.id ? nil : m.thread)
            replied()
        }
    }
}

/// Auswahl der Ziele von „Festlegen als …“ (SetAsChoices der App): Dein Profil, Gruppe, Hintergrund.
private struct SetAsChoices: View {
    let targets: [SetAsTarget]
    let pick: (SetAsTarget) -> Void

    var body: some View {
        NavigationStack {
            List {
                Section("Dein Profil") {
                    row(.profilePhoto, "person.crop.circle")
                    row(.profileBanner, "rectangle.on.rectangle")
                }
                if targets.contains(.groupPhoto) {
                    Section {
                        row(.groupPhoto, "person.3")
                        row(.groupBanner, "rectangle.on.rectangle")
                    } header: { Text("Gruppe") } footer: { Text("Sehen alle Mitglieder") }
                }
                Section {
                    row(.chatWallpaper, "photo")
                    if targets.contains(.allWallpaper) {
                        Button { pick(.allWallpaper) } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(SetAsTexts.label(.allWallpaper))
                                    Text("Standard in Einstellungen → Darstellung").font(.caption).foregroundStyle(Color.secondary)
                                }
                            } icon: { Image(systemName: "photo.stack") }
                        }
                        .accessibilityIdentifier("setas.\(SetAsTarget.allWallpaper.rawValue)")
                    }
                } header: { Text("Hintergrund") } footer: { Text("Hintergründe gelten nur auf diesem Gerät.") }
            }
            .navigationTitle("Festlegen als")
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    @ViewBuilder
    private func row(_ target: SetAsTarget, _ icon: String) -> some View {
        if targets.contains(target) {
            Button { pick(target) } label: { Label(SetAsTexts.label(target), systemImage: icon) }
                .accessibilityIdentifier("setas.\(target.rawValue)")
        }
    }
}

/// Texte je Ziel (strings_setas der App).
enum SetAsTexts {
    static func label(_ t: SetAsTarget) -> String {
        switch t {
        case .profilePhoto: return String(localized: "Profilbild")
        case .profileBanner: return String(localized: "Profilbanner")
        case .groupPhoto: return String(localized: "Gruppenbild")
        case .groupBanner: return String(localized: "Gruppenbanner")
        case .chatWallpaper: return String(localized: "Dieser Chat")
        case .allWallpaper: return String(localized: "Alle Chats")
        }
    }

    static func cropTitle(_ t: SetAsTarget) -> LocalizedStringKey {
        switch t {
        case .profilePhoto: return "Profilbild zuschneiden"
        case .profileBanner: return "Banner zuschneiden"
        case .groupPhoto: return "Gruppenbild zuschneiden"
        case .groupBanner: return "Gruppenbanner zuschneiden"
        case .chatWallpaper, .allWallpaper: return "Hintergrund zuschneiden"
        }
    }

    static func done(_ t: SetAsTarget) -> String {
        switch t {
        case .profilePhoto: return String(localized: "Profilbild geändert")
        case .profileBanner: return String(localized: "Profilbanner geändert")
        case .groupPhoto: return String(localized: "Gruppenbild geändert")
        case .groupBanner: return String(localized: "Gruppenbanner geändert")
        case .chatWallpaper, .allWallpaper: return String(localized: "Hintergrund festgelegt")
        }
    }
}

/// „Festlegen als“: das schon zugeschnittene Bild übernehmen. false = hat nicht geklappt.
@MainActor
enum SetImageAs {
    static func apply(_ target: SetAsTarget, _ image: UIImage, chat: String?) async -> Bool {
        switch target {
        case .profilePhoto: return await avatar(image)
        case .profileBanner: return await banner(image)
        case .groupPhoto:
            guard let chat else { return false }
            await AppModel.shared.setGroupAvatar(chat, image: image)
            return true
        case .groupBanner:
            guard let chat else { return false }
            await AppModel.shared.setGroupBanner(chat, image: image)
            return true
        case .chatWallpaper:
            guard let chat else { return false }
            return wallpaper(image, chat: chat)
        case .allWallpaper: return wallpaper(image, chat: nil)
        }
    }

    static func avatar(_ image: UIImage) async -> Bool {
        guard let m = AppModel.shared.messenger, let data = await Task.detached(operation: { ProfileImages.avatarJPEG(image) }).value else { return false }
        await m.updateProfile(name: await m.profileName, about: await m.profileAbout, avatar: .set(data))
        await AppModel.shared.refresh()
        return true
    }

    static func banner(_ image: UIImage) async -> Bool {
        guard let m = AppModel.shared.messenger, let data = await Task.detached(operation: { ProfileImages.bannerJPEG(image) }).value else { return false }
        await m.updateProfile(name: await m.profileName, about: await m.profileAbout, avatar: .keep, banner: .set(data))
        await AppModel.shared.refresh()
        return true
    }

    static func wallpaper(_ image: UIImage, chat: String?) -> Bool {
        let prefs = ChatPreferences.shared
        guard prefs.storeImage(image, for: chat) else { return false }
        var w = prefs.wallpaper(for: chat)
        w.image = true
        if let chat { prefs.setWallpaper(w, for: chat) } else { prefs.wallpaper = w }
        return true
    }
}

// ---------------------------------------------------------------- Aus dem Chat öffnen

/// Foto bzw. Video in einer Blase angetippt: die Großansicht des Chats (Chats/ChatViewExtras.swift); nil = wie bisher allein.
private struct ChatLightboxKey: EnvironmentKey {
    static let defaultValue: (@MainActor (ChatMessage) -> Void)? = nil
}

extension EnvironmentValues {
    var chatLightbox: (@MainActor (ChatMessage) -> Void)? {
        get { self[ChatLightboxKey.self] }
        set { self[ChatLightboxKey.self] = newValue }
    }
}

// ---------------------------------------------------------------- Übergang

private struct LightboxSpaceKey: EnvironmentKey {
    static let defaultValue: Namespace.ID? = nil
}

extension EnvironmentValues {
    /// Namensraum des Verlaufs bzw. der Medienübersicht für den Übergang in die Großansicht.
    var lightboxSpace: Namespace.ID? {
        get { self[LightboxSpaceKey.self] }
        set { self[LightboxSpaceKey.self] = newValue }
    }
}

extension View {
    /// Das Foto bzw. Video dieser Nachricht: Von hier wächst die Großansicht auf (ab iOS 18, wie in der Fotos-App).
    func lightboxSource(_ id: String) -> some View { modifier(LightboxSource(id: id)) }
}

private struct LightboxSource: ViewModifier {
    @Environment(\.lightboxSpace) private var space
    let id: String

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *), let space { content.matchedTransitionSource(id: id, in: space) } else { content }
    }
}

private struct LightboxZoom: ViewModifier {
    let id: String
    let space: Namespace.ID?

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *), let space { content.navigationTransition(.zoom(sourceID: id, in: space)) } else { content }
    }
}

/// Leisten der Großansicht: ab iOS 26 schweben die Knöpfe als dunkles Glas über dem Bild, davor stehen sie auf Schwarz.
private struct LightboxBars: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.toolbarColorScheme(.dark, for: .navigationBar, .bottomBar)
        } else {
            content
                .toolbarBackground(.black, for: .navigationBar, .bottomBar)
                .toolbarBackground(.visible, for: .navigationBar, .bottomBar)
                .toolbarColorScheme(.dark, for: .navigationBar, .bottomBar)
        }
    }
}
