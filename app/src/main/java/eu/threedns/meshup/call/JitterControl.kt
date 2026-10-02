package eu.threedns.meshup.call

/**
 * Wie viel Vorlauf der Jitterpuffer eines Anrufs hält, in 20-ms-Blöcken. Anfangs 60 ms – genug im WLAN.
 * Reißt der Ton bei kurzen Aussetzern ab (schwankender Mobilfunk: über TCP kommt nach einer Pause alles
 * gebündelt), wächst der Vorlauf bis 320 ms; lief es eine Weile ohne Abriss und nie knapp, schrumpft er
 * wieder. Lange Lücken (Funkloch, Netzwechsel, stummgeschaltet) ändern nichts – dagegen hilft kein Puffer.
 *
 * Zu viel Vorlauf (nach einem Stoß) wird abgebaut, indem einzelne Blöcke ausfallen, bevorzugt in
 * Sprechpausen.
 */
class JitterControl(private val minFrames: Int = MIN_FRAMES, private val maxFrames: Int = MAX_FRAMES) {
    /** Angestrebter Vorlauf in Blöcken. */
    var target = minFrames
        private set

    /** Ab so viel Vorrat sofort verwerfen (Stoß nach einem Hänger). */
    val burstLimit: Int get() = target + BURST_FRAMES

    private var played = 0
    private var lowest = Int.MAX_VALUE
    private var excess = 0

    /** Der Puffer lief leer und bekam nach [gapMs] wieder etwas; [refilled] = es wurde neu vorgepuffert. */
    fun onUnderrun(gapMs: Long, refilled: Boolean) {
        played = 0
        lowest = Int.MAX_VALUE
        if (gapMs > LONG_GAP_MS) return
        target = minOf(maxFrames, target + if (refilled) 2 else 1)
    }

    /** Ein Block wurde abgespielt; [queued] = was danach noch wartet. */
    fun onPlayed(queued: Int) {
        if (queued < lowest) lowest = queued
        if (++played < CALM_FRAMES) return
        // Eine Weile ohne Abriss und nie knapp: einen Block weniger.
        if (lowest >= 2 && target > minFrames) target--
        played = 0
        lowest = Int.MAX_VALUE
    }

    /** Den nächsten Block auslassen, um aufgestaute Verzögerung abzubauen? [quiet] = Sprechpause. */
    fun skip(queued: Int, quiet: Boolean): Boolean {
        if (queued <= target + SLACK) {
            excess = 0
            return false
        }
        excess++
        if (excess < EXCESS_FRAMES || (!quiet && excess < FORCE_FRAMES)) return false
        excess = EXCESS_FRAMES - SKIP_SPACING
        return true
    }

    companion object {
        const val MIN_FRAMES = 3
        const val MAX_FRAMES = 16
        const val LONG_GAP_MS = 1_000L

        /** 10 s ohne Abriss, bevor der Vorlauf schrumpft. */
        const val CALM_FRAMES = 500
        const val SLACK = 2

        /** Überschuss erst nach 1 s abbauen, mitten im Satz erst nach 3 s; dazwischen ≥ 200 ms Abstand. */
        const val EXCESS_FRAMES = 50
        const val FORCE_FRAMES = 150
        const val SKIP_SPACING = 10
        const val BURST_FRAMES = 6
    }
}
