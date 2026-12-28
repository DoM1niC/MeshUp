package eu.threedns.meshup.ui.chat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** Lottie-Sticker von anderen: übliche spielen, solche mit unbegrenztem Aufwand bleiben beim Standbild. */
class LottieRulesTest {
    private val path = """{"ty":"sh","ks":{"a":0,"k":{"i":[[0,0]],"o":[[0,0]],"v":[[1.5,-2]],"c":true}}}"""
    private val fill = """{"ty":"fl","c":{"a":0,"k":[1,0,0,1]}}"""

    private fun animation(layers: String, more: String = "") =
        """{"v":"5.5.2","fr":60,"ip":0,"op":180,"w":512,"h":512,"layers":[$layers]$more}"""

    private fun shapes(vararg items: String) = """{"ty":4,"ind":1,"shapes":[{"ty":"gr","it":[${items.joinToString(",")}]}]}"""

    private fun repeater(copies: String) = """{"ty":"rp","c":$copies,"o":{"a":0,"k":0}}"""

    private fun playable(json: String) = LottieRules.playable(json.toByteArray())

    @Test
    fun usualStickersPlay() {
        val layers = (1..60).joinToString(",") { i ->
            """{"ty":4,"ind":$i,"parent":${i - 1},"shapes":[{"ty":"gr","it":[$path,$path,$path,$fill,${repeater("""{"a":0,"k":12}""")}]}]}"""
        }
        val json = animation("""$layers,{"ty":0,"ind":99,"refId":"c"}""", ""","assets":[{"id":"c","layers":[${shapes(path, fill)}]},{"id":"i","w":10,"h":10,"p":"x.png"}]""")
        assertNotNull(playable(json))
        assertTrue(LottieRules.weight(json) < LottieRules.MAX_WEIGHT / 5)
    }

    @Test
    fun writesWhatItRead() {
        val json = animation(shapes(path, fill))
        assertArrayEquals(json.toByteArray(), playable(json))
        // Doppelte Schlüssel: Lottie bekommt nur, was geprüft wurde.
        val twice = """{"layers":[${shapes(path, repeater("""{"a":0,"k":1000000000}"""), fill)}],"layers":[]}"""
        assertEquals("""{"layers":[]}""", playable(twice)?.decodeToString())
    }

    @Test
    fun hugeRepeatersAreRefused() {
        assertNull(playable(animation(shapes(path, fill, repeater("""{"a":0,"k":1000000000}""")))))
        assertNull(playable(animation(shapes(path, fill, repeater("1e9")))))
        assertNull(playable(animation(shapes(path, fill, repeater("""{"a":1,"k":[{"t":0,"s":[1],"e":[1000000000]},{"t":60}]}""")))))
        // Hintereinander vervielfachen sie sich.
        val chain = Array(4) { repeater("""{"a":0,"k":50}""") }
        assertNull(playable(animation(shapes(path, fill, *chain))))
        // Ein Zeitpunkt ist keine Kopienzahl.
        assertNotNull(playable(animation(shapes(path, fill, repeater("""{"a":1,"k":[{"t":0,"s":[1]},{"t":90000,"s":[5]}]}""")))))
    }

    @Test
    fun hugeStarsAndGradientsAreRefused() {
        assertNull(playable(animation(shapes("""{"ty":"sr","sy":1,"pt":{"a":0,"k":1000000000}}""", fill))))
        assertNotNull(playable(animation(shapes("""{"ty":"sr","sy":1,"pt":{"a":0,"k":5}}""", fill))))
        assertNull(playable(animation(shapes(path, """{"ty":"gf","g":{"p":100000000,"k":{"a":0,"k":[0,1,1,1]}}}"""))))
    }

    @Test
    fun everyFillDrawsAllPathsBefore() {
        val many = Array(400) { path } + Array(400) { fill }
        assertNull(playable(animation(shapes(*many))))
    }

    @Test
    fun multiplyingPrecompsAreRefused() {
        fun use(id: Int) = """{"ty":0,"ind":1,"refId":"c$id"}"""
        // Jede Stufe zeigt die nächste zehnmal: 10 hoch 12 Ebenen aus wenigen hundert Zeichen.
        val assets = (0 until 12).joinToString(",") { i -> """{"id":"c$i","layers":[${List(10) { use(i + 1) }.joinToString(",")}]}""" }
        assertNull(playable(animation(use(0), ""","assets":[$assets,{"id":"c12","layers":[${shapes(path, fill)}]}]""")))
        // Im Kreis.
        assertNull(playable(animation(use(0), ""","assets":[{"id":"c0","layers":[${use(1)}]},{"id":"c1","layers":[${use(0)}]}]""")))
    }

    @Test
    fun parentsInACircleAreRefused() {
        assertNull(playable(animation("""{"ty":3,"ind":1,"parent":2},{"ty":3,"ind":2,"parent":1}""")))
        assertNull(playable(animation("""{"ty":3,"ind":1,"parent":1}""")))
        // Ohne Nummer gilt 0.
        assertNull(playable(animation("""{"ty":3,"parent":0}""")))
        assertNotNull(playable(animation("""{"ty":3,"ind":1,"parent":7},{"ty":3,"ind":2,"parent":1}""")))
    }

    @Test
    fun longTextWithGlyphs() {
        val glyph = """{"ch":"a","data":{"shapes":[{"ty":"gr","it":[${List(50) { path }.joinToString(",")}]}]}}"""
        fun text(n: Int) = """{"ty":5,"ind":1,"t":{"d":{"k":[{"s":{"t":"${"a".repeat(n)}"},"t":0}]}}}"""
        assertNull(playable(animation(text(20_000), ""","chars":[$glyph]""")))
        assertNotNull(playable(animation(text(20), ""","chars":[$glyph]""")))
    }

    @Test
    fun onlyPlainJson() {
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(animation(shapes(path, fill)).toByteArray()) } }.toByteArray()
        assertNull(LottieRules.playable(packed))
        assertNull(playable("PK\u0003\u0004"))
        assertNull(playable("[]"))
        assertNull(playable(""))
    }
}
