package eu.threedns.meshup.ui.stories

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.AutoAwesomeMosaic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.ui.chat.AttachColors
import eu.threedns.meshup.ui.chat.AttachOption
import eu.threedns.meshup.ui.chat.AttachmentSheet
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryEditor
import eu.threedns.meshup.ui.nav.StoryViewer
import eu.threedns.meshup.ui.nav.TextStory
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlin.math.min

/**
 * Tab „Aktuelles": eigener Status, neueste und angesehene Updates der Kontakte (wie bei WhatsApp), ganz unten
 * eingeklappt die stummgeschalteten. Langes Drücken auf einen Kontakt schaltet seine Status stumm bzw. wieder laut.
 * Status von Kontakten in einem anderen Netz über eine Bridge (P6) stehen gemischt dabei, mit der Plakette „über …“;
 * dann gibt es oben Filter (alle, MeshUp, je Netz).
 */
@Composable
fun UpdatesTab(vm: StoriesViewModel, onAdd: () -> Unit) {
    val nav = LocalNavigator.current
    val mine by vm.mine.collectAsStateWithLifecycle()
    val storiesLoaded by vm.storiesLoaded.collectAsStateWithLifecycle()
    val sections by vm.sections.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    val networks by vm.storyNetworks.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val profile by vm.profile.collectAsStateWithLifecycle()
    val uploading by vm.uploading.collectAsStateWithLifecycle()
    val recent = sections.recent
    val viewed = sections.viewed
    var mutedOpen by rememberSaveable { mutableStateOf(false) }
    var muteTarget by remember { mutableStateOf<AuthorStories?>(null) }
    fun name(key: String) = people[key]?.name ?: ("~" + key.take(8))
    fun badge(a: AuthorStories) = a.network?.let { vm.networkName(it) }
    // Eigener Status, den das Netz nicht annahm: kurzer Hinweis (er bleibt ein MeshUp-Status).
    LaunchedEffect(Unit) { vm.statusProblems.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() } }
    // Ohne Status aus einem Netz kein Filter (der zuletzt gewählte gilt nicht mehr).
    LaunchedEffect(networks) { if (filter != null && filter != StoryLists.MESHUP && filter !in networks) vm.filter.value = null }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 160.dp)) {
        item {
            Text(
                stringResource(R.string.story_section),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            )
        }
        item {
            val subtitle = when {
                uploading != null -> stringResource(R.string.story_sending, ((uploading ?: 0f) * 100).toInt())
                mine.isEmpty() -> stringResource(R.string.story_tap_to_add)
                else -> Format.listTime(mine.maxOf { it.createdAt })
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { if (mine.isEmpty()) onAdd() else nav.open(StoryViewer(vm.myKey)) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    val upload = uploading
                    when {
                        upload != null -> UploadRingAvatar(profile.avatarPath, profile.name, vm.myKey, upload, 56.dp)
                        mine.isEmpty() -> Avatar(profile.avatarPath, 56.dp, name = profile.name, colorKey = vm.myKey)
                        else -> StoryRingAvatar(profile.avatarPath, profile.name, vm.myKey, mine.map { true }, 56.dp, own = true)
                    }
                    if (mine.isEmpty() && upload == null) {
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(MeshTheme.accent.a500)
                                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.Add, null, tint = MeshTheme.accent.onA500, modifier = Modifier.size(16.dp)) }
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.story_my_status), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (mine.isNotEmpty()) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onAdd),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Add, stringResource(R.string.story_new_media), tint = MeshTheme.chat.online) }
                }
            }
        }
        if (networks.isNotEmpty()) {
            item(key = "filter") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    FilterChip(selected = filter == null, onClick = { vm.filter.value = null }, label = { Text(stringResource(R.string.story_filter_all)) })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = filter == StoryLists.MESHUP, onClick = { vm.filter.value = StoryLists.MESHUP }, label = { Text(stringResource(R.string.story_filter_meshup)) })
                    for (n in networks) {
                        Spacer(Modifier.width(8.dp))
                        FilterChip(selected = filter == n, onClick = { vm.filter.value = n }, label = { Text(vm.networkName(n)) })
                    }
                }
            }
        }
        if (recent.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.story_recent)) }
            items(recent, key = { "r" + it.key }) { a ->
                AuthorRow(a, name(a.key), people[a.key]?.avatarPath, badge(a), onLongClick = { muteTarget = a }) {
                    nav.open(StoryViewer(a.key, StoryLists.queueAfter(sections, a.key), before = StoryLists.queueBefore(recent.map { it.key }, a.key)))
                }
            }
        }
        if (viewed.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.story_viewed)) }
            items(viewed, key = { "v" + it.key }) { a ->
                // Angesehene wie am Computer: weiter zum nächsten, zurück zum vorigen angesehenen.
                AuthorRow(a, name(a.key), people[a.key]?.avatarPath, badge(a), onLongClick = { muteTarget = a }) {
                    val keys = viewed.map { it.key }
                    nav.open(StoryViewer(a.key, StoryLists.queueAfter(keys, a.key), before = StoryLists.queueBefore(keys, a.key)))
                }
            }
        }
        // Stummgeschaltete: eingeklappt ganz unten; sie laufen nie automatisch nach den anderen.
        if (sections.muted.isNotEmpty()) {
            item(key = "muted") { MutedHeader(sections.muted.size, mutedOpen) { mutedOpen = !mutedOpen } }
            if (mutedOpen) {
                items(sections.muted, key = { "m" + it.key }) { a ->
                    AuthorRow(a, name(a.key), people[a.key]?.avatarPath, badge(a), onLongClick = { muteTarget = a }) { nav.open(StoryViewer(a.key)) }
                }
            }
        }
        if (recent.isEmpty() && viewed.isEmpty() && sections.muted.isEmpty() && !storiesLoaded) {
            item(key = "loading") { eu.threedns.meshup.ui.components.LoadingPlaceholder() }
        } else if (recent.isEmpty() && viewed.isEmpty() && sections.muted.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.story_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
        }
    }

    muteTarget?.let { a ->
        MuteStoryDialog(name(a.key), a.muted, onConfirm = { vm.setMuted(a.key, !a.muted) }, onDismiss = { muteTarget = null })
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

/** Überschrift „Stummgeschaltet“ zum Auf- und Zuklappen. */
@Composable
private fun MutedHeader(count: Int, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.story_muted_section, count),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            stringResource(if (open) R.string.story_collapse else R.string.story_expand),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Eine Zeile der Statusliste; [network] = Name des Netzes (Plakette „über …“) bei Kontakten über eine Bridge. */
@Composable
private fun AuthorRow(a: AuthorStories, name: String, avatarPath: String?, network: String?, onLongClick: () -> Unit, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            // Stummgeschaltete blass wie bei WhatsApp.
            .alpha(if (a.muted) 0.55f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StoryRingAvatar(avatarPath, name, a.key, a.stories.map { it.viewed }, 56.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Format.listTime(a.latest), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (network != null) {
                    Spacer(Modifier.width(8.dp))
                    NetBadge(network)
                }
            }
        }
    }
}

