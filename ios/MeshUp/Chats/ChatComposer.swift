import MeshUpCore
import SwiftUI

/// Was gerade geschrieben wird – in Chat, Thread und Broadcast-Liste gleich: Text mit Erwähnungen, Antwort bzw. Bearbeitung,
/// Linkvorschau, offenes Emoji-Fach. Eigenes Objekt, damit ein getippter Buchstabe nur die Eingabe neu zeichnet, nicht den Verlauf.
@MainActor
@Observable
final class ComposerState {
    var text = "" {
        didSet { if text != oldValue { changed() } }
    }
    var replyTo: ChatMessage?
    private(set) var editing: ChatMessage?
    var focused = false {
        didSet { if focused { panel = false } }
    }
    /// Emoji-Fach statt der Tastatur.
    var panel = false
    let mentions = ComposerMentions()
    let link = DraftLinkPreview()
    @ObservationIgnored let handle = ComposerHandle()
    /// Entwurf, der beim Bearbeiten beiseite liegt.
    @ObservationIgnored private var aside: (text: String, mentions: [Mention])?
    @ObservationIgnored var onTyping: ((String) -> Void)?

    var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    /// Was als Entwurf zu merken ist – beim Bearbeiten der von vorher, nicht der Text der alten Nachricht.
    var draft: (text: String, mentions: [Mention]) { editing == nil ? (text, mentions.mentions) : aside ?? ("", []) }

    private func changed() {
        link.update(editing == nil ? text : "")
        if editing == nil { onTyping?(text) }
    }

    func set(_ text: String, mentions spans: [Mention] = []) {
        mentions.set(text, mentions: spans)
        self.text = text
    }

    func reply(to m: ChatMessage) {
        if editing != nil { cancelEditing() }
        withAnimation(.snappy(duration: 0.2)) { replyTo = m }
        focused = true
    }

    func edit(_ m: ChatMessage) {
        if editing == nil { aside = (text, mentions.mentions) }
        withAnimation(.snappy(duration: 0.2)) {
            editing = m
            replyTo = nil
        }
        set(m.text, mentions: m.mentions)
        focused = true
    }

    func cancelContext() {
        withAnimation(.snappy(duration: 0.2)) {
            replyTo = nil
            if editing != nil { cancelEditing() }
        }
    }

    private func cancelEditing() {
        editing = nil
        set(aside?.text ?? "", mentions: aside?.mentions ?? [])
        aside = nil
    }

    /// Fertiger Text samt Erwähnungen; das Feld ist danach leer (bzw. zeigt wieder den Entwurf von vor dem Bearbeiten).
    private func take() -> (text: String, mentions: [Mention])? {
        let out = mentions.finished(text, memo: ComposerMemo.current)
        guard !out.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return out
    }

    /// [thread]: Wurzel, wenn im Thread geschrieben wird.
    func send(thread: String? = nil) {
        guard let out = take() else { return }
        let model = AppModel.shared
        if let m = editing {
            cancelEditing()
            Task { await model.edit(m, text: out.text, mentions: out.mentions) }
            return
        }
        let preview = link.take(for: out.text)
        // Echte Antwort im Thread oder – ohne – der Rückfall auf die Wurzel für Geräte ohne Threads (replyFallback).
        let reply = replyTo?.id ?? thread
        set("")
        withAnimation(.snappy(duration: 0.2)) { replyTo = nil }
        Task { await model.send(out.text, replyTo: reply, thread: thread, mentions: out.mentions, link: preview) }
    }

    func schedule(at date: Date, thread: String? = nil) {
        guard editing == nil, let out = take() else { return }
        let reply = replyTo?.id
        _ = link.take(for: out.text)
        set("")
        replyTo = nil
        Task { await AppModel.shared.scheduleText(out.text, mentions: out.mentions, replyTo: reply, thread: thread, at: date) }
    }
}

