package eu.threedns.meshup.ui.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.delivery.DeliveryRoute
import eu.threedns.meshup.delivery.DeliveryTexts
import eu.threedns.meshup.delivery.PendingInfo
import eu.threedns.meshup.delivery.PendingReason
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.NetReceipts
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.StatusTicks
import eu.threedns.meshup.ui.components.rowInset
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.delivery.RelayInfoSheet
import eu.threedns.meshup.ui.delivery.RouteLine
import eu.threedns.meshup.ui.delivery.TTL_DAYS
import eu.threedns.meshup.ui.delivery.rememberPendingInfos
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.MediaViewer
import eu.threedns.meshup.ui.nav.MessageInfo
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.theme.MeshTheme
import java.util.Calendar
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf

/** Stand eines Empfängers in der Nachrichteninfo, vom höchsten zum niedrigsten. */
internal enum class InfoStage { OPENED, READ, DELIVERED, PENDING }

/**
 * Höchster Stand von [r]. [extra] = „Abgespielt“ (Sprachnachricht) bzw. „Geöffnet“ („Einmal
 * ansehen“) zählt eigens – beides heißt auch gelesen.
 */
internal fun infoStage(r: ReceiptEntity, extra: Boolean): InfoStage = when {
    extra && r.openedAt != null -> InfoStage.OPENED
    r.readAt != null -> InfoStage.READ
    r.deliveredAt != null -> InfoStage.DELIVERED
    else -> InfoStage.PENDING
}

/** Wie die Nachrichteninfo einen Zeitpunkt nennt. */
internal sealed interface InfoTime {
    data object JustNow : InfoTime

    data class MinutesAgo(val minutes: Int) : InfoTime

    data object Today : InfoTime

    data object Yesterday : InfoTime

    data class Earlier(val withYear: Boolean) : InfoTime
}

/** Wie bei WhatsApp: in der ersten Stunde „vor 53 Minuten“, danach Tag und Uhrzeit. */
internal fun infoTimeOf(time: Long, now: Long): InfoTime {
    val ago = now - time
    return when {
        ago < 60_000 -> InfoTime.JustNow
        ago < 3_600_000 -> InfoTime.MinutesAgo((ago / 60_000).toInt())
        Format.isSameDay(time, now) -> InfoTime.Today
        Format.isSameDay(time, now - 24 * 3_600_000L) -> InfoTime.Yesterday
        else -> InfoTime.Earlier(withYear = yearOf(time) != yearOf(now))
    }
}

private fun yearOf(time: Long) = Calendar.getInstance().apply { timeInMillis = time }.get(Calendar.YEAR)

@Composable
internal fun infoTimeText(time: Long?, now: Long): String {
    if (time == null || time <= 0) return stringResource(R.string.msginfo_none)
    return when (val t = infoTimeOf(time, now)) {
        InfoTime.JustNow -> stringResource(R.string.msginfo_just_now)
        is InfoTime.MinutesAgo -> pluralStringResource(R.plurals.msginfo_minutes_ago, t.minutes, t.minutes)
        InfoTime.Today -> stringResource(R.string.msginfo_today_at, Format.time(time))
        InfoTime.Yesterday -> stringResource(R.string.msginfo_yesterday_at, Format.time(time))
        is InfoTime.Earlier -> stringResource(R.string.msginfo_date_at, Format.date(time, t.withYear), Format.time(time))
    }
}

/** Noch nicht zugestellt: unterwegs über andere Geräte oder noch wartend. */
@Composable
private fun pendingText(r: ReceiptEntity?): String =
    r?.sentAt?.let { stringResource(R.string.chat_info_in_transit, Format.time(it)) } ?: stringResource(R.string.chat_info_waiting)

/**
 * Noch nicht zugestellt: der wahrscheinliche Grund für [name] (siehe delivery.PendingReasons) samt „seit … · läuft …
 * ab“; ohne Umschlag bei einer fehlgeschlagenen Nachricht „abgelaufen“, sonst wie bisher.
 */
