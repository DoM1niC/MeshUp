package eu.threedns.meshup.ui.components

import android.text.format.DateFormat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Date
import java.util.Locale
import java.util.Optional
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Rotes Mikrofon, das sanft pulsiert: Das Gegenüber nimmt gerade eine Sprachnachricht auf (Chatliste und Tipp-Blase im Chat,
 * wie das Mikro in der Blase am Computer). Der Puls wird erst beim Zeichnen gelesen – nichts setzt sich je Bild neu zusammen.
 */
@Composable
fun RecordingMic(modifier: Modifier = Modifier, size: Dp = 16.dp) {
    val pulse = rememberInfiniteTransition(label = "recordingMic")
    val t = pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    Icon(
        Icons.Filled.Mic,
        null,
        // Rot wie der Aufnahme-Punkt bzw. --danger am Computer: im dunklen Design heller (#F15C6D), im hellen #EA0038.
        tint = MeshTheme.chat.missed,
        modifier = modifier
            .size(size)
            .graphicsLayer {
                val s = 0.85f + 0.2f * t.value
                scaleX = s
                scaleY = s
                alpha = 0.45f + 0.55f * t.value
            },
    )
}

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

/**
 * Heutiger Tag ([Format.epochDay]) als Zustand, der um Mitternacht wechselt (und spätestens stündlich nachsieht – etwa nach
 * dem Umstellen der Uhr oder Zeitzone). Wer „Heute“, „Gestern“ oder Uhrzeiten je nach Tag zeigt, nimmt ihn als Schlüssel
 * für `remember` – so springt die Anzeige um, ohne dass neue Daten kommen.
 */
@Composable
fun rememberToday(): Long {
    val day = produceState(Format.today()) {
        while (true) {
            delay(Format.untilNextDay().coerceIn(1_000L, 3_600_000L))
            value = Format.today()
        }
    }
    return day.value
}

object Format {
    private val locale get() = Locale.getDefault()

    private const val DAY_MS = 86_400_000L

    /**
     * Tag von [time] als fortlaufende Nummer (Tage seit 1970) in der Zeitzone [zone] – billig genug für jeden Eintrag einer
     * Liste (früher zwei Calendar je Vergleich). Gleiche Nummer = gleicher Kalendertag.
     */
    fun epochDay(time: Long, zone: TimeZone = TimeZone.getDefault()): Long = Math.floorDiv(time + zone.getOffset(time), DAY_MS)

    /** Heutiger Tag ([epochDay]). */
    fun today(): Long = epochDay(System.currentTimeMillis())

