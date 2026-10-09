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
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.components.AvatarBitmaps
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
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
     * blockierte Kontakte und Gruppen, die man verlassen hat. Netz-Gruppen (Netz-Chat ohne Gegenüber) wie Gruppen.
     */
    fun eligible(row: ChatListRow, blocked: Set<String>): Boolean {
        val c = row.conversation
        return when {
            c.selfKey != null -> false
            c.type == ConversationType.GROUP -> c.active
            c.type == ConversationType.NETWORK && c.peerKey == null -> c.active
            else -> c.peerKey != null && c.peerKey !in blocked
        }
    }

    /** Die letzten [limit] Chats mit Nachrichten, neueste zuerst. */
    fun pick(rows: List<ChatListRow>, blocked: Set<String>, limit: Int): List<ChatListRow> =
        rows.filter { eligible(it, blocked) && it.conversation.lastMessageId != null }
            .sortedByDescending { it.conversation.lastActivity }
            .take(limit)
}

/**
 * App-Shortcuts und Direct Share: die letzten Chats (Kontakte und Gruppen) als langlebige
 * Konversations-Shortcuts mit rundem Profilbild (adaptives Symbol), [LocusIdCompat] und [Person].
 * Langes Drücken aufs App-Symbol zeigt sie, im Teilen-Menü von Android stehen sie als direkte
 * Ziele; Nachrichten-Benachrichtigungen verweisen auf sie ([shortcutFor]).
 *
 * Aktualisiert wird gedrosselt aus der Chatliste – nur, wenn sich Auswahl, Reihenfolge, Name oder
 * Bild ändern. Gelöschte Chats verschwinden auch aus dem Zwischenspeicher von Android; ein auf den
 * Startbildschirm gezogener Shortcut wird deaktiviert („Chat gelöscht“).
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

    /** Veröffentlichte Shortcuts: ID → Signatur (Name, Bild, Rang). */
    private val published = HashMap<String, String>()

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            combine(db.conversations().observeList(), db.contacts().observeAll()) { rows, contacts ->
                val blocked = contacts.filter { it.blocked }.mapTo(HashSet()) { it.key }
                val byKey = contacts.associateBy { it.key }
                Snapshot(
                    picks = ShortcutPicks.pick(rows, blocked, LIMIT).map { row -> specOf(row.conversation, row.peerKey(byKey)) },
                    all = rows.mapTo(HashSet()) { it.conversation.id },
                    ineligible = rows.filter { !ShortcutPicks.eligible(it, blocked) }.mapTo(HashSet()) { it.conversation.id },
                )
            }
                .distinctUntilChanged()
                .debounce(DEBOUNCE_MS)
                .collect { snapshot ->
                    runCatching { mutex.withLock { apply(snapshot) } }.onFailure { Log.w(TAG, "Shortcuts nicht aktualisiert", it) }
                }
        }
    }

    private data class Snapshot(val picks: List<ShortcutSpec>, val all: Set<String>, val ineligible: Set<String>)

    private class Peer(val name: String, val avatarPath: String?)

    private fun ChatListRow.peerKey(byKey: Map<String, eu.threedns.meshup.data.db.ContactEntity>): Peer? =
        conversation.peerKey?.let { key ->
            // Netz-Chat: Name laut Bridge, Bild des Kontakts im Netz (ext_contacts, in peerAvatar).
            if (eu.threedns.meshup.networks.NetIds.isExternal(key)) return@let Peer(conversation.title ?: ChatRepository.fallbackName(key), peerAvatar)
            byKey[key]?.let { Peer(it.displayName(), it.avatarPath) } ?: Peer(ChatRepository.fallbackName(key), null)
        }

    private fun specOf(conv: ConversationEntity, peer: Peer?): ShortcutSpec {
        // Netz-Gruppen (ohne Gegenüber) wie Gruppen; Netz-Einzelchats mit dem Namen laut Bridge.
        val network = conv.type == ConversationType.NETWORK
        val group = conv.type == ConversationType.GROUP || (network && conv.peerKey == null)
        val title = when {
            network && !conv.title.isNullOrBlank() -> conv.title
            group -> conv.title?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.data_group)
            else -> peer?.name ?: ChatRepository.fallbackName(conv.peerKey.orEmpty())
        }
        val avatarPath = if (group) conv.avatarPath else peer?.avatarPath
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
        val existing = ShortcutManagerCompat.getShortcuts(
            context,
            ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_PINNED or ShortcutManagerCompat.FLAG_MATCH_CACHED,
        ).filter { it.id.startsWith(PREFIX) && it.isEnabled }.map { it.id }.distinct()
        // Gelöschte Chats: weg aus Launcher, Teilen-Menü und Zwischenspeicher; angeheftete deaktivieren.
        val gone = existing.filter { conversationOf(it) !in snapshot.all }
        if (gone.isNotEmpty()) {
            ShortcutManagerCompat.removeLongLivedShortcuts(context, gone)
            ShortcutManagerCompat.disableShortcuts(context, gone, Strings.get(R.string.share_shortcut_chat_deleted))
            gone.forEach { published.remove(it) }
        }
        // Blockiert, Pseudonym, Gruppe verlassen: nicht mehr anbieten.
        val hidden = existing.filter { conversationOf(it) in snapshot.ineligible }
        if (hidden.isNotEmpty()) {
            ShortcutManagerCompat.removeLongLivedShortcuts(context, hidden)
            hidden.forEach { published.remove(it) }
        }
        // Aus einer Zwischenversion: Unterhaltungs-Shortcuts der Benachrichtigungen mit der Chat-ID ohne
        // Präfix – sonst stünde ein Chat doppelt im Teilen-Menü und am App-Symbol.
        val legacy = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED)
            .filter { !it.id.startsWith(PREFIX) && ShortcutInfo.SHORTCUT_CATEGORY_CONVERSATION in it.categories.orEmpty() }
            .map { it.id }
        if (legacy.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, legacy)
        val signatures = snapshot.picks.mapIndexed { rank, spec -> spec.id to signature(spec, rank) }
        if (signatures.toMap() == published) return@withContext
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
        published.clear()
        published.putAll(signatures)
        cleanIcons(infos.mapTo(HashSet()) { iconFile(it.id, signatures.first { s -> s.first == it.id }.second).name })
    }

    /**
     * Shortcut-ID für die Benachrichtigung eines Chats – legt den Shortcut an, falls es ihn noch
     * nicht gibt. Null für Pseudonym-Chats, Blockierte und verlassene Gruppen.
     */
    suspend fun shortcutFor(conv: ConversationEntity): String? {
        if (conv.selfKey != null || (conv.type == ConversationType.GROUP && !conv.active)) return null
        val contact = conv.peerKey?.let { db.contacts().get(it) }
        if (conv.type == ConversationType.DIRECT && (conv.peerKey == null || contact?.blocked == true)) return null
        val ext = conv.peerKey?.takeIf { eu.threedns.meshup.networks.NetIds.isExternal(it) }?.let { db.net().extContact(it) }
        val spec = specOf(conv, conv.peerKey?.let { key -> Peer(contact?.displayName() ?: ext?.name ?: ChatRepository.fallbackName(key), contact?.avatarPath ?: ext?.avatarPath) })
        mutex.withLock {
            // Neu, oder Name bzw. Bild haben sich geändert (Bild inzwischen geholt): Benachrichtigung und Teilen-Menü zeigen
            // das Symbol des Shortcuts – ein einmal mit Initialen angelegter bliebe sonst so. Der Rang bleibt, wie er war.
            val known = published[spec.id]
            val rank = known?.substringBefore('|')?.toIntOrNull() ?: 0
            val wanted = signature(spec, rank)
            if (known != wanted) {
                withContext(Dispatchers.IO) {
                    val info = build(spec, rank)
                    ShortcutManagerCompat.enableShortcuts(context, listOf(info))
                    ShortcutManagerCompat.pushDynamicShortcut(context, info)
                }
                published[spec.id] = wanted
            }
        }
        return spec.id
    }

    private fun signature(spec: ShortcutSpec, rank: Int) = "$rank|${spec.title}|${spec.avatarPath}|${spec.avatarReady}|${spec.group}"

    private fun build(spec: ShortcutSpec, rank: Int): ShortcutInfoCompat {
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
            .setCategories(setOf(SHARE_CATEGORY))
            .setRank(rank)
        icon(spec, signature(spec, rank))?.let { builder.setIcon(it) }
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
        val stem = id.removePrefix(PREFIX).filter { it.isLetterOrDigit() || it == '-' }.take(64)
        val hash = Integer.toHexString(signature.substringAfter('|').hashCode())
        return File(iconDir, "${stem}_$hash.png")
    }

    /** Alte Symbole löschen – nicht ganz frische: Benachrichtigungen können noch auf sie zeigen. */
    private fun cleanIcons(keep: Set<String>) {
        val now = System.currentTimeMillis()
        iconDir.listFiles()?.forEach { if (it.name !in keep && now - it.lastModified() > ICON_KEEP_MS) it.delete() }
    }

    companion object {
        /** Höchstens so viele Chats als Shortcut (Launcher zeigen meist vier, das Teilen-Menü mehr). */
        const val LIMIT = 5

        /** Kategorie der Direct-Share-Ziele (res/xml/shortcuts.xml). */
        const val SHARE_CATEGORY = "eu.threedns.meshup.category.SHARE_TARGET"

        private const val PREFIX = "chat:"
        private const val DEBOUNCE_MS = 2_000L
        private const val ICON_KEEP_MS = 24 * 3600_000L
        private const val TAG = "Shortcuts"

        fun idFor(conversationId: String) = PREFIX + conversationId

        /** Chat zu einer Shortcut-ID (z. B. aus Direct Share); null, wenn es keiner von uns ist. */
        fun conversationOf(shortcutId: String): String? = shortcutId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { it.isNotEmpty() }
    }
}
