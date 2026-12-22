import Foundation

/// Einladungen zu MeshUp-Communitys auf allen eigenen Geräten (CommunityInvites.ownSent/onAnswer mit own der App): Die
/// Einladung geht ohne Geheimnis und Stand als Own mit dem Eingeladenen als Chat an die anderen eigenen Geräte („Eingeladen“
/// auch dort, und dort darf der Eingeladene ebenso aufgenommen werden); Annehmen, Ablehnen und Zurückziehen als
/// `community-invite-answer` mit der Community als Chat. Übernommen wird still, nur mit dem Konto.
extension Messenger {
    // ---------------------------------------------------------------- Senden

    /// Eigene Einladung [m] an [key] an die anderen eigenen Geräte – ohne Geheimnis und Stand (CommunityInvites.send).
    func syncOwnCommunityInvite(to key: String, _ m: MessagePayload) {
        guard hasSyncDevices, var invite = m.communityInvite else { return }
        invite.secret = nil
        invite.state = nil
        var stripped = m
        stripped.communityInvite = invite
        guard let inner = try? Payload.message(stripped).encode() else { return }
        sendOwn(OwnPayload(chat: key, inner: inner, push: pushEndpoint))
    }

    /// Angenommen, abgelehnt bzw. zurückgezogen – an die anderen eigenen Geräte (outbox.syncOwn mit der Community als Chat).
    func syncOwnCommunityInviteAnswer(_ a: CommunityInviteAnswer) {
        guard hasSyncDevices, let inner = try? Payload.community(.inviteAnswer(a)).encode() else { return }
        sendOwn(OwnPayload(chat: a.communityId, inner: inner, push: pushEndpoint))
    }

    // ---------------------------------------------------------------- Übernehmen

    /// Die Einladung von einem anderen eigenen Gerät (Own mit der Nachricht an [chat] = den Eingeladenen, CommunityInvites.ownSent):
    /// „Eingeladen“ auch hier; eine ältere offene an ihn in dieselbe Community ersetzt sie.
    func applyOwnCommunityInvite(chat: String?, _ m: MessagePayload) {
        guard let inv = m.communityInvite, let key = chat?.lowercased(), key.isMeshKey, key != myKey, !isOwnDevice(key),
              CommunityInviteRules.isValidId(inv.id), CommunityCodec.isValidId(inv.communityId), store.communityInvite(inv.id) == nil else { return }
        let now = Store.now()
        for old in store.communityInvites(of: inv.communityId, outgoing: true) where old.peerKey == key { store.deleteCommunityInvite(old.id) }
        store.saveCommunityInvite(CommunityInviteInfo(
            id: inv.id, communityId: inv.communityId, outgoing: true, peerKey: key, peerName: store.contact(key)?.displayName ?? "",
            name: store.community(inv.communityId)?.name ?? "", members: max(inv.members, 0), announcement: inv.announcement, sentAt: now,
            until: CommunityInviteRules.localUntil(until: inv.until, sentAt: m.sentAt, now: now), updatedAt: now))
        log.info("Einladung \(String(inv.id.prefix(8)), privacy: .public) an \(String(key.prefix(8)), privacy: .public) von einem anderen eigenen Gerät")
        emit(.changed(chat: Messenger.communityEventChat))
    }

    /// Auf einem anderen eigenen Gerät angenommen, abgelehnt bzw. zurückgezogen (CommunityInvites.onAnswer mit own): hier ebenso.
    func applyOwnCommunityInviteAnswer(_ a: CommunityInviteAnswer) {
        guard let row = store.communityInvite(a.id), row.communityId == a.communityId,
              CommunityInviteRules.answerApplies(row, sender: myKey, answer: a.answer, own: true) else { return }
        let now = Store.now()
        if row.outgoing && a.answer == CommunityInviteAnswer.declined {
            var next = row
            next.state = .declined
            next.updatedAt = now
            store.saveCommunityInvite(next)
        } else if row.outgoing {
            store.deleteCommunityInvite(row.id)
        } else if a.answer == CommunityInviteAnswer.accepted {
            var next = row
            next.state = .accepted
            next.updatedAt = now
            store.saveCommunityInvite(next)
        } else {
            store.deleteCommunityInvite(row.id)
        }
        emit(.changed(chat: Messenger.communityEventChat))
    }
}
