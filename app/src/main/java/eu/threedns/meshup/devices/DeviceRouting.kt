package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.DeviceEntity
import eu.threedns.meshup.data.db.PushTarget
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Mehrgeräte Phase 3: Entscheidungen ohne Android – an welches Gerät etwas geht, was die Brücke über das Hauptgerät
 * weiterreicht, was ein Umschlag über die Fähigkeiten des Absenders verrät, wen man weckt und wen man am Mesh-Node
 * beobachtet.
 *
 * **Zustellung je Gerät** macht schon [DeliveryTargets] (Phase 1). **Zweitgerät → ältere Gegenüber:** Wer die
 * Absender-Hülle „mdd“ nicht versteht, verwirft sie still – ein Zweitgerät schickt solchen Konten nichts direkt, sondern
 * über sein Hauptgerät, das als Konto neu versiegelt ([viaPrimary]). **Ältere Gegenüber → Konto:** Was ohne
 * Mehrgeräte-Hülle oder mit veralteter Liste kommt, hat nur das Hauptgerät – es reicht es weiter ([needsBridge]).
 */
object DeviceRouting {
    /** Kürzeste Lebensdauer weitergereichter Umschläge. */
    const val MIN_BRIDGE_TTL_MS = 3600_000L

    /** Versteht ein Konto mit diesen Fähigkeiten die Absender-Hülle eines Zweitgeräts? */
    fun understandsFromDevice(features: Int): Boolean = features and Hello.FEATURE_MULTI_DEVICE != 0

    /**
     * Zweitgerät: an Konto [features]/[devices] über das Hauptgerät statt direkt? Direkt nur an Konten, von denen
     * bekannt ist, dass sie „mdd“ verstehen (Hello, Hüllen, Hauptgerät) – oder die selbst mehrere Geräte haben: Koppeln
     * gibt es erst ab Phase 2, die die Hülle versteht. Unbekannt heißt: über das Hauptgerät, lieber langsamer als still
     * verworfen.
     */
    fun viaPrimary(features: Int, devices: Int): Boolean = !understandsFromDevice(features) && devices <= 1

    /**
     * Hauptgerät: Reicht es diesen Inhalt (wie er ankam, mit Hülle) an die übrigen eigenen Geräte weiter? Ja ohne
     * Mehrgeräte-Hülle (ältere Version, Liste unbekannt) und mit einer Hülle für eine ältere Version der eigenen Liste
     * ([ownVersion]) – dann fehlen Geräte, die erst später dazukamen. Die anderen haben ihren eigenen Umschlag; doppelt
     * Ankommendes verarbeiten alle Geräte ohnehin nur einmal.
     */
    fun needsBridge(decoded: Payload, ownVersion: Long): Boolean = when (decoded) {
        is Payload.MultiDevice -> decoded.listVersion < ownVersion
        is Payload.FromDevice -> decoded.listVersion < ownVersion
        else -> !ownOnly(decoded)
    }

    /**
     * Gilt nur zwischen den eigenen Geräten (Abgleich, Brücke und die Abgleich-Ereignisse in [Payload.Own]; Phase 7 auch
     * der Abgleich eines Pseudonyms, der nur an dessen Zustellschlüssel gilt) – von Kontakten verworfen, nie weitergereicht.
     */
    fun ownOnly(content: Payload): Boolean = when (content) {
        is Payload.Own, is Payload.Bridged, is Payload.DeleteForMe, is Payload.OwnReceipt,
        is Payload.OwnContact, is Payload.OwnChat, is Payload.OwnSettings, is Payload.OwnCall, is Payload.OwnCallDelete, is Payload.OwnNetStory, is Payload.OwnReceipts,
        is Payload.OwnStickers, is Payload.OwnGroup, is Payload.OwnBroadcast, is Payload.OwnChatList, is Payload.PseudonymSync -> true
        else -> false
    }