/// Eingabe eines Chats: „+“, Kapsel mit Emoji-Fach, Textfeld und Kamera, rechts Senden bzw. Mikrofon. Antwort, Bearbeitung und
/// Linkvorschau stehen in der Kapsel (ChatInput.kt der App), die Flächen schweben über dem Verlauf.
struct ChatComposer: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @Bindable var state: ComposerState
    let abilities: ChatAbilities
    var thread: String?
    var placeholder = String(localized: "Nachricht")
    /// Kennung für UI-Tests: „<id>.input“, „<id>.send“.
    var id = "chat"
    /// In Gruppen, in denen man schreiben darf.
    var canMention = false
    @State private var showSchedule = false
    @State private var sent = 0

    private var recorder: VoiceRecorder { MediaModel.shared.recorder }

    var body: some View {
        VStack(spacing: 6) {
            MentionPicker(chat: chat, enabled: canMention && !recorder.active, state: state)
            GlassGroup {
                HStack(alignment: .bottom, spacing: 8) {
                    if recorder.active {
                        RecordingBar(abilities: abilities)
                    } else {
                        if abilities.attach && state.editing == nil {
                            AttachmentButton(chat: chat, abilities: abilities, state: state)
                        }
                        field
                    }
                    trailing
                }
            }
            .padding(.horizontal, 10)
            if state.panel { ComposerPanel(chat: chat, state: state, abilities: abilities) }
        }
        .padding(.vertical, 6)
        .sensoryFeedback(.impact(weight: .light), trigger: sent)
        .sheet(isPresented: $showSchedule) {
            ScheduleSheet(text: state.text) { state.schedule(at: $0, thread: thread) }
        }
    }

    private var onImage: ((Data, Bool) -> Void)? {
        guard abilities.visualMedia else { return nil }
        return { paste($0, gif: $1) }
    }

    private var field: some View {
        VStack(spacing: 0) {
            if let m = state.editing ?? state.replyTo {
                ComposerContext(message: m, editing: state.editing != nil) { state.cancelContext() }
            }
            if state.editing == nil, let s = state.link.state {
                DraftLinkPreviewCard(state: s) { state.link.dismiss() }
            }
            HStack(alignment: .bottom, spacing: 0) {
                Button {
                    if state.panel {
                        state.focused = true
                    } else {
                        state.focused = false
                        state.panel = true
                    }
                } label: {
                    Image(systemName: state.panel ? "keyboard" : "face.smiling")
                        .font(.system(size: 20))
                        .foregroundStyle(.secondary)
                        .frame(width: 40, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(state.panel ? "Tastatur" : "Emoji")
                .accessibilityIdentifier("chat.emoji")
                ComposerField(text: $state.text, focused: $state.focused, placeholder: placeholder, identifier: "\(id).input",
                              mentions: canMention ? state.mentions : nil, handle: state.handle, onImage: onImage, onSubmit: send)
                    .frame(minHeight: 44)
                if state.text.isEmpty && state.editing == nil && abilities.visualMedia {
                    ChatCameraButton(replyTo: $state.replyTo, videos: abilities.videos)
                }
            }
        }
        .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    @ViewBuilder
    private var trailing: some View {
        if state.isEmpty && state.editing == nil {
            if abilities.voice { VoiceRecordButton(replyTo: $state.replyTo) } else { sendButton }
        } else {
            sendButton
        }
    }

    private var sendButton: some View {
        Button(action: send) { RoundGlyph(symbol: state.editing != nil ? "checkmark" : "arrow.up", dimmed: state.isEmpty) }
            .buttonStyle(.plain)
            .disabled(state.isEmpty)
            .contextMenu {
                if state.editing == nil {
                    Button { showSchedule = true } label: { Label("Senden planen", systemImage: "clock") }
                }
            }
            .accessibilityLabel(state.editing != nil ? "Änderung speichern" : "Senden")
            .accessibilityIdentifier("\(id).send")
    }

    private func send() {
        sent += 1
        state.send(thread: thread)
    }

    /// Bild bzw. GIF aus Zwischenablage oder Tastatur: gleich senden, GIFs unverändert.
    private func paste(_ data: Data, gif: Bool) {
        let reply = state.replyTo?.id
        state.replyTo = nil
        // Als Pseudonym gibt es keine Dateien: dann das GIF als Foto.
        Task { await PastedImage.send(data, gif: gif && abilities.documents, replyTo: reply) }
    }
}

/// Runder Knopf in der Akzentfarbe neben dem Eingabefeld (Senden, Mikrofon).
struct RoundGlyph: View {
    let symbol: String
    var tint: Color?
    var dimmed = false

    var body: some View {
        let look = MeshTheme.chat
        Image(systemName: symbol)
            .font(.system(size: 18, weight: .semibold))
            .foregroundStyle(tint == nil ? look.onSendButton : .white)
            .contentTransition(.symbolEffect(.replace))
            .frame(width: 44, height: 44)
            .background(Circle().fill(tint ?? look.sendButton))
            .opacity(dimmed ? 0.45 : 1)
            .contentShape(Circle())
    }
}

/// „Antwort an …“ bzw. „Bearbeiten“ oben in der Kapsel, mit kleinem Bild wie im Zitat der Blase.
private struct ComposerContext: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let editing: Bool
    let close: () -> Void

    var body: some View {
        let look = MeshTheme.chat
        HStack(spacing: 10) {
            RoundedRectangle(cornerRadius: 1.5).fill(MeshTheme.accent).frame(width: 3, height: 32)
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.footnote.weight(.semibold)).foregroundStyle(MeshTheme.accent).lineLimit(1)
                Text(ChatText.plain(message.summaryText)).font(.footnote).foregroundStyle(look.metaIn).lineLimit(1)
            }
            Spacer(minLength: 4)
            if !editing { QuoteThumb(message: message) }
            Button(action: close) {
                Image(systemName: "xmark").font(.footnote.weight(.bold)).foregroundStyle(.secondary).frame(width: 36, height: 36).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Abbrechen")
        }
        .padding(.leading, 12)
        .padding(.trailing, 4)
        .padding(.vertical, 6)
        .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .padding([.horizontal, .top], 6)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("chat.context")
    }

    private var title: String {
        if editing { return String(localized: "Bearbeiten") }
        let key = message.outgoing ? model.myKey : message.sender ?? message.chat
        return model.name(of: key)
    }
}

