package eu.threedns.meshup.ui.nav

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import eu.threedns.meshup.AppContainer
import kotlinx.serialization.Serializable

@Serializable
data object Onboarding : NavKey

@Serializable
data object Home : NavKey

/**
 * Chat; [search] öffnet gleich die Suche, [jumpTo] springt zu einer Nachricht (Treffer der globalen
 * Suche), [share] übernimmt an MeshUp Geteiltes (Sitzung im ShareInbox) in den Sendedialog bzw. ins
 * Eingabefeld. [callBack] ≠ 0: „Anrufen“ aus der Benachrichtigung eines verpassten Anrufs – nur dieser Eintrag führt den
 * Auftrag mit dieser Nummer aus (ui.chat.MissedCallBackRequests), nicht ein Chat, der gerade noch zu sehen ist.
 */
@Serializable
data class Chat(
    val conversationId: String,
    val search: Boolean = false,
    val jumpTo: String? = null,
    val share: String? = null,
    val callBack: Long = 0L,
) : NavKey

/**
 * Thread im Chat (data.Threads, wie bei Element): Unterchat mit der Wurzel [root] oben – dieselbe Timeline und Eingabe wie im
 * Chat (ui.chat.ChatScreen mit threadRoot). [jumpTo] = dort zu dieser Nachricht springen.
 */
@Serializable
data class ChatThread(val conversationId: String, val root: String, val jumpTo: String? = null) : NavKey

/** „Threads“ eines Chats (ui.chat.ThreadsScreen): alle bzw. meine, neueste Aktivität zuerst. */
@Serializable
data class ChatThreads(val conversationId: String) : NavKey

/**
 * „Teilen mit …“: an MeshUp Geteiltes ([session] im ShareInbox) an Chats oder als Status senden.
 * [status] geht gleich in den Status-Editor („Als Status teilen“), [target] gleich in diesen Chat
 * (Direct Share aus dem Teilen-Menü von Android).
 */
@Serializable
data class Share(val session: String, val status: Boolean = false, val target: String? = null) : NavKey

@Serializable
data class ContactInfo(val key: String) : NavKey

@Serializable
data class GroupInfo(val groupId: String) : NavKey

/** Kontaktauswahl für neuen Chat bzw. Anruf. */
@Serializable
data class NewChat(val forCall: Boolean = false) : NavKey

/** Mitglieder wählen: neue Gruppe oder [addToGroup] erweitern. */
@Serializable
data class SelectMembers(val addToGroup: String? = null, val preselected: List<String> = emptyList(), val community: String? = null) : NavKey

/** „Gesperrte Chats“ (ui.chatlock.LockedChatsScreen) – öffnet sich erst nach dem Entsperren; dort auch Geheimcode und Ausblenden. */
@Serializable
data object LockedChats : NavKey

/** „Archiviert“ (ui.home.ArchivedChatsScreen) – archivierte Chats, wie bei WhatsApp. */
@Serializable
data object ArchivedChats : NavKey

/**
 * „Neue Liste erstellen“ bzw. mit [listId] „Liste bearbeiten“ (ui.home.ChatListEditScreen) – eigene Listen der Chatliste;
 * [preselect] = Chats, die eine neue Liste gleich enthält (aus „Zu Liste hinzufügen“ der Auswahl).
 */
@Serializable
data class ChatListEdit(val listId: String? = null, val preselect: List<String> = emptyList()) : NavKey

/**
 * „Listen ordnen“ (ui.home.ChatListOrderScreen) – Reihenfolge aller Filter-Chips nach „Alle“ (eingebaute, Netze und eigene
 * Listen), eingebaute und Netze ausblenden; auf allen eigenen Geräten gleich.
 */
@Serializable
data object ChatListOrder : NavKey

/** „Hintergrund“ eines Chats (ui.chat.ChatWallpaperScreen) – eigener Hintergrund nur für [conversationId]. */
@Serializable
data class ChatWallpaper(val conversationId: String, val title: String) : NavKey

/** „Neuer Broadcast“: Empfänger wählen – mit [editId] die Empfänger einer bestehenden Liste bearbeiten. */
@Serializable
data class NewBroadcast(val editId: String? = null) : NavKey

/** Broadcast-Info: Name, Empfänger, Liste löschen. */
@Serializable
data class BroadcastInfo(val broadcastId: String) : NavKey

/**
 * „Kontakt hinzufügen": Mein Code / Scannen. [scan] = mit „Code scannen“ öffnen (hinzufügen), sonst mit „Mein Code“ (Mein
 * QR-Code). [verifyKey] = Schlüssel per Scan bestätigen.
 */
