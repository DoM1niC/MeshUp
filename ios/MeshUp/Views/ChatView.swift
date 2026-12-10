import MeshUpCore
import PhotosUI
import SwiftUI

/// Ein Einzelchat: Verlauf mit Blasen, Haken, Zitaten, Reaktionen, Umfragen und Linkvorschauen; Eingabe mit Antworten,
/// Bearbeiten, Planen. Oben angepinnte Nachrichten, bei einer Kontaktanfrage „Hinzufügen/Blockieren“.
struct ChatView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String
    @State private var draft = ""
    @State private var replyTo: ChatMessage?
    @State private var thread: String?
    @State private var editing: ChatMessage?
    @State private var forwarding: ChatMessage?
    /// Reaktionen bzw. Stimmen einer Nachricht im Detail (Views/Social/TallyViews.swift).
    @State private var details: MessageDetails?
    @State private var showSafety = false
    @State private var showInfo = false
    @State private var showPoll = false
    @State private var showSchedule = false
    @State private var confirmBlock = false
    @State private var showGroupInfo = false
    @State private var confirmLeaveGroup = false
    @State private var confirmNetBlock = false
    /// Name über der Blase bzw. Erwähnung angetippt: Info bzw. Kontaktanfrage (GroupMemberViews.swift).
    @State private var memberTarget: GroupMemberTarget?
    @FocusState private var inputFocused: Bool

    private var contact: Contact? { model.openContact }
    /// Gruppen-Chat (GroupInfoView, AppModel+Groups.swift).
    private var group: GroupInfo? { model.openGroup(chat) }
    private var title: String { group?.name ?? contact?.displayName ?? String(chat.prefix(8)) }
    /// Absender über der Blase: in Gruppen und in Gruppen eines verbundenen Netzes.
    private var showsSenders: Bool { group != nil || NetworksModel.shared.showsSenders(chat) }
    private var pinned: ChatMessage? { model.messages.last { $0.pinnedUntil > Store.now() && !$0.deleted } }

    var body: some View {
        VStack(spacing: 0) {
            if chat.isNetChat { NetChatBanner(chat: chat) }
            if let c = contact, !c.saved, !chat.isNetChat { requestBanner(c) }
            if let p = pinned { pinnedBanner(p) }
            if let name = model.anonymousName(chat) { AnonymousGroupBanner(name: name) }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 4) {
                        ForEach(model.messages) { m in
                            if !AlbumLayout.hidden(m, in: model.messages) {
                                let quoted = m.replyTo.flatMap { id in model.messages.first { $0.id == id } }
                                MessageRow(message: m, quoted: quoted, myKey: model.chatSelfKey(chat),
                                           album: AlbumLayout.parts(of: m, in: model.messages),
                                           sender: showsSenders && !m.outgoing ? model.senderName(m) : nil,
                                           quotedSender: showsSenders ? quoted.map(model.senderName) : nil,
                                           openMember: group == nil ? nil : { memberTarget = GroupMemberTarget(key: $0, group: chat) }) { choices in
                                    Task { await model.vote(m, choices: choices) }
                                }
                                .id(m.id)
                                .contextMenu { menu(for: m) }
                                NetMessageAddons(message: m)
                            }
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                }
                .defaultScrollAnchor(.bottom)
                .scrollDismissesKeyboard(.interactively)
                .onChange(of: model.messages.last?.id) { _, id in
                    if let id { withAnimation { proxy.scrollTo(AlbumLayout.visibleId(of: id, in: model.messages), anchor: .bottom) } }
                }
            }
            ForEach(model.openScheduled) { s in scheduledRow(s) }
            RadioPanel(chat: chat)
            composerContext
            if let notice = model.groupComposerNotice(chat) {
                Text(notice)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(14)
                    .background(.bar)
            } else {
                inputBar
            }
        }
        .background(Color(.systemGroupedBackground))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                if group != nil {
                    Button { showGroupInfo = true } label: {
                        VStack(spacing: 0) {
                            Text(title).font(.headline).lineLimit(1).foregroundStyle(.primary)
                            Text(model.groupSubtitle(chat)).font(.caption).lineLimit(1).foregroundStyle(.secondary)
                        }
                    }
                    .accessibilityHint("Gruppeninfo")
                    .accessibilityIdentifier("chat.groupInfo")
                } else {
                    // Profilbild und Name: antippen öffnet die Kontaktinfo.
                    Button { showInfo = true } label: {
                        HStack(spacing: 8) {
                            AvatarView(key: chat, name: title, size: 32, ring: StatusModel.shared.ring(for: chat))
                            VStack(alignment: .leading, spacing: 0) {
                                Text(title).font(.headline).lineLimit(1)
                                if model.typing.contains(chat) {
                                    TypingLabel(chat: chat)
                                } else if model.isOnline(chat) {
                                    Text("verbunden").font(.caption).foregroundStyle(.secondary)
                                } else if chat.isNetChat {
                                    NetChatSubtitle(chat: chat)
                                } else if let seen = AccountModel.shared.lastSeenText(contact) {
                                    Text(seen).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("chat.info")
                }
            }
            ToolbarItemGroup(placement: .topBarTrailing) {
                // Anrufe und Funkgerät (Calls/): Video, Sprache, Push-to-Talk.
                if group == nil && !chat.isNetChat {
                    Button { Task { await CallController.shared.start(chat, video: true) } } label: { Image(systemName: "video") }
                        .accessibilityLabel("Videoanruf")
                    Button { Task { await CallController.shared.start(chat, video: false) } } label: { Image(systemName: "phone") }
                        .accessibilityLabel("Sprachanruf")
                    RadioToolbarButton(chat: chat)
                }
                chatMenu
            }
        }
        .sheet(isPresented: $showSafety) { SafetyNumberView(key: chat, name: title) }
        .sheet(isPresented: $showInfo) {
            if chat.isNetChat { NetChatInfoView(chat: chat) } else { ContactInfoView(key: chat, name: title, verified: contact?.verified ?? false) }
        }
        .modifier(NetBlockConfirmation(chat: chat, isPresented: $confirmNetBlock))
        .sheet(isPresented: $showPoll) { PollComposer() }
        .sheet(isPresented: $showSchedule) { ScheduleSheet(text: draft) { date in
            let text = draft
            draft = ""
            Task { await model.schedule(text, at: date) }
        } }
        .sheet(item: $forwarding) { m in ForwardSheet(message: m) }
        .sheet(item: $details) { d in MessageDetailsSheet(details: d, chat: chat) }
        .mediaErrors()
        .feedFromChat()
        .sheet(isPresented: $showGroupInfo) { GroupInfoView(chat: chat) { dismiss() } }
        .groupMemberSheets($memberTarget)
        .confirmationDialog("Gruppe „\(title)“ verlassen?", isPresented: $confirmLeaveGroup, titleVisibility: .visible) {
            Button("Verlassen", role: .destructive) { Task { await model.leaveGroup(chat) } }
        }
        .accountChat(chat)
        .confirmationDialog("Kontakt blockieren?", isPresented: $confirmBlock, titleVisibility: .visible) {
            Button("Blockieren", role: .destructive) {
                Task {
                    await model.block(chat)
                    dismiss()
                }
            }
        } message: {
            Text("Blockierte erreichen dich nicht mehr – weder direkt noch über dein Postfach.")
        }
        .task {
            await model.open(chat: chat)
            draft = model.openSettings.draft
        }
        .onDisappear {
            let text = draft
            Task {
                await model.saveDraft(text, chat: chat)
                await model.open(chat: nil)
            }
        }
    }

    // ---------------------------------------------------------------- Menüs

    @ViewBuilder
    private func menu(for m: ChatMessage) -> some View {
        if m.kind != .system && !m.deleted {
            Section {
                ForEach(["👍", "❤️", "😂", "😮", "😢", "🙏"], id: \.self) { e in
                    Button(e) { Task { await model.react(e, to: m) } }
                }
            }
            MessageDetails.menu(for: m) { details = $0 }
            Button { startReply(m) } label: { Label("Antworten", systemImage: "arrowshape.turn.up.left") }
            Button {
                thread = m.thread ?? m.id
                startReply(m)
            } label: { Label("Im Thread antworten", systemImage: "bubble.left.and.text.bubble.right") }
            Button { UIPasteboard.general.string = m.text } label: { Label("Kopieren", systemImage: "doc.on.doc") }
            if m.media?.viewOnce == nil {
                Button { forwarding = m } label: { Label("Weiterleiten", systemImage: "arrowshape.turn.up.right") }
            }
            ShareOutButton(message: m)
            FeedFromChatButton(message: m)
            if group == nil || model.groups.mayPin {
                Button { Task { await model.pin(m, on: m.pinnedUntil <= Store.now()) } } label: {
                    Label(m.pinnedUntil > Store.now() ? "Lösen" : "Anpinnen", systemImage: "pin")
                }
            }
            if m.outgoing && m.poll == nil && m.kind == .text && MediaContent.editable(m) {
                Button {
                    editing = m
                    replyTo = nil
                    draft = m.text
                    inputFocused = true
                } label: { Label("Bearbeiten", systemImage: "pencil") }
            }
            if m.outgoing && m.poll != nil && !m.pollClosed {
                Button { Task { await model.closePoll(m) } } label: { Label("Umfrage beenden", systemImage: "checkmark.circle") }
            }
            if m.outgoing {
                Button(role: .destructive) { Task { await model.deleteForAll(m) } } label: { Label("Für alle löschen", systemImage: "trash") }
            } else if model.mayModerateDelete(m) {
                Button(role: .destructive) { Task { await model.moderateDelete(m) } } label: { Label("Für alle löschen", systemImage: "trash") }
            }
        }
        Button(role: .destructive) { Task { await model.deleteForMe(m) } } label: { Label("Für mich löschen", systemImage: "trash.slash") }
    }

    private var chatMenu: some View {
        Menu {
            if group != nil {
                Button { showGroupInfo = true } label: { Label("Gruppeninfo", systemImage: "info.circle") }
            }
            if model.groupComposerNotice(chat) == nil {
                Button { showPoll = true } label: { Label("Umfrage", systemImage: "chart.bar") }
            }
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
            }
            Button { Task { await model.updateChat(chat) { $0.mutedUntil = $0.muted ? 0 : Int64.max / 2 } } } label: {
                Label(model.openSettings.muted ? "Stumm aus" : "Stummschalten", systemImage: "bell.slash")
            }
            AccountChatMenuItems(chat: chat)
            if let g = group {
                if g.active {
                    Button(role: .destructive) { confirmLeaveGroup = true } label: { Label("Gruppe verlassen", systemImage: "rectangle.portrait.and.arrow.right") }
                }
            } else if chat.isNetChat {
                NetChatMenuItems(chat: chat, showInfo: $showInfo, confirmBlock: $confirmNetBlock)
            } else {
                Button { showSafety = true } label: { Label("Sicherheitsnummer", systemImage: "lock.shield") }
                Button(role: .destructive) { confirmBlock = true } label: { Label("Blockieren", systemImage: "hand.raised") }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityLabel("Mehr")
    }

    private func startReply(_ m: ChatMessage) {
        editing = nil
        replyTo = m
        inputFocused = true
    }

    // ---------------------------------------------------------------- Kopf und Eingabe

    private func requestBanner(_ c: Contact) -> some View {
        VStack(spacing: 8) {
            Text("\(c.displayName) ist noch nicht in deinen Kontakten.")
                .font(.subheadline)
                .multilineTextAlignment(.center)
            HStack {
                Button("Blockieren", role: .destructive) { confirmBlock = true }
                    .buttonStyle(.bordered)
                Button("Hinzufügen") { Task { await model.accept(chat) } }
                    .buttonStyle(.borderedProminent)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(12)
        .background(.bar)
    }

    private func pinnedBanner(_ m: ChatMessage) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "pin.fill").foregroundStyle(.tint)
            VStack(alignment: .leading, spacing: 1) {
                Text("Angepinnte Nachricht").font(.caption.bold()).foregroundStyle(.tint)
                Text(m.summaryText).font(.subheadline).lineLimit(1)
            }
            Spacer()
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(.bar)
    }

    private func scheduledRow(_ s: ScheduledMessage) -> some View {
        HStack {
            Image(systemName: "clock.badge")
            Text(s.text).lineLimit(1)
            Spacer()
            Text(Date(timeIntervalSince1970: Double(s.sendAt) / 1000), format: .dateTime.day().month().hour().minute())
                .font(.caption).foregroundStyle(.secondary)
            Button { Task { await model.cancelScheduled(s.id) } } label: { Image(systemName: "xmark.circle.fill") }
                .accessibilityLabel("Geplante Nachricht verwerfen")
        }
        .font(.footnote)
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .background(.bar)
    }

    @ViewBuilder
    private var composerContext: some View {
        if let m = editing ?? replyTo {
            HStack {
                Rectangle().fill(.tint).frame(width: 3)
                VStack(alignment: .leading, spacing: 2) {
                    Text(editing != nil ? "Bearbeiten" : (thread != nil ? "Im Thread antworten" : "Antwort an \(model.name(of: m.outgoing ? model.myKey : (m.sender ?? m.chat)))"))
                        .font(.caption.bold()).foregroundStyle(.tint)
                    Text(m.summaryText).font(.caption).lineLimit(1).foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    if editing != nil { draft = "" }
                    editing = nil
                    replyTo = nil
                    thread = nil
                } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                .accessibilityLabel("Abbrechen")
            }
            .frame(height: 40)
            .padding(.horizontal, 12)
            .background(.bar)
        }
    }

    private var inputBar: some View {
        HStack(alignment: .bottom, spacing: 8) {
            if MediaModel.shared.recorder.active {
                RecordingBar()
            } else {
                AttachmentButton(draft: $draft, replyTo: $replyTo)
                TextField("Nachricht", text: $draft, axis: .vertical)
                    .lineLimit(1...6)
                    .focused($inputFocused)
                    .accessibilityIdentifier("chat.input")
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
            }
            if draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && editing == nil {
                VoiceRecordButton(replyTo: $replyTo)
            } else {
                sendButton
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(.bar)
    }

    private var sendButton: some View {
        Button(action: send) {
            Image(systemName: editing != nil ? "checkmark.circle.fill" : "arrow.up.circle.fill")
                .font(.system(size: 34))
        }
        .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        .contextMenu {
            Button { showSchedule = true } label: { Label("Senden planen", systemImage: "clock") }
        }
        .accessibilityLabel("Senden")
        .accessibilityIdentifier("chat.send")
    }

    private func send() {
        let text = draft
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        draft = ""
        let reply = replyTo?.id
        let root = thread
        if let m = editing {
            editing = nil
            Task { await model.edit(m, text: text) }
            return
        }
        replyTo = nil
        thread = nil
        Task { await model.send(text, replyTo: reply, thread: root) }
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

struct MessageRow: View {
    let message: ChatMessage
    let quoted: ChatMessage?
    let myKey: String
    /// Teile eines Albums (am ersten Teil; sonst leer).
    var album: [ChatMessage] = []
    /// Gruppen: Name des Absenders über der Blase und des Zitierten (GroupNoteText.swift).
    var sender: String?
    var quotedSender: String?
    /// MeshUp-Gruppen: Name über der Blase bzw. Erwähnung angetippt (Schlüssel des Mitglieds).
    var openMember: ((String) -> Void)?
    let vote: ([Int]) -> Void

    var body: some View {
        if message.kind == .system {
            Text(systemText)
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(Capsule().fill(Color(.tertiarySystemFill)))
                .padding(.vertical, 6)
        } else {
            HStack {
                if message.outgoing { Spacer(minLength: 48) }
                VStack(alignment: message.outgoing ? .trailing : .leading, spacing: -6) {
                    bubble
                    if !message.reactions.isEmpty { reactions }
                }
                if !message.outgoing { Spacer(minLength: 48) }
            }
        }
    }

    private var systemText: String {
        if let note = GroupNoteText.text(message.text) { return note }
        if let call = CallText.chat(message.text, outgoing: message.outgoing) { return call }
        if message.text.hasPrefix("timer:") { return TimerChoice.text(Int64(message.text.dropFirst(6)) ?? 0) }
        return String(localized: "hat dich als Kontakt hinzugefügt")
    }

    private var reactions: some View {
        let grouped = Dictionary(grouping: message.reactions.values.map(\.emoji), by: { $0 })
        return HStack(spacing: 2) {
            ForEach(grouped.keys.sorted(), id: \.self) { e in
                Text(grouped[e]!.count > 1 ? "\(e)\(grouped[e]!.count)" : e).font(.footnote)
            }
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 2)
        .background(Capsule().fill(Color(.systemBackground)).shadow(radius: 1))
        .padding(.horizontal, 10)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Reaktionen")
        .accessibilityValue(message.reactions.values.map(\.emoji).joined())
        .accessibilityIdentifier("message.reactions")
    }

    private var bubble: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let sender {
                Text(sender).font(.caption.bold()).foregroundStyle(SenderColor.color(for: message.sender ?? message.chat)).lineLimit(1)
                    .memberTap(message.sender, openMember)
            }
            if message.forwarded {
                Label("Weitergeleitet", systemImage: "arrowshape.turn.up.right").font(.caption).foregroundStyle(.secondary)
            }
            if message.thread != nil && message.thread != message.id {
                Label("Im Thread", systemImage: "bubble.left.and.text.bubble.right").font(.caption).foregroundStyle(.secondary)
            }
            if let q = quoted, message.thread == nil || q.id != message.thread {
                HStack(spacing: 6) {
                    Rectangle().fill(.tint).frame(width: 3)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(q.outgoing ? String(localized: "Du") : (quotedSender ?? String(localized: "Antwort"))).font(.caption.bold()).foregroundStyle(.tint)
                        Text(q.deleted ? String(localized: "Diese Nachricht wurde gelöscht.") : q.summaryText).font(.caption).lineLimit(2).foregroundStyle(.secondary)
                    }
                }
                .padding(6)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 8))
            }
            content
            HStack(spacing: 3) {
                Spacer(minLength: 0)
                if message.expiresAt > 0 { Image(systemName: "timer") }
                // Kopie einer eigenen Rundnachricht: kleines Megafon (wie die App).
                if message.isBroadcastCopy && !message.deleted {
                    Image(systemName: "megaphone").accessibilityLabel("Über eine Broadcast-Liste gesendet")
                }
                if message.edited { Text("bearbeitet") }
                Text(Date(timeIntervalSince1970: Double(message.sentAt) / 1000), format: .dateTime.hour().minute())
                if message.outgoing { StatusTicks(status: message.status) }
            }
            .font(.caption2)
            .foregroundStyle(.secondary)
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(message.outgoing ? Color.accentColor.opacity(0.18) : Color(.secondarySystemGroupedBackground))
        )
        .frame(maxWidth: 520, alignment: message.outgoing ? .trailing : .leading)
        // Kein .textSelection: Sein Langdruck nähme dem Kontextmenü (Antworten, Reagieren, Kopieren …) die Geste weg.
    }

    @ViewBuilder
    private var content: some View {
        if message.deleted {
            Label("Diese Nachricht wurde gelöscht.", systemImage: "nosign").italic().foregroundStyle(.secondary)
        } else if let poll = message.poll {
            PollView(question: message.text, poll: poll, counts: message.voteCounts(), mine: message.votes[myKey]?.choices ?? [], closed: message.pollClosed, vote: vote)
        } else if message.sharedStory, let story = message.storyId {
            // Geteilter Status: nur die Karte – der Text ist bloß der Hinweis für ältere Versionen.
            SharedStoryCard(storyId: story)
        } else {
            // Antwort auf einen Status: Verfasser ist bei eigener Antwort der Kontakt, sonst man selbst.
            if let story = message.storyId { StoryQuote(storyId: story, author: message.outgoing ? message.chat : myKey, outgoing: message.outgoing) }
            if album.count > 1 {
                AlbumGrid(parts: album)
            } else {
                if message.hasImage {
                    if message.media?.sticker != nil { StickerImage(message: message) } else { MessageImage(message: message) }
                }
                if let media = message.media { MediaContent(message: message, media: media) }
            }
            if message.kind == .unsupported {
                Label("Medien – in dieser Version noch nicht unterstützt", systemImage: "photo.badge.exclamationmark")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            // Linkvorschau bzw. geteilter Feed-Beitrag (Views/Social/FeedChatViews.swift) – dann ohne den Link als Text.
            MessageLinkContent(message: message)
            if !message.text.isEmpty && album.count <= 1 && MediaContent.showsText(message) && !FeedShareCard.hidesText(message) {
                Text(message.mentions.isEmpty ? AttributedString(message.text) : MentionText.attributed(message, myKey: myKey, links: openMember != nil))
                    .mentionTaps(openMember)
            }
        }
    }
}

/// Foto in der Blase; antippen zeigt es groß.
struct MessageImage: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    @State private var image: UIImage?
    @State private var missing = false
    @State private var full = false

    var body: some View {
        let ratio = message.imageWidth > 0 && message.imageHeight > 0 ? CGFloat(message.imageWidth) / CGFloat(message.imageHeight) : 4 / 3
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFit()
            } else if missing {
                // Auf diesem Gerät gelöscht (Account/StorageView.swift).
                Rectangle().fill(Color(.tertiarySystemFill)).overlay(Label("Foto gelöscht", systemImage: "photo").font(.caption).foregroundStyle(.secondary))
            } else {
                Rectangle().fill(Color(.tertiarySystemFill)).overlay(ProgressView())
            }
        }
        .aspectRatio(ratio, contentMode: .fit)
        .frame(maxWidth: 260)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .onTapGesture { if image != nil { full = true } }
        .accessibilityLabel("Foto")
        .task(id: message.id) {
            if let data = await model.imageData(message) { image = UIImage(data: data) } else { missing = true }
        }
        .fullScreenCover(isPresented: $full) {
            ZStack(alignment: .topTrailing) {
                Color.black.ignoresSafeArea()
                if let image { Image(uiImage: image).resizable().scaledToFit() }
                SharePhotoButton(message: message).frame(maxWidth: .infinity, alignment: .leading)
                Button { full = false } label: { Image(systemName: "xmark.circle.fill").font(.largeTitle).foregroundStyle(.white) }
                    .padding()
                    .accessibilityLabel("Schließen")
            }
        }
    }
}

