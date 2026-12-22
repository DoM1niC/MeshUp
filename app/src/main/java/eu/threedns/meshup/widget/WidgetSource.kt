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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.reflect.KClass

/**
 * Daten der Widgets als Flow – aus Chatliste, Kontakten, Status und Einstellungen. Ändert sich
 * etwas (neue Nachricht, gelesen, Profilbild, Status), aktualisiert [start] die Widgets gedrosselt;
 * gepollt wird nie. Die Chatliste kommt aus der geteilten Quelle ([chatList], ChatRepository.sharedChatList) –
 * keine eigene Abfrage neben Startseite und Computer –, beobachtet nur, solange es Widgets gibt ([present]).
 */
class WidgetSource(
    private val context: Context,
    private val db: AppDatabase,
    private val stories: StoryRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val chatList: Flow<List<eu.threedns.meshup.data.db.ChatListRow>> = db.conversations().observeList(),
) {
    /** Liegt mindestens ein Widget auf dem Startbildschirm? Die Receiver melden Änderungen ([refreshPresence]). */
    private val present = MutableStateFlow<Boolean?>(null)

    fun observe(): Flow<WidgetSnapshot> = combine(
        chatList,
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
                    avatarPath = if (group) row.groupAvatar() else row.peerAvatar ?: c.peerKey?.let { avatars[it] },
                    group = group,
                    preview = WidgetTexts.preview(row, previews, AppTexts),
                    time = c.lastActivity.takeIf { row.lastKind != null } ?: 0,
                    unread = c.unreadCount,
                    pinned = c.pinned,
                    favorite = c.favorite,
                    ring = if (group) StoryRing.NONE else WidgetPicks.ring(c.peerKey?.let { rings[it] }),
                )
            },
            // Gesperrte Chats (data.ChatLocks) zählen nicht – das Widget verriete sie sonst.
            unreadChats = rows.count { it.conversation.unreadCount > 0 && !it.conversation.locked },
            previews = previews,
        )
    }

    suspend fun snapshot(): WidgetSnapshot = observe().first()

    /**
     * Widgets bei jeder Änderung neu zeichnen – gedrosselt, nur solange welche auf dem Startbildschirm liegen (sonst lief die
     * Chatliste dafür dauernd mit), und nur, wenn sich seit dem zuletzt gezeichneten Stand etwas geändert hat: Der wird über
     * Neustarts des Prozesses gemerkt ([KEY_DRAWN]) – sonst zeichnete jeder Start im Hintergrund alle Widgets neu.
     */
    @OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun start() {
        scope.launch {
            refreshPresence()
            present.flatMapLatest { if (it == true) observe() else emptyFlow() }
                .distinctUntilChanged()
                .debounce(DEBOUNCE_MS)
                .collect { snapshot ->
                    // Auch der erste Stand nach dem Start: Endete der Prozess kurz nach einer Änderung, holen die Widgets sie so
                    // nach – aber nur, wenn er sich vom zuletzt gezeichneten unterscheidet.
                    val stamp = WidgetPicks.stamp(snapshot)
                    if (stamp == prefs.getString(KEY_DRAWN, null)) return@collect
                    updateAll()
                    prefs.edit().putString(KEY_DRAWN, stamp).apply()
                }
        }
        scope.launch { publishPreviews() }
    }

    /**
     * Gibt es (noch) Widgets? Beim Start und von den Receivern (hinzugefügt, entfernt, aktualisiert) – danach richtet sich, ob
     * die Daten beobachtet werden. Ein neues Widget holt seinen ersten Stand selbst ([snapshot]).
     */
    suspend fun refreshPresence() {
        val manager = GlanceAppWidgetManager(context)
        val any = listOf(ChatWidget(), ChatsWidget(), ContactsWidget()).any { widget ->
            runCatching { manager.getGlanceIds(widget.javaClass).isNotEmpty() }.getOrDefault(true)
        }
        // Neu dabei: Der zuletzt gezeichnete Stand gilt für dieses Widget nicht – einmal zeichnen.
        if (any && present.value == false) prefs.edit().remove(KEY_DRAWN).apply()
        present.value = any
    }

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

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

        /** Prüfsumme des zuletzt gezeichneten Stands (WidgetPicks.stamp). */
        const val KEY_DRAWN = "drawn_stamp"
    }
}

/** Widgets hinzugefügt oder entfernt (Receiver): kurz danach nachsehen, ob es noch welche gibt (WidgetSource.refreshPresence). */
internal fun android.content.Context.widgetsChanged() {
    val app = applicationContext as eu.threedns.meshup.MeshUpApp
    // Ohne lesbare Identität gibt es keinen Container (MeshUpApp.startContainer) – der Empfänger darf daran nicht abstürzen.
    if (!app.ready) return
    val container = app.container
    container.appScope.launch {
        // Android trägt ein neues bzw. entferntes Widget erst um die Meldung herum ein.
        kotlinx.coroutines.delay(1_000)
        runCatching { container.widgets.refreshPresence() }.onFailure { Log.w("Widgets", "Widgets nicht gezählt", it) }
    }
}

/** Gemeinsamer Zugang der Widgets zu den App-Daten (Glance läuft im App-Prozess). */
internal val Context.widgetSource: WidgetSource
    get() = (applicationContext as eu.threedns.meshup.MeshUpApp).container.widgets
