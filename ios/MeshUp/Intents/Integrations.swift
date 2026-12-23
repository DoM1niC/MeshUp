import Foundation
import MeshUpCore
import Observation
import UIKit
import WidgetKit

/// Was die App außerhalb ihrer selbst zeigt (widget/WidgetSource.kt, share/ConversationShortcuts.kt): Schnappschuss für die
/// Widgets und Vorschläge für Teilen-Menü und Siri. Beobachtet Chatliste, Status und Profilbilder der Oberfläche und schreibt
/// höchstens alle 1,5 s neu – Widgets laden nur, wenn sich der Inhalt wirklich geändert hat.
@MainActor
final class Integrations {
    static let shared = Integrations()

    private var started = false
    private var pending: Task<Void, Never>?
    private var last: WidgetSnapshot?

    /// Wie WidgetSource.DEBOUNCE_MS der App.
    static let debounce: UInt64 = 1_500_000_000

    /// „Vorschau in Widgets anzeigen“ (widget_previews der App, Standard an) – mit App-Sperre nie.
    static var previewsSetting: Bool {
        get { AppGroup.defaults.object(forKey: WidgetSnapshot.settingPreviews) as? Bool ?? true }
        set { AppGroup.defaults.set(newValue, forKey: WidgetSnapshot.settingPreviews) }
    }

    func start() {
        guard !started else { return }
        started = true
        observe()
        schedule(after: 0)
    }

    /// Sofort neu schreiben (Einstellung geändert, App geht in den Hintergrund).
    func refreshNow() {
        schedule(after: 0)
    }

    private func observe() {
        withObservationTracking {
            _ = AppModel.shared.chats
            _ = AppModel.shared.lockSetting
            _ = AccountModel.shared.locked
            _ = StatusModel.shared.stories
            _ = ProfileModel.shared.avatars
            _ = NetworksModel.shared.chats
            _ = AccountModel.shared.locked
            _ = MediaModel.shared.quality
        } onChange: {
            Task { @MainActor in
                Integrations.shared.schedule(after: Integrations.debounce)
                Integrations.shared.observe()
            }
        }
    }

    private func schedule(after delay: UInt64) {
        pending?.cancel()
        pending = Task {
            if delay > 0 { try? await Task.sleep(nanoseconds: delay) }
            guard !Task.isCancelled else { return }
            await self.publish()
        }
    }

    private func publish() async {
        guard let m = AppModel.shared.messenger else { return }
        // Qualität für Fotos und Videos auch für die Teilen-Erweiterung (deren Auswahl startet damit).
        AppGroup.defaults.set(MediaModel.shared.quality.rawValue, forKey: Integrations.mediaQualityKey)
        let eligible = AppModel.shared.chats.filter(Integrations.eligible)
        await writeSnapshot(eligible, store: m.store)
        ConversationDonations.shared.update(eligible, store: m.store)
        QuickActions.update(eligible)
    }

    /// Schlüssel der Fotoqualität in den gemeinsamen Einstellungen (ShareExtension/ShareViewController.swift).
    static let mediaQualityKey = "mediaQuality"

    /// Chats, die außerhalb der App erscheinen dürfen (ShortcutPicks.eligible): keine blockierten Kontakte, keine gesperrten Chats
    /// (Account/AccountModel.swift), keine verlassenen und keine anonymen Gruppen (Pseudonym-Chats) – auch keine verlassenen bzw.
    /// beendeten Netz-Chats (Share/ChatTargets.swift).
    static func eligible(_ c: ChatSummary) -> Bool {
        ChatTargets.eligible(c, locked: AccountModel.shared.locked,
                             inactiveNet: c.id.isNetChat && NetworksModel.shared.chats[c.id]?.active == false ? [c.id] : [], allowAnonymous: false)
    }

    // ---------------------------------------------------------------- Widgets

    private func writeSnapshot(_ chats: [ChatSummary], store: Store) async {
        let show = Integrations.previewsSetting && !AppModel.shared.lockSetting
        var out = [WidgetSnapshot.Chat]()
        for (i, c) in chats.prefix(WidgetSnapshot.maxChats).enumerated() {
            let key = c.contact.key
            var item = WidgetSnapshot.Chat(id: key, title: c.group?.name ?? c.contact.displayName, group: c.group != nil,
                                           time: c.last?.receivedAt ?? 0, unread: c.unread, pinned: c.settings.pinned)
            if c.group == nil {
                let ring = StatusModel.shared.ring(for: key)
                item.ring = ring == .none ? 0 : ring.unseen ? 1 : 2
            }
            if show { item.preview = Integrations.preview(c) }
            // Netz-Chats: „über WhatsApp“ neben dem Namen, Gruppen des Netzes wie Gruppen.
            if key.isNetChat {
                item.network = NetworksModel.shared.badge(for: key)
                item.group = NetworksModel.shared.chats[key]?.isDirect == false
            }
            if i < WidgetSnapshot.maxAvatars, let source = c.group != nil ? store.groupImages(key).avatar : store.avatar(of: key) {
                let name = WidgetSnapshot.avatarName(for: source)
                if WidgetSnapshot.hasAvatar(name) {
                    item.avatar = name
                } else if let small = await Task.detached(operation: { Integrations.thumbnail(source, side: WidgetSnapshot.avatarSide) }).value,
                          WidgetSnapshot.storeAvatar(small, as: name) {
                    item.avatar = name
                }
            }
            out.append(item)
        }
        let snapshot = WidgetSnapshot(chats: out, unreadChats: chats.filter { $0.unread > 0 }.count, showPreviews: show)
        if let last, last.sameContent(as: snapshot) { return }
        if last == nil, let stored = WidgetSnapshot.load(), stored.sameContent(as: snapshot) {
            last = stored
            return
        }
        do {
            try snapshot.save()
            let titlesChanged = last.map { $0.chats.map(\.title) != snapshot.chats.map(\.title) } ?? true
            last = snapshot
            WidgetCenter.shared.reloadAllTimelines()
            // Siri und Kurzbefehle kennen die Chats aus dem Schnappschuss (ChatEntityQuery).
            if titlesChanged { MeshUpShortcuts.updateAppShortcutParameters() }
        } catch {
            // Ohne App Group (Simulator ohne Team) bleiben die Widgets eben leer.
        }
    }

    /// Text der letzten Nachricht wie in der Chatliste, eigene mit „Du:“ (WidgetTexts.preview), Entwurf mit „Entwurf:“.
    static func preview(_ c: ChatSummary) -> String {
        if !c.settings.draft.isEmpty { return String(localized: "Entwurf: \(c.settings.draft)") }
        guard let last = c.last else { return "" }
        var text = GroupNoteText.preview(c, last)
        // Gruppen, auch die eines Netzes, haben ihr „Du:“ schon.
        if c.group == nil, NetworksModel.shared.chats[c.id]?.isDirect != false, last.outgoing, last.kind != .system { text = String(localized: "Du: \(text)") }
        return String(text.replacingOccurrences(of: "\n", with: " ").prefix(120))
    }

    /// Quadratisch beschnitten, [side] Pixel, JPEG.
    nonisolated static func thumbnail(_ data: Data, side: Int) -> Data? {
        guard let image = UIImage(data: data), image.size.width > 0, image.size.height > 0 else { return nil }
        let size = CGSize(width: side, height: side)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let scaled = UIGraphicsImageRenderer(size: size, format: format).image { _ in
            let s = max(size.width / image.size.width, size.height / image.size.height)
            let w = image.size.width * s
            let h = image.size.height * s
            image.draw(in: CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h))
        }
        return scaled.jpegData(compressionQuality: 0.8)
    }
}
