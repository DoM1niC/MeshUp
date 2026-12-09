package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ChatListRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transform

/**
 * Die Chatliste einmal für alle, die sie dauernd beobachten (Startseite, Widgets, Computer). Die Abfrage verknüpft sieben
 * Tabellen (bei 1500 Chats ~16 ms); Room fragt bei jeder Änderung einer davon neu ab und hängt nur conflate() an – vier
 * Beobachter fragten also bis zu viermal je Änderung ab, auch bei Schreibvorgängen, die die Liste gar nicht ändern.
 *
 * Hier gedrosselt *vor* der Abfrage: Änderungen der Tabellen ([TABLES], wie Room sie für ConversationDao.observeList beobachtet)
 * kommen über den InvalidationTracker; die erste nach einer ruhigen Zeit fragt sofort ab, weitere in einem Schwall höchstens alle
 * [THROTTLE_MS] (die letzte geht nie verloren). Weitergegeben wird nur, was sich geändert hat, an alle Beobachter dieselbe Liste;
 * ohne Beobachter ruht die Abfrage nach [STOP_MS].
 */
class ChatListSource(
    private val db: AppDatabase,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    val rows: SharedFlow<List<ChatListRow>> = db.invalidationTracker.createFlow(*TABLES)
        .throttleLatest(THROTTLE_MS)
        .mapNotNull { query() }
        .distinctUntilChanged()
        // Ruht die Abfrage, gilt auch die letzte Liste nicht mehr – ein neuer Beobachter bekommt eine frische, keine alte.
        .shareIn(scope, SharingStarted.WhileSubscribed(STOP_MS, replayExpirationMillis = 0), replay = 1)

    /** Eine Abfrage; scheitert sie (etwa beim Schließen der Datenbank), bleibt die letzte Liste stehen. */
    private suspend fun query(): List<ChatListRow>? = try {
        db.conversations().list()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("ChatListSource", "Chatliste nicht gelesen", e)
        null
    }

    companion object {
        /** Tabellen der Abfrage ConversationDao.observeList bzw. list() – kommt dort eine dazu, auch hier. */
        val TABLES = arrayOf("conversations", "messages", "files", "contacts", "group_members", "ext_contacts", "bridges", "chat_lists", "chat_list_members")

        /** Höchstens so oft fragt ein Schwall von Änderungen neu ab. */
        const val THROTTLE_MS = 300L

        /** So lange bleibt die Abfrage nach dem letzten Beobachter noch angemeldet (etwa beim Drehen des Bildschirms). */
        const val STOP_MS = 5_000L
    }
}

/**
 * Höchstens ein Wert je [periodMs]: Der erste geht sofort durch, danach der jeweils neueste, sobald die Frist um ist – nie
 * verloren, nur zusammengefasst (anders als debounce, das den ersten verzögert, und sample, das ihn verschluckt).
 */
fun <T> Flow<T>.throttleLatest(periodMs: Long): Flow<T> = conflate().transform {
    emit(it)
    delay(periodMs)
}
