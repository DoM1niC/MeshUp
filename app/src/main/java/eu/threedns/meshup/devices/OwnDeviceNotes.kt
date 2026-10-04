package eu.threedns.meshup.devices

import eu.threedns.meshup.data.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Lokale Angaben zu einem eigenen Gerät: gemeldeter Name, selbst vergebener Name, zuletzt verbunden. */
@Serializable
data class OwnDeviceNote(
    val key: String,
    /** Wie das Gerät sich beim Koppeln nannte (z. B. „Pixel 8“). */
    val name: String = "",
    /** Hier umbenannt – hat Vorrang, gilt nur auf diesem Gerät. */
    val customName: String? = null,
    /** Zuletzt mit diesem Gerät verbunden (ms seit 1970), 0 = nie. */
    val lastSeen: Long = 0,
    /**
     * Mehrgeräte Phase 5b: Zeitpunkt des Schnappschusses, mit dem dieses Gerät gekoppelt wurde (OFFER.at, Uhr des
     * Hauptgeräts) – auf dem Hauptgerät für das neue Gerät, auf dem neuen für das Hauptgerät. Was danach geschah, kommt nach;
     * der erste Lückenfüller mit dem Gerät läuft ohne Wartezeit. 0 = unbekannt (gekoppelt vor Phase 5b).
     */
    val pairedSince: Long = 0,
    /** Phase 5b: Kopplung abgeschlossen (eigene Uhr); 0 = unbekannt. */
    val pairedAt: Long = 0,
    /** Phase 5b: zuletzt eine vollständige Runde des Lückenfüllers mit diesem Gerät begonnen (eigene Uhr); 0 = nie. */
    val gapAt: Long = 0,
    /** Phase 5b: zuletzt eine Runde nur mit Text (über den Mesh-Node) begonnen; 0 = nie. */
    val gapTextAt: Long = 0,
) {
    val displayName: String get() = customName?.takeIf { it.isNotBlank() } ?: name
}

/**
 * Namen und „zuletzt aktiv“ der eigenen Geräte (Mehrgeräte). Die Geräteliste selbst nennt keine Namen (Risiko R6:
 * Kontakte sollen nur die Zahl der Geräte sehen) – deshalb hier, als JSON in den Einstellungen. Beim Koppeln bekommt
 * das neue Gerät die Namen vom Hauptgerät mit.
 */
class OwnDeviceNotes(private val settings: SettingsRepository) {
    private val serializer = ListSerializer(OwnDeviceNote.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    val notes: Flow<Map<String, OwnDeviceNote>> = settings.ownDevicesJson.map { decode(it) }

    fun current(): Map<String, OwnDeviceNote> = decode(settings.ownDevicesJson.value)

    /** Namen dieser Geräte – für die Kopplungsdatei. */
    fun names(): Map<String, String> = current().mapValues { it.value.displayName }.filterValues { it.isNotBlank() }

    /** Gemeldeter Name (beim Koppeln). */
    suspend fun setName(key: String, name: String) = update(key) { it.copy(name = PairCode.clean(name)) }

    /** Lokal umbenennen; leer = wieder den gemeldeten Namen zeigen. */
    suspend fun rename(key: String, name: String) = update(key) { it.copy(customName = PairCode.clean(name).ifBlank { null }) }

    /** Verbunden: „zuletzt aktiv“ = [time] (höchstens einmal je Minute gespeichert). */
    suspend fun touch(key: String, time: Long) {
        val note = current()[key]
        if (note != null && time - note.lastSeen < TOUCH_INTERVAL_MS) return
        update(key) { it.copy(lastSeen = maxOf(it.lastSeen, time)) }
    }

    /** Phase 5b: mit diesem Gerät gekoppelt – Schnappschuss [since] (Uhr des Hauptgeräts), abgeschlossen [at] (eigene Uhr). */
    suspend fun setPaired(key: String, since: Long, at: Long) = update(key) { it.copy(pairedSince = since, pairedAt = at) }

    /** Phase 5b: Runde des Lückenfüllers mit [key] begonnen – [text] = nur Text (über den Mesh-Node). */
    suspend fun setGap(key: String, at: Long, text: Boolean) = update(key) { if (text) it.copy(gapTextAt = at) else it.copy(gapAt = at) }

    /** Namen vom Hauptgerät (Koppeln): ergänzen, ohne eigene Umbenennungen zu überschreiben. */
    suspend fun merge(names: Map<String, String>) {
        if (names.isEmpty()) return
        settings.updateOwnDevicesJson { text ->
            val map = decode(text).toMutableMap()
            names.forEach { (key, name) -> map[key] = (map[key] ?: OwnDeviceNote(key)).copy(name = PairCode.clean(name)) }
            encode(map)
        }
    }

    /** Entferntes Gerät vergessen. */
    suspend fun forget(key: String) = settings.updateOwnDevicesJson { text -> encode(decode(text) - key) }

    /** Alle Angaben auf einmal umschreiben (Phase 8: nach einer Übertragung gehören Schlüssel zu anderen Handys). */
    suspend fun transform(block: (Map<String, OwnDeviceNote>) -> Map<String, OwnDeviceNote>) =
        settings.updateOwnDevicesJson { text -> encode(block(decode(text))) }

    private suspend fun update(key: String, block: (OwnDeviceNote) -> OwnDeviceNote) {
        settings.updateOwnDevicesJson { text ->
            val map = decode(text).toMutableMap()
            map[key] = block(map[key] ?: OwnDeviceNote(key))
            encode(map)
        }
    }

    private fun encode(map: Map<String, OwnDeviceNote>): String = json.encodeToString(serializer, map.values.toList())

    private fun decode(text: String?): Map<String, OwnDeviceNote> =
        text?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty().associateBy { it.key }

    private companion object {
        const val TOUCH_INTERVAL_MS = 60_000L
    }
}
