import MeshUpCore
import SwiftUI
import UIKit

/// Linkvorschau schon beim Schreiben (ChatViewModel.updatePreview und DraftLinkPreview der App): Steht ein Link im Eingabefeld,
/// lädt sie nach 600 ms und erscheint über dem Feld; × verwirft sie – für diesen Link lädt sie dann nicht erneut, und die
/// Nachricht geht ohne Vorschau hinaus. Erfolge bleiben im Speicher, solange der Chat offen ist.
@MainActor
@Observable
final class DraftLinkPreview {
    struct State: Equatable {
        var url: String
        var loading: Bool
        var preview: LinkPreview?
    }

    /// Was beim Senden mitgeht.
    enum Choice {
        /// Vorschau fertig.
        case ready(LinkPreview)
        /// Weggeklickt bzw. kein Link: ohne Vorschau.
        case none
        /// Lädt noch bzw. ging schief: beim Senden holen (wie bisher, höchstens ein paar Sekunden).
        case fetch
    }

    private(set) var state: State?
    @ObservationIgnored private var dismissed: String?
    @ObservationIgnored private var cache = [String: LinkPreview]()
    @ObservationIgnored private var task: Task<Void, Never>?

    private static var enabled: Bool { UserDefaults.standard.object(forKey: "linkPreviews") as? Bool ?? true }

    /// Eingabe geändert: Vorschau zum ersten Link.
    func update(_ text: String) {
        guard Self.enabled, let url = LinkPreviews.firstURL(in: text)?.absoluteString, url != dismissed else {
            task?.cancel()
            if state != nil { state = nil }
            return
        }
        if state?.url == url { return }
        task?.cancel()
        if let cached = cache[url] {
            state = State(url: url, loading: false, preview: cached)
            return
        }
        state = State(url: url, loading: true, preview: nil)
        task = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(600))
            guard !Task.isCancelled else { return }
            let result = await LinkPreviews.fetch(for: url)
            guard !Task.isCancelled, let self else { return }
            // Nur Erfolge merken – nach einem Netzfehler darf derselbe Link es erneut versuchen.
            if let result { self.cache[url] = result }
            self.state = result.map { State(url: url, loading: false, preview: $0) }
        }
    }

    /// × : für diesen Link nicht erneut laden.
    func dismiss() {
        dismissed = state?.url
        task?.cancel()
        state = nil
    }

    /// Beim Senden von [text]: was mitgeht; danach ist die Vorschau weg.
    func take(for text: String) -> Choice {
        let url = LinkPreviews.firstURL(in: text)?.absoluteString
        let choice: Choice
        if url == nil || !Self.enabled || url == dismissed {
            choice = .none
        } else if let s = state, s.url == url, let p = s.preview {
            choice = .ready(p)
        } else {
            choice = .fetch
        }
        task?.cancel()
        state = nil
        dismissed = nil
        return choice
    }
}

/// Karte über dem Eingabefeld: Bild (bzw. Ladeanzeige, Link-Symbol), Titel, Beschreibung, Seite, ×.
struct DraftLinkPreviewCard: View {
    let state: DraftLinkPreview.State
    let close: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            ZStack {
                Color(.tertiarySystemFill)
                if let data = state.preview?.image, let image = UIImage(data: data) {
                    Image(uiImage: image).resizable().scaledToFill()
                } else if state.loading {
                    ProgressView()
                } else {
                    Image(systemName: "link").foregroundStyle(.secondary)
                }
            }
            .frame(width: 64, height: 64)
            .clipped()
            VStack(alignment: .leading, spacing: 2) {
                Text(state.preview?.title ?? (state.loading ? String(localized: "Vorschau wird geladen …") : state.url))
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                if let d = state.preview?.description, !d.isEmpty {
                    Text(d).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                }
                Text(URL(string: state.url)?.host() ?? state.url).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            .padding(.horizontal, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: close) {
                Image(systemName: "xmark").font(.footnote.weight(.semibold)).foregroundStyle(.secondary).padding(12)
            }
            .accessibilityLabel("Vorschau entfernen")
            .accessibilityIdentifier("chat.linkPreview.remove")
        }
        .background(Color(.secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 20))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("chat.linkPreview")
        .padding(.horizontal, 10)
        .padding(.top, 6)
    }
}

/// Über dem Eingabefeld: Vorschläge nach „@“ (Gruppen) und die Linkvorschau des Entwurfs.
struct ComposerAccessories: View {
    let chat: String
    /// Erwähnen erlaubt (Gruppe, in der man schreiben darf, keine Aufnahme).
    let canMention: Bool
    let mentions: ComposerMentions
    let link: DraftLinkPreview
    @Binding var draft: String

    private struct LoadKey: Equatable {
        var chat: String
        var enabled: Bool
        var asking: Bool
    }

    var body: some View {
        let items = mentions.suggestions(draft)
        VStack(spacing: 0) {
            if !items.isEmpty {
                MentionSuggestionList(items: items) { s in
                    if let text = mentions.pick(s, in: draft) { draft = text }
                }
                .padding(.horizontal, 10)
                .padding(.bottom, 4)
            } else if let s = link.state {
                DraftLinkPreviewCard(state: s) { link.dismiss() }
            }
        }
        .onChange(of: canMention, initial: true) { _, on in mentions.enabled = on }
        // Beim Öffnen und bei jeder neuen Suche nach „@“ laden (Mitglieder und Namen ändern sich).
        .task(id: LoadKey(chat: chat, enabled: canMention, asking: mentions.query(draft) != nil)) {
            await mentions.load(chat: chat, enabled: canMention)
        }
    }
}
