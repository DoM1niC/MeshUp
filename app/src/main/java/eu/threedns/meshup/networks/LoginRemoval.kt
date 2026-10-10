package eu.threedns.meshup.networks

/**
 * „Konto entfernen“ (Networks.removeLogin): Welche Zustände einer Bridge legen einen Login nicht (wieder) an? Ohne Android,
 * damit es sich testen lässt.
 */
internal object LoginRemoval {
    /** So lange nach dem Entfernen gelten Zustände dieses Logins als Nachzügler des Abmeldens. */
    const val QUIET_MS = 120_000L

    /** Zustände eines bei der Bridge gelöschten Logins (bridgev2 Delete). */
    private val GONE = setOf("LOGGED_OUT", "DELETED")

    /**
     * Zustand [state] eines Logins verwerfen? Ja, kurz nach dem Entfernen ([removedAt]) – danach kommt eine neue Anmeldung
     * desselben Kontos (bei WhatsApp dieselbe ID) wieder an –, und für einen hier unbekannten Login, der nur noch
     * „abgemeldet“ meldet: Den gibt es bei der Bridge nicht mehr.
     */
    fun ignore(known: Boolean, state: String, removedAt: Long?, now: Long): Boolean =
        (removedAt != null && now - removedAt < QUIET_MS) || (!known && state in GONE)
}
