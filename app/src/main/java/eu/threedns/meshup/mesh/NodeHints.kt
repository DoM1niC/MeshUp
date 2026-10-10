package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.transport.RelayTransport
import java.net.InetAddress

/**
 * Mesh-Nodes eines Gegenübers („seine Nodes“): Teilt man keinen Node mit ihm, verbindet sich die App bei Bedarf als Gast mit
 * einem davon ([GuestNodes], [RelayTransport]). Die Nodes untereinander kennen sich dafür nicht – die Apps tauschen ihre aus:
 * in der Kontaktkarte (QR, NFC, Einladung), im Profil, als kleiner Hinweis an die Kontakte ([eu.threedns.meshup.mesh.protocol.Payload.Nodes])
 * und für Gruppenmitglieder im Gruppenstand.
 *
 * Adressen kommen von anderen: Es gelten nur gültige Namen bzw. IP-Adressen mit Port, ohne Doppelte, höchstens [MAX] – und
 * nichts, was auf das eigene Gerät oder nur ins eigene Netzsegment zeigt (Loopback, Link-local, Multicast).
 */
object NodeHints {
    /** Höchstens so viele Nodes nennt bzw. übernimmt die App je Gegenüber. */
    const val MAX = 3

    /** Angaben des Gegenübers selbst (Profil, Hinweis) – sie gelten vor allen anderen. */
    const val SOURCE_SELF = 3

    /** Aus einer Kontaktkarte, die man gerade gescannt bzw. geöffnet hat. */
    const val SOURCE_CARD = 2

    /** Aus dem Gruppenstand eines Admins – nur, solange nichts Besseres bekannt ist. */
    const val SOURCE_GROUP = 1

    private const val MAX_HOST = 253
    private val HOSTNAME = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.?$")
    private val IPV4 = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")
    private val IPV6 = Regex("^[0-9A-Fa-f:.]+$")

    /** Gültige Adressen in einheitlicher Schreibweise („host:port“ bzw. „[IPv6]:port“), ohne Doppelte, höchstens [MAX]. */
    fun clean(nodes: Collection<String>): List<String> = nodes.asSequence().mapNotNull { normalize(it) }.distinct().take(MAX).toList()

    /** Eine Adresse prüfen und vereinheitlichen; null = ungültig oder nicht erlaubt. */
    fun normalize(node: String): String? {
        if (node.length > MAX_HOST + 10) return null
        val (host, port) = RelayTransport.parseNode(node) ?: return null
        if (port !in 1..65535 || host.length > MAX_HOST) return null
        val literal = when {
            host.contains(':') -> if (IPV6.matches(host) && host.count { it == ':' } >= 2) host else return null
            IPV4.matches(host) -> host
            else -> null
        }
        if (literal == null) {
            if (!HOSTNAME.matches(host)) return null
            val name = host.trimEnd('.').lowercase()
            if (name == "localhost" || name.endsWith(".localhost")) return null
            return "$name:$port"
        }
        // Nur Literale auflösen (keine DNS-Anfrage) und prüfen, wohin sie zeigen.
        val address = runCatching { InetAddress.getByName(literal) }.getOrNull() ?: return null
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress) return null
        val text = address.hostAddress?.substringBefore('%') ?: return null
        return if (text.contains(':')) "[$text]:$port" else "$text:$port"
    }

    /** Die eigenen Nodes, die die App anderen nennt: nichts, wenn Mesh-Nodes aus sind. */
    fun advertised(enabled: Boolean, nodes: Collection<String>): List<String> = if (enabled) clean(nodes.sorted()) else emptyList()

    /** Für die Datenbank: kommagetrennt (Adressen enthalten kein Komma). */
    fun encode(nodes: List<String>): String = nodes.joinToString(",")

    fun decode(text: String?): List<String> = text?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /**
     * Neue Angabe [incoming] aus [source] gegen die gespeicherte ([stored] aus [storedSource]) – was danach gilt; null = die
     * gespeicherte bleibt. Das Gegenüber selbst hat immer recht (auch „keine Nodes mehr“: dann gilt die leere Liste). Eine
     * Kontaktkarte ersetzt alles bis auf eine Angabe des Gegenübers, die schon dasselbe sagt; der Gruppenstand füllt nur Lücken.
     */
    fun merge(stored: List<String>?, storedSource: Int, incoming: List<String>, source: Int): List<String>? = when (source) {
        SOURCE_SELF -> incoming.takeIf { it != stored || storedSource != SOURCE_SELF }
        SOURCE_CARD -> incoming.takeIf { it.isNotEmpty() && it != stored }
        else -> incoming.takeIf { it.isNotEmpty() && (stored == null || storedSource <= SOURCE_GROUP) && it != stored }
    }
}

