package eu.threedns.meshup.ios

import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.CommunityMembers
import eu.threedns.meshup.util.MemberSearch
import eu.threedns.meshup.util.TextFold
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-members.json: Suchen rund um Gruppen und Communitys für den iOS-Core – die gemeinsamen Fälle der
 * Mitgliedersuche (member_search_cases.json, Ergebnisse von util.MemberSearch), gefaltete Suche (util.TextFold: Faltung,
 * Treffer in UTF-16 wie die Hervorhebung), die Suche unter „Alle Mitglieder“ einer Community (networks.CommunityMembers.search)
 * und die Vorstellung einer Kontaktanfrage aus einer Gruppe (Payload.Profile mit viaGroup, data.ContactRequests).
 */
class IosMembersVectorsTest {

    @Test
    fun membersVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-members.json", vectors())

    private val cases: JsonObject by lazy {
        Json.parseToJsonElement(javaClass.classLoader!!.getResource("member_search_cases.json")!!.readText()).jsonObject
    }

    private fun list(key: String) = cases.getValue(key).jsonArray.map { it.jsonObject }

    private fun JsonObject.texts(): List<String?> = getValue("texts").jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }

    private val foldTexts = listOf(
        "Lauftreff Süd", "Fußball", "STRASSE", "José", "ÆŒØŁĐÉ", "José Müller", "İstanbul", "ẞ Großes", "🏃 Lauftreff",
        "Ærø Ølstykke", "Zoë", "Ça va", "Dvořák", "naïve café", "ı i I",
    )

    private val finds = listOf(
        "Große Straße in Süd" to "strasse",
        "Große Straße in Süd" to "sud",
        "José Müller" to "jose",
        "José Müller" to "muller",
        "🏃 Lauftreff" to "lauf",
        "Süd, sud und SÜD" to "sud",
        "aaaa" to "aa",
        "Fußball und Straßenlauf" to "ssb",
        "Große Straße in Süd" to "nord",
        "Große Straße in Süd" to "  ",
        "ÆŒØŁĐ" to "oeo",
    )

    private val contains = listOf(
        "Lauftreff Süd" to "sud",
        "Fußball und Tennis" to "fussball",
        "Strasse" to "straße",
        "Straße" to "STRASSE",
        "José" to "josé",
        "x" to "  ",
        "Süd" to "nord",
        "Nur wir" to "nur WIR",
        "Ankündigungen" to "ankund",
    )

    private val memberSearches = listOf(
        "jose" to listOf("José García", "Jose", "Josefine", "Anna"),
        "anna m" to listOf("Anna Meier", "Anna", "Manfred Anna"),
        "  " to listOf("Anna", "Bob"),
        "MÜLLER" to listOf("Jürgen Müller", "Muller", "Müll"),
        "strasse" to listOf("Straße", "Strasse"),
        "zoe" to listOf("Zoë", "Chloe"),
    )

    private fun vectors(): JsonObject = buildJsonObject {
        putJsonArray("memberMatch") {
            for (c in list("match")) {
                addJsonObject {
                    put("name", c.getValue("name").jsonPrimitive.content)
                    put("query", c.getValue("query").jsonPrimitive.content)
                    put("texts", c.getValue("texts"))
                    put("expect", MemberSearch.matches(c.getValue("query").jsonPrimitive.content, c.texts()))
                }
            }
        }
        putJsonArray("memberFilter") {
            for (c in list("filter")) {
                val members = c.getValue("members").jsonArray.map { it.jsonObject }
                val found = MemberSearch.filter(members, c.getValue("query").jsonPrimitive.content) { it.texts() }
                addJsonObject {
                    put("name", c.getValue("name").jsonPrimitive.content)
                    put("query", c.getValue("query").jsonPrimitive.content)
                    put("members", c.getValue("members"))
                    putJsonArray("expect") { found.forEach { add(it.getValue("name").jsonPrimitive.content) } }
                }
            }
        }
        putJsonArray("memberShows") {
            for (c in list("shows")) {
                val count = c.getValue("count").jsonPrimitive.int
                addJsonObject {
                    put("count", count)
                    put("expect", MemberSearch.shows(count))
                }
            }
        }
        putJsonArray("normalize") {
            for (t in foldTexts) {
                addJsonObject {
                    put("text", t)
                    put("normalized", MemberSearch.normalize(t))
                }
            }
        }
        putJsonArray("fold") {
            for (t in foldTexts) {
                addJsonObject {
                    put("text", t)
                    put("folded", TextFold.fold(t))
                }
            }
        }
        putJsonArray("find") {
            for ((text, query) in finds) {
                addJsonObject {
                    put("text", text)
                    put("query", query)
                    putJsonArray("matches") {
                        for (m in TextFold.findAll(text, query)) {
                            addJsonArray {
                                add(m.start)
                                add(m.end)
                            }
                        }
                    }
                }
            }
        }
        putJsonArray("contains") {
            for ((text, query) in contains) {
                addJsonObject {
                    put("text", text)
                    put("query", query)
                    put("expect", TextFold.contains(text, query))
                }
            }
        }
        putJsonArray("communityMembers") {
            for ((query, names) in memberSearches) {
                val members = names.mapIndexed { i, n -> CommunityMembers.Member("k$i", n, CommunityMembers.Role.MEMBER, mine = false) }
                addJsonObject {
                    put("query", query)
                    putJsonArray("names") { names.forEach { add(it) } }
                    putJsonArray("expect") { CommunityMembers.search(members, query).forEach { add(it.name) } }
                }
            }
        }
        putJsonArray("payloads") {
            add(
                entry(
                    "profile-via-group",
                    Codec.encodePayload(Payload.Profile(name = "Ben", version = 3, intro = true, viaGroup = "6f1c3c1e-0000-4000-8000-000000000001")),
                ),
            )
        }
    }
}