@Serializable
data class AddContact(val scan: Boolean = true, val verifyKey: String? = null) : NavKey

@Serializable
data object Settings : NavKey

@Serializable
data object EditProfile : NavKey

/** Bild im Vollbild; [messageId] gesetzt = Nachricht (Speichern/Weiterleiten möglich). */
@Serializable
data class ImageViewer(val path: String, val title: String, val messageId: String? = null) : NavKey

@Serializable
data class VideoPlayer(val fileId: String, val title: String, val messageId: String? = null) : NavKey

/** PDF direkt in MeshUp: [path] = entschlüsselte Kopie, [fileId] für „Mit anderer App öffnen“, [messageId] zum Teilen. */
@Serializable
data class PdfViewer(val path: String, val title: String, val fileId: String? = null, val messageId: String? = null) : NavKey

/** Lightbox: alle Fotos und Videos eines Chats zum Durchwischen, beginnend bei [messageId]. */
@Serializable
data class MediaViewer(val conversationId: String, val messageId: String) : NavKey

/** „Weiterleiten an …" — [from] = Chat, aus dem weitergeleitet wird. */
@Serializable
data class Forward(val messageIds: List<String>, val from: String? = null) : NavKey

/**
 * Karte zu einer Standort-Nachricht, dazu alle, die gerade ihren Live-Standort mit mir teilen.
 * Ohne [messageId] die Übersicht „Live-Standorte“.
 */
@Serializable
data class LocationView(val messageId: String? = null) : NavKey

/** „Standort senden": aktueller Standort oder Live-Standort für [conversationId] – mit [thread] in diesen Thread. */
@Serializable
data class SendLocation(val conversationId: String, val thread: String? = null) : NavKey

/** „Kontakt senden“: Kontakte aus dem Adressbuch als Visitenkarte an [conversationId] (mit [thread] in diesen Thread). */
@Serializable
data class ShareContacts(val conversationId: String, val thread: String? = null) : NavKey

/** „Termin senden“: ein kommender Termin aus dem Kalender als Termin-Karte an [conversationId] (mit [thread] in diesen Thread). */
@Serializable
data class ShareEvent(val conversationId: String, val thread: String? = null) : NavKey

@Serializable
data object Privacy : NavKey

/** Telefonnummer und E-Mail für das Verzeichnis der Mesh-Nodes (Kontakte finden). */
@Serializable
data object DiscoverySettings : NavKey

/**
 * „Verknüpfte Geräte“ (MeshUp Desktop, mit „Mehrgeräte (Vorschau)“ auch Handys); [pairUri] = gerade gescannter/geöffneter
 * Kopplungslink (meshup://link für einen Computer, meshup://pair für ein neues Handy).
 */
@Serializable
data class LinkedDevices(val pairUri: String? = null) : NavKey

/**
 * Einrichtung: dieses Gerät mit einem bestehenden Konto verknüpfen (Mehrgeräte) – QR-Code zeigen, Hauptgerät scannt.
 * [start]: gleich loslegen (Berechtigungen, dann der Code) – nach „Mit anderem Konto verknüpfen“ (devices.Relink).
 */
@Serializable
data class LinkAccount(val start: Boolean = false) : NavKey

/**
 * „Verbundene Netze“ (Einstellungen → Erweitert): Bridges koppeln und ihre Logins verwalten (Plan „MeshUp-Bridges“ §5.6, §5.7);
 * [pairUri] = gerade gescannter bzw. geöffneter Kopplungslink (meshup://bridge?…).
 */
@Serializable
data class Networks(val pairUri: String? = null) : NavKey

/** Login einer Bridge in einem Netz (generischer Login-Renderer); [override] = bestehender Login, der neu verbunden wird. */
@Serializable
data class NetLogin(val bridgeKey: String, val network: String, val flow: String? = null, val override: String? = null) : NavKey

/** Info zu einem Netz-Chat bzw. einem Kontakt in einem Netz (x:-ID) – mit der ehrlichen Kennzeichnung, ohne Sicherheitsnummer. */
@Serializable
data class NetInfo(val id: String) : NavKey

/** „Mitglieder hinzufügen“ in einer Netz-Gruppe ([chatId] = App-ID) – Kontakte des Netzes bzw. per Nummer oder Kennung. */
@Serializable
data class NetAddMembers(val chatId: String) : NavKey

// ---- Communitys (ui.communities, networks.NetCommunity)

