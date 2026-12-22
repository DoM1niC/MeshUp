import MeshUpCore
import SwiftUI

/// Rundes Megafon statt Profilbild für Broadcast-Listen.
struct BroadcastAvatar: View {
    var size: CGFloat = 48

    var body: some View {
        Image(systemName: "megaphone.fill")
            .font(.system(size: size * 0.42))
            .foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(Circle().fill(Color.accentColor.gradient))
            .accessibilityHidden(true)
    }
}

/// Neue bzw. bestehende Broadcast-Liste: Name (optional) und Empfänger aus den Kontakten.
struct BroadcastEditView: View {
    @Environment(AppModel.self) private var model
    /// nil = neue Liste.
    let list: BroadcastInfo?
    let done: (String?) -> Void
    @State private var name = ""
    @State private var selected = Set<String>()
    @State private var contacts: [Contact] = []
    @State private var busy = false
    @State private var confirmDelete = false
    /// Suche in den Empfängern (BroadcastScreens der App): Name, ohne Akzente.
    @State private var query = ""

    private var visible: [Contact] { contacts.filter { MemberSearch.matches(query, [$0.displayName, $0.name]) } }

    var body: some View {
        NavigationStack {
            Form {
                if query.isEmpty {
                    Section {
                        TextField("Name der Liste (optional)", text: $name)
                            .accessibilityIdentifier("broadcast.name")
                    } footer: {
                        Text("Ohne Namen heißt die Liste nach der Zahl ihrer Empfänger.")
                    }
                }
                Section {
                    if contacts.isEmpty {
                        Text("Keine Kontakte. Füge zuerst Kontakte per QR-Code oder Einladung hinzu.")
                            .font(.footnote).foregroundStyle(.secondary)
                    } else if visible.isEmpty {
                        Text("Keine Kontakte gefunden").foregroundStyle(.secondary)
                    }
                    ForEach(visible) { c in
                        ContactPickRow(contact: c, selected: selected.contains(c.key)) {
                            if selected.contains(c.key) {
                                selected.remove(c.key)
                            } else if selected.count < BroadcastRules.maxRecipients {
                                selected.insert(c.key)
                            }
                        }
                    }
                } header: {
                    Text("Empfänger auswählen")
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("\(selected.count) von höchstens \(BroadcastRules.maxRecipients) ausgewählt")
                        Text("Jeder Empfänger bekommt die Nachricht einzeln als gewöhnliche Direktnachricht – die Empfänger sehen einander nicht, Antworten landen im Einzelchat.")
                    }
                }
                if list != nil && query.isEmpty {
                    Section {
                        Button("Broadcast-Liste löschen", role: .destructive) { confirmDelete = true }
                    }
                }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Namen suchen …")
            .navigationTitle(list == nil ? "Neue Broadcast-Liste" : "Broadcast-Liste")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { done(nil) } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(list == nil ? "Erstellen" : "Sichern") { save() }
                        .disabled(busy || selected.isEmpty)
                        .accessibilityIdentifier("broadcast.save")
                }
            }
            .confirmationDialog("Broadcast-Liste löschen?", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("Löschen", role: .destructive) {
                    guard let list else { return }
                    Task {
                        await model.deleteBroadcastList(list.id)
                        done(nil)
                    }
                }
            } message: {
                Text("Die Nachrichten in den Einzelchats bleiben erhalten.")
            }
            .task {
                contacts = await model.broadcastCandidates()
                if let list {
                    name = list.name
                    selected = Set(list.recipients)
                }
            }
        }
    }

    private func save() {
        busy = true
        Task {
            if let list {
                await model.updateBroadcastList(list.id, name: name, recipients: ordered())
                busy = false
                done(list.id)
            } else {
                let id = await model.createBroadcastList(name: name, recipients: ordered())
                busy = false
                done(id)
            }
        }
    }

    /// Bisherige Reihenfolge behalten, neue alphabetisch dahinter.
    private func ordered() -> [String] {
        let old = (list?.recipients ?? []).filter(selected.contains)
        return old + contacts.map(\.key).filter { selected.contains($0) && !old.contains($0) }
    }
}

