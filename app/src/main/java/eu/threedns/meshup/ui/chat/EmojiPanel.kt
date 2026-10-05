package eu.threedns.meshup.ui.chat

import android.content.Context
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.EmojiSymbols
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

/** Ein Emoji mit deutschem Namen und Stichwörtern aus Unicode CLDR. */
data class EmojiEntry(val emoji: String, val group: Int, val name: String, val keywords: List<String>)

/** Alle Emojis nach Kategorien – aus assets/emoji_de.tsv, nur was die Schrift des Geräts darstellen kann. */
object EmojiCatalog {
    /** Namen der Gruppen 0 bis 7 aus der Datei. */
    val GROUPS = listOf(
        R.string.chat_emoji_group_smileys,
        R.string.chat_emoji_group_animals,
        R.string.chat_emoji_group_food,
        R.string.chat_emoji_group_activities,
        R.string.chat_emoji_group_travel,
        R.string.chat_emoji_group_objects,
        R.string.chat_emoji_group_symbols,
        R.string.chat_emoji_group_flags,
    )

    @Volatile
    private var cache: List<EmojiEntry>? = null

    suspend fun load(context: Context): List<EmojiEntry> = cache ?: withContext(Dispatchers.IO) {
        val paint = Paint()
        context.assets.open("emoji_de.tsv").bufferedReader().useLines { lines ->
            lines.mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 4 || !paint.hasGlyph(p[1])) return@mapNotNull null
                EmojiEntry(p[1], p[0].toIntOrNull() ?: return@mapNotNull null, p[3], p.getOrNull(4)?.split('|')?.filter { it.isNotBlank() }.orEmpty())
            }.toList()
        }.also { cache = it }
    }

    /** Suche wie in der Tastatur: Name beginnt mit … vor Name enthält … vor Stichwort beginnt mit … */
    fun search(all: List<EmojiEntry>, query: String): List<EmojiEntry> {
        val q = query.trim().lowercase(Locale.GERMAN)
        if (q.isEmpty()) return emptyList()
        return all.mapNotNull { e ->
            val name = e.name.lowercase(Locale.GERMAN)
            val rank = when {
                name.startsWith(q) -> 0
                name.contains(q) -> 1
                e.keywords.any { it.lowercase(Locale.GERMAN).startsWith(q) } -> 2
                e.keywords.any { it.lowercase(Locale.GERMAN).contains(q) } -> 3
                else -> return@mapNotNull null
            }
            rank to e
        }.sortedBy { it.first }.map { it.second }
    }
}

/** Zuletzt verwendete Emojis, neueste zuerst (geräteweit). */
object EmojiRecents {
    private const val MAX = 32

    private fun prefs(context: Context) = context.getSharedPreferences("emoji", Context.MODE_PRIVATE)

    fun load(context: Context): List<String> =
        prefs(context).getString("recent", null)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()

    fun add(context: Context, emoji: String) {
        val list = (listOf(emoji) + load(context).filter { it != emoji }).take(MAX)
        prefs(context).edit().putString("recent", list.joinToString(" ")).apply()
    }
}

private val TAB_ICONS: List<ImageVector> = listOf(
    Icons.Outlined.Schedule,
    Icons.Outlined.EmojiEmotions,
    Icons.Outlined.Pets,
    Icons.Outlined.LocalCafe,
    Icons.Outlined.SportsSoccer,
    Icons.Outlined.DirectionsCar,
    Icons.Outlined.Lightbulb,
    Icons.Outlined.EmojiSymbols,
    Icons.Outlined.Flag,
)

/**
 * Emoji-Fach wie bei WhatsApp: Suche, „Zuletzt verwendet“, Kategorien mit Leiste zum
 * Springen. [onBackspace] = Löschtaste fürs Eingabefeld (null = keine, z. B. bei Reaktionen).
 */
