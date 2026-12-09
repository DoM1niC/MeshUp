package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.contact.CommunityInvite
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CommunityInviteState
import eu.threedns.meshup.groups.CommunityInviteRules
import eu.threedns.meshup.mesh.protocol.CommunityInvitation
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Einladungen zu Communitys als Anfrage (docs/communities-meshup.md „Einladungen“): Wer bei MeshUp „Mitglieder einladen“ wählt,
 * fügt die Kontakte nicht mehr direkt hinzu, sondern schickt ihnen je eine Einladung (Payload.Message.communityInvite – ältere
 * Versionen sehen eine Textnachricht mit dem Community-Link). Der Eingeladene sieht sie oben im Reiter „Communitys“, am Computer
 * und als Benachrichtigung und nimmt an (Beitrittsanfrage für die Ankündigungsgruppe wie über den Link, mit der Einladung als
 * Nachweis) oder lehnt ab (kurze Rückmeldung an den Einladenden: „Abgelehnt“ in seiner Mitgliederliste). Einladungen gelten
 * [CommunityInviteRules.TTL_MS], der Einladende kann sie zurückziehen; Annehmen, Ablehnen und Zurückziehen gleichen sich über die
 * eigenen Geräte ab (Payload.CommunityInviteAnswer im Abgleich, die Einladung selbst als Payload.Own mit der Nachricht).
 *
 * Dazu Einladungen in Matrix-Spaces über die Bridge (Bridge-Link 1.27, Payload.NetChat.invite): Die Bridge nimmt sie nicht mehr
 * still an, sondern meldet sie; Annehmen bzw. Ablehnen geht als Befehl an die Bridge ([netAnswer], networks.Networks). Sie stehen
 * in derselben Tabelle (community_invites) und erscheinen gleich.
 */
