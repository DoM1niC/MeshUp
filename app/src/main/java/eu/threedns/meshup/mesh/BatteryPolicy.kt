package eu.threedns.meshup.mesh

/**
 * Akku-Optimierung und der Verbindungsdienst – rein, ohne Android, getestet (BatteryOptimization fragt Android).
 *
 * - Nachfragen: Wird MeshUp wieder akku-optimiert (Ausnahme zurückgesetzt, App neu installiert …), während
 *   „Dauerhaft verbunden“ an ist, fragt die App beim nächsten Öffnen einmal nach – je Wechsel von
 *   „ausgenommen“ zu „optimiert“. Wer nie ausgenommen war, bekommt nur die Zeile in den Einstellungen.
 *   „Später“ fragt frühestens nach [SNOOZE_MS] wieder; „Ausschalten“ (Android fragt) und „Push nutzen“
 *   beantworten den Wechsel.
 * - Dienst-Benachrichtigung ([serviceNotice]): Ohne Ausnahme darf Android den Dienst aus dem Hintergrund nicht
 *   neu starten (etwa nachdem der Prozess beendet wurde) – dann ist die Benachrichtigung der Hinweis darauf, mit
 *   eigenem Kanal, damit sie auch erscheint, wenn die ruhige ausgeschaltet ist. Ab Android 13 steht ein
 *   laufender Dienst ohnehin unter „Aktive Apps“ in den Schnelleinstellungen; mit Ausnahme ist die
 *   Benachrichtigung dort nur noch ruhig, wegwischbar und abschaltbar. Ausblenden kann sie nur der Nutzer:
 *   Einen Kanal mit geringer Wichtigkeit hebt Android für Vordergrunddienste auf „niedrig“ an, solange der
 *   Nutzer ihn nicht selbst eingestellt hat.
 */
object BatteryPolicy {
    /** Nach „Später“ so lange nicht wieder fragen. */
    const val SNOOZE_MS = 24 * 60 * 60_000L

    /**
     * Gemerkter Stand: zuletzt ausgenommen? (null = noch nie geprüft), ein unbeantworteter Wechsel zu „optimiert“,
     * „Später“ bis (ms seit 1970).
     */
    data class Memory(val lastExempt: Boolean? = null, val pending: Boolean = false, val snoozedUntil: Long = 0)

    /** Was „Stattdessen Push nutzen“ einschaltet. */
    enum class PushOffer {
        /** Kein Push möglich (keine Push-App, kein FCM) – der Knopf fehlt. */
        NONE,

        /** Push-App (UnifiedPush) installiert bzw. FCM schon erlaubt. */
        PUSH,

        /** Nur über Google: Der Knopf sagt das, Tippen erlaubt FCM. */
        GOOGLE,
    }

    fun pushOffer(distributorInstalled: Boolean, fcmAvailable: Boolean, fcmEnabled: Boolean): PushOffer = when {
        distributorInstalled -> PushOffer.PUSH
        fcmAvailable -> if (fcmEnabled) PushOffer.PUSH else PushOffer.GOOGLE
        else -> PushOffer.NONE
    }

    /** Ergebnis der Prüfung beim Öffnen: neuer Stand und ob gefragt wird (null = nein). */
    data class Check(val memory: Memory, val ask: PushOffer?)

    fun check(memory: Memory, exempt: Boolean, onboarded: Boolean, runInBackground: Boolean, offer: PushOffer, now: Long): Check {
        if (exempt) return Check(Memory(lastExempt = true), null)
        val pending = memory.pending || memory.lastExempt == true
        val next = memory.copy(lastExempt = false, pending = pending)
        val ask = pending && onboarded && runInBackground && now >= memory.snoozedUntil
        return Check(next, if (ask) offer else null)
    }

    enum class Answer { DISABLE_OPTIMIZATION, USE_PUSH, LATER }

    fun answer(memory: Memory, answer: Answer, now: Long): Memory = when (answer) {
        Answer.LATER -> memory.copy(snoozedUntil = now + SNOOZE_MS)
        Answer.DISABLE_OPTIMIZATION, Answer.USE_PUSH -> memory.copy(pending = false, snoozedUntil = 0)
    }

    /** Wie die Dienst-Benachrichtigung aussieht. */
    enum class ServiceNotice {
        /** Vor Android 13: wie bisher, dauerhaft sichtbar (Android zeigte sonst selbst „läuft im Hintergrund“). */
        NORMAL,

        /** Ab Android 13 mit Ausnahme: ruhig, wegwischbar, mit „Ausblenden“ (der Dienst steht unter „Aktive Apps“). */
        QUIET,

        /**
         * Dauer-Dienst gewünscht, aber akku-optimiert: zusätzlich der Hinweis mit „Akku-Optimierung ausschalten“ als eigene
         * Benachrichtigung im eigenen Kanal (Notifier.showBatteryHint) – die des Dienstes sieht dabei aus wie ohne ihn
         * ([serviceStyle]).
         */
        BATTERY,
    }

    /**
     * Wie die Benachrichtigung des Dienstes selbst aussieht: ohne den Hinweis zur Akku-Optimierung. Der ist eine eigene
     * Benachrichtigung, die die App nach dem Bestätigen wieder entfernt – die des Vordergrunddienstes ließe sich nicht
     * zurückziehen, und war ihr Kanal ausgeblendet, blieb der Hinweis nach dem Bestätigen stehen.
     */
    fun serviceStyle(sdk: Int, notice: ServiceNotice): ServiceNotice =
        if (notice == ServiceNotice.BATTERY) serviceNotice(sdk, exempt = true, runInBackground = true) else notice

    fun serviceNotice(sdk: Int, exempt: Boolean, runInBackground: Boolean): ServiceNotice = when {
        runInBackground && !exempt -> ServiceNotice.BATTERY
        sdk >= TIRAMISU -> ServiceNotice.QUIET
        else -> ServiceNotice.NORMAL
    }

    /** Android 13 (Build.VERSION_CODES.TIRAMISU): „Aktive Apps“ in den Schnelleinstellungen, wegwischbare Dienste. */
    const val TIRAMISU = 33
}