/**
 * Status eines Kontakts stummschalten bzw. wieder normal zeigen – mit kurzer Erklärung wie bei WhatsApp.
 * [muted] = zurzeit stummgeschaltet. Auch im Betrachter (⋮).
 */
@Composable
fun MuteStoryDialog(name: String, muted: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (muted) R.string.story_unmute_title else R.string.story_mute_title, name)) },
        text = { Text(stringResource(if (muted) R.string.story_unmute_text else R.string.story_mute_text, name)) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                onDismiss()
            }) { Text(stringResource(if (muted) R.string.story_unmute else R.string.story_mute)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.story_cancel)) } },
    )
}

/** Farbverlauf ungesehener Status wie bei Instagram: von Gelb unten links über Orange und Pink zu Lila oben rechts. */
private val STORY_GRADIENT = listOf(Color(0xFFFEDA75), Color(0xFFFA7E1E), Color(0xFFD62976), Color(0xFF962FBF), Color(0xFF4F5BD5))

/**
 * Profilbild mit Status-Ring: ein Segment je Status, ungesehene im Instagram-Verlauf, gesehene grau.
 * [seen] in zeitlicher Reihenfolge; eigene Status ([own]) immer farbig. [onClick] = Bild antippbar
 * (z. B. in der Chatliste und im Chat-Kopf: Status öffnen). Große Bilder (Kontaktinfo) mit kräftigerem Ring.
 */
