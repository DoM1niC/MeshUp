package eu.threedns.meshup.share

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.util.Log
import androidx.core.app.Person
import androidx.core.content.FileProvider
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ShortcutRow
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.components.AvatarBitmaps
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Ein Chat, wie er als Shortcut erscheint. */
data class ShortcutSpec(
    val conversationId: String,
    val title: String,
    val avatarPath: String?,
    val group: Boolean,
    val peerKey: String?,
    /** Einzelchat in einem anderen Netz: x:-ID des Kontakts (für ein fehlendes Profilbild). */
    val netPeer: String? = null,
    /**
     * Die Bilddatei unter [avatarPath] ist da (und nicht leer). Teil der Signatur: Fehlte sie beim Zeichnen des Symbols, kam
     * es mit Initialen in den Zwischenspeicher – und blieb so, wenn das Bild später unter demselben Pfad ankam (etwa nach
     * einer verlorenen Datei neu geholt). So steht im Teilen-Menü dann das Foto.
     */
    val avatarReady: Boolean = false,
) {
    val id: String get() = ConversationShortcuts.idFor(conversationId)
}

/** Welche Chats Shortcuts bekommen – rein, damit es prüfbar bleibt. */
object ShortcutPicks {
    /**
     * Darf dieser Chat als Shortcut, in Direct Share oder in Widgets erscheinen? Nie: Pseudonym-Chats
     * (anonyme Gruppen – sie dürfen nicht mit der echten Identität verknüpft sichtbar werden),
     * gesperrte Chats (data.ChatLocks), blockierte Kontakte und Gruppen, die man verlassen hat. Netz-Gruppen (Netz-Chat ohne
     * Gegenüber) wie Gruppen.
     */
    fun eligible(row: ChatListRow, blocked: Set<String>): Boolean = eligible(row.conversation, blocked)

    fun eligible(c: ConversationEntity, blocked: Set<String>): Boolean = when {
        c.selfKey != null -> false
        c.locked -> false
        c.type == ConversationType.GROUP -> c.active
        c.type == ConversationType.NETWORK && c.peerKey == null -> c.active
        else -> c.peerKey != null && c.peerKey !in blocked
    }

    /**
     * Höchstens [limit] Chats mit Nachrichten: vorn die, in die man selbst zuletzt geschrieben bzw. angerufen hat ([lastOwn],
     * neueste zuerst – wie „Zuletzt kontaktiert“ in ChatTargets), danach zum Auffüllen die mit der neuesten Aktivität. So
     * verdrängt eine laute Gruppe, in der nur andere schreiben, niemanden, dem man eben geschrieben hat.
     */
    fun pick(rows: List<ChatListRow>, blocked: Set<String>, limit: Int, lastOwn: Map<String, Long> = emptyMap()): List<ChatListRow> =
        pickBy(rows, blocked, limit, lastOwn) { it.conversation }

    /** Wie [pick] für beliebige Zeilen mit Chat ([conversation]) – etwa die schlanken der Shortcuts (ShortcutRow). */
    fun <T> pickBy(rows: List<T>, blocked: Set<String>, limit: Int, lastOwn: Map<String, Long> = emptyMap(), conversation: (T) -> ConversationEntity): List<T> =
        rows.filter { eligible(conversation(it), blocked) && conversation(it).lastMessageId != null }
            .sortedWith(compareByDescending<T> { lastOwn[conversation(it).id] ?: 0L }.thenByDescending { conversation(it).lastActivity })
            .take(limit)

    /**
     * In welche der Chats [picks] wurde seit dem letzten Melden ([reported], ms) selbst geschrieben? Neueste zuerst: Android zählt
     * nur eine Meldung alle paar Sekunden. Zeiten aus der Zukunft (falsche Uhr) zählen nicht – sie gälten sonst immer als neu.
     */
    fun justWritten(picks: List<String>, lastOwn: Map<String, Long>, reported: Long, now: Long): List<String> =
        picks.filter { (lastOwn[it] ?: 0L) in (reported + 1)..now }.sortedByDescending { lastOwn[it] }

