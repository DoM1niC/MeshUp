package eu.threedns.meshup.mesh

import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.desktop.LinkPresence
import eu.threedns.meshup.mesh.SleepPolicy.Reason

/** Wodurch eine Schonfrist begann ([SleepPolicy.Reason.GRACE]). */
enum class Grace {
    /** App geschlossen (Push-Modus). */
    CLOSED,

    /** Weckruf per Push. */
    WAKE,

    /** Android hat den Dienst neu gestartet. */
    RESTART,

    /** Handy gestartet. */
    BOOT,

    /** Geplante Nachricht, beendete Umfrage, fertiges Video. */
    SCHEDULED,

    /** Prüfung im Schlaf: Nachrichten warten auf schlafende Kontakte (MeshController.deliverPending). */
    PENDING,
}

/**
 * Warum die App gerade im Hintergrund wach ist – für „Im Hintergrund wach“ unter Einstellungen → Verbindungen. Gerechnet wie
 * [SleepPolicy.reason], nur ohne den Vordergrund: Wer die Einstellungen ansieht, hat die App offen – gezeigt wird, was sie im
 * Hintergrund wach hält (bzw. nach dem Schließen hielte). Zeiten in ms seit 1970.
 */
data class AwakeStatus(
    val reason: Reason,
    val now: Long,
    /** Ende der Schonfrist und wodurch sie begann ([Reason.GRACE]). */
    val graceUntil: Long = 0,
    val grace: Grace? = null,
    /** Der Computer, der den Dienst braucht ([Reason.DESKTOP]). */
    val desktop: LinkPresence.Hold? = null,
    /** Namen der geweckten Kontakte und bis wann auf sie gewartet wird ([Reason.WOKEN_CONTACTS]). */
    val woken: List<String> = emptyList(),
    val wokenUntil: Long = 0,
    /** Ab wann Internet und Mesh-Node als stabil gelten ([Reason.SETTLING]). */
    val settledAt: Long = 0,
    /** Push-Modus: Nach dem Schließen schläft die App ein und wird geweckt (sonst schläft sie ohne Weckruf). */
    val pushMode: Boolean = true,
)

/** Texte zu [AwakeStatus] und [WakeLog] – über [TextSource], damit Unit-Tests beide Sprachen prüfen. */
object AwakeTexts {
    /** „wartet auf deinen Computer „Linux“ (noch 12 min)“, „Schonfrist nach Weckruf (noch 40 s)“, „kein Internet …“ */
    fun status(s: AwakeStatus, texts: TextSource = AppTexts): String = when (s.reason) {
        Reason.NONE, Reason.FOREGROUND -> texts.get(if (s.pushMode) R.string.awake_none_push else R.string.awake_none)
        Reason.ALWAYS_ON -> texts.get(R.string.awake_always_on)
        Reason.GRACE -> texts.get(graceText(s.grace), remaining(s.graceUntil - s.now, texts))
        Reason.CALL -> texts.get(R.string.awake_call)
        Reason.RADIO -> texts.get(R.string.awake_radio)
        Reason.SOS -> texts.get(R.string.awake_sos)
        Reason.LIVE_LOCATION -> texts.get(R.string.awake_live_location)
        Reason.TRANSFER -> texts.get(R.string.awake_transfer)
        Reason.ASSISTANT -> texts.get(R.string.awake_assistant)
        Reason.WOKEN_CONTACTS -> woken(s, texts)
        Reason.DESKTOP -> desktop(s, texts)
        Reason.OFFLINE -> texts.get(R.string.awake_offline)
        Reason.NODE_UNREACHABLE -> texts.get(R.string.awake_node_unreachable)
        Reason.SETTLING -> texts.get(R.string.awake_settling, remaining(s.settledAt - s.now, texts))
    }

    private fun graceText(grace: Grace?): Int = when (grace) {
        Grace.CLOSED -> R.string.awake_grace_closed
        Grace.WAKE -> R.string.awake_grace_wake
        Grace.RESTART -> R.string.awake_grace_restart
        Grace.BOOT -> R.string.awake_grace_boot
        Grace.SCHEDULED -> R.string.awake_grace_scheduled
        Grace.PENDING -> R.string.awake_grace_pending
        null -> R.string.awake_grace
    }

    private fun desktop(s: AwakeStatus, texts: TextSource): String {
        val d = s.desktop ?: return texts.get(R.string.awake_desktop_unknown)
        return when {
            d.connected -> texts.get(R.string.awake_desktop_connected, d.name)
            else -> texts.get(R.string.awake_desktop_waiting, d.name, remaining(d.until - s.now, texts))
        }
    }

    private fun woken(s: AwakeStatus, texts: TextSource): String {
        val left = remaining(s.wokenUntil - s.now, texts)
        return when (s.woken.size) {
            0 -> texts.get(R.string.awake_woken_unknown, left)
            1 -> texts.get(R.string.awake_woken_one, s.woken[0], left)
            2 -> texts.get(R.string.awake_woken_two, s.woken[0], s.woken[1], left)
            else -> texts.get(R.string.awake_woken_more, s.woken[0], left)
        }
    }