@Composable
fun StoryRingAvatar(
    path: String?,
    name: String?,
    colorKey: String?,
    seen: List<Boolean>,
    size: Dp,
    own: Boolean = false,
    group: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val grey = MaterialTheme.colorScheme.outlineVariant
    val box = Modifier
        .size(size)
        .then(if (onClick != null) Modifier.clip(CircleShape).clickable(onClick = onClick) else Modifier)
    val big = size >= 96.dp
    val ringWidth = if (big) 3.5.dp else 2.5.dp
    Box(box, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = ringWidth.toPx()
            val n = seen.size.coerceAtLeast(1)
            val gap = if (n > 1) 6f else 0f
            val sweep = 360f / n - gap
            val inset = stroke / 2
            val diameter = min(this.size.width, this.size.height) - stroke
            val colorful = Brush.linearGradient(STORY_GRADIENT, start = Offset(0f, this.size.height), end = Offset(this.size.width, 0f))
            seen.ifEmpty { listOf(true) }.forEachIndexed { i, s ->
                drawArc(
                    brush = if (own || !s) colorful else SolidColor(grey),
                    startAngle = -90f + i * (sweep + gap) + gap / 2,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(diameter, diameter),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Avatar(path, size - if (big) 12.dp else 8.dp, group = group, name = name, colorKey = colorKey)
    }
}

/**
 * Eigenes Profilbild, während ein Video-Status umkodiert wird: der Fortschritt als welliger
 * M3-Expressive-Ring. Das Bild wird kleiner, damit die Wellen nicht hineinragen.
 */
@Composable
private fun UploadRingAvatar(path: String?, name: String?, colorKey: String, progress: Float, size: Dp) {
    val animated by animateFloatAsState(progress.coerceIn(0f, 1f), WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "upload")
    val stroke = with(LocalDensity.current) { remember(this) { Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round) } }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        CircularWavyProgressIndicator(
            progress = { animated },
            modifier = Modifier.matchParentSize(),
            color = MeshTheme.chat.online,
            stroke = stroke,
            trackStroke = stroke,
        )
        Avatar(path, size - 16.dp, name = name, colorKey = colorKey)
    }
}

/** Kamera, Video, Galerie oder Layout (mehrere Fotos als Collage) für einen neuen Status; danach der Editor. */
class StoryPicker(val takePhoto: () -> Unit, val recordVideo: () -> Unit, val pickGallery: () -> Unit, val pickLayout: () -> Unit = {})

/**
 * Status aus der eigenen Kamera (nur Foto und Video, ui.camera) bzw. der Galerie; danach der Editor, der die Längenregeln
 * des Status anwendet (VideoTrim.forStatus). Startet die Kamera nicht, nimmt der Launcher die System-Kamera.
 */
@Composable
fun rememberStoryPicker(onError: (String) -> Unit): StoryPicker {
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            val isVideo = context.contentResolver.getType(uri)?.startsWith("video/") == true
            nav.open(StoryEditor(uri.toString(), isVideo))
        }
    }
    val pickGallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    // „Layout“ wie bei WhatsApp: mehrere Fotos zu einer Collage (StoryCollageScreen); eines allein geht gleich in den Editor.
    val layoutPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Collage.MAX_PHOTOS)) { picked: List<Uri> ->
        when {
            picked.size >= Collage.MIN_PHOTOS -> nav.open(eu.threedns.meshup.ui.nav.StoryCollage(picked.take(Collage.MAX_PHOTOS).map { it.toString() }))
            picked.size == 1 -> nav.open(StoryEditor(picked[0].toString(), video = false))
        }
    }
    val pickLayout = { layoutPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val camera = eu.threedns.meshup.ui.camera.rememberCameraLauncher(
        modes = eu.threedns.meshup.ui.camera.CameraModes.STATUS,
        recipient = null,
        onPhoto = { uri -> nav.open(StoryEditor(uri.toString(), video = false)) },
        onVideo = { uri -> nav.open(StoryEditor(uri.toString(), video = true)) },
        onVideoNote = null,
        onGallery = pickGallery,
        onError = onError,
    )
    return remember(camera, gallery, layoutPhotos) {
        StoryPicker(
            takePhoto = { camera.open(eu.threedns.meshup.ui.camera.CameraMode.PHOTO) },
            recordVideo = { camera.open(eu.threedns.meshup.ui.camera.CameraMode.VIDEO) },
            pickGallery = pickGallery,
            pickLayout = pickLayout,
        )
    }
}

/** Auswahl für einen neuen Status: Text, Foto, Video oder aus der Galerie. */
@Composable
fun StoryAddSheet(picker: StoryPicker, onDismiss: () -> Unit) {
    val nav = LocalNavigator.current
    AttachmentSheet(
        options = listOf(
            AttachOption(stringResource(R.string.story_new_text), Icons.Filled.Edit, AttachColors.Document) { nav.open(TextStory()) },
            AttachOption(stringResource(R.string.story_take_photo), Icons.Filled.CameraAlt, AttachColors.Camera) { picker.takePhoto() },
            AttachOption(stringResource(R.string.story_record_video), Icons.Filled.Videocam, AttachColors.Audio) { picker.recordVideo() },
            AttachOption(stringResource(R.string.story_gallery), Icons.Filled.PhotoLibrary, AttachColors.Gallery) { picker.pickGallery() },
            AttachOption(stringResource(R.string.story_layout), Icons.Filled.AutoAwesomeMosaic, AttachColors.Location) { picker.pickLayout() },
        ),
        onDismiss = onDismiss,
    )
}

/** Für den Betrachter: neuester Status zuerst ungesehen? Index des ersten ungesehenen, sonst 0. */
fun firstUnseen(list: List<StoryEntity>): Int = list.indexOfFirst { !it.viewed }.takeIf { it >= 0 } ?: 0
