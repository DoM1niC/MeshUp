package eu.threedns.meshup.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import eu.threedns.meshup.R

/**
 * Kontakt-Reihe (4×1): runde Profilbilder der Favoriten bzw. letzten Chats mit Namen. Ungelesenes
 * zeigt ein Punkt, ungesehene Status der Ring im Instagram-Verlauf (gesehene grau). Antippen
 * öffnet den Chat.
 */
class ContactsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val source = context.widgetSource
        val initial = source.snapshot()
        provideContent {
            val flow = remember { source.observe() }
            val data by flow.collectAsState(initial)
            WidgetTheme { ContactsWidgetContent(data) }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val sample = WidgetSamples.snapshot(context)
        provideContent { WidgetTheme { ContactsWidgetContent(sample, columns = 4) } }
    }
}

class ContactsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ContactsWidget()

    /** Hinzugefügt, entfernt, aktualisiert: Ob es Widgets gibt, entscheidet, ob ihre Daten beobachtet werden. */
    override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
        super.onReceive(context, intent)
        context.widgetsChanged()
    }
}

@Composable
private fun ContactsWidgetContent(data: WidgetSnapshot, columns: Int? = null) {
    val context = LocalContext.current
    val size = LocalSize.current
    val count = columns ?: WidgetPicks.columnsFor(size.width.value)
    val people = WidgetPicks.row(data.chats, count)
    val avatar = (size.height - 34.dp).coerceIn(36.dp, 60.dp)
    val colors = GlanceTheme.colors
    Row(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(ImageProvider(R.drawable.widget_background), colorFilter = ColorFilter.tint(colors.widgetBackground))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (people.isEmpty()) {
            Box(GlanceModifier.fillMaxSize().clickable(openAppAction(context)), contentAlignment = Alignment.Center) {
                Text(context.getString(R.string.widget_no_chats), style = TextStyle(color = colors.onSurfaceVariant, fontSize = 14.sp))
            }
            return@Row
        }
        people.forEach { chat ->
            Column(
                GlanceModifier.defaultWeight().fillMaxHeight().clickable(openChatAction(context, chat.id)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(GlanceModifier.size(avatar + 4.dp), contentAlignment = Alignment.Center) {
                    WidgetAvatar(chat, avatar, chat.ring)
                    if (chat.unread > 0) {
                        Box(GlanceModifier.size(avatar + 4.dp), contentAlignment = Alignment.TopEnd) { UnreadDot(if (avatar >= 48.dp) 14.dp else 11.dp) }
                    }
                }
                Spacer(GlanceModifier.height(3.dp))
                Text(
                    WidgetPicks.shortName(chat.title),
                    maxLines = 1,
                    style = TextStyle(
                        color = colors.onSurface,
                        fontSize = 12.sp,
                        fontWeight = if (chat.unread > 0) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        }
        // Weniger Chats als Plätze: die übrigen Spalten frei lassen, damit die Bilder nicht wandern.
        repeat(count - people.size) { Spacer(GlanceModifier.defaultWeight()) }
    }
}
