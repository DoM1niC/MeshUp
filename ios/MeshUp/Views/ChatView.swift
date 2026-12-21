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
    @State private var showSafety = false
    @State private var showInfo = false
    @State private var showPoll = false
    @State private var showSchedule = false
    @State private var confirmBlock = false
    @State private var showGroupInfo = false
    @State private var confirmLeaveGroup = false
    @State private var confirmNetBlock = false
    /// Name über der Blase bzw. Erwähnung angetippt: Kontaktanfrage bzw. Kontakt-Info (Views/GroupMemberViews.swift).
    @State private var memberTarget: GroupMemberTarget?
    @State private var inputFocused = false
    /// Suche, Markierte, Threads, Medien, Hintergrund … (Chats/ChatViewExtras.swift).
    @State private var extras = ChatExtras()
    /// Erwähnungen und Linkvorschau des Entwurfs (Chats/ComposerMentions.swift, Chats/DraftLinkPreview.swift).
    @State private var mentionInput = ComposerMentions()
    @State private var linkDraft = DraftLinkPreview()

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
            // Anonyme Gruppe: „Du bist hier anonym als …“ (Groups/AnonymousViews).
            if let name = model.anonymousName(chat) { AnonymousGroupBanner(name: name) }
            // Verlauf mit Datums-Chips, Ungelesen-Trenner, Threads, Suche (Chats/ChatViewExtras.swift).
            ChatTimelineList(chat: chat, extras: extras, showsSenders: showsSenders, menu: { menu(for: $0) }, reply: startReply, edit: startEdit,
                             senderTap: { m in
                                 if group != nil, let key = m.sender { memberTarget = GroupMemberTarget(key: key, group: chat) }
                             })
            ForEach(model.openScheduled) { s in scheduledRow(s) }
            if group != nil { OngoingGroupCallBanner(groupId: chat) }
            RadioPanel(chat: chat)
            composerContext
            if extras.selecting {
                // Auswahl mehrerer Nachrichten: Aktionen statt der Eingabe (Chats/MessageSelection.swift).
                MessageSelectionBar(chat: chat, extras: extras, reply: startReply, edit: startEdit)
            } else if let notice = model.groupComposerNotice(chat) {
                Text(notice)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(14)
                    .background(.bar)
            } else {
                ComposerAccessories(chat: chat, canMention: group != nil && !MediaModel.shared.recorder.active, mentions: mentionInput,
                                    link: linkDraft, draft: $draft)
                inputBar
            }
        }
        .background(ChatWallpaperView(chat: chat).ignoresSafeArea())
        .chatExtras(chat: chat, title: title, extras: extras)
        .onChange(of: draft) { _, text in
            extras.typed(text, chat: chat, group: group != nil)
            linkDraft.update(editing == nil ? text : "")
        }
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
                // Anrufe und Funkgerät (Calls/): Einzel-, Gruppen- und Netzanrufe, Push-to-Talk – davor das Menü.
                CallToolbarButtons(chat: chat, title: title) { chatMenu }
            }
        }
        .sheet(isPresented: $showSafety) { SafetyNumberView(key: chat, name: title) }
        .sheet(isPresented: $showInfo) {
            if chat.isNetChat { NetChatInfoView(chat: chat) } else { ContactInfoView(key: chat, name: title, verified: contact?.verified ?? false) }
        }
        .modifier(NetBlockConfirmation(chat: chat, isPresented: $confirmNetBlock))
        .sheet(isPresented: $showPoll) { PollComposer() }
        .sheet(isPresented: $showSchedule) { ScheduleSheet(text: draft) { date in
            // Samt Erwähnungen, Antwort und Thread (Chats/ScheduledMediaViews.swift).
            let (text, mentions) = mentionInput.finished(draft, memo: ComposerMemo.current)
            let reply = replyTo?.id
            let root = thread
            draft = ""
            mentionInput.set("")
            replyTo = nil
            thread = nil
            Task { await model.scheduleText(text, mentions: mentions, replyTo: reply, thread: root, at: date) }
        } }
        .sheet(item: $forwarding) { m in ForwardSheet(message: m) }
        .mediaErrors()
        .feedFromChat()
        .sheet(isPresented: $showGroupInfo) { GroupInfoView(chat: chat) { dismiss() } }
        .groupMemberSheets($memberTarget)
        // Erwähnungen in Blasen (meshup-member:-Links, Chats/FormattedText.swift) öffnen das Mitglied.
        .mentionTaps(group == nil ? nil : { memberTarget = GroupMemberTarget(key: $0, group: chat) })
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
            ChatMessageMenuExtras(message: m, extras: extras)
            Button { startReply(m) } label: { Label("Antworten", systemImage: "arrowshape.turn.up.left") }
            Button { extras.thread = .init(id: m.thread ?? m.id) } label: { Label("Im Thread antworten", systemImage: "bubble.left.and.text.bubble.right") }
            Button { UIPasteboard.general.string = m.text } label: { Label("Kopieren", systemImage: "doc.on.doc") }
            if m.media?.viewOnce == nil {
                Button { forwarding = m } label: { Label("Weiterleiten", systemImage: "arrowshape.turn.up.right") }
            }
            ShareOutButton(message: m)
            // „Im Feed posten“ (Views/Social/FeedFromChat.swift).
            FeedFromChatButton(message: m)
            // Netz-Chats: Anpinnen geht nicht über die Bridge (wie die App).
            if !chat.isNetChat && (group == nil || model.groups.mayPin) {
                // Dauer wählbar: 24 Stunden, 7 Tage, 30 Tage (Chats/ChatViewExtras.swift).
                PinMenu(message: m)
            }
            if m.outgoing && m.poll == nil && m.kind == .text && MediaContent.editable(m) {
                Button { startEdit(m) } label: { Label("Bearbeiten", systemImage: "pencil") }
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
            ChatMenuExtras(chat: chat, extras: extras)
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
                .overlay(alignment: .topTrailing) { ThreadUnreadDot() }
        }
        .accessibilityLabel("Mehr")
    }

    private func startReply(_ m: ChatMessage) {
        editing = nil
        replyTo = m
        inputFocused = true
    }

    private func startEdit(_ m: ChatMessage) {
        editing = m
        replyTo = nil
        mentionInput.set(m.text, mentions: m.mentions)
        draft = m.text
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
            ScheduledRowLabel(scheduled: s)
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
        .modifier(ScheduledRowActions(scheduled: s))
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
                    if editing != nil {
                        draft = ""
                        mentionInput.set("")
                    }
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
                // Live-Formatierung, Emoticons, Enter zum Senden (Chats/ComposerField.swift).
                ComposerField(text: $draft, focused: $inputFocused, mentions: mentionInput, onSubmit: send)
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
                    // Kamera für Fotos und Videos im leeren Feld (Media/ChatCamera.swift).
                    .overlay(alignment: .bottomTrailing) { if draft.isEmpty && editing == nil { ChatCameraButton(replyTo: $replyTo) } }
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
        // Erwähnungen rücken mit, wenn Emoticons beim Senden noch ersetzt werden (Chats/ComposerMentions.swift).
        let (text, mentions) = mentionInput.finished(draft, memo: ComposerMemo.current)
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        draft = ""
        mentionInput.set("")
        let link = linkDraft.take(for: text)
        let reply = replyTo?.id
        let root = thread
        if let m = editing {
            editing = nil
            Task { await model.edit(m, text: text, mentions: mentions) }
            return
        }
        replyTo = nil
        thread = nil
        Task { await model.send(text, replyTo: reply, thread: root, mentions: mentions, link: link) }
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
    /// Erwähnungen einzelner Mitglieder als meshup-member:-Link (Gruppen; ChatView.mentionTaps öffnet sie).
    var memberLinks = false
    let vote: ([Int]) -> Void
    /// Gruppen: Name über der Blase antippen (Kontaktanfrage bzw. Kontakt-Info).
    var onSender: (() -> Void)?
    @Environment(\.chatStarred) private var starred
    @Environment(\.chatHighlight) private var highlight

    var body: some View {
        if message.kind != .system, BigEmojiText.count(message) > 0 {
            // Nur Emojis: groß, ohne Blase (Chats/FormattedText.swift).
            HStack {
                if message.outgoing { Spacer(minLength: 48) }
                FailedMarker(message: message)
                VStack(alignment: message.outgoing ? .trailing : .leading, spacing: 0) {
                    BigEmojiText(text: message.text, count: BigEmojiText.count(message))
                    if !message.reactions.isEmpty { reactions }
                    footer
                }
                if !message.outgoing { Spacer(minLength: 48) }
            }
        } else if message.kind == .system, let call = CallLogEntry.parse(chatText: message.text) {
            // Anruf als Kachel mit Zurückrufen (Chats/ChatTimeline.swift).
            CallBubble(message: message, call: call)
        } else if message.kind == .system {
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
                // Fehlgeschlagen: rotes Ausrufezeichen mit „Erneut senden“ (Chats/ResendViews.swift).
                FailedMarker(message: message, album: album)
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
        if let intro = IntroText.text(message.text) { return intro }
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
                    .onTapGesture { onSender?() }
                    .accessibilityAddTraits(onSender == nil ? [] : .isButton)
                    .accessibilityIdentifier("chat.sender")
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
            footer
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(message.outgoing ? AnyShapeStyle(.tint.opacity(0.18)) : AnyShapeStyle(Color(.secondarySystemGroupedBackground)))
        )
        .frame(maxWidth: 520, alignment: message.outgoing ? .trailing : .leading)
        // Kein .textSelection: Sein Langdruck nähme dem Kontextmenü (Antworten, Reagieren, Kopieren …) die Geste weg.
    }

    private var footer: some View {
        HStack(spacing: 3) {
            Spacer(minLength: 0)
            if starred.contains(message.id) { Image(systemName: "star.fill").accessibilityLabel("Markiert") }
            if message.expiresAt > 0 { Image(systemName: "timer") }
            // Kopie einer eigenen Rundnachricht: kleines Megafon (wie die App).
            if message.isBroadcastCopy && !message.deleted {
                Image(systemName: "megaphone").accessibilityLabel("Über eine Broadcast-Liste gesendet")
            }
            if message.edited { Text("bearbeitet") }
            Text(Date(timeIntervalSince1970: Double(message.sentAt) / 1000), format: .dateTime.hour().minute())
            if message.outgoing { StatusTicks(status: message.status).pendingTap(message) }
        }
        .font(.caption2)
        .foregroundStyle(.secondary)
    }

    @ViewBuilder
    private var content: some View {
        if message.deleted {
            Label("Diese Nachricht wurde gelöscht.", systemImage: "nosign").italic().foregroundStyle(.secondary)
        } else if let poll = message.poll {
            PollView(question: message.text, poll: poll, counts: message.voteCounts(), mine: message.votes[myKey]?.choices ?? [], closed: message.pollEnded(),
                     vote: vote, votes: message.votes, outgoing: message.outgoing, me: myKey)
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
                // Formatierung, Links, Erwähnungen, Suchtreffer (Chats/FormattedText.swift).
                Text(ChatText.attributed(message.text, mentions: message.mentions, myKey: myKey, highlight: highlight, accent: ChatPreferences.shared.accentColor,
                                         memberLinks: memberLinks))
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

// Umfragen: PollView und PollComposer stehen in Chats/Polls.swift (Laufzeit, Stimmen ansehen, umsortieren).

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

/// Weiterleiten an einen oder mehrere Chats.
struct ForwardSheet: View {
    let message: ChatMessage

    /// Abschnitte, Bilder und Suche wie beim Teilen (Intents/ChatTargetViews.swift).
    var body: some View { ForwardTargetsSheet(message: message) }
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