    /** Gesperrte Gegenüber aus den schlanken Zeilen der Shortcuts. */
    fun blocked(rows: List<ShortcutRow>): Set<String> = rows.filter { it.peerBlocked }.mapNotNullTo(HashSet()) { it.conversation.peerKey }
}

/**
 * App-Shortcuts und Direct Share: die Chats (Kontakte und Gruppen), in die man selbst zuletzt geschrieben hat
 * ([ShortcutPicks.pick]), als langlebige Konversations-Shortcuts mit rundem Profilbild (adaptives Symbol), [LocusIdCompat]
 * und [Person]. Langes Drücken aufs App-Symbol zeigt sie, im Teilen-Menü von Android stehen sie als direkte
 * Ziele; Nachrichten-Benachrichtigungen verweisen auf sie ([shortcutFor]).
 *
 * Im Teilen-Menü stehen nur die ausgewählten: Nur sie tragen [SHARE_CATEGORY]. Android kennt daneben die Unterhaltungen aus
 * Benachrichtigungen (zwischengespeichert) und gibt ihnen fest Rang 0 (ShortcutPackage.adjustRanks) – mit der Kategorie
 * stünde jede Gruppe, die sich meldet, neben bzw. vor dem Chat, in den man eben geschrieben hat. Eigene Nachrichten meldet
 * [reportWritten] als Nutzung: Geräte, die Teilen-Ziele nach Nutzung ordnen (etwa Pixel), richten sich danach.
 *
 * Aktualisiert wird gedrosselt aus einer schlanken Abfrage der Chats (ohne letzte Nachricht – sie läuft nicht bei jeder
 * Nachricht neu, ConversationDao.observeShortcutRows) – nur, wenn sich Auswahl, Reihenfolge, Name oder Bild ändern. Der
 * gemeldete Stand bleibt über Neustarts des Prozesses gespeichert ([PREFS]): Sonst meldete jeder Start im Hintergrund (Push,
 * Wecker, Abgleich) alle Shortcuts neu, und Android schriebe jedes Mal seine Shortcut-Datei. Gelöschte Chats verschwinden
 * auch aus dem Zwischenspeicher von Android; ein auf den Startbildschirm gezogener Shortcut wird deaktiviert („Chat gelöscht“).
 *
 * Symbole von Chats außerhalb der Auswahl werden weiter gebraucht: für angeheftete Shortcuts und Benachrichtigungen, und
 * manche Hersteller (etwa OxygenOS) merken sich Ziele des Teilen-Menüs samt Symbol-Adresse in ihren Vorschlägen. Das Symbol
 * liest es über die Adresse von damals. Bis hierher löschte [cleanIcons] alle Symbole außerhalb der letzten fünf nach
 * 24 Stunden – im Teilen-Menü stand dann ein leerer grauer Kreis, obwohl der Chat ein Bild hat. Jetzt bleiben die Symbole
 * jedes noch bestehenden Chats; bekannte Shortcuts außerhalb der Auswahl bekommen ein neues Bild wie die anderen ([apply]).
 */
