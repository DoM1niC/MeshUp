package eu.threedns.meshup.notifications

/**
 * Knöpfe der Benachrichtigung „verpasster Anruf“ – wie bei WhatsApp „Anrufen“ und „Nachricht“ – und was „Anrufen“ beim
 * Antippen tut. Reine Logik: [Notifier.showMissedCall] baut daraus die Knöpfe, der Chat führt den Rückruf aus
 * (ui.chat.MissedCallBack) – auf denselben Wegen wie die Anrufliste und der Chat.
 */
object MissedCallActions {
    /** Ein Knopf der Benachrichtigung. */
    enum class Button {
        /** Zurückrufen bzw. beim Gruppenanruf beitreten (siehe [callBack]). */
        CALL,

        /** Den Chat öffnen. */
        MESSAGE,
    }

    /**
     * Welche Knöpfe ein verpasster Anruf bekommt, in dieser Reihenfolge. Einen blockierten Kontakt ([blocked]) ruft man nicht
     * an, und ohne MeshUp-Schlüssel ([callable] = false) gäbe es niemanden anzurufen: dann nur „Nachricht“. Ein Anruf in einem
     * anderen Netz ([network]: über eine Bridge, etwa WhatsApp) lässt sich nur erwidern, wenn der Chat über die Bridge anrufbar
     * ist ([netCallable], Stufe 3) – dann ruft „Anrufen“ dorthin zurück.
     */
    fun buttons(network: Boolean, blocked: Boolean = false, callable: Boolean = true, netCallable: Boolean = false): List<Button> = when {
        blocked -> listOf(Button.MESSAGE)
        network -> if (netCallable) listOf(Button.CALL, Button.MESSAGE) else listOf(Button.MESSAGE)
        !callable -> listOf(Button.MESSAGE)
        else -> listOf(Button.CALL, Button.MESSAGE)
    }

    /** Was „Anrufen“ beim Antippen tut. */
    sealed interface CallBack {
        /** Einzelanruf zurück: nach einem verpassten Videoanruf per Video, sonst per Sprache (wie WhatsApp). */
        data class Call(val video: Boolean) : CallBack

        /** Dem noch laufenden Gruppenanruf beitreten – wie „Beitreten“ im Gruppenchat. */
        data object Join : CallBack

        /** Neuen Gruppenanruf starten – mit der Auswahl wie beim Zurückrufen im Gruppenchat. */
        data object StartGroup : CallBack

        /** Es läuft schon ein Anruf: nur der Chat, mit Hinweis. */
        data object Busy : CallBack

        /** Den Kontakt inzwischen blockiert: nur der Chat, mit Hinweis. */
        data object Blocked : CallBack

        /** Kein Mitglied der Gruppe (mehr) bzw. nur mit Pseudonym dort: nur der Chat, mit Hinweis. */
        data object NotInGroup : CallBack
    }

    /**
     * Was „Anrufen“ jetzt tut – zum Zeitpunkt des Antippens, nicht des verpassten Anrufs. [group] und [video] beschreiben den
     * verpassten Anruf; [inCall] = es läuft schon ein Anruf; [blocked] = Kontakt blockiert (nur Einzelanrufe);
     * [groupMember] = aktives Mitglied der Gruppe ohne Pseudonym; [ongoingGroupCall] = dort läuft noch ein Gruppenanruf.
     */
    fun callBack(
        group: Boolean,
        video: Boolean,
        inCall: Boolean = false,
        blocked: Boolean = false,
        groupMember: Boolean = true,
        ongoingGroupCall: Boolean = false,
    ): CallBack = when {
        inCall -> CallBack.Busy
        !group -> if (blocked) CallBack.Blocked else CallBack.Call(video)
        !groupMember -> CallBack.NotInGroup
        ongoingGroupCall -> CallBack.Join
        else -> CallBack.StartGroup
    }

    /** Was ein Knopf-Intent (ACTION_MISSED_CALL_BACK bzw. ACTION_MISSED_MESSAGE) in MainActivity bewirkt. */
    enum class Launch {
        /** Benachrichtigung samt Zusammenfassung weg, Chat öffnen und dort zurückrufen ([callBack]). */
        CALL_BACK,

        /** Benachrichtigung samt Zusammenfassung weg, nur den Chat öffnen. */
        MESSAGE,

        /** Nicht aus der eigenen Benachrichtigung: höchstens den Chat öffnen (wie ACTION_OPEN_CHAT) – nichts auslösen, nichts wegnehmen. */
        OPEN_CHAT_ONLY,
    }

    /**
     * Was ein Knopf-Intent bewirkt. MainActivity ist exportiert (Startsymbol, Links, Teilen): Jede App könnte ihr dieselbe
     * Aktion schicken. Einen Anruf löst daher nur aus, was über den nicht exportierten Alias der eigenen Benachrichtigung kommt
     * ([fromNotification]; ein PendingIntent darf ihn starten, fremde Apps nicht). [callButton] = „Anrufen“ statt „Nachricht“;
     * [fromHistory] = wieder geöffnet aus „Zuletzt verwendet“ – dann nur der Chat, kein zweiter Anruf.
     */
    fun launch(callButton: Boolean, fromNotification: Boolean, fromHistory: Boolean): Launch = when {
        !fromNotification -> Launch.OPEN_CHAT_ONLY
        callButton && !fromHistory -> Launch.CALL_BACK
        else -> Launch.MESSAGE
    }

    /**
     * Anfrage-Code des Knopfs [button] der Benachrichtigung [notificationIndex] (0 … 0xffff, siehe [Notifier.missedCallId]):
     * je Benachrichtigung und Knopf eigen – sonst überschriebe der Knopf eines anderen verpassten Anrufs (FLAG_UPDATE_CURRENT)
     * Chat und Art dieses hier.
     */
    fun requestCode(notificationIndex: Int, button: Button): Int = when (button) {
        Button.CALL -> REQUEST_CALL_BASE
        Button.MESSAGE -> REQUEST_MESSAGE_BASE
    } + (notificationIndex and 0xffff)

    private const val REQUEST_CALL_BASE = 0x6d630000 // „mc“
    private const val REQUEST_MESSAGE_BASE = 0x6d6d0000 // „mm“
}
