import MeshUpCore
import SwiftUI
import UIKit

/// Mehrere Nachrichten auswählen wie in der App (ChatScreen.kt: Auswahl mit Leiste Antworten, Bearbeiten, Stern, Kopieren,
/// Weiterleiten, Löschen und ⋮-Menü). Annahme (iOS): Der lange Druck gehört dem Kontextmenü – die Auswahl beginnt dort mit
/// „Auswählen“; danach schaltet Antippen einer Nachricht um. Ein Album zählt als eine Nachricht (alle Teile).

/// „Auswählen“ im Menü einer Nachricht.
struct MessageSelectButton: View {
    let message: ChatMessage
    let extras: ChatExtras

    var body: some View {
        Button {
            let parts = AlbumLayout.parts(of: message, in: AppModel.shared.messages)
            extras.selection = Set(parts.map(\.id))
        } label: { Label("Auswählen", systemImage: "checkmark.circle") }
    }
}

/// Zeile im Auswahlmodus: Haken links, Antippen schaltet um (beim Album alle Teile), hinterlegt, wenn ausgewählt.
private struct MessageSelectionRow: ViewModifier {
    let message: ChatMessage
    let parts: [ChatMessage]
    @Bindable var extras: ChatExtras

    private var ids: [String] { parts.count > 1 ? parts.map(\.id) : [message.id] }
    private var selected: Bool { extras.selection.contains(message.id) }

    func body(content: Content) -> some View {
        // Immer derselbe Aufbau, damit die Blasen beim Umschalten nicht neu laden.
        HStack(spacing: 6) {
            if extras.selecting {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                    .transition(.move(edge: .leading).combined(with: .opacity))
            }
            content
        }
        .background {
            if extras.selecting && selected {
                RoundedRectangle(cornerRadius: 12).fill(Color.accentColor.opacity(0.12)).padding(-3)
            }
        }
        .overlay {
            if extras.selecting {
                Color.clear
                    .contentShape(Rectangle())
                    .onTapGesture { toggle() }
                    .accessibilityElement()
                    .accessibilityLabel(message.deleted ? String(localized: "Diese Nachricht wurde gelöscht.") : ChatText.plain(message.summaryText))
                    .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
                    .accessibilityIdentifier("message.selectable")
            }
        }
        .animation(.snappy(duration: 0.2), value: extras.selecting)
    }

    private func toggle() {
        if selected { extras.selection.subtract(ids) } else { extras.selection.formUnion(ids) }
    }
}

extension View {
    func messageSelection(_ message: ChatMessage, parts: [ChatMessage], extras: ChatExtras) -> some View {
        modifier(MessageSelectionRow(message: message, parts: parts, extras: extras))
    }
}

