package eu.threedns.meshup.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** PDF-Betrachter: was als PDF gilt, Zeichengröße, seitliches Verschieben im Zoom, Texte. */
class PdfRulesTest {
    @Test
    fun recognisesPdfByMimeOrByNameWhenTheMimeSaysNothing() {
        assertTrue(PdfRules.isPdf("application/pdf", "Rechnung"))
        assertTrue(PdfRules.isPdf("APPLICATION/PDF", null))
        assertTrue(PdfRules.isPdf("application/octet-stream", "Vertrag.PDF"))
        assertTrue(PdfRules.isPdf(null, "plan.pdf "))
        assertTrue(PdfRules.isPdf("", "plan.pdf"))
        // Ein anderer, klarer Typ gewinnt gegen die Endung.
        assertFalse(PdfRules.isPdf("image/jpeg", "foto.pdf"))
        assertFalse(PdfRules.isPdf("application/zip", "archiv.zip"))
        assertFalse(PdfRules.isPdf(null, null))
        assertFalse(PdfRules.isPdf("application/octet-stream", "pdf"))
    }

    @Test
    fun rendersSharperThanTheViewButBounded() {
        assertEquals(1620, PdfRules.renderWidth(1080))
        assertEquals(PdfRules.MAX_RENDER_WIDTH, PdfRules.renderWidth(1600))
        assertEquals(1, PdfRules.renderWidth(0))
        // A4 (595 × 842 Punkt) und Querformat.
        assertEquals(2292, PdfRules.pageHeight(1620, 595, 842))
        assertEquals(1144, PdfRules.pageHeight(1620, 842, 595))
        // Unsinnige Maße: nie 0 oder riesig.
        assertEquals(1, PdfRules.pageHeight(1000, 1000, 0))
        assertEquals(4 * PdfRules.MAX_RENDER_WIDTH, PdfRules.pageHeight(2048, 1, 100_000))
    }

    @Test
    fun zoomedPanStaysOnThePage() {
        val width = 1000f
        assertEquals(0f, PdfRules.clampPan(300f, 1f, width), 0f)
        assertEquals(500f, PdfRules.clampPan(900f, 2f, width), 0f)
        assertEquals(-500f, PdfRules.clampPan(-900f, 2f, width), 0f)
        assertEquals(120f, PdfRules.clampPan(120f, 2f, width), 0f)
        assertEquals(1500f, PdfRules.clampPan(5000f, PdfRules.MAX_ZOOM, width), 0f)
    }

    @Test
    fun englishAndGermanTextsMatch() {
        val en = load("values")
        val de = load("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix pdf_", it.startsWith("pdf_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_pdf.xml")).documentElement
        val strings = root.getElementsByTagName("string")
        return (0 until strings.length).associate { i -> (strings.item(i) as Element).let { it.getAttribute("name") to it.textContent.trim() } }
    }
}
