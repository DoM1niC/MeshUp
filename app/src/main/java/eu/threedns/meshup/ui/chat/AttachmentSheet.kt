package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import eu.threedns.meshup.ui.components.rememberWindowShape
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.threedns.meshup.R
import eu.threedns.meshup.files.DeviceMedia
import eu.threedns.meshup.files.DeviceMediaStore
import eu.threedns.meshup.files.MediaAccess
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Eintrag der Anhang-Leiste; [enabled] = false zeigt ihn ausgegraut (z. B. in anonymen Gruppen). */
class AttachOption(val label: String, val icon: ImageVector, val tint: Color, val enabled: Boolean = true, val onClick: () -> Unit)

/** Kurzes Blatt nur mit den Aktionen als farbige Kreise (z. B. neuer Status). */
@Composable
fun AttachmentSheet(options: List<AttachOption>, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Box(
            Modifier
                .windowInsetsPadding(WindowInsets.navigationBottom)
                .padding(bottom = 8.dp),
        ) { AttachActions(options, onDismiss) }
    }
}

/**
 * Anhänge-Blatt im Chat wie bei WhatsApp: oben die Aktionen als farbige Kreise, darunter die Kamera und
 * die letzten Fotos und Videos des Geräts (neueste zuerst). Nach oben gezogen füllt das Raster den
 * Bildschirm und lädt beim Scrollen weiter. Antippen öffnet den Sendedialog mit dem Foto bzw. Video,
 * langes Drücken startet die Mehrfachauswahl – „Senden“ öffnet ihn dann mit allen (Album).
 *
 * Ohne Zugriff auf die Fotos steht neben der Kamera „Zugriff auf Fotos erlauben“; gefragt wird erst auf
 * Antippen, nie beim Öffnen. „Galerie“ geht in jedem Fall über den System-Fotoauswähler. [imagesOnly]
 * (anonyme Gruppen) zeigt nur Fotos.
 */
@Composable
fun ChatAttachmentSheet(
    options: List<AttachOption>,
    imagesOnly: Boolean,
    /** Kamera und letzte Fotos zeigen – nicht, wenn der Chat keine annimmt (Netz-Chat eines Netzes nur für Text). */
    showMedia: Boolean = true,
    onCamera: () -> Unit,
    onPick: (List<DeviceMedia>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val store = remember { DeviceMediaStore(context) }
    val media = remember(imagesOnly) { RecentMediaState(store, imagesOnly) }
    val permissions = remember { DeviceMediaStore.permissions() }

    // Android fragt nicht mehr (schon gefragt, zweimal abgelehnt): Dann führt die Kachel in die App-Einstellungen.
    fun isBlocked(access: MediaAccess) = access == MediaAccess.NONE && store.asked && activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, permissions.first())
    var access by remember { mutableStateOf(store.access()) }
    var blocked by remember { mutableStateOf(isBlocked(access)) }
    // Mehrfachauswahl in der Reihenfolge des Antippens – so erscheint sie auch im Album.
    var selection by remember { mutableStateOf(listOf<DeviceMedia>()) }
    val sheetState = rememberModalBottomSheetState()
    val grid = rememberLazyGridState()
    val maxText = stringResource(R.string.chat_attach_max, MAX_ALBUM_ITEMS)

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = store.access()
        blocked = isBlocked(access)
        // Auch bei Teilfreigabe neu laden: Die Auswahl kann sich geändert haben.
        if (access != MediaAccess.NONE) scope.launch { media.reload() }
    }

    fun requestAccess() {
        if (blocked) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
            }
        } else {
            store.asked = true
            permissionLauncher.launch(permissions)
        }
    }

    // Beim Öffnen und zurück in der App (Systemdialog, Einstellungen): Zugriff prüfen, Galerie neu laden.
    LifecycleResumeEffect(Unit) {
        access = store.access()
        blocked = isBlocked(access)
        if (access == MediaAccess.NONE) {
            media.clear()
            selection = emptyList()
        } else if (showMedia) {
            scope.launch { media.reload() }
        }
        onPauseOrDispose { }
    }

    // Immer erst halb öffnen: show() wählt das Ziel, bevor das Blatt vermessen ist – kommt der erste
    // Rahmen spät (etwa gleich nach dem Start der App), ginge es sonst sofort ganz auf. Im Querformat (niedrig)
    // dagegen gleich ganz: Halb offen sähe man dort nur die Aktionen, nicht einmal die erste Reihe Fotos.
    val compactHeight = rememberWindowShape().compactHeight
    LaunchedEffect(sheetState) {
        val opening = snapshotFlow { sheetState.targetValue }.first { it != SheetValue.Hidden }
        if (compactHeight) {
            if (opening != SheetValue.Expanded) sheetState.expand()
            return@LaunchedEffect
        }
        if (opening == SheetValue.Expanded) {
            snapshotFlow { sheetState.hasPartiallyExpandedState }.first { it }
            sheetState.partialExpand()
        }
    }

    // Weiterladen, sobald das Raster ans Ende kommt.
    LaunchedEffect(grid, media) {
        snapshotFlow { grid.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) to it.totalItemsCount } }
            .distinctUntilChanged()
            .collect { (last, total) -> if (last >= total - LOAD_AHEAD) media.loadMore() }
    }

    fun toggle(item: DeviceMedia) {
        selection = when {
            selection.any { it.id == item.id } -> selection.filterNot { it.id == item.id }
            selection.size >= MAX_ALBUM_ITEMS -> {
                Toast.makeText(context, maxText, Toast.LENGTH_SHORT).show()
                selection
            }
            else -> selection + item
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        // Unten kümmert sich das Raster selbst: Es läuft unter die Gestenleiste und lässt dort Platz.
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) },
        // Zurück hebt erst die Auswahl auf.
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = selection.isEmpty()),
    ) {
        BackHandler(enabled = selection.isNotEmpty()) { selection = emptyList() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = ((maxWidth - GridPadding * 2 + GridGap) / (MinCell + GridGap)).toInt().coerceAtLeast(3)
            val cell = (maxWidth - GridPadding * 2 - GridGap * (columns - 1)) / columns
            // Größer anfordern: Android liefert das Vorschaubild passend ins Quadrat, das Raster schneidet es zu.
            val thumbPx = with(LocalDensity.current) { (cell * 1.5f).roundToPx() }
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val selecting = selection.isNotEmpty()
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = grid,
                contentPadding = PaddingValues(
                    start = GridPadding,
                    end = GridPadding,
                    bottom = navBottom + if (selecting) SelectionBarHeight else 8.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(GridGap),
                verticalArrangement = Arrangement.spacedBy(GridGap),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "actions", span = { GridItemSpan(maxLineSpan) }, contentType = "actions") {
                    AttachActions(options, onDismiss)
                }
                if (!showMedia) return@LazyVerticalGrid
                if (access == MediaAccess.PARTIAL) {
                    item(key = "partial", span = { GridItemSpan(maxLineSpan) }, contentType = "partial") {
                        PartialAccessHint(onMore = ::requestAccess)
                    }
                }
                item(key = "camera", contentType = "camera") {
                    CameraTile {
                        onDismiss()
                        onCamera()
                    }
                }
                val besideCamera: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan((maxLineSpan - 1).coerceAtLeast(1)) }
                when {
                    access == MediaAccess.NONE -> item(key = "access", span = besideCamera, contentType = "hint") {
                        MediaAccessTile(blocked, cell, ::requestAccess)
                    }
                    media.loaded && media.items.isEmpty() -> item(key = "empty", span = besideCamera, contentType = "hint") {
                        MediaEmptyTile(cell)
                    }
                    else -> items(media.items, key = { it.id }, contentType = { "media" }) { item ->
                        MediaTile(
                            item = item,
                            thumbPx = thumbPx,
                            number = selection.indexOfFirst { it.id == item.id } + 1,
                            selecting = selecting,
                            onClick = { if (selecting) toggle(item) else onPick(listOf(item)) },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                toggle(item)
                            },
                        )
                    }
                }
            }

            // In voller Höhe, sobald die Aktionen weggescrollt sind: Titel und Einklappen.
            val scrolled by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
            // Frei aufrufen: Im Blatt (ColumnScope) griffe sonst die Spalten-Variante.
            androidx.compose.animation.AnimatedVisibility(
                visible = scrolled && sheetState.currentValue == SheetValue.Expanded,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                MediaHeader(onCollapse = {
                    scope.launch {
                        grid.scrollToItem(0)
                        sheetState.partialExpand()
                    }
                })
            }

            // Beim Ausblenden noch die letzte Anzahl zeigen statt „0 ausgewählt“.
            val shownCount = remember { intArrayOf(1) }
            if (selecting) shownCount[0] = selection.size
            androidx.compose.animation.AnimatedVisibility(
                visible = selecting,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    // Halb offen liegt die Unterkante des Blatts unter dem Bildschirmrand: Die Leiste bleibt am sichtbaren Rand.
                    .graphicsLayer { translationY = -sheetState.offsetOrZero() },
            ) {
                SelectionBar(count = shownCount[0], onClear = { selection = emptyList() }, onSend = { onPick(selection) })
            }
        }
    }
}

