package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.contact.CommunityInvite
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.CommunityGroupEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.GroupTrustEntity
import eu.threedns.meshup.groups.CommunityRules
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.groups.GroupStateRules
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.CommunityGroupInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * MeshUp-Communitys ohne Server (docs/communities-meshup.md): eine Community ist ein signierter Stand (Payload.CommunityUpdate,
 * Regeln in groups.CommunityRules) mit Ankündigungsgruppe – einer gewöhnlichen MeshUp-Gruppe mit „nur Admins senden“, deren
 * Mitglieder die Mitglieder der Community sind. Hier: anlegen, Gruppen anlegen, hinzufügen und herausnehmen, bearbeiten,
 * einladen, beitreten, verlassen, verteilen und empfangen. Gruppen selbst laufen weiter über ChatRepository; eine Community ist
 * ein Eintrag in conversations mit type 4, ihre Admins stehen in group_members, ihre Gruppen in community_groups, ihre
 * Vertrauensdaten in group_trust.
 *
 * Admins der Community = Admins der Ankündigungsgruppe: Wer dort jemanden zum Admin macht bzw. absetzt, ändert damit auch die
 * Community ([groupChanged]). Mitglieder neuer Gruppen der Community kommen in die Ankündigungsgruppe – vom Community-Admin
 * gleich hinzugefügt, sonst mit einer Beitrittsanfrage samt Nachweis ([afterGroupState]).
 *
 * Seit DB 55: Admins lösen eine Community auf ([dissolve], Format 2 mit „aufgelöst“) – der Eintrag bleibt als Grabstein
 * (active = false), die Ankündigungsgruppe endet, die Gruppen bleiben ohne Community; Admins entfernen Mitglieder ([removeMember],
 * aus der Ankündigungsgruppe, auf Wunsch aus ihren Gruppen der Community); der Stand trägt Vorschaubilder der Gruppen
 * (CommunityGroupInfo.avatarHash, für Mitglieder, die nicht in der Gruppe sind).
 */