    /**
     * Ausgepackter Inhalt, den die Brücke weitergibt. Nicht: Hüllen und alles, was nur zwischen eigenen Geräten gilt. Seit
     * Phase 7 auch Beitrittsanfragen – sie erscheinen auf allen Geräten des Admins; entschieden wird trotzdem genau einmal:
     * Was über die Brücke kommt, entscheidet das Hauptgerät, das es ja selbst hat (devices.GroupSync.joinAction).
     */
    fun bridgeable(content: Payload): Boolean = when (content) {
        is Payload.DeviceLeave, is Payload.MultiDevice, is Payload.FromDevice -> false
        else -> !ownOnly(content)
    }

    /**
     * Was das Hauptgerät im Auftrag eines Zweitgeräts an ältere Gegenüber weiterreicht: alles außer Geräteliste (die
     * verteilt es selbst), Hüllen und Abgleich. Ein Profil (etwa die Vorstellung nach dem Hinzufügen) ersetzt es durch
     * sein eigenes – im Profil eines Zweitgeräts stünde eine Push-Adresse, die nicht das Hauptgerät weckt.
     */
    fun relayable(content: Payload): Boolean = when (content) {
        is Payload.DeviceList, is Payload.DeviceLeave, is Payload.MultiDevice, is Payload.FromDevice -> false
        else -> !ownOnly(content)
    }

    /** Fähigkeiten, die ein ankommender Umschlag über sein Absender-Gerät verrät (0 = nichts). */
    fun featuresOf(decoded: Payload): Int = when (decoded) {
        is Payload.MultiDevice -> decoded.features or Hello.FEATURE_DEVICE_LISTS
        // Die Absender-Hülle schicken nur Zweitgeräte ab Phase 2 – die verstehen sie auch.
        is Payload.FromDevice -> decoded.features or Hello.FEATURE_DEVICE_LISTS or Hello.FEATURE_MULTI_DEVICE
        else -> 0
    }

    /**
     * Gespeicherte Fähigkeiten eines Kontos nach neuer Kenntnis [learned]: Das Hello des Hauptgeräts ([primaryHello])
     * gilt so, wie es ist (auch nach einem Wechsel auf eine ältere Version); alles andere kommt nur dazu.
     */
    fun mergeFeatures(stored: Int, learned: Int, primaryHello: Boolean): Int = if (primaryHello) learned else stored or learned

    /** Lebensdauer eines weitergereichten Umschlags: so lange wie das Original noch gilt, wenigstens eine Stunde. */
    fun bridgeTtl(expiresAt: Long, now: Long, max: Long): Long = (expiresAt - now).coerceIn(MIN_BRIDGE_TTL_MS, max)

    /**
     * Wen dieses Gerät am Mesh-Node beobachtet: die Konten ([accounts], Kontakte und Einzelchats), alle Geräte dieser
     * Konten und die anderen eigenen Geräte – damit Zweitgeräte über den Node erreichbar sind. Ohne dieses Gerät und
     * ohne Pseudonyme. Ohne Mehrgeräte genau die Konten wie bisher.
     */
    fun watchKeys(
        accounts: Set<String>,
        devices: List<DeviceEntity>,
        myAccount: String,
        myDevice: String,
        pseudonym: (String) -> Boolean,
    ): Set<String> {
        val keys = LinkedHashSet<String>()
        accounts.filterTo(keys) { it != myAccount }
        devices.filter { it.accountKey in accounts || it.accountKey == myAccount }.mapTo(keys) { it.deviceKey }
        keys.remove(myDevice)
        keys.removeAll { pseudonym(it) }
        return keys
    }

    /** Weckbare Geräte: Geräteschlüssel → Push-Adresse (eine Zeile je Gerät; doppelt eingetragen gilt die erste). */
    fun wakeTargets(rows: List<PushTarget>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        rows.forEach { map.putIfAbsent(it.key, it.pushEndpoint) }
        return map
    }

    /**
     * Was ein Inhalt in einem Chat an Umschlägen braucht: [direct] = Empfänger mit eigenen Umschlägen (je Gerät, siehe
     * [DeliveryTargets]); [relay] = über das Hauptgerät erreichte Empfänger, je Umschlag ans Hauptgerät eine Gruppe; ist
     * es ein Chat, gleicht der erste davon zugleich ab ([mirrorWithRelay]); [ownDevices] = eigene Geräte mit eigenem
     * Abgleich-Umschlag.
     */
    data class ChatPlan(
        val direct: List<String>,
        val relay: List<List<String>>,
        val mirrorWithRelay: Boolean,
        val ownDevices: List<String>,
    )