/// Leiste der Auswahl statt der Eingabe: oben „N ausgewählt“ und „Fertig“, darunter die Aktionen wie in der App.
struct MessageSelectionBar: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @Bindable var extras: ChatExtras
    /// Thread-Ansicht: dessen Wurzel – darin kein „Im Thread antworten“ (keine verschachtelten Threads).
    var thread: String?
    let reply: (ChatMessage) -> Void
    let edit: (ChatMessage) -> Void
    @State private var chats = ChatsModel.shared
    @State private var confirmDelete = false
    @State private var forwarding: ForwardBatch?
    @State private var threadsAllowed = false

    struct ForwardBatch: Identifiable {
        let id = UUID()
        let messages: [ChatMessage]
    }

    /// In der Reihenfolge des Chats (die hat der Verlauf schon).
    private var selected: [ChatMessage] { model.messages.filter { extras.selection.contains($0.id) } }
    private var canReply: Bool { model.groupComposerNotice(chat) == nil }
    /// Anpinnen wie im Menü einer Nachricht: nicht in Netz-Chats, in Gruppen nur mit Recht.
    private var canPin: Bool { !chat.isNetChat && (model.openGroup(chat) == nil || model.groups.mayPin) }

    var body: some View {
        let selected = selected
        let one = selected.count == 1 ? selected[0] : nil
        let starrable = selected.filter(SelectionRules.canStar)
        let allStarred = !starrable.isEmpty && starrable.allSatisfy { chats.starred.contains($0.id) }
        let copy = SelectionRules.copyText(selected)
        VStack(spacing: 6) {
            HStack {
                Text("\(extras.selection.count) ausgewählt").font(.subheadline.bold())
                    .accessibilityIdentifier("selection.count")
                Spacer()
                Button("Fertig") { done() }.accessibilityIdentifier("selection.done")
            }
            HStack(spacing: 0) {
                if let one, !one.deleted, one.kind != .system, canReply {
                    action("Antworten", "arrowshape.turn.up.left") { done(); reply(one) }
                }
                if let one, ChatTimelineList<EmptyView>.editable(one) {
                    action("Bearbeiten", "pencil") { done(); edit(one) }
                }
                if !starrable.isEmpty {
                    action(allStarred ? "Markierung entfernen" : "Markieren", allStarred ? "star.slash" : "star") {
                        let ids = starrable.map(\.id)
                        Task { await model.messenger?.setStarred(ids, in: chat, !allStarred) }
                        done()
                    }
                }
                if let copy {
                    action("Kopieren", "doc.on.doc") {
                        UIPasteboard.general.string = copy
                        done()
                    }
                }
                if !selected.isEmpty && selected.allSatisfy(SelectionRules.isForwardable) {
                    action("Weiterleiten", "arrowshape.turn.up.right") {
                        forwarding = ForwardBatch(messages: selected)
                    }
                }
                action("Löschen", "trash") { confirmDelete = true }
                    .accessibilityIdentifier("selection.delete")
                more(selected, one: one)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(.bar)
        .task(id: chat) { threadsAllowed = await model.messenger?.threadsAllowed(chat) ?? false }
        // Was nicht mehr da ist (auf einem anderen Gerät gelöscht …), fällt aus der Auswahl.
        .onChange(of: model.messages.map(\.id)) { _, ids in extras.selection.formIntersection(ids) }
        .confirmationDialog(selected.count == 1 ? String(localized: "Nachricht löschen?") : String(localized: "\(selected.count) Nachrichten löschen?"),
                            isPresented: $confirmDelete, titleVisibility: .visible) {
            let moderatable = Set(selected.filter { !$0.outgoing && model.mayModerateDelete($0) }.map(\.id))
            if SelectionRules.canDeleteForEveryone(selected, moderatable: moderatable) {
                Button("Für alle löschen", role: .destructive) { deleteForAll(selected, moderatable: moderatable) }
            }
            Button("Für mich löschen", role: .destructive) {
                let ids = selected.map(\.id)
                done()
                Task { await model.messenger?.deleteForMe(ids, in: chat) }
            }
            Button("Abbrechen", role: .cancel) {}
        }
        .sheet(item: $forwarding, onDismiss: done) { batch in
            ForwardTargetsSheet(messages: batch.messages)
        }
    }

    /// ⋮-Menü: Thread, Anpinnen, Teilen, Umfrage beenden, Info – nur, wenn etwas davon geht.
    @ViewBuilder
    private func more(_ selected: [ChatMessage], one: ChatMessage?) -> some View {
        let target = threadTarget(selected)
        let pinnable = one.map { canPin && !$0.deleted && $0.kind != .system } ?? false
        let shareable = !selected.isEmpty && selected.allSatisfy(ShareOut.canShare)
        let closable = one.map { !chat.isNetChat && $0.outgoing && $0.poll != nil && !$0.pollClosed && !$0.deleted } ?? false
        let info = one.map { $0.outgoing && !$0.deleted && $0.kind != .system } ?? false
        if target != nil || pinnable || shareable || closable || info {
            Menu {
                if let target {
                    Button {
                        done()
                        extras.thread = .init(id: target.root)
                    } label: {
                        Label(target.exists ? "Thread öffnen" : "Im Thread antworten", systemImage: "bubble.left.and.text.bubble.right")
                    }
                }
                if pinnable, let m = one {
                    if m.pinnedUntil > Store.now() {
                        Button { done(); Task { await model.pin(m, on: false) } } label: { Label("Lösen", systemImage: "pin.slash") }
                    } else {
                        Menu {
                            ForEach(PinMenu.days, id: \.days) { choice in
                                Button(choice.title) {
                                    done()
                                    Task { try? await model.messenger?.pin(m.id, in: m.chat, durationMs: choice.days * 86_400_000) }
                                }
                            }
                        } label: { Label("Anpinnen", systemImage: "pin") }
                    }
                }
                if shareable {
                    Button {
                        done()
                        Task { @MainActor in
                            try? await Task.sleep(nanoseconds: 350_000_000)
                            if await !ShareOut.share(selected) { ShareOutFailure.shared.show() }
                        }
                    } label: { Label("Teilen", systemImage: "square.and.arrow.up") }
                }
                if closable, let m = one {
                    Button { done(); Task { await model.closePoll(m) } } label: { Label("Umfrage beenden", systemImage: "checkmark.circle") }
                }
                if info, let m = one {
                    Button { done(); extras.info = m } label: { Label("Info", systemImage: "info.circle") }
                }
            } label: {
                Image(systemName: "ellipsis.circle").font(.title3).frame(maxWidth: .infinity, minHeight: 36)
            }
            .accessibilityLabel("Mehr")
            .accessibilityIdentifier("selection.more")
        }
    }

    /// Thread für genau eine Nachricht (ein Album zählt als eine), wo der Chat Threads kann; nicht im Thread selbst.
    private func threadTarget(_ selected: [ChatMessage]) -> (root: String, exists: Bool)? {
        guard thread == nil, threadsAllowed, let first = selected.first else { return nil }
        let item = AlbumLayout.parts(of: first, in: model.messages)
        guard Set(item.map(\.id)) == extras.selection else { return nil }
        if let existing = item.lazy.compactMap({ (m: ChatMessage) -> String? in
            (self.chats.threads[m.id]?.replies ?? 0) > 0 ? m.id : nil
        }).first {
            return (existing, true)
        }
        guard ThreadRules.canThread(first) else { return nil }
        let root = ThreadRules.rootFor(first)
        return (root, (chats.threads[root]?.replies ?? 0) > 0)
    }

    private func action(_ title: LocalizedStringKey, _ icon: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Image(systemName: icon).font(.title3).frame(maxWidth: .infinity, minHeight: 36)
        }
        .accessibilityLabel(Text(title))
    }

    private func deleteForAll(_ selected: [ChatMessage], moderatable: Set<String>) {
        let own = selected.filter(\.outgoing).map(\.id)
        let others = selected.filter { moderatable.contains($0.id) }
        done()
        Task {
            if !own.isEmpty { try? await model.messenger?.deleteForAll(own, in: chat) }
            for m in others { await model.moderateDelete(m) }
        }
    }

    private func done() { extras.selection = [] }
}