/**
 * Wofür die App als Gast an fremde Mesh-Nodes geht ([RelayTransport.setGuests]): Gegenüber, die gerade gebraucht werden und mit
 * denen sie keinen eigenen Node teilt. Gebraucht wird ein Gerät
 *  - im laufenden Anruf,
 *  - im gerade offenen Chat (Online-Status, Tippen),
 *  - mit wartenden Nachrichten: [HOLD_MS] lang nach der neuesten, [WAKE_HOLD_MS] nach einem Weckruf (bis es sich melden kann)
 *    und danach alle [RETRY_EVERY_MS] für [RETRY_WINDOW_MS] – so steht keine Gastverbindung tagelang offen, nur weil
 *    jemand sein Handy aus hat.
 * Bloße Bestätigungen öffnen keinen Gast-Node, gehen aber mit, wenn dort ohnehin einer offen ist. Je Gerät gilt der erste
 * seiner Nodes, der nicht gerade ausfällt; höchstens [MAX_NODES] Gast-Nodes, Wichtigeres zuerst.
 */
object GuestNodes {
    const val MAX_NODES = 6
    const val HOLD_MS = 10 * 60_000L
    const val WAKE_HOLD_MS = 3 * 60_000L
    const val RETRY_EVERY_MS = 30 * 60_000L
    const val RETRY_WINDOW_MS = 2 * 60_000L

    /**
     * [own] = eigene Nodes (vereinheitlicht); [calls] = Gegenüber eines Anrufs; [focus] = offener Chat (Konto und Geräte);
     * [pending] = Gerät → neuester wartender Inhalt (0 = nur Bestätigungen); [woken] = Gerät → letzter Weckruf;
     * [linked] = schon direkt verbunden; [down] = Gast-Nodes, die gerade nicht erreichbar sind.
     */
    data class Inputs(
        val own: Set<String>,
        val calls: Set<String> = emptySet(),
        val focus: Set<String> = emptySet(),
        val pending: Map<String, Long> = emptyMap(),
        val woken: Map<String, Long> = emptyMap(),
        val linked: Set<String> = emptySet(),
        val down: Set<String> = emptySet(),
        val now: Long,
    )

    /** Gast-Node → Geräte, für die die App dort ist. [nodesOf] = bekannte Nodes eines Geräts (sonst seines Kontos). */
    fun plan(inputs: Inputs, nodesOf: (String) -> List<String>): Map<String, Set<String>> {
        val plan = LinkedHashMap<String, MutableSet<String>>()
        fun place(key: String, open: Boolean) {
            if (key in inputs.linked) return
            val nodes = nodesOf(key)
            if (nodes.isEmpty() || nodes.any { it in inputs.own }) return
            val node = nodes.firstOrNull { it in plan } ?: nodes.firstOrNull { it !in inputs.down } ?: nodes.first()
            val keys = plan[node]
            when {
                keys != null -> keys += key
                open && plan.size < MAX_NODES -> plan[node] = linkedSetOf(key)
            }
        }
        inputs.calls.forEach { place(it, open = true) }
        inputs.focus.forEach { place(it, open = true) }
        val content = inputs.pending.filterValues { it > 0 }.entries.sortedByDescending { it.value }
        content.forEach { (key, latest) -> if (wanted(latest, inputs.woken[key], inputs.now)) place(key, open = true) }
        // Was gerade nicht dran ist bzw. nur Bestätigungen: mit, wo ohnehin ein Gast-Node offen ist.
        inputs.pending.keys.forEach { place(it, open = false) }
        return plan
    }

    /** Wartender Inhalt seit [latest], zuletzt geweckt [woken]: jetzt als Gast hingehen? */
    fun wanted(latest: Long, woken: Long?, now: Long): Boolean {
        val age = now - latest
        if (age < HOLD_MS) return true
        if (woken != null && now - woken < WAKE_HOLD_MS) return true
        return age % RETRY_EVERY_MS < RETRY_WINDOW_MS
    }
}