class MeshCommunities(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val outbox: Outbox,
    private val media: MediaFiles,
    private val settings: SettingsRepository,
) {
    private val conversations = db.conversations()
    private val groups = db.groups()
    private val contacts = db.contacts()
    private val dao = db.communities()
    private val myKey get() = repo.myKey

    /** Änderungen am Community-Stand nacheinander (Version, Signatur, Verteilen). */
    private val lock = Mutex()

    /** Einladungen als Anfrage (data.CommunityInvites); kommen nach dem Aufbau dazu (AppContainer). */
    var invites: CommunityInvites? = null

    // ---------------------------------------------------------------- Lesen

    /** Communitys, in denen man ist (Ankündigungsgruppe oder eine ihrer Gruppen). */
    fun observeCommunities(): Flow<List<ConversationEntity>> = dao.observeCommunities()

    /** Gruppen aller Communitys laut ihrem Stand. */
    fun observeGroups(): Flow<List<CommunityGroupEntity>> = dao.observeGroups()

    suspend fun get(id: String): ConversationEntity? = conversations.get(id)?.takeIf { it.type == ConversationType.COMMUNITY }

    /** Die Community [id], solange sie nicht aufgelöst ist (aufgelöst: active = false, Grabstein). */
    private suspend fun alive(id: String): ConversationEntity? = get(id)?.takeIf { it.active }

    /** Ist die Community [id] hier aufgelöst? */
    suspend fun isDissolved(id: String): Boolean = get(id)?.active == false

    suspend fun groupsOf(id: String): List<CommunityGroupEntity> = dao.groups(id)

    suspend fun announcementOf(id: String): String? = dao.announcement(id)

    /** Bin ich Admin der Community [id]? */
    suspend fun isAdmin(id: String): Boolean = groups.members(id).any { it.memberKey == myKey && it.admin }

    /** Ist [groupId] die Ankündigungsgruppe einer Community (dann bleibt „nur Admins senden“ an)? */
    suspend fun isAnnouncement(groupId: String): Boolean = communityOfAnnouncement(groupId) != null

    /** Die Community, deren Ankündigungsgruppe [groupId] ist; null = keine (hier bekannte). */
    suspend fun communityOfAnnouncement(groupId: String): String? =
        dao.entriesOf(groupId).firstOrNull { it.announcement && get(it.communityId) != null }?.communityId

    /** Was dieses Gerät über die Community [id] weiß (Version, Admins) – für Stände und Einladungen; null = unbekannt. */
    suspend fun known(id: String): CommunityRules.Known? =
        get(id)?.let { CommunityRules.Known(it.groupVersion, groups.members(id).filter { m -> m.admin }.map { m -> m.memberKey }.toSet(), dissolved = !it.active) }

    /** Mitglied der Ankündigungsgruppe (= der Community)? */
    suspend fun isMember(id: String): Boolean {
        val a = announcementOf(id) ?: return false
        return conversations.get(a)?.let { it.type == ConversationType.GROUP && it.active && it.groupVersion > 0 } == true
    }

    /**
     * Gruppen, die sich der Community [id] hinzufügen lassen: eigene signierte Gruppen (Hauptidentität), in denen ich Admin bin,
     * die zu keiner Community gehören und keine Ankündigungsgruppe sind – nach Namen.
     */
    suspend fun linkable(id: String): List<ConversationEntity> {
        val announcements = dao.allGroups().filter { it.announcement }.map { it.groupId }.toSet()
        return repo.adminGroupList().filter { c ->
            c.type == ConversationType.GROUP && c.active && c.selfKey == null && c.parentId == null && GroupStateCodec.isSignedId(c.id) &&
                c.id !in announcements && c.id != id
        }.sortedBy { it.title.orEmpty().lowercase() }
    }

    // ---------------------------------------------------------------- Anlegen

    /**
     * Neue Community „[name]“ mit [description] und Bild [avatar] (schon für Avatare kodiert, MediaFiles.encodeAvatar) – dazu ihre
     * Ankündigungsgruppe (nur Admins senden, einziges Mitglied und Admin: ich). Liefert die ID der Community.
     */
    suspend fun create(name: String, description: String?, avatar: ByteArray? = null): String? {
        val clean = cleanName(name) ?: return null
        val text = cleanDescription(description)
        val nonce = Crypto.randomBytes(GroupStateCodec.NONCE_SIZE)
        val id = CommunityCodec.communityId(myKey.hexToBytes(), nonce)
        val announcement = repo.createGroup(clean, emptyList(), communityId = id, announce = true)
        val now = System.currentTimeMillis()
        val me = settings.profile.value.name
        val saved: Pair<String?, String?> = avatar?.let { withContext(Dispatchers.IO) { media.saveAvatar(id, it) } } ?: (null to null)
        val (avatarPath, avatarHash) = saved
        lock.withLock {
            db.withWriteTransaction {
                conversations.upsert(
                    ConversationEntity(
                        id = id, type = ConversationType.COMMUNITY, title = clean, description = text, createdAt = now, lastActivity = now,
                        groupVersion = now, avatarPath = avatarPath, avatarHash = avatarHash,
                    ),
                )
                groups.upsertAll(listOf(GroupMemberEntity(id, myKey, me, admin = true)))
                groups.upsertTrust(GroupTrustEntity(id, GroupTrust(founder = myKey.hexToBytes(), nonce = nonce, lastBy = myKey).encode(), now))
                dao.upsertGroups(listOf(CommunityGroupEntity(id, announcement, clean, myKey, 1, announcement = true, position = 0)))
            }
        }
        repo.addSystemMessage(announcement, Strings.get(R.string.data_sys_community_created_you, clean))
        broadcast(id, imagesChanged = true)
        Log.i(TAG, "Community ${id.take(8)} mit Ankündigungsgruppe ${announcement.take(8)} angelegt")
        return id
    }

    // ---------------------------------------------------------------- Gruppen

    /** Neue Gruppe „[name]“ mit [members] in der Community [id] (nur deren Admins); ihre Mitglieder kommen in die Ankündigungsgruppe. */
    suspend fun createGroup(id: String, name: String, members: List<String>): String? {
        if (alive(id) == null || !isAdmin(id)) return null
        if (dao.groups(id).count { !it.announcement } >= CommunityCodec.MAX_GROUPS) return null
        val clean = cleanName(name) ?: return null
        val groupId = repo.createGroup(clean, members, communityId = id)
        addEntry(id, groupId)
        joinAnnouncement(id, groupId)
        return groupId
    }

    /** Vorhandene Gruppe [groupId] (ich bin dort Admin, [linkable]) der Community [id] hinzufügen. */
    suspend fun link(id: String, groupId: String): Boolean {
        if (alive(id) == null || !isAdmin(id)) return false
        if (linkable(id).none { it.id == groupId }) return false
        if (dao.groups(id).count { !it.announcement } >= CommunityCodec.MAX_GROUPS) return false
        if (!repo.setGroupCommunity(groupId, id)) return false
        addEntry(id, groupId)
        joinAnnouncement(id, groupId)
        return true
    }

    /**
     * Gruppe [groupId] aus der Community [id] nehmen (nur deren Admins): Die Community nennt sie nicht mehr; bin ich auch ihr Admin,
     * löst ihr Stand die Community. Die Gruppe bleibt, ihre Mitglieder bleiben in der Ankündigungsgruppe.
     */
    suspend fun unlink(id: String, groupId: String): Boolean {
        if (alive(id) == null || !isAdmin(id)) return false
        val entries = dao.groups(id)
        val entry = entries.firstOrNull { it.groupId == groupId && !it.announcement } ?: return false
        lock.withLock {
            db.withWriteTransaction {
                dao.deleteGroups(id)
                dao.upsertGroups(entries.filter { it !== entry }.mapIndexed { i, e -> e.copy(position = i) })
                bump(id)
            }
        }
        withContext(Dispatchers.IO) { media.deleteAvatar(thumbOwner(id, groupId)) }
        broadcast(id)
        if (repo.isAdmin(groupId) && conversations.get(groupId)?.parentId == id) repo.setGroupCommunity(groupId, null)
        return true
    }

    /** Gruppe [groupId] in den Stand der Community [id] aufnehmen bzw. ihren Eintrag auffrischen. */
    private suspend fun addEntry(id: String, groupId: String) {
        val thumb = lock.withLock {
            val entries = dao.groups(id)
            val entry = entryOf(id, groupId, entries.firstOrNull { it.groupId == groupId }?.position ?: entries.size) ?: return
            db.withWriteTransaction {
                dao.upsertGroups(listOf(entry))
                bump(id)
            }
            entry.avatarHash != null
        }
        broadcast(id, imagesChanged = thumb)
    }

    /**
     * Eintrag der Gruppe [groupId] aus ihrem eigenen Stand hier: Name, Admins (Hauptidentitäten, höchstens 8), Mitgliederzahl und
     * ein Vorschaubild ihres Bilds (für Mitglieder der Community, die nicht in der Gruppe sind).
     */
    private suspend fun entryOf(id: String, groupId: String, position: Int): CommunityGroupEntity? {
        val g = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP } ?: return null
        val members = groups.members(groupId)
        val admins = members.filter { it.admin && !it.anonymous }.map { it.memberKey }.sorted().take(CommunityCodec.MAX_GROUP_ADMINS)
        val (thumbPath, thumbHash) = withContext(Dispatchers.IO) {
            val thumb = media.groupThumb(g.avatarPath, CommunityCodec.MAX_GROUP_THUMB_BYTES)
            if (thumb == null) {
                media.deleteAvatar(thumbOwner(id, groupId))
                null to null
            } else {
                media.saveAvatar(thumbOwner(id, groupId), thumb)
            }
        }
        return CommunityGroupEntity(
            id, groupId, g.title.orEmpty(), admins.joinToString(","), members.size, announcement = false, position = position,
            avatarHash = thumbHash, avatarPath = thumbPath,
        )
    }

    /** Mitglieder (nicht anonym) der Gruppe [groupId] in die Ankündigungsgruppe der Community [id] – als deren Admin. */
    private suspend fun joinAnnouncement(id: String, groupId: String) {
        val a = announcementOf(id) ?: return
        if (a == groupId || !repo.isAdmin(a)) return
        val inA = groups.members(a).map { it.memberKey }.toSet()
        val banned = groups.bans(a).map { it.memberKey }.toSet()
        val room = (CommunityRules.MAX_MEMBERS - inA.size).coerceAtLeast(0)
        val add = groups.members(groupId).filter { !it.anonymous && it.memberKey !in inA && it.memberKey !in banned && !repo.identities.isMine(it.memberKey) }
            .map { it.memberKey }.take(room)
        if (add.isNotEmpty()) repo.addMembers(a, add)
    }

    // ---------------------------------------------------------------- Bearbeiten

    /** Name, Beschreibung (leer = keine) bzw. Bild der Community ändern (nur Admins); null = so lassen. */
    suspend fun update(id: String, name: String?, description: String?, avatar: ImageEdit = ImageEdit.Keep): Boolean {
        val conv = alive(id) ?: return false
        if (!isAdmin(id)) return false
        val cleanName = name?.let { cleanName(it) ?: return false }
        val text = description?.let { cleanDescription(it) }
        var next = conv.copy(title = cleanName ?: conv.title, description = if (description != null) text else conv.description)
        withContext(Dispatchers.IO) {
            when (avatar) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteAvatar(id)
                    next = next.copy(avatarPath = null, avatarHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveAvatar(id, media.encodeAvatar(avatar.bitmap))
                    next = next.copy(avatarPath = path, avatarHash = hash)
                }
            }
        }
        if (next == conv) return true
        lock.withLock {
            conversations.upsert(next.copy(groupVersion = maxOf(System.currentTimeMillis(), conv.groupVersion + 1)))
            if (cleanName != null) {
                val entries = dao.groups(id)
                entries.firstOrNull { it.announcement }?.let { dao.upsertGroups(listOf(it.copy(name = cleanName))) }
            }
        }
        broadcast(id, imagesChanged = avatar !is ImageEdit.Keep)
        return true
    }

    // ---------------------------------------------------------------- Mitglieder

    /** Mitglieder der Community [id] = die Mitglieder ihrer Ankündigungsgruppe (docs/communities-meshup.md „Mitglieder“). */
    suspend fun members(id: String): List<GroupMemberEntity> = announcementOf(id)?.let { groups.members(it) }.orEmpty()

    /**
     * Kontakte [keys] in die Community [id] einladen (nur ihre Admins, die auch Admin der Ankündigungsgruppe sind): seit DB 53 als
     * Einladung, die sie annehmen oder ablehnen (data.CommunityInvites, docs/communities-meshup.md „Einladungen“) – nicht mehr
     * direkt in die Ankündigungsgruppe. Liefert, wie viele Einladungen hinausgingen (-1 = geht nicht).
     */
    suspend fun addMembers(id: String, keys: List<String>): Int {
        if (alive(id) == null || !isAdmin(id)) return -1
        return invites?.send(id, keys) ?: -1
    }

    /**
     * Stand der Community [id] für eine Einladung: frisch signiert (bzw. der zuletzt angenommene) mit Bild – Nachweis, dass der
     * Einladende Admin ist, und alles, was die Karte zeigt. null = kein signierter Stand.
     */
    suspend fun inviteState(id: String): Payload.CommunityUpdate? {
        val conv = alive(id) ?: return null
        val state = lock.withLock { signedState(id) } ?: return null
        return state.copy(avatar = withContext(Dispatchers.IO) { media.read(conv.avatarPath) })
    }

    /**
     * Gruppen der Community [id], aus denen ich [key] beim Entfernen mitnehmen kann: die Gruppen der Community (ohne
     * Ankündigungsgruppe), in denen ich Admin bin (Hauptidentität) und [key] Mitglied ist – bzw. Moderator und [key] dort ein
     * normales Mitglied (docs/gruppen-moderatoren.md).
     */
    suspend fun removableGroups(id: String, key: String): List<ConversationEntity> =
        dao.groups(id).filter { !it.announcement }.mapNotNull { e ->
            conversations.get(e.groupId)?.takeIf { g ->
                if (g.type != ConversationType.GROUP || !g.active || g.selfKey != null || g.parentId != id) return@takeIf false
                val target = groups.members(g.id).firstOrNull { it.memberKey == key } ?: return@takeIf false
                repo.isAdmin(g.id) || (repo.isModerator(g.id) && !target.admin && !target.moderator)
            }
        }

    /**
     * Darf ich Mitglieder aus der Community [id] entfernen? Ihre Admins (die auch Admin der Ankündigungsgruppe sind) und
     * (Format 4) die Moderatoren der Ankündigungsgruppe.
     */
    suspend fun canRemoveMembers(id: String): Boolean {
        if (alive(id) == null) return false
        val a = announcementOf(id) ?: return false
        return (isAdmin(id) && repo.isAdmin(a)) || repo.isModerator(a)
    }

    /**
     * Mitglied [key] aus der Community [id] entfernen (nur ihre Admins, die auch Admin der Ankündigungsgruppe sind): aus der
     * Ankündigungsgruppe (wie „Entfernen“ in einer Gruppe – wer draußen ist, sieht die Community nicht mehr, sofern er in
     * keiner ihrer Gruppen ist) und mit [alsoGroups] aus allen ihren Gruppen, in denen ich Admin bin ([removableGroups]); [ban] =
     * dazu in der Ankündigungsgruppe sperren (kommt nicht über Link bzw. Gruppen wieder hinein). Liefert, aus wie vielen Gruppen
     * er ging (die Ankündigungsgruppe mitgezählt); -1 = geht nicht (kein Admin, aufgelöst, ich selbst, ein anderer Admin der
     * Community).
     */
    suspend fun removeMember(id: String, key: String, alsoGroups: Boolean, ban: Boolean = false): Int {
        if (!canRemoveMembers(id) || repo.identities.isMine(key)) return -1
        val a = announcementOf(id) ?: return -1
        // Admins der Community setzt man erst ab (Gruppeninfo der Ankündigungen) – wie bei WhatsApp; Moderatoren nehmen nur
        // normale Mitglieder heraus.
        if (groups.members(id).any { it.memberKey == key && it.admin }) return -1
        if (!repo.isAdmin(a) && groups.members(a).any { it.memberKey == key && (it.admin || it.moderator) }) return -1
        var n = 0
        if (groups.members(a).any { it.memberKey == key }) {
            if (ban) repo.banMember(a, key) else repo.removeMember(a, key)
            n++
        } else if (ban) {
            repo.banMember(a, key)
        }
        if (alsoGroups) {
            for (g in removableGroups(id, key)) {
                repo.removeMember(g.id, key)
                n++
            }
        }
        // Offene Einladung an ihn: zurückziehen (sonst käme er gleich wieder hinein).
        runCatching { invites?.revoke(id, key) }
        Log.i(TAG, "Community ${id.take(8)}: ${key.take(8)} entfernt (aus $n Gruppen${if (ban) ", gesperrt" else ""})")
        return n
    }

    // ---------------------------------------------------------------- Auflösen

    /**
     * Community [id] auflösen (nur ihre Admins, docs/communities-meshup.md „Löschen“): ein letzter, signierter Stand mit
     * „aufgelöst“ (Format 2, ohne Gruppen) an alle Mitglieder und die eigenen Geräte; danach nimmt kein Gerät mehr einen Stand
     * dieser Community an. Die Ankündigungsgruppe endet (niemand schreibt mehr), die Gruppen bleiben als gewöhnliche Gruppen –
     * in denen ich Admin bin, löst ihr Stand die Community gleich mit (sonst tun es ihre Admins beim Empfang). false = geht nicht.
     */
    suspend fun dissolve(id: String): Boolean {
        val conv = alive(id) ?: return false
        if (!isAdmin(id)) return false
        val linked = dao.groups(id).filter { !it.announcement }.map { it.groupId }
        lock.withLock {
            db.withWriteTransaction {
                val entries = dao.groups(id)
                dao.deleteGroups(id)
                dao.upsertGroups(entries.filter { it.announcement })
                conversations.upsert(conv.copy(active = false, archived = false, groupVersion = maxOf(System.currentTimeMillis(), conv.groupVersion + 1)))
            }
        }
        withContext(Dispatchers.IO) { linked.forEach { media.deleteAvatar(thumbOwner(id, it)) } }
        broadcast(id)
        Log.i(TAG, "Community ${id.take(8)} aufgelöst (${linked.size} Gruppen bleiben ohne Community)")
        afterDissolved(id, by = myKey, publish = true)
        return true
    }

    /**
     * Nach dem Auflösen (hier bzw. empfangen): Gruppen ohne Community (als ihr Admin mit neuem Stand, wenn [publish], sonst nur
     * hier), die Ankündigungsgruppe beendet samt Hinweis, Einladungen weg.
     */
    private suspend fun afterDissolved(id: String, by: String?, publish: Boolean) {
        val conv = get(id) ?: return
        val a = announcementOf(id)
        for (g in conversations.childrenOf(id)) {
            if (g.type != ConversationType.GROUP || g.id == a) continue
            val signed = publish && g.active && g.selfKey == null && repo.isAdmin(g.id) && GroupStateCodec.isSignedId(g.id)
            if (signed && repo.setGroupCommunity(g.id, null)) continue
            conversations.get(g.id)?.let { conversations.upsert(it.copy(parentId = null)) }
        }
        a?.let { announcement ->
            conversations.get(announcement)?.takeIf { it.type == ConversationType.GROUP }?.let { ann ->
                if (ann.active || ann.groupVersion <= 0) conversations.upsert(ann.copy(active = false, announce = true, parentId = id))
                val name = conv.title.orEmpty()
                val who = by?.takeIf { it != myKey }?.let { k -> contacts.get(k)?.displayName()?.takeIf { it.isNotBlank() } ?: groups.members(id).firstOrNull { it.memberKey == k }?.name }
                val text = when {
                    by == myKey -> Strings.get(R.string.data_sys_community_dissolved_you, name)
                    !who.isNullOrBlank() -> Strings.get(R.string.data_sys_community_dissolved_by, who, name)
                    else -> Strings.get(R.string.data_sys_community_dissolved, name)
                }
                repo.addSystemMessage(announcement, text)
            }
        }
        runCatching { invites?.dissolved(id) }.onFailure { Log.w(TAG, "Einladungen nicht aufgeräumt", it) }
    }

    /**
     * Aufgelöste Community [id] aus dem Reiter „Communitys“ nehmen. Der Eintrag bleibt als Grabstein (so holt kein älterer Stand
     * sie zurück); die beendete Ankündigungsgruppe bleibt als Chat, bis man sie löscht.
     */
    suspend fun dismiss(id: String) {
        val conv = get(id)?.takeIf { !it.active } ?: return
        conversations.upsert(conv.copy(archived = true))
    }

    // ---------------------------------------------------------------- Einladen und beitreten

    /** Community-Link (nur Admins der Community): das Einladungsgeheimnis ihrer Ankündigungsgruppe. */
    suspend fun invite(id: String): CommunityInvite? {
        val conv = alive(id) ?: return null
        if (!isAdmin(id)) return null
        val a = announcementOf(id) ?: return null
        val g = repo.invite(a) ?: return null
        return CommunityInvite(id, a, g.secret, g.adminKey, conv.title.orEmpty())
    }

    /** Neuer Community-Link – der alte gilt danach nicht mehr. */
    suspend fun resetInvite(id: String) {
        if (!isAdmin(id)) return
        announcementOf(id)?.let { repo.resetInvite(it) }
    }

    /**
     * Über den Community-Link beitreten: Beitrittsanfrage für die Ankündigungsgruppe an den Admin aus dem Link (wie ein
     * Gruppenlink, nie anonym). Der Stand der Community kommt mit dem ersten Stand der Ankündigungsgruppe. Liefert ihre ID.
     */
    suspend fun join(invite: CommunityInvite, name: String, inviteId: String? = null): String {
        val existing = get(invite.communityId)
        if (existing != null && isMember(invite.communityId)) return invite.groupId
        val id = repo.joinGroup(invite.group, name, anonymous = false, inviteId = inviteId)
        conversations.get(id)?.takeIf { it.type == ConversationType.GROUP && it.groupVersion <= 0 }?.let { conversations.upsert(it.copy(parentId = invite.communityId)) }
        return id
    }

    /**
     * Einer Gruppe [groupId] der Community [id] beitreten (als Mitglied der Ankündigungsgruppe): Beitrittsanfrage an einen ihrer
     * Admins laut Community-Stand, mit dem Stand der Ankündigungsgruppe als Nachweis. false = geht nicht (kein Admin bekannt,
     * nicht in der Community).
     */
    suspend fun joinGroup(id: String, groupId: String): Boolean {
        if (alive(id) == null) return false
        val entry = dao.groups(id).firstOrNull { it.groupId == groupId && !it.announcement } ?: return false
        val a = announcementOf(id) ?: return false
        if (!isMember(id)) return false
        val existing = conversations.get(groupId)
        if (existing != null && existing.type != ConversationType.GROUP) return false
        if (existing != null && existing.active && existing.groupVersion > 0) return true
        val admin = pickAdmin(entry.adminKeys) ?: return false
        val proof = proofFor(a)
        val now = System.currentTimeMillis()
        conversations.upsert(
            (existing ?: ConversationEntity(id = groupId, type = ConversationType.GROUP, createdAt = now, lastActivity = now)).copy(
                title = entry.name.ifBlank { Strings.get(R.string.data_group) },
                groupVersion = 0,
                active = false,
                selfKey = null,
                peerKey = admin,
                parentId = id,
            ),
        )
        repo.addSystemMessage(groupId, Strings.get(R.string.data_sys_join_requested))
        val request = Payload.JoinRequest(groupId, ByteArray(0), myName(), anonymous = false, community = id, proof = proof)
        outbox.announce(outbox.sealWithProfile(admin, request, sender = repo.identities.main).all)
        Log.i(TAG, "Beitrittsanfrage für Gruppe ${groupId.take(8)} der Community ${id.take(8)} an ${admin.take(8)}")
        return true
    }

    /** Ein Admin, an den eine Anfrage geht: [preferred] (etwa wer einen eben aufgenommen hat), gespeicherte Kontakte, nie ich. */
    private suspend fun pickAdmin(keys: List<String>, preferred: String? = null): String? {
        val candidates = keys.filter { !repo.identities.isMine(it) }
        return preferred?.takeIf { it in candidates } ?: candidates.firstOrNull { contacts.get(it)?.saved == true } ?: candidates.firstOrNull()
    }

    private fun myName(): String = settings.profile.value.name.trim().take(ChatRepository.MAX_NAME)

    /** Gespeicherter signierter Stand der Gruppe [groupId] als Nachweis (groups.CommunityRules.proofs); null = keiner. */
    private suspend fun proofFor(groupId: String): Payload.GroupUpdate? =
        repo.groupTrust(groupId)?.state?.let { runCatching { Codec.decodePayload(it) }.getOrNull() as? Payload.GroupUpdate }
            ?.takeIf { it.groupId == groupId }

    // ---------------------------------------------------------------- Verlassen

    /**
     * Community [id] verlassen: als letzter Admin vorher ein anderes Mitglied der Ankündigungsgruppe zum Admin machen (nie alle),
     * dann die Ankündigungsgruppe verlassen und mit [alsoGroups] auch alle Gruppen der Community. Hier ist sie danach weg.
     */
    suspend fun leave(id: String, alsoGroups: Boolean) {
        val conv = get(id) ?: return
        // Aufgelöst: nichts mehr zu verlassen – nur aus dem Reiter nehmen (Grabstein bleibt).
        if (!conv.active) {
            dismiss(id)
            return
        }
        val a = announcementOf(id)
        if (a != null && isAdmin(id) && repo.isAdmin(a)) {
            val admins = groups.members(id).filter { it.admin }.map { it.memberKey }
            if (admins.all { repo.identities.isMine(it) }) {
                val members = groups.members(a).filter { !it.anonymous && !repo.identities.isMine(it.memberKey) }
                val successor = members.sortedWith(compareByDescending<GroupMemberEntity> { it.admin }.thenBy { it.memberKey }).firstOrNull()
                    ?: members.firstOrNull()
                // Als Admin der Ankündigungsgruppe – groupChanged zieht die Community nach (signiert, solange ich noch Admin bin).
                successor?.let { repo.setAdmin(a, it.memberKey, true) }
            }
        }
        if (alsoGroups) {
            dao.groups(id).filter { !it.announcement }.forEach { g ->
                conversations.get(g.groupId)?.takeIf { it.type == ConversationType.GROUP && it.active }?.let { repo.leaveGroup(it.id) }
            }
        }
        if (a != null && conversations.get(a)?.active == true) repo.leaveGroup(a)
        forget(id)
        Log.i(TAG, "Community ${id.take(8)} verlassen${if (alsoGroups) " samt Gruppen" else ""}")
    }

    /** Community [id] hier vergessen (verlassen – auch auf einem anderen eigenen Gerät). */
    private suspend fun forget(id: String) {
        val thumbs = dao.groups(id).filter { !it.announcement }.map { it.groupId }
        withContext(Dispatchers.IO) { thumbs.forEach { media.deleteAvatar(thumbOwner(id, it)) } }
        lock.withLock {
            db.withWriteTransaction {
                dao.deleteGroups(id)
                groups.deleteAll(id)
                groups.deleteTrust(id)
                conversations.get(id)?.takeIf { it.type == ConversationType.COMMUNITY }?.let { conversations.delete(id) }
            }
        }
        withContext(Dispatchers.IO) { media.deleteAvatar(id) }
    }

    /** Ein anderes eigenes Gerät hat die Ankündigungsgruppe [groupId] verlassen (OwnSync): die Community auch hier vergessen. */
    suspend fun ownLeft(groupId: String) {
        dao.entriesOf(groupId).filter { it.announcement }.forEach { forget(it.communityId) }
    }

    /**
     * Ich wurde aus der Gruppe [groupId] entfernt (IncomingHandler, Stand ohne mich): War es die Ankündigungsgruppe einer
     * Community, bin ich nicht mehr in der Community – sie verschwindet hier, außer ich bin noch in einer ihrer Gruppen (dann
     * zeigt der Reiter sie mit dieser Gruppe weiter). Aufgelöste bleiben als Grabstein.
     */
    suspend fun removedFrom(groupId: String) {
        for (e in dao.entriesOf(groupId).filter { it.announcement }) {
            val id = e.communityId
            alive(id) ?: continue
            val stillIn = conversations.childrenOf(id).any { it.type == ConversationType.GROUP && it.active && it.id != groupId }
            if (!stillIn) {
                forget(id)
                Log.i(TAG, "Community ${id.take(8)}: aus der Ankündigungsgruppe entfernt – hier vergessen")
            }
        }
    }

    /**
     * [key] hat die Ankündigungsgruppe [groupId] verlassen (IncomingHandler.onGroupLeave): War er Admin der Community, ist er es
     * hier nicht mehr – wie bei Gruppen ohne neuen Stand (der nächste Stand eines Admins nennt ihn ohnehin nicht mehr).
     */
    suspend fun memberLeft(groupId: String, key: String) {
        for (e in dao.entriesOf(groupId).filter { it.announcement }) {
            val admins = groups.members(e.communityId)
            if (admins.none { it.memberKey == key } || admins.size <= 1) continue
            groups.delete(e.communityId, key)
            Log.i(TAG, "Community ${e.communityId.take(8)}: Admin ${key.take(8)} hat die Ankündigungsgruppe verlassen")
        }
    }

    // ---------------------------------------------------------------- Verteilen

    /** Version der Community [id] erhöhen (im Schreibzugriff des Aufrufers). */
    private suspend fun bump(id: String) {
        val conv = conversations.get(id) ?: return
        conversations.upsert(conv.copy(groupVersion = maxOf(System.currentTimeMillis(), conv.groupVersion + 1)))
    }

    /** Der Stand der Community [id], wie er hier gilt (ohne Bild-Bytes und Signatur). */
    private suspend fun stateOf(id: String): Payload.CommunityUpdate? {
        val conv = get(id) ?: return null
        val entries = dao.groups(id)
        val announcement = entries.firstOrNull { it.announcement }?.groupId ?: return null
        return Payload.CommunityUpdate(
            communityId = id,
            name = conv.title.orEmpty(),
            version = conv.groupVersion,
            admins = groups.members(id).filter { it.admin }.sortedBy { it.memberKey }.map { GroupMember(it.memberKey.hexToBytes(), it.name) },
            announcement = announcement,
            groups = if (!conv.active) {
                emptyList()
            } else {
                entries.filter { !it.announcement }.sortedBy { it.position }
                    .map { CommunityGroupInfo(it.groupId, it.name, it.adminKeys.map { k -> k.hexToBytes() }, it.members, avatarHash = it.avatarHash?.hexToBytes()) }
            },
            description = conv.description,
            avatarHash = conv.avatarHash?.hexToBytes(),
            dissolved = !conv.active,
        )
    }

    /**
     * Stand [state] mit Bildern: das Bild der Community und die Vorschaubilder der Gruppen (die es hier gibt, zusammen höchstens
     * [CommunityCodec.MAX_GROUP_THUMBS_TOTAL] – der Rest nur mit Hash).
     */
    private suspend fun withImages(id: String, state: Payload.CommunityUpdate): Payload.CommunityUpdate {
        val conv = get(id) ?: return state
        val paths = dao.groups(id).associate { it.groupId to it.avatarPath }
        return withContext(Dispatchers.IO) {
            var budget = CommunityCodec.MAX_GROUP_THUMBS_TOTAL
            val groups = state.groups.map { g ->
                val hash = g.avatarHash ?: return@map g
                val bytes = media.read(paths[g.groupId])?.takeIf { it.size <= budget && MediaFiles.avatarHash(it) == hash.toHex() } ?: return@map g
                budget -= bytes.size
                g.copy(avatar = bytes)
            }
            state.copy(avatar = media.read(conv.avatarPath), groups = groups)
        }
    }

    /**
     * Signierter Stand der Community [id]: als Admin frisch signiert (Ernennungen für neue Admins inklusive, gemerkt), sonst der
     * zuletzt angenommene – so kann ihn auch ein Gruppen-Admin ohne Community-Rechte weitergeben. null = keiner.
     */
    private suspend fun signedState(id: String): Payload.CommunityUpdate? {
        val u = stateOf(id) ?: return null
        val trust = repo.groupTrust(id)?.takeIf { it.anchored(id, GroupAuth.Domain.COMMUNITY) }
        val founder = trust?.founder
        val nonce = trust?.nonce
        if (trust == null || founder == null || nonce == null) return null
        if (!isAdmin(id)) return stored(id)
        val keys = repo.identities.main
        val by = myKey.hexToBytes()
        val deviceList = if (keys.publicKey.contentEquals(by)) null else repo.devices?.own?.signed
        val signed = withContext(Dispatchers.Default) {
            GroupAuth.signCommunity(u, founder, nonce, GroupAuth.Signer(by, keys, deviceList), trust.certs, trust.lists, repo::isRevokedDevice)
        } ?: return stored(id)
        if (signed.unchained.isNotEmpty()) Log.w(TAG, "Community ${id.take(8)}: ${signed.unchained.size} Admins ohne Ernennung bis zum Gründer")
        val admins = u.admins.map { it.key.toHex() }.toSet()
        repo.saveGroupTrust(id, trust.copy(certs = signed.certs, lists = signed.lists, lastBy = myKey, state = Codec.encodePayload(signed.update)).pruned(admins))
        return signed.update
    }

    /** Zuletzt angenommener (bzw. selbst signierter) Stand der Community [id]. */
    private suspend fun stored(id: String): Payload.CommunityUpdate? =
        repo.groupTrust(id)?.state?.let { runCatching { Codec.decodePayload(it) }.getOrNull() as? Payload.CommunityUpdate }
            ?.takeIf { it.communityId == id }

    /**
     * Für ChatRepository.broadcastGroup: der Stand der Community der Gruppe [group] mit Bild, beigelegt für neue Mitglieder – nur,
     * wenn die Community die Gruppe nennt.
     */
    suspend fun attachmentFor(group: ConversationEntity): Payload.CommunityUpdate? {
        val id = group.parentId ?: return null
        val conv = get(id) ?: return null
        if (dao.groups(id).none { it.groupId == group.id }) return null
        if (!conv.active) return null
        val state = lock.withLock { signedState(id) } ?: return null
        return withImages(id, state)
    }

    /**
     * Stand der Community [id] an alle Mitglieder der Ankündigungsgruppe (außer anonymen), [extra] dazu, und an die eigenen
     * Geräte. Bild-Bytes nur bei Änderung ([imagesChanged]) bzw. an [imagesFor].
     */
    suspend fun broadcast(id: String, extra: Collection<String> = emptyList(), imagesFor: Collection<String> = emptyList(), imagesChanged: Boolean = false) {
        val conv = get(id) ?: return
        val state = lock.withLock { signedState(id) } ?: run {
            Log.w(TAG, "Community ${id.take(8)}: kein signierter Stand – nichts verteilt")
            return
        }
        val withImages = if (imagesChanged || imagesFor.isNotEmpty()) withImages(id, state) else state
        val a = announcementOf(id)
        val recipients = (a?.let { groups.members(it) }.orEmpty().filter { !it.anonymous }.map { it.memberKey } + extra)
            .distinct().filter { !repo.identities.isMine(it) }
        val ids = mutableListOf<String>()
        for (r in recipients) {
            val payload = if (imagesChanged || r in imagesFor) withImages else state
            // Derselbe Stand an viele: für die Sammel-Ablage merken (mesh.FanStore).
            ids += runCatching { outbox.sealWithProfile(r, payload, sender = repo.identities.main, fan = recipients.size >= eu.threedns.meshup.mesh.FanPlan.MIN_ITEMS).all }.getOrDefault(emptyList())
        }
        // Eigene Geräte: mit Bildern (falls neu) und den Vertrauensdaten – dort zählt nur die Version.
        ids += runCatching { outbox.syncOwn(id, if (imagesChanged) withImages else state) }.getOrDefault(emptyList())
        outbox.announce(ids)
    }

    // ---------------------------------------------------------------- Hooks aus ChatRepository und IncomingHandler

    /**
     * Nach einer eigenen Admin-Aktion in Gruppe [groupId] einer Community (ChatRepository.broadcastGroup mit touch): Als Admin der
     * Community deren Stand nachziehen – bei der Ankündigungsgruppe die Admins (Admins der Community = Admins der
     * Ankündigungsgruppe), sonst Name und Admins der Gruppe; Mitglieder der Gruppe kommen in die Ankündigungsgruppe.
     */
    suspend fun groupChanged(groupId: String) {
        val g = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP } ?: return
        val id = g.parentId ?: return
        alive(id) ?: return
        val entry = dao.groups(id).firstOrNull { it.groupId == groupId } ?: return
        if (entry.announcement) {
            syncAdmins(id, groupId)
            return
        }
        if (!isAdmin(id)) return
        val fresh = entryOf(id, groupId, entry.position) ?: return
        if (fresh.name != entry.name || fresh.admins != entry.admins || fresh.avatarHash != entry.avatarHash) {
            lock.withLock {
                db.withWriteTransaction {
                    dao.upsertGroups(listOf(fresh))
                    bump(id)
                }
            }
            broadcast(id, imagesChanged = fresh.avatarHash != entry.avatarHash && fresh.avatarHash != null)
        } else if (fresh.members != entry.members) {
            // Nur die Zahl: hier merken, mit dem nächsten Stand geht sie mit (sonst ein Stand an alle je Beitritt).
            dao.upsertGroups(listOf(fresh))
        }
        joinAnnouncement(id, groupId)
    }

    /** Admins der Community = Admins (Hauptidentitäten) der Ankündigungsgruppe [announcement] – als einer von ihnen. */
    private suspend fun syncAdmins(id: String, announcement: String) {
        val members = groups.members(announcement)
        val wanted = members.filter { it.admin && !it.anonymous }.associate { it.memberKey to it.name }
        if (myKey !in wanted || !isAdmin(id)) return
        val current = groups.members(id).filter { it.admin }.map { it.memberKey }.toSet()
        if (current == wanted.keys) return
        lock.withLock {
            db.withWriteTransaction {
                groups.deleteAll(id)
                groups.upsertAll(wanted.map { (key, name) -> GroupMemberEntity(id, key, name, admin = true) })
                bump(id)
            }
        }
        Log.i(TAG, "Community ${id.take(8)}: Admins wie in der Ankündigungsgruppe (${wanted.size})")
        broadcast(id)
    }

    /**
     * Ein Gruppenstand wurde übernommen (IncomingHandler.onGroupUpdate, nicht von eigenen Geräten): Gehört die Gruppe zu einer
     * Community, ihren Nachweis merken, einen beigelegten Community-Stand übernehmen und – wer neu in einer Gruppe der Community ist,
     * aber nicht in ihrer Ankündigungsgruppe – dort per Beitrittsanfrage mit Nachweis beitreten.
     */
    suspend fun afterGroupState(senderKey: String, u: Payload.GroupUpdate, self: String) {
        if (self != myKey) return
        val id = u.communityId ?: return
        if (!GroupStateCodec.isSignedId(u.groupId) || u.auth?.sig2 == null) return
        repo.groupTrust(u.groupId)?.let { repo.saveGroupTrust(u.groupId, it.copy(state = Codec.encodePayload(CommunityRules.proofOf(u)))) }
        u.community?.takeIf { it.communityId == id }?.let { onUpdate(senderKey, it, intro = u.groupId) }
        // Wer einen eben aufgenommen hat, ist als Community-Admin der beste Adressat (er fügt einen meist gleich selbst hinzu).
        maybeJoinAnnouncement(id, u.groupId, preferred = senderKey)
    }

    /** Mitglied der Gruppe [groupId] der Community [id], aber nicht ihrer Ankündigungsgruppe: dort beitreten (einmal). */
    private suspend fun maybeJoinAnnouncement(id: String, groupId: String, preferred: String? = null) {
        val conv = get(id) ?: return
        val entries = dao.groups(id)
        val a = entries.firstOrNull { it.announcement }?.groupId ?: return
        if (a == groupId || entries.none { it.groupId == groupId }) return
        if (conversations.get(groupId)?.active != true) return
        // Schon drin, Anfrage unterwegs, abgelehnt oder selbst gegangen: nichts.
        if (conversations.get(a) != null) return
        val admin = pickAdmin(groups.members(id).filter { it.admin }.map { it.memberKey }, preferred) ?: return
        val proof = proofFor(groupId) ?: return
        val now = System.currentTimeMillis()
        conversations.upsert(
            ConversationEntity(
                id = a, type = ConversationType.GROUP, title = conv.title.orEmpty().ifBlank { Strings.get(R.string.data_group) }, createdAt = now,
                lastActivity = now, groupVersion = 0, active = false, peerKey = admin, parentId = id, announce = true,
            ),
        )
        repo.addSystemMessage(a, Strings.get(R.string.data_sys_community_join_requested, conv.title.orEmpty()))
        val request = Payload.JoinRequest(a, ByteArray(0), myName(), anonymous = false, community = id, proof = proof)
        outbox.announce(outbox.sealWithProfile(admin, request, sender = repo.identities.main).all)
        Log.i(TAG, "Neu in Gruppe ${groupId.take(8)} der Community ${id.take(8)}: Beitrittsanfrage für die Ankündigungsgruppe an ${admin.take(8)}")
    }

    /**
     * Beitrittsanfrage über die Community an eine Gruppe [target], in der ich Admin bin (IncomingHandler.decideJoin):
     * groups.CommunityRules.join mit dem, was dieses Gerät weiß.
     */
    suspend fun checkJoin(target: ConversationEntity, requester: String, r: Payload.JoinRequest): CommunityRules.Join {
        val id = r.community
        // Aufgelöst: Über eine aufgelöste Community tritt niemand mehr bei (wie unbekannt – NOT_IN_COMMUNITY).
        val community = id?.let { alive(it) }
        val entries = if (community != null) dao.groups(community.id) else emptyList()
        val announcement = entries.firstOrNull { it.announcement }?.groupId
        val linked = entries.filter { !it.announcement }.map { it.groupId }.toSet()
        val sources = if (target.id == announcement) linked else setOfNotNull(announcement)
        val local = sources.flatMap { s ->
            conversations.get(s)?.takeIf { it.type == ConversationType.GROUP && it.active && it.groupVersion > 0 && it.parentId == id }
                ?.let { groups.members(s).filter { m -> !m.anonymous }.map { m -> m.memberKey } }.orEmpty()
        }.toSet()
        val ctx = CommunityRules.JoinContext(
            targetId = target.id,
            targetCommunity = target.parentId,
            community = community?.id,
            announcement = announcement,
            groups = linked,
            localMembers = local,
            // Auch Gruppen, in denen ich nicht mehr bin: Ihr letzter Stand hier ist die Untergrenze für einen Nachweis.
            localVersions = sources.mapNotNull { s ->
                conversations.get(s)?.takeIf { it.type == ConversationType.GROUP && it.groupVersion > 0 && it.parentId == id }?.let { s to it.groupVersion }
            }.toMap(),
            banned = groups.bans(target.id).any { it.memberKey == requester },
            memberCount = groups.members(target.id).size,
        )
        return withContext(Dispatchers.Default) { CommunityRules.join(r, requester, ctx, repo::isRevokedDevice) }
    }

    /** Ist die Ankündigungsgruppe [groupId] einer Community voll ([CommunityRules.MAX_MEMBERS])? Für Beitritte über den Link. */
    suspend fun announcementFull(groupId: String): Boolean = isAnnouncement(groupId) && groups.members(groupId).size >= CommunityRules.MAX_MEMBERS

    // ---------------------------------------------------------------- Empfang

    /**
     * Community-Stand [c] von [senderKey] (Kontakt bzw. eigenes Gerät mit [own]); [intro] = lag dem eben übernommenen Stand der
     * Gruppe [intro] bei, die dieselbe Community nennt (Einführung, auch von einem Gruppen-Admin ohne Community-Rechte).
     */
    suspend fun onUpdate(senderKey: String, c: Payload.CommunityUpdate, own: Boolean = false, intro: String? = null) {
        if (!CommunityCodec.isValidId(c.communityId) || !GroupInvite.isValidGroupId(c.announcement)) return
        val now = System.currentTimeMillis()
        val dissolvedNow = lock.withLock {
            val existing = conversations.get(c.communityId)
            if (existing != null && existing.type != ConversationType.COMMUNITY) return
            val trust = repo.groupTrust(c.communityId) ?: GroupTrust()
            val known = existing?.let {
                CommunityRules.Known(it.groupVersion, groups.members(it.id).filter { m -> m.admin }.map { m -> m.memberKey }.toSet(), dissolved = !it.active)
            }
            val announcement = conversations.get(c.announcement)
            // Die genannte Ankündigungsgruppe muss, wenn es sie hier gibt, selbst zu dieser Community gehören (laut ihrem eigenen
            // Stand) – sonst erklärte jemand mit einer eigenen Community eine fremde Gruppe zur Ankündigungsgruppe und beendete sie
            // hier mit „aufgelöst“ (afterDissolved). Eigene Geräte: Dort kann der Stand der Community vor dem der Gruppe ankommen.
            if (!own && announcement != null &&
                !CommunityRules.announcementFits(c.communityId, announcement.type == ConversationType.GROUP, announcement.groupVersion, announcement.parentId)
            ) {
                Log.w(TAG, "Community-Stand ${c.communityId.take(8)} von ${senderKey.take(8)} abgelehnt: Ankündigungsgruppe ${c.announcement.take(8)} gehört nicht dazu")
                return
            }
            val welcome = intro != null || (announcement?.type == ConversationType.GROUP && (announcement.active || announcement.groupVersion == 0L))
            val decision = withContext(Dispatchers.Default) { CommunityRules.decide(c, known, own, welcome, now, repo::isRevokedDevice) }
            if (decision is GroupStateRules.Decision.Reject) {
                if (decision.suspicious) Log.w(TAG, "Community-Stand ${c.communityId.take(8)} von ${senderKey.take(8)} abgelehnt: ${decision.reason}")
                if (decision.chained && known != null) repo.saveGroupTrust(c.communityId, trust.adopt(c.communityId, c.auth, known.admins, GroupAuth.Domain.COMMUNITY))
                return
            }
            apply(c, existing, trust, now)
            c.dissolved
        }
        Log.i(TAG, "Community ${c.communityId.take(8)} Version ${c.version} übernommen${if (own) " (eigenes Gerät)" else ""}${if (dissolvedNow) " – aufgelöst" else ""}")
        if (dissolvedNow) {
            // Ein anderes eigenes Gerät hat aufgelöst bzw. es schon verarbeitet: dort gingen die Stände der Gruppen schon hinaus.
            afterDissolved(c.communityId, by = c.auth?.by?.toHex(), publish = !own)
            return
        }
        // Eingeladen und inzwischen drin (angenommen, hier oder auf einem anderen eigenen Gerät): die Einladung ist erledigt.
        if (isMember(c.communityId)) runCatching { invites?.joined(c.communityId) }.onFailure { Log.w(TAG, "Einladungen nicht aufgeräumt", it) }
        // Wer schon in Gruppen der Community ist, aber nicht in ihrer Ankündigungsgruppe: jetzt beitreten.
        conversations.get(c.communityId)?.let { _ ->
            c.groups.forEach { g -> if (conversations.get(g.groupId)?.let { it.active && it.parentId == c.communityId } == true) maybeJoinAnnouncement(c.communityId, g.groupId) }
        }
    }

    private suspend fun apply(c: Payload.CommunityUpdate, existing: ConversationEntity?, trust: GroupTrust, now: Long) {
        val id = c.communityId
        val (avatarPath, avatarHash) = withContext(Dispatchers.IO) { image(id, c.avatarHash, c.avatar, existing?.avatarPath, existing?.avatarHash) }
        val admins = c.admins.filter { it.key.size == GroupStateCodec.KEY_SIZE }.distinctBy { it.key.toHex() }
        val adminHex = admins.map { it.key.toHex() }.toSet()
        val before = dao.groups(id).associateBy { it.groupId }
        val linked = if (c.dissolved) {
            emptyList()
        } else {
            c.groups.take(CommunityCodec.MAX_GROUPS).filter { GroupStateCodec.isSignedId(it.groupId) && it.groupId != c.announcement }.distinctBy { it.groupId }
        }
        val entries = buildList {
            add(CommunityGroupEntity(id, c.announcement, cleanName(c.name) ?: "", adminHex.sorted().joinToString(","), 0, announcement = true, position = 0))
            linked.forEachIndexed { i, g ->
                val keys = g.admins.filter { it.size == GroupStateCodec.KEY_SIZE }.map { it.toHex() }.take(CommunityCodec.MAX_GROUP_ADMINS)
                val (thumbPath, thumbHash) = withContext(Dispatchers.IO) { thumb(id, g, before[g.groupId]) }
                add(
                    CommunityGroupEntity(
                        id, g.groupId, g.name.take(ChatRepository.MAX_NAME), keys.joinToString(","), g.members.coerceIn(0, 100_000), announcement = false,
                        position = i + 1, avatarHash = thumbHash, avatarPath = thumbPath,
                    ),
                )
            }
        }
        // Gruppen, die der Stand nicht mehr nennt: ihr Vorschaubild weg.
        val gone = before.keys - linked.map { it.groupId }.toSet() - c.announcement
        if (gone.isNotEmpty()) withContext(Dispatchers.IO) { gone.forEach { media.deleteAvatar(thumbOwner(id, it)) } }
        // Zahl der Mitglieder der Ankündigungsgruppe kennt jedes Mitglied selbst.
        val announcementCount = groups.members(c.announcement).size
        val adopted = trust.adopt(id, c.auth, adminHex, GroupAuth.Domain.COMMUNITY)
        val keep = if (c.auth?.sig != null) Codec.encodePayload(CommunityCodec.bare(c)) else trust.state
        db.withWriteTransaction {
            conversations.upsert(
                (existing ?: ConversationEntity(id = id, type = ConversationType.COMMUNITY, createdAt = now, lastActivity = now)).copy(
                    title = cleanName(c.name) ?: Strings.get(R.string.community_title),
                    description = c.description?.let { cleanDescription(it) },
                    groupVersion = c.version,
                    // Aufgelöst: Grabstein (active = false), im Reiter mit Hinweis, bis man ihn entfernt (archived).
                    active = !c.dissolved,
                    archived = false,
                    avatarPath = avatarPath,
                    avatarHash = avatarHash,
                ),
            )
            groups.deleteAll(id)
            groups.upsertAll(admins.map { GroupMemberEntity(id, it.key.toHex(), it.name.take(ChatRepository.MAX_NAME), admin = true) })
            dao.deleteGroups(id)
            dao.upsertGroups(entries.map { if (it.announcement) it.copy(members = announcementCount) else it })
            groups.upsertTrust(GroupTrustEntity(id, adopted.copy(lastBy = c.auth?.by?.toHex() ?: adopted.lastBy, state = keep).encode(), now))
        }
    }

    /**
     * Vorschaubild der Gruppe [g] im Stand der Community [id]: Hash null = keins; derselbe Hash wie bisher = bleibt; ein neues nur
     * mit passenden Bytes (sonst Hash ohne Bild – es kommt mit dem nächsten Stand mit Bildern).
     */
    private fun thumb(id: String, g: CommunityGroupInfo, old: CommunityGroupEntity?): Pair<String?, String?> {
        val hash = g.avatarHash?.takeIf { it.size == GroupAuth.GROUP_THUMB_HASH_SIZE }?.toHex()
        if (hash == null) {
            if (old?.avatarPath != null) media.deleteAvatar(thumbOwner(id, g.groupId))
            return null to null
        }
        if (hash == old?.avatarHash && old.avatarPath != null && java.io.File(old.avatarPath).exists()) return old.avatarPath to hash
        val bytes = g.avatar?.takeIf { it.size <= CommunityCodec.MAX_GROUP_THUMB_BYTES && MediaFiles.avatarHash(it) == hash } ?: return null to hash
        return media.saveAvatar(thumbOwner(id, g.groupId), bytes).first to hash
    }

    /** Bild der Community: Hash null = entfernt; ein neues nur mit passenden Bytes (wie bei Gruppen). */
    private fun image(id: String, hash: ByteArray?, bytes: ByteArray?, oldPath: String?, oldHash: String?): Pair<String?, String?> {
        if (hash == null) {
            media.deleteAvatar(id)
            return null to null
        }
        val hex = hash.toHex()
        if (hex == oldHash) return oldPath to oldHash
        if (bytes == null || bytes.size > MediaFiles.MAX_AVATAR_BYTES * 2 || MediaFiles.avatarHash(bytes) != hex) return oldPath to oldHash
        return media.saveAvatar(id, bytes)
    }

    companion object {
        private const val TAG = "MeshCommunities"

        /** Unter diesem Namen liegt das Vorschaubild der Gruppe [groupId] im Stand der Community [id] (MediaFiles.saveAvatar). */
        fun thumbOwner(id: String, groupId: String): String = "cg_${id}_$groupId"

        /** Längster Name einer MeshUp-Community (wie Gruppen). */
        const val MAX_NAME = ChatRepository.MAX_NAME

        /** Name ohne Zeilenumbrüche und Leerraum außen, höchstens [MAX_NAME] Zeichen (nach Codepoints); null = leer. */
        fun cleanName(name: String?): String? {
            val s = name?.replace(Regex("\\s+"), " ")?.trim() ?: return null
            val cut = if (s.codePointCount(0, s.length) <= MAX_NAME) s else s.substring(0, s.offsetByCodePoints(0, MAX_NAME))
            return cut.trim().takeIf { it.isNotEmpty() }
        }

        /** Beschreibung ohne Leerraum außen, höchstens GroupStateCodec.MAX_DESCRIPTION Zeichen; null = keine. */
        fun cleanDescription(text: String?): String? = text?.trim()?.take(GroupStateCodec.MAX_DESCRIPTION)?.trim()?.takeIf { it.isNotEmpty() }
    }
}
