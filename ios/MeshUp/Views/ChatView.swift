import MeshUpCore
import SwiftUI

/// Ein Chat (ChatScreen.kt der App): der Verlauf füllt den Bildschirm, darüber angepinnte Nachrichten und Hinweise, unten schweben
/// Geplantes, laufende Anrufe, Funkgerät und die Eingabe. Bei einer Kontaktanfrage „Hinzufügen/Blockieren“.
struct ChatView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let chat: String
    /// Text, Antwort, Bearbeitung (Chats/ChatComposer.swift).
    @State private var composer = ComposerState()
    @State private var opened: Int?
    @State private var showSafety = false
    @State private var showInfo = false
    @State private var confirmBlock = false
    @State private var showGroupInfo = false
    @State private var confirmLeaveGroup = false
    @State private var confirmNetBlock = false
    /// Name über der Blase bzw. Erwähnung angetippt: Kontaktanfrage bzw. Kontakt-Info (Views/GroupMemberViews.swift).
    @State private var memberTarget: GroupMemberTarget?
    /// Suche, Markierte, Threads, Medien, Hintergrund … (Chats/ChatViewExtras.swift).
    @State private var extras = ChatExtras()

    private var contact: Contact? { model.openContact }
    /// Gruppen-Chat (GroupInfoView, AppModel+Groups.swift).
    private var group: GroupInfo? { model.openGroup(chat) }
    private var title: String { group?.name ?? contact?.displayName ?? model.name(of: chat) }
    private var blocked: Bool { !chat.isNetChat && group == nil && contact?.blocked == true }
    /// Absender über der Blase: in Gruppen und in Gruppen eines verbundenen Netzes.
    private var showsSenders: Bool { group != nil || NetworksModel.shared.showsSenders(chat) }

    var body: some View {
        // Verlauf mit Datums-Chips, Ungelesen-Trenner, Threads, Suche (Chats/ChatTimeline.swift).
        ChatTimelineList(chat: chat, extras: extras, showsSenders: showsSenders, menu: { menu(for: $0) }, reply: composer.reply, edit: composer.edit,
                         senderTap: { m in
                             if showsSenders, let key = m.sender { memberTarget = GroupMemberTarget(key: key, group: chat) }
                         },
                         noticeTap: showDetails)
            .chatNotices(bottom: 12)
            .topBar {
                VStack(spacing: 0) {
                    if let c = contact, !c.saved, !c.blocked, !chat.isNetChat { requestBanner(c) }
                    // Alle angepinnten Nachrichten, antippen springt hin (Chats/PinnedBar.swift).
                    PinnedBar(chat: chat, extras: extras)
                    // Anonyme Gruppe: „Du bist hier anonym als …“ (Groups/AnonymousViews).
                    if let name = model.anonymousName(chat) { AnonymousGroupBanner(name: name) }
                }
            }
            .bottomBar { bottom }
            .callBarWithoutTabs()
            .toolbar(.hidden, for: .tabBar)
            .background(ChatWallpaperView(chat: chat).ignoresSafeArea())
            .chatExtras(chat: chat, title: title, extras: extras)
            .chatListJump(chat: chat, extras: extras)
            .onChange(of: model.openChat == chat && ChatJump.shared.details.contains(chat), initial: true) { _, on in
                guard on else { return }
                ChatJump.shared.details.remove(chat)
                showDetails()
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) { header }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    // Anrufe und Funkgerät (Calls/): Einzel-, Gruppen- und Netzanrufe, Push-to-Talk – davor das Menü.
                    if blocked { chatMenu } else { CallToolbarButtons(chat: chat, title: title) { chatMenu } }
                }
            }
            .sheet(isPresented: $showSafety) { SafetyNumberView(key: chat, name: title) }
            .sheet(isPresented: $showInfo) {
                if chat.isNetChat { NetChatInfoView(chat: chat) } else { ContactInfoView(key: chat, name: title, verified: contact?.verified ?? false) }
            }
            .modifier(NetBlockConfirmation(chat: chat, isPresented: $confirmNetBlock))
            .mediaErrors()
            .feedFromChat()
            .sheet(isPresented: $showGroupInfo) { GroupInfoView(chat: chat) { dismiss() } }
            // Name über der Blase und Erwähnungen (meshup-member:-Links, Chats/FormattedText.swift) öffnen das Mitglied.
            .chatMembers($memberTarget, chat: chat, title: title, enabled: showsSenders)
            .confirmationDialog("Gruppe „\(title)“ verlassen?", isPresented: $confirmLeaveGroup, titleVisibility: .visible) {
                Button("Verlassen", role: .destructive) { Task { await model.leaveGroup(chat) } }
            }
            .accountChat(chat)
            .confirmationDialog("Kontakt blockieren?", isPresented: $confirmBlock, titleVisibility: .visible) {
                Button("Blockieren", role: .destructive) { Task { await model.block(chat) } }
            } message: {
                Text("Blockierte erreichen dich nicht mehr – weder direkt noch über dein Postfach.")
            }
            .task {
                let extras = extras, chat = chat
                composer.onTyping = { text in
                    if AppModel.shared.openAbilities.typing { extras.typed(text, chat: chat) }
                }
                opened = await model.open(chat: chat)
                if composer.isEmpty, let d = await model.messenger?.draft(chat) { composer.set(d.text, mentions: d.mentions) }
            }
            // iOS darf die App im Hintergrund jederzeit beenden: der Entwurf wartet nicht, bis man den Chat verlässt.
            .onChange(of: scenePhase) { _, phase in if phase != .active { saveDraft() } }
            .onDisappear {
                saveDraft()
                if let opened { Task { await model.close(opened) } }
            }
    }

    private func saveDraft() {
        let draft = composer.draft
        Task { await model.messenger?.saveDraft(draft.text, mentions: draft.mentions, chat: chat) }
    }

    private func showDetails() {
        if group != nil { showGroupInfo = true } else { showInfo = true }
    }

    // ---------------------------------------------------------------- Kopf

    /// Bild (mit Sanduhr, wenn Nachrichten sich selbst löschen), Name und darunter, was gerade los ist; antippen öffnet die Info.
    private var header: some View {
        let author = StatusModel.shared.author(ofChat: chat)
        let ring = group == nil ? StatusModel.shared.ring(for: author) : .none
        return Button(action: showDetails) {
            HStack(spacing: 8) {
                Group {
                    if let group {
                        GroupAvatarView(id: chat, name: title, hash: group.avatarHash, size: 34, data: model.groups.avatar)
                    } else if ring != .none {
                        // Ring antippen öffnet den Status, der Name daneben die Info.
                        Button { StatusModel.shared.open(author: author) } label: { AvatarView(key: chat, name: title, size: 34, ring: ring) }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Status ansehen")
                    } else {
                        AvatarView(key: chat, name: title, size: 34)
                    }
                }
                .overlay(alignment: .bottomTrailing) {
                    if model.openSettings.disappearingMs > 0 {
                        Image(systemName: "timer").font(.system(size: 10, weight: .bold)).padding(2).background(.background, in: Circle()).offset(x: 3, y: 3)
                            .accessibilityLabel("Selbstlöschende Nachrichten")
                    }
                }
                VStack(alignment: .leading, spacing: 0) {
                    Text(title).font(.headline).lineLimit(1).minimumScaleFactor(0.8).foregroundStyle(Color.primary)
                    subtitle.font(.caption).lineLimit(1).foregroundStyle(.secondary)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint(group == nil ? "Kontaktinfo" : "Gruppeninfo")
        .accessibilityIdentifier(group == nil ? "chat.info" : "chat.groupInfo")
    }

    @ViewBuilder
    private var subtitle: some View {
        if let typing = model.typingText(chat) {
            Text(typing).foregroundStyle(MeshTheme.accent)
        } else if group != nil {
            Text(model.groupSubtitle(chat))
        } else if blocked {
            Text("Blockiert")
        } else if model.isOnline(chat) {
            Text("online")
        } else if chat.isNetChat {
            NetChatSubtitle(chat: chat)
        } else if let seen = AccountModel.shared.lastSeenText(contact) {
            Text(seen)
        }
    }

    // ---------------------------------------------------------------- Menüs

    private func menu(for m: ChatMessage) -> some View {
        MessageMenu(message: m, extras: extras, abilities: model.openAbilities, writable: model.chatNotice(chat) == nil, reply: composer.reply, edit: composer.edit)
    }

    private var chatMenu: some View {
        Menu {
            Section {
                if group != nil {
                    Button { showGroupInfo = true } label: { Label("Gruppeninfo", systemImage: "info.circle") }
                } else if !chat.isNetChat {
                    Button { showInfo = true } label: { Label("Kontaktinfo", systemImage: "person.crop.circle") }
                    if !blocked {
                        Button { Task { await model.requestLiveLocation(title: title) } } label: { Label("Live-Standort anfragen", systemImage: "location.circle") }
                    }
                }
                ChatMenuExtras(chat: chat, extras: extras)
            }
            Section {
                if (group == nil && !chat.isNetChat) || model.groups.isAdmin {
                    Menu {
                        ForEach(TimerChoice.all, id: \.ms) { choice in
                            Button {
                                Task { await model.setTimer(choice.ms) }
                            } label: {
                                if model.openSettings.disappearingMs == choice.ms { Label(choice.title, systemImage: "checkmark") } else { Text(choice.title) }
                            }
                        }
                    } label: { Label("Selbstlöschende Nachrichten", systemImage: "timer") }
                } else if group != nil {
                    // Nur Admins stellen sie um – sagen, statt den Eintrag wegzulassen.
                    Menu {
                        Section("Nur Admins können das in dieser Gruppe ändern.") {
                            ForEach(TimerChoice.all, id: \.ms) { choice in
                                Button {} label: {
                                    if model.openSettings.disappearingMs == choice.ms { Label(choice.title, systemImage: "checkmark") } else { Text(choice.title) }
                                }
                                .disabled(true)
                            }
                        }
                    } label: { Label("Selbstlöschende Nachrichten", systemImage: "timer") }
                }
                Button { Task { await model.updateChat(chat) { $0.mutedUntil = $0.muted ? 0 : Int64.max / 2 } } } label: {
                    Label(model.openSettings.muted ? "Stumm aus" : "Stummschalten", systemImage: model.openSettings.muted ? "bell" : "bell.slash")
                }
            }
            Section { AccountChatMenuItems(chat: chat) }
            Section {
                if let g = group {
                    if g.active {
                        Button(role: .destructive) { confirmLeaveGroup = true } label: { Label("Gruppe verlassen", systemImage: "rectangle.portrait.and.arrow.right") }
                    }
                } else if chat.isNetChat {
                    NetChatMenuItems(chat: chat, showInfo: $showInfo, confirmBlock: $confirmNetBlock)
                } else {
                    Button { showSafety = true } label: { Label("Sicherheitsnummer", systemImage: "lock.shield") }
                    if blocked {
                        Button { Task { await model.unblock(chat) } } label: { Label("Freigeben", systemImage: "hand.raised.slash") }
                    } else {
                        Button(role: .destructive) { confirmBlock = true } label: { Label("Blockieren", systemImage: "hand.raised") }
                    }
                }
            }
        } label: {
            Image(systemName: "ellipsis")
                .overlay(alignment: .topTrailing) { ThreadUnreadDot() }
        }
        .accessibilityLabel("Mehr")
    }

    // ---------------------------------------------------------------- Hinweise und Eingabe

    private func requestBanner(_ c: Contact) -> some View {
        VStack(spacing: 10) {
            Text("\(c.displayName) ist noch nicht in deinen Kontakten.")
                .font(.subheadline)
                .multilineTextAlignment(.center)
            HStack(spacing: 12) {
                Button("Blockieren", role: .destructive) { confirmBlock = true }.quietButton()
                Button("Hinzufügen") { Task { await model.accept(chat) } }.prominentButton()
            }
        }
        .frame(maxWidth: .infinity)
        .padding(14)
        .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
    }

    private var bottom: some View {
        VStack(spacing: 6) {
            ScheduledRows()
            if group != nil { OngoingGroupCallBanner(groupId: chat) }
            if !blocked { RadioPanel(chat: chat) }
            if extras.selecting {
                // Auswahl mehrerer Nachrichten: Aktionen statt der Eingabe (Chats/MessageSelection.swift).
                MessageSelectionBar(chat: chat, extras: extras, reply: composer.reply, edit: composer.edit)
            } else if let notice = model.chatNotice(chat) {
                ComposerNotice(text: notice.text, symbol: notice.symbol, action: notice.action)
            } else {
                ChatComposer(chat: chat, state: composer, abilities: model.openAbilities, canMention: showsSenders)
            }
        }
    }
}

/// Dauern für selbstlöschende Nachrichten (wie in der App).
struct TimerChoice: Sendable {
    let ms: Int64
    nonisolated(unsafe) let title: LocalizedStringKey

    static let all = [
        TimerChoice(ms: 0, title: "Aus"),
        TimerChoice(ms: 86_400_000, title: "24 Stunden"),
        TimerChoice(ms: 7 * 86_400_000, title: "7 Tage"),
        TimerChoice(ms: 90 * 86_400_000, title: "90 Tage"),
    ]

    static func text(_ ms: Int64) -> String {
        switch ms {
        case 0: return String(localized: "Selbstlöschende Nachrichten aus")
        case 86_400_000: return String(localized: "Selbstlöschende Nachrichten: 24 Stunden")
        case 7 * 86_400_000: return String(localized: "Selbstlöschende Nachrichten: 7 Tage")
        case 90 * 86_400_000: return String(localized: "Selbstlöschende Nachrichten: 90 Tage")
        default: return String(localized: "Selbstlöschende Nachrichten an")
        }
    }
}

/// Senden planen: Zeitpunkt wählen (geht hinaus, solange die App läuft, sonst beim nächsten Öffnen).
struct ScheduleSheet: View {
    @Environment(\.dismiss) private var dismiss
    let text: String
    let schedule: (Date) -> Void
    @State private var date = Date(timeIntervalSince1970: Double(Scheduling.suggestion(now: Store.now())) / 1000)

    var body: some View {
        NavigationStack {
            Form {
                Text(text).lineLimit(3)
                DatePicker("Senden am", selection: $date, in: Date()...Date().addingTimeInterval(Double(Scheduling.maxAheadMs) / 1000))
            }
            .navigationTitle("Senden planen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Planen") {
                        schedule(date)
                        dismiss()
                    }
                    .disabled(text.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}
