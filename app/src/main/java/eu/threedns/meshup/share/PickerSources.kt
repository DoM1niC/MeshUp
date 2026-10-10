package eu.threedns.meshup.share

import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.util.Strings

/**
 * Was „Senden an …“ und „Weiterleiten“ in der App (ui/chat/ChatPicker, ui/networks/NetPicker) und am Computer
 * (desktop/DesktopApi, „forwardTargets“ ab Stufe 15) gleich brauchen – ohne Compose.
 */
object PickerSources {
    /**
     * Gewählte Ziele zu Chats ([TargetChats]): bestehende Chats (auch ein inzwischen entstandener Einzelchat im Netz),
     * Kontakte im Netz ohne Chat über die Bridge (create_dm, höchstens [Networks.PICKER_START_TIMEOUT_MS] – sonst
     * „WhatsApp-Bridge antwortet nicht“), MeshUp-Kontakte ohne Chat hier.
     */
    suspend fun resolve(repo: ChatRepository, db: AppDatabase, ids: List<String>, targets: List<ChatTarget>): ResolvedTargets =
        TargetChats.resolve(
            ids,
            targets.associateBy { it.id },
            existing = { id -> repo.getConversation(id)?.id ?: id.takeIf { NetIds.isExternal(it) }?.let { db.net().chatWith(it)?.id } },
            startNet = { p ->
                repo.networks?.startChat(p.bridgeKey, p.network, p.identifier, p.name, timeoutMs = Networks.PICKER_START_TIMEOUT_MS)
                    ?: Result.failure(IllegalStateException(Strings.get(R.string.net_error_no_answer)))
            },
            startMesh = { id -> repo.startChat(id) },
        )

    /**
     * Netz-Teil einer Auswahl ([NetPicks]) aus der Kontaktliste des Netzes ([book], NetContactBook) und den bekannten
     * Kontakten im Netz ([ext], für Nummer und Bild der Einzelchats). Ohne gekoppelte Bridge ([paired] leer):
     * [NetPicks.NONE] – dann sieht die Auswahl aus wie ohne Netze.
     */
    fun netPicks(
        paired: Set<String>,
        book: List<Networks.NetContact>,
        ext: List<ExtContactEntity>,
        identifiersOf: (ExtContactEntity) -> List<String>,
        names: Map<String, String>,
        generic: String,
        formatPhone: (String) -> String,
    ): NetPicks {
        if (paired.isEmpty()) return NetPicks.NONE
        val byId = ext.associateBy { it.id }
        val peers = ext.associate { x ->
            val phones = phonesOf(identifiersOf(x))
            x.id to NetPerson(x.id, x.bridgeKey, x.network, x.name.orEmpty(), phones, x.avatarPath, phones.firstOrNull() ?: x.remoteUserId)
        }
        val people = book.map { c ->
            NetPerson(c.id, c.bridgeKey, c.network, c.name, phonesOf(c.identifiers), byId[c.id]?.avatarPath, c.identifier, c.favorite)
        }
        return NetPicks(people, peers, names, generic, formatPhone, paired)
    }

    /** Telefonnummern aus Kennungen im Netz („tel:+49…“), ohne „tel:“. */
    fun phonesOf(identifiers: List<String>): List<String> =
        identifiers.filter { it.startsWith("tel:") }.map { it.removePrefix("tel:") }.filter { it.isNotBlank() }

    /**
     * Telefonnummer lesbar („+49 170 1234567“) – nach den Regeln des Landes des Geräts. Gemerkt: Eine Auswahl formatiert
     * die Nummern aller Kontakte im Netz, und das kostet je Nummer spürbar.
     */
    fun readablePhone(number: String): String {
        val country = java.util.Locale.getDefault().country
        val key = "$country|$number"
        readable.get(key)?.let { return it }
        val text = runCatching { android.telephony.PhoneNumberUtils.formatNumber(number, country) }.getOrNull()?.takeIf { it.isNotBlank() } ?: number
        readable.put(key, text)
        return text
    }

    private val readable = android.util.LruCache<String, String>(4096)
}