struct LinkCard: View {
    let link: LinkPreview

    var body: some View {
        Link(destination: URL(string: link.url) ?? URL(string: "about:blank")!) {
            VStack(alignment: .leading, spacing: 4) {
                if let data = link.image, let image = UIImage(data: data) {
                    Image(uiImage: image).resizable().scaledToFill().frame(maxHeight: 140).clipped()
                }
                if let title = link.title { Text(title).font(.subheadline.bold()).lineLimit(2) }
                Text(URL(string: link.url)?.host ?? link.url).font(.caption).foregroundStyle(.secondary)
            }
            .padding(8)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
    }
}

struct PollView: View {
    let question: String
    let poll: PollInfo
    let counts: [Int]
    let mine: [Int]
    let closed: Bool
    let vote: ([Int]) -> Void

    var body: some View {
        let total = max(1, counts.reduce(0, +))
        VStack(alignment: .leading, spacing: 8) {
            Text(question).font(.headline)
            Text(closed ? "Umfrage beendet" : (poll.multiple ? "Mehrere Antworten möglich" : "Eine Antwort"))
                .font(.caption).foregroundStyle(.secondary)
            ForEach(Array(poll.options.enumerated()), id: \.offset) { i, option in
                Button {
                    guard !closed else { return }
                    if poll.multiple {
                        vote(mine.contains(i) ? mine.filter { $0 != i } : mine + [i])
                    } else {
                        vote(mine == [i] ? [] : [i])
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Image(systemName: mine.contains(i) ? "checkmark.circle.fill" : "circle")
                            Text(option)
                            Spacer()
                            Text("\(counts.indices.contains(i) ? counts[i] : 0)").foregroundStyle(.secondary)
                        }
                        ProgressView(value: Double(counts.indices.contains(i) ? counts[i] : 0), total: Double(total))
                    }
                }
                .buttonStyle(.plain)
                .disabled(closed)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(option)
                .accessibilityValue("\(counts.indices.contains(i) ? counts[i] : 0)")
                .accessibilityAddTraits(mine.contains(i) ? [.isButton, .isSelected] : .isButton)
                .accessibilityIdentifier("poll.option.\(i)")
            }
        }
        .frame(minWidth: 220)
    }
}