    /** Wodurch die App aufwachte: „Weckruf per Push“, „Computer“, „Neustart durch Android“ … */
    fun trigger(t: WakeLog.Trigger, texts: TextSource = AppTexts): String = texts.get(
        when (t) {
            WakeLog.Trigger.PUSH -> R.string.awake_trigger_push
            WakeLog.Trigger.DESKTOP -> R.string.awake_trigger_desktop
            WakeLog.Trigger.RESTART -> R.string.awake_trigger_restart
            WakeLog.Trigger.ALARM -> R.string.awake_trigger_alarm
            WakeLog.Trigger.CHECK -> R.string.awake_trigger_check
            WakeLog.Trigger.APP -> R.string.awake_trigger_app
            WakeLog.Trigger.BOOT -> R.string.awake_trigger_boot
            WakeLog.Trigger.SCHEDULED -> R.string.awake_trigger_scheduled
            WakeLog.Trigger.OFFLINE -> R.string.awake_trigger_offline
            WakeLog.Trigger.SERVICE -> R.string.awake_trigger_service
        },
    )

    /** Kurz, was eine Phase am längsten wach hielt: „Computer“, „Schonfrist“, „App offen“ …; null für keinen Grund. */
    fun held(r: Reason?, texts: TextSource = AppTexts): String? = when (r) {
        null, Reason.NONE -> null
        Reason.FOREGROUND -> texts.get(R.string.awake_held_foreground)
        Reason.ALWAYS_ON -> texts.get(R.string.awake_held_always_on)
        Reason.GRACE -> texts.get(R.string.awake_held_grace)
        Reason.CALL -> texts.get(R.string.awake_held_call)
        Reason.RADIO -> texts.get(R.string.awake_held_radio)
        Reason.SOS -> texts.get(R.string.awake_held_sos)
        Reason.LIVE_LOCATION -> texts.get(R.string.awake_held_live_location)
        Reason.TRANSFER -> texts.get(R.string.awake_held_transfer)
        Reason.ASSISTANT -> texts.get(R.string.awake_held_assistant)
        Reason.WOKEN_CONTACTS -> texts.get(R.string.awake_held_woken)
        Reason.DESKTOP -> texts.get(R.string.awake_held_desktop)
        Reason.OFFLINE -> texts.get(R.string.awake_held_offline)
        Reason.NODE_UNREACHABLE -> texts.get(R.string.awake_held_node)
        Reason.SETTLING -> texts.get(R.string.awake_held_settling)
    }

    /** Eine Phase: „10:57 · Weckruf per Push · 31 min (Computer)“; [time] = Beginn, schon formatiert. */
    fun entry(e: WakeLog.Entry, time: String, now: Long, texts: TextSource = AppTexts): String {
        val duration = when (e.end) {
            WakeLog.RUNNING -> texts.get(R.string.awake_running, elapsed(now - e.at, texts))
            WakeLog.UNKNOWN -> texts.get(R.string.awake_duration_unknown)
            else -> elapsed(e.end - e.at, texts)
        }
        val held = held(e.held, texts)
        return if (held == null) {
            texts.get(R.string.awake_entry, time, trigger(e.trigger, texts), duration)
        } else {
            texts.get(R.string.awake_entry_held, time, trigger(e.trigger, texts), duration, held)
        }
    }

    /** „Heute 143× aufgewacht, zusammen 2 h 10 min wach“; null, wenn heute noch nichts war. */
    fun today(t: WakeLog.Today, texts: TextSource = AppTexts): String? =
        if (t.wakes == 0) null else texts.plural(R.plurals.awake_today, t.wakes, t.wakes, elapsed(t.awakeMs, texts))

    /** Verbleibende Zeit, aufgerundet: „40 s“, „12 min“, „23 h 5 min“. */
    fun remaining(ms: Long, texts: TextSource = AppTexts): String {
        val left = ms.coerceAtLeast(0)
        if (left < MINUTE) return texts.get(R.string.awake_seconds, ceil(left, SECOND).toInt())
        return minutes(ceil(left, MINUTE), texts)
    }

    /** Vergangene Zeit, abgerundet: „45 s“, „31 min“, „2 h 5 min“. */
    fun elapsed(ms: Long, texts: TextSource = AppTexts): String {
        val passed = ms.coerceAtLeast(0)
        if (passed < MINUTE) return texts.get(R.string.awake_seconds, (passed / SECOND).toInt())
        return minutes(passed / MINUTE, texts)
    }

    private fun minutes(total: Long, texts: TextSource): String {
        if (total < 60) return texts.get(R.string.awake_minutes, total.toInt())
        val hours = (total / 60).toInt()
        val minutes = (total % 60).toInt()
        return if (minutes == 0) texts.get(R.string.awake_hours, hours) else texts.get(R.string.awake_hours_minutes, hours, minutes)
    }

    private fun ceil(ms: Long, unit: Long) = (ms + unit - 1) / unit

    private const val SECOND = 1_000L
    private const val MINUTE = 60_000L
}
