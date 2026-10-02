package eu.threedns.meshup.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.theme.MeshTheme
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Häkchen wie bei WhatsApp:
 *  🕓 noch nicht unterwegs · ✓ an ein Gerät übergeben · ✓✓ zugestellt · blaue ✓✓ gelesen
 */
@Composable
fun StatusTicks(status: Int, modifier: Modifier = Modifier, size: Dp = 16.dp, tint: Color = MeshTheme.chat.tick) {
    val colors = MeshTheme.chat
    when (status) {
        MessageStatus.PENDING -> Icon(Icons.Outlined.Schedule, "Wartet", modifier.size(size - 3.dp), tint = tint)
        MessageStatus.SENT -> Icon(Icons.Filled.Done, "Gesendet", modifier.size(size), tint = tint)
        MessageStatus.DELIVERED -> Icon(Icons.Filled.DoneAll, "Zugestellt", modifier.size(size), tint = tint)
        MessageStatus.READ -> Icon(Icons.Filled.DoneAll, "Gelesen", modifier.size(size), tint = colors.tickRead)
        MessageStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, "Fehlgeschlagen", modifier.size(size), tint = colors.missed)
    }
}

object Format {
    private val locale get() = Locale.getDefault()

    private fun cal(time: Long) = Calendar.getInstance().apply { timeInMillis = time }

    private fun sameDay(a: Calendar, b: Calendar) =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    fun isSameDay(a: Long, b: Long) = sameDay(cal(a), cal(b))

    private fun isYesterday(time: Long): Boolean {
        val y = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        return sameDay(cal(time), y)
    }

    fun time(time: Long): String = SimpleDateFormat("HH:mm", locale).format(Date(time))

    /** Zeitstempel in der Chatliste. */
    fun listTime(time: Long): String {
        if (time <= 0) return ""
        val now = System.currentTimeMillis()
        return when {
            isSameDay(time, now) -> time(time)
            isYesterday(time) -> "Gestern"
            now - time < 6 * 24 * 3600_000L -> SimpleDateFormat("EEEE", locale).format(Date(time))
            else -> SimpleDateFormat("dd.MM.yy", locale).format(Date(time))
        }
    }

    /** Datums-Chip im Chat. */
    fun dayHeader(time: Long): String {
        val now = System.currentTimeMillis()
        return when {
            isSameDay(time, now) -> "Heute"
            isYesterday(time) -> "Gestern"
            now - time < 6 * 24 * 3600_000L -> SimpleDateFormat("EEEE", locale).format(Date(time))
            cal(time).get(Calendar.YEAR) == cal(now).get(Calendar.YEAR) -> SimpleDateFormat("d. MMMM", locale).format(Date(time))
            else -> SimpleDateFormat("d. MMMM yyyy", locale).format(Date(time))
        }
    }

    /** „zuletzt online heute um 14:32“ — leer, wenn unbekannt oder verborgen (0). */
    fun lastSeen(time: Long): String {
        if (time <= 0) return ""
        val now = System.currentTimeMillis()
        return when {
            isSameDay(time, now) -> "zuletzt online heute um ${time(time)}"
            isYesterday(time) -> "zuletzt online gestern um ${time(time)}"
            now - time < 6 * 24 * 3600_000L -> "zuletzt online am ${SimpleDateFormat("EEEE", locale).format(Date(time))} um ${time(time)}"
            else -> "zuletzt online am ${SimpleDateFormat("dd.MM.yy", locale).format(Date(time))} um ${time(time)}"
        }
    }

    fun fullDateTime(time: Long): String = SimpleDateFormat("dd.MM.yyyy, HH:mm", locale).format(Date(time))

    fun duration(ms: Int): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun callDuration(seconds: Int): String = when {
        seconds < 60 -> "$seconds Sek."
        seconds < 3600 -> "${seconds / 60} Min."
        else -> "%d:%02d Std.".format(seconds / 3600, seconds / 60 % 60)
    }

    fun bytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.0f KB".format(locale, bytes / 1024.0)
        else -> "%.1f MB".format(locale, bytes / (1024.0 * 1024))
    }
}
