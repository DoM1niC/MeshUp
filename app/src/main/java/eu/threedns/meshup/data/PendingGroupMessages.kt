package eu.threedns.meshup.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Was mit einer Gruppennachricht geschieht, die hier ankommt (data.IncomingHandler.onMessage). Gespeichert – und damit
 * benachrichtigt – wird nur, was im Chat stehen darf: in einer Gruppe mit gültigem Stand, von einem ihrer Mitglieder.
 * Fehlt dafür noch der Gruppenstand, wartet die Nachricht ([PendingGroupMessages]):
 *
 * - Ein neues Mitglied schreibt sofort nach dem Beitritt; sein Umschlag kommt hier vor dem Gruppenstand des Admins an
 *   (etwa direkt über WLAN, der Stand über den Mesh-Node oder erst, wenn der Admin wieder erreichbar ist).
 * - Man wurde selbst gerade hinzugefügt bzw. wartet nach dem Einladungslink auf Aufnahme, und andere Mitglieder schreiben
 *   schon, bevor der erste Gruppenstand da ist.
 *
 * Früher wurde im ersten Fall still verworfen (die Nachricht fehlte für immer) und im zweiten jeder angenommen, der die
 * Gruppen-ID kannte – auch in einer Gruppe, deren Beitritt abgelehnt wurde oder deren Admin man nicht aufnehmen lässt.
 */
object GroupArrival {
    enum class Action {
        /** Im Chat speichern (und, wenn er nicht offen ist, benachrichtigen). */
        STORE,

        /** Zurückhalten, bis ein Gruppenstand den Absender als Mitglied nennt – ohne Benachrichtigung. */
        HOLD,

        /** Verwerfen: falsche Identität, gesperrt oder für ein Pseudonym ohne seine Gruppe. */
        DROP,
    }

    /**
     * [known] = die Gruppe gibt es hier; [ours] = als Gruppe mit [self] als eigener Identität; [banned]/[member] = der
     * Absender laut Gruppenstand; [version] = Version des Gruppenstands (≤ 0: noch keiner – Platzhalter nach dem Link bzw.
     * abgelehnt); [main] = an die Hauptidentität (Pseudonyme gibt es nur mit ihrer Gruppe, die beim Beitritt entsteht).
     * [announce] = in der Gruppe senden nur Admins (MeshUp-Communitys, Format 2), [admin] = der Absender ist dort Admin –
     * Nachrichten anderer Mitglieder fallen dann weg (groups.CommunityRules.mayPost).
     */
    fun decide(
        known: Boolean,
        ours: Boolean,
        banned: Boolean,
        member: Boolean,
        version: Long,
        main: Boolean,
        announce: Boolean = false,
        admin: Boolean = false,
    ): Action = when {
        !known -> if (main) Action.HOLD else Action.DROP
        !ours || banned -> Action.DROP
        member && version > 0L -> if (eu.threedns.meshup.groups.CommunityRules.mayPost(announce, admin)) Action.STORE else Action.DROP
        else -> Action.HOLD
    }
}

/**
 * Gruppennachrichten, die vor dem passenden Gruppenstand ankamen ([GroupArrival.Action.HOLD]). Ein Gruppenstand, der den
 * Absender als Mitglied nennt, übernimmt sie ([take]) – erst dann stehen sie im Chat, und erst dann wird benachrichtigt,
 * sofern sie noch frisch sind ([notifies]). Wird der Absender nie Mitglied, fallen sie nach [maxAgeMs] still heraus.
 * Höchstens [maxEntries] Nachrichten, [maxPerSender] je Gruppe und Absender und [maxBytes] zusammen – die ältesten zuerst.
 *
 * Reine Logik ohne Android (PendingGroupMessagesTest); [encode]/[decode] für eine Datei, damit das Zurückgehaltene einen
 * Neustart der App übersteht – der Umschlag ist beim Absender da schon quittiert, er kommt nicht noch einmal.
 */