/// Neue Umfrage: Frage, 2–12 Antworten, eine oder mehrere wählbar.
struct PollComposer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var question = ""
    @State private var options = ["", ""]
    @State private var multiple = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Frage") { TextField("Frage", text: $question) }
                Section("Antworten") {
                    ForEach(options.indices, id: \.self) { i in TextField("Antwort \(i + 1)", text: $options[i]) }
                    if options.count < 12 { Button("Antwort hinzufügen") { options.append("") } }
                }
                Toggle("Mehrere Antworten erlauben", isOn: $multiple)
            }
            .navigationTitle("Umfrage")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        let clean = options.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                        Task {
                            await model.sendPoll(question: question, options: clean, multiple: multiple)
                            dismiss()
                        }
                    }
                    .disabled(question.trimmingCharacters(in: .whitespaces).isEmpty || options.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.count < 2)
                }
            }
        }
    }
}

/// Senden planen: Zeitpunkt wählen (geht hinaus, solange die App läuft, sonst beim nächsten Öffnen).
struct ScheduleSheet: View {
    @Environment(\.dismiss) private var dismiss
    let text: String
    let schedule: (Date) -> Void
    @State private var date = Date().addingTimeInterval(3600)

    var body: some View {
        NavigationStack {
            Form {
                Text(text).lineLimit(3)
                DatePicker("Senden am", selection: $date, in: Date()...)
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

/// Weiterleiten an einen oder mehrere Chats.
struct ForwardSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    @State private var selected = Set<String>()

    var body: some View {
        NavigationStack {
            List(model.chats, selection: $selected) { chat in
                Text(chat.contact.displayName).tag(chat.contact.key)
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Weiterleiten")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        let targets = Array(selected)
                        Task {
                            await model.forwardWithMedia(message, to: targets)
                            dismiss()
                        }
                    }
                    .disabled(selected.isEmpty)
                }
            }
        }
    }
}

/// Haken wie in der App: Uhr = wartet, ✓ = übergeben bzw. im Postfach, ✓✓ = zugestellt, blau = gelesen, ! = abgelaufen.
struct StatusTicks: View {
    let status: MessageStatus

    var body: some View {
        switch status {
        case .pending:
            Image(systemName: "clock").accessibilityLabel("wartet")
        case .sent:
            Image(systemName: "checkmark").accessibilityLabel("gesendet")
        case .delivered:
            DoubleCheck().accessibilityLabel("zugestellt")
        case .read:
            DoubleCheck().foregroundStyle(.tint).accessibilityLabel("gelesen")
        case .failed:
            Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red).accessibilityLabel("nicht zugestellt")
        }
    }
}

private struct DoubleCheck: View {
    var body: some View {
        ZStack(alignment: .leading) {
            Image(systemName: "checkmark")
            Image(systemName: "checkmark").offset(x: 5)
        }
        .padding(.trailing, 5)
    }
}