// ---------------------------------------------------------------- Weiterleiten und Teilen mehrerer

extension AppModel {
    /// Mehrere Nachrichten weiterleiten (Kern: Chats/Messenger+Selection.swift) – in der Reihenfolge des Chats, Alben bleiben Alben.
    func forwardAll(_ messages: [ChatMessage], to chats: [String]) async {
        guard let m = messenger else { return }
        do {
            if try await m.forward(messages, to: chats) > 0 {
                MediaModel.shared.error = String(localized: "Lässt sich nicht weiterleiten – ist die Datei schon geladen?")
            }
        } catch {
            MediaModel.shared.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
    }
}

extension ShareOut {
    /// Mehrere Nachrichten in einem Teilen-Menü (ShareOut.share(list) der App), in der Reihenfolge von [messages]; false, wenn eine davon jetzt nicht teilbar ist.
    @MainActor
    static func share(_ messages: [ChatMessage]) async -> Bool {
        guard let messenger = AppModel.shared.messenger else { return false }
        if messages.count == 1 { return await share(messages[0]) }
        // Jedes items(for:) räumt den Ordner des vorigen: Dateien gleich in einen eigenen Ordner je Teil holen.
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("share-out-all", isDirectory: true)
        try? FileManager.default.removeItem(at: base)
        var all = [Any]()
        for (i, m) in messages.enumerated() {
            guard let items = await items(for: m, messenger: messenger) else { return false }
            for item in items {
                guard let url = item as? URL else { all.append(item); continue }
                let dir = base.appendingPathComponent("\(i)", isDirectory: true)
                try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                let dest = dir.appendingPathComponent(url.lastPathComponent)
                guard (try? FileManager.default.moveItem(at: url, to: dest)) != nil else { return false }
                all.append(dest)
            }
        }
        return !all.isEmpty && present(all)
    }
}
