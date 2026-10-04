package eu.threedns.meshup.ui.components

import android.text.format.DateFormat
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Häkchen wie bei WhatsApp:
 *  🕓 noch nicht unterwegs · ✓ an ein Gerät übergeben · ✓✓ zugestellt · blaue ✓✓ gelesen
 * [readTint] und [failedTint] nur anders, wo die Unterlage dunkel ist (Zeit auf einem Foto): dort hellere Töne.
 */
@Composable
fun StatusTicks(
    status: Int,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    tint: Color = MeshTheme.chat.tick,
    readTint: Color = MeshTheme.chat.tickRead,
    failedTint: Color = MeshTheme.chat.missed,
) {
    when (status) {
        MessageStatus.PENDING -> Icon(Icons.Outlined.Schedule, stringResource(R.string.components_status_pending), modifier.size(size - 3.dp), tint = tint)
        MessageStatus.SENT -> Icon(Icons.Filled.Done, stringResource(R.string.components_status_sent), modifier.size(size), tint = tint)
        MessageStatus.DELIVERED -> Icon(Icons.Filled.DoneAll, stringResource(R.string.components_status_delivered), modifier.size(size), tint = tint)
        MessageStatus.READ -> Icon(Icons.Filled.DoneAll, stringResource(R.string.components_status_read), modifier.size(size), tint = readTint)
        MessageStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, stringResource(R.string.components_status_failed), modifier.size(size), tint = failedTint)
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

    /**
     * Datumsmuster in der Schreibweise der Sprache, z. B. „d. MMMM“ (Deutsch) oder „MMMM d“
     * (US-Englisch). Ohne Android (Unit-Tests) gilt das deutsche Muster.
     */
    private fun pattern(skeleton: String, fallback: String): String =
        runCatching { DateFormat.getBestDateTimePattern(locale, skeleton) }.getOrNull() ?: fallback

    private fun format(pattern: String, time: Long): String = SimpleDateFormat(pattern, locale).format(Date(time))

    private fun weekday(time: Long): String = format("EEEE", time)

    /** Kurzes Datum: „02.10.26“ (Deutsch), „10/02/26“ (US-Englisch). */
    private fun shortDate(time: Long): String = format(pattern("ddMMyy", "dd.MM.yy"), time)

    fun time(time: Long): String = format("HH:mm", time)

    /** „1. September“ bzw. „1. September 2025“ — Reihenfolge und Schreibweise je nach Sprache. */
    fun date(time: Long, withYear: Boolean): String =
        if (withYear) format(pattern("dMMMMyyyy", "d. MMMM yyyy"), time) else format(pattern("dMMMM", "d. MMMM"), time)

    /** Zeitstempel in der Chatliste. */
    fun listTime(time: Long): String {
        if (time <= 0) return ""
        val now = System.currentTimeMillis()
        return when {
            isSameDay(time, now) -> time(time)
            isYesterday(time) -> Strings.get(R.string.components_yesterday)
            now - time < 6 * 24 * 3600_000L -> weekday(time)
            else -> shortDate(time)
        }
    }

    /** Datums-Chip im Chat. */
    fun dayHeader(time: Long): String {
        val now = System.currentTimeMillis()
        return when {
            isSameDay(time, now) -> Strings.get(R.string.components_today)
            isYesterday(time) -> Strings.get(R.string.components_yesterday)
            now - time < 6 * 24 * 3600_000L -> weekday(time)
            else -> date(time, withYear = cal(time).get(Calendar.YEAR) != cal(now).get(Calendar.YEAR))
        }
    }

    /** „zuletzt online heute um 14:32“ — leer, wenn unbekannt oder verborgen (0). */
    fun lastSeen(time: Long): String {
        if (time <= 0) return ""
        val now = System.currentTimeMillis()
        val clock = time(time)
        return when {
            isSameDay(time, now) -> Strings.get(R.string.components_last_seen_today, clock)
            isYesterday(time) -> Strings.get(R.string.components_last_seen_yesterday, clock)
            now - time < 6 * 24 * 3600_000L -> Strings.get(R.string.components_last_seen_on, weekday(time), clock)
            else -> Strings.get(R.string.components_last_seen_on, shortDate(time), clock)
        }
    }

    fun fullDateTime(time: Long): String = format(pattern("ddMMyyyy", "dd.MM.yyyy") + ", HH:mm", time)

    /** Kurz: „14:52“ (heute), sonst „02.10., 14:52“ bzw. „10/02, 14:52“ – etwa für „zuletzt …“ beim Computer. */
    fun dayTime(time: Long, now: Long = System.currentTimeMillis()): String =
        if (isSameDay(time, now)) time(time) else format(pattern("ddMM", "dd.MM.") + ", HH:mm", time)

    fun duration(ms: Int): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun callDuration(seconds: Int): String = when {
        seconds < 60 -> Strings.get(R.string.components_duration_seconds, seconds)
        seconds < 3600 -> Strings.get(R.string.components_duration_minutes, seconds / 60)
        else -> Strings.get(R.string.components_duration_hours, seconds / 3600, seconds / 60 % 60)
    }

    /** „512 B“, „300 KB“, „4,2 MB“; [texts] für Unit-Tests ohne Context. */
    fun bytes(bytes: Long, texts: TextSource = AppTexts): String = when {
        bytes < 1024 -> texts.get(R.string.components_size_bytes, bytes)
        bytes < 1024 * 1024 -> texts.get(R.string.components_size_kb, bytes / 1024.0)
        else -> texts.get(R.string.components_size_mb, bytes / (1024.0 * 1024))
    }
}
