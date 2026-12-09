package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File

/**
 * Testvektoren für den iOS-Core (ios/MeshUpCore), erzeugt aus den Quellen der App: Jede Datei unter
 * ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ hat hier einen Test, der sie mit dem vergleicht, was die App heute schreibt.
 * Ändert sich ein Format, schlägt er fehl – dann `ios/tools/vectors/gen.sh` (setzt MESHUP_WRITE_VECTORS) und `swift test`.
 * Neue Bereiche (Gruppen, Medien, Status …) bekommen eine eigene Datei und einen eigenen Test, damit sie sich nicht ins Gehege
 * kommen.
 */
object IosVectors {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val pretty = Json { prettyPrint = true }

    fun check(name: String, vectors: JsonElement) {
        val file = File(dir, name)
        val text = pretty.encodeToString(JsonElement.serializer(), vectors) + "\n"
        if (System.getenv("MESHUP_WRITE_VECTORS") != null) {
            dir.mkdirs()
            file.writeText(text)
            return
        }
        assertTrue("${file.path} fehlt – mit ios/tools/vectors/gen.sh erzeugen", file.exists())
        assertEquals("Formate geändert – ios/tools/vectors/gen.sh ausführen, dann swift test in ios/MeshUpCore", file.readText(), text)
    }

    /** {"name": …, "hex": …} – so liest TestSupport.swift die Einträge. */
    fun entry(name: String, bytes: ByteArray): JsonObject = buildJsonObject {
        put("name", name)
        put("hex", bytes.toHex())
    }

    fun fill(n: Int, v: Int) = ByteArray(n) { v.toByte() }
}