private fun pendingReason(info: PendingInfo?, name: String, failed: Boolean, now: Long): Pair<String, String?>? = when {
    info != null -> DeliveryTexts.reason(info.reason, name, now) to DeliveryTexts.details(info, now)
    failed -> DeliveryTexts.reason(PendingReason.Expired, name, now) to null
    else -> null
}

/**
 * „Nachrichteninfo“ wie bei WhatsApp: oben die Nachricht als Blase auf dem Chat-Hintergrund, darunter
 * im Einzelchat „Gelesen“ und „Zugestellt“ mit Zeitpunkt (bei Sprachnachrichten zusätzlich
 * „Abgespielt“, bei „Einmal ansehen“ „Geöffnet“), in Gruppen je Mitglied in Abschnitten nach Stand.
 * In Netz-Chats nur, was das Netz über die Bridge meldet, mit Plakette und Hinweisen ([netInfoItems]).
 * Alles läuft live mit; verschwindet die Nachricht, geht es zurück zum Chat.
 */
@Composable
fun MessageInfoScreen(conversationId: String, openedId: String) {
    // Netz-Chat: Mit der Bestätigung der Bridge bekommt die eigene Sendung eine neue ID (MessageRekeys) – ihr folgen.
    val moves by eu.threedns.meshup.data.MessageRekeys.moves.collectAsStateWithLifecycle()
    val messageId = moves.current(openedId)
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val repo = container.repository
    // null = noch nicht geladen, sonst die Nachricht (oder ihr Fehlen).
    val loaded by produceState<Result<eu.threedns.meshup.data.db.MessageRow?>?>(null, messageId) {
        repo.messageRow(messageId).collect { value = Result.success(it) }
    }
    val row = loaded?.getOrNull()
    val conversation by remember(conversationId) { repo.conversation(conversationId) }.collectAsStateWithLifecycle(null)
    val receipts by remember(messageId) { repo.receipts(messageId) }.collectAsStateWithLifecycle(emptyList())
    // Mehrgeräte: Empfänger, die dieses Zweitgerät nur über das Hauptgerät erreicht – und das hat noch nicht abgeholt.
    val waiting by remember(messageId) { repo.waitingForPrimary(messageId) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(conversationId) { repo.groupMembers(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val keys = remember(receipts) { receipts.map { it.recipientKey } }
    val contacts by remember(keys) { if (keys.isEmpty()) flowOf(emptyList()) else repo.contacts(keys) }.collectAsStateWithLifecycle(emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    // Als Zustand weitergereicht: Gelesen wird die Wiedergabe nur in der Blase (VoiceContent), nicht hier 20-mal je Sekunde.
    val playback = container.voicePlayer.state.collectAsStateWithLifecycle()
    // Spielt die Sprachnachricht, bleibt das Display an – wie im Chat, danach gilt wieder die eingestellte Zeit.
    val voicePlaying by remember(playback) { androidx.compose.runtime.derivedStateOf { playback.value.playing } }
    val files by remember(conversationId) { container.db.files().observeForConversation(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val polls by remember(conversationId) { repo.polls(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val votes by remember(conversationId) { repo.pollVotes(conversationId) }.collectAsStateWithLifecycle(emptyList())
    // Hintergrund wie im Chat (eigener des Chats oder der aus den Einstellungen).
    val backdrop = rememberChatBackdrop(conversationId, settings)
    // Warum noch nicht zugestellt – je Empfänger, live (Verbindungen, Mesh-Node, Push).
    val pendingInfos = rememberPendingInfos(messageId)
    var relayInfo by remember { mutableStateOf(false) }
    // „vor 3 Minuten“ soll mitlaufen.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(20_000)
            value = System.currentTimeMillis()
        }
    }

    // Gelöscht oder Chat geleert: Hier gibt es nichts mehr zu zeigen.
    LaunchedEffect(loaded, messageId) {
        if (loaded != null && (row == null || row.message.deleted)) {
            // Kurz warten: Beim Wechsel der ID (siehe oben) fehlt die Nachricht einen Augenblick – unter der alten schon, unter
            // der neuen noch. Kommt sie, beginnt dieser Effekt neu und schließt nichts.
            delay(500)
            if (nav.backStack.lastOrNull() == MessageInfo(conversationId, openedId)) nav.back()
        }
    }

    // Broadcast-Liste: wie in einer Gruppe je Empfänger (Stand seiner Kopie im Einzelchat).
    val group = conversation?.type == ConversationType.GROUP || conversation?.type == ConversationType.BROADCAST
    // Netz-Chat über eine Bridge: Stände laut Netz (NetReceipts); Leser sind Kontakte im Netz – Name und Bild wie im Chat.
    val network = conversation?.type == ConversationType.NETWORK
    // Meldet das Netz „abgespielt“ (Bridge-Link 1.20)? Dann kein Hinweis, dass es fehlt.
    val playedReported by produceState(false, conversation?.bridgeKey, conversation?.network) {
        value = conversation?.takeIf { network }?.let { container.networks.reportsPlayed(it) } == true
    }
    val netIds = remember(keys, network, conversation?.peerKey) {
        if (network) (keys + listOfNotNull(conversation?.peerKey)).filter { NetIds.isExternal(it) }.distinct() else emptyList()
    }
    val people by remember(netIds) { if (netIds.isEmpty()) flowOf(emptyList()) else container.db.receipts().observeNetPeople(netIds) }
        .collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(people) { people.filter { it.avatarPath == null }.forEach { container.networks.ensureAvatar(it) } }
    val personByKey = remember(people) { people.associateBy { it.id } }
    val selfKey = conversation?.selfKey ?: container.myKey
    // In anonymen Gruppen tritt man unter einem Pseudonym auf – ohne Profilbild.
    val anonymousName = conversation?.selfKey?.let { key -> members.firstOrNull { it.memberKey == key }?.name }
    val contactByKey = remember(contacts) { contacts.associateBy { it.key } }
    val memberByKey = remember(members) { members.associateBy { it.memberKey } }
    val you = stringResource(R.string.poll_you)
    fun nameOf(key: String): String =
        contactByKey[key]?.displayName() ?: memberByKey[key]?.name?.ifBlank { null } ?: ChatRepository.fallbackName(key)

    Scaffold(
        modifier = Modifier.keepScreenOnWhile(voicePlaying),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.chat_info_title)) },
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        val m = row?.message
        LazyColumn(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize(),
        ) {
            if (row != null && m != null) {
                item(key = "preview") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            // Das Muster wird über den Rand hinaus gemalt – hier nur in diesem Streifen.
                            .clipToBounds()
                            .chatBackdrop(backdrop)
                            .padding(top = 20.dp, bottom = 24.dp),
                    ) {
                        val poll = if (m.kind == MessageKind.POLL) polls.firstOrNull { it.messageId == m.id } else null
                        val myAvatar = if (anonymousName != null) null else profile.avatarPath
                        val myName = anonymousName ?: profile.name
                        MessagePreview(
                            row = row,
                            myKey = selfKey,
                            myAvatar = myAvatar,
                            myName = myName,
                            playback = playback,
                            voiceHeard = receipts.isNotEmpty() && receipts.all { it.openedAt != null },
                            file = m.fileId?.let { id -> files.firstOrNull { it.fileId == id } },
                            poll = poll,
                            pollVotes = if (poll != null) votes.filter { it.messageId == m.id } else emptyList(),
                            pollPerson = { key ->
                                if (key == selfKey) PollPerson(you, myAvatar, key, avatarName = myName) else PollPerson(nameOf(key), contactByKey[key]?.avatarPath, key)
                            },
                            actions = BubbleActions(
                                onClick = {},
                                onLongClick = {},
                                onReply = {},
                                // Sticker zeigt die Lightbox nicht (eigenes Blatt im Chat).
                                onImage = { if (m.mediaPath != null && m.sticker == null) nav.open(MediaViewer(conversationId, m.id)) },
                                onQuote = {},
                                onTogglePlay = {
                                    val audioFile = m.fileId?.takeIf { m.kind == MessageKind.FILE }
                                    if (audioFile != null) {
                                        // Tondatei (Audio-Blase): über den Musik-Player.
                                        container.musicPlayer.toggle(m.id, audioFile, files.firstOrNull { it.fileId == audioFile }?.name, m.mediaDuration)
                                    } else {
                                        m.mediaPath?.let { path ->
                                            // Hier nur diese eine – nicht wie im Chat danach die nächste.
                                            container.voicePlayer.onCompleted = null
                                            container.voicePlayer.toggle(m.id, path, m.mediaDuration)
                                        }
                                    }
                                },
                                onSeek = { fraction ->
                                    val audioFile = m.fileId?.takeIf { m.kind == MessageKind.FILE }
                                    if (audioFile != null) {
                                        container.musicPlayer.seek(m.id, audioFile, files.firstOrNull { it.fileId == audioFile }?.name, fraction, m.mediaDuration)
                                    } else {
                                        m.mediaPath?.let { path -> container.voicePlayer.seek(m.id, fraction, path, m.mediaDuration) }
                                    }
                                },
                                onSpeed = { if (m.kind == MessageKind.FILE) container.musicPlayer.cycleSpeed() else container.voicePlayer.cycleSpeed() },
                                onFailed = {},
                                onCallBack = {},
                                onFileOpen = {
                                    if (files.firstOrNull { it.fileId == m.fileId }?.mime?.startsWith("video/") == true) {
                                        nav.open(MediaViewer(conversationId, m.id))
                                    }
                                },
                            ),
                        )
                    }
                    // Im dunklen Design ist der Hintergrund kaum heller als die Liste – eine feine Linie trennt.
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                // Sprachnachricht: „Abgespielt“; „Einmal ansehen“: „Geöffnet“.
                val viewOnce = ChatRepository.isViewOnce(m)
                val extra = viewOnce || m.kind == MessageKind.VOICE
                val failed = m.status == MessageStatus.FAILED
                if (network) {
                    val conv = conversation
                    val info = NetReceipts.info(
                        status = m.status,
                        timestamp = m.timestamp,
                        voice = m.kind == MessageKind.VOICE,
                        group = conv?.peerKey == null,
                        peerKey = conv?.peerKey,
                        receipts = receipts,
                        readReceipts = settings.readReceipts,
                        playedReported = playedReported,
                    )
                    netInfoItems(
                        info = info,
                        networkName = container.networks.displayName(conv?.network),
                        error = m.netError,
                        now = now,
                        person = { key -> personByKey[key] },
                        memberName = { key -> memberByKey[key]?.name?.ifBlank { null } },
                    )
                } else if (!group) {
                    val r = receipts.firstOrNull()
                    val reason = r?.takeIf { it.deliveredAt == null }?.let { pendingReason(pendingInfos[it.recipientKey], nameOf(it.recipientKey), failed, now) }
                    item(key = "direct") {
                        SettingsGroup {
                            if (extra) {
                                StatusLine(
                                    icon = { ExtraIcon(viewOnce) },
                                    label = stringResource(if (viewOnce) R.string.msginfo_opened else R.string.msginfo_played),
                                    value = infoTimeText(r?.openedAt, now),
                                )
                            }
                            StatusLine(
                                icon = { StatusTicks(MessageStatus.READ, size = 20.dp) },
                                label = stringResource(R.string.msginfo_read),
                                value = infoTimeText(r?.readAt, now),
                            )
                            StatusLine(
                                icon = { StatusTicks(MessageStatus.DELIVERED, size = 20.dp) },
                                label = stringResource(R.string.msginfo_delivered),
                                value = infoTimeText(r?.deliveredAt, now),
                                route = r?.takeIf { it.deliveredAt != null }?.let { routeOf(it) },
                                note = when {
                                    r?.deliveredAt != null -> null
                                    r != null && r.recipientKey in waiting -> stringResource(R.string.devices_waiting_primary_hint, nameOf(r.recipientKey))
                                    reason != null -> listOfNotNull(reason.first, reason.second).joinToString("\n")
                                    else -> pendingText(r)
                                },
                            )
                        }
                    }
                    if (r != null && r.deliveredAt == null) item(key = "explain") { ExplainLine { relayInfo = true } }
                } else if (receipts.isEmpty()) {
                    item(key = "none") {
                        Text(
                            stringResource(R.string.msginfo_no_receipts),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                } else {
                    val byStage = receipts.groupBy { infoStage(it, extra) }
                    InfoStage.entries.forEach { stage ->
                        val list = byStage[stage].orEmpty()
                        if (list.isEmpty()) return@forEach
                        val timeOf: (ReceiptEntity) -> Long? = when (stage) {
                            InfoStage.OPENED -> { r -> r.openedAt }
                            InfoStage.READ -> { r -> r.readAt }
                            InfoStage.DELIVERED -> { r -> r.deliveredAt }
                            InfoStage.PENDING -> { r -> r.sentAt }
                        }
                        item(key = "head-$stage") {
                            SectionHead(stage, viewOnce)
                        }
                        val sorted = list.sortedByDescending { timeOf(it) ?: 0L }
                        itemsIndexed(sorted, key = { _, it -> "${stage.name}-${it.recipientKey}" }) { index, r ->
                            val reason = if (stage == InfoStage.PENDING) pendingReason(pendingInfos[r.recipientKey], nameOf(r.recipientKey), failed, now) else null
                            SettingsSegment(index, sorted.size) {
                            MemberLine(
                                avatar = contactByKey[r.recipientKey]?.avatarPath,
                                name = nameOf(r.recipientKey),
                                colorKey = r.recipientKey,
                                value = when {
                                    stage != InfoStage.PENDING -> infoTimeText(timeOf(r), now)
                                    r.recipientKey in waiting -> stringResource(R.string.devices_waiting_primary)
                                    reason != null -> reason.first
                                    else -> pendingText(r)
                                },
                                note = if (r.recipientKey in waiting) null else reason?.second,
                                valueLines = if (reason != null && r.recipientKey !in waiting) 4 else 1,
                                route = if (stage != InfoStage.PENDING) routeOf(r) else null,
                            )
                            }
                        }
                        if (stage == InfoStage.PENDING) item(key = "explain") { ExplainLine { relayInfo = true } }
                    }
                }
                item(key = "end") { Spacer(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) }
            }
        }
    }
    if (relayInfo) RelayInfoSheet(onDismiss = { relayInfo = false })
}

/** Hinweis, was das Netz nicht (oder noch nicht) meldet; Platzhalter %1$s = Name des Netzes. */
@StringRes
fun netHintText(hint: NetReceipts.Hint): Int = when (hint) {
    NetReceipts.Hint.NOTHING_YET -> R.string.msginfo_net_nothing_yet
    NetReceipts.Hint.NOBODY_READ -> R.string.msginfo_net_nobody_read
    NetReceipts.Hint.NO_GROUP_DELIVERY -> R.string.msginfo_net_no_group_delivery
    NetReceipts.Hint.NO_PLAYED -> R.string.msginfo_net_no_played
    NetReceipts.Hint.READ_RECEIPTS_OFF -> R.string.msginfo_net_read_receipts_off
}

/**
 * Netz-Chat (über eine Bridge): Plakette „über WhatsApp“, darunter nur, was das Netz gemeldet hat – im Einzelchat
 * „Gelesen“, „Zugestellt“ und „Gesendet“, in Gruppen „Gelesen von“ je Mitglied mit Profilbild und „Gesendet“ – und als
 * Hinweis, was es nicht meldet ([NetReceipts.Hint]). Nichts wird vorgetäuscht.
 */
private fun LazyListScope.netInfoItems(
    info: NetReceipts.Info,
    networkName: String,
    error: String?,
    now: Long,
    person: (String) -> ExtContactEntity?,
    memberName: (String) -> String?,
) {
    item(key = "net-badge") {
        Row(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 16.dp)) { NetBadge(networkName) }
    }
    when (info.state) {
        NetReceipts.State.SENDING -> item(key = "net-sending") {
            SettingsGroup {
                StatusLine(
                    icon = { StatusTicks(MessageStatus.PENDING, size = 22.dp) },
                    label = stringResource(R.string.msginfo_sending),
                    value = stringResource(R.string.msginfo_net_waiting),
                )
            }
        }
        NetReceipts.State.FAILED -> item(key = "net-failed") {
            SettingsGroup {
                StatusLine(
                    icon = { StatusTicks(MessageStatus.FAILED, size = 20.dp) },
                    label = stringResource(R.string.msginfo_not_sent),
                    value = error?.ifBlank { null } ?: stringResource(R.string.msginfo_none),
                )
            }
        }
        NetReceipts.State.SENT -> if (!info.group) {
            item(key = "net-direct") {
                SettingsGroup {
                    if (info.playedAt != null) {
                        StatusLine(icon = { ExtraIcon(viewOnce = false) }, label = stringResource(R.string.msginfo_played), value = infoTimeText(info.playedAt, now))
                    }
                    if (info.showRead) {
                        StatusLine(
                            icon = { StatusTicks(MessageStatus.READ, size = 20.dp) },
                            label = stringResource(R.string.msginfo_read),
                            value = if (info.readTimeUnknown) stringResource(R.string.msginfo_time_unknown) else infoTimeText(info.readAt, now),
                        )
                    }
                    if (info.showDelivered) {
                        StatusLine(
                            icon = { StatusTicks(MessageStatus.DELIVERED, size = 20.dp) },
                            label = stringResource(R.string.msginfo_delivered),
                            value = if (info.deliveredTimeUnknown) stringResource(R.string.msginfo_time_unknown) else infoTimeText(info.deliveredAt, now),
                        )
                    }
                    StatusLine(icon = { StatusTicks(MessageStatus.SENT, size = 20.dp) }, label = stringResource(R.string.msginfo_sent), value = infoTimeText(info.sentAt, now))
                }
            }
        } else {
            val sections: List<Triple<InfoStage, List<ReceiptEntity>, (ReceiptEntity) -> Long?>> = listOf(
                Triple(InfoStage.OPENED, info.playedBy, { r -> r.openedAt }),
                Triple(InfoStage.READ, info.readBy, { r -> r.readAt }),
                Triple(InfoStage.DELIVERED, info.deliveredTo, { r -> r.deliveredAt }),
            )
            for ((stage, list, timeOf) in sections) {
                val unknown = stage == InfoStage.READ && info.readByUnknown
                if (list.isEmpty() && !unknown) continue
                item(key = "net-head-$stage") { SectionHead(stage, viewOnce = false) }
                itemsIndexed(list, key = { _, it -> "net-${stage.name}-${it.recipientKey}" }) { index, r ->
                    val x = person(r.recipientKey)
                    val name = x?.name?.ifBlank { null } ?: memberName(r.recipientKey) ?: stringResource(R.string.net_unknown_contact)
                    SettingsSegment(index, list.size) {
                        MemberLine(avatar = x?.avatarPath, name = name, colorKey = r.recipientKey, value = infoTimeText(timeOf(r), now))
                    }
                }
                if (unknown) {
                    item(key = "net-read-unknown") {
                        Text(
                            stringResource(R.string.msginfo_read_by_unknown),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp, bottom = 4.dp),
                        )
                    }
                }
            }
            item(key = "net-sent") {
                SettingsGroup {
                    StatusLine(icon = { StatusTicks(MessageStatus.SENT, size = 20.dp) }, label = stringResource(R.string.msginfo_sent), value = infoTimeText(info.sentAt, now))
                }
            }
        }
    }
    if (info.hints.isNotEmpty()) {
        item(key = "net-hints") {
            Column(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                info.hints.forEach { hint ->
                    Row(verticalAlignment = Alignment.Top) {
                        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(netHintText(hint), networkName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).padding(top = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Unter „Noch nicht zugestellt“: wie Nachrichten ohne Server reisen, mit Weg zur ausführlichen Erklärung. */
@Composable
private fun ExplainLine(onMore: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 8.dp, bottom = 4.dp)) {
        Text(
            stringResource(R.string.delivery_explain, TTL_DAYS),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onMore, contentPadding = PaddingValues(horizontal = 0.dp)) {
            Text(stringResource(R.string.delivery_explain_more))
        }
    }
}

/** Wie die Nachricht bei [r] ankam (Angabe des Empfängers vor der eigenen); null = nicht bekannt. */
private fun routeOf(r: ReceiptEntity): DeliveryRoute? = DeliveryRoute.of(r.sentPath, r.routeVia, r.routeStations)

/** Ein Stand im Einzelchat: Symbol, darunter der Zeitpunkt bzw. „–“ (wie bei WhatsApp), bei „Zugestellt“ der Weg. */
@Composable
private fun StatusLine(icon: @Composable () -> Unit, label: String, value: String, note: String? = null, route: DeliveryRoute? = null) {
    Row(
        settingsItemSurface()
            .padding(horizontal = rowInset(), vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (route != null) RouteLine(route, Modifier.padding(top = 2.dp))
        }
    }
}

/** Überschrift eines Abschnitts in Gruppen, z. B. „✓✓ Gelesen von“. */
@Composable
private fun SectionHead(stage: InfoStage, viewOnce: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (stage) {
                InfoStage.OPENED -> ExtraIcon(viewOnce)
                InfoStage.READ -> StatusTicks(MessageStatus.READ, size = 20.dp)
                InfoStage.DELIVERED -> StatusTicks(MessageStatus.DELIVERED, size = 20.dp)
                InfoStage.PENDING -> StatusTicks(MessageStatus.PENDING, size = 22.dp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(
                when (stage) {
                    InfoStage.OPENED -> if (viewOnce) R.string.msginfo_opened_by else R.string.msginfo_played_by
                    InfoStage.READ -> R.string.msginfo_read_by
                    InfoStage.DELIVERED -> R.string.msginfo_delivered_to
                    InfoStage.PENDING -> R.string.msginfo_pending
                },
            ),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Ein Mitglied: Profilbild, Name und Zeitpunkt (bzw. Grund); [note] darunter klein. */
@Composable
private fun MemberLine(
    avatar: String?,
    name: String,
    colorKey: String,
    value: String,
    note: String? = null,
    valueLines: Int = 1,
    route: DeliveryRoute? = null,
) {
    Row(
        settingsItemSurface()
            .padding(horizontal = rowInset(), vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Avatar(avatar, 44.dp, name = name, colorKey = colorKey)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = valueLines, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (route != null) RouteLine(route, Modifier.padding(top = 1.dp))
        }
    }
}

/** Blaues Mikrofon („Abgespielt“) bzw. die Eins von „Einmal ansehen“ („Geöffnet“). */
@Composable
private fun ExtraIcon(viewOnce: Boolean) {
    val colors = MeshTheme.chat
    if (viewOnce) {
        ViewOnceIcon(opened = true, size = 22.dp, tint = colors.tickRead)
    } else {
        Box(Modifier.size(22.dp).background(colors.tickRead.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Mic, null, Modifier.size(16.dp), tint = colors.tickRead)
        }
    }
}


