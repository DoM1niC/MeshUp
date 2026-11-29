package eu.threedns.meshup.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Regeln für geplante Nachrichten – rein, damit sie sich ohne Gerät prüfen lassen. Das Senden zum
 * Zeitpunkt übernimmt [ScheduledMessages] mit dem AlarmManager.
 */
object Scheduling {
    /** Höchstens so weit im Voraus (ein Jahr). */
    const val MAX_AHEAD_MS = 366L * 24 * 3600_000L

    /**
     * Fenster für den ungenauen Wecker ohne „Wecker und Erinnerungen“: Ab Android 12 sind 10 Minuten
     * das kürzeste, das das System annimmt. Im Ruhemodus (Doze) wartet so ein Wecker trotzdem bis zum
     * nächsten Wartungsfenster.
     */
    const val INEXACT_WINDOW_MS = 10 * 60_000L

    /** Zeitpunkt in der Zukunft und nicht absurd weit weg? */
    fun isValid(at: Long, now: Long): Boolean = at > now && at - now <= MAX_AHEAD_MS

    /** Der frühere von zwei Zeitpunkten (null = keiner) – der eine Wecker gilt Nachrichten und Feed-Beiträgen. */
    fun earliest(a: Long?, b: Long?): Long? = if (a == null) b else if (b == null) a else minOf(a, b)

    /** Wie der Wecker gestellt wird. */
    enum class Alarm {
        /** setExactAndAllowWhileIdle: pünktlich, auch im Ruhemodus (Android < 12 oder erlaubt). */
        EXACT,

        /** setWindow mit [INEXACT_WINDOW_MS]: ohne Berechtigung, bis zu 10 Minuten später, im Ruhemodus länger. */
        WINDOW,
    }

    fun alarmFor(exactAllowed: Boolean): Alarm = if (exactAllowed) Alarm.EXACT else Alarm.WINDOW

    /**
     * Datum aus dem Datumswähler (Mitternacht in UTC, so liefert ihn Material 3) und Uhrzeit in der
     * Zeitzone [zone] zu einem Zeitpunkt. Gibt es die Uhrzeit an dem Tag nicht (Zeitumstellung im
     * Frühjahr), gilt die nächste gültige.
     */
    fun combine(dateUtcMillis: Long, hour: Int, minute: Int, zone: ZoneId): Long {
        val date = Instant.ofEpochMilli(dateUtcMillis).atZone(ZoneOffset.UTC).toLocalDate()
        return LocalDateTime.of(date, LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))).atZone(zone).toInstant().toEpochMilli()
    }

    /** Für den Datumswähler: das Datum von [millis] in [zone] als Mitternacht in UTC. */
    fun dateUtcMillis(millis: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** Heute in [zone] als Mitternacht in UTC – frühere Tage sind im Datumswähler gesperrt. */
    fun todayUtcMillis(now: Long, zone: ZoneId): Long = dateUtcMillis(now, zone)

    /** Vorschlag beim Planen: die übernächste volle Stunde (mindestens eine halbe Stunde Luft). */
    fun suggestion(now: Long, zone: ZoneId): Long {
        val local = Instant.ofEpochMilli(now).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
        val next = if (local.toInstant().toEpochMilli() - now < 30 * 60_000L) local.plusHours(1) else local
        return next.toInstant().toEpochMilli()
    }

    /** Tage zwischen heute und dem Tag von [at] in [zone] (0 = heute, 1 = morgen). */
    fun daysFromToday(at: Long, now: Long, zone: ZoneId): Long {
        val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val day: LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(today, day)
    }
}