@Composable
fun EmojiPanel(
    onEmoji: (String) -> Unit,
    onBackspace: (() -> Unit)?,
    modifier: Modifier = Modifier,
    height: Dp = 300.dp,
) {
    val context = LocalContext.current
    var all by remember { mutableStateOf<List<EmojiEntry>?>(null) }
    LaunchedEffect(Unit) { all = EmojiCatalog.load(context) }
    // Beim Öffnen einmal lesen, damit die Liste nicht unter dem Finger umspringt.
    val recents = remember { EmojiRecents.load(context) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val pick: (String) -> Unit = { e ->
        EmojiRecents.add(context, e)
        onEmoji(e)
    }

    // Abschnitte: Tab 0 = Zuletzt verwendet, Tab n = Gruppe n-1.
    val sections = remember(all, recents) {
        val list = all.orEmpty()
        buildList {
            if (recents.isNotEmpty()) add(0 to recents)
            EmojiCatalog.GROUPS.indices.forEach { g -> add(g + 1 to list.filter { it.group == g }.map { it.emoji }) }
        }.filter { it.second.isNotEmpty() }
    }
    // Index der Kopfzeile je Tab im Raster.
    val headerIndex = remember(sections) {
        var i = 0
        sections.associate { (tab, list) -> (tab to i).also { i += 1 + list.size } }
    }
    val activeTab by remember(headerIndex) {
        derivedStateOf {
            val first = grid.firstVisibleItemIndex
            headerIndex.entries.filter { it.value <= first }.maxByOrNull { it.value }?.key ?: 0
        }
    }
    val colors = MaterialTheme.colorScheme
    // Niedriges Fach (Querformat): Suche und Rücktaste wandern in die Leiste der Gruppen, damit für die Emojis selbst
    // mehr als eine Reihe bleibt.
    val compact = !searching && height < COMPACT_HEIGHT
    val searchButton: @Composable () -> Unit = {
        IconButton(onClick = { searching = true }) { Icon(Icons.Outlined.Search, stringResource(R.string.chat_emoji_search), tint = colors.onSurfaceVariant) }
    }
    val backspaceButton: @Composable () -> Unit = {
        if (onBackspace != null) {
            IconButton(onClick = onBackspace) {
                Icon(Icons.AutoMirrored.Outlined.Backspace, stringResource(R.string.chat_emoji_backspace), tint = colors.onSurfaceVariant)
            }
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            .height(if (searching) 168.dp else height)
            .background(colors.surfaceContainer),
    ) {
        if (!compact) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (searching) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                IconButton(onClick = {
                    searching = false
                    query = ""
                }) { Icon(Icons.Filled.Close, stringResource(R.string.chat_search_close)) }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(colors.surfaceContainerHighest)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    if (query.isEmpty()) Text(stringResource(R.string.chat_emoji_search), color = colors.onSurfaceVariant, fontSize = 15.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.onSurface, fontSize = 15.sp),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focus),
                    )
                }
            } else {
                searchButton()
                Box(Modifier.weight(1f))
            }
            backspaceButton()
        }
        if (searching) {
            val results = remember(all, query) { EmojiCatalog.search(all.orEmpty(), query).take(64) }
            LazyVerticalGrid(columns = GridCells.Adaptive(46.dp), modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                if (query.isNotBlank() && results.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.chat_emoji_none), color = colors.onSurfaceVariant, modifier = Modifier.padding(12.dp))
                    }
                }
                items(results, key = { it.emoji }) { e -> EmojiCell(e.emoji) { pick(e.emoji) } }
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(46.dp),
            state = grid,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp),
        ) {
            sections.forEach { (tab, list) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "h$tab") {
                    Text(
                        stringResource(if (tab == 0) R.string.chat_emoji_recent else EmojiCatalog.GROUPS[tab - 1]),
                        color = colors.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp),
                    )
                }
                items(list, key = { "$tab:$it" }) { e -> EmojiCell(e) { pick(e) } }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(46.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (compact) searchButton()
            sections.forEach { (tab, _) ->
                val active = tab == activeTab
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(if (active) colors.secondaryContainer else colors.surfaceContainer)
                        .clickable { scope.launch { grid.scrollToItem(headerIndex[tab] ?: 0) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        TAB_ICONS[tab],
                        stringResource(if (tab == 0) R.string.chat_emoji_recent else EmojiCatalog.GROUPS[tab - 1]),
                        tint = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (compact) backspaceButton()
        }
    }
}

/** Darunter gilt das Fach als niedrig (Querformat): Suche und Rücktaste in der unteren Leiste. */
private val COMPACT_HEIGHT = 220.dp

@Composable
private fun EmojiCell(emoji: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(emoji, fontSize = 28.sp) }
}
