@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh.protocol

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Signierte Gruppenstände, Format 1 – was auf dem Draht steht und was genau signiert wird. Geprüft und erzeugt wird in
 * groups.GroupAuth; hier nur Format, Kodierung und Signaturen, ohne Regeln.
 *
 * Die ID einer neuen Gruppe bindet ihren Gründer F (Konto, 32 Byte) und einen Zufall n (16 Byte):
 *
 *     h  = SHA-256("MeshUp-group-id/1" ‖ F ‖ n)
 *     ID = h[0..16) als UUID mit Version 8 (RFC 9562: eigenes Format) und RFC-Variante
 *
 * Ältere Versionen sehen eine gewöhnliche UUID (contact.GroupInvite.isValidGroupId). Zufällige IDs älterer Gruppen tragen
 * immer Version 4 – sie bleiben unsigniert ([isSignedId] = false). An der Version 8 erkennt jedes Gerät, dass für diese
 * Gruppe nur signierte Stände gelten (kein Herabstufen durch Weglassen der Signatur).
 *
 * Jeder Stand ([Payload.GroupUpdate]) trägt [GroupAuthInfo]: Admin B (Konto bzw. Pseudonym) signiert
 *
 *     sig  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-group-state/1" ‖ body)
 *     body = kanonisches CBOR {format, groupId, version, by: B, name, members: [{key, name, nodes}], admins, anonymous,
 *            banned: [{key, name, nodes}], avatarHash, bannerHash, pinAdminsOnly}
 *
 * – den vollständigen Stand ohne Einladungsgeheimnis und ohne Bild-Bytes (die Bilder über ihre Prüfsumme, die der Empfänger
 * gegen die Bytes prüft). Dass B Admin ist, belegt eine Kette von Ernennungen bis zum Gründer:
 *
 *     cert = XEdDSA(X bzw. ein Gerät von X, "MeshUp-group-admin/1" ‖ ID (16 Byte) ‖ admin ‖ X)   – X ernennt admin
 *
 * Signiert ein Zweitgerät D (Mehrgeräte), steht D in [GroupAuthInfo.signer] bzw. [AdminCert.signer] und die von B signierte
 * Geräteliste in [GroupAuthInfo.lists]. Alle Etiketten sind verschieden und keins ist Anfang eines anderen (auch nicht der
 * Gerätelisten „MeshUp-devices/1“, „MeshUp-device/1“ und des Notrufs „MeshUp-sos/1“), die Nachrichten der Ernennungen haben
 * feste Länge.
 *
 * Spätere Felder des Gruppenstands deckt Format 1 nicht ab – wer sie schützen will, braucht ein neues Format.
 *
 * Format 2 (MeshUp-Communitys, docs/communities-meshup.md): Beschreibung, „nur Admins senden“ und Community-Bezug
 * ([Payload.GroupUpdate.description], [Payload.GroupUpdate.announce], [Payload.GroupUpdate.communityId]). Neue Versionen
 * signieren jeden Stand zweimal – [GroupAuthInfo.sig] wie bisher über Format 1 (so nehmen Versionen ohne Communitys ihn weiter
 * an) und [GroupAuthInfo.sig2] über
 *
 *     sig2  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-group-state/2" ‖ body2)
 *     body2 = kanonisches CBOR {format: 2, …Felder von Format 1…, description, announce, communityId}
 *
 * Trägt ein Stand eins der neuen Felder oder [GroupAuthInfo.sig2], muss sig2 stimmen ([needsFormat2]).
 *
 * Format 3 ([body3], sig3): „Gruppenanrufe“. Format 4 ([body4], sig4, Etikett „MeshUp-group-state/4“): die Moderatoren
 * ([Payload.GroupUpdate.moderators], docs/gruppen-moderatoren.md). Moderatoren setzen nie einen Stand, sondern signieren eigene
 * Aktionen ([moderationMessage]: „MeshUp-group-mod/1“ ‖ CBOR {format: 1, groupId, base, version, by, remove, ban, unban, add,
 * anonymous}).
 * Kein Etikett ist Anfang eines anderen.
 *
 * Format 3 (Gruppenanrufe ein/aus, [Payload.GroupUpdate.calls]): ebenso eine dritte Signatur [GroupAuthInfo.sig3] über
 *
 *     sig3  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-group-state/3" ‖ body3)
 *     body3 = kanonisches CBOR {format: 3, …Felder von Format 2…, calls}
 *
 * sig und sig2 bleiben – Versionen mit Format 2 nehmen den Stand weiter an und überlesen calls. Trägt ein Stand calls oder
 * [GroupAuthInfo.sig3], muss sig3 stimmen ([needsFormat3]).
 */
