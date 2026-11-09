@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh.protocol

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor

/**
 * Signierte Stände einer MeshUp-Community ([Payload.CommunityUpdate], docs/communities-meshup.md) – Format, Kodierung und
 * Signaturen ohne Regeln, wie [GroupStateCodec] für Gruppen. Geprüft und erzeugt wird in groups.GroupAuth.
 *
 * Die ID bindet den Gründer F und einen Zufall n wie bei Gruppen, nur mit eigenem Etikett:
 *
 *     ID = SHA-256("MeshUp-community-id/1" ‖ F ‖ n)[0..16) als UUID Version 8
 *
 * Admin B signiert jeden Stand, die Ernennungen führen bis zum Gründer:
 *
 *     sig  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-community-state/1" ‖ body)
 *     body = kanonisches CBOR {format, communityId, version, by, name, description, admins: [{key, name, nodes}],
 *            announcement, groups: [{groupId, name, admins, members}], avatarHash}
 *     cert = XEdDSA(X bzw. ein Gerät von X, "MeshUp-community-admin/1" ‖ ID ‖ admin ‖ X)
 *
 * Die Etiketten unterscheiden sich von denen der Gruppen (und keins ist Anfang eines anderen) – eine Ernennung in einer Gruppe
 * taugt nie für eine Community. Das Einladungsgeheimnis ist das der Ankündigungsgruppe; Bild-Bytes stehen nicht im Body.
 *
 * Format 2 (seit DB 55, wie bei Gruppen eine zweite Signatur [GroupAuthInfo.sig2]):
 *
 *     sig2  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-community-state/2" ‖ body2)
 *     body2 = kanonisches CBOR {format: 2, …wie body…, groups: [{groupId, name, admins, members, avatarHash}], dissolved}
 *
 * sig über Format 1 bleibt (ältere Versionen prüfen nur sie); trägt ein Stand ein Feld von Format 2 ([needsFormat2]), muss auch
 * sig2 stimmen.
 */
@Serializable
internal data class CommunityStateGroup(val groupId: String, val name: String, val admins: List<ByteArray>, val members: Int)

/** Gruppe in Format 2: dazu die Prüfsumme ihres Vorschaubilds. */
@Serializable
internal data class CommunityStateGroup2(val groupId: String, val name: String, val admins: List<ByteArray>, val members: Int, val avatarHash: ByteArray?)

@Serializable
internal data class CommunityStateBody2(
    val format: Int,
    val communityId: String,
    val version: Long,
    val by: ByteArray,
    val name: String,
    val description: String?,
    val admins: List<GroupStateMember>,
    val announcement: String,
    val groups: List<CommunityStateGroup2>,
    val avatarHash: ByteArray?,
    val dissolved: Boolean,
)

@Serializable
internal data class CommunityStateBody(
    val format: Int,
    val communityId: String,
    val version: Long,
    val by: ByteArray,
    val name: String,
    val description: String?,
    val admins: List<GroupStateMember>,
    val announcement: String,
    val groups: List<CommunityStateGroup>,
    val avatarHash: ByteArray?,
)

object CommunityCodec {
    const val FORMAT = 1
    const val FORMAT_2 = 2

    /** Größtes Vorschaubild einer Gruppe im Stand ([CommunityGroupInfo.avatar]): ein kleines JPEG (96 × 96). */
    const val MAX_GROUP_THUMB_BYTES = 4 * 1024

    /** Höchstens so viele Bytes Vorschaubilder je Stand – der Rest kommt nur mit Hash (der Stand passt so in einen Umschlag). */
    const val MAX_GROUP_THUMBS_TOTAL = 120 * 1024

    /** Höchstens so viele Gruppen (ohne Ankündigungsgruppe) je Community – der Stand passt so sicher in einen Umschlag. */
    const val MAX_GROUPS = 50

    /** Höchstens so viele Admins je Community (und Admins je Gruppe im Stand). */
    const val MAX_ADMINS = 32
    const val MAX_GROUP_ADMINS = 8

    private val ID_LABEL = "MeshUp-community-id/1".toByteArray(Charsets.UTF_8)
    private val STATE_LABEL = "MeshUp-community-state/1".toByteArray(Charsets.UTF_8)
    private val STATE_LABEL_2 = "MeshUp-community-state/2".toByteArray(Charsets.UTF_8)
    private val ADMIN_LABEL = "MeshUp-community-admin/1".toByteArray(Charsets.UTF_8)

    private val cbor = Cbor {
        encodeDefaults = true
        useDefiniteLengthEncoding = true
        alwaysUseByteString = true
    }

