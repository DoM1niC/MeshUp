package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.LayoutBoundsHolder
import androidx.compose.ui.layout.layoutBounds
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.networks.NetAvatars
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Info zu einem Netz-Chat bzw. einem Kontakt in einem anderen Netz ([id] = `x:`-ID, Plan „MeshUp-Bridges“ §7.5): Name,
 * Plakette, Kennungen (Telefonnummer), Teilnehmer und die ehrliche Kennzeichnung – keine Sicherheitsnummer, kein
 * „verifiziert“, keine Anrufe über MeshUp. Das Profilbild öffnet sich beim Antippen groß wie bei MeshUp-Kontakten (es ist
 * schon das große Bild des Netzes); der Online-Status steht live darunter (Bridge-Link 1.4).
 */
@Composable
fun NetInfoScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val repo = container.repository
    val net = container.db.net()
    val conversation by repo.conversation(id).collectAsStateWithLifecycle(null)
    val conv = conversation?.takeIf { it.type == ConversationType.NETWORK }
    // Kontakt: der Ghost selbst bzw. das Gegenüber eines Einzelchats.
    val contactId = if (conv != null) conv.peerKey else id
    val contactFlow = remember(contactId) { contactId?.let { net.observeExtContact(it) } ?: flowOf(null) }
    val contact by contactFlow.collectAsStateWithLifecycle(null)
    val members by repo.groupMembers(id).collectAsStateWithLifecycle(emptyList())
    val network = conv?.network ?: contact?.network
    val networkName = rememberNetworkName(network)
    val group = conv != null && conv.peerKey == null
    val title = conv?.title?.takeIf { it.isNotBlank() } ?: contact?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.net_unknown_contact)
    val identifiers = remember(contact) { contact?.let { container.networks.identifiersOf(it) }.orEmpty() }
    val bridges by net.observeBridges().collectAsStateWithLifecycle(emptyList())
    val bridgeName = bridges.firstOrNull { it.key == (conv?.bridgeKey ?: contact?.bridgeKey) }?.name
    // Einzelchat mit diesem Kontakt (von der Info eines Gruppenmitglieds aus).
    val dmFlow = remember(id, conv) { if (conv == null) repo.chatList() else flowOf(emptyList()) }
    val chats by dmFlow.collectAsStateWithLifecycle(emptyList())
    val dm = chats.firstOrNull { it.conversation.type == ConversationType.NETWORK && it.conversation.peerKey == id }?.conversation
    // Online-Status (Bridge-Link 1.4): Auch die Info zählt als „schaut hin“ – wie in der App des Netzes.
    val watchedChat = conv?.id ?: dm?.id
    LifecycleResumeEffect(watchedChat) {
        val source = "app:info:$id"
        container.networks.watch(source, watchedChat)
        onPauseOrDispose { container.networks.watch(source, null) }
    }
    val presence by container.networks.presence.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // Beim Öffnen: Profilbild holen, Info laut Netz auffrischen (Info höchstens alle paar Stunden, Bild alle paar Minuten).
    LaunchedEffect(contact?.id, contact?.avatar) {
        contact?.let {
            container.networks.ensureAvatar(it)
            container.networks.refreshGhostInfo(it)
        }
    }
    // Teilnehmer einer Netz-Gruppe: Bild (und Name) der Kontakte im Netz aus ext_contacts. Geholt wird ein fehlendes Bild
    // erst, wenn seine Zeile zu sehen ist – große Gruppen hätten sonst Hunderte Abrufe auf einmal.
    val memberIds = remember(members, group) { if (group) NetAvatars.netIds(members.map { it.memberKey }) else emptyList() }
    val peopleFlow = remember(memberIds) { NetAvatars.observe(memberIds, net::observeExtContactsIn) }
    val people by peopleFlow.collectAsStateWithLifecycle(emptyList())
    val personByKey = remember(people) { people.associateBy { it.id } }
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val memberPictures = remember(members, personByKey, profile.avatarPath) {
        NetAvatars.memberPictures(members.map { it.memberKey }, container.identities::isMine, profile.avatarPath, personByKey)
    }
    // Teilnehmerzeilen, die gerade zu sehen sind (im sichtbaren Teil der Seite, [viewport]) – nur für sie wird geholt.
    // Networks.ensureAvatar holt nur fehlende Bilder, jedes nur einmal gleichzeitig und nach einem Fehlschlag erst nach einer
    // Pause wieder.
    val viewport = remember { LayoutBoundsHolder() }
    val shownMembers = remember { MutableStateFlow<Set<String>>(emptySet()) }
    LaunchedEffect(peopleFlow) {
        combine(shownMembers, peopleFlow) { shown, list -> list.filter { it.id in shown } }.collect { list ->
            list.forEach { container.networks.ensureAvatar(it) }
        }
    }
    // Favorit ist eine MeshUp-Einstellung des Chats (der Einzelchat mit dem Kontakt bzw. dieser Chat).
    val chatForFavorite = conv ?: dm
    val phones = remember(identifiers) { identifiers.filter { it.startsWith("tel:") }.map { formatPhone(it.removePrefix("tel:")) } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(if (group) R.string.net_info_group else R.string.net_info_contact)) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                // Sichtbarer Teil der Seite: Darin gelten Teilnehmerzeilen als gezeigt (onVisibilityChanged).
                .layoutBounds(viewport)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))
            val avatarPath = if (group) conv?.avatarPath else contact?.avatarPath
            Avatar(
                avatarPath,
                112.dp,
                group = group,
                name = title,
                colorKey = id,
                modifier = Modifier.clip(CircleShape).clickable(enabled = avatarPath != null) { avatarPath?.let { nav.open(ImageViewer(it, title)) } },
            )
            Spacer(Modifier.height(12.dp))
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(6.dp))
            NetBadge(networkName)
            // Kennungen im Netz: Telefonnummer (formatiert) bzw. Benutzername.
            val shown = phones + identifiers.filter { !it.startsWith("tel:") }.map { it.removePrefix("mailto:") }
            if (shown.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(shown.joinToString(" · "), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Nur, was das Netz liefert: Unternehmen und „zuletzt online“.
            contact?.business?.takeIf { it.isNotBlank() }?.let {
                Text(stringResource(R.string.net_info_business, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Online-Status wie im Chat-Kopf (live, mit den Regeln der Gegenseitigkeit); ausgeschaltet nur „zuletzt online“
            // aus der letzten Abfrage der Info.
            val presenceLine = if (!group && contactId != null && container.networks.presenceAllowed(settings)) {
                eu.threedns.meshup.ui.chat.netPresenceLine(presence[contactId], contact, settings)
            } else {
                contact?.lastSeen?.takeIf { it > 0 }?.let { Format.lastSeen(it) }.orEmpty()
            }
            if (presenceLine.isNotEmpty()) {
                Text(presenceLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (group) {
                Text(
                    pluralStringResource(R.plurals.net_info_members, members.size, members.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            conv?.netKind?.takeIf { it == "channel" }?.let {
                Text(stringResource(R.string.net_channel_read_only), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Info-Text im Netz („About“) samt Datum.
            contact?.about?.takeIf { it.isNotBlank() && !group }?.let { about ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Text(stringResource(R.string.net_info_about), style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(about, style = MaterialTheme.typography.bodyLarge)
                    (contact?.aboutAt ?: 0L).takeIf { it > 0 }?.let {
                        Text(Format.date(it, withYear = true), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            NetSecurityCard(networkName, network, Modifier.padding(horizontal = 16.dp))
            bridgeName?.let {
                Text(
                    stringResource(R.string.net_info_bridge, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            if (conv != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { repo.setMuted(conv.id, !conv.muted) } }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.NotificationsOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(28.dp))
                    Text(stringResource(R.string.net_info_mute), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = conv.muted, onCheckedChange = { scope.launch { repo.setMuted(conv.id, it) } })
                }
                // Im Netz archiviert (MeshUp zeigt den Chat trotzdem in der Liste).
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { container.networks.setChatArchived(conv, !conv.netArchived) } }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Archive, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(28.dp))
                    Text(stringResource(R.string.net_info_archived, networkName), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = conv.netArchived, onCheckedChange = { scope.launch { container.networks.setChatArchived(conv, it) } })
                }
            } else if (dm != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { nav.open(Chat(dm.id)) }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Chat, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(28.dp))
                    Text(stringResource(R.string.net_info_open_chat), style = MaterialTheme.typography.bodyLarge)
                }
            }
            chatForFavorite?.let { fav ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { repo.setFavorite(fav.id, !fav.favorite) } }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (fav.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(28.dp))
                    Text(
                        stringResource(if (fav.favorite) R.string.contacts_remove_from_favorites else R.string.contacts_add_to_favorites),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            if (group && members.isNotEmpty()) {
                Text(
                    stringResource(R.string.net_info_participants),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    for (m in members.sortedWith(compareByDescending<eu.threedns.meshup.data.db.GroupMemberEntity> { it.admin }.thenBy { it.name.lowercase() })) {
                        key(m.memberKey) {
                            val mine = container.identities.isMine(m.memberKey)
                            val person = personByKey[m.memberKey]
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    // Erst nach kurzem Hinsehen: Wer schnell durch eine große Gruppe wischt, holt nicht alle Bilder.
                                    .onVisibilityChanged(minDurationMs = MEMBER_SEEN_MS, viewportBounds = viewport) { visible ->
                                        shownMembers.update { if (visible) it + m.memberKey else it - m.memberKey }
                                    }
                                    .clickable(enabled = !mine) { nav.open(eu.threedns.meshup.ui.nav.NetInfo(m.memberKey)) }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val name = if (mine) {
                                    stringResource(R.string.chat_you)
                                } else {
                                    m.name.ifBlank { person?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.net_unknown_contact) }
                                }
                                // Bild des Kontakts im Netz (bzw. das eigene) – bisher standen hier immer nur Initialen.
                                Avatar(memberPictures[m.memberKey], 40.dp, name = name, colorKey = m.memberKey)
                                Spacer(Modifier.width(14.dp))
                                Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                                if (m.admin) Text(stringResource(R.string.net_info_admin), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** So lange muss eine Teilnehmerzeile zu sehen sein, bevor ihr fehlendes Profilbild geholt wird (ms). */
private const val MEMBER_SEEN_MS = 250L

/** Telefonnummer lesbar („+49 170 1234567“) – nach den Regeln des Landes des Geräts. */
private fun formatPhone(number: String): String =
    runCatching { android.telephony.PhoneNumberUtils.formatNumber(number, java.util.Locale.getDefault().country) }.getOrNull() ?: number
