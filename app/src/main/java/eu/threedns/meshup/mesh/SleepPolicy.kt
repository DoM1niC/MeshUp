package eu.threedns.meshup.mesh

/**
 * Darf die Engine im Hintergrund schlafen, oder muss sie (samt Vordergrunddienst) wach bleiben? Rein, ohne
 * Android – getestet. Der MeshController fragt das, bevor er einschläft, und alle paar Sekunden, solange
 * er im Hintergrund wach ist.
 *
 * Zwei Schalter, unabhängig voneinander: „Dauerhaft verbunden“ ist der Vordergrunddienst, der die
 * Verbindung hält; Push (ntfy oder FCM) weckt die schlafende App – auch ohne „Dauerhaft verbunden“.
 *
 * - Ohne Push und mit „Dauerhaft verbunden“ läuft der Dienst dauerhaft ([Reason.ALWAYS_ON]).
 * - Mit Push (ntfy oder FCM, die akkuschonende Art) schläft die Engine, sobald nichts mehr läuft: kein
 *   Anruf, kein Funkgerät im Hintergrund, kein eigener Notruf, kein Live-Standort, keine Übertragung, kein
 *   eben geweckter Kontakt, kein Computer, der ihn braucht (verbunden bzw. eben weg, desktop/LinkPresence.kt) –
 *   das sind die Fälle, in denen der Dienst nötig ist.
 * - Aber nur, wenn ein Weckruf uns auch erreichen kann: Ohne Internet (Standardnetz nicht „validiert“)
 *   weckt weder ntfy noch FCM, und ohne Mesh-Node holt ein Weckruf über das Internet nichts ab. Dann läuft
 *   der Vordergrunddienst ganz normal weiter, damit uns Geräte in der Nähe über WLAN und Bluetooth
 *   erreichen ([Reason.OFFLINE], [Reason.NODE_UNREACHABLE]). Erst wenn Internet und Node [STABLE_MS] lang
 *   ohne Unterbrechung da sind, wird wieder geschlafen ([Reason.SETTLING]) – Hysterese gegen Flattern
 *   (Netzwechsel, Funkloch, Aufzug). Das gehört zu „Dauerhaft verbunden“: Mit Push, aber ohne den
 *   Schalter schläft die Engine auch ohne Internet – der Nutzer will keinen Dauer-Dienst; die Einstellungen
 *   sagen dann, dass ihn gerade kein Weckruf erreicht ([pushNotice]).
 * - Ohne Push und ohne „Dauerhaft verbunden“ schläft sie unabhängig vom Netz, sobald nichts läuft.
 */
object SleepPolicy {
    /** So lange müssen Internet und Mesh-Node stabil da sein, bevor die Engine wieder einschläft. */
    const val STABLE_MS = 45_000L

    /** Warum die Engine wach bleibt; [NONE] = sie darf schlafen. */
    enum class Reason {
        NONE,
        FOREGROUND,
        ALWAYS_ON,
        GRACE,
        CALL,
        RADIO,
        SOS,
        LIVE_LOCATION,
        TRANSFER,

        /** Der KI-Assistent schreibt gerade eine Antwort (integrations.Assistant). */
        ASSISTANT,
        WOKEN_CONTACTS,
        DESKTOP,
        OFFLINE,
        NODE_UNREACHABLE,
        SETTLING,
    }

