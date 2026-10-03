package eu.threedns.meshup.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.height
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.components.AvatarBitmaps
import eu.threedns.meshup.ui.components.initialsOf
import eu.threedns.meshup.ui.theme.AzurePalette
import eu.threedns.meshup.ui.theme.accentPalette
import eu.threedns.meshup.ui.theme.darkScheme
import eu.threedns.meshup.ui.theme.lightScheme

/*
 * Gemeinsame Bausteine der Widgets im Stil der Google-Widgets: Material You (ab Android 12 die
 * Farben des Hintergrundbilds, sonst die Akzentfarbe der App), stark gerundete Flächen, runde
 * Profilbilder, Plaketten als Pillen.
 */

/** Farben: ab Android 12 dynamisch (Material You), davor die Akzentfarbe aus den Einstellungen. */
@Composable
fun WidgetTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        GlanceTheme.colors
    } else {
        val settings = remember { (context.applicationContext as eu.threedns.meshup.MeshUpApp).container.settings.settings }
        val accent by settings.collectAsState()
        val palette = if (accent.accentColor != 0) accentPalette(Color(accent.accentColor)) else AzurePalette
        ColorProviders(light = lightScheme(palette), dark = darkScheme(palette))
    }
    GlanceTheme(colors = colors, content = content)
}

/** Chat öffnen (wie aus einer Benachrichtigung). */
fun openChatAction(context: Context, conversationId: String): Action = actionStartActivity(
    Intent(context, MainActivity::class.java)
        .setAction(Notifier.ACTION_OPEN_CHAT)
        .putExtra(Notifier.EXTRA_CONVERSATION, conversationId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
)

/** App öffnen bzw. eine der Schnellaktionen ([MainActivity.ACTION_NEW_CHAT], [MainActivity.ACTION_NEW_STATUS]). */
fun openAppAction(context: Context, action: String = Intent.ACTION_MAIN): Action = actionStartActivity(
    Intent(context, MainActivity::class.java)
        .setAction(action)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
)

/** Runde Fotos für die Widgets, nach Pfad und Größe zwischengespeichert. */
object WidgetImages {
    private val cache = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun circle(path: String, px: Int): Bitmap? {
        val key = "$path@$px"
        cache.get(key)?.let { return it }
        return AvatarBitmaps.circle(path, px)?.also { cache.put(key, it) }
    }
}

/** Farbpaare für Initialen – je Chat fest, aus dem aktuellen Farbschema. */
@Composable
private fun initialsColors(colorKey: String): Pair<ColorProvider, ColorProvider> {
    val c = GlanceTheme.colors
    return when (Math.floorMod(colorKey.hashCode(), 3)) {
        0 -> c.primaryContainer to c.onPrimaryContainer
        1 -> c.secondaryContainer to c.onSecondaryContainer
        else -> c.tertiaryContainer to c.onTertiaryContainer
    }
}

/**
 * Rundes Profilbild: Foto oder Initialen (Gruppen ohne Bild mit Gruppensymbol), optional mit
 * Status-Ring – ungesehen im Instagram-Verlauf, gesehen grau.
 */
@Composable
fun WidgetAvatar(chat: WidgetChat, size: Dp, ring: StoryRing = StoryRing.NONE, modifier: GlanceModifier = GlanceModifier) {
    val context = LocalContext.current
    // Mit Ring etwas kleiner, damit wie in der App ein schmaler Spalt bleibt.
    val inner = if (ring == StoryRing.NONE) size else size - 9.dp
    val px = (inner.value * context.resources.displayMetrics.density).toInt().coerceIn(48, 384)
    val photo = chat.avatarPath?.let { WidgetImages.circle(it, px) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        when (ring) {
            StoryRing.UNSEEN -> Image(ImageProvider(R.drawable.widget_story_ring), null, GlanceModifier.size(size))
            StoryRing.SEEN -> Image(ImageProvider(R.drawable.widget_ring), null, GlanceModifier.size(size), colorFilter = ColorFilter.tint(GlanceTheme.colors.outline))
            StoryRing.NONE -> Unit
        }
        if (photo != null) {
            Image(ImageProvider(photo), chat.title, GlanceModifier.size(inner))
        } else {
            val (bg, fg) = initialsColors(chat.id)
            val initials = if (chat.group) null else initialsOf(chat.title)
            Box(
                GlanceModifier.size(inner).background(ImageProvider(R.drawable.widget_circle), colorFilter = ColorFilter.tint(bg)),
                contentAlignment = Alignment.Center,
            ) {
                if (initials != null) {
                    Text(
                        initials,
                        maxLines = 1,
                        style = TextStyle(color = fg, fontSize = (inner.value * if (initials.length > 1) 0.36f else 0.42f).sp, fontWeight = FontWeight.Medium),
                    )
                } else {
                    Image(
                        ImageProvider(if (chat.group) R.drawable.ic_avatar_group else R.drawable.ic_avatar_person),
                        null,
                        GlanceModifier.size(inner * 0.56f),
                        colorFilter = ColorFilter.tint(fg),
                    )
                }
            }
        }
    }
}

/** MeshUp-Symbol im Kreis (Material You), für das runde Widget ohne gewählten Chat. */
@Composable
fun AppIconCircle(size: Dp) {
    Box(
        GlanceModifier.size(size).background(ImageProvider(R.drawable.widget_circle), colorFilter = ColorFilter.tint(GlanceTheme.colors.primaryContainer)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            ImageProvider(R.drawable.ic_launcher_monochrome),
            null,
            GlanceModifier.size(size),
            colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimaryContainer),
        )
    }
}