    /**
     * Plan für [recipients] eines Chats ([chat]; null = kein Abgleich), von denen [relayed] nur das Hauptgerät [primary]
     * erreicht, mit den anderen eigenen Geräten [ownDevices]. Das Hauptgerät bekommt den Inhalt nur einmal: Geht schon ein
     * Umschlag zum Weiterreichen dorthin, gleicht dieser zugleich ab. [mirror] = abgleichen, auch ohne Chat (Status, Phase 4).
     */
    fun chatPlan(
        recipients: List<String>,
        relayed: Set<String>,
        chat: String?,
        ownDevices: List<String>,
        primary: String?,
        maxRelay: Int,
        mirror: Boolean = chat != null,
    ): ChatPlan {
        val relay = recipients.filter { it in relayed }.distinct().chunked(maxRelay)
        val mirrorWithRelay = mirror && relay.isNotEmpty()
        val own = if (!mirror) emptyList() else ownDevices.filter { !(mirrorWithRelay && it == primary) }
        return ChatPlan(recipients.filter { it !in relayed }.distinct(), relay, mirrorWithRelay, own)
    }
}

/**
 * Häkchen einer ausgehenden Nachricht aus dem Stand je Empfänger (Konto). Mit mehreren Geräten beim Empfänger hat jedes
 * seinen eigenen Umschlag; jeder bringt den Empfänger weiter (ReceiptDao: markSentByDevice, markDeliveredByDevice): ✓ = an
 * irgendein Gerät übergeben, ✓✓ = ein Gerät hat geöffnet, blau = auf einem Gerät gelesen – und das für alle Empfänger.
 */
object ReceiptStatus {
    /** Stand eines Empfängers: [sent], [delivered], [read] – null = noch nicht. */
    data class Row(val sent: Long?, val delivered: Long?, val read: Long?)

    /** Zusammengefasster Stand (MessageStatus); null ohne Empfänger. */
    fun of(rows: List<Row>): Int? = when {
        rows.isEmpty() -> null
        rows.all { it.read != null } -> eu.threedns.meshup.data.db.MessageStatus.READ
        rows.all { it.delivered != null } -> eu.threedns.meshup.data.db.MessageStatus.DELIVERED
        rows.all { it.sent != null } -> eu.threedns.meshup.data.db.MessageStatus.SENT
        else -> eu.threedns.meshup.data.db.MessageStatus.PENDING
    }

    /** Neuer Stand der Nachricht: nie zurückstufen; ein Fehlschlag bleibt, bis wieder etwas unterwegs ist. */
    fun next(current: Int, computed: Int): Int = when {
        current == eu.threedns.meshup.data.db.MessageStatus.FAILED ->
            if (computed >= eu.threedns.meshup.data.db.MessageStatus.SENT) computed else current
        computed > current -> computed
        else -> current
    }
}

/**
 * Logische Uhr für „letzte Änderung gewinnt“ (Design „Abgleich der Geräte“): Eine Änderung an etwas, das zuletzt den
 * Zeitstempel [previous] trug, bekommt nie einen früheren – auch wenn die Uhr dieses Geräts nachgeht. Die eigenen Geräte
 * erfahren die Zeitstempel der anderen über den Abgleich; so gewinnt die zuletzt gemachte Änderung auf allen Geräten und
 * bei allen Empfängern, die wie bisher nach dem Zeitstempel ordnen.
 */
object LogicalClock {
    fun next(now: Long, previous: Long?): Long = if (previous == null) now else maxOf(now, previous + 1)

    /** Gilt eine Änderung mit Zeitstempel [incoming] gegenüber der gespeicherten ([stored], null = keine)? Gleich alt = schon bekannt. */
    fun wins(incoming: Long, stored: Long?): Boolean = stored == null || incoming > stored
}