/** Aktionen als farbige Kreise mit Beschriftung; passen alle in eine Zeile, gleichmäßig verteilt. */
@Composable
private fun AttachActions(options: List<AttachOption>, onDismiss: () -> Unit) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, bottom = 14.dp),
    ) {
        val perRow = (maxWidth / ActionWidth).toInt().coerceAtLeast(3)
        if (options.size <= perRow) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                options.forEach { AttachButton(it, onDismiss, Modifier.width(ActionWidth)) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                options.chunked(perRow).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { AttachButton(it, onDismiss, Modifier.weight(1f)) }
                        repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachButton(option: AttachOption, onDismiss: () -> Unit, modifier: Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = option.enabled, role = Role.Button) {
                onDismiss()
                option.onClick()
            }
            .padding(vertical = 6.dp)
            .alpha(if (option.enabled) 1f else 0.38f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(option.tint),
            contentAlignment = Alignment.Center,
        ) { Icon(option.icon, null, tint = Color.White, modifier = Modifier.size(26.dp)) }
        Spacer(Modifier.height(6.dp))
        Text(
            option.label,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Oberkante des Blatts; vor dem ersten Layout 0. */
private fun SheetState.offsetOrZero(): Float = try {
    requireOffset()
} catch (e: IllegalStateException) {
    0f
}

private val ActionWidth = 72.dp
private val MinCell = 84.dp
private val GridPadding = 2.dp
private val GridGap = 2.dp

/** So viele Kacheln vor dem Ende lädt das Raster die nächste Seite. */
private const val LOAD_AHEAD = 24

/** Farben wie bei WhatsApp. */
object AttachColors {
    val Document = Color(0xFF7F66FF)
    val Gallery = Color(0xFF007BFC)
    val Camera = Color(0xFFFF2E74)
    val Audio = Color(0xFFFF7F0D)
    val Location = Color(0xFF1DAA61)
    val Poll = Color(0xFFFFB300)
}

/** Standard-Symbole der Leiste. */
object AttachIcons {
    val Document = Icons.Filled.Description
    val Gallery = Icons.Filled.PhotoLibrary
    val Camera = Icons.Filled.CameraAlt
    val Audio = Icons.Filled.Headphones
    val Location = Icons.Filled.LocationOn
    val Poll = Icons.Filled.Poll
}
