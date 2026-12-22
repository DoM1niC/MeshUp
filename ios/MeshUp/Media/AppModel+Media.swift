import CoreLocation
import Foundation
import MeshUpCore
import UIKit

/// Medien senden und lesen – die Oberfläche ruft das AppModel, das den Kern fragt. Fehler landen in [MediaModel.error].
extension AppModel {
    /// Nach dem Start: Live-Standorte, die noch laufen, weiter senden.
    func startMedia() async {
        guard let m = messenger else { return }
        let active = await m.activeLiveLocations()
        if !active.isEmpty { MediaModel.shared.live.resume(model: self) }
        #if DEBUG
        PlaybackTestHooks.start(m)
        StickerTestHooks.start(m)
        #endif
    }

    private func run(_ what: String, _ body: @escaping (Messenger, String) async throws -> Void) async {
        guard let m = messenger, let chat = openChat else { return }
        do {
            try await inOpenThread(chat) { try await body(m, chat) }
        } catch {
            MediaModel.shared.error = (error as? LocalizedError)?.errorDescription ?? "\(what): \(error.localizedDescription)"
        }
    }

    /// Im offenen Thread (Chats/ThreadChatView.swift) landen Medien dort – wie die App mit threadRoot (Messenger.outgoingThread).
    @discardableResult
    func inOpenThread<T>(_ chat: String, _ body: () async throws -> T) async rethrows -> T {
        let thread = ChatsModel.shared.openThread.map { Messenger.OutgoingThread(chat: chat, root: $0) }
        return try await Messenger.$outgoingThread.withValue(thread) { try await body() }
    }

    // ---------------------------------------------------------------- Sprachnachrichten

    func sendVoice(_ recording: VoiceAudio.Recording, replyTo: String?, viewOnce: Bool = false) async {
        await run(String(localized: "Sprachnachricht")) { m, chat in _ = try await m.sendVoice(recording, to: chat, replyTo: replyTo, viewOnce: viewOnce) }
    }

    func sendRecording(_ recording: Bool) async {
        guard let m = messenger, let chat = openChat else { return }
        await m.sendRecording(to: chat, recording: recording)
    }

    func isRecording(_ chat: String) async -> Bool { await messenger?.isRecording(chat) ?? false }

    func voiceAudio(_ message: ChatMessage) async -> Data? { await messenger?.voiceAudio(of: message) }

    func markPlayed(_ message: ChatMessage) async { await messenger?.markPlayed(message) }

    // ---------------------------------------------------------------- Fotos, Videos, Dateien, Alben

    /// Fotos und Videos aus der Mediathek: eins = gewöhnliche Nachricht, mehrere = Album. Die Bildunterschrift geht an den ersten Teil.
    func sendAlbum(_ items: [AlbumItem], replyTo: String?, mentions: [[Mention]] = []) async {
        await run(String(localized: "Album")) { m, chat in _ = try await m.sendAlbum(items, to: chat, replyTo: replyTo, mentions: mentions) }
    }

    func sendFile(_ draft: FileDraft, replyTo: String?, viewOnce: Bool = false) async {
        await run(String(localized: "Datei")) { m, chat in _ = try await m.sendFile(draft, to: chat, replyTo: replyTo, viewOnce: viewOnce) }
    }

    func sendViewOncePhoto(_ photo: PhotoQuality.Encoded) async {
        await run(String(localized: "Foto")) { m, chat in _ = try await m.sendViewOncePhoto(jpeg: photo.jpeg, width: photo.width, height: photo.height, to: chat) }
    }

    func fileURL(_ message: ChatMessage) async -> URL? { await messenger?.fileURL(of: message) }
    func fileProgress(_ message: ChatMessage) async -> FileProgress? { await messenger?.fileProgress(of: message) }
    /// Video bzw. Musik zum Abspielen, während sie noch lädt (Media/FileStream.swift im Kern).
    func mediaStream(_ message: ChatMessage) async -> FileStream? { await messenger?.mediaStream(of: message) }
    func startDownload(_ message: ChatMessage) async { await messenger?.startDownload(of: message) }
    func pauseDownload(_ message: ChatMessage) async { await messenger?.pauseDownload(of: message) }
    func thumbnail(_ message: ChatMessage) async -> Data? { await messenger?.thumbnail(of: message) }
    func viewOnceContent(_ message: ChatMessage) async -> Data? { await messenger?.viewOnceContent(of: message) }
    func consumeViewOnce(_ message: ChatMessage) async { await messenger?.consumeViewOnce(message) }
    func stickerPack(_ message: ChatMessage) async -> StickerPackFile? { await messenger?.stickerPack(of: message) }

    /// Weiterleiten mit Medien (Datei mit demselben Manifest, Ton, Karte, Standort); reiner Text wie bisher.
    func forwardWithMedia(_ message: ChatMessage, to chats: [String]) async {
        guard let m = messenger else { return }
        if message.media == nil && !message.hasImage {
            await forward(message, to: chats)
            return
        }
        for chat in chats {
            do {
                if try await m.forwardMedia(message, to: chat) == nil {
                    MediaModel.shared.error = String(localized: "Lässt sich nicht weiterleiten – ist die Datei schon geladen?")
                    return
                }
            } catch {
                MediaModel.shared.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
                return
            }
        }
    }

    // ---------------------------------------------------------------- Karten

    func sendContacts(vcard: String) async {
        await run(String(localized: "Kontakt")) { m, chat in _ = try await m.sendContacts(vcard: vcard, to: chat) }
    }

    func sendEvent(_ event: Cards.Event) async {
        await run(String(localized: "Termin")) { m, chat in _ = try await m.sendEvent(event, to: chat) }
    }

    // ---------------------------------------------------------------- Standort

    func sendLocation(_ location: CLLocation, liveForMs: Int64 = 0, requestId: String? = nil, in chatOverride: String? = nil) async {
        guard let m = messenger, let chat = chatOverride ?? openChat else { return }
        do {
            // Aus der Eingabe im offenen Thread: dorthin; die Antwort auf eine Bitte um den Standort nie.
            let thread = chatOverride == nil ? ChatsModel.shared.openThread.map { Messenger.OutgoingThread(chat: chat, root: $0) } : nil
            _ = try await Messenger.$outgoingThread.withValue(thread) {
                try await m.sendLocation(lat: location.coordinate.latitude, lon: location.coordinate.longitude,
                                         accuracy: Float(max(0, location.horizontalAccuracy)), to: chat, liveForMs: liveForMs, requestId: requestId)
            }
            if liveForMs > 0 { MediaModel.shared.live.resume(model: self) }
        } catch {
            MediaModel.shared.error = error.localizedDescription
        }
    }

    func activeLiveLocations() async -> [(chat: String, messageId: String, until: Int64)] { await messenger?.activeLiveLocations() ?? [] }

    func updateLiveLocation(_ messageId: String, chat: String, _ location: CLLocation) async {
        await messenger?.updateLiveLocation(messageId, in: chat, lat: location.coordinate.latitude, lon: location.coordinate.longitude,
                                            accuracy: Float(max(0, location.horizontalAccuracy)))
    }

    func stopLiveLocation(_ message: ChatMessage) async {
        await messenger?.stopLiveLocation(message.id, in: message.chat)
    }

    func requestLiveLocation() async {
        await run(String(localized: "Anfrage")) { m, chat in _ = try await m.requestLiveLocation(in: chat) }
    }

    func declineLocationRequest(_ message: ChatMessage) async {
        await messenger?.declineLocationRequest(message.id, in: message.chat)
    }
}
