package eu.threedns.meshup.data

import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.NetIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * „Zuletzt online“ über das Postfach am Mesh-Node: Direkt geht der eigene Stand nur über eine Verbindung (PresenceSignal) – mit
 * Push schläft die App aber im Hintergrund, und zwei schlafende Handys verbinden sich erst, wenn eine Nachricht wartet. Kontakte
 * sähen dann bis zur nächsten Nachricht einen alten Stand. Deshalb legt die App beim Schließen ([closed]) ihren Stand als kleinen
 * Hinweis ([Payload.LastSeen]) in die Postfächer der gespeicherten Kontakte und der Gegenüber der letzten Einzelchats, die ihn
 * sehen dürfen; die holen ihn beim nächsten Öffnen ab – ohne dass jemand schreiben muss.
 *
 * Billig gehalten: höchstens [SeenNoteRules.MAX_CONTACTS] Kontakte, frühestens alle [SeenNoteRules.MIN_GAP_MS], nie ein Weckruf und
 * kein Tunnel ihretwegen ([Outbox.SEEN_TAG]); je Empfänger nur der neueste – hier im Speicher wie im Postfach (Platz „seen“, nur an
 * Nodes, die Plätze kennen). Wer ihn nicht mehr sehen darf (Datenschutz, blockiert), bekommt einmal „nicht mehr sichtbar“ (0), das
 * den alten im Postfach ersetzt – dafür merkt sich [prefs], wem wann einer ging.
 */
class SeenNotes(
    private val db: AppDatabase,
    private val outbox: Outbox,
    private val settings: SettingsRepository,
    private val identities: Identities,
    private val deviceLists: DeviceLists,
    private val peerNodes: PeerNodes,
    private val presence: AppPresence,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val notifiedSerializer = MapSerializer(String.serializer(), Long.serializer())

    /** Die App ist eben in den Hintergrund gegangen. */
    fun closed() {
        scope.launch { runCatching { send() }.onFailure { Log.w(TAG, "Zuletzt online ins Postfach", it) } }
    }

    private suspend fun send() = lock.withLock {
        val s = settings.settings.value
        if (!s.onboarded || !s.meshNodesEnabled || !s.mailboxEnabled) return@withLock
        val at = presence.lastActive.takeIf { it > 0 } ?: return@withLock
        val now = System.currentTimeMillis()
        val notified = loadNotified()
        val round = SeenNoteRules.round(prefs.getLong(KEY_ROUND, 0), now)
        val recent = if (round) recentWithMailbox(now) else emptyList()
        val allowed = (recent + notified.keys).filterTo(HashSet()) { outbox.visibleTo(it, s.lastSeenVisibility) }
        val plan = SeenNoteRules.plan(recent, allowed, notified, now, round)
        val ids = mutableListOf<String>()
        plan.visible.forEach { ids += note(it, at) }
        // Über das Hauptgerät ginge der Hinweis als seiner – dann eben keiner.
        plan.hidden.filterNot { outbox.needsRelay(it) }.forEach { ids += note(it, 0) }
        prefs.edit {
            putString(KEY_NOTIFIED, json.encodeToString(notifiedSerializer, plan.notified))
            if (round) putLong(KEY_ROUND, now)
        }
        if (ids.isEmpty()) return@withLock
        outbox.announce(ids)
        Log.i(TAG, "Zuletzt online ins Postfach: ${plan.visible.size} Kontakt(e)${if (plan.hidden.isNotEmpty()) ", ${plan.hidden.size}× nicht mehr sichtbar" else ""}")
    }

    /**
     * Gespeicherte Kontakte und Gegenüber der letzten Einzelchats, die ein Postfach nennen – ohne Bridges, eigene Konten und solche,
     * die nur übers Hauptgerät gehen.
     */
    private suspend fun recentWithMailbox(now: Long): List<String> {
        val bridges = db.net().bridges().mapTo(HashSet()) { it.key }
        val withMailbox = peerNodes.keysWithMailboxes().toHashSet()
        return db.contacts().seenNoteTargets(now - SeenNoteRules.RECENT_MS, SeenNoteRules.MAX_CONTACTS * 2).filter { key ->
            NetIds.isKey(key) && key !in bridges && !identities.isMine(key) && !outbox.needsRelay(key) &&
                (key in withMailbox || deviceLists.targetsFor(key).keys.any { it in withMailbox })
        }
    }

    /** Neuer Hinweis an [key] – der bisherige, noch nicht zugestellte fällt weg. */
    private suspend fun note(key: String, at: Long): List<String> {
        db.envelopes().deleteOwnTagged(Outbox.SEEN_TAG, key)
        return outbox.seal(key, Payload.LastSeen(at), messageId = Outbox.SEEN_TAG, ttlMillis = SeenNoteRules.KEEP_MS)
    }

    private fun loadNotified(): Map<String, Long> =
        prefs.getString(KEY_NOTIFIED, null)?.let { runCatching { json.decodeFromString(notifiedSerializer, it) }.getOrNull() }.orEmpty()

    companion object {
        private const val TAG = "SeenNotes"

        /** SharedPreferences dieses Moduls. */
        const val PREFS = "seen_notes"
        private const val KEY_NOTIFIED = "notified"
        private const val KEY_ROUND = "round"
    }
}

