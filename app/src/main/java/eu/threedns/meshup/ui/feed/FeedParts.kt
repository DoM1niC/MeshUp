package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import kotlinx.coroutines.launch
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.MyProfile
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.ui.chat.ReactionBar
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.FeedCompose
import eu.threedns.meshup.ui.nav.FeedProfile
import eu.threedns.meshup.ui.nav.FeedTag
import eu.threedns.meshup.ui.nav.FeedThread
import eu.threedns.meshup.ui.nav.FeedImageViewer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.VideoPlayer

/** Spalte des Feeds: auf breiten Bildschirmen (Tablet, Querformat) höchstens lesebreit und mittig statt über die ganze Breite. */
fun Modifier.feedColumn(): Modifier = this.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 640.dp)

private val LINK = Regex("https?://[^\\s<>\"]+")

/** Text eines Beitrags mit antippbaren Links und Hashtags ([onTag] mit dem Tag klein geschrieben, ohne „#“). */
@Composable
fun feedText(
    text: String,
    /** Erwähnungen im Text (FeedPostEntity.mentions): hervorgehoben, antippen ruft [onMention] mit dem Konto. */
    mentions: String? = null,
    onMention: (String) -> Unit = {},
    onTag: (String) -> Unit,
): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val tagAction = androidx.compose.runtime.rememberUpdatedState(onTag)
    val mentionAction = androidx.compose.runtime.rememberUpdatedState(onMention)
    return remember(text, mentions, color) {
        // Links und Hashtags der Reihe nach; ein „#“ innerhalb eines Links (Anker) bleibt Teil des Links.
        val links = LINK.findAll(text).map { m ->
            val url = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')')
            Triple(m.range.first, m.range.first + url.length, null as String?)
        }.toList()
        val tags = Feeds.tagRanges(text).filter { (range, _) -> links.none { range.first >= it.first && range.first < it.second } }
            .map { (range, tag) -> Triple(range.first, range.last + 1, tag as String?) }
        // Erwähnungen: Bereiche „@Name“, als „@<Konto>“ markiert (ein Hashtag beginnt nie mit „@“).
        val people = eu.threedns.meshup.util.Mentions.clean(eu.threedns.meshup.util.Mentions.decode(mentions), text, Feeds.MAX_MENTIONS)
            .map { Triple(it.start, it.end, "@" + it.id as String?) }
        buildAnnotatedString {
            var last = 0
            for ((start, end, tag) in (links + tags + people).sortedBy { it.first }) {
                if (start < last) continue
                append(text.substring(last, start))
                val part = text.substring(start, end)
                val style = TextLinkStyles(SpanStyle(color = color))
                if (tag == null) {
                    withLink(LinkAnnotation.Url(part, style)) { append(part) }
                } else if (tag.startsWith("@")) {
                    withLink(LinkAnnotation.Clickable(tag, TextLinkStyles(SpanStyle(color = color, fontWeight = FontWeight.SemiBold))) { mentionAction.value(tag.drop(1)) }) { append(part) }
                } else {
                    withLink(LinkAnnotation.Clickable("tag:$tag", style) { tagAction.value(tag) }) { append(part) }
                }
                last = end
            }
            append(text.substring(last))
        }
    }
}

/**
 * Ein Beitrag als Karte: Kopf (wer, wann, bei einem geteilten „… hat geteilt“), Text, Foto, Linkkarte und die Leiste mit
 * Kommentieren, Im Feed teilen, Gefällt mir und In Chat teilen. [onOpen] öffnet die Unterhaltung (null = schon dort).
 * [comment]: schlichter, als Kommentar unter einem Beitrag.
 */