@Serializable
data class GroupAuthInfo(
    /** Gründer F: Konto, das die Gruppe angelegt hat (32 Byte). Die ID bindet ihn ([GroupStateCodec.groupId]). */
    @ByteString val founder: ByteArray,
    /** Zufall des Gründers ([GroupStateCodec.NONCE_SIZE] Byte), ebenfalls in der ID. */
    @ByteString val nonce: ByteArray,
    /**
     * Admin, der diesen Stand gesetzt hat (Konto bzw. Pseudonym). null = nur die Vertrauensdaten ohne Signatur – nur an eigene
     * Geräte (Abgleich, Übergabe eines Pseudonyms); Mitglieder lehnen einen solchen Stand ab.
     */
    @ByteString val by: ByteArray? = null,
    /** Gerät von [by], das signiert hat (Mehrgeräte, Zweitgerät); null = [by] selbst. */
    @ByteString val signer: ByteArray? = null,
    /** XEdDSA über [GroupStateCodec.stateMessage]. */
    @ByteString val sig: ByteArray? = null,
    /** Ernennungen: für jeden Admin des Stands eine Kette bis zum Gründer (soweit bekannt). */
    val certs: List<AdminCert> = emptyList(),
    /** Gerätelisten der Konten, deren Zweitgeräte hier signiert haben (für [signer] und [AdminCert.signer]). */
    val lists: List<SignedDeviceList> = emptyList(),
    /** Format 2: XEdDSA über [GroupStateCodec.stateMessage2] (nur Gruppenstände; ältere Versionen überlesen es). */
    @ByteString val sig2: ByteArray? = null,
    /** Format 3: XEdDSA über [GroupStateCodec.stateMessage3] (nur Gruppenstände; ältere Versionen überlesen es). */
    @ByteString val sig3: ByteArray? = null,
    /** Format 4: XEdDSA über [GroupStateCodec.stateMessage4] (Moderatoren; ältere Versionen überlesen es). */
    @ByteString val sig4: ByteArray? = null,
)

/** [by] (Admin, Konto bzw. Pseudonym) ernennt [admin] in einer Gruppe – siehe [GroupStateCodec.certMessage]. */
@Serializable
data class AdminCert(
    @ByteString val admin: ByteArray,
    @ByteString val by: ByteArray,
    /** Gerät von [by], das signiert hat; null = [by] selbst. */
    @ByteString val signer: ByteArray? = null,
    @ByteString val sig: ByteArray,
)

/** Mitglied bzw. Sperre im signierten Body – wie [GroupMember]. */
@Serializable
internal data class GroupStateMember(val key: ByteArray, val name: String, val nodes: List<String>)

/** Was signiert wird – kanonisch kodiert ([GroupStateCodec.body]). */
@Serializable
internal data class GroupStateBody(
    val format: Int,
    val groupId: String,
    val version: Long,
    val by: ByteArray,
    val name: String,
    val members: List<GroupStateMember>,
    val admins: List<ByteArray>,
    val anonymous: List<ByteArray>,
    val banned: List<GroupStateMember>,
    val avatarHash: ByteArray?,
    val bannerHash: ByteArray?,
    val pinAdminsOnly: Boolean?,
)

/** Was Format 2 signiert – Format 1 und die neuen Felder ([GroupStateCodec.body2]). */
@Serializable
internal data class GroupStateBody2(
    val format: Int,
    val groupId: String,
    val version: Long,
    val by: ByteArray,
    val name: String,
    val members: List<GroupStateMember>,
    val admins: List<ByteArray>,
    val anonymous: List<ByteArray>,
    val banned: List<GroupStateMember>,
    val avatarHash: ByteArray?,
    val bannerHash: ByteArray?,
    val pinAdminsOnly: Boolean?,
    val description: String?,
    val announce: Boolean?,
    val communityId: String?,
)

