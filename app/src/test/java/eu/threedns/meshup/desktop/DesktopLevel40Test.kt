package eu.threedns.meshup.desktop

import androidx.compose.ui.geometry.Offset
import eu.threedns.meshup.ui.stories.StoryHighlight
import eu.threedns.meshup.ui.stories.StoryLayers
import eu.threedns.meshup.ui.stories.StoryOverlayStyle
import eu.threedns.meshup.ui.stories.TextHighlight
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Ebenen vom Status-Editor am Computer (Stufe 40, [DesktopStoryOverlays]): nachsichtig gelesen, mit Grenzen. */
class DesktopStoryOverlaysTest {
    private val white = 0xFFFFFFFF.toInt()
    private val red = 0xFFE53935.toInt()

    private fun request(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun parse(json: String) = DesktopStoryOverlays.parse(request(json))

    @Test
    fun withoutFieldsNothingChanges() {
        // Ältere Computer schicken nichts: dasselbe Foto bzw. Video wie bisher.
        assertSame(DesktopStoryOverlays.NONE, parse("""{"upload": "u1", "size": 10}"""))
        assertTrue(parse("""{"overlays": [], "strokes": []}""").isEmpty)
        assertTrue("keine Liste gilt als nicht da", parse("""{"overlays": {"kind": "text"}, "strokes": "x"}""").isEmpty)
        assertTrue(parse("""{"overlays": null, "strokes": 5}""").isEmpty)
    }

    @Test
    fun textLayerLikeTheEditor() {
        val layers = parse(
            """{"overlays": [{"kind": "text", "text": "  Hallo Welt  ", "color": ${0xFF1E88E5.toInt()}, "x": 0.25, "y": 0.7,
               "scale": 1.5, "rotation": 30, "size": 2, "highlight": {"kind": "box", "color": -1, "alpha": 0.62, "weight": "thick"}}]}""",
        )
        val o = layers.overlays.single()
        assertEquals(1, o.id)
        assertEquals("Hallo Welt", o.text)
        assertEquals(0xFF1E88E5.toInt(), o.color)
        assertEquals(false, o.emoji)
        assertNull(o.sticker)
        assertEquals(0.25f, o.x)
        assertEquals(0.7f, o.y)
        assertEquals(1.5f, o.scale)
        assertEquals(30f, o.rotation)
        assertEquals(2f, o.size)
        assertEquals(TextHighlight.Kind.BOX, o.highlight.kind)
        assertEquals(white, o.highlight.color)
        assertEquals("auf 5-%-Schritte wie der Regler", 0.6f, o.highlight.alpha, 1e-6f)
        assertEquals(TextHighlight.Weight.THICK, o.highlight.weight)
        assertTrue(o.isText)
    }

    @Test
    fun highlightDefaults() {
        val layers = parse(
            """{"overlays": [
                {"kind": "text", "text": "a"},
                {"kind": "text", "text": "b", "highlight": {"kind": "outline"}},
                {"kind": "text", "text": "c", "highlight": {"kind": "box"}},
                {"kind": "text", "text": "d", "highlight": {"kind": "glow", "color": 5}},
                {"kind": "text", "text": "e", "highlight": "box"}
            ]}""",
        )
        val (a, b, c, d, e) = layers.overlays
        assertEquals(TextHighlight(), a.highlight)
        assertEquals(white, a.color)
        assertEquals(1f, a.size)
        assertEquals(1f, a.scale)
        assertEquals(0f, a.rotation)
        assertEquals("ohne Lage in der Mitte", 0.5f, a.x)
        // Ohne Farbe automatisch im Kontrast zur Schrift, Deckkraft der Standard der Art, Stärke mittel.
        assertEquals(TextHighlight(TextHighlight.Kind.OUTLINE, null, StoryHighlight.OUTLINE_ALPHA, TextHighlight.Weight.MEDIUM), b.highlight)
        assertEquals(TextHighlight(TextHighlight.Kind.BOX, null, StoryHighlight.BOX_ALPHA, TextHighlight.Weight.MEDIUM), c.highlight)
        assertEquals("unbekannte Art: keine", TextHighlight(), d.highlight)
        assertEquals(TextHighlight(), e.highlight)
    }

    @Test
    fun emojiAndStickerLayers() {
        val layers = parse(
            """{"overlays": [
                {"kind": "emoji", "text": "😀", "color": ${red}, "size": 3, "highlight": {"kind": "box"}, "x": 0.1},
                {"kind": "sticker", "sticker": "${"ab".repeat(32)}", "x": 0.6, "y": 0.4, "scale": 2, "rotation": -45},
                {"kind": "sticker", "sticker": "${"ab".repeat(32)}"},
                {"kind": "sticker"},
                {"kind": "sticker", "sticker": "   "},
                {"kind": "sticker", "sticker": "${"x".repeat(129)}"},
                {"kind": "sticker", "sticker": 42}
            ]}""",
        )
        assertEquals("Sticker ohne ID fallen weg", 3, layers.overlays.size)
        val emoji = layers.overlays[0]
        assertTrue(emoji.emoji)
        assertEquals("Emojis weiß wie in der App", white, emoji.color)
        assertEquals(1f, emoji.size)
        assertEquals(TextHighlight(), emoji.highlight)
        val sticker = layers.overlays[1]
        assertEquals("ab".repeat(32), sticker.sticker)
        assertEquals("", sticker.text)
        assertEquals(2f, sticker.scale)
        assertEquals(-45f, sticker.rotation)
        assertEquals(listOf(1, 2, 3), layers.overlays.map { it.id })
        assertEquals("jeder Sticker einmal", listOf("ab".repeat(32)), layers.stickers)
    }

    @Test
    fun unknownAndEmptyLayersAreIgnored() {
        val layers = parse(
            """{"overlays": [
                {"kind": "gif", "text": "x"},
                {"text": "ohne Art"},
                {"kind": "text", "text": "   "},
                {"kind": "text"},
                {"kind": "text", "text": 5},
                "text",
                7,
                {"kind": "emoji", "text": ""},
                {"kind": "text", "text": "bleibt"}
            ]}""",
        )
        assertEquals(listOf("bleibt"), layers.overlays.map { it.text })
        assertEquals(1, layers.overlays.single().id)
    }

    @Test
    fun valuesAreClamped() {
        val layers = parse(
            """{"overlays": [
                {"kind": "text", "text": "a", "x": -3, "y": 9, "scale": 100, "size": 50, "rotation": 725},
                {"kind": "text", "text": "b", "x": "0.3", "scale": 0, "size": 0.01, "rotation": -400, "color": "#ff0000"},
                {"kind": "text", "text": "c", "scale": 0.01, "color": 4294967295},
                {"kind": "text", "text": "d", "color": 16711680},
                {"kind": "text", "text": "e", "color": 9999999999, "x": true}
            ]}""",
        )
        val (a, b, c, d, e) = layers.overlays
        assertEquals(0f, a.x)
        assertEquals(1f, a.y)
        assertEquals(StoryLayers.MAX_SCALE, a.scale)
        assertEquals(StoryLayers.SIZE_MAX, a.size)
        assertEquals(5f, a.rotation)
        assertEquals("Text ist keine Zahl", 0.5f, b.x)
        assertEquals("nicht positiv: wie ohne Angabe", 1f, b.scale)
        assertEquals(StoryLayers.SIZE_MIN, b.size)
        assertEquals(-40f, b.rotation)
        assertEquals("Farbe nur als Zahl", white, b.color)
        assertEquals(StoryLayers.MIN_SCALE, c.scale)
        assertEquals("ohne Vorzeichen wie mit", white, c.color)
        assertEquals("Schrift immer deckend", 0xFFFF0000.toInt(), d.color)
        assertEquals("außerhalb von 32 Bit: wie ohne", white, e.color)
        assertEquals(0.5f, e.x)
    }

    @Test
    fun textIsCutWithoutHalfCharacters() {
        val long = "a".repeat(699) + "😀" + "b".repeat(50)
        val text = parse("""{"overlays": [{"kind": "text", "text": "$long"}]}""").overlays.single().text
        assertEquals("kein halbes Emoji am Ende", "a".repeat(699), text)
        val exact = "c".repeat(DesktopStoryOverlays.MAX_TEXT + 20)
        assertEquals(DesktopStoryOverlays.MAX_TEXT, parse("""{"overlays": [{"kind": "text", "text": "$exact"}]}""").overlays.single().text.length)
    }

    @Test
    fun layerLimit() {
        val many = (1..60).joinToString(",") { """{"kind": "emoji", "text": "😀", "x": ${it / 100.0}}""" }
        val layers = parse("""{"overlays": [{"kind": "nope"}, $many]}""")
        assertEquals(DesktopStoryOverlays.MAX_LAYERS, layers.overlays.size)
        assertEquals("die ersten gültigen, von hinten nach vorn", 0.01f, layers.overlays.first().x)
        assertEquals((1..40).toList(), layers.overlays.map { it.id })
    }

    @Test
    fun strokesLikeTheEditor() {
        val layers = parse(
            """{"strokes": [
                {"color": ${0xFF43A047.toInt()}, "width": 0.02, "points": [[0.1, 0.2], [0.3, 0.4], [-1, 2], ["x", 0.5], [0.5], 3, [0.6, 0.7, 9]]},
                {"points": [[0.5, 0.5]]},
                {"color": ${red}, "width": 5, "points": []},
                {"color": ${red}, "width": -1, "points": [[0.2, 0.2]]},
                {"color": ${red}, "width": 0.0001, "points": [[0.2, 0.2]]},
                {"color": ${red}},
                "strich"
            ]}""",
        )
        assertEquals(4, layers.strokes.size)
        val s = layers.strokes[0]
        assertEquals(0xFF43A047.toInt(), s.color)
        assertEquals(0.02f, s.width)
        assertEquals("ungültige Punkte fallen weg, außerhalb an den Rand", listOf(Offset(0.1f, 0.2f), Offset(0.3f, 0.4f), Offset(0f, 1f), Offset(0.6f, 0.7f)), s.points)
        // Ohne Angaben wie der Pinsel der App: Rot, Standardbreite; ein einzelner Punkt ist ein Tupfer.
        assertEquals(StoryOverlayStyle.COLORS[2], layers.strokes[1].color)
        assertEquals(StoryOverlayStyle.STROKE_WIDTH, layers.strokes[1].width)
        assertEquals(StoryOverlayStyle.STROKE_WIDTH, layers.strokes[2].width)
        assertEquals(DesktopStoryOverlays.STROKE_MIN, layers.strokes[3].width)
        assertTrue(layers.overlays.isEmpty())
        assertTrue(!layers.isEmpty)
    }

    @Test
    fun strokeLimits() {
        val dot = """{"color": $red, "width": 0.01, "points": [[0.5, 0.5]]}"""
        val layers = parse("""{"strokes": [${List(230) { dot }.joinToString(",")}]}""")
        assertEquals(DesktopStoryOverlays.MAX_STROKES, layers.strokes.size)
        val points = (0 until 2500).joinToString(",") { "[${it / 2500.0}, 0.5]" }
        val long = parse("""{"strokes": [{"color": $red, "width": 0.01, "points": [$points]}]}""").strokes.single()
        assertEquals(DesktopStoryOverlays.MAX_POINTS, long.points.size)
        assertEquals("die ersten Punkte bleiben", 0f, long.points[0].x)
        val wide = parse("""{"strokes": [{"width": 3, "points": [[0, 0]]}]}""").strokes.single()
        assertEquals(DesktopStoryOverlays.STROKE_MAX, wide.width)
    }
}

/**
 * Stufe 40: Status-Editor am Computer – Handy und Computer sind sich einig (Stufe, Maße der Ebenen), „storyPost“ brennt die
 * Ebenen wie der Editor der App ein. Die Seite des Computers prüft desktop/test/storylayers.test.js.
 */
class DesktopLevel40Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val layersJs = File("../desktop/src/renderer/storylayers.js").readText()