/// Vorschläge nach „@“ über der Eingabe (Chats/ComposerMentions.swift).
private struct MentionPicker: View {
    let chat: String
    let enabled: Bool
    @Bindable var state: ComposerState

    private struct LoadKey: Equatable {
        var chat: String
        var enabled: Bool
        var asking: Bool
    }

    var body: some View {
        let items = state.mentions.suggestions(state.text)
        VStack(spacing: 0) {
            if !items.isEmpty {
                MentionSuggestionList(items: items) { s in
                    if let text = state.mentions.pick(s, in: state.text) { state.text = text }
                }
                .padding(.horizontal, 10)
            }
        }
        .onChange(of: enabled, initial: true) { _, on in state.mentions.enabled = on }
        // Beim Öffnen und bei jeder neuen Suche nach „@“ laden (Mitglieder und Namen ändern sich).
        .task(id: LoadKey(chat: chat, enabled: enabled, asking: state.mentions.query(state.text) != nil)) {
            await state.mentions.load(chat: chat, enabled: enabled)
        }
    }
}

/// Emoji- und Sticker-Fach an Stelle der Tastatur (EmojiPanel.kt, StickerPanel.kt der App).
private struct ComposerPanel: View {
    let chat: String
    @Bindable var state: ComposerState
    let abilities: ChatAbilities
    @State private var stickers = false
    @State private var searching = false

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                if abilities.stickers {
                    Picker("Fach", selection: $stickers) {
                        Text("Emoji").tag(false)
                        Text("Sticker").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .frame(maxWidth: 220)
                    .accessibilityIdentifier("chat.panel")
                }
                Spacer()
                if !stickers {
                    Button { state.handle.view?.eraseBackward() } label: {
                        Image(systemName: "delete.left").font(.system(size: 18)).frame(width: 44, height: 36).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .buttonRepeatBehavior(.enabled)
                    .accessibilityLabel("Löschen")
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            if stickers && abilities.stickers {
                StickerPanel(chat: chat, replyTo: $state.replyTo, embedded: true)
            } else {
                EmojiCatalogView(onSearch: { searching = $0 }) { state.handle.view?.insert($0) }
            }
        }
        // Beim Suchen steht die Tastatur darunter: dann nur so hoch, dass der Verlauf noch Platz hat.
        .frame(height: searching ? 190 : min(380, max(280, UIScreen.main.bounds.height * 0.38)))
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

/// Hinweis statt der Eingabe (blockiert, nicht mehr Mitglied, nur Admins …); mit [action] antippbar.
struct ComposerNotice: View {
    let text: String
    var symbol: String?
    var action: (() -> Void)?

    var body: some View {
        Button { action?() } label: {
            HStack(spacing: 8) {
                if let symbol { Image(systemName: symbol) }
                Text(text).multilineTextAlignment(.center)
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity)
            .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous), interactive: action != nil)
        }
        .buttonStyle(.plain)
        .disabled(action == nil)
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .accessibilityIdentifier("chat.notice")
    }
}

extension View {
    /// Hinweise am oberen Rand, unter denen der Verlauf durchläuft.
    @ViewBuilder
    func topBar(@ViewBuilder _ content: () -> some View) -> some View {
        if #available(iOS 26.0, *) {
            safeAreaBar(edge: .top, spacing: 0, content: content)
        } else {
            safeAreaInset(edge: .top, spacing: 0, content: content)
        }
    }

    /// Leiste am unteren Rand, unter der der Verlauf durchläuft: ab iOS 26 mit dem weichen Rand des Systems, davor auf Material.
    @ViewBuilder
    func bottomBar(@ViewBuilder _ content: () -> some View) -> some View {
        if #available(iOS 26.0, *) {
            safeAreaBar(edge: .bottom, spacing: 0, content: content)
        } else {
            safeAreaInset(edge: .bottom, spacing: 0) { content().background(.bar) }
        }
    }
}