@Composable
fun FeedPostCard(
    post: FeedPostEntity,
    vm: FeedViewModel,
    profile: MyProfile,
    contacts: Map<String, ContactEntity>,
    modifier: Modifier = Modifier,
    onOpen: (() -> Unit)? = null,
    comment: Boolean = false,
    /** Im Profil des Verfassers gezeigt: Bild und Name führen dann nirgendwohin. */
    inProfile: Boolean = false,
    /** Fotos und Videos flacher zeigen (Hochformat wird beschnitten) – in Profilen, wo sonst ein Bild den Schirm füllt. */
    compactMedia: Boolean = inProfile,
    /** Kommentar: „Antworten“ (null = nicht angeboten). */
    onReply: (() -> Unit)? = null,
    /** Kommentar, der auf einen anderen antwortet: wem, und der Anfang von dessen Text (null = liegt hier nicht mehr). */
    quote: Pair<String, String?>? = null,
) {
    val nav = LocalNavigator.current
    val author = FeedLists.person(post.targetAuthor, vm.myKey, profile, contacts, if (post.isBoost) post.boostName else post.authorName)
    val mine = post.authorKey == vm.myKey
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmBoost by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    var likers by remember { mutableStateOf(false) }
    var voters by remember { mutableStateOf(false) }
    var confirmEndPoll by remember { mutableStateOf(false) }
    val ownPoll = mine && !post.isBoost && post.pollOptions != null
    var reactionBar by remember { mutableStateOf(false) }
    var emojiDialog by remember { mutableStateOf(false) }
    var personMenu by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var boostComment by remember { mutableStateOf("") }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (comment) 16.dp else 24.dp))
            .background(if (comment) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
    ) {
        if (post.isBoost) {
            val booster = FeedLists.person(post.authorKey, vm.myKey, profile, contacts, post.authorName)
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Repeat, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (mine) stringResource(R.string.feed_boosted_by_me) else stringResource(R.string.feed_boosted_by, booster.name),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Geteilt mit eigenem Kommentar: der Text des Teilenden über dem Original.
        post.comment?.let {
            Text(feedText(it) { tag -> nav.open(FeedTag(tag)) }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(end = 8.dp, bottom = 10.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = !inProfile) {
                    // Kontakte: Auswahl „Profil öffnen“ oder „Beiträge ansehen“; ich selbst und Unbekannte haben nur den Feed.
                    if (author.key != vm.myKey && contacts.containsKey(author.key)) personMenu = true else nav.open(FeedProfile(author.key))
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MeshDropdownMenu(expanded = personMenu, onDismissRequest = { personMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.feed_open_contact)) },
                        onClick = { personMenu = false; nav.open(eu.threedns.meshup.ui.nav.ContactInfo(author.key)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.feed_open_posts)) },
                        onClick = { personMenu = false; nav.open(FeedProfile(author.key)) },
                    )
                }
                Avatar(author.avatarPath, if (comment) 32.dp else 40.dp, name = author.name, colorKey = author.key)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(author.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        Format.listTime(if (post.isBoost) post.boostAt else post.at) + if (post.editedAt > 0) " · " + stringResource(R.string.feed_edited) else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.feed_more), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.feed_share_chat)) }, onClick = { menu = false; share = true })
                    if (mine && !post.isBoost && post.likes > 0) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.feed_liked_by)) }, onClick = { menu = false; likers = true })
                    }
                    if (ownPoll) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.feed_poll_votes_view)) }, onClick = { menu = false; voters = true })
                        if (!Feeds.pollEnded(post, System.currentTimeMillis())) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.feed_poll_end)) }, onClick = { menu = false; confirmEndPoll = true })
                        }
                    }
                    if (mine && !post.isBoost) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.feed_edit)) }, onClick = { menu = false; nav.open(FeedCompose(text = post.text.orEmpty(), editId = post.id)) })
                    }
                    // Eigenes löschen – und als Verfasser des Beitrags auch fremde Kommentare darunter.
                    if (mine || post.replyAuthor == vm.myKey) DropdownMenuItem(text = { Text(stringResource(R.string.feed_delete)) }, onClick = { menu = false; confirmDelete = true })
                    // Beiträge dieses Kontos aus der eigenen Zeitleiste nehmen (rückgängig unter Personen → ⋮ → Ausgeblendete).
                    if (!comment && post.authorKey != vm.myKey) {
                        val who = FeedLists.person(post.authorKey, vm.myKey, profile, contacts, post.authorName)
                        DropdownMenuItem(text = { Text(stringResource(R.string.feed_mute, who.name)) }, onClick = { menu = false; vm.setMuted(post.authorKey, true) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.feed_block, who.name)) }, onClick = { menu = false; confirmBlock = true })
                    }
                }
            }
        }
        Column(Modifier.padding(end = 8.dp)) {
            if (quote != null) {
                // Bezug wie ein Zitat im Chat: eingelassen, mit Namen und einer Zeile vom Kommentar.
                Column(
                    Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(quote.first, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    quote.second?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            post.text?.let {
                Text(feedText(it, post.mentions, onMention = { key -> nav.open(FeedProfile(key)) }) { tag -> nav.open(FeedTag(tag)) }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp))
            }
            if (post.pollOptions != null) FeedPoll(post, onVoters = if (ownPoll) ({ voters = true }) else null) { vm.vote(post, it) }
            if (post.fileId != null) FeedVideo(post, author.name, compactMedia) else FeedImages(post, author.name, compactMedia)
            post.linkUrl?.let { url -> FeedLinkCard(url, post.linkTitle, post.linkDescription, post.linkImagePath) }
        }
        FeedReactionChips(post) { vm.react(post, it) }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            if (!comment) {
                FeedAction(Icons.Outlined.ChatBubbleOutline, stringResource(R.string.feed_comment), post.replies, muted) {
                    if (onOpen != null) onOpen() else nav.open(FeedCompose(post.targetAuthor, post.targetId))
                }
                if (post.targetAuthor != vm.myKey) {
                    FeedAction(Icons.Outlined.Repeat, stringResource(R.string.feed_boost), 0, muted) { confirmBoost = true }
                }
            }
            run {
                // Tippen: Herz setzen bzw. die eigene Reaktion zurücknehmen; lange drücken: die Schnellleiste mit weiteren Emoji.
                Box {
                    FeedAction(
                        if (post.myReaction != null) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        stringResource(if (post.myReaction != null) R.string.feed_unlike else R.string.feed_like),
                        post.likes,
                        if (post.myReaction != null) MaterialTheme.colorScheme.error else muted,
                        onLongClick = { reactionBar = true },
                    ) { vm.react(post, post.myReaction ?: Feeds.DEFAULT_REACTION) }
                    if (reactionBar) {
                        Popup(
                            alignment = Alignment.BottomStart,
                            offset = IntOffset(0, with(LocalDensity.current) { -48.dp.roundToPx() }),
                            onDismissRequest = { reactionBar = false },
                            properties = PopupProperties(focusable = true),
                        ) {
                            ReactionBar(
                                current = post.myReaction,
                                onPick = { reactionBar = false; vm.react(post, it) },
                                onMore = { reactionBar = false; emojiDialog = true },
                            )
                        }
                    }
                }
                IconButton(onClick = { reactionBar = true }) {
                    Icon(Icons.Outlined.AddReaction, stringResource(R.string.feed_react), tint = muted, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.weight(1f))
            if (onReply != null) {
                TextButton(onClick = onReply) { Text(stringResource(R.string.feed_reply)) }
            }
            if (!comment) {
                IconButton(onClick = { share = true }) { Icon(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.feed_share_chat), tint = muted, modifier = Modifier.size(20.dp)) }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(if (mine) R.string.feed_delete_confirm else R.string.feed_remove_comment_confirm)) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(post) }) { Text(stringResource(R.string.feed_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.feed_cancel)) } },
        )
    }
    if (confirmBoost) {
        AlertDialog(
            onDismissRequest = { confirmBoost = false },
            title = { Text(stringResource(R.string.feed_boost)) },
            text = {
                Column {
                    Text(stringResource(R.string.feed_boost_confirm))
                    OutlinedTextField(
                        value = boostComment,
                        onValueChange = { boostComment = it.take(Feeds.MAX_TEXT) },
                        placeholder = { Text(stringResource(R.string.feed_boost_comment)) },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmBoost = false; vm.boost(post, boostComment.ifBlank { null }); boostComment = "" }) { Text(stringResource(R.string.feed_boost)) }
            },
            dismissButton = { TextButton(onClick = { confirmBoost = false }) { Text(stringResource(R.string.feed_cancel)) } },
        )
    }
    if (confirmBlock) {
        val who = FeedLists.person(post.authorKey, vm.myKey, profile, contacts, post.authorName)
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            text = { Text(stringResource(R.string.feed_block_confirm, who.name)) },
            confirmButton = { TextButton(onClick = { confirmBlock = false; vm.block(post.authorKey) }) { Text(stringResource(R.string.feed_block_action)) } },
            dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text(stringResource(R.string.feed_cancel)) } },
        )
    }
    if (share) FeedShareSheet(vm, onDismiss = { share = false }) { ids -> share = false; vm.share(post, ids) }
    if (likers) FeedLikersSheet(post.id, vm, profile, contacts) { likers = false }
    if (voters) FeedVotersSheet(post, vm, profile, contacts) { voters = false }
    if (confirmEndPoll) {
        AlertDialog(
            onDismissRequest = { confirmEndPoll = false },
            title = { Text(stringResource(R.string.feed_poll_end_title)) },
            text = { Text(stringResource(R.string.feed_poll_end_text)) },
            confirmButton = { TextButton(onClick = { confirmEndPoll = false; vm.endPoll(post.id) }) { Text(stringResource(R.string.feed_poll_end)) } },
            dismissButton = { TextButton(onClick = { confirmEndPoll = false }) { Text(stringResource(R.string.feed_cancel)) } },
        )
    }
    if (emojiDialog) FeedEmojiDialog(onDismiss = { emojiDialog = false }) { emojiDialog = false; vm.react(post, it) }
}