/** Regeln für [SeenNotes] ohne Android (getestet). */
object SeenNoteRules {
    private const val DAY_MS = 24 * 3600_000L

    /** Nicht gespeicherte Gegenüber zählen, solange ihr Einzelchat in dieser Zeit aktiv war (gespeicherte Kontakte immer). */
    const val RECENT_MS = 30 * DAY_MS

    /**
     * Höchstens so viele Kontakte je Runde – jeder Hinweis ist eine Ablage am Node (der nimmt 60 je Minute und Verbindung; Nachrichten
     * legt mesh.Mailbox vor den Hinweisen ab).
     */
    const val MAX_CONTACTS = 50

    /** Frühestens so bald wieder eine Runde (Öffnen und Schließen kurz hintereinander). */
    const val MIN_GAP_MS = 2 * 60_000L

    /** So lange liegt ein Hinweis höchstens im Postfach (der Node bewahrt 7 Tage auf) – so lange gilt er als „geschickt“. */
    const val KEEP_MS = 7 * DAY_MS

    /**
     * [visible] bekommen den eigenen Stand, [hidden] „nicht mehr sichtbar“ (0) – sie bekamen einen, dürfen ihn aber nicht mehr
     * sehen. [notified] = wem wann zuletzt einer ging (danach zu merken).
     */
    data class Plan(val visible: List<String>, val hidden: List<String>, val notified: Map<String, Long>)

    /**
     * [recent] = Kontakte und Gegenüber der letzten Einzelchats (jüngste zuerst, schon auf erreichbare beschränkt), [allowed] = wer „zuletzt
     * online“ jetzt sehen darf, [notified] = wem wann zuletzt ein Hinweis ging. Ohne [round] (zu kurz nach der letzten Runde)
     * gehen nur die „nicht mehr sichtbar“-Hinweise raus – die dulden keinen Aufschub.
     */
    fun plan(recent: List<String>, allowed: Set<String>, notified: Map<String, Long>, now: Long, round: Boolean): Plan {
        val kept = notified.filterValues { now - it in 0 until KEEP_MS }
        val hidden = kept.keys.filterNot { it in allowed }.sorted()
        val visible = if (round) recent.distinct().filter { it in allowed }.take(MAX_CONTACTS) else emptyList()
        return Plan(visible, hidden, kept - hidden.toSet() + visible.associateWith { now })
    }

    /** Ist eine neue Runde dran? Auch nach einer zurückgestellten Uhr. */
    fun round(last: Long, now: Long): Boolean = last <= 0 || now < last || now - last >= MIN_GAP_MS
}
