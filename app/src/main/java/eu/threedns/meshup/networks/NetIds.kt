package eu.threedns.meshup.networks

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex

/**
 * IDs für Netze über eine Bridge (Plan „MeshUp-Bridges“ §4.5, §5.4, §7.5) – ohne Android, damit es sich testen lässt.
 *
 * Kontakte und Chats in einem anderen Netz haben keinen Schlüssel. Sie leben im eigenen Namensraum `x:` und sehen nie
 * aus wie ein X25519-Schlüssel (64 Hex-Zeichen):
 *
 *  - Kontakt („Ghost“): `x:<b8>:<netz>:<id>` – b8 = die ersten 8 Hex-Zeichen der Bridge B, id aus der Ghost-ID der Bridge
 *    („@whatsapp_lid-123:bridge.meshup.invalid“ → „lid-123“).
 *  - Chat: `x:<b8>:<raum>` – raum aus der Chat-ID der Bridge („!AbC…:bridge.meshup.invalid“ → „AbC…“).
 *
 * Überall, wo ein Kontakt sonst ein Schlüssel ist (Sicherheitsnummer, Profil-Anfrage, Blockieren, Weckruf, Gerätelisten,
 * Mehrgeräte-Abgleich, Desktop), entscheidet [isExternal]: Solche IDs werden nie in Bytes umgewandelt, nie als Empfänger
 * eines Umschlags benutzt und nie an andere Geräte oder Kontakte weitergegeben.
 */
object NetIds {
    const val PREFIX = "x:"

    /** Servername der synthetischen IDs der Bridge (docs/bridge-link.md der Bridge, §3). */
    const val SERVER = "bridge.meshup.invalid"

    private val SAFE = Regex("[A-Za-z0-9._=\\-]{1,96}")
    private val NETWORK = Regex("[a-z0-9]{1,32}")
    private val HEX_KEY = Regex("[0-9a-fA-F]{64}")
    private val HASHED = Regex("[0-9a-f]{32}")

    /** Eine ID aus einem anderen Netz (Kontakt oder Chat)? null und leer sind es nicht. */
    fun isExternal(id: String?): Boolean = id != null && id.startsWith(PREFIX)

    /** Sieht [id] aus wie ein MeshUp-Schlüssel (64 Hex-Zeichen)? Nur solche dürfen in Bytes umgewandelt werden. */
    fun isKey(id: String?): Boolean = id != null && HEX_KEY.matches(id)

    /** Kurzkennung der Bridge in den IDs. */
    fun bridgeTag(bridgeKey: String): String = bridgeKey.take(8).lowercase()

    /** App-ID des Chats [chatId] der Bridge [bridgeKey]. */
    fun chat(bridgeKey: String, chatId: String): String = "$PREFIX${bridgeTag(bridgeKey)}:${part(localpart(chatId, '!'))}"

    /**
     * ID eines Anrufs im Netz-Chat [chatId] der Bridge [bridgeKey] (Bridge-Link 1.9: [callId] = Anruf-ID des Netzes) – für
     * Anrufliste und Chat-Eintrag („call-“ davor). Bewusst ohne `x:`: Sie ist weder Kontakt noch Chat, und sie sieht nie aus
     * wie die Anruf-ID eines MeshUp-Anrufs (call.OwnCalls nimmt sie nicht an).
     */
    fun call(bridgeKey: String, chatId: String, callId: String): String =
        "xc-${bridgeTag(bridgeKey)}-" + Crypto.sha256("$chatId\u0000$callId".toByteArray(Charsets.UTF_8)).toHex().take(32)

    /** App-ID des Kontakts [ghostId] im Netz [network] der Bridge [bridgeKey]. */
    fun ghost(bridgeKey: String, network: String, ghostId: String): String {
        val net = network.lowercase().takeIf { NETWORK.matches(it) } ?: "net"
        val local = localpart(ghostId, '@')
        // „whatsapp_lid-123“ → „lid-123“; ohne Netzpräfix bleibt der Teil, wie er ist.
        val user = local.removePrefix("${net}_").ifEmpty { local }
        return "$PREFIX${bridgeTag(bridgeKey)}:$net:${part(user)}"
    }

    /**
     * Ist [ghostId] eine brauchbare Ghost-ID der Bridge („@whatsapp_lid-1:bridge.meshup.invalid“)? Nicht: leer, fremder
     * Server, ohne Netz-ID („@whatsapp_:…“ – bridgev2 legt so etwas gelegentlich an).
     */
    fun isGhostId(ghostId: String): Boolean {
        if (!ghostId.startsWith("@") || !ghostId.endsWith(":$SERVER")) return false
        val local = localpart(ghostId, '@')
        return local.isNotEmpty() && !local.endsWith("_")
    }

    /** Netz einer Ghost-ID der Bridge („@whatsapp_lid-1:…“ → „whatsapp“); null, wenn sie keins erkennen lässt. */
    fun networkOf(ghostId: String): String? =
        localpart(ghostId, '@').substringBefore('_', "").lowercase().takeIf { NETWORK.matches(it) }

    /**
     * Gehört [ghostId] ins Netz [network]? Ein Gateway mit mehreren Bridges mischt sonst etwa unter „Über Matrix“ die
     * Kontakte von WhatsApp. Lässt die ID kein Netz erkennen (eigenes ghost_prefix der Bridge), zählt sie dazu.
     */
    fun inNetwork(ghostId: String, network: String?): Boolean = (networkOf(ghostId) ?: network) == network

    /**
     * Ghost-ID der Bridge zu einer Kontakt-ID [id] (`x:<b8>:<netz>:<id>` → „@<netz>_<id>:bridge.meshup.invalid“), soweit
     * sie sich umkehren lässt – nicht, wenn die ID eine Prüfsumme ist (dann null). Für create_dm ohne bekannten Ghost.
     */
    fun ghostIdOf(id: String): String? {
        if (!isExternal(id)) return null
        val parts = id.removePrefix(PREFIX).split(':')
        if (parts.size != 3 || !NETWORK.matches(parts[1]) || parts[2].isEmpty() || HASHED.matches(parts[2])) return null
        return "@${parts[1]}_${parts[2]}:$SERVER"
    }

    /** Die Bridge, zu der eine `x:`-ID gehört – als Kurzkennung (b8); null bei anderen IDs. */
    fun tagOf(id: String): String? = id.takeIf { isExternal(it) }?.removePrefix(PREFIX)?.substringBefore(':')?.takeIf { it.length == 8 }

    /**
     * Ist [id] der Besitzer der Bridge – also man selbst? Die Bridge nennt ihn „@a_<8 Hex>:bridge.meshup.invalid“; [owner]
     * ist die ID, die sie im NetHello nennt (leer = unbekannt, dann zählt das Muster).
     */
    fun isOwner(id: String, owner: String = ""): Boolean =
        if (owner.isNotEmpty()) id == owner else id.startsWith("@a_") && id.endsWith(":$SERVER")

    /** Teil vor dem Servernamen, ohne das Kennzeichen am Anfang („!“ Chat, „@“ Nutzer, „$“ Ereignis). */
    private fun localpart(id: String, sigil: Char): String = id.removePrefix(sigil.toString()).removeSuffix(":$SERVER")

    /** Kurz und ohne Sonderzeichen; was nicht passt, wird zu einer Prüfsumme (die ID bleibt eindeutig und stabil). */
    private fun part(raw: String): String =
        raw.takeIf { SAFE.matches(it) } ?: Crypto.sha256(raw.toByteArray(Charsets.UTF_8)).toHex().take(32)
}