/** Ungelesen-Plakette: Kreis bis 9, darüber Pille. */
@Composable
fun UnreadBadge(count: Int, height: Dp = 22.dp) {
    val text = WidgetPicks.badge(count)
    val base = GlanceModifier.height(height).background(ImageProvider(R.drawable.widget_pill), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))
    Box(if (text.length == 1) base.size(height) else base.padding(horizontal = 7.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            maxLines = 1,
            style = TextStyle(color = GlanceTheme.colors.onPrimary, fontSize = (height.value * 0.55f).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
        )
    }
}

/** Kleiner Punkt für Ungelesenes (Kontakt-Reihe). */
@Composable
fun UnreadDot(size: Dp = 12.dp) {
    Box(
        GlanceModifier.size(size).background(ImageProvider(R.drawable.widget_dot), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary)),
    ) {}
}

/** Beispieldaten für die erzeugten Vorschauen in der Widget-Auswahl (Android 15+). */
object WidgetSamples {
    fun snapshot(context: Context): WidgetSnapshot {
        val now = System.currentTimeMillis()
        fun s(id: Int) = context.getString(id)
        val chats = listOf(
            WidgetChat("sample-1", s(R.string.widget_sample_name_1), null, false, s(R.string.widget_sample_message_1), now - 4 * 60_000, 2, false, true, StoryRing.UNSEEN),
            WidgetChat("sample-2", s(R.string.widget_sample_name_2), null, true, s(R.string.widget_sample_message_2), now - 35 * 60_000, 5, false, true, StoryRing.NONE),
            WidgetChat("sample-3", s(R.string.widget_sample_name_3), null, false, s(R.string.widget_sample_message_3), now - 3 * 3600_000, 0, false, false, StoryRing.SEEN),
            WidgetChat("sample-4", s(R.string.widget_sample_name_4), null, false, s(R.string.widget_sample_message_4), now - 26 * 3600_000, 0, false, false, StoryRing.NONE),
            WidgetChat("sample-5", s(R.string.widget_sample_name_5), null, false, s(R.string.widget_sample_message_5), now - 50 * 3600_000, 0, false, false, StoryRing.NONE),
        )
        return WidgetSnapshot(chats, unreadChats = 2, previews = true)
    }
}
