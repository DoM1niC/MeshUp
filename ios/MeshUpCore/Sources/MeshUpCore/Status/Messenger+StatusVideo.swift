import Foundation

/// Videostatus wie StoryRepository.postVideo/receive der App: Die Datei geht P2P über die Dateiübertragung (FileTransfers),
/// der Status trägt nur ihr Manifest (FileOffer) samt Vorschaubild. Empfangene bis 30 MB lädt der Client gleich (über Mobilfunk nur,
/// wenn Videos dort erlaubt sind), andere erst beim Ansehen ([storyVideoStream]).
extension StoryDraft {
    /// Fertig umgewandeltes Video (höchstens [StoryRules.maxVideoMs]) mit Vorschaubild und Maßen.
    public static func video(_ url: URL, mime: String = "video/mp4", width: Int, height: Int, durationMs: Int, thumbnail: Data?,
                             caption: String?) -> StoryDraft {
        var d = StoryDraft(kind: StoryKind.video, text: caption)
        d.video = url
        d.videoMime = mime
        d.width = width
        d.height = height
        d.durationMs = durationMs
        d.thumbnail = thumbnail
        return d
    }
}

extension Messenger {
    /// Eigenes Video vorbereiten und anmelden (ab jetzt liefern wir es); setzt Manifest, Maße und Länge am Status. Liefert das
    /// Vorschaubild, das wie beim Empfänger als Bild des Status liegt.
    func attachStoryVideo(_ draft: StoryDraft, to s: inout Story) async throws -> Data? {
        guard let url = draft.video else { throw ProtocolError("Kein Video") }
        let files = self.files
        let name = "status.\(url.pathExtension.isEmpty ? "mp4" : url.pathExtension.lowercased())"
        let mime = draft.videoMime
        let prepared = try await Task.detached { try files.prepareOutgoing(source: url, name: name, mime: mime) }.value
        var offer = prepared.offer
        offer.thumbnail = draft.thumbnail.flatMap { $0.count <= StoryRules.maxThumbnail ? $0 : nil }
        offer.width = max(0, draft.width)
        offer.height = max(0, draft.height)
        offer.durationMs = max(0, draft.durationMs)
        var w = CBORWriter()
        offer.write(&w)
        s.file = try StoryFile(encoded: w.data)
        s.width = offer.width
        s.height = offer.height
        s.durationMs = offer.durationMs
        await files.registerOwn(prepared.row, chat: "", messageId: StoryRules.envelopeTag(s.id))
        return offer.thumbnail
    }

    /// Manifest eines empfangenen Videostatus bei der Dateiübertragung anmelden (registerIncoming). Aus einem Netz ([netChat] =
    /// sein Status-Chat) Videos erst auf Antippen: Das Gateway holt das Video dann bei der Bridge, oft ohne Prüfsummen.
    func registerStoryVideo(_ file: StoryFile, author: String, id: String, netChat: String? = nil) {
        guard let o = try? KotlinxObject(file.raw, context: "story.file"), let offer = try? FileOffer(o) else { return }
        let files = self.files
        // Aus einem Netz nur große Fotos, wenn „Medien sofort laden“ an ist.
        let auto = offer.size <= StoryRules.autoDownloadBytes && (netChat == nil || (netMediaAuto && offer.mime.hasPrefix("image/")))
        Task {
            _ = await files.registerIncoming(offer, chat: netChat ?? author, messageId: StoryRules.envelopeTag(id), autoDownload: auto,
                                             verifyByKey: netChat != nil)
            await self.refreshWanted()
        }
    }

    /// Lokale Datei eines Videostatus, sobald sie ganz da ist (eigene sofort).
    public func storyVideoURL(_ id: String) async -> URL? {
        guard let f = store.story(id)?.file else { return nil }
        return await files.localURL(f.fileId.hex)
    }

    public func storyVideoProgress(_ id: String) async -> FileProgress? {
        guard let f = store.story(id)?.file else { return nil }
        return await files.progress(f.fileId.hex)
    }

    /// Datei eines Status jetzt laden – etwa ein Video „auf Abruf“ aus einem Netz, das gespeichert oder weitergeleitet werden soll.
    public func loadStoryFile(_ id: String) async {
        guard let f = store.story(id)?.file else { return }
        await files.startDownload(f.fileId.hex)
    }

    /// Verfasser, deren Status in die Liste gehören (StoryLists.visibleAuthor): gespeicherte Kontakte und Kontakte in anderen Netzen.
    public func visibleStoryAuthors() -> Set<String> {
        let saved = Set(store.contacts().filter { $0.saved && !$0.blocked }.map(\.key))
        return Set(store.stories().map(\.author).filter { saved.contains($0) || $0.isNetChat })
    }
}