/**
 * Schmalstes Seitenverhältnis (Breite : Höhe) eines einzelnen Fotos bzw. Videos in der Karte: in der Zeitleiste darf
 * Hochformat fast ganz stehen, in Profilen ([compact]) wird es auf Querformat beschnitten – antippen zeigt es ganz.
 */
private fun minMediaRatio(compact: Boolean) = if (compact) 1.6f else 0.7f

/**
 * Video bzw. GIF eines Beitrags. Video: Vorschaubild mit Abspielknopf und Länge – antippen öffnet den Player (er lädt, was noch
 * fehlt). GIF: läuft in Schleife, sobald die Datei da ist; vorher das erste Bild mit „GIF“, antippen lädt sie.
 */
@Composable
private fun FeedVideo(post: FeedPostEntity, title: String, compact: Boolean = false) {
    val nav = LocalNavigator.current
    val container = eu.threedns.meshup.ui.nav.LocalContainer.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val fileId = post.fileId ?: return
    val status by remember(fileId) { container.db.files().observeStatus(fileId) }.collectAsStateWithLifecycle(null)
    val isGif = eu.threedns.meshup.files.GifMedia.isGifFile(status?.mime)
    val ready = status?.let { it.complete || it.own } == true
    val animation = eu.threedns.meshup.ui.chat.rememberGifDrawable(fileId.takeIf { isGif }, ready, status?.size ?: 0)
    val image = rememberLocalImage(post.mediaPath, 1280)
    val ratio = if (post.width > 0 && post.height > 0) (post.width.toFloat() / post.height).coerceIn(minMediaRatio(compact), 2.4f) else 16f / 9f
    Box(
        Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black)
            .clickable {
                if (!isGif) nav.open(VideoPlayer(fileId, title)) else if (!ready) scope.launch { runCatching { container.transfers.startDownload(fileId) } }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        if (isGif) {
            if (animation != null) {
                eu.threedns.meshup.ui.chat.GifImage(animation, playing = true, modifier = Modifier.matchParentSize())
            } else {
                eu.threedns.meshup.ui.chat.GifPlayBadge()
            }
            return@Box
        }
        // Video, das schon ganz hier liegt: läuft stumm in Schleife direkt in der Karte (wie GIFs, mit derselben Einstellung
        // „automatisch abspielen“); antippen öffnet den Player mit Ton. Sonst das Vorschaubild mit Abspielknopf.
        val autoplay by container.feeds.prefs.collectAsStateWithLifecycle()
        val inline = ready && status?.mime?.startsWith("video/") == true && autoplay.autoplayVideos
        if (inline) {
            eu.threedns.meshup.ui.chat.GifVideo(fileId, status?.mime ?: "video/mp4", playing = true, modifier = Modifier.matchParentSize())
            Icon(
                Icons.AutoMirrored.Filled.VolumeOff,
                null,
                tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(5.dp),
            )
        } else {
            Box(Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, stringResource(R.string.feed_play_video), tint = Color.White, modifier = Modifier.size(34.dp))
            }
        }
        if (post.durationMs > 0) {
            val seconds = post.durationMs / 1000
            Text(
                "%d:%02d".format(seconds / 60, seconds % 60),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** Fotos eines Beitrags: eins groß, zwei nebeneinander, drei bzw. vier im Raster – antippen öffnet das Bild. */
@Composable
private fun FeedImages(post: FeedPostEntity, title: String, compact: Boolean = false) {
    val nav = LocalNavigator.current
    val first = post.mediaPath ?: return
    val all = remember(post.mediaPath, post.moreMedia) { listOf(Feeds.Media(first, post.width, post.height)) + Feeds.decodeMedia(post.moreMedia) }
    // „Fotos in hoher Qualität“: je Foto seine P2P-Datei – gezeigt wird sie, sobald sie da ist, bis dahin die Vorschau.
    val files = remember(post.photoFiles, all.size) { Feeds.decodeFiles(post.photoFiles).takeIf { it.size == all.size }.orEmpty() }
    val shape = RoundedCornerShape(16.dp)
    @Composable
    fun Tile(m: Feeds.Media, modifier: Modifier) {
        val index = all.indexOf(m)
        val image = rememberLocalImage(feedPhotoPath(files.getOrNull(index), m.path), if (all.size == 1) 1280 else 720)
        val label = stringResource(R.string.feed_photo_n, index + 1, all.size)
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClickLabel = label) { nav.open(FeedImageViewer(all.map { it.path }, index, title, files)) }) {
            if (image != null) Image(image, contentDescription = label, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            // Die volle Datei ist noch nicht da: Marke „HD“ – mit Fortschritt, solange sie lädt.
            feedPhotoPending(files.getOrNull(index))?.let { (progress, loading) ->
                val hint = stringResource(if (loading) R.string.feed_photo_full_loading else R.string.feed_photo_full_pending)
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f))
                        .semantics { contentDescription = hint }.padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (loading) {
                        androidx.compose.material3.CircularProgressIndicator(progress = { progress }, color = Color.White, trackColor = Color.White.copy(alpha = 0.3f), strokeWidth = 2.dp, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(stringResource(R.string.feed_photo_hd), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    val gap = 3.dp
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(shape), verticalArrangement = Arrangement.spacedBy(gap)) {
        when (all.size) {
            1 -> {
                val m = all[0]
                val ratio = if (m.width > 0 && m.height > 0) (m.width.toFloat() / m.height).coerceIn(minMediaRatio(compact), 2.4f) else 1.5f
                Tile(m, Modifier.fillMaxWidth().aspectRatio(ratio))
            }
            2 -> Row(horizontalArrangement = Arrangement.spacedBy(gap)) { all.forEach { Tile(it, Modifier.weight(1f).aspectRatio(if (compact) 1.3f else 0.9f)) } }
            3 -> {
                Tile(all[0], Modifier.fillMaxWidth().aspectRatio(1.9f))
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) { all.drop(1).forEach { Tile(it, Modifier.weight(1f).aspectRatio(1.3f)) } }
            }
            else -> all.take(4).chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) { pair.forEach { Tile(it, Modifier.weight(1f).aspectRatio(1.3f)) } }
            }
        }
    }
}

/**
 * Umfrage eines Beitrags im Stil der Umfragen im Chat (ui.chat.PollContent): je Antwort eine eingelassene Zeile, die der Anteil
 * der Stimmen füllt, mit Prozent und Zahl; die eigene Wahl ist hervorgehoben (antippen wählt, noch einmal nimmt die Stimme
 * zurück – bei Mehrfachauswahl schaltet jede Antwort für sich um, die Anteile beziehen sich dann auf alle, die abgestimmt
 * haben). Darunter die Zahl der Stimmen und das Ende; nach Ablauf oder wenn der Verfasser sie beendet hat „Umfrage beendet“,
 * die Zeilen sind dann gesperrt. Wer wie gestimmt hat, zeigt die Karte nie – das sieht nur der Verfasser ([onVoters]: die
 * Zeile mit der Zahl der Stimmen öffnet bei ihm die Liste).
 */
@Composable
private fun FeedPoll(post: FeedPostEntity, onVoters: (() -> Unit)?, onVote: (Int) -> Unit) {
    val options = remember(post.pollOptions) { Feeds.decodeOptions(post.pollOptions) }
    if (options.isEmpty()) return
    val counts = remember(post.pollCounts, options.size) { Feeds.decodeCounts(post.pollCounts, options.size) }
    val multi = post.pollMulti
    val total = Feeds.voters(counts, post.pollVoters, multi)
    val mine = remember(post.myVote) { Feeds.chosen(post.myVote) }
    // Die Uhr läuft nur, solange die Umfrage noch enden kann.
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis(), post.pollEndsAt) {
        while (post.pollEndsAt > value) {
            kotlinx.coroutines.delay((post.pollEndsAt - value).coerceIn(1_000L, 60_000L))
            value = System.currentTimeMillis()
        }
    }
    val ended = Feeds.pollEnded(post, now)
    val accent = MaterialTheme.colorScheme.primary
    Column(Modifier.padding(top = 10.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (ended) Icons.Filled.Lock else Icons.Outlined.Poll, null, tint = accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(if (ended) R.string.feed_poll_ended else if (multi) R.string.feed_poll_multi_label else R.string.feed_poll),
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
        }
        options.forEachIndexed { index, option ->
            val selected = index in mine
            val count = counts.getOrElse(index) { 0 }
            val share = Feeds.share(counts, index, total)
            val animated by androidx.compose.animation.core.animateFloatAsState(share, label = "feedPoll")
            val fill = accent.copy(alpha = if (selected) 0.34f else 0.16f)
            val percent = stringResource(R.string.feed_poll_share, Math.round(share * 100))
            // Einfachauswahl rund wie ein Auswahlknopf, Mehrfachauswahl eckig wie ein Kästchen.
            val mark = if (multi) RoundedCornerShape(6.dp) else CircleShape
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .drawBehind { if (animated > 0f) drawRect(fill, size = size.copy(width = size.width * animated)) }
                    .toggleable(value = selected, enabled = !ended, role = if (multi) Role.Checkbox else Role.RadioButton, onValueChange = { onVote(index) })
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(22.dp).clip(mark)
                        .then(if (selected) Modifier.background(accent) else Modifier.border(2.dp, MaterialTheme.colorScheme.outline, mark)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(12.dp))
                Text(option, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(percent, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text("$count", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            }
        }
        val votes = if (multi) androidx.compose.ui.res.pluralStringResource(R.plurals.feed_poll_voters, total, total)
        else androidx.compose.ui.res.pluralStringResource(R.plurals.poll_votes, total, total)
        val end = if (!ended && post.pollEndsAt > 0) " · " + stringResource(R.string.feed_poll_ends, Format.listTime(post.pollEndsAt) + ", " + Format.time(post.pollEndsAt)) else ""
        val open = onVoters?.takeIf { total > 0 }
        Text(
            votes + end,
            style = MaterialTheme.typography.bodySmall,
            color = if (open != null) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = if (open != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = stringResource(R.string.feed_poll_votes_view), onClick = open).padding(vertical = 4.dp) else Modifier,
        )
    }
}

/** Wer in der Umfrage an meinem Beitrag wie abgestimmt hat – je Antwort die Namen. Das sieht nur der Verfasser. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedVotersSheet(post: FeedPostEntity, vm: FeedViewModel, profile: MyProfile, contacts: Map<String, ContactEntity>, onDismiss: () -> Unit) {
    val nav = LocalNavigator.current
    val votes by remember(post.id) { vm.votes(post.id) }.collectAsStateWithLifecycle(emptyList())
    val options = remember(post.pollOptions) { Feeds.decodeOptions(post.pollOptions) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(stringResource(R.string.feed_poll_votes_view), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(8.dp))
        if (votes.isEmpty()) {
            Text(stringResource(R.string.feed_poll_no_votes), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
        }
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            options.forEachIndexed { index, option ->
                val voters = votes.filter { index in Feeds.chosen(it.choice) }
                if (voters.isEmpty()) return@forEachIndexed
                item(key = "option/$index") {
                    Text(
                        "$option · ${voters.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                items(voters, key = { "$index/${it.voterKey}" }) { vote ->
                    val key = vote.voterKey
                    val p = FeedLists.person(key, vm.myKey, profile, contacts)
                    Row(
                        Modifier.fillMaxWidth().clickable { onDismiss(); nav.open(FeedProfile(key)) }.padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(p.avatarPath, 36.dp, name = p.name, colorKey = key)
                        Spacer(Modifier.width(14.dp))
                        Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Reaktionen je Emoji als Chips unter dem Beitrag; die eigene ist hervorgehoben, antippen setzt sie bzw. nimmt sie zurück. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedReactionChips(post: FeedPostEntity, onPick: (String) -> Unit) {
    val counts = remember(post.reactions) { Feeds.decodeReactions(post.reactions) }
    // Nur Herzen: Die Zahl am Herz genügt.
    if (counts.isEmpty() || counts.size == 1 && counts[0].first == Feeds.DEFAULT_REACTION) return
    FlowRow(Modifier.padding(top = 10.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        counts.forEach { (emoji, count) ->
            val own = emoji == post.myReaction
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(if (own) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                    .clickable { onPick(emoji) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(emoji, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { contentDescription = "$emoji $count" })
                Spacer(Modifier.width(5.dp))
                Text(
                    "$count",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (own) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** „+“ der Schnellleiste: ein beliebiges Emoji von der Tastatur als Reaktion. */
@Composable
private fun FeedEmojiDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    val picked = value.trim().takeIf { it.isNotEmpty() && Feeds.reaction(it) == it }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.feed_react)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.take(16) },
                placeholder = { Text(stringResource(R.string.feed_react_hint)) },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { picked?.let(onPick) }, enabled = picked != null) { Text(stringResource(R.string.feed_react)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.feed_cancel)) } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FeedAction(icon: ImageVector, label: String, count: Int, tint: Color, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.clip(CircleShape).combinedClickable(onLongClick = onLongClick, onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(20.dp))
        if (count > 0) {
            Spacer(Modifier.width(6.dp))
            Text("$count", style = MaterialTheme.typography.labelLarge, color = tint)
        }
    }
    Spacer(Modifier.width(4.dp))
}

