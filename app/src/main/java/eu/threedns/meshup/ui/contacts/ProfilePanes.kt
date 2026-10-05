package eu.threedns.meshup.ui.contacts

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.ui.components.safeBars

/** Höhe der Leiste mit Zurück und Menü über dem Bild (links im Querformat). */
private val PaneBar = 56.dp

/** Größtes Profilbild im Querformat – größer wirkt es auf Handys aufgebläht. */
private val PaneAvatarMax = 220.dp

/**
 * Profil im Querformat zweigeteilt wie bei WhatsApp: links groß und mittig das Bild, darüber Zurück und Menü ([bar]);
 * rechts [details] (scrollen selbst). Beide Seiten halten Abstand zu Navigationsleiste und Kamera-Aussparung, der
 * Hintergrund bleibt randlos. [image] bekommt die Größe, in der das Profilbild hineinpasst.
 */
@Composable
fun ProfileTwoPane(
    bar: @Composable () -> Unit,
    image: @Composable (avatarSize: Dp) -> Unit,
    details: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .weight(0.42f)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.safeBars.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)),
        ) {
            val size = minOf(maxHeight - PaneBar - 24.dp, maxWidth - 48.dp, PaneAvatarMax).coerceAtLeast(96.dp)
            Box(Modifier.fillMaxSize().padding(top = PaneBar), contentAlignment = Alignment.Center) { image(size) }
            Box(Modifier.fillMaxWidth().align(Alignment.TopStart)) { bar() }
        }
        Box(
            Modifier
                .weight(0.58f)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.safeBars.only(WindowInsetsSides.End + WindowInsetsSides.Top)),
        ) { details() }
    }
}

/**
 * Profil mit Kopfbild und Einträgen in einer scrollbaren Spalte: im Hochformat untereinander (das Bild scrollt mit,
 * [header] mit null = gewohnte Größe), im Querformat ([twoPane]) zweigeteilt mit [ProfileTwoPane].
 */
@Composable
fun ProfileColumns(
    twoPane: Boolean,
    scroll: ScrollState,
    header: @Composable (avatarSize: Dp?) -> Unit,
    bar: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (twoPane) {
        ProfileTwoPane(
            bar = bar,
            image = { header(it) },
            details = {
                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    Spacer(Modifier.height(16.dp))
                    content()
                }
            },
        )
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            header(null)
            content()
        }
    }
}