class PendingGroupMessages(
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxPerSender: Int = MAX_PER_SENDER,
    private val maxBytes: Long = MAX_BYTES,
) {
    /**
     * [senderKey]: Absender (Konto bzw. Pseudonym), [self]: eigene Identität, an die sie ging; [payload]: die Nachricht so,
     * wie sie kam (Codec, mit „Einmal ansehen“); [receivedAt]: eigene Uhr; [quiet]: nachgeliefert, nie benachrichtigen.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    class Entry(
        val groupId: String,
        val senderKey: String,
        val self: String,
        val messageId: String,
        @ByteString val payload: ByteArray,
        val receivedAt: Long,
        val quiet: Boolean = false,
    ) {
        fun sameMessage(other: Entry): Boolean = groupId == other.groupId && senderKey == other.senderKey && messageId == other.messageId
    }

    /** In der Reihenfolge des Eintreffens. */
    private val entries = ArrayList<Entry>()

    val size: Int
        @Synchronized get() = entries.size

    /** Belegte Bytes (nur die Nachrichten). */
    val bytes: Long
        @Synchronized get() = entries.sumOf { it.payload.size.toLong() }

    @Synchronized
    fun isEmpty(): Boolean = entries.isEmpty()

    /** Zurückhalten; dieselbe Nachricht noch einmal ersetzt die frühere. false = zu groß für den ganzen Puffer. */
    @Synchronized
    fun add(entry: Entry, now: Long): Boolean {
        prune(now)
        if (entry.payload.size > maxBytes) return false
        entries.removeAll { it.sameMessage(entry) }
        entries += entry
        // Je Gruppe und Absender höchstens so viele – sonst verdrängte einer, der die Gruppen-ID kennt, alle anderen.
        val same = entries.filter { it.groupId == entry.groupId && it.senderKey == entry.senderKey }
        if (same.size > maxPerSender) entries.removeAll(same.take(same.size - maxPerSender).toSet())
        while (entries.size > maxEntries) entries.removeAt(0)
        var total = entries.sumOf { it.payload.size.toLong() }
        while (total > maxBytes && entries.isNotEmpty()) total -= entries.removeAt(0).payload.size
        return true
    }

    /**
     * Was in Gruppe [groupId] an [self] ging und jetzt übernommen werden darf: von [members]; was von [banned] kam, fällt
     * weg. Beides wird herausgenommen, der Rest wartet weiter. In der Reihenfolge des Eintreffens.
     */
    @Synchronized
    fun take(groupId: String, self: String, members: Set<String>, banned: Set<String>, now: Long): List<Entry> {
        prune(now)
        val ready = ArrayList<Entry>()
        val it = entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.groupId != groupId || e.self != self) continue
            when (e.senderKey) {
                in banned -> it.remove()
                in members -> {
                    ready += e
                    it.remove()
                }
            }
        }
        return ready
    }

    /** Der Absender hat Nachrichten gelöscht, bevor sie übernommen waren; true, wenn eine davon wartete. */
    @Synchronized
    fun remove(senderKey: String, messageIds: Collection<String>): Boolean {
        if (messageIds.isEmpty()) return false
        val ids = messageIds.toSet()
        return entries.removeAll { it.senderKey == senderKey && it.messageId in ids }
    }

    /** Zu alte vergessen; true, wenn sich etwas geändert hat. */
    @Synchronized
    fun prune(now: Long): Boolean = entries.removeAll { now - it.receivedAt > maxAgeMs }

    /** Für die Datei; leer = nichts zurückgehalten. */
    @Synchronized
    fun encode(): ByteArray = if (entries.isEmpty()) ByteArray(0) else cbor.encodeToByteArray(serializer, entries)

    companion object {
        /** So lange wartet eine Nachricht auf den Gruppenstand (wie lange ein Umschlag unterwegs sein kann). */
        const val MAX_AGE_MS = 14 * 24 * 3600_000L

        /** Übernommen wird immer; benachrichtigt nur, was höchstens so lange zurückgehalten war. */
        const val NOTIFY_WINDOW_MS = 3600_000L

        const val MAX_ENTRIES = 200
        const val MAX_PER_SENDER = 50

        /** Zusammen höchstens so viel (ein Umschlag hat höchstens 768 KB). */
        const val MAX_BYTES = 8L * 1024 * 1024

        /** Benachrichtigt die übernommene Nachricht [e]? Nicht nachgeliefert und noch frisch. */
        fun notifies(e: Entry, now: Long): Boolean = !e.quiet && now - e.receivedAt <= NOTIFY_WINDOW_MS

        @OptIn(ExperimentalSerializationApi::class)
        private val cbor = Cbor { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(Entry.serializer())

        /** Aus der Datei; kaputt oder leer = nichts zurückgehalten. Zu alte fallen gleich heraus. */
        fun decode(
            data: ByteArray?,
            now: Long,
            maxAgeMs: Long = MAX_AGE_MS,
            maxEntries: Int = MAX_ENTRIES,
            maxPerSender: Int = MAX_PER_SENDER,
            maxBytes: Long = MAX_BYTES,
        ): PendingGroupMessages {
            val p = PendingGroupMessages(maxAgeMs, maxEntries, maxPerSender, maxBytes)
            val list = data?.takeIf { it.isNotEmpty() }?.let { runCatching { cbor.decodeFromByteArray(serializer, it) }.getOrNull() }.orEmpty()
            list.forEach { p.add(it, now) }
            p.prune(now)
            return p
        }
    }
}