class CommunityInvites(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val outbox: Outbox,
    private val media: MediaFiles,
    private val settings: SettingsRepository,
    private val communities: MeshCommunities,
    private val notifier: Notifier,
) {
    private val dao = db.communities()
    private val contacts = db.contacts()
    private val groups = db.groups()
    private val myKey get() = repo.myKey

    /**
     * Netz-Einladungen annehmen bzw. ablehnen (networks.Networks.answerSpaceInvite) – Ergebnis: null = ging, sonst die Meldung.
     * Setzt der AppContainer.
     */
    var netAnswer: (suspend (CommunityInviteEntity, Boolean) -> String?)? = null

    /** Eine Änderung zur Zeit (Empfang, Annehmen, Abgleich) – sonst liefen Ersetzen und Löschen gegeneinander. */
    private val lock = Mutex()

    // ---------------------------------------------------------------- Lesen

    /** Alle Einladungen (Reiter, Mitgliederliste, Computer); Abgelaufenes filtern [CommunityInviteRules.shown] bzw. pending. */
    fun observe(): Flow<List<CommunityInviteEntity>> = dao.observeInvites()

    suspend fun all(): List<CommunityInviteEntity> = dao.invites()

    suspend fun get(id: String): CommunityInviteEntity? = dao.invite(id)

    /** Was oben im Reiter steht (eingehend, offen bzw. angenommen, nicht abgelaufen). */
    suspend fun shown(now: Long = System.currentTimeMillis()): List<CommunityInviteEntity> = CommunityInviteRules.shown(dao.invites(), now)

    /** Ausgehende, noch offene bzw. abgelehnte Einladungen der Community [communityId] (ohne die inzwischen Beigetretenen). */
    suspend fun pending(communityId: String, now: Long = System.currentTimeMillis()): List<CommunityInviteEntity> {
        val a = communities.announcementOf(communityId)
        val members = a?.let { groups.members(it).mapTo(HashSet()) { m -> m.memberKey } }.orEmpty()
        return CommunityInviteRules.pending(dao.invitesOf(communityId, outgoing = true), members, now)
    }

    fun observeSent(communityId: String): Flow<List<CommunityInviteEntity>> = dao.observeSent(communityId)

    // ---------------------------------------------------------------- Einladen

    /**
     * Kontakte [keys] in die MeshUp-Community [communityId] einladen (nur ihre Admins, die auch Admin der Ankündigungsgruppe sind):
     * je eine Einladung mit dem signierten Stand der Community; wer schon Mitglied, dort gesperrt, schon offen eingeladen oder ich
     * selbst ist, fällt weg. Liefert, wie viele Einladungen hinausgingen (-1 = geht nicht).
     */
    suspend fun send(communityId: String, keys: List<String>): Int {
        val conv = communities.get(communityId) ?: return -1
        if (!communities.isAdmin(communityId)) return -1
        val link = communities.invite(communityId) ?: return -1
        if (!repo.isAdmin(link.groupId)) return -1
        val state = communities.inviteState(communityId) ?: return -1
        val now = System.currentTimeMillis()
        val members = groups.members(link.groupId)
        val memberKeys = members.mapTo(HashSet()) { it.memberKey }
        val banned = groups.bans(link.groupId).mapTo(HashSet()) { it.memberKey }
        val sent = dao.invitesOf(communityId, outgoing = true)
        val open = sent.filter { CommunityInviteRules.open(it, now) }.mapTo(HashSet()) { it.peerKey }
        val targets = CommunityInviteRules.candidates(keys.filter { NetIds.isKey(it) }, memberKeys, banned, open, repo.identities::isMine)
            .take(CommunityInviteRules.MAX_PER_SEND)
        if (targets.isEmpty()) return 0
        val title = conv.title.orEmpty().ifBlank { Strings.get(R.string.community_title) }
        val text = Strings.get(R.string.community_invite_message, title, link.toUri())
        val ids = mutableListOf<String>()
        for (key in targets) {
            val id = UUID.randomUUID().toString()
            val invitation = CommunityInvitation(
                id = id, communityId = communityId, announcement = link.groupId, secret = link.secret.hexToBytes(),
                until = now + CommunityInviteRules.TTL_MS, state = state, members = members.size,
            )
            val message = Payload.Message(id = id, sentAt = now, text = text, communityInvite = invitation)
            val name = contacts.get(key)?.displayName().orEmpty()
            lock.withLock {
                db.withWriteTransaction {
                    sent.filter { it.peerKey == key }.forEach { dao.deleteInvite(it.id) }
                    dao.upsertInvite(
                        CommunityInviteEntity(
                            id = id, communityId = communityId, outgoing = true, peerKey = key, peerName = name, name = title,
                            members = members.size, announcement = link.groupId, sentAt = now, until = now + CommunityInviteRules.TTL_MS, updatedAt = now,
                        ),
                    )
                }
            }
            ids += runCatching { outbox.sealWithProfile(key, message, sender = repo.identities.main).all }.getOrDefault(emptyList())
            // Die eigenen Geräte: dieselbe Einladung ohne Geheimnis und Stand – für „Eingeladen“ und das Aufnehmen dort.
            ids += runCatching { outbox.syncOwn(key, message.copy(communityInvite = invitation.copy(secret = null, state = null))) }.getOrDefault(emptyList())
        }
        outbox.announce(ids)
        Log.i(TAG, "Community ${communityId.take(8)}: ${targets.size} Einladungen gesendet")
        return targets.size
    }

    /**
     * Kontakte [keys] in die Gruppe [groupId] holen: Ist sie die Ankündigungsgruppe einer MeshUp-Community, als Einladung ([send]),
     * sonst wie bisher direkt (ChatRepository.addMembers). Liefert die Community, wenn eingeladen wurde.
     */
    suspend fun addOrInvite(groupId: String, keys: List<String>): String? {
        val community = communities.communityOfAnnouncement(groupId)
        if (community != null && communities.isAdmin(community) && send(community, keys) >= 0) return community
        repo.addMembers(groupId, keys)
        return null
    }

    /** Offene Einladung an [key] in die Community [communityId] zurückziehen: beim Eingeladenen weg, auf den eigenen Geräten auch. */
    suspend fun revoke(communityId: String, key: String): Boolean {
        val rows = dao.invitesOf(communityId, outgoing = true).filter { it.peerKey == key }
        if (rows.isEmpty()) return false
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        lock.withLock { rows.forEach { dao.deleteInvite(it.id) } }
        for (r in rows) {
            val answer = Payload.CommunityInviteAnswer(r.id, communityId, Payload.CommunityInviteAnswer.REVOKED, now)
            if (r.state == CommunityInviteState.OPEN) ids += runCatching { outbox.seal(key, answer, sender = repo.identities.main) }.getOrDefault(emptyList())
            ids += runCatching { outbox.syncOwn(communityId, answer) }.getOrDefault(emptyList())
        }
        outbox.announce(ids)
        Log.i(TAG, "Community ${communityId.take(8)}: Einladung an ${key.take(8)} zurückgezogen")
        return true
    }

    // ---------------------------------------------------------------- Empfang

    /**
     * Eingehende Einladung in [m] von [sender] (IncomingHandler.onMessage, nur Einzelchat mit der Hauptidentität): prüfen, als
     * Anfrage speichern (eine je Community – eine neuere ersetzt die ältere), benachrichtigen. Ungültiges fällt still weg.
     */
    suspend fun receive(sender: String, m: Payload.Message) {
        val inv = m.communityInvite ?: return
        val now = System.currentTimeMillis()
        val known = communities.known(inv.communityId)
        val member = communities.isMember(inv.communityId)
        val check = withContext(Dispatchers.Default) { CommunityInviteRules.check(inv, sender, known, member, now, repo::isRevokedDevice) }
        if (check is CommunityInviteRules.Check.Invalid) {
            Log.i(TAG, "Einladung ${inv.id.take(8)} von ${sender.take(8)} verworfen: ${check.reason}")
            return
        }
        val state = inv.state ?: return
        val contact = repo.ensureContact(sender)
        val avatar = state.avatar?.takeIf { bytes ->
            state.avatarHash != null && bytes.size <= MediaFiles.MAX_AVATAR_BYTES * 2 && MediaFiles.avatarHash(bytes) == state.avatarHash.toHex()
        }
        val row = lock.withLock {
            if (dao.invite(inv.id) != null) return
            val path = avatar?.let { withContext(Dispatchers.IO) { media.saveAvatar(owner(inv.id), it).first } }
            val row = CommunityInviteEntity(
                id = inv.id,
                communityId = inv.communityId,
                outgoing = false,
                peerKey = sender,
                peerName = contact.displayName(),
                name = MeshCommunities.cleanName(state.name) ?: Strings.get(R.string.community_title),
                description = MeshCommunities.cleanDescription(state.description),
                avatarPath = path,
                members = inv.members.coerceIn(0, 100_000),
                announcement = inv.announcement,
                secret = inv.secret?.toHex(),
                sentAt = now,
                until = CommunityInviteRules.localUntil(inv.until, m.sentAt, now),
                updatedAt = now,
            )
            val old = dao.invitesOf(inv.communityId, outgoing = false)
            db.withWriteTransaction {
                old.forEach { dao.deleteInvite(it.id) }
                dao.upsertInvite(row)
            }
            old.forEach { forgetImage(it) }
            trim()
            old.forEach { notifier.cancelCommunityInvite(it.id) }
            row
        }
        purge(now)
        Log.i(TAG, "Einladung ${inv.id.take(8)} zu Community ${inv.communityId.take(8)} von ${sender.take(8)}")
        notifier.notifyCommunityInvite(row)
    }

    /**
     * Die Einladung von einem anderen eigenen Gerät (OwnSync, Payload.Own mit der Nachricht an [chat] = den Eingeladenen):
     * „Eingeladen“ auch hier, und hier darf der Eingeladene ebenso aufgenommen werden.
     */
    suspend fun ownSent(chat: String?, m: Payload.Message) {
        val inv = m.communityInvite ?: return
        val key = chat?.takeIf { NetIds.isKey(it) && !repo.identities.isMine(it) } ?: return
        if (!CommunityInviteRules.isValidId(inv.id) || !eu.threedns.meshup.mesh.protocol.CommunityCodec.isValidId(inv.communityId)) return
        val now = System.currentTimeMillis()
        val conv = communities.get(inv.communityId)
        lock.withLock {
            if (dao.invite(inv.id) != null) return
            val old = dao.invitesOf(inv.communityId, outgoing = true).filter { it.peerKey == key }
            db.withWriteTransaction {
                old.forEach { dao.deleteInvite(it.id) }
                dao.upsertInvite(
                    CommunityInviteEntity(
                        id = inv.id, communityId = inv.communityId, outgoing = true, peerKey = key, peerName = contacts.get(key)?.displayName().orEmpty(),
                        name = conv?.title.orEmpty(), members = inv.members.coerceAtLeast(0), announcement = inv.announcement, sentAt = now,
                        until = CommunityInviteRules.localUntil(inv.until, m.sentAt, now), updatedAt = now,
                    ),
                )
            }
        }
        Log.i(TAG, "Einladung ${inv.id.take(8)} an ${key.take(8)} von einem anderen eigenen Gerät")
    }

    /**
     * Antwort [a] von [sender] ([own] = von einem eigenen Gerät im Abgleich): abgelehnt (beim Einladenden „Abgelehnt“), zurückgezogen
     * (beim Eingeladenen weg) bzw. auf einem eigenen Gerät angenommen oder abgelehnt (hier ebenso).
     */
    suspend fun onAnswer(sender: String, a: Payload.CommunityInviteAnswer, own: Boolean) {
        val now = System.currentTimeMillis()
        val row = dao.invite(a.id)?.takeIf { it.communityId == a.communityId } ?: return
        if (!CommunityInviteRules.answerApplies(row, sender, a.answer, own)) {
            Log.i(TAG, "Antwort ${a.answer} auf Einladung ${a.id.take(8)} von ${sender.take(8)} gilt nicht")
            return
        }
        lock.withLock {
            when {
                row.outgoing && a.answer == Payload.CommunityInviteAnswer.DECLINED ->
                    dao.upsertInvite(row.copy(state = CommunityInviteState.DECLINED, updatedAt = now))
                row.outgoing -> dao.deleteInvite(row.id)
                a.answer == Payload.CommunityInviteAnswer.ACCEPTED -> dao.upsertInvite(row.copy(state = CommunityInviteState.ACCEPTED, updatedAt = now))
                else -> {
                    dao.deleteInvite(row.id)
                    forgetImage(row)
                }
            }
        }
        if (!row.outgoing) notifier.cancelCommunityInvite(row.id)
        Log.i(TAG, "Einladung ${a.id.take(8)}: Antwort ${a.answer}${if (own) " (eigenes Gerät)" else ""}")
    }

    // ---------------------------------------------------------------- Annehmen und ablehnen

    /**
     * Einladung [id] annehmen. MeshUp: Beitrittsanfrage für die Ankündigungsgruppe an den Einladenden (wie über den Link, mit der
     * Einladung); bis die Community da ist, zeigt der Reiter „Beitritt angefragt“. Netz: Befehl an die Bridge. null = ging, sonst
     * die Meldung.
     */
    suspend fun accept(id: String): String? {
        val row = dao.invite(id)?.takeIf { !it.outgoing } ?: return Strings.get(R.string.community_invites_gone)
        val now = System.currentTimeMillis()
        if (!CommunityInviteRules.open(row, now)) return Strings.get(R.string.community_invites_gone)
        if (row.network != null) {
            val error = netAnswer?.invoke(row, true) ?: return Strings.get(R.string.community_invites_failed)
            return error.ifEmpty { null }.also { if (it == null) mark(row, CommunityInviteState.ACCEPTED, now) }
        }
        val a = row.announcement ?: return Strings.get(R.string.community_invites_gone)
        val secret = row.secret ?: return Strings.get(R.string.community_invites_gone)
        communities.join(CommunityInvite(row.communityId, a, secret, row.peerKey, row.name), settings.profile.value.name, inviteId = row.id)
        mark(row, CommunityInviteState.ACCEPTED, now)
        val answer = Payload.CommunityInviteAnswer(row.id, row.communityId, Payload.CommunityInviteAnswer.ACCEPTED, now)
        outbox.announce(runCatching { outbox.syncOwn(row.communityId, answer) }.getOrDefault(emptyList()))
        Log.i(TAG, "Einladung ${id.take(8)} zu Community ${row.communityId.take(8)} angenommen")
        return null
    }

    /** Einladung [id] ablehnen: weg, der Einladende sieht „Abgelehnt“ (MeshUp) bzw. die Bridge lehnt im Netz ab. null = ging. */
    suspend fun decline(id: String): String? {
        val row = dao.invite(id)?.takeIf { !it.outgoing } ?: return null
        val now = System.currentTimeMillis()
        if (row.network != null) {
            val error = netAnswer?.invoke(row, false) ?: return Strings.get(R.string.community_invites_failed)
            if (error.isNotEmpty()) return error
            remove(row)
            return null
        }
        remove(row)
        val answer = Payload.CommunityInviteAnswer(row.id, row.communityId, Payload.CommunityInviteAnswer.DECLINED, now)
        val ids = mutableListOf<String>()
        if (row.state == CommunityInviteState.OPEN && CommunityInviteRules.alive(row, now)) {
            ids += runCatching { outbox.seal(row.peerKey, answer, sender = repo.identities.main) }.getOrDefault(emptyList())
        }
        ids += runCatching { outbox.syncOwn(row.communityId, answer) }.getOrDefault(emptyList())
        outbox.announce(ids)
        Log.i(TAG, "Einladung ${id.take(8)} zu Community ${row.communityId.take(8)} abgelehnt")
        return null
    }

    /** „Abgelehnt“ an [key] in der Mitgliederliste ausblenden – auch auf den eigenen Geräten (dort als zurückgezogen). */
    suspend fun hide(communityId: String, key: String) {
        val rows = dao.invitesOf(communityId, outgoing = true).filter { it.peerKey == key && it.state == CommunityInviteState.DECLINED }
        if (rows.isEmpty()) return
        val now = System.currentTimeMillis()
        lock.withLock { rows.forEach { dao.deleteInvite(it.id) } }
        outbox.announce(
            rows.flatMap { r ->
                runCatching { outbox.syncOwn(communityId, Payload.CommunityInviteAnswer(r.id, communityId, Payload.CommunityInviteAnswer.REVOKED, now)) }.getOrDefault(emptyList())
            },
        )
    }

    // ---------------------------------------------------------------- Hooks

    /**
     * Beim Einladenden (IncomingHandler.decideJoin): Nimmt er [requester] trotz nicht (mehr) passenden Geheimnisses in die
     * Ankündigungsgruppe [groupId] auf, weil die Einladung [inviteId] an ihn offen ist?
     */
    suspend fun admits(groupId: String, requester: String, inviteId: String?): Boolean {
        val id = inviteId?.takeIf { CommunityInviteRules.isValidId(it) } ?: return false
        return CommunityInviteRules.admits(dao.invite(id), groupId, requester, System.currentTimeMillis())
    }

    /** [key] ist jetzt Mitglied der Ankündigungsgruppe [groupId] (aufgenommen): seine ausgehenden Einladungen sind erledigt. */
    suspend fun memberJoined(groupId: String, key: String) {
        val community = communities.communityOfAnnouncement(groupId) ?: return
        lock.withLock { dao.invitesOf(community, outgoing = true).filter { it.peerKey == key }.forEach { dao.deleteInvite(it.id) } }
    }

    /** Die Community [communityId] ist da und ich bin Mitglied (MeshCommunities.onUpdate): eingehende Einladungen erledigt. */
    suspend fun joined(communityId: String) {
        val rows = dao.invitesOf(communityId, outgoing = false)
        if (rows.isEmpty()) return
        lock.withLock { rows.forEach { dao.deleteInvite(it.id) } }
        rows.forEach {
            forgetImage(it)
            notifier.cancelCommunityInvite(it.id)
        }
    }

    /** Die Community [communityId] wurde aufgelöst (MeshCommunities): alle Einladungen dazu – ein- wie ausgehend – sind weg. */
    suspend fun dissolved(communityId: String) {
        val rows = dao.invitesOf(communityId, outgoing = false) + dao.invitesOf(communityId, outgoing = true)
        if (rows.isEmpty()) return
        lock.withLock { rows.forEach { dao.deleteInvite(it.id) } }
        rows.forEach {
            forgetImage(it)
            if (!it.outgoing) notifier.cancelCommunityInvite(it.id)
        }
    }

    /** Beitritt zur Ankündigungsgruppe [groupId] abgelehnt (IncomingHandler.onJoinRejected): die angenommene Einladung ist weg. */
    suspend fun joinRejected(groupId: String) {
        val rows = dao.invites().filter { !it.outgoing && it.announcement == groupId && it.state == CommunityInviteState.ACCEPTED }
        if (rows.isEmpty()) return
        lock.withLock { rows.forEach { dao.deleteInvite(it.id) } }
        rows.forEach { forgetImage(it) }
    }

    // ---------------------------------------------------------------- Netz (Bridge-Link 1.27)

    /** Einladung in einen Space über die Bridge – gemeldet bzw. aufgefrischt (networks.Networks.onChat). */
    suspend fun netInvite(row: CommunityInviteEntity): CommunityInviteEntity {
        val stored = lock.withLock {
            val old = dao.invite(row.id)
            val next = row.copy(
                avatarPath = if (old != null && old.avatarUri == row.avatarUri) old.avatarPath else null,
                state = old?.state ?: CommunityInviteState.OPEN,
                sentAt = old?.sentAt ?: row.sentAt,
            )
            if (next != old) dao.upsertInvite(next)
            if (old != null && old.avatarUri != row.avatarUri) forgetImage(old)
            next to (old == null)
        }
        if (stored.second) notifier.notifyCommunityInvite(stored.first)
        return stored.first
    }

    /** Bild einer Netz-Einladung ist da. */
    suspend fun setNetAvatar(id: String, uri: String, path: String) {
        lock.withLock { dao.invite(id)?.takeIf { it.avatarUri == uri }?.let { dao.upsertInvite(it.copy(avatarPath = path)) } }
    }

    /** Netz-Einladung [id] ist erledigt (net.chat.gone: angenommen, abgelehnt, zurückgezogen). */
    suspend fun netGone(id: String) {
        val row = dao.invite(id)?.takeIf { it.network != null } ?: return
        remove(row)
    }

    // ---------------------------------------------------------------- Aufräumen

    /** Abgelaufene Einladungen löschen (beim Start und beim Empfang). */
    suspend fun purge(now: Long = System.currentTimeMillis()) {
        val expired = dao.invites().filter { !CommunityInviteRules.alive(it, now) }
        if (expired.isEmpty()) return
        lock.withLock { dao.deleteExpiredInvites(now) }
        expired.forEach {
            forgetImage(it)
            if (!it.outgoing) notifier.cancelCommunityInvite(it.id)
        }
        Log.i(TAG, "${expired.size} abgelaufene Einladungen gelöscht")
    }

    /** Höchstens [CommunityInviteRules.MAX_INCOMING] eingehende MeshUp-Einladungen – die ältesten fallen weg (im Schreibzugriff). */
    private suspend fun trim() {
        val incoming = dao.invites().filter { !it.outgoing && it.network == null }
        if (incoming.size <= CommunityInviteRules.MAX_INCOMING) return
        incoming.sortedByDescending { it.sentAt }.drop(CommunityInviteRules.MAX_INCOMING).forEach {
            dao.deleteInvite(it.id)
            forgetImage(it)
            notifier.cancelCommunityInvite(it.id)
        }
    }

    private suspend fun mark(row: CommunityInviteEntity, state: Int, now: Long) {
        lock.withLock { dao.invite(row.id)?.let { dao.upsertInvite(it.copy(state = state, updatedAt = now)) } }
        notifier.cancelCommunityInvite(row.id)
    }

    private suspend fun remove(row: CommunityInviteEntity) {
        lock.withLock { dao.deleteInvite(row.id) }
        forgetImage(row)
        notifier.cancelCommunityInvite(row.id)
    }

    /** Bild der Einladung löschen (MeshUp unter [owner], Netz unter dem Namen von networks.Networks – deshalb über den Pfad). */
    private suspend fun forgetImage(row: CommunityInviteEntity) {
        val path = row.avatarPath ?: return
        withContext(Dispatchers.IO) { runCatching { java.io.File(path).delete() } }
    }

    companion object {
        private const val TAG = "CommunityInvites"

        /** Unter welchem Namen das Bild einer Einladung liegt (nicht unter der Community – die kommt mit eigenem Bild). */
        fun owner(id: String): String = "invite-$id"
    }
}
