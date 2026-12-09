import Foundation

/// Funkgerät in Gruppen (RadioManager.kt: available, targetsOf, chatFor): Live geht der Ton an bis zu 16 erreichbare Mitglieder
/// (ohne anonyme), TALK und END tragen die Gruppe. Danach geht die Aufnahme als Gruppen-Sprachnachricht mit Funk-Kennzeichen
/// und der ID aus TALK an alle Mitglieder – wer live zugehört hat, bekommt sie still und als gehört.
extension Messenger {
    /// Funkgerät in diesem Chat möglich? Eingeschaltet; Einzelchat mit einem nicht blockierten Kontakt bzw. eine Gruppe, in der
    /// ich Mitglied bin. Netz-Chats nie.
    func radioAvailable(_ chat: String) -> Bool {
        guard radioEnabled(), !chat.isNetChat, chat != myKey else { return false }
        if chat.isMeshKey {
            guard let c = store.contact(chat) else { return false }
            return !c.blocked
        }
        return store.group(chat).map { $0.active && !$0.placeholder } ?? false
    }

    /// Für die Oberfläche: Knopf im Chat zeigen?
    public func radioAvailableIn(_ chat: String) -> Bool { radioAvailable(chat) }

    /// Wer in der Gruppe [chat] live zuhören darf: Mitglieder ohne mich und ohne anonyme.
    func radioMembers(_ chat: String) -> [String] {
        callGroup(chat)?.callable ?? []
    }

    /// Chat, zu dem ein Funk-Signal von [peer] gehört – nur von Mitgliedern (nicht anonym) bzw. dem Gegenüber eines Einzelchats.
    func radioChat(_ peer: String, groupId: String?) -> String? {
        guard let groupId else { return radioAvailable(peer) ? peer : nil }
        guard radioAvailable(groupId), radioMembers(groupId).contains(peer) else { return nil }
        return groupId
    }

    /// Name eines Sprechers – in Gruppen auch ohne Kontakt (Name aus der Mitgliederliste).
    func radioSpeakerName(_ peer: String, chat: String) -> String {
        if chat != peer, let name = callGroup(chat)?.names[peer] { return name }
        return callName(peer)
    }

    /// Aufnahme eines Funkspruchs in einer Gruppe als Sprachnachricht im Umschlag (passt immer: höchstens 65 s bei 16 kbit/s).
    func sendGroupRadioRecording(_ r: VoiceAudio.Recording, to chat: String, messageId: String) async {
        guard r.ogg.count <= VoiceAudio.maxInlineBytes, mayPostInGroup(chat) else { return }
        let duration = min(r.durationMs, VoiceAudio.maxDurationMs)
        let wave = Data(r.waveform.prefix(VoiceWaveform.bars))
        let now = Store.now()
        let ttl = store.chatSettings(chat).disappearingMs
        var payload = MessagePayload(id: messageId, sentAt: now, text: nil, replyTo: nil, expiresInMs: ttl)
        payload.audio = r.ogg
        payload.audioDurationMs = duration
        payload.waveform = wave
        payload.radio = true
        guard Messenger.fitsEnvelope(.message(payload)) else { return }
        var media = MessageMedia()
        media.voice = .init(durationMs: duration, waveform: wave, radio: true)
        guard store.insert(ChatMessage(id: messageId, chat: chat, outgoing: true, kind: .text, text: "", sentAt: now, receivedAt: now, status: .pending,
                                       read: true, replyTo: nil, expiresAt: ttl > 0 ? now + ttl : 0, edited: false, deleted: false)) else { return }
        store.setAttachment(chat: chat, id: messageId, kind: "audio", r.ogg)
        store.setMedia(chat: chat, id: messageId, media)
        emit(.changed(chat: chat))
        try? await sendGroupMessage(payload, draft: OutgoingMessage(text: ""), chat: chat)
    }

    /// Gruppennachricht mit Sprachnachricht im Umschlag: War sie ein hier live gehörter Funkspruch?
    func groupVoiceHeardLive(_ m: MessagePayload) -> Bool {
        m.radio && m.audio != nil && callRuntime.radio.heardLive(m.id)
    }

    /// Sprachnachricht im Umschlag einer Gruppennachricht übernehmen (Funkspruch bzw. Sprachnachricht anderer Geräte) – live
    /// gehört gleich als angehört. Liefert die Vorschau für die Benachrichtigung (nil = keine Sprachnachricht).
    @discardableResult
    func applyGroupVoice(_ groupId: String, _ id: String, _ m: MessagePayload, heard: Bool) async -> String? {
        guard let audio = m.audio, audio.count <= VoiceAudio.maxInlineBytes, m.file == nil, m.viewOnce == nil else { return nil }
        let wave = m.waveform.map { Data($0.prefix(128)) } ?? Data()
        var media = MessageMedia()
        media.voice = .init(durationMs: min(max(0, m.audioDurationMs), Int(VoiceAudio.maxDurationMs)), waveform: wave, radio: m.radio)
        if heard { media.opened = true }
        store.setAttachment(chat: groupId, id: id, kind: "audio", audio)
        store.setMedia(chat: groupId, id: id, media)
        if VoiceWaveform.needsAnalysis(wave) { await analyzeVoice(chat: groupId, id: id, ogg: audio) }
        return media.preview(text: m.text ?? "", outgoing: false)
    }
}