    data class State(
        val foreground: Boolean = false,
        /** „Dauerhaft verbunden“: Vordergrunddienst – dauerhaft bzw. mit Push, solange kein Weckruf ankommt. */
        val runInBackground: Boolean = true,
        /** Push aktiv: eine Adresse (ntfy oder FCM) steht im Profil. */
        val pushMode: Boolean = true,
        val now: Long = 0,
        /** Schonfrist nach dem Schließen bzw. nach einem Weckruf. */
        val awakeUntil: Long = 0,
        val call: Boolean = false,
        val radio: Boolean = false,
        val sos: Boolean = false,
        val liveLocation: Boolean = false,
        val transfers: Boolean = false,
        val assistant: Boolean = false,
        val wokenContacts: Boolean = false,
        val desktop: Boolean = false,
        /** Standardnetz mit Internet, von Android geprüft (NET_CAPABILITY_VALIDATED). */
        val online: Boolean = true,
        /** Mesh-Nodes eingeschaltet und eingetragen – sonst kann kein Node fehlen. */
        val nodeNeeded: Boolean = true,
        /** Steuerverbindung zu mindestens einem Mesh-Node steht. */
        val nodeConnected: Boolean = true,
        /** Seit wann Internet und (falls nötig) Node ununterbrochen da sind; null = gerade nicht ([Reachability]). */
        val reachableSince: Long? = null,
    )

    fun reason(s: State): Reason = when {
        s.foreground -> Reason.FOREGROUND
        s.runInBackground && !s.pushMode -> Reason.ALWAYS_ON
        s.now < s.awakeUntil -> Reason.GRACE
        s.call -> Reason.CALL
        s.radio -> Reason.RADIO
        s.sos -> Reason.SOS
        s.liveLocation -> Reason.LIVE_LOCATION
        s.transfers -> Reason.TRANSFER
        s.assistant -> Reason.ASSISTANT
        s.wokenContacts -> Reason.WOKEN_CONTACTS
        s.desktop -> Reason.DESKTOP
        // Ohne Push (und ohne Hintergrund) zählt das Netz nicht – mit Push ohne Hintergrund auch nicht (kein Dauer-Dienst).
        !s.pushMode || !s.runInBackground -> Reason.NONE
        !s.online -> Reason.OFFLINE
        s.nodeNeeded && !s.nodeConnected -> Reason.NODE_UNREACHABLE
        s.reachableSince == null || s.now - s.reachableSince < STABLE_MS -> Reason.SETTLING
        else -> Reason.NONE
    }

    /** Muss der Vordergrunddienst laufen, weil ein Weckruf uns gerade nicht erreichen kann? */
    fun unreachable(reason: Reason): Boolean = reason == Reason.OFFLINE || reason == Reason.NODE_UNREACHABLE

    /**
     * Im Push-Modus eingeschlafen, und das Internet ist weg: aufwachen und den Vordergrunddienst starten,
     * damit uns Geräte in der Nähe erreichen (ein Weckruf käme jetzt nicht an) – nur mit „Dauerhaft verbunden“.
     */
    fun wakeForOffline(asleep: Boolean, foreground: Boolean, pushMode: Boolean, online: Boolean, runInBackground: Boolean): Boolean =
        asleep && !foreground && pushMode && !online && runInBackground

    /** Hinweis unter Push in den Einstellungen, wenn gerade kein Weckruf ankommen kann. */
    enum class PushNotice {
        NONE,

        /** Mit „Dauerhaft verbunden“: Der Dienst läuft weiter, Geräte in der Nähe erreichen uns. */
        SERVICE_RUNS,

        /** Ohne: Im Hintergrund erreicht uns gerade niemand – erst wieder mit Internet und Node. */
        UNREACHABLE,
    }

    /** Wie [reason]: ohne Internet bzw. ohne (nötigen) Mesh-Node kommt kein Weckruf an. */
    fun pushNotice(runInBackground: Boolean, pushMode: Boolean, online: Boolean, nodeNeeded: Boolean, nodeConnected: Boolean): PushNotice = when {
        !pushMode || (online && (!nodeNeeded || nodeConnected)) -> PushNotice.NONE
        runInBackground -> PushNotice.SERVICE_RUNS
        else -> PushNotice.UNREACHABLE
    }

    /** Hysterese: seit wann Internet und Node ohne Unterbrechung da sind. */
    class Reachability {
        @Volatile
        var since: Long? = null
            private set

        /** [ok] = Internet da und (falls nötig) Node verbunden. Jede Unterbrechung setzt die Uhr zurück. */
        fun update(ok: Boolean, now: Long) {
            since = if (ok) since ?: now else null
        }
    }
}
