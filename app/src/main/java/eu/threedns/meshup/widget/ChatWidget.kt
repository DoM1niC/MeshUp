package eu.threedns.meshup.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.stringPreferencesKey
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
import androidx.glance.appwidget.PreviewSizeMode
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle

/**
 * Rundes Widget (1×1 bis 2×2): das Profilbild eines beim Hinzufügen gewählten Chats mit
 * Ungelesen-Plakette, Antippen öffnet den Chat. Ohne Auswahl das MeshUp-Symbol mit der Zahl der
 * ungelesenen Chats. Ab 2×2 steht der Name in einer Pille darunter.
 */
class ChatWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val source = context.widgetSource
        val initial = source.snapshot()
        provideContent {
            val flow = remember { source.observe() }
            val data by flow.collectAsState(initial)
            WidgetTheme { ChatWidgetContent(data, currentState(CHAT)) }
        }
    }

    /** Vorschau in der Widget-Auswahl etwas größer als das kleinste 1×1, damit Bild und Plakette erkennbar sind. */
    override val previewSizeMode: PreviewSizeMode = SizeMode.Responsive(setOf(DpSize(76.dp, 76.dp)))

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val sample = WidgetSamples.snapshot(context)
        provideContent { WidgetTheme { ChatWidgetContent(sample, sample.chats.first().id) } }
    }

    companion object {
        /** Gewählter Chat dieses Widgets (Glance-Zustand je Widget); fehlt er, zählt es alle Ungelesenen. */
        val CHAT = stringPreferencesKey("chat")
    }
}

class ChatWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChatWidget()

    /** Hinzugefügt, entfernt, aktualisiert: Ob es Widgets gibt, entscheidet, ob ihre Daten beobachtet werden. */
    override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
        super.onReceive(context, intent)
        context.widgetsChanged()
    }
}

@Composable
private fun ChatWidgetContent(data: WidgetSnapshot, chatId: String?) {
    val context = LocalContext.current
    val size = LocalSize.current
    // Ein gelöschter oder blockierter Chat fällt auf „alle Ungelesenen“ zurück.
    val chat = data.chat(chatId)
    val side = min(size.width, size.height)
    val withName = chat != null && size.height >= 104.dp && size.width >= 88.dp
    val avatar = ((if (withName) size.height - 30.dp else side) - 10.dp).coerceAtMost(side - 6.dp).coerceAtLeast(24.dp)
    val action = chat?.let { openChatAction(context, it.id) } ?: openAppAction(context)
    val count = chat?.unread ?: data.unreadChats
    Column(
        GlanceModifier.fillMaxSize().clickable(action),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Etwas Rand für die Plakette oben rechts.
        Box(GlanceModifier.size(avatar + 6.dp), contentAlignment = Alignment.Center) {
            if (chat != null) WidgetAvatar(chat, avatar) else AppIconCircle(avatar)
            if (count > 0) {
                Box(GlanceModifier.size(avatar + 6.dp), contentAlignment = Alignment.TopEnd) {
                    // Die Plakette wächst mit dem Bild, bleibt aber lesbar und verdeckt es nicht.
                    UnreadBadge(count, (avatar * 0.36f).coerceIn(16.dp, 26.dp))
                }
            }
        }
        if (withName) {
            Spacer(GlanceModifier.height(2.dp))
            Box(
                GlanceModifier
                    .background(ImageProvider(eu.threedns.meshup.R.drawable.widget_pill), colorFilter = ColorFilter.tint(GlanceTheme.colors.widgetBackground))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            ) {
                Text(
                    chat!!.title,
                    maxLines = 1,
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                )
            }
        }
    }
}
