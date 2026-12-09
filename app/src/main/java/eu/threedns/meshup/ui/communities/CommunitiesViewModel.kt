package eu.threedns.meshup.ui.communities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.groups.CommunityInviteRules
import eu.threedns.meshup.data.db.SearchHit
import eu.threedns.meshup.networks.CommunityFilter
import eu.threedns.meshup.networks.NetCommunities
import eu.threedns.meshup.networks.NetCommunity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/**
 * Stand des Reiters „Communitys“ (networks.NetCommunity): die Übersicht aus den Communitys gekoppelter Bridges und den
 * MeshUp-eigenen (data.MeshCommunities) samt ihren Gruppen in der geteilten Chatliste, dazu die Netze, in denen sich eine neue
 * Community anlegen lässt (MeshUp geht immer).
 */
class CommunitiesViewModel(c: AppContainer) : ViewModel() {
    private fun <T> stateOf(flow: Flow<T>, initial: T): StateFlow<T> = flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    /** Hat die Übersicht schon einmal geladen? Vorher zeigt der Reiter den Ladeindikator statt „Noch keine Communitys“. */
    private val overviewLoaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = overviewLoaded

    val overview: StateFlow<List<NetCommunity.Block>> = stateOf(
        combine(
            c.db.net().observeSpaces(),
            c.repository.sharedChatList,
            c.meshCommunities.observeCommunities(),
            c.meshCommunities.observeGroups(),
        ) { spaces, rows, mesh, groups -> NetCommunity.overview(spaces, rows, mesh, groups) }.flowOn(Dispatchers.Default)
            .onEach { overviewLoaded.value = true },
        emptyList(),
    )

    /** Netze mit community.v1 und verbundenem Login – zusätzlich zu MeshUp unter „Neue Community“. */
    val targets: StateFlow<List<NetCommunities.Target>> = stateOf(
        combine(c.db.net().observeBridges(), c.db.net().observeLogins(), c.networks.networkNames) { b, l, names -> c.networks.communities.targets(b, l, names) },
        emptyList(),
    )

    /**
     * Einladungen oben im Reiter (data.CommunityInvites): eingehend, offen bzw. angenommen (Beitritt läuft), nicht abgelaufen – je
     * Community die neueste. Beim ersten Abonnieren räumt es Abgelaufenes weg.
     */
    val invites: StateFlow<List<CommunityInviteEntity>> = stateOf(
        c.communityInvites.observe().onStart { runCatching { c.communityInvites.purge() } }
            .map { CommunityInviteRules.shown(it, System.currentTimeMillis()) }.flowOn(Dispatchers.Default),
        emptyList(),
    )

    /**
     * Gruppen der MeshUp-Communitys, in denen ich nicht bin (Community → Gruppen laut Community-Stand) – die Suche findet sie mit
     * (networks.CommunityFilter.unjoined).
     */
    val unjoined: StateFlow<Map<String, List<NetCommunity.RemoteGroup>>> = stateOf(
        combine(c.repository.sharedChatList, c.meshCommunities.observeGroups()) { rows, groups ->
            CommunityFilter.unjoined(groups, rows.associate { it.conversation.id to it.conversation })
        }.flowOn(Dispatchers.Default),
        emptyMap(),
    )

    /**
     * Suche in den Nachrichten der Community-Chats (ab zwei Zeichen, gedrosselt wie in der Chatliste) – „Nachrichten in
     * Communitys“ unter den Karten.
     */
    val messageQuery = MutableStateFlow("")

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val messageHits: StateFlow<List<SearchHit>> = stateOf(
        messageQuery.debounce(250).mapLatest { q ->
            if (q.trim().length < CommunityFilter.MIN_MESSAGE_QUERY) emptyList() else c.repository.searchCommunityMessages(q)
        },
        emptyList(),
    )

    /** Ist überhaupt eine Bridge gekoppelt? (Erst dann erwähnt der leere Zustand Netze.) */
    val anyPaired: StateFlow<Boolean> = stateOf(c.db.net().observeAnyPaired(), false)

    val networkNames = c.networks.networkNames
}