    /** ID einer neuen Community mit Gründer [founder] und Zufall [nonce] (UUID Version 8 wie Gruppen-IDs). */
    fun communityId(founder: ByteArray, nonce: ByteArray): String {
        require(founder.size == GroupStateCodec.KEY_SIZE && nonce.size == GroupStateCodec.NONCE_SIZE) { "Gründer 32 Byte, Zufall 16 Byte" }
        val b = Crypto.sha256(ID_LABEL, founder, nonce).copyOf(16)
        b[6] = ((b[6].toInt() and 0x0f) or 0x80).toByte()
        b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
        val hex = b.toHex()
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    /** Taugt [id] als Community-ID (UUID Version 8)? Ob sie den Gründer bindet, prüft [binds]. */
    fun isValidId(id: String): Boolean = GroupStateCodec.isSignedId(id)

    fun binds(communityId: String, founder: ByteArray?, nonce: ByteArray?): Boolean =
        founder != null && nonce != null && founder.size == GroupStateCodec.KEY_SIZE && nonce.size == GroupStateCodec.NONCE_SIZE &&
            communityId(founder, nonce) == communityId

    /** Kanonischer Body des Stands [c], gesetzt von Admin [by]: Admins und Gruppen sortiert, ohne Bild-Bytes und [Payload.CommunityUpdate.auth]. */
    fun body(c: Payload.CommunityUpdate, by: ByteArray): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = CommunityStateBody(
            format = FORMAT,
            communityId = c.communityId,
            version = c.version,
            by = by,
            name = c.name,
            description = c.description,
            admins = c.admins.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            announcement = c.announcement,
            groups = c.groups.map { CommunityStateGroup(it.groupId, it.name, it.admins.sortedWith(order), it.members) }.sortedBy { it.groupId },
            avatarHash = c.avatarHash,
        )
        return cbor.encodeToByteArray(CommunityStateBody.serializer(), body)
    }

    /** Was [GroupAuthInfo.sig] eines Community-Stands signiert. */
    fun stateMessage(c: Payload.CommunityUpdate, by: ByteArray): ByteArray = STATE_LABEL + body(c, by)

    /** Trägt der Stand etwas aus Format 2 (aufgelöst, Vorschaubilder der Gruppen, sig2)? Dann muss sig2 stimmen. */
    fun needsFormat2(c: Payload.CommunityUpdate): Boolean = c.dissolved || c.groups.any { it.avatarHash != null } || c.auth?.sig2 != null

    /** Kanonischer Body nach Format 2 (wie [body], dazu Vorschaubilder der Gruppen und „aufgelöst“). */
    fun body2(c: Payload.CommunityUpdate, by: ByteArray): ByteArray {
        val order = Comparator<ByteArray>(DeviceListCodec::compareBytes)
        val body = CommunityStateBody2(
            format = FORMAT_2,
            communityId = c.communityId,
            version = c.version,
            by = by,
            name = c.name,
            description = c.description,
            admins = c.admins.map { GroupStateMember(it.key, it.name, it.nodes) }.sortedWith { a, b -> order.compare(a.key, b.key) },
            announcement = c.announcement,
            groups = c.groups.map { CommunityStateGroup2(it.groupId, it.name, it.admins.sortedWith(order), it.members, it.avatarHash) }.sortedBy { it.groupId },
            avatarHash = c.avatarHash,
            dissolved = c.dissolved,
        )
        return cbor.encodeToByteArray(CommunityStateBody2.serializer(), body)
    }

    /** Was [GroupAuthInfo.sig2] eines Community-Stands signiert. */
    fun stateMessage2(c: Payload.CommunityUpdate, by: ByteArray): ByteArray = STATE_LABEL_2 + body2(c, by)

    fun signState2(c: Payload.CommunityUpdate, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, stateMessage2(c, by), random)

    /** Was [AdminCert.sig] in einer Community signiert: feste Länge (Etikett, 16 + 32 + 32 Byte). */
    fun certMessage(communityId: String, admin: ByteArray, by: ByteArray): ByteArray {
        require(admin.size == GroupStateCodec.KEY_SIZE && by.size == GroupStateCodec.KEY_SIZE) { "Schlüssel 32 Byte" }
        return ADMIN_LABEL + GroupStateCodec.idBytes(communityId) + admin + by
    }

    fun signState(c: Payload.CommunityUpdate, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): ByteArray =
        XEdDSA.sign(keys.privateKey, stateMessage(c, by), random)

    /** [by] ernennt [admin] zum Admin der Community – signiert mit [keys] (by selbst oder ein Gerät von by). */
    fun cert(communityId: String, admin: ByteArray, by: ByteArray, keys: KeyPair, random: ByteArray = Crypto.randomBytes(64)): AdminCert =
        AdminCert(
            admin = admin.copyOf(),
            by = by.copyOf(),
            signer = keys.publicKey.takeUnless { it.contentEquals(by) }?.copyOf(),
            sig = XEdDSA.sign(keys.privateKey, certMessage(communityId, admin, by), random),
        )

    /** Der Stand ohne Bild-Bytes (auch die Vorschaubilder der Gruppen) – zum Speichern bzw. als Teil eines Gruppenstands. */
    fun bare(c: Payload.CommunityUpdate): Payload.CommunityUpdate =
        c.copy(avatar = null, groups = c.groups.map { if (it.avatar != null) it.copy(avatar = null) else it })
}
