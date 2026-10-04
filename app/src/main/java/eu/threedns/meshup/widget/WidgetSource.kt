package eu.threedns.meshup.widget

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.StoryRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.share.ShortcutPicks
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.reflect.KClass

/**
 * Daten der Widgets als Flow – aus Chatliste, Kontakten, Status und Einstellungen. Ändert sich
 * etwas (neue Nachricht, gelesen, Profilbild, Status), aktualisiert [start] die Widgets gedrosselt;
 * gepollt wird nie.
 */
class WidgetSource(
    private val context: Context,
    private val db: AppDatabase,
    private val stories: StoryRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    fun observe(): Flow<WidgetSnapshot> = combine(
        db.conversations().observeList(),
        db.contacts().observeAll(),
        stories.observeAll(),
        // Vorschau an/aus und stummgeschaltete Status (ohne Ring) – nur bei Änderung neu.
        settings.settings.map { it.showWidgetPreviews to it.storyMuted }.distinctUntilChanged(),
        Strings.locale,
    ) { rows, contacts, all, (previews, muted), _ ->
        val blocked = contacts.filter { it.blocked }.mapTo(HashSet()) { it.key }
        val visible = contacts.filter { it.saved && !it.blocked }.mapTo(HashSet()) { it.key }
        val avatars = contacts.associate { it.key to it.avatarPath }
        val rings = WidgetPicks.rings(all, visible, System.currentTimeMillis(), muted)
        WidgetSnapshot(
            chats = rows.filter { ShortcutPicks.eligible(it, blocked) }.map { row ->
                val c = row.conversation
                // Netz-Gruppen (Netz-Chat ohne Gegenüber) wie Gruppen.
                val group = c.type == eu.threedns.meshup.data.db.ConversationType.GROUP ||
                    (c.type == eu.threedns.meshup.data.db.ConversationType.NETWORK && c.peerKey == null)
                WidgetChat(
                    id = c.id,
                    title = WidgetTexts.title(row, AppTexts),
                    avatarPath = if (group) c.avatarPath else row.peerAvatar ?: c.peerKey?.let { avatars[it] },
                    group = group,
                    preview = WidgetTexts.preview(row, previews, AppTexts),
                    time = c.lastActivity.takeIf { row.lastKind != null } ?: 0,
                    unread = c.unreadCount,
                    pinned = c.pinned,
                    favorite = c.favorite,
                    ring = if (group) StoryRing.NONE else WidgetPicks.ring(c.peerKey?.let { rings[it] }),
                )
            },
            unreadChats = rows.count { it.conversation.unreadCount > 0 },
            previews = previews,
        )
    }

    suspend fun snapshot(): WidgetSnapshot = observe().first()

    /** Widgets bei jeder Änderung neu zeichnen – gedrosselt und nur, wenn welche auf dem Startbildschirm liegen. */
    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            // Auch der erste Stand nach dem Start: Endete der Prozess kurz nach einer Änderung, holen
            // die Widgets sie so nach.
            observe().distinctUntilChanged().debounce(DEBOUNCE_MS).collect { updateAll() }
        }
        scope.launch { publishPreviews() }
    }

    suspend fun updateAll() {
        val manager = GlanceAppWidgetManager(context)
        for (widget in listOf(ChatWidget(), ChatsWidget(), ContactsWidget())) {
            runCatching { if (manager.getGlanceIds(widget.javaClass).isNotEmpty()) widget.updateAll(context) }
                .onFailure { Log.w(TAG, "Widget nicht aktualisiert", it) }
        }
    }

    /**
     * Ab Android 15 zeigt die Widget-Auswahl echte, erzeugte Vorschauen (providePreview) – einmal je
     * App-Version veröffentlichen, das System drosselt die Aufrufe.
     */
    private suspend fun publishPreviews() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_PREVIEWS, 0) == BuildConfig.VERSION_CODE) return
        val manager = GlanceAppWidgetManager(context)
        val receivers: List<KClass<out GlanceAppWidgetReceiver>> = listOf(ChatWidgetReceiver::class, ChatsWidgetReceiver::class, ContactsWidgetReceiver::class)
        val ok = receivers.all { receiver ->
            runCatching { manager.setWidgetPreviews(receiver) == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS }
                .onFailure { Log.w(TAG, "Widget-Vorschau", it) }
                .getOrDefault(false)
        }
        if (ok) prefs.edit().putInt(KEY_PREVIEWS, BuildConfig.VERSION_CODE).apply()
    }

    private companion object {
        const val TAG = "Widgets"
        const val DEBOUNCE_MS = 1_500L
        const val PREFS = "widgets"
        const val KEY_PREVIEWS = "previews_version"
    }
}

/** Gemeinsamer Zugang der Widgets zu den App-Daten (Glance läuft im App-Prozess). */
internal val Context.widgetSource: WidgetSource
    get() = (applicationContext as eu.threedns.meshup.MeshUpApp).container.widgets