/** Was Format 3 signiert – Format 2 und „Gruppenanrufe“ ([GroupStateCodec.body3]). */
@Serializable
internal data class GroupStateBody3(
    val format: Int,
    val groupId: String,
    val version: Long,
    val by: ByteArray,
    val name: String,
    val members: List<GroupStateMember>,
    val admins: List<ByteArray>,
    val anonymous: List<ByteArray>,
    val banned: List<GroupStateMember>,
    val avatarHash: ByteArray?,
    val bannerHash: ByteArray?,
    val pinAdminsOnly: Boolean?,
    val description: String?,
    val announce: Boolean?,
    val communityId: String?,
    val calls: Boolean?,
)

/** Was Format 4 signiert – Format 3 und die Moderatoren ([GroupStateCodec.body4]). */
@Serializable
internal data class GroupStateBody4(
    val format: Int,
    val groupId: String,
    val version: Long,
    val by: ByteArray,
    val name: String,
    val members: List<GroupStateMember>,
    val admins: List<ByteArray>,
    val anonymous: List<ByteArray>,
    val banned: List<GroupStateMember>,
    val avatarHash: ByteArray?,
    val bannerHash: ByteArray?,
    val pinAdminsOnly: Boolean?,
    val description: String?,
    val announce: Boolean?,
    val communityId: String?,
    val calls: Boolean?,
    val moderators: List<ByteArray>?,
)

/** Was eine Moderations-Aktion signiert ([GroupStateCodec.moderationBody]). */
@Serializable
internal data class GroupModerationBody(
    val format: Int,
    val groupId: String,
    val base: Long,
    val version: Long,
    val by: ByteArray,
    val remove: List<ByteArray>,
    val ban: List<GroupStateMember>,
    val unban: List<ByteArray>,
    val add: List<GroupStateMember>,
    val anonymous: List<ByteArray>,
)

object GroupStateCodec {
    const val FORMAT = 1
    const val FORMAT_2 = 2
    const val FORMAT_3 = 3
    const val FORMAT_4 = 4
    const val NONCE_SIZE = 16
    const val KEY_SIZE = 32

    /** Längste Beschreibung einer Gruppe bzw. Community (Zeichen). */
    const val MAX_DESCRIPTION = 2048

    private val ID_LABEL = "MeshUp-group-id/1".toByteArray(Charsets.UTF_8)
    private val STATE_LABEL = "MeshUp-group-state/1".toByteArray(Charsets.UTF_8)
    private val STATE_LABEL_2 = "MeshUp-group-state/2".toByteArray(Charsets.UTF_8)
    private val STATE_LABEL_3 = "MeshUp-group-state/3".toByteArray(Charsets.UTF_8)
    private val STATE_LABEL_4 = "MeshUp-group-state/4".toByteArray(Charsets.UTF_8)
    private val MOD_LABEL = "MeshUp-group-mod/1".toByteArray(Charsets.UTF_8)
    private val ADMIN_LABEL = "MeshUp-group-admin/1".toByteArray(Charsets.UTF_8)

    private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** Kanonisch wie [DeviceListCodec.cbor]: alle Felder (auch null), Längen vorab, jedes ByteArray als Byte-String. */
    private val cbor = Cbor {
        encodeDefaults = true
        useDefiniteLengthEncoding = true
        alwaysUseByteString = true
    }

    /** ID einer neuen, signierten Gruppe mit Gründer [founder] und Zufall [nonce]. */
    fun groupId(founder: ByteArray, nonce: ByteArray): String {
        require(founder.size == KEY_SIZE && nonce.size == NONCE_SIZE) { "Gründer 32 Byte, Zufall 16 Byte" }
        val b = Crypto.sha256(ID_LABEL, founder, nonce).copyOf(16)
        b[6] = ((b[6].toInt() and 0x0f) or 0x80).toByte()
        b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
        val hex = b.toHex()
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    /** Neue Gruppe mit signierten Ständen (UUID Version 8, RFC-Variante)? Ältere Gruppen haben zufällige IDs (Version 4). */
    fun isSignedId(id: String): Boolean = UUID.matches(id) && id[14] == '8' && id[19] in "89ab"

    /** Passen Gründer und Zufall zur ID [groupId]? */
    fun binds(groupId: String, founder: ByteArray?, nonce: ByteArray?): Boolean =
        founder != null && nonce != null && founder.size == KEY_SIZE && nonce.size == NONCE_SIZE && groupId(founder, nonce) == groupId

    /** Die 16 Byte einer (gültigen) Gruppen-ID. */
    fun idBytes(groupId: String): ByteArray = groupId.replace("-", "").hexToBytes()

    /**
     * Kanonischer Body des Stands [u], gesetzt von Admin [by]: Mitglieder, Admins, anonyme und gesperrte Schlüssel nach
     * Schlüssel sortiert (vorzeichenlos, Byte für Byte), alles Übrige wie im Stand. Ohne Einladungsgeheimnis, Bild-Bytes und
     * [Payload.GroupUpdate.auth].
     */
    fun body(u: Payload.GroupUpdate, by: ByteArray): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = GroupStateBody(
            format = FORMAT,
            groupId = u.groupId,
            version = u.version,
            by = by,
            name = u.name,
            members = u.members.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            admins = u.admins.sortedWith(order),
            anonymous = u.anonymous.sortedWith(order),
            banned = u.banned.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            avatarHash = u.avatarHash,
            bannerHash = u.bannerHash,
            pinAdminsOnly = u.pinAdminsOnly,
        )
        return cbor.encodeToByteArray(GroupStateBody.serializer(), body)
    }

