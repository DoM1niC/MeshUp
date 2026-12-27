package eu.threedns.meshup.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Away
import kotlinx.coroutines.delay
import java.util.Calendar

/** Zeitpunkt einer Abwesenheit: „27. Dez., 14:00“ – mit Jahr nur, wenn es nicht das laufende ist. */
@Composable
fun awayMoment(at: Long): String {
    val year = Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.YEAR)
    val thisYear = Calendar.getInstance().get(Calendar.YEAR)
    return stringResource(R.string.away_moment, Format.shortMonthDate(at, withYear = year != thisYear), Format.time(at))
}

/** Aktuelle Zeit, die genau dann nachzieht, wenn [away] beginnt bzw. endet – ohne laufenden Takt dazwischen. */
@Composable
fun rememberAwayClock(away: Away?): Long {
    val now by produceState(System.currentTimeMillis(), away) {
        while (true) {
            value = System.currentTimeMillis()
            val next = away?.nextChange(value) ?: break
            // delay zählt im Tiefschlaf nicht mit: spätestens jede Minute nachsehen.
            delay((next - value).coerceIn(250L, 60_000L))
        }
    }
    return now
}

/** Kleines Banner über dem Verlauf: „Anna ist abwesend · 27. Dez., 14:00 – 3. Jan., 09:00“, darunter die eigene Nachricht. */
@Composable
fun AwayBanner(name: String, away: Away, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = MaterialTheme.colorScheme.onSecondaryContainer
        Icon(Icons.Outlined.EventBusy, null, Modifier.size(18.dp), tint = color)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.away_banner, name, awayMoment(away.from), awayMoment(away.until)),
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
            if (away.text.isNotEmpty()) {
                Text(away.text, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