    /** Millisekunden bis zum nächsten Tageswechsel (Mitternacht in der Zeitzone des Geräts). */
    fun untilNextDay(now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Long {
        val offset = zone.getOffset(now)
        return DAY_MS - Math.floorMod(now + offset, DAY_MS)
    }

    fun isSameDay(a: Long, b: Long): Boolean {
        val zone = TimeZone.getDefault()
        return epochDay(a, zone) == epochDay(b, zone)
    }

    /** Muster der Sprache je Gerüst (siehe [pattern]) – die Abfrage bei ICU kostet, das Ergebnis ändert sich nur mit der Sprache. */
    private val patterns = ConcurrentHashMap<String, String>()

    /** Formatierer je Sprache und Muster: einmal angelegt; wechselt die Sprache, gilt ein anderer Schlüssel. */
    private val formatters = ConcurrentHashMap<String, Optional<DateTimeFormatter>>()

    /**
     * Datumsmuster in der Schreibweise der Sprache, z. B. „d. MMMM“ (Deutsch) oder „MMMM d“
     * (US-Englisch). Ohne Android (Unit-Tests) gilt das deutsche Muster.
     */
    private fun pattern(skeleton: String, fallback: String): String {
        val l = locale
        return patterns.getOrPut(l.toLanguageTag() + "|" + skeleton) {
            runCatching { DateFormat.getBestDateTimePattern(l, skeleton) }.getOrNull() ?: fallback
        }
    }

    /** null = Muster, das java.time nicht kennt (dann SimpleDateFormat wie früher). */
    private fun formatter(pattern: String, l: Locale): DateTimeFormatter? =
        formatters.getOrPut(l.toLanguageTag() + "|" + pattern) {
            Optional.ofNullable(runCatching { DateTimeFormatter.ofPattern(pattern, l).withDecimalStyle(DecimalStyle.of(l)) }.getOrNull())
        }.orElse(null)

    private fun format(pattern: String, time: Long): String {
        val l = locale
        val f = formatter(pattern, l) ?: return SimpleDateFormat(pattern, l).format(Date(time))
        return f.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
    }

    /** Wie [format] für einen ganzen Tag ([epochDay]); nur Datumsmuster. */
    private fun formatDay(pattern: String, day: Long): String {
        val l = locale
        val date = LocalDate.ofEpochDay(day)
        val f = formatter(pattern, l)
            ?: return SimpleDateFormat(pattern, l).format(Date(date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()))
        return f.format(date)
    }

    private fun weekday(time: Long): String = format("EEEE", time)

    /** Kurzes Datum: „02.10.26“ (Deutsch), „10/02/26“ (US-Englisch). */
    private fun shortDate(time: Long): String = format(pattern("ddMMyy", "dd.MM.yy"), time)

    fun time(time: Long): String = format("HH:mm", time)

    /** „1. September“ bzw. „1. September 2025“ — Reihenfolge und Schreibweise je nach Sprache. */
    fun date(time: Long, withYear: Boolean): String =
        if (withYear) format(pattern("dMMMMyyyy", "d. MMMM yyyy"), time) else format(pattern("dMMMM", "d. MMMM"), time)

    /** „27. Dez.“ bzw. „27. Dez. 2027“ – für schmale Zeilen. */
    fun shortMonthDate(time: Long, withYear: Boolean): String =
        format(if (withYear) pattern("dMMMyyyy", "d. MMM yyyy") else pattern("dMMM", "d. MMM"), time)

    /** Wie weit liegt [day] vor [today]? Für „Heute“, „Gestern“, Wochentag (bis sechs Tage zurück) bzw. Datum. */
    internal enum class DayKind { TODAY, YESTERDAY, WEEKDAY, DATE }

    internal fun dayKind(day: Long, today: Long): DayKind = when (today - day) {
        0L -> DayKind.TODAY
        1L -> DayKind.YESTERDAY
        in 2L..6L -> DayKind.WEEKDAY
        else -> DayKind.DATE
    }

    /** Zeitstempel in der Chatliste; [today] von außen (rememberToday), damit „Gestern“ um Mitternacht umspringt. */
    fun listTime(time: Long, today: Long = today()): String {
        if (time <= 0) return ""
        return when (dayKind(epochDay(time), today)) {
            DayKind.TODAY -> time(time)
            DayKind.YESTERDAY -> Strings.get(R.string.components_yesterday)
            DayKind.WEEKDAY -> weekday(time)
            DayKind.DATE -> shortDate(time)
        }
    }

    /** Datums-Chip im Chat. */
    fun dayHeader(time: Long, today: Long = today()): String = dayLabel(epochDay(time), today)

    /** Wie [dayHeader] für einen Tag ([epochDay]) – etwa für das schwebende Datum, das nur den Tag kennt. */
    fun dayLabel(day: Long, today: Long = today()): String = when (dayKind(day, today)) {
        DayKind.TODAY -> Strings.get(R.string.components_today)
        DayKind.YESTERDAY -> Strings.get(R.string.components_yesterday)
        DayKind.WEEKDAY -> formatDay("EEEE", day)
        DayKind.DATE -> {
            val withYear = LocalDate.ofEpochDay(day).year != LocalDate.ofEpochDay(today).year
            if (withYear) formatDay(pattern("dMMMMyyyy", "d. MMMM yyyy"), day) else formatDay(pattern("dMMMM", "d. MMMM"), day)
        }
    }

    /** „zuletzt online heute um 14:32“ — leer, wenn unbekannt oder verborgen (0). */
    fun lastSeen(time: Long): String {
        if (time <= 0) return ""
        val clock = time(time)
        return when (dayKind(epochDay(time), today())) {
            DayKind.TODAY -> Strings.get(R.string.components_last_seen_today, clock)
            DayKind.YESTERDAY -> Strings.get(R.string.components_last_seen_yesterday, clock)
            DayKind.WEEKDAY -> Strings.get(R.string.components_last_seen_on, weekday(time), clock)
            DayKind.DATE -> Strings.get(R.string.components_last_seen_on, shortDate(time), clock)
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
