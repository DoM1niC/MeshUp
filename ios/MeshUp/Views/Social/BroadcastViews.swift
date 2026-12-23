import MeshUpCore
import SwiftUI

/// Rundes Megafon statt Profilbild für Broadcast-Listen.
struct BroadcastAvatar: View {
    var size: CGFloat = 48

    var body: some View {
        Image(systemName: "megaphone.fill")
            .font(.system(size: size * 0.42))
            .foregroundStyle(MeshTheme.onAccent)
            .frame(width: size, height: size)
            .background(Circle().fill(MeshTheme.accent.gradient))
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
    @Environment(\.scenePhase) private var scenePhase
    @State private var info: BroadcastInfo?
    @State private var composer = ComposerState()
    @State private var opened: Int?
    @State private var showEdit = false
    @State private var showInfo = false
    @State private var details: ChatMessage?
    @State private var extras = ChatExtras()

    private var title: String { info?.title ?? String(localized: "Broadcast-Liste") }

    /// Erreicht niemanden: ohne Empfänger oder alle blockiert (broadcastNotice der App) – antippen bearbeitet die Liste.
    private var notice: String? {
        guard let info else { return nil }
        if info.recipients.isEmpty { return String(localized: "Diese Liste hat keine Empfänger. Tippe hier, um welche hinzuzufügen.") }
        let blocked = Set(model.chats.lazy.filter(\.contact.blocked).map(\.contact.key)).union(blockedRecipients)
        return info.recipients.allSatisfy(blocked.contains)
            ? String(localized: "Alle Empfänger dieser Liste sind blockiert. Tippe hier, um die Empfänger zu bearbeiten.") : nil
    }
    @State private var blockedRecipients = Set<String>()

    var body: some View {
        ChatTimelineList(chat: list, extras: extras, showsSenders: false, menu: { menu(for: $0) }, reply: composer.reply, edit: composer.edit)
        .callBarWithoutTabs()
        .toolbar(.hidden, for: .tabBar)
        .bottomBar {
            VStack(spacing: 6) {
                ScheduledRows()
                if extras.selecting {
                    MessageSelectionBar(chat: list, extras: extras, reply: composer.reply, edit: composer.edit)
                } else if let notice {
                    ComposerNotice(text: notice, symbol: "megaphone") { showEdit = true }
                } else {
                    // Wie im Einzelchat – jeweils als Kopie an jeden Empfänger.
                    ChatComposer(chat: list, state: composer, abilities: model.openAbilities, placeholder: String(localized: "Nachricht an alle"), id: "broadcast")
                }
            }
        }
        .background(ChatWallpaperView(chat: list).ignoresSafeArea())
        .chatExtras(chat: list, title: title, extras: extras)
        .chatListJump(chat: list, extras: extras)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                Button { showInfo = true } label: {
                    HStack(spacing: 8) {
                        BroadcastAvatar(size: 32)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(title).font(.headline).lineLimit(1).foregroundStyle(Color.primary)
                            Text(BroadcastRules.recipientLine((info?.recipients ?? []).map(model.name(of:))))
                                .font(.caption).lineLimit(1).foregroundStyle(.secondary)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityHint("Broadcast-Info")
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
        .sheet(isPresented: $showInfo, onDismiss: { Task { info = await model.broadcastList(list) } }) {
            BroadcastInfoView(list: list, deleted: { dismiss() })
        }
        .sheet(item: $details) { m in BroadcastDeliveryView(message: m) }
        // „Info“ zeigt hier den Stand je Empfänger.
        .onChange(of: extras.info?.id) { _, _ in
            guard let m = extras.info else { return }
            extras.info = nil
            details = m
        }
        .accountChat(list)
        .mediaErrors()
        .task {
            opened = await model.open(chat: list)
            info = await model.broadcastList(list)
            blockedRecipients = Set(await model.messenger?.contacts().filter(\.blocked).map(\.key) ?? [])
            if composer.isEmpty, let d = await model.messenger?.draft(list) { composer.set(d.text) }
        }
        .onChange(of: scenePhase) { _, phase in if phase != .active { saveDraft() } }
        .onDisappear {
            saveDraft()
            if let opened { Task { await model.close(opened) } }
        }
    }

    private func saveDraft() {
        let draft = composer.draft
        Task { await model.messenger?.saveDraft(draft.text, mentions: [], chat: list) }
    }

    private func menu(for m: ChatMessage) -> some View {
        MessageMenu(message: m, extras: extras, abilities: model.openAbilities, writable: notice == nil, reply: composer.reply, edit: composer.edit)
    }

    /// ⋯ im Kopf: Suchen, Medien, Markierte, Hintergrund; sperren, exportieren, leeren.
    private var chatMenu: some View {
        Menu {
            Button { showInfo = true } label: { Label("Broadcast-Info", systemImage: "info.circle") }
            Button { showEdit = true } label: { Label("Empfänger bearbeiten", systemImage: "person.2") }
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