/// Verlauf einer Broadcast-Liste: die Originale mit Sammelstatus; Senden geht als Kopie an jeden Empfänger. Wie ein Chat der App:
/// suchen, markieren, weiterleiten, Medien, Hintergrund, Senden planen, sperren, exportieren, leeren (Chats/ChatViewExtras.swift,
/// Account/ChatLockViews.swift).
struct BroadcastChatView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let list: String
    @State private var info: BroadcastInfo?
    @State private var draft = ""
    @State private var replyTo: ChatMessage?
    @State private var editing: ChatMessage?
    @State private var showEdit = false
    @State private var details: ChatMessage?
    @State private var forwarding: ChatMessage?
    @State private var showSchedule = false
    @State private var extras = ChatExtras()
    @State private var chats = ChatsModel.shared

    private var title: String { info?.title ?? String(localized: "Broadcast-Liste") }

    var body: some View {
        VStack(spacing: 0) {
            ChatTimelineList(chat: list, extras: extras, showsSenders: false, menu: { menu(for: $0) },
                             reply: { replyTo = $0; editing = nil },
                             edit: { m in
                                 editing = m
                                 replyTo = nil
                                 draft = m.text
                             })
            ForEach(model.openScheduled) { s in scheduledRow(s) }
            if let context = replyTo ?? editing {
                HStack {
                    Image(systemName: editing != nil ? "pencil" : "arrowshape.turn.up.left").foregroundStyle(.tint)
                    Text(context.text).lineLimit(1).font(.footnote).foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        replyTo = nil
                        if editing != nil { draft = "" }
                        editing = nil
                    } label: { Image(systemName: "xmark.circle.fill") }
                    .accessibilityLabel("Abbrechen")
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .background(.bar)
            }
            inputBar
        }
        .background(ChatWallpaperView(chat: list).ignoresSafeArea())
        .chatExtras(chat: list, title: title, extras: extras)
        .chatListJump(chat: list, extras: extras)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                Button { showEdit = true } label: {
                    HStack(spacing: 8) {
                        BroadcastAvatar(size: 32)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(title).font(.headline).lineLimit(1).foregroundStyle(.primary)
                            Text(BroadcastRules.recipientLine((info?.recipients ?? []).map(model.name(of:))))
                                .font(.caption).lineLimit(1).foregroundStyle(.secondary)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityHint("Liste bearbeiten")
                .accessibilityIdentifier("broadcast.info")
            }
            ToolbarItem(placement: .topBarTrailing) { chatMenu }
        }
        .sheet(isPresented: $showEdit) {
            BroadcastEditView(list: info) { id in
                showEdit = false
                if id == nil, info != nil {
                    Task {
                        info = await model.broadcastList(list)
                        if info == nil { dismiss() }
                    }
                } else {
                    Task { info = await model.broadcastList(list) }
                }
            }
        }
        .sheet(item: $details) { m in BroadcastDeliveryView(message: m) }
        .sheet(item: $forwarding) { m in ForwardSheet(message: m) }
        .sheet(isPresented: $showSchedule) {
            ScheduleSheet(text: draft) { date in
                let text = draft
                draft = ""
                Task { await model.schedule(text, at: date) }
            }
        }
        .accountChat(list)
        .mediaErrors()
        .task {
            await model.open(chat: list)
            info = await model.broadcastList(list)
            draft = model.openSettings.draft
        }
        .onDisappear {
            let text = draft
            Task {
                await model.saveDraft(text, chat: list)
                await model.open(chat: nil)
            }
        }
    }

    @ViewBuilder
    private func menu(for m: ChatMessage) -> some View {
        if m.kind != .system && !m.deleted {
            Button { replyTo = m; editing = nil } label: { Label("Antworten", systemImage: "arrowshape.turn.up.left") }
            Button { UIPasteboard.general.string = m.text } label: { Label("Kopieren", systemImage: "doc.on.doc") }
            Button { forwarding = m } label: { Label("Weiterleiten", systemImage: "arrowshape.turn.up.right") }
            let starred = chats.starred.contains(m.id)
            Button { Task { await chats.setStarred(m, !starred) } } label: {
                Label(starred ? "Markierung entfernen" : "Markieren", systemImage: starred ? "star.slash" : "star")
            }
            if m.outgoing && m.kind == .text && !m.text.isEmpty {
                Button {
                    editing = m
                    replyTo = nil
                    draft = m.text
                } label: { Label("Bearbeiten", systemImage: "pencil") }
            }
            Button { details = m } label: { Label("Info", systemImage: "info.circle") }
            Button(role: .destructive) { Task { await model.deleteForAll(m) } } label: {
                Label("Für alle löschen", systemImage: "trash")
            }
        }
        Button(role: .destructive) { Task { await model.deleteForMe(m) } } label: {
            Label("Für mich löschen", systemImage: "trash.slash")
        }
    }

    /// Wie im Einzelchat: Anhänge (Fotos, Videos, Dokumente, Standort, Kontakt, Termin, Videonotiz, Einmal ansehen) und
    /// Sprachnachricht – jeweils als Kopie an jeden Empfänger.
    private var inputBar: some View {
        HStack(alignment: .bottom, spacing: 8) {
            if MediaModel.shared.recorder.active {
                RecordingBar()
            } else {
                AttachmentButton(draft: $draft, replyTo: $replyTo)
                TextField("Nachricht an alle", text: $draft, axis: .vertical)
                    .lineLimit(1...6)
                    .accessibilityIdentifier("broadcast.input")
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
            }
            if draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && editing == nil {
                VoiceRecordButton(replyTo: $replyTo)
            } else {
                Button(action: send) {
                    Image(systemName: editing != nil ? "checkmark.circle.fill" : "arrow.up.circle.fill").font(.system(size: 34))
                }
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .contextMenu {
                    if editing == nil {
                        Button { showSchedule = true } label: { Label("Senden planen", systemImage: "clock") }
                    }
                }
                .accessibilityLabel("Senden")
                .accessibilityIdentifier("broadcast.send")
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(.bar)
    }

    /// ⋯ im Kopf: Suchen, Medien, Markierte, Hintergrund; sperren, exportieren, leeren.
    private var chatMenu: some View {
        Menu {
            Button { showEdit = true } label: { Label("Liste bearbeiten", systemImage: "person.2") }
            Button { extras.searching = true } label: { Label("Suchen", systemImage: "magnifyingglass") }
            Button { extras.showMedia = true } label: { Label("Medien, Links und Doks", systemImage: "photo.on.rectangle") }
            Button { extras.showStarred = true } label: { Label("Markierte Nachrichten", systemImage: "star") }
            Button { extras.showWallpaper = true } label: { Label("Hintergrund", systemImage: "paintbrush") }
            Divider()
            AccountChatMenuItems(chat: list)
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityLabel("Menü")
        .accessibilityIdentifier("broadcast.menu")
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

    private func send() {
        let text = draft
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        draft = ""
        if let m = editing {
            editing = nil
            Task { await model.edit(m, text: text) }
            return
        }
        let reply = replyTo?.id
        replyTo = nil
        Task { await model.send(text, replyTo: reply) }
    }
}

/// Nachrichteninfo einer Rundnachricht: Stand je Empfänger.
struct BroadcastDeliveryView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    @State private var rows: [BroadcastDelivery] = []

    var body: some View {
        NavigationStack {
            List(rows) { r in
                HStack(spacing: 12) {
                    AvatarView(key: r.recipient, name: model.name(of: r.recipient), size: 36)
                    Text(model.name(of: r.recipient))
                    Spacer()
                    StatusTicks(status: r.status)
                    Text(label(r.status)).font(.caption).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Nachrichteninfo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
            .task { rows = await model.broadcastDeliveries(message.id) }
        }
    }

    private func label(_ s: MessageStatus) -> String {
        switch s {
        case .failed: return String(localized: "Fehlgeschlagen")
        case .pending: return String(localized: "Wartet")
        case .sent: return String(localized: "Gesendet")
        case .delivered: return String(localized: "Zugestellt")
        case .read: return String(localized: "Gelesen")
        }
    }
}

/// Chatliste: „Neue Broadcast-Liste“ oben rechts (wie GroupListAdditions).
struct SocialListAdditions: ViewModifier {
    @Binding var path: [String]
    @State private var showNew = false

    func body(content: Content) -> some View {
        content
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showNew = true } label: { Image(systemName: "megaphone") }
                        .accessibilityLabel("Neue Broadcast-Liste")
                        .accessibilityIdentifier("chats.newBroadcast")
                }
            }
            .sheet(isPresented: $showNew) {
                BroadcastEditView(list: nil) { id in
                    showNew = false
                    if let id { path = [id] }
                }
            }
    }
}
