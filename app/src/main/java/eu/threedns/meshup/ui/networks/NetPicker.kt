package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.networks.NetContactBook
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.share.ChatTarget
import eu.threedns.meshup.share.NetPicks
import eu.threedns.meshup.share.PickerSources
import eu.threedns.meshup.share.TargetGroup
import eu.threedns.meshup.share.TargetSection
import eu.threedns.meshup.ui.chat.ChatPickerSection
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

/**
 * Netz-Teil von „Senden an …“ und „Weiterleiten“ ([NetPicks]): Kontakte im Netz zu den Einzelchats (Nummer, Bild) und die
 * Kontaktliste des Netzes ([NetContactBook]) für Kontakte ohne Chat. [loading] = die Liste kommt gerade zum ersten Mal.
 */
class NetPickerState internal constructor(
    val picks: NetPicks,
    /** [picks] steht (Kopplungen und Kontakte im Netz gelesen) – vorher noch keine Auswahl zeigen, sonst springen die Zeilen. */
    val ready: Boolean,
    val loading: Boolean,
    /** Name des Netzes, dessen Kontaktliste gerade geladen wird („WhatsApp“); null = keins. */
    val network: String?,
    private val ext: Map<String, ExtContactEntity>,
    private val networks: Networks,
) {
    /**
     * Zeile wird gezeigt: fehlendes Profilbild eines Kontakts im Netz holen (wie Networks es für Gezeigtes vorsieht) – für
     * Kontakte ohne Chat ([ChatTarget.start]) wie für Einzelchats im Netz ([ChatTarget.peer]). ensureShownAvatar holt nur,
     * was fehlt (auch eine gelöschte Datei), jedes Bild nur einmal gleichzeitig und nach einem Fehlschlag gebremst; ohne
     * bekannte Bildadresse fragt es die Bridge einmal nach der Info des Kontakts, die das Bild mitmeldet.
     */
    fun onShown(t: ChatTarget) {
        val id = t.start?.id ?: t.peer ?: return
        ext[id]?.let { networks.ensureShownAvatar(it) }
    }

    /**
     * Schlüssel für den Aufruf von [onShown] einer Zeile: die Bildadresse ihres Kontakts. Meldet die Bridge sie erst nach dem
     * Zeigen (Antwort auf „ghost_info“), ruft die Zeile [onShown] erneut – und das Bild kommt, solange sie zu sehen ist.
     */
    fun avatarKey(t: ChatTarget): String? = (t.start?.id ?: t.peer)?.let { ext[it]?.avatar }
}

/**
 * Ohne gekoppelte Bridge: [NetPicks.NONE] – die Auswahl sieht aus wie ohne Netze (unauffällig, Plan §5.7). Zusammengestellt
 * im Hintergrund: Mit Hunderten Kontakten im Netz kostet das spürbar (Kennungen lesen), und jedes nachgeladene Profilbild
 * eines Kontakts ändert ext_contacts – auf dem UI-Thread ruckelte dabei die Liste.
 */
@Composable
fun rememberNetPicker(): NetPickerState {
    val container = LocalContainer.current
    val networks = container.networks
    val book = container.netContactBook
    val targets = rememberNetTargets()
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(null)
    val paired = remember(bridges) { bridges?.filter { it.pairedAt > 0 }?.map { it.key } }
    val extFlow = remember(paired) {
        when {
            paired == null -> flowOf(null)
            paired.isEmpty() -> flowOf(emptyList())
            else -> combine(paired.map { container.db.net().observeExtContacts(it) }) { lists -> lists.flatMap { it } }
        }
    }
    val ext by extFlow.collectAsStateWithLifecycle(null)
    val names by networks.networkNames.collectAsStateWithLifecycle()
    val books by book.books.collectAsStateWithLifecycle()
    val loadingKeys by book.loading.collectAsStateWithLifecycle()
    // Die Kontaktlisten aller verbundenen Netze (etwa WhatsApp und Snapchat) – je Netz ein Abschnitt in der Auswahl.
    LaunchedEffect(targets) { targets.forEach { book.refresh(it.bridgeKey, it.network) } }
    val generic = stringResource(R.string.net_generic)
    val byId = remember(ext) { ext.orEmpty().associateBy { it.id } }
    val keys = targets.map { NetContactBook.key(it.bridgeKey, it.network) }
    val list = remember(keys, books) { keys.flatMap { books[it]?.contacts.orEmpty() } }
    // Dieselbe Zusammenstellung wie am Computer („forwardTargets“, DesktopApi).
    val picks by produceState<NetPicks?>(null, paired, list, ext, names, generic) {
        val p = paired ?: return@produceState
        val x = ext ?: return@produceState
        value = withContext(Dispatchers.Default) {
            PickerSources.netPicks(p.toSet(), list, x, networks::identifiersOf, names, generic, PickerSources::readablePhone)
        }
    }
    // Ein Netz, dessen Liste gerade zum ersten Mal kommt: „Kontakte werden geladen …“ unter seinem Abschnitt.
    val loading = targets.firstOrNull { t -> NetContactBook.key(t.bridgeKey, t.network).let { it in loadingKeys && books[it]?.contacts.isNullOrEmpty() } }
    return NetPickerState(picks ?: NetPicks.NONE, ready = picks != null, loading = loading != null, loading?.name, byId, networks)
}

/** Die Kontaktliste des Netzes kommt noch: „Kontakte werden geladen …“ unter „Über WhatsApp“ (am Ende der Auswahl). */
fun LazyListScope.netLoadingItems(net: NetPickerState, sections: List<TargetGroup>) {
    val network = net.network ?: return
    if (!net.loading) return
    if (sections.lastOrNull()?.let { it.section == TargetSection.NETWORK && it.network == network } != true) {
        item(key = "net-loading-head") { ChatPickerSection(stringResource(R.string.net_new_chat_section, network)) }
    }
    item(key = "net-loading") {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.net_new_chat_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
