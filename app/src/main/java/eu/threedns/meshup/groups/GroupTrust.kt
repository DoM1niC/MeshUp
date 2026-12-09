@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Was ein Gerät über die Vertrauensdaten einer Gruppe weiß (Tabelle group_trust, CBOR) – ohne Android.
 *
 * In Gruppen mit signierter ID: Gründer und Zufall der ID, die Ernennungen der Admins (für jeden Admin eine Kette bis zum
 * Gründer, soweit bekannt) und die Gerätelisten, die sie brauchen. Damit signiert das Gerät, sobald seine Identität Admin ist
 * (GroupAuth.sign). In allen Gruppen außerdem, wer den geltenden Stand gesetzt hat ([lastBy]), und vor wem schon gewarnt
 * wurde ([warned]) – für widersprüchliche Stände (GroupStateRules).
 */
@Serializable
data class GroupTrust(
    @ByteString val founder: ByteArray? = null,
    @ByteString val nonce: ByteArray? = null,
    val certs: List<AdminCert> = emptyList(),
    val lists: List<SignedDeviceList> = emptyList(),
    /** Admin (Konto bzw. Pseudonym, Hex), von dem der geltende Stand kam; null = unbekannt (vor dieser Version). */
    val lastBy: String? = null,
    /** Absender widersprüchlicher Stände, vor denen schon gewarnt wurde (Hex, höchstens [MAX_WARNED]). */
    val warned: List<String> = emptyList(),
    /**
     * MeshUp-Communitys: zuletzt geltender signierter Stand, kodiert (Codec, ohne Bilder und Geheimnis) – bei einer Gruppe einer
     * Community der Nachweis für Beitrittsanfragen über die Community (groups.CommunityRules.proofOf), bei einer Community ihr
     * Stand zum Weitergeben an neue Mitglieder, auch ohne selbst Admin zu sein. null = keiner.
     */
    @ByteString val state: ByteArray? = null,
    /**
     * Moderatoren (docs/gruppen-moderatoren.md): zuletzt angenommener, von einem Admin signierter Gruppenstand, kodiert (Codec,
     * ohne Bilder, Geheimnis und beigelegte Community) – ein Moderator legt ihn neuen Mitgliedern bei, damit sie die Gruppe
     * kennen (Payload.GroupModeration.state). null = keiner (ältere Version bzw. noch kein signierter Stand).
     */
    @ByteString val adminState: ByteArray? = null,
    /**
     * Von einem Moderator aufgenommen (docs/gruppen-moderatoren.md): wer (Hex) und mit welcher Version der Aktion. Die Gruppe
     * kennt dieses Gerät dann nur aus dem Stand, den der Moderator beilegte – bis ein Admin sie bestätigt
     * ([admissionOpen]), fragt es bei den Admins nach und nimmt deren Absage an. null = nicht so aufgenommen.
     */
    val admittedBy: String? = null,
    val admittedVersion: Long = 0,
) {
    /**
     * Steht die Bestätigung der Aufnahme durch einen Admin noch aus? [adminStateVersion] = Version des zuletzt angenommenen,
     * von einem Admin signierten Stands ([adminState]): Ist er älter als die Aufnahme, hat seither kein Admin etwas gesagt.
     */
    fun admissionOpen(adminStateVersion: Long?): Boolean = admittedBy != null && (adminStateVersion ?: 0) < admittedVersion

    /** Gründer und Zufall passen zur ID [groupId] – die Gruppe (bzw. mit [domain] die Community) hat signierte Stände. */
    fun anchored(groupId: String, domain: GroupAuth.Domain = GroupAuth.Domain.GROUP): Boolean = domain.binds(groupId, founder, nonce)

    /**
     * Vertrauensdaten aus einem angenommenen Stand ([auth], Admins [admins] als Hex) dazunehmen: Gründer und Zufall, falls
     * sie zur ID passen; Ernennungen und Gerätelisten vereinigt, dann auf das Nötige gekürzt ([pruned]).
     */
    fun adopt(groupId: String, auth: GroupAuthInfo?, admins: Set<String>, domain: GroupAuth.Domain = GroupAuth.Domain.GROUP): GroupTrust {
        if (auth == null || !domain.binds(groupId, auth.founder, auth.nonce)) return pruned(admins)
        // Gründer und Zufall stehen mit der ID fest – ein anderes Paar mit derselben ID gibt es praktisch nicht.
        val anchor = if (anchored(groupId, domain)) this else copy(founder = auth.founder.copyOf(), nonce = auth.nonce.copyOf())
        return anchor.copy(
            certs = auth.certs.take(GroupAuth.MAX_CERTS) + certs,
            lists = auth.lists.take(GroupAuth.MAX_LISTS) + lists,
        ).pruned(admins)
    }

    /**
     * Nur, was Ketten der Admins [admins] (Hex) tragen kann: Ernennungen, die von einem Admin aus rückwärts erreichbar sind
     * (ohne Signaturen zu prüfen – das tut GroupAuth beim Verwenden), je Ernennung einmal, vom Konto selbst signierte vor
     * denen eines Geräts; Gerätelisten nur der Konten, deren Geräte darin signiert haben, die neuesten zuerst.
     */
    fun pruned(admins: Set<String>): GroupTrust {
        val unique = certs.distinctBy { it.sig.toHex() }
            .sortedBy { if (it.signer == null) 0 else 1 }
            .distinctBy { it.admin.toHex() to it.by.toHex() }
        val byAdmin = unique.groupBy { it.admin.toHex() }
        val reached = LinkedHashSet<String>()
        val keep = LinkedHashSet<AdminCert>()
        val queue = ArrayDeque(admins)
        while (queue.isNotEmpty()) {
            val key = queue.removeFirst()
            if (!reached.add(key)) continue
            for (c in byAdmin[key].orEmpty()) {
                keep += c
                queue += c.by.toHex()
            }
        }
        val kept = keep.toList().take(GroupAuth.MAX_CERTS)
        val deviceAccounts = kept.filter { it.signer != null }.map { it.by.toHex() }.toSet()
        val keptLists = lists.distinctBy { it.sig.toHex() }
            .mapNotNull { l -> DeviceListCodec.decodeBody(l.body)?.let { it to l } }
            .filter { (body, _) -> body.account.toHex() in deviceAccounts }
            .sortedByDescending { (body, _) -> body.version }
            .map { it.second }
            .take(GroupAuth.MAX_LISTS)
        return copy(certs = kept, lists = keptLists)
    }

    /** Nur die Vertrauensdaten ohne Signatur – für die eigenen Geräte (Abgleich, Übergabe eines Pseudonyms). */
    fun info(): GroupAuthInfo? {
        val f = founder ?: return null
        val n = nonce ?: return null
        return GroupAuthInfo(founder = f, nonce = n, certs = certs, lists = lists)
    }

    /** Vor [key] gewarnt (höchstens [MAX_WARNED] merken). */
    fun warnedAbout(key: String): GroupTrust = copy(warned = (warned - key + key).takeLast(MAX_WARNED))

    fun encode(): ByteArray = cbor.encodeToByteArray(serializer(), this)

    companion object {
        const val MAX_WARNED = 32

        private val cbor = Cbor { ignoreUnknownKeys = true }

        /** null bei fehlenden oder kaputten Daten. */
        fun decode(bytes: ByteArray?): GroupTrust? =
            bytes?.takeIf { it.isNotEmpty() }?.let { runCatching { cbor.decodeFromByteArray(serializer(), it) }.getOrNull() }
    }
}