/** Linkvorschau an einem Beitrag: eingelassene Karte wie im Chat. */
@Composable
private fun FeedLinkCard(url: String, title: String?, description: String?, imagePath: String?) {
    val uriHandler = LocalUriHandler.current
    val image = rememberLocalImage(imagePath, 720)
    val host = remember(url) { runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url }
    Row(
        Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable { runCatching { uriHandler.openUri(url) } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(76.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Link, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(host, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Knopf „Folgen / Angefragt / Folge ich“ für das Konto [key]. */
@Composable
fun FollowButton(key: String, person: FeedPersonEntity?, vm: FeedViewModel, modifier: Modifier = Modifier) {
    when (person?.following ?: FeedFollowState.NONE) {
        FeedFollowState.NONE -> Button(onClick = { vm.follow(key) }, modifier = modifier) { Text(stringResource(R.string.feed_follow)) }
        FeedFollowState.REQUESTED -> OutlinedButton(onClick = { vm.unfollow(key) }, modifier = modifier) { Text(stringResource(R.string.feed_requested)) }
        else -> FilledTonalButton(onClick = { vm.unfollow(key) }, modifier = modifier) { Text(stringResource(R.string.feed_following)) }
    }
}

/** Titel und Bild eines Chats in der Auswahl. */
private fun chatTitle(row: ChatListRow): String =
    row.peerAlias?.ifBlank { null } ?: row.conversation.title?.ifBlank { null } ?: row.peerName?.ifBlank { null } ?: FeedLists.shortId(row.conversation.id)

/** „Teilen an …“: Chats auswählen, in die der Beitrag als Nachricht mit Karte geht. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedShareSheet(vm: FeedViewModel, onDismiss: () -> Unit, onSend: (List<String>) -> Unit) {
    val rows by vm.chats.collectAsStateWithLifecycle()
    // Nicht in gesperrte, archivierte oder verlassene Chats und nicht unter einem Pseudonym.
    val chats = remember(rows) { rows.filter { !it.conversation.locked && !it.conversation.archived && it.conversation.active && it.conversation.selfKey == null && it.conversation.type != ConversationType.BROADCAST } }
    var selected by remember { mutableStateOf(emptyList<String>()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.feed_share_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Button(onClick = { onSend(selected) }, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.feed_share_send)) }
        }
        Spacer(Modifier.height(8.dp))
        if (chats.isEmpty()) {
            Text(stringResource(R.string.feed_share_none), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(chats, key = { it.conversation.id }) { row ->
                val id = row.conversation.id
                val checked = id in selected
                val title = chatTitle(row)
                Row(
                    Modifier.fillMaxWidth().clickable { selected = if (checked) selected - id else selected + id }.padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(row.peerAvatar ?: row.conversation.avatarPath, 44.dp, group = row.conversation.type == ConversationType.GROUP, name = title, colorKey = id)
                    Spacer(Modifier.width(14.dp))
                    Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Checkbox(checked = checked, onCheckedChange = null)
                }
            }
        }
    }
}

/** Wem mein Beitrag gefällt. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedLikersSheet(postId: String, vm: FeedViewModel, profile: MyProfile, contacts: Map<String, ContactEntity>, onDismiss: () -> Unit) {
    val nav = LocalNavigator.current
    val likes by remember(postId) { vm.likers(postId) }.collectAsStateWithLifecycle(emptyList())
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(stringResource(R.string.feed_liked_by), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(likes, key = { it.likerKey }) { like ->
                val key = like.likerKey
                val p = FeedLists.person(key, vm.myKey, profile, contacts)
                Row(
                    Modifier.fillMaxWidth().clickable { onDismiss(); nav.open(FeedProfile(key)) }.padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(p.avatarPath, 40.dp, name = p.name, colorKey = key)
                    Spacer(Modifier.width(14.dp))
                    Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(like.emoji, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Öffnet die Unterhaltung zu [post]. */
fun threadOf(post: FeedPostEntity) = FeedThread(post.authorKey, post.id)
