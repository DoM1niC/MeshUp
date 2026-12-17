package eu.threedns.meshup.ios

import eu.threedns.meshup.data.AccountSync
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.devices.ChatFilterOrder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-chatfilter.json: Filter-Chips über der Chatliste (devices.ChatFilterOrder) – Reihenfolge, Ordnen mit so wenigen
 * neuen Zahlen wie möglich, Zahl einer neuen Liste – und ihr Abgleich über die Konto-Einstellungen (data.AccountSync
 * `chatFilterPos:…`/`chatFilterHidden:…`): welche Namen abgeglichen werden, welcher Text je Name geht und was ein Eintrag
 * bewirkt. iOS (ChatFilterVectorTests) rechnet dieselben Fälle nach.
 */
class IosChatFilterVectorsTest {

    @Test
    fun chatFilterVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-chatfilter.json", vectors())

    private val family = "0b8a9c1e-1111-4222-8333-944445555666"
    private val work = "1b8a9c1e-1111-4222-8333-944445555666"
    private val lists = listOf(family to 1_700_000_000_000L, work to 1_700_000_100_000L)
    private val nets = listOf("whatsapp", "signal")
    private val wa = ChatFilterOrder.netKey("whatsapp")
    private val sig = ChatFilterOrder.netKey("signal")

    private fun vectors(): JsonObject = buildJsonObject {
        val unread = ChatFilterOrder.UNREAD
        val favorites = ChatFilterOrder.FAVORITES
        val groups = ChatFilterOrder.GROUPS

        // Namen: abgeglichen oder nicht.
        putJsonArray("synced") {
            for (key in listOf(
                "chatFilterPos:@unread", "chatFilterHidden:@groups", "chatFilterPos:@net:whatsapp", "chatFilterHidden:@net:signal",
                "chatFilterPos:@archiv", "chatFilterHidden:$family", "chatFilterPos:@net:", "chatFilterHidden:@net:Bad", "chatFilterPos:@net:Neu!",
            )) {
                addJsonObject {
                    put("key", key)
                    put("synced", AccountSync.isSynced(key))
                }
            }
        }

        // Text je Name für drei Stände.
        val states = listOf(
            "default" to AppSettings(),
            "moved" to AppSettings(chatFilterPositions = mapOf(unread to 42L, groups to -7L, wa to -42L), chatFiltersHidden = setOf(favorites, sig)),
        )
        val keys = ChatFilterOrder.BUILTIN.flatMap { listOf(AccountSync.filterPosKey(it), AccountSync.filterHiddenKey(it)) } +
            listOf(wa, sig).flatMap { listOf(AccountSync.filterPosKey(it), AccountSync.filterHiddenKey(it)) }
        putJsonArray("encode") {
            for ((name, s) in states) {
                addJsonObject {
                    put("state", name)
                    putJsonObject("positions") { s.chatFilterPositions.forEach { (k, v) -> put(k, v) } }
                    putJsonArray("hidden") { s.chatFiltersHidden.sorted().forEach { add(it) } }
                    putJsonObject("values") {
                        for (key in keys) {
                            val v = AccountSync.encode(s, key)
                            if (v == null) put(key, JsonNull) else put(key, v)
                        }
                    }
                }
            }
        }

        // Einträge anwenden (auf den Standard): Ergebnis bzw. abgelehnt.
        putJsonArray("decode") {
            for ((key, value) in listOf(
                "chatFilterPos:@unread" to "99", "chatFilterPos:@net:signal" to "-99", "chatFilterHidden:@groups" to "1",
                "chatFilterHidden:@net:whatsapp" to "1", "chatFilterHidden:@groups" to "0", "chatFilterPos:@unread" to "vorn",
                "chatFilterHidden:@unread" to "ja", "chatFilterPos:@archiv" to "5",
            )) {
                val start = AppSettings(chatFiltersHidden = setOf(groups))
                val out = AccountSync.decode(start, key, value)
                addJsonObject {
                    put("key", key)
                    put("value", value)
                    put("ok", out != null)
                    if (out != null) {
                        putJsonObject("positions") { out.chatFilterPositions.forEach { (k, v) -> put(k, v) } }
                        putJsonArray("hidden") { out.chatFiltersHidden.sorted().forEach { add(it) } }
                    }
                }
            }
        }

        // Reihenfolge und Ordnen.
        val stored = mapOf(groups to 1_700_000_050_000L, wa to ChatFilterOrder.DEFAULT_BASE - 4096)
        putJsonArray("reorder") {
            for ((s, wanted) in listOf(
                emptyMap<String, Long>() to listOf(favorites, family, unread, work, groups, wa, sig),
                emptyMap<String, Long>() to listOf(wa, unread, favorites, groups, family, work, sig),
                emptyMap<String, Long>() to listOf(unread, favorites, groups, family, wa, sig, work),
                stored to listOf(family, unread, favorites, groups, work),
                stored to listOf(work, "@archiv", "kaputt"),
            )) {
                val moves = ChatFilterOrder.reorder(lists, s, wanted, nets)
                addJsonObject {
                    putJsonObject("stored") { s.forEach { (k, v) -> put(k, v) } }
                    putJsonArray("wanted") { wanted.forEach { add(it) } }
                    putJsonArray("before") { ChatFilterOrder.order(lists, s, nets).forEach { add(it) } }
                    putJsonObject("lists") { moves.lists.forEach { (k, v) -> put(k, v) } }
                    putJsonObject("fixed") { moves.fixed.forEach { (k, v) -> put(k, v) } }
                }
            }
        }
        putJsonArray("lists") {
            lists.forEach { (id, p) -> addJsonArray { add(id); add(p) } }
        }
        putJsonArray("networks") { nets.forEach { add(it) } }
        put("newPosition", ChatFilterOrder.newPosition(1_700_000_200_000L, lists.map { it.second }, mapOf(wa to 1_700_000_200_010L)))
        put("defaultBase", ChatFilterOrder.DEFAULT_BASE)
    }
}