/** Seite einer Community ([id] = App-ID ihres Space): Bild, Name, Beschreibung, ihre Gruppen; für Admins die Verwaltung. */
@Serializable
data class Community(val id: String) : NavKey

/** „Neue Community“: Netz, Name und Beschreibung (community_create). */
@Serializable
data object NewCommunity : NavKey

/** „Gruppen hinzufügen“ in der Community [id]: neue Gruppe erstellen bzw. eine vorhandene hinzufügen. */
@Serializable
data class CommunityAddGroups(val id: String) : NavKey

/** Alle Mitglieder der Community [id] mit Suche (ui.communities.CommunityMembersScreen, Bridge-Link 1.26 bzw. MeshUp). */
@Serializable
data class CommunityMembers(val id: String) : NavKey

/** „Neue Gruppe“ in der Community [id]: Name und Mitglieder aus dem Netz (create_group mit parent). */
@Serializable
data class NewCommunityGroup(val id: String) : NavKey

/** Unterseite der Einstellungen (siehe SettingsPages). */
@Serializable
data class SettingsPage(val page: String) : NavKey

/**
 * Konto umziehen, altes Handy: QR-Code des neuen scannen oder per Zahl verbinden, dann zurücksetzen; [uri] = schon
 * gescannter Umzugscode (Kamera-App, meshup://move?…).
 */
@Serializable
data class MoveOut(val uri: String? = null) : NavKey

/** Konto umziehen, neues Handy (Einrichtung): Code und Zahl zeigen, Konto empfangen. */
@Serializable
data object MoveIn : NavKey

/** Konto als verschlüsselte Datei exportieren bzw. wiederherstellen; [restoreOnly] beim Einrichten. */
@Serializable
data class AccountTransfer(val restoreOnly: Boolean = false) : NavKey

/** „Chat-Backup“: sichern, automatisch sichern, wiederherstellen; [restoreOnly] beim Einrichten. */
@Serializable
data class Backup(val restoreOnly: Boolean = false) : NavKey

/** „Medien, Links und Doks" eines Chats. */
@Serializable
data class MediaGallery(val conversationId: String, val title: String) : NavKey

/** „Speicher verwalten“ (Einstellungen > Speicher und Daten): Belegung, Medien je Chat, Zwischenspeicher. */
@Serializable
data object ManageStorage : NavKey

/** Medien in „Speicher verwalten“ zum Löschen: [filter] = storage.StorageFilter.encode (ein Chat, größer als 5 MB, weitergeleitet). */
@Serializable
data class StorageMedia(val filter: String, val title: String) : NavKey

/** „Markierte Nachrichten“ – aus allen Chats oder nur aus [conversationId]. */
@Serializable
data class Starred(val conversationId: String? = null) : NavKey

/** „Nachrichteninfo“ zu einer eigenen Nachricht: wann zugestellt, gelesen, abgespielt bzw. geöffnet. */
@Serializable
data class MessageInfo(val conversationId: String, val messageId: String) : NavKey

/**
 * Status ansehen: die von [authorKey], danach die Verfasser aus [queue] (noch ungesehene). [storyId]: bei genau
 * diesem Status beginnen (Tipp auf das Status-Zitat einer Antwort). [before]: wer in der Liste davor steht – „Zurück“ auf dem
 * ersten Status führt zum vorigen.
 */
@Serializable
data class StoryViewer(val authorKey: String, val queue: List<String> = emptyList(), val storyId: String? = null, val before: List<String> = emptyList()) : NavKey

/** Status [storyId] in Chats teilen (ui.stories.StoryShareScreen, data.SharedStories). */
@Serializable
data class StoryShare(val storyId: String) : NavKey

/** Status [storyId] als Foto bzw. Video in Chats weiterleiten (ui.stories.StoryForwardScreen). */
@Serializable
data class StoryForward(val storyId: String) : NavKey

/**
 * Feed (docs/feeds.md): neuer Beitrag bzw. – mit [replyAuthor]/[replyId] – ein Kommentar (mit Fotos oder Video: aus der Unterhaltung über die Büroklammer). [text], [images] (Fotos) bzw. [video]
 * (je Datei-URIs) sind vorbelegt, etwa aus Chat-Nachrichten („Im Feed posten“).
 */