class ConversationShortcuts(
    private val context: Context,
    private val db: AppDatabase,
    private val scope: CoroutineScope,
    /** Fehlendes Profilbild eines Kontakts im Netz (x:-ID) holen lassen – Networks.ensureAvatar. */
    private val ensureNetAvatar: suspend (String) -> Unit = {},
) {
    private val authority = "${context.packageName}.files"
    private val iconDir = File(context.filesDir, "shortcuts")
    private val mutex = Mutex()

    /** Veröffentlichte Shortcuts: ID → Signatur (Name, Bild, Rang) – die dynamischen wie die übrigen, die Android kennt. */
    private val published = HashMap<String, String>()

    /** Zuletzt als dynamische Shortcuts gesetzt (Prüfsumme über ID und Signatur) – ändert sich das nicht, bleiben sie stehen. */
    private var dynamic: Int = 0

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            mutex.withLock { restore() }
            // Erst abwarten, dann rechnen: Die eigenen Nachrichten liest nur, wer nach einem Schwung Änderungen übrig bleibt.
            db.conversations().observeShortcutRows().debounce(DEBOUNCE_MS).map { rows ->
                val blocked = ShortcutPicks.blocked(rows)
                val lastOwn = db.messages().recentOwnPerChat(System.currentTimeMillis() - OWN_RECENT_MS).filter { it.at > 0 }.associate { it.id to it.at }
                val picks = ShortcutPicks.pickBy(rows, blocked, LIMIT, lastOwn) { it.conversation }
                Snapshot(
                    picks = picks.map { row -> specOf(row.conversation, row.peer(), row.communityAvatar) },
                    lastOwn = picks.mapNotNull { row -> lastOwn[row.conversation.id]?.let { row.conversation.id to it } }.toMap(),
                    all = rows.mapTo(HashSet()) { it.conversation.id },
                    ineligible = rows.filter { !ShortcutPicks.eligible(it.conversation, blocked) }.mapTo(HashSet()) { it.conversation.id },
                    locked = rows.filter { it.conversation.locked }.mapTo(HashSet()) { it.conversation.id },
                )
            }
                .distinctUntilChanged()
                .collect { snapshot ->
                    runCatching { mutex.withLock { apply(snapshot) } }.onFailure { Log.w(TAG, "Shortcuts nicht aktualisiert", it) }
                }
        }
    }

    /** [lastOwn]: Zeit der letzten eigenen Nachricht je ausgewähltem Chat – ändert sie sich, meldet [apply] die Nutzung. */
    private data class Snapshot(
        val picks: List<ShortcutSpec>,
        val lastOwn: Map<String, Long>,
        val all: Set<String>,
        val ineligible: Set<String>,
        val locked: Set<String> = emptySet(),
    )

    private class Peer(val name: String, val avatarPath: String?)

    private fun ShortcutRow.peer(): Peer? =
        conversation.peerKey?.let { key ->
            // Netz-Chat: Name laut Bridge, Bild des Kontakts im Netz (ext_contacts, in peerAvatar).
            if (eu.threedns.meshup.networks.NetIds.isExternal(key)) return@let Peer(conversation.title ?: ChatRepository.fallbackName(key), peerAvatar)
            // Wie ContactEntity.displayName: eigener Name, Name aus dem Profil, sonst die Kurzform des Schlüssels.
            Peer(peerAlias?.takeIf { it.isNotBlank() } ?: peerName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(key), peerAvatar)
        }

    /** Gemeldeten Stand vom letzten Prozess übernehmen (siehe [PREFS]). */
    private fun restore() {
        dynamic = prefs.getInt(KEY_DYNAMIC, 0)
        val saved = prefs.getString(KEY_PUBLISHED, null) ?: return
        runCatching { published.putAll(Json.decodeFromString(PUBLISHED_SERIALIZER, saved)) }.onFailure { Log.w(TAG, "Gespeicherte Shortcuts", it) }
    }

    /** Gemeldeten Stand merken – nur, wenn er sich geändert hat. */
    private fun persist() {
        val json = Json.encodeToString(PUBLISHED_SERIALIZER, published)
        if (prefs.getInt(KEY_DYNAMIC, 0) == dynamic && prefs.getString(KEY_PUBLISHED, null) == json) return
        prefs.edit().putInt(KEY_DYNAMIC, dynamic).putString(KEY_PUBLISHED, json).apply()
    }

    /** [communityAvatar]: Bild der Community einer Ankündigungsgruppe ohne eigenes (ConversationDao.communityAvatar). */
    private fun specOf(conv: ConversationEntity, peer: Peer?, communityAvatar: String? = null): ShortcutSpec {
        // Netz-Gruppen (ohne Gegenüber) wie Gruppen; Netz-Einzelchats mit dem Namen laut Bridge.
        val network = conv.type == ConversationType.NETWORK
        val group = conv.type == ConversationType.GROUP || (network && conv.peerKey == null)
        val title = when {
            network && !conv.title.isNullOrBlank() -> conv.title
            group -> conv.title?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.data_group)
            else -> peer?.name ?: ChatRepository.fallbackName(conv.peerKey.orEmpty())
        }
        val avatarPath = if (group) conv.avatarPath ?: communityAvatar else peer?.avatarPath
        return ShortcutSpec(
            conversationId = conv.id,
            title = title,
            avatarPath = avatarPath,
            group = group,
            // x:-IDs sind keine MeshUp-Personen.
            peerKey = conv.peerKey.takeIf { !group && !network },
            netPeer = conv.peerKey.takeIf { network && !group },
            avatarReady = avatarPath != null && File(avatarPath).let { it.isFile && it.length() > 0 },
        )
    }

    private suspend fun apply(snapshot: Snapshot) = withContext(Dispatchers.IO) {
        // WhatsApp-Einzelchats ohne (vorhandenes) Profilbild: holen lassen – kommt es, ändert sich die Chatliste und mit ihr
        // das Symbol im Teilen-Menü. Sonst stünde der Chat dort dauerhaft mit Initialen, wenn sein Bild nie geholt wurde.
        for (spec in snapshot.picks) {
            val peer = spec.netPeer ?: continue
            if (!spec.avatarReady) runCatching { ensureNetAvatar(peer) }
        }
        val existing = ShortcutManagerCompat.getShortcuts(context, ALL_FLAGS).filter { it.id.startsWith(PREFIX) && it.isEnabled }.map { it.id }.distinct()
        // Gelöschte Chats: weg aus Launcher, Teilen-Menü und Zwischenspeicher; angeheftete deaktivieren.
        val gone = existing.filter { conversationOf(it) !in snapshot.all }
        if (gone.isNotEmpty()) {
            ShortcutManagerCompat.removeLongLivedShortcuts(context, gone)
            ShortcutManagerCompat.disableShortcuts(context, gone, Strings.get(R.string.share_shortcut_chat_deleted))
            gone.forEach { published.remove(it) }
        }
        // Blockiert, Pseudonym, Gruppe verlassen, gesperrt: nicht mehr anbieten.
        val hidden = existing.filter { conversationOf(it) in snapshot.ineligible }
        if (hidden.isNotEmpty()) {
            ShortcutManagerCompat.removeLongLivedShortcuts(context, hidden)
            hidden.forEach { published.remove(it) }
        }
        // Gesperrt: Auf den Startbildschirm gezogene Shortcuts lassen sich nicht entfernen – sie verlieren Name und Bild und
        // werden deaktiviert. Wird der Chat wieder entsperrt, gibt es sie mit Name und Bild zurück ([reviveDisabled]).
        val locked = hidden.filter { conversationOf(it) in snapshot.locked }
        if (locked.isNotEmpty()) {
            runCatching { ShortcutManagerCompat.updateShortcuts(context, locked.map(::neutral)) }
            ShortcutManagerCompat.disableShortcuts(context, locked, Strings.get(R.string.chatlock_shortcut_disabled))
        }
        reviveDisabled(snapshot)
        // Aus einer Zwischenversion: Unterhaltungs-Shortcuts der Benachrichtigungen mit der Chat-ID ohne
        // Präfix – sonst stünde ein Chat doppelt im Teilen-Menü und am App-Symbol.
        val legacy = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED)
            .filter { !it.id.startsWith(PREFIX) && ShortcutInfo.SHORTCUT_CATEGORY_CONVERSATION in it.categories.orEmpty() }
            .map { it.id }
        if (legacy.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, legacy)
        val signatures = snapshot.picks.mapIndexed { rank, spec -> spec.id to signature(spec, rank) }
        val pickIds = signatures.mapTo(HashSet()) { it.first }
        // Die übrigen, die Android noch kennt (meist Unterhaltungen aus Benachrichtigungen): Sie bleiben, aber ohne
        // [SHARE_CATEGORY] – das Teilen-Menü bietet sie nicht an. Eben aus der Auswahl gefallen, Symbol weg oder Name bzw.
        // Bild geändert: neu melden; sonst bleiben sie, wie sie sind.
        val extras = existing.filter { it !in pickIds && it !in gone && it !in hidden }
            .mapNotNull { id -> conversationOf(id)?.let { db.conversations().get(it) }?.let { currentSpec(it) } }
        val extraSignatures = extras.map { spec -> spec.id to signature(spec, NOT_PICKED) }
        val refresh = extras.filterIndexed { i, spec ->
            val sig = extraSignatures[i].second
            published[spec.id] != sig || !iconFile(spec.id, sig).isFile
        }
        if (refresh.isNotEmpty()) {
            refresh.forEach { spec -> if (!spec.avatarReady) spec.netPeer?.let { runCatching { ensureNetAvatar(it) } } }
            val infos = refresh.map { spec -> build(spec, NOT_PICKED) }
            // Gedrosselt (im Hintergrund selten): dann beim nächsten Mal.
            if (ShortcutManagerCompat.updateShortcuts(context, infos)) {
                refresh.forEach { spec -> published[spec.id] = signature(spec, NOT_PICKED) }
            }
        }
        // Symbole, die bleiben: die aktuellen der Auswahl und der übrigen; ältere Fassungen noch bestehender Chats eine Weile.
        val keepIcons = (signatures + extraSignatures).mapTo(HashSet()) { (id, sig) -> iconFile(id, sig).name }
        val chats = snapshot.all.mapTo(HashSet()) { iconStem(idFor(it)) }
        // Gleich wie zuletzt gemeldet – auch in einem früheren Prozess – und bei Android noch da: nichts neu melden.
        val dynamicIds = ShortcutManagerCompat.getDynamicShortcuts(context).mapTo(HashSet()) { it.id }
        if (signatures.hashCode() != dynamic || !dynamicIds.containsAll(pickIds)) {
            val infos = snapshot.picks.mapIndexed { rank, spec -> build(spec, rank) }
            // Andere dynamische Shortcuts (etwa „Notruf“) bleiben stehen – ersetzt werden nur die Chats.
            val others = ShortcutManagerCompat.getDynamicShortcuts(context).filter { !it.id.startsWith(PREFIX) && it.id !in legacy }
            // Ein früher deaktivierter (angehefteter) Shortcut gehört wieder zu einem neuen Chat derselben Person.
            ShortcutManagerCompat.enableShortcuts(context, infos)
            if (!ShortcutManagerCompat.setDynamicShortcuts(context, others + infos)) {
                // Im Hintergrund gedrosselt: einzeln nachschieben (nicht gedrosselt), überzählige Chats entfernen.
                infos.forEach { ShortcutManagerCompat.pushDynamicShortcut(context, it) }
                val keep = infos.mapTo(HashSet()) { it.id }
                val stale = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith(PREFIX) && it !in keep }
                if (stale.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, stale)
            }
            dynamic = signatures.hashCode()
            published.putAll(signatures)
            // Aus der Auswahl gefallene Shortcuts hat Android verworfen (außer angehefteten bzw. zwischengespeicherten):
            // Braucht eine Benachrichtigung sie wieder, legt [shortcutFor] sie neu an.
            val known = ShortcutManagerCompat.getShortcuts(context, ALL_FLAGS).mapTo(HashSet()) { it.id }
            published.keys.retainAll(known)
        }
        reportWritten(snapshot)
        persist()
        cleanIcons(keepIcons, chats)
    }

    /**
     * Eben selbst geschrieben – hier, aus der Benachrichtigung, am Computer oder an einem anderen eigenen Gerät: als Nutzung
     * melden, wie Android es Nachrichten-Apps empfiehlt (pushDynamicShortcut mit SEND_MESSAGE). Eingehende Nachrichten meldet
     * MeshUp bewusst nicht: Vorgeschlagen werden soll, wem man schreibt, nicht, wer viel schreibt. Beim allerersten Mal wird
     * nur der Stand gemerkt – was vor dem Update geschrieben wurde, ist nicht „eben“.
     */
    private fun reportWritten(snapshot: Snapshot) {
        val now = System.currentTimeMillis()
        val reported = prefs.getLong(KEY_REPORTED, -1L)
        val written = if (reported < 0) emptyList() else ShortcutPicks.justWritten(snapshot.picks.map { it.conversationId }, snapshot.lastOwn, reported, now)
        for (id in written) {
            val rank = snapshot.picks.indexOfFirst { it.conversationId == id }
            ShortcutManagerCompat.pushDynamicShortcut(context, build(snapshot.picks[rank], rank, sent = true))
        }
        val latest = maxOf(reported, 0L, snapshot.lastOwn.values.filter { it <= now }.maxOrNull() ?: 0L)
        if (latest != reported) prefs.edit().putLong(KEY_REPORTED, latest).apply()
    }

    /** Neutraler Shortcut eines gesperrten Chats: „Gesperrter Chat“ mit dem App-Symbol, öffnet nur die App. */
    private fun neutral(id: String): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(Strings.get(R.string.chatlock_locked_chat))
            .setLongLabel(Strings.get(R.string.chatlock_locked_chat))
            .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .build()

    /**
     * Deaktivierte Shortcuts (angeheftet: Chat gesperrt bzw. gelöscht) zu Chats, die es gibt und die wieder einen haben dürfen
     * (etwa wieder entsperrt): mit Name und Bild zurück. Die der Auswahl schaltet [apply] ohnehin ein.
     */
    private suspend fun reviveDisabled(snapshot: Snapshot) {
        val picks = snapshot.picks.mapTo(HashSet()) { it.id }
        val disabled = ShortcutManagerCompat.getShortcuts(context, ALL_FLAGS)
            .filter { it.id.startsWith(PREFIX) && !it.isEnabled && it.id !in picks }
            .map { it.id }
            .distinct()
            .filter { id -> conversationOf(id).let { it in snapshot.all && it !in snapshot.ineligible } }
        if (disabled.isEmpty()) return
        val infos = disabled.mapNotNull { id -> conversationOf(id)?.let { db.conversations().get(it) }?.let { currentSpec(it) } }
            .map { spec -> build(spec, NOT_PICKED) }
        if (infos.isEmpty()) return
        ShortcutManagerCompat.enableShortcuts(context, infos)
        runCatching { ShortcutManagerCompat.updateShortcuts(context, infos) }
    }

    /** Wie der Shortcut von [conv] jetzt aussähe; null, wenn der Chat keinen (mehr) haben soll. */
    private suspend fun currentSpec(conv: ConversationEntity): ShortcutSpec? {
        if (conv.selfKey != null || conv.locked || (conv.type == ConversationType.GROUP && !conv.active)) return null
        val contact = conv.peerKey?.let { db.contacts().get(it) }
        if (conv.type == ConversationType.DIRECT && (conv.peerKey == null || contact?.blocked == true)) return null
        val ext = conv.peerKey?.takeIf { eu.threedns.meshup.networks.NetIds.isExternal(it) }?.let { db.net().extContact(it) }
        val community = if (conv.avatarPath == null && conv.parentId != null) db.conversations().communityAvatar(conv.id) else null
        return specOf(conv, conv.peerKey?.let { key -> Peer(contact?.displayName() ?: ext?.name ?: ChatRepository.fallbackName(key), contact?.avatarPath ?: ext?.avatarPath) }, community)
    }

    /** Rang aus einer Signatur ([signature]); ohne eine [NOT_PICKED] – ausgewählt wird nur in [apply]. */
    private fun rankOf(signature: String?): Int = signature?.substringBefore('|')?.toIntOrNull() ?: NOT_PICKED

    /**
     * Shortcut-ID für die Benachrichtigung eines Chats – legt den Shortcut an, falls es ihn noch
     * nicht gibt. Null für Pseudonym-Chats, Blockierte und verlassene Gruppen.
     */
    suspend fun shortcutFor(conv: ConversationEntity): String? {
        val spec = currentSpec(conv) ?: return null
        mutex.withLock {
            // Neu, oder Name bzw. Bild haben sich geändert (Bild inzwischen geholt), oder die Symboldatei fehlt: Benachrichtigung
            // und Teilen-Menü zeigen das Symbol des Shortcuts – ein einmal mit Initialen angelegter bliebe sonst so. Der Rang
            // bleibt, wie er war; ein neuer kommt ans Ende und nicht ins Teilen-Menü (es schreibt ja jemand anderes).
            val known = published[spec.id]
            val rank = rankOf(known)
            val wanted = signature(spec, rank)
            // Ob es ihn noch gibt, sagt nur Android: Fehlt er, verwiese die Benachrichtigung auf nichts („invalid shortcut“).
            val exists = known == wanted && withContext(Dispatchers.IO) {
                ShortcutManagerCompat.getShortcuts(context, ALL_FLAGS).any { it.id == spec.id && it.isEnabled }
            }
            if (!exists || !iconFile(spec.id, wanted).isFile) {
                withContext(Dispatchers.IO) {
                    val info = build(spec, rank)
                    ShortcutManagerCompat.enableShortcuts(context, listOf(info))
                    ShortcutManagerCompat.pushDynamicShortcut(context, info)
                }
                published[spec.id] = wanted
                persist()
            }
        }
        return spec.id
    }

    private fun signature(spec: ShortcutSpec, rank: Int) = "$rank|${spec.title}|${spec.avatarPath}|${spec.avatarReady}|${spec.group}"

    /** [rank] ab [LIMIT] ([NOT_PICKED]): nicht ausgewählt, also nicht im Teilen-Menü. [sent]: meldet eine eigene Nachricht. */
    private fun build(spec: ShortcutSpec, rank: Int, sent: Boolean = false): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Notifier.ACTION_OPEN_CHAT)
            .putExtra(Notifier.EXTRA_CONVERSATION, spec.conversationId)
        val builder = ShortcutInfoCompat.Builder(context, spec.id)
            .setShortLabel(spec.title)
            .setLongLabel(spec.title)
            .setIntent(intent)
            .setLongLived(true)
            .setIsConversation()
            .setLocusId(LocusIdCompat(spec.id))
            // Immer eine Kategorie setzen: Ohne ließe updateShortcuts die alte stehen.
            .setCategories(setOf(if (rank < LIMIT) SHARE_CATEGORY else CHAT_CATEGORY))
            .setRank(rank)
        icon(spec, signature(spec, rank))?.let { builder.setIcon(it) }
        if (sent) {
            if (spec.group) builder.addCapabilityBinding(SEND_MESSAGE, "message.recipient.@type", listOf("Audience")) else builder.addCapabilityBinding(SEND_MESSAGE)
        }
        if (spec.peerKey != null) {
            builder.setPerson(Person.Builder().setName(spec.title).setKey(spec.peerKey).build())
        }
        return builder.build()
    }

    /**
     * Rundes Profilbild als adaptives Symbol. Langlebige Shortcuts sollen keine Bitmaps tragen –
     * das Bild liegt deshalb als PNG im FileProvider; Android gibt Launcher und Teilen-Menü das
     * Leserecht selbst.
     */
    private fun icon(spec: ShortcutSpec, signature: String): IconCompat? = runCatching {
        val file = iconFile(spec.id, signature)
        if (!file.exists()) {
            iconDir.mkdirs()
            val size = (108 * context.resources.displayMetrics.density).toInt().coerceIn(192, 432)
            val bitmap = AvatarBitmaps.adaptive(context, spec.title, spec.conversationId, spec.avatarPath, spec.group, size)
            val tmp = File(iconDir, file.name + ".tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(file)
        }
        IconCompat.createWithAdaptiveBitmapContentUri(FileProvider.getUriForFile(context, authority, file))
    }.onFailure { Log.w(TAG, "Shortcut-Symbol", it) }.getOrNull()

    private fun iconFile(id: String, signature: String): File {
        val hash = Integer.toHexString(signature.substringAfter('|').hashCode())
        return File(iconDir, "${iconStem(id)}_$hash.png")
    }

    /** Erster Teil der Symboldateien eines Shortcuts (vor „_Prüfsumme.png“). */
    private fun iconStem(id: String): String = id.removePrefix(PREFIX).filter { it.isLetterOrDigit() || it == '-' }.take(64)

    /**
     * Alte Symbole löschen. Die aktuellen ([keep]) bleiben. Ältere Fassungen noch bestehender Chats ([chats], Stämme) erst
     * nach [OLD_ICON_KEEP_MS] – auf sie können Teilen-Menü und Vorschläge des Systems noch zeigen –, die gelöschter Chats nach
     * [ICON_KEEP_MS] (Benachrichtigungen können noch eine Weile auf sie zeigen).
     */
    private fun cleanIcons(keep: Set<String>, chats: Set<String>) {
        val now = System.currentTimeMillis()
        iconDir.listFiles()?.forEach {
            if (it.name in keep) return@forEach
            val age = now - it.lastModified()
            if (age > (if (it.name.substringBeforeLast('_') in chats) OLD_ICON_KEEP_MS else ICON_KEEP_MS)) it.delete()
        }
    }

    companion object {
        /** Höchstens so viele Chats als Shortcut (Launcher zeigen meist vier, das Teilen-Menü mehr). */
        const val LIMIT = 5

        /** Kategorie der Direct-Share-Ziele (res/xml/shortcuts.xml). */
        const val SHARE_CATEGORY = "eu.threedns.meshup.category.SHARE_TARGET"

        /** Kategorie der übrigen Unterhaltungen – kein share-target nennt sie, das Teilen-Menü lässt sie also weg. */
        private const val CHAT_CATEGORY = "eu.threedns.meshup.category.CHAT"

        /** Rang der Shortcuts außerhalb der Auswahl: hinter allen ausgewählten. */
        private const val NOT_PICKED = 100

        /** So weit zurück zählen eigene Nachrichten – ältere Ziele gelten laut Android als veraltet. */
        private const val OWN_RECENT_MS = 30 * 24 * 3600_000L

        /** Capability „Nachricht gesendet“ (Direct Share: Nutzung melden). */
        private const val SEND_MESSAGE = "actions.intent.SEND_MESSAGE"

        private const val PREFIX = "chat:"
        private const val DEBOUNCE_MS = 2_000L

        /** Gemeldeter Stand über Neustarts hinweg: Signaturen der bekannten Shortcuts und Prüfsumme der dynamischen. */
        private const val PREFS = "shortcuts"
        private const val KEY_PUBLISHED = "published"
        private const val KEY_DYNAMIC = "dynamic"

        /** Bis zu welcher eigenen Nachricht (ms) die Nutzung gemeldet ist. */
        private const val KEY_REPORTED = "reported"
        private val PUBLISHED_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        private const val ICON_KEEP_MS = 24 * 3600_000L
        private const val OLD_ICON_KEEP_MS = 30 * 24 * 3600_000L

        /** Alle Shortcuts, die Android von uns kennt: dynamische, angeheftete und zwischengespeicherte. */
        private const val ALL_FLAGS =
            ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_PINNED or ShortcutManagerCompat.FLAG_MATCH_CACHED
        private const val TAG = "Shortcuts"

        fun idFor(conversationId: String) = PREFIX + conversationId

        /** Chat zu einer Shortcut-ID (z. B. aus Direct Share); null, wenn es keiner von uns ist. */
        fun conversationOf(shortcutId: String): String? = shortcutId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { it.isNotEmpty() }

        /**
         * Konto wird zurückgesetzt (devices.AccountReset): alle Chat-Shortcuts mit Namen und Bildern der Kontakte weg aus
         * Launcher, Teilen-Menü und Zwischenspeicher; angeheftete lassen sich nicht entfernen und werden deaktiviert.
         */
        fun removeAll(context: Context) {
            val ours = ShortcutManagerCompat.getShortcuts(context, ALL_FLAGS).filter { it.id.startsWith(PREFIX) }
            if (ours.isEmpty()) return
            val ids = ours.map { it.id }.distinct()
            ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
            val pinned = ours.filter { it.isPinned }.map { it.id }.distinct()
            if (pinned.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, pinned, Strings.get(R.string.share_shortcut_chat_deleted))
        }
    }
}
