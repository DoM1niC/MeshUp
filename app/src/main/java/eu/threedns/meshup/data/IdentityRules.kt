package eu.threedns.meshup.data

/**
 * Regeln für das Laden der eigenen Identität (identity.bin bzw. device.bin) – reine Logik, in Unit-Tests geprüft.
 *
 * Eine vorhandene Identität wird nie still ersetzt: Scheitert das Lesen (der Android Keystore antwortet nach einem
 * Update oder unter Last gelegentlich nicht), wird nach kurzen Pausen erneut versucht. Scheitert es dauerhaft, startet die
 * App nicht mit einem neuen Schlüssel – alle Kontakte hingen sonst am alten –, sondern zeigt einen Fehler mit „Erneut
 * versuchen“ (IdentityErrorActivity). Neu erzeugt wird nur, wenn es wirklich keine Identitätsdatei gibt.
 */
object IdentityRules {
    /** So oft wird gelesen, bevor es als dauerhaft gescheitert gilt. */
    const val ATTEMPTS = 3

    /** Pausen vor dem 2. und 3. Versuch (ms) – zusammen kurz genug für den Start im Hauptthread. */
    private val PAUSES_MS = longArrayOf(200, 600)

    enum class Next {
        /** Keine Identitätsdatei: neu erzeugen (erster Start). */
        CREATE,

        /** Lesen (erster Versuch oder nach einer Pause erneut, siehe [pauseBefore]). */
        READ,

        /** Dauerhaft gescheitert: Fehler zeigen, nichts ersetzen. */
        FAIL,
    }

    /**
     * [exists]: identity.bin oder device.bin liegt da; [failures]: so viele Versuche (Lesen bzw. Anlegen) sind schon
     * gescheitert. Eine vorhandene Datei wird nur gelesen, nie durch eine neue Identität ersetzt.
     */
    fun next(exists: Boolean, failures: Int): Next = when {
        failures >= ATTEMPTS -> Next.FAIL
        !exists -> Next.CREATE
        else -> Next.READ
    }

    /** Pause vor dem Versuch nach [failures] Fehlschlägen (0 = sofort). */
    fun pauseBefore(failures: Int): Long = if (failures <= 0) 0 else PAUSES_MS[minOf(failures, PAUSES_MS.size) - 1]

    /**
     * Unverschlüsselt speichern? Nur, wenn das Gerät gar keinen Android Keystore hat ([keystoreAvailable] = false) – dann
     * bewusst, wie seit jeher (Format 0). Hat es einen, der gerade nicht antwortet, wird nie im Klartext gespeichert.
     */
    fun storePlain(keystoreAvailable: Boolean): Boolean = !keystoreAvailable
}

/** Die eigene Identität liegt vor, lässt sich aber (dauerhaft) nicht lesen – die App startet dann nicht. */
class IdentityUnavailableException(message: String, cause: Throwable?) : Exception(message, cause)
