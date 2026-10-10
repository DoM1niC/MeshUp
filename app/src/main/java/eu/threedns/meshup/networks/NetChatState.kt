package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.NetLoginEntity

/**
 * Chat-Zustand aus dem Netz (Bridge-Link 1.6) als reine Regeln – ohne Datenbank, damit testbar. Siehe [Networks]: „im Netz
 * als ungelesen markiert“, Favoriten des Netzes und der Login eines Chats bei mehreren eigenen Logins.
 */
object NetChatState {

    /**
     * MeshUp-Favorit eines Netz-Chats nach einem NetChat: [current] ist der Favorit in MeshUp, [lastNet] der zuletzt gemeldete
     * Stand im Netz, [net] der neue (null = die Bridge kennt die Favoriten nicht). Nur eine Änderung im Netz ändert den
     * Favoriten in MeshUp – ein Favorit, der nur hier gesetzt ist (oder den das Netz nicht übernehmen konnte), bleibt.
     */
    fun favorite(current: Boolean, lastNet: Boolean, net: Boolean?): Boolean = if (net != null && net != lastNet) net else current

    /**
     * Ist der Chat als ungelesen markiert (wie „Als ungelesen markieren“, [eu.threedns.meshup.data.db.ConversationDao.markUnread])?
     * Dann zählt der Zähler ([unreadCount]) mehr als die ungelesenen Nachrichten ([unreadMessages]) – die Markierung setzt
     * ihn auf 1, Neues zählt dazu.
     */
    fun hasMarker(unreadCount: Int, unreadMessages: Int): Boolean = unreadCount > unreadMessages

    /** So viele Ziffern zeigt [loginLabel] – genug, um zwei eigene Nummern auseinanderzuhalten. */
    const val LABEL_DIGITS = 4

    /** Vor den Ziffern: Auslassung und Wortverbinder (U+2060), damit „…2414“ nicht nach dem „…“ umbricht. */
    const val LABEL_PREFIX = "…\u2060"

    /**
     * Kurzname eines Logins, wenn es im selben Netz derselben Bridge mehrere gibt ([logins]), etwa für „In WhatsApp
     * gepostet · …2414“: die letzten Ziffern der Nummer (Kennung, sonst Login-ID wie bei WhatsApp), ohne Ziffern der Name im
     * Netz. null, wenn es nur einen Login gibt – dann braucht es keine Unterscheidung – bzw. der Login unbekannt ist.
     */
    fun loginLabel(loginId: String?, network: String?, logins: List<NetLoginEntity>): String? {
        if (loginId.isNullOrBlank()) return null
        val same = logins.filter { network == null || it.network == network }
        if (same.size < 2) return null
        val login = same.firstOrNull { it.loginId == loginId }
        val digits = listOfNotNull(login?.remoteProfile, loginId, login?.remoteName)
            .map { s -> s.filter { it.isDigit() } }
            .firstOrNull { it.length >= LABEL_DIGITS }
        if (digits != null) return LABEL_PREFIX + digits.takeLast(LABEL_DIGITS)
        return login?.remoteName?.takeIf { it.isNotBlank() } ?: loginId
    }

    /**
     * Ändert ein NetChat die Zeilen eines Chats (Mitglieder, Gebannte)? Verglichen je Schlüssel [key], Reihenfolge egal; bei
     * doppelten Schlüsseln zählt wie beim Upsert der letzte. Unverändert wird nichts geschrieben – jeder Schreibvorgang ließe
     * Chatliste und offenen Chat neu abfragen.
     */
    fun <T, K> rowsChanged(old: List<T>, new: List<T>, key: (T) -> K): Boolean = old.associateBy(key) != new.associateBy(key)
}
