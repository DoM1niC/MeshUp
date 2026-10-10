package eu.threedns.meshup.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.PreviewSizeMode
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.Format

/**
 * Karten-Widget (4×2 bis 4×4): Kopf „MeshUp“ mit der Zahl ungelesener Chats, darunter die letzten
 * Chats (rundes Profilbild, Name, Vorschau, Zeit, Plakette) – je nach Höhe mehr Zeilen – und unten
 * die Schnellknöpfe „Neuer Chat“ und „Status“ (Kamera).
 */
class ChatsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val source = context.widgetSource
        val initial = source.snapshot()
        provideContent {
            val flow = remember { source.observe() }
            val data by flow.collectAsState(initial)
            WidgetTheme { ChatsWidgetContent(data) }
        }
    }

    /** Vorschau in der Widget-Auswahl in der üblichen Größe eines 4×2 – mit zwei Chats und den Schnellknöpfen. */
    override val previewSizeMode: PreviewSizeMode = SizeMode.Responsive(setOf(DpSize(320.dp, 184.dp)))

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val sample = WidgetSamples.snapshot(context)
        provideContent { WidgetTheme { ChatsWidgetContent(sample) } }
    }
}

class ChatsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChatsWidget()

    /** Hinzugefügt, entfernt, aktualisiert: Ob es Widgets gibt, entscheidet, ob ihre Daten beobachtet werden. */
    override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
        super.onReceive(context, intent)
        context.widgetsChanged()
    }
}

@Composable
private fun ChatsWidgetContent(data: WidgetSnapshot) {
    val context = LocalContext.current
    val size = LocalSize.current
    val compact = WidgetPicks.compact(size.height.value)
    val chats = WidgetPicks.recent(data.chats, WidgetPicks.rowsFor(size.height.value))
    val colors = GlanceTheme.colors
    val newChat = openAppAction(context, MainActivity.ACTION_NEW_CHAT)
    val newStatus = openAppAction(context, MainActivity.ACTION_NEW_STATUS)
    Column(
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(ImageProvider(R.drawable.widget_background), colorFilter = ColorFilter.tint(colors.widgetBackground))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        // Kopf: Symbol, „MeshUp“, ungelesene Chats – sehr flach auch die Schnellknöpfe.
        Row(GlanceModifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(GlanceModifier.defaultWeight().clickable(openAppAction(context)), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    GlanceModifier.size(28.dp).background(ImageProvider(R.drawable.widget_circle), colorFilter = ColorFilter.tint(colors.primary)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(ImageProvider(R.drawable.ic_launcher_monochrome), null, GlanceModifier.size(28.dp), colorFilter = ColorFilter.tint(colors.onPrimary))
                }
                Spacer(GlanceModifier.width(10.dp))
                Text(
                    context.getString(R.string.widget_app_name),
                    maxLines = 1,
                    style = TextStyle(color = colors.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Bold),
                )
                if (data.unreadChats > 0) {
                    Spacer(GlanceModifier.width(8.dp))
                    Box(
                        GlanceModifier
                            .height(24.dp)
                            .background(ImageProvider(R.drawable.widget_pill), colorFilter = ColorFilter.tint(colors.primaryContainer))
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            context.resources.getQuantityString(R.plurals.widget_unread_chats, data.unreadChats, data.unreadChats),
                            maxLines = 1,
                            style = TextStyle(color = colors.onPrimaryContainer, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        )
                    }
                }
            }
            if (compact) {
                RoundIconButton(R.drawable.ic_widget_add_chat, context.getString(R.string.home_new_chat), colors.primaryContainer, colors.onPrimaryContainer, newChat)
                Spacer(GlanceModifier.width(6.dp))
                RoundIconButton(R.drawable.ic_widget_camera, context.getString(R.string.widget_status), colors.tertiaryContainer, colors.onTertiaryContainer, newStatus)
            }
        }
        Spacer(GlanceModifier.height(2.dp))
        Column(GlanceModifier.fillMaxWidth().defaultWeight()) {
            if (chats.isEmpty()) {
                Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(context.getString(R.string.widget_no_chats), style = TextStyle(color = colors.onSurfaceVariant, fontSize = 14.sp))
                }
            } else {
                chats.forEach { ChatLine(it, data.previews) }
            }
        }
        if (!compact) {
            Spacer(GlanceModifier.height(4.dp))
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                QuickButton(
                    label = context.getString(R.string.home_new_chat),
                    icon = R.drawable.ic_widget_add_chat,
                    background = colors.primaryContainer,
                    content = colors.onPrimaryContainer,
                    action = newChat,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(8.dp))
                QuickButton(
                    label = context.getString(R.string.widget_status),
                    icon = R.drawable.ic_widget_camera,
                    background = colors.tertiaryContainer,
                    content = colors.onTertiaryContainer,
                    action = newStatus,
                    modifier = GlanceModifier.defaultWeight(),
                )
            }
        }
    }
}

/** Kleiner runder Schnellknopf im Kopf sehr flacher Widgets. */
@Composable
private fun RoundIconButton(icon: Int, label: String, background: ColorProvider, content: ColorProvider, action: Action) {
    Box(
        GlanceModifier.size(30.dp).background(ImageProvider(R.drawable.widget_circle), colorFilter = ColorFilter.tint(background)).clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(icon), label, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(content))
    }
}

/** Eine Chat-Zeile: Profilbild, Name und Zeit, darunter Vorschau und Plakette. */
@Composable
private fun ChatLine(chat: WidgetChat, previews: Boolean) {
    val context = LocalContext.current
    val colors = GlanceTheme.colors
    val unread = chat.unread > 0
    Row(
        GlanceModifier.fillMaxWidth().height(WidgetPicks.ROW.dp).clickable(openChatAction(context, chat.id)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WidgetAvatar(chat, 40.dp, chat.ring)
        Spacer(GlanceModifier.width(12.dp))
        Column(GlanceModifier.defaultWeight()) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.title,
                    maxLines = 1,
                    style = TextStyle(color = colors.onSurface, fontSize = 15.sp, fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium),
                    modifier = GlanceModifier.defaultWeight(),
                )
                Text(
                    Format.listTime(chat.time),
                    maxLines = 1,
                    style = TextStyle(color = if (unread) colors.primary else colors.onSurfaceVariant, fontSize = 12.sp, fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal),
                )
            }
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.preview,
                    maxLines = 1,
                    style = TextStyle(color = colors.onSurfaceVariant, fontSize = 13.sp),
                    modifier = GlanceModifier.defaultWeight(),
                )
                // Ohne Vorschau steht die Zahl schon im Text („2 neue Nachrichten“).
                if (unread && previews) {
                    Spacer(GlanceModifier.width(6.dp))
                    UnreadBadge(chat.unread, 20.dp)
                }
            }
        }
    }
}

/** Schnellknopf als volle Pille mit Symbol. */
@Composable
private fun QuickButton(label: String, icon: Int, background: ColorProvider, content: ColorProvider, action: Action, modifier: GlanceModifier, height: Dp = 36.dp) {
    Row(
        modifier
            .height(height)
            .background(ImageProvider(R.drawable.widget_pill), colorFilter = ColorFilter.tint(background))
            .clickable(action)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(ImageProvider(icon), null, GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(content))
        Spacer(GlanceModifier.width(8.dp))
        Text(label, maxLines = 1, style = TextStyle(color = content, fontSize = 14.sp, fontWeight = FontWeight.Medium))
    }
}
