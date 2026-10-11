package eu.threedns.meshup.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class ExportArchiveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun copyFile(part: ExportArchive.Part, out: java.io.OutputStream): Boolean {
        val file = part.source as? File ?: return false
        file.inputStream().use { it.copyTo(out) }
        return true
    }

    @Test
    fun textFirstThenAttachmentsStreamed() = runTest {
        val text = tmp.newFile("chat.txt").apply { writeText("[11.10.26, 14:03:22] Änne: Hallo\n") }
        val photo = tmp.newFile("a.jpg").apply { writeBytes(ByteArray(100_000) { (it % 251).toByte() }) }
        val doc = tmp.newFile("b.txt").apply { writeText("x".repeat(5000)) }
        val zip = File(tmp.root, "MeshUp-Chat mit Änne.zip")
        var written = 0L
        val failed = ExportArchive.write(
            zip,
            text,
            "MeshUp-Chat mit Änne.txt",
            0,
            listOf(
                ExportArchive.Part("IMG-20261011-MU0001.jpg", photo.length(), 1_000_000L, photo),
                ExportArchive.Part("Notiz.txt", doc.length(), 0, doc),
                ExportArchive.Part("fehlt.pdf", 10, 0, "nicht da"),
            ),
            { part, out -> copyFile(part, out) },
        ) { written = it }
        assertEquals(1, failed)
        assertEquals(105_000L, written)
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }
            assertEquals(listOf("MeshUp-Chat mit Änne.txt", "IMG-20261011-MU0001.jpg", "Notiz.txt", "fehlt.pdf"), names)
            assertEquals("[11.10.26, 14:03:22] Änne: Hallo\n", z.getInputStream(z.getEntry(names[0])).readBytes().toString(Charsets.UTF_8))
            assertArrayEquals(photo.readBytes(), z.getInputStream(z.getEntry(names[1])).readBytes())
            assertEquals("x".repeat(5000), z.getInputStream(z.getEntry(names[2])).readBytes().toString(Charsets.UTF_8))
            // Text wird gepackt, das Foto nicht noch einmal.
            assertTrue(z.getEntry(names[2]).compressedSize < 1000)
            assertTrue(z.getEntry(names[1]).compressedSize >= photo.length())
        }
    }

    @Test
    fun cancelledInBetweenStopsWriting() = runTest {
        val text = tmp.newFile("chat.txt").apply { writeText("x\n") }
        val photo = tmp.newFile("a.jpg").apply { writeBytes(ByteArray(10)) }
        var copied = 0
        val result = runCatching {
            coroutineScope {
                ExportArchive.write(
                    File(tmp.root, "out.zip"),
                    text,
                    "chat.txt",
                    0,
                    List(3) { ExportArchive.Part("p$it.jpg", 10, 0, photo) },
                    { part, out ->
                        copied++
                        // Nach dem ersten Teil abbrechen (wie „Abbrechen“ im Dialog).
                        if (copied == 1) this@coroutineScope.cancel()
                        copyFile(part, out)
                    },
                ) {}
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, copied)
    }

    @Test
    fun compressedTypesByExtension() {
        assertTrue(ExportArchive.isCompressed("IMG-1.JPG"))
        assertTrue(ExportArchive.isCompressed("VID-1.mp4"))
        assertTrue(ExportArchive.isCompressed("PTT-1.ogg"))
        assertFalse(ExportArchive.isCompressed("Notiz.txt"))
        assertFalse(ExportArchive.isCompressed("README"))
    }
}
