package eu.threedns.meshup.networks

/**
 * Zustände von Logins und Bridges verständlich machen (Plan „MeshUp-Bridges“ §5.7) – ohne Android, damit es sich testen
 * lässt. Die Bridge meldet die Zustände von bridgev2 (CONNECTED, TRANSIENT_DISCONNECT, BAD_CREDENTIALS, …) samt Fehlercode
 * des Netzes (bei WhatsApp etwa wa-phone-offline, wa-temporary-ban, wa-client-outdated); die App fasst sie zu wenigen
 * Fällen zusammen.
 */
object NetStatus {
    /** Ab so langer Funkstille des Handys warnt die Bridge (mautrix-whatsapp: PhoneDisconnectWarningTime, 12 Tage). */
    const val PHONE_OFFLINE_WARNING_MS = 12 * 24 * 3600_000L

    /** So alt darf die Netzbibliothek einer Bridge höchstens sein, bevor die App „veraltet“ meldet (Releases monatlich). */
    const val OUTDATED_AFTER_MS = 45 * 24 * 3600_000L

    enum class Kind {
        CONNECTED,
        CONNECTING,

        /** Verbindung zum Netz kurz unterbrochen – die Bridge versucht es weiter. */
        INTERRUPTED,

        /** Das Handy mit dem Netz-Konto war lange nicht online; nach 14 Tagen meldet das Netz das verknüpfte Gerät ab. */
        PHONE_OFFLINE,

        /** Abgemeldet (im Netz entfernt oder Anmeldung ungültig) – neu verbinden. */
        LOGGED_OUT,

        /** Vom Netz (vorübergehend) gesperrt. */
        BANNED,

        /** Die Bridge ist zu alt für das Netz – Update auf dem Server nötig. */
        OUTDATED,
        ERROR,
    }

    data class Login(val kind: Kind, val offlineDays: Int = 0)

    /** Zustand eines Logins; [phoneLastSeen] = geschätzt zuletzt gesehen (siehe [phoneLastSeenFor]), [now] = jetzt. */
    fun of(state: String, error: String?, phoneLastSeen: Long, now: Long): Login {
        val e = error.orEmpty().lowercase()
        return when {
            e.contains("ban") -> Login(Kind.BANNED)
            e.contains("outdated") -> Login(Kind.OUTDATED)
            e.endsWith("phone-offline") -> Login(Kind.PHONE_OFFLINE, offlineDays(phoneLastSeen, now))
            else -> when (state.uppercase()) {
                "CONNECTED", "BACKFILLING" -> Login(Kind.CONNECTED)
                "CONNECTING", "STARTING", "RUNNING" -> Login(Kind.CONNECTING)
                "TRANSIENT_DISCONNECT", "BRIDGE_UNREACHABLE" -> Login(Kind.INTERRUPTED)
                "BAD_CREDENTIALS", "LOGGED_OUT", "DELETED" -> Login(Kind.LOGGED_OUT)
                else -> Login(Kind.ERROR)
            }
        }
    }

    /** Ganze Tage seit [phoneLastSeen], mindestens die Warnschwelle (12). */
    fun offlineDays(phoneLastSeen: Long, now: Long): Int {
        val min = (PHONE_OFFLINE_WARNING_MS / 86_400_000L).toInt()
        if (phoneLastSeen <= 0) return min
        return ((now - phoneLastSeen) / 86_400_000L).toInt().coerceAtLeast(min)
    }

    /**
     * Wann das Handy zuletzt online war, geschätzt: Die Bridge meldet „Handy offline“ erst nach 12 Tagen, ohne Zeitpunkt.
     * Kam die Meldung schon früher an, bleibt der frühere Wert ([previous]); sonst Meldezeit minus 12 Tage. Ohne Meldung 0.
     */
    fun phoneLastSeenFor(error: String?, at: Long, previous: Long): Long = when {
        !error.orEmpty().lowercase().endsWith("phone-offline") -> 0
        previous > 0 -> previous
        else -> at - PHONE_OFFLINE_WARNING_MS
    }

    /**
     * Ist die Bridge veraltet? Maßgeblich ist das Datum der Netzbibliothek (z. B. go.mau.fi/mautrix-whatsapp): aus einer
     * Pseudo-Version („v0.2609.1-0.20260930163414-…“) bzw. aus der Release-Version („v0.2609.0“ = 16. September 2026).
     * Unbekannte Versionen gelten nicht als veraltet.
     */
    fun outdated(upstream: Map<String, String>, now: Long): Boolean {
        val dates = upstream.filterKeys { it.startsWith("go.mau.fi/mautrix-") }.values.mapNotNull { releaseDate(it) }
        return dates.isNotEmpty() && now - dates.max() > OUTDATED_AFTER_MS
    }

    private val PSEUDO = Regex("""-0\.(\d{4})(\d{2})(\d{2})\d{6}-""")
    private val RELEASE = Regex("""^v0\.(\d{2})(\d{2})\.\d+""")

    /** Datum einer Go-Modulversion in ms (UTC) oder null. */
    fun releaseDate(version: String): Long? {
        PSEUDO.find(version)?.let { m ->
            val (y, mo, d) = m.destructured
            return utc(y.toInt(), mo.toInt(), d.toInt())
        }
        RELEASE.find(version)?.let { m ->
            val (yy, mo) = m.destructured
            return utc(2000 + yy.toInt(), mo.toInt(), 16)
        }
        return null
    }

    private fun utc(year: Int, month: Int, day: Int): Long? = runCatching {
        java.time.LocalDate.of(year, month, day).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    }.getOrNull()
}
