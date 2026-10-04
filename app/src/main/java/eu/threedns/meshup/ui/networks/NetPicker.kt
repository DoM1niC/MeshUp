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
import eu.threedns.meshup.share.NetPerson
import eu.threedns.meshup.share.NetPicks
import eu.threedns.meshup.share.TargetGroup
import eu.threedns.meshup.share.TargetSection
import eu.threedns.meshup.ui.chat.ChatPickerSection
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/**
 * Netz-Teil von „Senden an …“ und „Weiterleiten“ ([NetPicks]): Kontakte im Netz zu den Einzelchats (Nummer, Bild) und die
 * Kontaktliste des Netzes ([NetContactBook]) für Kontakte ohne Chat. [loading] = die Liste kommt gerade zum ersten Mal.
 */
class NetPickerState internal constructor(
    val picks: NetPicks,
    val loading: Boolean,
    /** Name des Netzes, dessen Kontaktliste geladen wird („WhatsApp“); null = keins. */
    val network: String?,
    private val ext: Map<String, ExtContactEntity>,
    private val networks: Networks,
) {
    /** Zeile wird gezeigt: fehlendes Profilbild eines Kontakts im Netz holen (wie Networks es für Gezeigtes vorsieht). */
    fun onShown(t: ChatTarget) {
        val person = t.start ?: return
        if (person.avatar != null) return
        ext[person.id]?.let { networks.ensureAvatar(it) }
    }
}

/** Ohne gekoppelte Bridge: [NetPicks.NONE] – die Auswahl sieht aus wie ohne Netze (unauffällig, Plan §5.7). */
@Composable
fun rememberNetPicker(): NetPickerState {
    val container = LocalContainer.current
    val networks = container.networks
    val book = container.netContactBook
    val target = rememberNetTarget()
    val bridges by container.db.net().observeBridges().collectAsStateWithLifecycle(emptyList())
    val paired = remember(bridges) { bridges.filter { it.pairedAt > 0 }.map { it.key } }
    val extFlow = remember(paired) {
        if (paired.isEmpty()) flowOf(emptyList()) else combine(paired.map { container.db.net().observeExtContacts(it) }) { lists -> lists.flatMap { it } }
    }
    val ext by extFlow.collectAsStateWithLifecycle(emptyList())
    val names by networks.networkNames.collectAsStateWithLifecycle()
    val books by book.books.collectAsStateWithLifecycle()
    val loadingKeys by book.loading.collectAsStateWithLifecycle()
    LaunchedEffect(target?.bridgeKey, target?.network) { target?.let { book.refresh(it.bridgeKey, it.network) } }
    val generic = stringResource(R.string.net_generic)
    val byId = remember(ext) { ext.associateBy { it.id } }
    val peers = remember(ext) {
        ext.associate { x ->
            val phones = phonesOf(networks.identifiersOf(x))
            x.id to NetPerson(x.id, x.bridgeKey, x.network, x.name.orEmpty(), phones, x.avatarPath, phones.firstOrNull() ?: x.remoteUserId)
        }
    }
    val key = target?.let { NetContactBook.key(it.bridgeKey, it.network) }
    val list = key?.let { books[it]?.contacts }.orEmpty()
    val people = remember(list, byId) {
        list.map { c -> NetPerson(c.id, c.bridgeKey, c.network, c.name, phonesOf(c.identifiers), byId[c.id]?.avatarPath, c.identifier) }
    }
    val picks = remember(paired, people, peers, names, generic) {
        if (paired.isEmpty()) NetPicks.NONE else NetPicks(people, peers, names, generic, ::readablePhone, paired.toSet())
    }
    return NetPickerState(picks, loading = key != null && key in loadingKeys && list.isEmpty(), target?.name, byId, networks)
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

private fun phonesOf(identifiers: List<String>): List<String> =
    identifiers.filter { it.startsWith("tel:") }.map { it.removePrefix("tel:") }.filter { it.isNotBlank() }

/** Telefonnummer lesbar („+49 170 1234567“) – nach den Regeln des Landes des Geräts. */
private fun readablePhone(number: String): String =
    runCatching { android.telephony.PhoneNumberUtils.formatNumber(number, java.util.Locale.getDefault().country) }.getOrNull()?.takeIf { it.isNotBlank() } ?: number