    /** Zahl hinter `name:` in storylayers.js (erste Fundstelle). */
    private fun js(name: String): Double = Regex("""\b$name: ([0-9.]+)""").find(layersJs)?.groupValues?.get(1)?.toDouble()
        ?: error("$name fehlt in storylayers.js")

    /** Eine Stärke aus einem der Blöcke WEIGHTS, GLOW, DEPTH (die Schriftmaße davor haben auch ein „thick“). */
    private fun weight(block: String, name: String): Double =
        Regex("""\b$block: Object\.freeze\(\{[^}]*\b$name: ([0-9.]+)""").find(layersJs)?.groupValues?.get(1)?.toDouble()
            ?: error("$block.$name fehlt in storylayers.js")

    @Test
    fun level40OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 40)
        assertEquals(40, DesktopStoryOverlays.API)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopProtocol.hello("Handy", null, "1.0", null).int("api"))
        assertTrue(compat.contains("storyEditor: 40"))
        assertEquals("overlays", DesktopStoryOverlays.OVERLAYS)
        assertEquals("strokes", DesktopStoryOverlays.STROKES)
    }

    @Test
    fun storyPostBurnsLikeTheEditor() {
        val post = api.substringAfter("private suspend fun storyPost(").substringBefore("\n    }\n")
        assertTrue(post.contains("val layers = DesktopStoryOverlays.parse(request)"))
        assertTrue(post.contains("storyVideo(file, request.str(\"caption\"), alsoNet, clip, layers, over, sound)"))
        assertTrue(post.contains("stories.postImage(storyImage(bitmap, layers), "))
        // Foto: auf Weiß wie MediaFiles.loadForStory im Editor, dann wie StoryEditorScreen.send eingebrannt.
        val image = api.substringAfter("private suspend fun storyImage(").substringBefore("\n    }\n")
        assertTrue(image.contains("if (layers.isEmpty) return bitmap"))
        assertTrue(image.contains("renderStoryImage(bitmap.withWhiteBackground(), layers.overlays, layers.strokes, stickers, "))
        // Video: Overlay im Seitenverhältnis wie der Editor, der Zuschnitt bleibt.
        val overlay = api.substringAfter("private suspend fun videoOverlay(").substringBefore("\n    }\n")
        assertTrue(overlay.contains("if (layers.isEmpty) return null"))
        assertTrue(overlay.contains("?: (9f / 16f)"))
        assertTrue(overlay.contains("renderVideoOverlay(aspect, layers.overlays, layers.strokes, stickers, "))
        val video = api.substringAfter("private suspend fun storyVideo(").substringBefore("\n    }\n")
        assertTrue(video.contains("val overlay = over ?: videoOverlay(file, layers)"))
        assertTrue(video.contains("overlay = overlay, caption = caption, alsoNet = alsoNet, fetchLink = true, clip = clip"))
        // Sticker aus der eigenen Sammlung, wie im Editor (StickerStore.image); gefundene in „Zuletzt benutzt“.
        val stickers = api.substringAfter("private suspend fun storyStickers(").substringBefore("\n    }\n")
        assertTrue(stickers.contains("store.image(id)"))
        assertTrue(stickers.contains("store.markUsed(images.keys)"))
        val editor = File("src/main/java/eu/threedns/meshup/ui/stories/StoryEditorScreen.kt").readText()
        assertTrue(editor.contains("renderVideoOverlay(aspect ?: (9f / 16f), list, lines, images, fonts)"))
        assertTrue(editor.contains("renderStoryImage(base, list, lines, images, fonts)"))
    }

    /** Dieselben Zahlen wie storylayers.js – Float der App gegen Double von JavaScript, daher auf 1e-6 genau. */
    @Test
    fun sameMetricsAsTheComputer() {
        assertEquals(StoryOverlayStyle.TEXT_SIZE.toDouble(), js("TEXT_SIZE"), 1e-6)
        assertEquals(StoryOverlayStyle.EMOJI_SIZE.toDouble(), js("EMOJI_SIZE"), 1e-6)
        assertEquals(StoryOverlayStyle.STICKER_SIZE.toDouble(), js("STICKER_SIZE"), 1e-6)
        assertEquals(StoryOverlayStyle.TEXT_WIDTH.toDouble(), js("TEXT_WIDTH"), 1e-6)
        assertEquals(StoryOverlayStyle.STROKE_WIDTH.toDouble(), js("STROKE_WIDTH"), 1e-6)
        assertEquals(StoryHighlight.ALPHA_MIN.toDouble(), js("ALPHA_MIN"), 1e-6)
        assertEquals(StoryHighlight.ALPHA_STEP.toDouble(), js("ALPHA_STEP"), 1e-6)
        assertEquals(StoryHighlight.BOX_ALPHA.toDouble(), js("BOX_ALPHA"), 1e-6)
        assertEquals(StoryHighlight.BOX_ASCENT.toDouble(), js("BOX_ASCENT"), 1e-6)
        assertEquals(StoryHighlight.BOX_DESCENT.toDouble(), js("BOX_DESCENT"), 1e-6)
        assertEquals(StoryHighlight.BOX_PAD.toDouble(), js("BOX_PAD"), 1e-6)
        assertEquals(StoryHighlight.BOX_RADIUS.toDouble(), js("BOX_RADIUS"), 1e-6)
        for (w in TextHighlight.Weight.entries) {
            val name = w.name.lowercase()
            assertEquals(name, w.stroke.toDouble(), weight("WEIGHTS", name), 1e-6)
            assertEquals(name, w.glow.toDouble(), weight("GLOW", name), 1e-6)
            assertEquals(name, w.depth.toDouble(), weight("DEPTH", name), 1e-6)
        }
        assertEquals(StoryLayers.MIN_SCALE.toDouble(), js("MIN_SCALE"), 1e-6)
        assertEquals(StoryLayers.MAX_SCALE.toDouble(), js("MAX_SCALE"), 1e-6)
        assertEquals(StoryLayers.SIZE_MIN.toDouble(), js("SIZE_MIN"), 1e-6)
        assertEquals(StoryLayers.SIZE_MAX.toDouble(), js("SIZE_MAX"), 1e-6)
        assertEquals(StoryLayers.SNAP_DEGREES.toDouble(), js("SNAP_DEGREES"), 1e-6)
        assertEquals(DesktopStoryOverlays.MAX_LAYERS.toDouble(), js("LAYERS"), 1e-6)
        assertEquals(DesktopStoryOverlays.MAX_TEXT.toDouble(), js("TEXT"), 1e-6)
        assertEquals(DesktopStoryOverlays.MAX_STROKES.toDouble(), js("STROKES"), 1e-6)
        assertEquals(DesktopStoryOverlays.MAX_POINTS.toDouble(), js("POINTS"), 1e-6)
        assertEquals(DesktopStoryOverlays.STROKE_MIN.toDouble(), js("STROKE_MIN"), 1e-6)
        assertEquals(DesktopStoryOverlays.STROKE_MAX.toDouble(), js("STROKE_MAX"), 1e-6)
        // Dieselben Farben wie die Palette der App, in derselben Reihenfolge.
        val colors = Regex("""COLORS = Object\.freeze\(\[([^\]]+)]""").find(layersJs)!!.groupValues[1]
            .split(',').map { it.trim().removePrefix("0x").toLong(16).toInt() }
        assertEquals(StoryOverlayStyle.COLORS, colors)
    }
}