@Serializable
data class FeedCompose(
    val replyAuthor: String? = null,
    val replyId: String? = null,
    val text: String = "",
    val images: List<String> = emptyList(),
    val video: String? = null,
    /** Kommentar als Antwort auf diesen Kommentar (Payload.FeedPost.quote). */
    val quoteAuthor: String? = null,
    val quoteId: String? = null,
    /** Eigenen Beitrag mit dieser ID bearbeiten: nur der Text ([text] = der bisherige), Fotos und Video bleiben. */
    val editId: String? = null,
    /** Geplanten Beitrag mit dieser ID bearbeiten: Text, Fotos bzw. Video, Umfrage und Zeitpunkt kommen aus dem Plan. */
    val scheduledId: String? = null,
) : NavKey

/** Einstellungen des Feeds (ui.feed.FeedSettingsScreen). */
@Serializable
data object FeedSettings : NavKey

/** Beiträge der Zeitleiste mit dem Hashtag [tag] (klein geschrieben, ohne „#“; ui.feed.FeedTagScreen). */
@Serializable
data class FeedTag(val tag: String) : NavKey

/**
 * Fotos eines Feed-Beitrags groß und zum Durchwischen (ui.feed.FeedImageViewerScreen); [start] = das angetippte. [files]: bei
 * „Fotos in hoher Qualität“ je Foto seine P2P-Datei (Hex) – dann sind [paths] die Vorschauen, bis die Datei geladen ist.
 */
@Serializable
data class FeedImageViewer(val paths: List<String>, val start: Int = 0, val title: String = "", val files: List<String> = emptyList()) : NavKey

/** Beitrag [id] von [author] mit seinen Kommentaren (ui.feed.FeedThreadScreen). */
@Serializable
data class FeedThread(val author: String, val id: String) : NavKey

/** Feed eines Kontos: seine Beiträge, Folgen bzw. – beim eigenen – Follower (ui.feed.FeedProfileScreen). */
@Serializable
data class FeedProfile(val key: String) : NavKey

/** Wem ich folge, wer mir folgt, Vorschläge aus den Kontakten (ui.feed.FeedPeopleScreen). */
@Serializable
data object FeedPeople : NavKey

/** Ein weiteres Foto oder Video, das nach dem aktuellen in den Status-Editor kommt. */
@Serializable
data class StoryQueueItem(val uri: String, val video: Boolean)

/**
 * Status-Editor für ein Foto oder Video; [queue] = weitere, die danach einzeln bearbeitet werden
 * (mehrere geteilte Fotos), [caption] = vorbelegte Bildunterschrift.
 */
@Serializable
data class StoryEditor(val uri: String, val video: Boolean, val queue: List<StoryQueueItem> = emptyList(), val caption: String = "") : NavKey

/** „Layout“: 2 bis 6 Fotos als Collage für einen Status (ui.stories.StoryCollageScreen), danach der Editor. */
@Serializable
data class StoryCollage(val uris: List<String>) : NavKey

/** Textstatus schreiben; [text] vorbelegt (z. B. geteilter Text oder Link). */
@Serializable
data class TextStory(val text: String = "") : NavKey

/**
 * „Sticker erstellen“ aus dem Bild [uri] (Galerie, Kamera, Foto aus dem Chat): Motiv freistellen, zuschneiden, nacharbeiten.
 * [conversationId]: aus einem Chat geöffnet – dann auch „Senden“ (als Antwort auf [replyTo], mit [thread] in diesen Thread).
 */
@Serializable
data class StickerEditor(val uri: String, val conversationId: String? = null, val replyTo: String? = null, val thread: String? = null) : NavKey

/** Wer meinen Status sieht. */
@Serializable
data object StoryPrivacySettings : NavKey

/** Notruf: auslösen (3 s halten) bzw. den eigenen laufenden Notruf ansehen und beenden. */
@Serializable
data object Sos : NavKey

/** Ein empfangener Notruf mit Karte, „Gesehen“ und „Ich komme“. */
@Serializable
data class SosAlert(val id: String) : NavKey

/** Einstellungen zum Notruf: Notfallkontakte, Notrufe aus der Nähe. */
@Serializable
data object EmergencySettings : NavKey

/**
 * [onExit] schließt die Activity, wenn der unterste Eintrag nicht die Startseite ist und
 * zurückgegangen wird – etwa beim Teilen aus einer anderen App: Dann läuft MeshUp in deren
 * Aufgabe, und nach dem Senden oder Abbrechen geht es zurück zu ihr.
 */
class Navigator(val backStack: NavBackStack<NavKey>, private val onExit: () -> Unit = {}) {
    /** Öffnet [key] – nicht noch einmal, wenn er schon oben liegt (doppelt angetippt: sonst zwei Übergänge ineinander). */
    fun open(key: NavKey) {
        if (backStack.lastOrNull() == key) return
        backStack.add(key)
    }

