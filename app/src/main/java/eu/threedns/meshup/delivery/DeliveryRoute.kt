package eu.threedns.meshup.delivery

import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.mesh.TransportKind

/*
 * Zustellweg für die Nachrichteninfo: auf welche Art eine Nachricht ankam – über WLAN, Bluetooth, einen Mesh-Node
 * oder über andere Geräte weitergereicht. Zwei Quellen:
 *
 *  - Absender: Die Engine weiß, ob sie einen Umschlag direkt an ein Gerät des Empfängers übergeben hat (und über
 *    welche Verbindung) oder nur anderen Geräten zum Weiterreichen mitgegeben (receipts.sentPath).
 *  - Empfänger: Kam ein Umschlag nicht direkt vom Gerät des Absenders, meldet er per Payload.Route zurück, über welche
 *    Verbindung die letzte Strecke lief und wie viele Weiterreichungen der Umschlag im Kopf trägt. Der Absender zieht
 *    den zufälligen Startwert seines Umschlags ab (receipts.startHops) und hat so die Zahl der Stationen
 *    (receipts.routeVia, routeStations). Kam er direkt, weiß der Absender das selbst – dann geht nichts zurück.
 *
 * Liegt die Angabe des Empfängers vor, gilt sie; sonst die eigene. Ältere Gegenüber melden nichts: dann bleibt es bei
 * dem, was der Absender selbst weiß, und ohne beides zeigt die Nachrichteninfo nichts.
 *
 * Postfach (mesh.Mailbox): Konnte der Absender nicht zustellen, legt er den Umschlag im Postfach des Mesh-Nodes ab, an dem
 * der Empfänger hängt (receipts.sentPath = [DeliveryPath.MAILBOX], dazu ✓). Holt der Empfänger ihn dort ab, meldet er das
 * wie einen weitergereichten Umschlag (routeVia = [DeliveryPath.MAILBOX]); kam die Nachricht doch noch direkt an, gilt der
 * direkte Weg.
 */

/** Wege als Zahl (Datenbank, Payload.Route, Computer). */
object DeliveryPath {
    const val UNKNOWN = 0
    const val WIFI = 1
    const val BLUETOOTH = 2
    const val MESH_NODE = 3

    /** Feste Adresse (host:port) – WLAN, Hotspot, VPN oder Internet; die App weiß es nicht. */
    const val ADDRESS = 4

    /** Im Postfach eines Mesh-Nodes abgelegt (Absender) bzw. von dort abgeholt (Meldung des Empfängers). */
    const val MAILBOX = 5

    /** Absenderseite: nur an andere Geräte zum Weiterreichen übergeben, nie direkt an den Empfänger. */
    const val RELAYED = 9

    fun of(kind: TransportKind): Int = when (kind) {
        TransportKind.LAN -> WIFI
        TransportKind.BLUETOOTH -> BLUETOOTH
        TransportKind.RELAY -> MESH_NODE
        TransportKind.DIRECT -> ADDRESS
    }

    /** Eine Verbindungsart (WLAN, Bluetooth, Mesh-Node, feste Adresse)? */
    fun isTransport(path: Int): Boolean = path in WIFI..ADDRESS

    /** Name für den Computer (DesktopApi). */
    fun key(path: Int): String? = when (path) {
        WIFI -> "wifi"
        BLUETOOTH -> "bluetooth"
        MESH_NODE -> "node"
        ADDRESS -> "address"
        MAILBOX -> "mailbox"
        RELAYED -> "relayed"
        else -> null
    }
}

/** Wie eine Nachricht beim Empfänger ankam. */
sealed interface DeliveryRoute {
    /** Direkt an ein Gerät des Empfängers übergeben, über [path] ([DeliveryPath.isTransport]). */
    data class Direct(val path: Int) : DeliveryRoute

    /**
     * Über andere Geräte weitergereicht. [stations] = Zahl der Geräte dazwischen, falls bekannt; [lastPath] = Weg der
     * letzten Strecke beim Empfänger ([DeliveryPath.UNKNOWN], wenn nur der Absender etwas weiß).
     */
    data class Relayed(val stations: Int? = null, val lastPath: Int = DeliveryPath.UNKNOWN) : DeliveryRoute

    /** Im Postfach des Mesh-Nodes abgelegt, an dem der Empfänger hängt (und von dort abgeholt). */
    data object Mailbox : DeliveryRoute

    companion object {
        /**
         * Aus dem Empfangsstand eines Empfängers: [routeVia]/[routeStations] meldet der Empfänger (nur, wenn der Umschlag
         * nicht direkt vom Absender kam), [sentPath] weiß der Absender selbst. null = nichts bekannt (ältere Nachrichten).
         */
        fun of(sentPath: Int, routeVia: Int, routeStations: Int): DeliveryRoute? = when {
            routeVia == DeliveryPath.MAILBOX -> Mailbox
            DeliveryPath.isTransport(routeVia) -> Relayed(routeStations.takeIf { it > 0 }, routeVia)
            DeliveryPath.isTransport(sentPath) -> Direct(sentPath)
            sentPath == DeliveryPath.MAILBOX -> Mailbox
            sentPath == DeliveryPath.RELAYED -> Relayed()
            else -> null
        }

        /**
         * Stationen aus der Meldung des Empfängers: Weiterreichungen im Kopf ([reportedHops]) minus Startwert des
         * Absenders ([startHops], zufällig 0 bis 3, damit ein Umschlag mit 0 nicht seinen Verfasser verrät); -1 = unbekannt.
         */
        fun stations(reportedHops: Int, startHops: Int): Int =
            if (reportedHops < 0 || startHops < 0 || reportedHops < startHops) -1 else reportedHops - startHops
    }
}

/** Texte zum Zustellweg – über [TextSource], damit Unit-Tests beide Sprachen prüfen. */
object RouteTexts {
    /** „über WLAN“, „über Bluetooth“, „über Mesh-Node (Internet)“, „über feste Adresse“; null bei unbekanntem Weg. */
    fun via(path: Int, texts: TextSource = AppTexts): String? = when (path) {
        DeliveryPath.WIFI -> texts.get(R.string.delivery_route_wifi)
        DeliveryPath.BLUETOOTH -> texts.get(R.string.delivery_route_bluetooth)
        DeliveryPath.MESH_NODE -> texts.get(R.string.delivery_route_node)
        DeliveryPath.ADDRESS -> texts.get(R.string.delivery_route_address)
        else -> null
    }

    /** „über WLAN“ bzw. „über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth“ bzw. „im Postfach …“. */
    fun route(route: DeliveryRoute, texts: TextSource = AppTexts): String = when (route) {
        DeliveryRoute.Mailbox -> texts.get(R.string.delivery_route_mailbox)
        is DeliveryRoute.Direct -> via(route.path, texts) ?: texts.get(R.string.delivery_route_relayed)
        is DeliveryRoute.Relayed -> {
            val relayed = route.stations?.let { texts.plural(R.plurals.delivery_route_relayed_stations, it, it) }
                ?: texts.get(R.string.delivery_route_relayed)
            via(route.lastPath, texts)?.let { texts.get(R.string.delivery_route_last, relayed, it) } ?: relayed
        }
    }
}
