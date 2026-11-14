package eu.threedns.meshup.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.RelayStats
import eu.threedns.meshup.mesh.ConnectedPeer
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.ui.stories.observeStoryRings
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    private fun <T> stateOf(flow: kotlinx.coroutines.flow.Flow<T>, initial: T): StateFlow<T> =
        flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    /** Geteilte, gedrosselte Chatliste (ChatRepository.sharedChatList) – dieselbe Abfrage wie Widgets und Computer. */
    val chats: StateFlow<List<ChatListRow>> = stateOf(c.repository.sharedChatList, emptyList())

    /** Hat die Datenbank schon geantwortet? Vorher zeigen die Reiter den Ladeindikator statt „noch keine …“. */
    val chatsLoaded: StateFlow<Boolean> = stateOf(c.repository.sharedChatList.map { true }, false)
    val contacts: StateFlow<Map<String, ContactEntity>> =
        stateOf(c.repository.allContacts().map { list -> list.associateBy { it.key } }, emptyMap())
    val calls = stateOf(c.db.calls().observeAll(), emptyList())
    val callsLoaded: StateFlow<Boolean> = stateOf(c.db.calls().observeAll().map { true }, false)
    val peers: StateFlow<List<ConnectedPeer>> = c.engine.peers
    val typing = c.engine.typing

    /** Netze über eine Bridge: Tippen in Netz-Chats, Namen der Netze und welche Netze Chats haben (Plakette, Filter). */
    val netTyping = c.networks.typing
    val networkNames = c.networks.networkNames
    val chatNetworks: StateFlow<List<String>> = stateOf(c.db.net().observeChatNetworks(), emptyList())
    val presence = c.engine.presence

    /** Online-Status von Netz-Kontakten laut Bridge (Matrix laufend, WhatsApp nur bei geöffnetem Chat). */
    val netPresence = c.networks.presence
    val unreadChats = stateOf(c.repository.unreadChats, 0)

    /** Ring um das Profilbild in der Chatliste ([observeStoryRings]). */
    val storyRings: StateFlow<Map<String, List<Boolean>>> = stateOf(observeStoryRings(c), emptyMap())

    /** Letzte Nachrichten, die eigene, von allen abgespielte Sprachnachrichten sind – blaues Mikrofon in der Vorschau. */
    val voiceHeard: StateFlow<Set<String>> = stateOf(c.repository.lastVoiceHeard(), emptySet())
    val relayStats = stateOf(c.db.envelopes().observeRelayStats(), RelayStats(0, 0))
    /** Eigene Nachrichten, die noch nicht überall angekommen sind (Zeile „Mesh-Weiterleitung“ in „In der Nähe“). */
    val pendingMessages = stateOf(c.delivery.pending().map { eu.threedns.meshup.delivery.PendingReasons.messageCount(it) }, 0)
    val tcpState: StateFlow<TransportState> = c.tcp.state
    val bleState: StateFlow<TransportState> = c.ble.state
    val meshNodeState: StateFlow<TransportState> = c.relay.state
    val settings = c.settings.settings

    /**
     * Suche in allen Chats (ab zwei Zeichen) – einmal je Eingabe wie die Suche im Chat: Sie läuft durch alle Nachrichten und
     * lief vorher bei jeder Änderung der Datenbank neu.
     */
    val messageQuery = kotlinx.coroutines.flow.MutableStateFlow("")
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    val messageHits: StateFlow<List<eu.threedns.meshup.data.db.SearchHit>> = stateOf(
        messageQuery.debounce(250).mapLatest { q ->
            if (q.trim().length < 2) emptyList() else c.repository.searchMessages(q)
        },
        emptyList(),
    )
    val profile = c.settings.profile

    /** Live-Standorte (eigene und mit mir geteilte) – für den Menüpunkt „Live-Standorte“. */
    val liveLocations = stateOf(c.repository.observeLiveMap(System.currentTimeMillis()), emptyList())

    fun setPinned(ids: Collection<String>, pinned: Boolean) = viewModelScope.launch {
        ids.forEach { c.repository.setPinned(it, pinned) }
    }

    fun setMuted(ids: Collection<String>, muted: Boolean) = viewModelScope.launch {
        ids.forEach { c.repository.setMuted(it, muted) }
    }

    fun setFavorite(ids: Collection<String>, favorite: Boolean) = viewModelScope.launch {
        ids.forEach { c.repository.setFavorite(it, favorite) }
    }

    /** Archivieren bzw. zurückholen (ChatRepository.setArchived). */
    fun setArchived(ids: Collection<String>, archived: Boolean) = viewModelScope.launch {
        ids.forEach { c.repository.setArchived(it, archived) }
    }

    fun delete(ids: Collection<String>) = viewModelScope.launch {
        ids.forEach { c.repository.deleteChat(it) }
    }

    /** Anrufe aus der Anrufliste löschen (die Hinweise in den Chats bleiben), auch auf den anderen eigenen Geräten. */
    fun deleteCalls(ids: Collection<String>) = viewModelScope.launch { c.repository.deleteCalls(ids) }

    /** „Anrufliste löschen“. */
    fun clearCallLog() = viewModelScope.launch { c.repository.clearCallLog() }

    /** Als gelesen markieren – ein als ungelesen markierter Netz-Chat auch im Netz (ChatRepository.setMarkedUnread). */
    fun markRead(ids: Collection<String>) = viewModelScope.launch {
        ids.forEach { c.repository.setMarkedUnread(it, false) }
    }

    /** Als ungelesen markieren, wie bei WhatsApp (und im Menü der Chatliste am Computer); Netz-Chats auch im Netz. */
    fun markUnread(ids: Collection<String>) = viewModelScope.launch {
        ids.forEach { c.repository.setMarkedUnread(it, true) }
    }

    /** Das Konto hinter einem verbundenen Gerät als Kontakt (Mehrgeräte: nie den Geräteschlüssel eines Zweitgeräts). */
    suspend fun addPeer(peer: ConnectedPeer): String = c.repository.addContact(peer.account, peer.name, verified = false)

    /** Eigenes Konto – eigene Geräte erscheinen nicht unter „In der Nähe“. */
    val myKey: String get() = c.myKey

    fun localAddresses(): List<String> = c.tcp.localAddresses()
    fun port(): Int = c.tcp.port

    suspend fun connect(address: String, remember: Boolean): Boolean {
        if (remember) c.settings.addManualPeer(address.trim())
        return c.tcp.connectTo(address) != null
    }

    fun removeManualPeer(address: String) = viewModelScope.launch { c.settings.removeManualPeer(address) }

    fun restartBluetooth() = c.engine.restartTransport(eu.threedns.meshup.mesh.TransportKind.BLUETOOTH)

    fun restartLan() = c.engine.restartTransport(eu.threedns.meshup.mesh.TransportKind.LAN)

    fun startCall(key: String, video: Boolean = false): String? = c.calls.startCall(key, video)
}