    /** Was [GroupAuthInfo.sig] signiert. */
    fun stateMessage(u: Payload.GroupUpdate, by: ByteArray): ByteArray = STATE_LABEL + body(u, by)

    /** Trägt [u] Felder von Format 2 (dann braucht er [GroupAuthInfo.sig2])? */
    fun hasFormat2Fields(u: Payload.GroupUpdate): Boolean = u.description != null || u.announce != null || u.communityId != null

    /** Muss [u] auch nach Format 2 signiert sein? Mit neuen Feldern bzw. sobald [GroupAuthInfo.sig2] dabei ist. */
    fun needsFormat2(u: Payload.GroupUpdate): Boolean = hasFormat2Fields(u) || u.auth?.sig2 != null

    /** Kanonischer Body nach Format 2: wie [body], dazu Beschreibung, „nur Admins senden“ und Community. */
    fun body2(u: Payload.GroupUpdate, by: ByteArray): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = GroupStateBody2(
            format = FORMAT_2,
            groupId = u.groupId,
            version = u.version,
            by = by,
            name = u.name,
            members = u.members.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            admins = u.admins.sortedWith(order),
            anonymous = u.anonymous.sortedWith(order),
            banned = u.banned.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            avatarHash = u.avatarHash,
            bannerHash = u.bannerHash,
            pinAdminsOnly = u.pinAdminsOnly,
            description = u.description,
            announce = u.announce,
            communityId = u.communityId,
        )
        return cbor.encodeToByteArray(GroupStateBody2.serializer(), body)
    }

    /** Was [GroupAuthInfo.sig2] signiert. */
    fun stateMessage2(u: Payload.GroupUpdate, by: ByteArray): ByteArray = STATE_LABEL_2 + body2(u, by)

    /** Trägt [u] Felder von Format 3 (dann braucht er [GroupAuthInfo.sig3])? */
    fun hasFormat3Fields(u: Payload.GroupUpdate): Boolean = u.calls != null

    /** Muss [u] auch nach Format 3 signiert sein? Mit „Gruppenanrufe“ bzw. sobald [GroupAuthInfo.sig3] dabei ist. */
    fun needsFormat3(u: Payload.GroupUpdate): Boolean = hasFormat3Fields(u) || u.auth?.sig3 != null

    /** Kanonischer Body nach Format 3: wie [body2], dazu „Gruppenanrufe“. */
    fun body3(u: Payload.GroupUpdate, by: ByteArray): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = GroupStateBody3(
            format = FORMAT_3,
            groupId = u.groupId,
            version = u.version,
            by = by,
            name = u.name,
            members = u.members.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            admins = u.admins.sortedWith(order),
            anonymous = u.anonymous.sortedWith(order),
            banned = u.banned.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            avatarHash = u.avatarHash,
            bannerHash = u.bannerHash,
            pinAdminsOnly = u.pinAdminsOnly,
            description = u.description,
            announce = u.announce,
            communityId = u.communityId,
            calls = u.calls,
        )
        return cbor.encodeToByteArray(GroupStateBody3.serializer(), body)
    }

    /** Was [GroupAuthInfo.sig3] signiert. */
    fun stateMessage3(u: Payload.GroupUpdate, by: ByteArray): ByteArray = STATE_LABEL_3 + body3(u, by)

    /** Trägt [u] Felder von Format 4 (dann braucht er [GroupAuthInfo.sig4])? */
    fun hasFormat4Fields(u: Payload.GroupUpdate): Boolean = u.moderators != null

    /** Muss [u] auch nach Format 4 signiert sein? Mit Moderatoren bzw. sobald [GroupAuthInfo.sig4] dabei ist. */
    fun needsFormat4(u: Payload.GroupUpdate): Boolean = hasFormat4Fields(u) || u.auth?.sig4 != null

    /** Kanonischer Body nach Format 4: wie [body3], dazu die Moderatoren (sortiert). */
    fun body4(u: Payload.GroupUpdate, by: ByteArray): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = GroupStateBody4(
            format = FORMAT_4,
            groupId = u.groupId,
            version = u.version,
            by = by,
            name = u.name,
            members = u.members.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            admins = u.admins.sortedWith(order),
            anonymous = u.anonymous.sortedWith(order),
            banned = u.banned.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            avatarHash = u.avatarHash,
            bannerHash = u.bannerHash,
            pinAdminsOnly = u.pinAdminsOnly,
            description = u.description,
            announce = u.announce,
            communityId = u.communityId,
            calls = u.calls,
            moderators = u.moderators?.sortedWith(order),
        )
        return cbor.encodeToByteArray(GroupStateBody4.serializer(), body)
    }

    /** Was [GroupAuthInfo.sig4] signiert. */
    fun stateMessage4(u: Payload.GroupUpdate, by: ByteArray): ByteArray = STATE_LABEL_4 + body4(u, by)

    /** Wie [signState], nach Format 4 ([GroupAuthInfo.sig4]). */
    fun signState4(u: Payload.GroupUpdate, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, stateMessage4(u, by), random)

    /**
     * Kanonischer Body einer Moderations-Aktion [m] (ohne Signatur, Gerätelisten, beigelegten Stand und Geheimnis): alle Listen
     * nach Schlüssel sortiert.
     */
    fun moderationBody(m: Payload.GroupModeration): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = GroupModerationBody(
            format = 1,
            groupId = m.groupId,
            base = m.base,
            version = m.version,
            by = m.by,
            remove = m.remove.sortedWith(order),
            ban = m.ban.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            unban = m.unban.sortedWith(order),
            add = m.add.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            anonymous = m.anonymous.sortedWith(order),
        )
        return cbor.encodeToByteArray(GroupModerationBody.serializer(), body)
    }

    /** Was [Payload.GroupModeration.sig] signiert. */
    fun moderationMessage(m: Payload.GroupModeration): ByteArray = MOD_LABEL + moderationBody(m)

    /** Signiert die Aktion [m] (Signatur egal) als Moderator [Payload.GroupModeration.by] mit [keys] (er selbst bzw. ein Gerät). */
    fun signModeration(m: Payload.GroupModeration, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, moderationMessage(m), random)

    /** Was [AdminCert.sig] signiert: feste Länge (Etikett, 16 + 32 + 32 Byte). */
    fun certMessage(groupId: String, admin: ByteArray, by: ByteArray): ByteArray {
        require(admin.size == KEY_SIZE && by.size == KEY_SIZE) { "Schlüssel 32 Byte" }
        return ADMIN_LABEL + idBytes(groupId) + admin + by
    }

    /** Signiert den Stand [u] als Admin [by] mit [keys] (by selbst oder ein Gerät von by). */
    fun signState(u: Payload.GroupUpdate, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, stateMessage(u, by), random)

    /** Wie [signState], nach Format 2 ([GroupAuthInfo.sig2]). */
    fun signState2(u: Payload.GroupUpdate, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, stateMessage2(u, by), random)

    /** Wie [signState], nach Format 3 ([GroupAuthInfo.sig3]). */
    fun signState3(u: Payload.GroupUpdate, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, stateMessage3(u, by), random)

    /** [by] ernennt [admin] – signiert mit [keys] (by selbst oder ein Gerät von by, das dann in [AdminCert.signer] steht). */
    fun cert(groupId: String, admin: ByteArray, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): AdminCert =
        AdminCert(
            admin = admin.copyOf(),
            by = by.copyOf(),
            signer = keys.publicKey.takeUnless { it.contentEquals(by) }?.copyOf(),
            sig = XEdDSA.sign(keys.privateKey, certMessage(groupId, admin, by), random),
        )
}