    /**
     * Sprung in einem Beitrag des Feeds (Benachrichtigung): zum Kommentar [item] (von [itemAuthor], falls bekannt) bzw. – ohne –
     * an den Anfang. Kein Teil des Schlüssels: So gilt er auch, wenn der Beitrag schon offen ist (die Seite bleibt samt
     * angefangenem Kommentar stehen), und „zurück“ führt nicht zweimal durch denselben Beitrag.
     */
    data class FeedJump(val author: String, val id: String, val item: String?, val itemAuthor: String?)

    /** Offener Sprung für ui.feed.FeedThreadScreen; die Seite nimmt ihn weg, sobald sie ihn ausgeführt hat. */
    val feedJump = kotlinx.coroutines.flow.MutableStateFlow<FeedJump?>(null)

    /** Beitrag [id] von [author] aus einer Benachrichtigung öffnen, siehe [FeedJump]. */
    fun openFeedThread(author: String, id: String, item: String? = null, itemAuthor: String? = null) {
        feedJump.value = FeedJump(author, id, item, itemAuthor)
        open(FeedThread(author, id))
    }

    fun back() {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        } else if (backStack.lastOrNull().let { it != null && it != Home && it != Onboarding }) {
            onExit()
        }
    }

    /** Ersetzt den obersten Eintrag (z. B. Kontaktauswahl → Chat). */
    fun replace(key: NavKey) {
        if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex)
        backStack.add(key)
    }

    fun resetTo(key: NavKey) {
        backStack.clear()
        backStack.add(key)
    }

    /** Zum Chat springen: alles über der Startseite verwerfen; [jumpTo] = dort zu dieser Nachricht, [callBack] siehe [Chat]. */
    fun openChat(conversationId: String, jumpTo: String? = null, callBack: Long = 0L) {
        val key = Chat(conversationId, jumpTo = jumpTo, callBack = callBack)
        val shown = key in backStack
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        backStack.add(key)
        if (shown) reopened.tryEmit(Reopened(conversationId, null, jumpTo))
    }

    /** Erneut geöffnet, obwohl die Seite schon im Stapel lag: [root] = der Thread (sonst der Chat selbst), [jumpTo] wie beim Öffnen. */
    data class Reopened(val conversationId: String, val root: String?, val jumpTo: String?)

    /**
     * Ein Chat bzw. Thread wurde erneut geöffnet (Benachrichtigung), lag aber mit demselben Schlüssel schon im Stapel: Die Seite
     * bleibt dann samt Zustand stehen – auch dort, wohin man in ihr gescrollt hatte. Sie hört hier mit und springt selbst zum
     * Neuesten bzw. zur gemeinten Nachricht. Ohne Wiederholung: Eine frisch aufgebaute Seite stellt sich selbst ein.
     */
    val reopened = kotlinx.coroutines.flow.MutableSharedFlow<Reopened>(extraBufferCapacity = 4)

    /**
     * In einen Thread springen (Benachrichtigung, Suche, markierte Nachrichten): alles über der Startseite verwerfen, darunter der
     * Chat – „zurück“ führt in ihn –, darauf der Thread mit [root], dort bei [jumpTo].
     */
    fun openThread(conversationId: String, root: String, jumpTo: String? = null) {
        val key = ChatThread(conversationId, root, jumpTo)
        val shown = key in backStack
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        backStack.add(Chat(conversationId))
        backStack.add(key)
        if (shown) reopened.tryEmit(Reopened(conversationId, root, jumpTo))
    }

    /**
     * Aus einem Thread „Im Chat zeigen“ (bzw. ein Sprung aus ihm in die Haupt-Timeline): Threads und Thread-Liste dieses Chats
     * oben und der Chat darunter machen Platz, dann der Chat neu – dort bei [messageId].
     */
    fun showInChat(conversationId: String, messageId: String) {
        fun ours(key: NavKey?) = key is ChatThread && key.conversationId == conversationId || key is ChatThreads && key.conversationId == conversationId
        while (backStack.size > 1 && ours(backStack.lastOrNull())) backStack.removeAt(backStack.lastIndex)
        if (backStack.size > 1 && (backStack.lastOrNull() as? Chat)?.conversationId == conversationId) backStack.removeAt(backStack.lastIndex)
        backStack.add(Chat(conversationId, jumpTo = messageId))
    }
}

val LocalContainer = staticCompositionLocalOf<AppContainer> { error("Kein AppContainer") }
val LocalNavigator = staticCompositionLocalOf<Navigator> { error("Kein Navigator") }
