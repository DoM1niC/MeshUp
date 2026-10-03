package eu.threedns.meshup.backup

import eu.threedns.meshup.crypto.CipherState
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.CryptoException
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Random

class BackupFormatTest {
    private val password = "Korrekt Pferd Batterie 42".toCharArray()

    /** Schnelle Kosten für die meisten Tests; einer läuft mit den echten. */
    private val fast = KdfParams(memoryKib = KdfParams.MIN_MEMORY_KIB, iterations = 1, parallelism = 1)
    private val recipient = BackupFormat.recipientFor(password, fast)

    private fun random(size: Int, seed: Long = size.toLong()) = ByteArray(size).also { Random(seed).nextBytes(it) }

    private fun encrypt(data: ByteArray, to: BackupRecipient = recipient, chunk: Int = 1024): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = BackupFormat.writer(out, to, chunk)
        writer.write(data)
        writer.finish()
        writer.close()
        assertEquals(out.size().toLong(), writer.bytesWritten)
        return out.toByteArray()
    }

    private fun decrypt(file: ByteArray, pw: CharArray = password): ByteArray =
        BackupFormat.open(ByteArrayInputStream(file)).decrypt(pw).use { it.readBytes() }

    private fun expectFailure(reason: BackupException.Reason, block: () -> Unit) {
        try {
            block()
            fail("$reason erwartet")
        } catch (e: BackupException) {
            assertEquals(reason, e.reason)
        }
    }

    /** Position des Stücks [index] (0-basiert) bei voller Stückgröße [chunk]. */
    private fun chunkOffset(index: Int, chunk: Int = 1024) = BackupFormat.HEADER_SIZE + index * (5 + chunk + 16)

    @Test
    fun roundTripAtChunkBoundaries() {
        for (size in listOf(0, 1, 1023, 1024, 1025, 2048, 3 * 1024 + 7)) {
            val data = random(size)
            assertArrayEquals("Größe $size", data, decrypt(encrypt(data)))
        }
    }

    @Test
    fun largeFileInBlocks() {
        // 5 MiB in Stücken zu 64 KiB: 80 volle Stücke plus ein Rest.
        val data = random(5 * 1024 * 1024 + 123)
        val file = encrypt(data, chunk = BackupFormat.CHUNK_SIZE)
        val chunks = data.size / BackupFormat.CHUNK_SIZE + 1
        assertEquals(BackupFormat.HEADER_SIZE + data.size + chunks * (5 + 16), file.size)
        // In kleinen Häppchen lesen wie ZipInputStream.
        val read = ByteArrayOutputStream()
        BackupFormat.open(ByteArrayInputStream(file)).decrypt(password).use { input ->
            val buf = ByteArray(777)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                read.write(buf, 0, n)
            }
        }
        assertArrayEquals(data, read.toByteArray())
        // Kein Klartext im Chiffrat (Stichprobe aus der Mitte).
        val sample = data.copyOfRange(2_000_000, 2_000_032)
        assertFalse(file.asList().windowed(32, 997).any { it.toByteArray().contentEquals(sample) })
    }

    @Test
    fun writeAndReadByteWise() {
        val data = random(2500)
        val out = ByteArrayOutputStream()
        BackupFormat.writer(out, recipient, 1024).apply {
            data.forEach { write(it.toInt()) }
            finish()
            close()
        }
        val input = BackupFormat.open(ByteArrayInputStream(out.toByteArray())).decrypt(password)
        val read = ByteArray(data.size) { input.read().toByte() }
        assertEquals(-1, input.read())
        assertArrayEquals(data, read)
    }

    @Test
    fun realKdfParameters() {
        val strong = BackupFormat.recipientFor(password)
        assertEquals(KdfParams.DEFAULT, strong.kdf)
        val data = random(10_000)
        assertArrayEquals(data, decrypt(encrypt(data, strong)))
    }

    @Test
    fun wrongPasswordIsDetectedBeforeTheFirstChunk() {
        val file = encrypt(random(5000))
        expectFailure(BackupException.Reason.WRONG_PASSWORD) { decrypt(file, "Korrekt Pferd Batterie 43".toCharArray()) }
        // Nur der Kopf: mit falschem Passwort trotzdem „falsches Passwort“, nicht „abgeschnitten“.
        expectFailure(BackupException.Reason.WRONG_PASSWORD) { decrypt(file.copyOf(BackupFormat.HEADER_SIZE), "falsch".toCharArray()) }
    }

    @Test
    fun differentKeyPerFile() {
        val data = random(3000)
        val a = encrypt(data)
        val b = encrypt(data)
        assertFalse(a.contentEquals(b))
        // Salz und Kosten gleich (gleicher Backup-Schlüssel), ephemerer Schlüssel verschieden.
        assertArrayEquals(a.copyOfRange(0, 35), b.copyOfRange(0, 35))
        assertFalse(a.copyOfRange(35, 67).contentEquals(b.copyOfRange(35, 67)))
        assertArrayEquals(data, decrypt(a))
        assertArrayEquals(data, decrypt(b))
    }

    @Test
    fun recipientMatchesOnlyItsPassword() {
        assertTrue(BackupFormat.matches(password, recipient))
        assertFalse(BackupFormat.matches("Korrekt Pferd Batterie 4".toCharArray(), recipient))
        // „ä“ als ein Zeichen oder als a + Trema: dasselbe Passwort.
        val composed = BackupFormat.recipientFor("Bär-Käse-Größe-2026".toCharArray(), fast)
        assertTrue(BackupFormat.matches("Bär-Käse-Größe-2026".toCharArray(), composed))
    }

    @Test
    fun jcaAndBouncyCastleGiveTheSameBytes() {
        // Auf dem Handy rechnet JCA (Conscrypt), hier SunJCE – beide müssen BouncyCastle gleichen.
        assertTrue("JCA-Umsetzung von ChaCha20-Poly1305 fehlt", ChunkAead.usesJca)
        val key = random(32, seed = 5)
        val ad = byteArrayOf(1)
        for ((index, size) in listOf(0, 1, 1000, 64 * 1024).withIndex()) {
            val nonce = ByteArray(12).also { it[4] = index.toByte() }
            val plain = random(size, seed = 77)
            val viaJca = ByteArray(size + 16)
            val viaBc = ByteArray(size + 16)
            assertEquals(size + 16, ChunkAead.create(key, preferJca = true).seal(nonce, ad, plain, size, viaJca, 0))
            assertEquals(size + 16, ChunkAead.create(key, preferJca = false).seal(nonce, ad, plain, size, viaBc, 0))
            assertArrayEquals("Größe $size", viaBc, viaJca)
            assertArrayEquals(plain, ChunkAead.create(key, preferJca = false).open(nonce, ad, viaJca))
            assertArrayEquals(plain, ChunkAead.create(key, preferJca = true).open(nonce, ad, viaBc))
            // Verändert: beide lehnen ab.
            val tampered = viaJca.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
            for (jca in listOf(true, false)) {
                try {
                    ChunkAead.create(key, preferJca = jca).open(nonce, ad, tampered)
                    fail("verändertes Stück angenommen (JCA = $jca)")
                } catch (e: CryptoException) {
                    // erwartet
                }
            }
        }
    }

    @Test
    fun chaCha20Poly1305MatchesRfc8439() {
        // RFC 8439, Abschnitt 2.8.2 (AEAD-Testvektor).
        val key = ByteArray(32) { (0x80 + it).toByte() }
        val nonce = hex("070000004041424344454647")
        val ad = hex("50515253c0c1c2c3c4c5c6c7")
        val plain = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
            .toByteArray(Charsets.US_ASCII)
        val expected = hex(
            "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d63dbea45e8ca9671282fafb69da92728b" +
                "1a71de0a9e060b2905d6a5b67ecd3b3692ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
                "3ff4def08e4b7a9de576d26586cec64b6116" + "1ae10b594f09e26a7e902ecbd0600691",
        )
        for (jca in listOf(true, false)) {
            val out = ByteArray(plain.size + 16)
            ChunkAead.create(key, preferJca = jca).seal(nonce, ad, plain, plain.size, out, 0)
            assertArrayEquals("JCA = $jca", expected, out)
        }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun storedRecipientStillEncrypts() {
        // So bewahrt MeshUp den Backup-Schlüssel für automatische Backups auf (ohne Passwort).
        val stored = recipient.encode()
        assertEquals(BackupRecipient.ENCODED_SIZE, stored.size)
        val restored = BackupRecipient.decode(stored)!!
        assertArrayEquals(recipient.publicKey, restored.publicKey)
        assertArrayEquals(recipient.salt, restored.salt)
        assertEquals(recipient.kdf, restored.kdf)
        assertTrue(BackupFormat.matches(password, restored))
        val data = random(4000)
        assertArrayEquals(data, decrypt(encrypt(data, restored)))
        // Fremde, verkürzte oder unsinnige Daten werden abgelehnt.
        assertEquals(null, BackupRecipient.decode(stored.copyOf(57)))
        assertEquals(null, BackupRecipient.decode(stored.copyOf().also { it[0] = 2 }))
        assertEquals(null, BackupRecipient.decode(stored.copyOf().also { ByteBuffer.wrap(it).putInt(49, 1 shl 30) }))
    }

    @Test
    fun tamperedChunkIsDetected() {
        val file = encrypt(random(5000))
        for (index in 0..4) {
            val copy = file.copyOf()
            copy[chunkOffset(index) + 5 + 10] = (copy[chunkOffset(index) + 5 + 10].toInt() xor 1).toByte()
            expectFailure(BackupException.Reason.CORRUPT) { decrypt(copy) }
        }
    }

    @Test
    fun tamperedHeaderIsDetected() {
        val file = encrypt(random(3000))
        // Salz, ephemerer Schlüssel, Stückgröße oder MAC verändert: der Kopf-MAC passt nicht mehr.
        for (offset in listOf(20, 40, 70, 80, 102)) {
            val copy = file.copyOf()
            copy[offset] = (copy[offset].toInt() xor 0x01).toByte()
            expectFailure(BackupException.Reason.WRONG_PASSWORD) { decrypt(copy) }
        }
        // Kosten (gültig, aber anders): andere Ableitung, MAC passt nicht.
        val iterations = file.copyOf().also { ByteBuffer.wrap(it).putInt(14, 2) }
        expectFailure(BackupException.Reason.WRONG_PASSWORD) { decrypt(iterations) }
        // Unsinnige Kosten werden vor dem Ableiten abgelehnt.
        val memory = file.copyOf().also { ByteBuffer.wrap(it).putInt(10, 1 shl 30) }
        expectFailure(BackupException.Reason.INVALID) { BackupFormat.open(ByteArrayInputStream(memory)) }
        val chunk = file.copyOf().also { ByteBuffer.wrap(it).putInt(67, 16) }
        expectFailure(BackupException.Reason.INVALID) { BackupFormat.open(ByteArrayInputStream(chunk)) }
    }

    @Test
    fun finalFlagIsAuthenticated() {
        // 2 volle Stücke + letztes Stück mit Rest.
        val file = encrypt(random(2 * 1024 + 100))
        val last = chunkOffset(2)
        assertEquals(1, file[last + 4].toInt())
        val noFinal = file.copyOf().also { it[last + 4] = 0 }
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(noFinal) }
        // Ein volles Stück als „letztes“ ausgeben (Rest abgeschnitten): Flag passt nicht zum Tag.
        val early = file.copyOf(last).also { it[chunkOffset(1) + 4] = 1 }
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(early) }
    }

    @Test
    fun truncatedFileIsDetected() {
        val file = encrypt(random(3 * 1024 + 500))
        val cuts = listOf(
            10, // mitten im Kopf
            BackupFormat.HEADER_SIZE, // nur der Kopf
            BackupFormat.HEADER_SIZE + 2, // mitten in der Länge
            chunkOffset(1) - 100, // mitten im Stück
            chunkOffset(1), // an einer Stückgrenze
            chunkOffset(3), // vor dem letzten Stück
            file.size - 1, // letztes Byte fehlt
        )
        for (cut in cuts) expectFailure(BackupException.Reason.TRUNCATED) { decrypt(file.copyOf(cut)) }
    }

    @Test
    fun abortedExportIsIncomplete() {
        val out = ByteArrayOutputStream()
        BackupFormat.writer(out, recipient, 1024).apply {
            write(random(5000))
            // Abbruch: close() ohne finish()
            close()
        }
        expectFailure(BackupException.Reason.TRUNCATED) { decrypt(out.toByteArray()) }
    }

    @Test
    fun appendedDataIsDetected() {
        val file = encrypt(random(2000))
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(file + byteArrayOf(0)) }
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(file + file.copyOfRange(chunkOffset(0), chunkOffset(1))) }
    }

    @Test
    fun reorderedOrMissingChunksAreDetected() {
        val file = encrypt(random(4 * 1024 + 10))
        val header = file.copyOf(BackupFormat.HEADER_SIZE)
        val chunks = (0..4).map { file.copyOfRange(chunkOffset(it), if (it == 4) file.size else chunkOffset(it + 1)) }
        fun join(vararg order: Int) = order.fold(header) { acc, i -> acc + chunks[i] }
        assertArrayEquals(file, join(0, 1, 2, 3, 4))
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(join(1, 0, 2, 3, 4)) } // vertauscht
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(join(0, 0, 1, 2, 3, 4)) } // doppelt
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(join(0, 2, 3, 4)) } // fehlt
        // Stück aus einer anderen Datei mit demselben Backup-Schlüssel: anderer Dateischlüssel.
        val other = encrypt(random(4 * 1024 + 10, seed = 99))
        val foreign = header + chunks[0] + other.copyOfRange(chunkOffset(1), chunkOffset(2)) + chunks[2] + chunks[3] + chunks[4]
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(foreign) }
    }

    @Test
    fun foreignFilesAndNewerVersions() {
        expectFailure(BackupException.Reason.NOT_A_BACKUP) { BackupFormat.open(ByteArrayInputStream(ByteArray(0))) }
        expectFailure(BackupException.Reason.NOT_A_BACKUP) { BackupFormat.open(ByteArrayInputStream(random(500))) }
        expectFailure(BackupException.Reason.NOT_A_BACKUP) { BackupFormat.open(ByteArrayInputStream("PK\u0003\u0004 zip".toByteArray())) }
        val file = encrypt(random(100))
        val newer = file.copyOf().also { it[8] = 3 }
        expectFailure(BackupException.Reason.NEWER_VERSION) { BackupFormat.open(ByteArrayInputStream(newer)) }
        val unknownKdf = file.copyOf().also { it[9] = 2 }
        expectFailure(BackupException.Reason.NEWER_VERSION) { BackupFormat.open(ByteArrayInputStream(unknownKdf)) }
        val sealed = BackupFormat.open(ByteArrayInputStream(file))
        assertEquals(2, sealed.version)
        assertEquals(fast, sealed.kdf)
    }

    @Test
    fun readsVersion1FromTheOldAccountTransfer() {
        for (size in listOf(0, 100, 64 * 1024, 150_000)) {
            val data = random(size)
            val file = encryptV1(data, password)
            val sealed = BackupFormat.open(ByteArrayInputStream(file))
            assertEquals(1, sealed.version)
            assertArrayEquals("Größe $size", data, sealed.decrypt(password).use { it.readBytes() })
        }
        val file = encryptV1(random(150_000), password)
        expectFailure(BackupException.Reason.WRONG_PASSWORD) { decrypt(file, "falsch".toCharArray()) }
        expectFailure(BackupException.Reason.TRUNCATED) { decrypt(file.copyOf(file.size - 10)) }
        val tampered = file.copyOf().also { it[file.size - 30] = (it[file.size - 30].toInt() xor 1).toByte() }
        expectFailure(BackupException.Reason.CORRUPT) { decrypt(tampered) }
    }

    @Test
    fun streamIsReadLazily() {
        // Der Kopf wird gelesen, ohne die ganze Datei anzufassen (große Backups bleiben im Stream).
        val file = encrypt(random(10 * 1024))
        var read = 0
        val counting = object : InputStream() {
            val inner = ByteArrayInputStream(file)
            override fun read(): Int = inner.read().also { if (it >= 0) read++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { if (it > 0) read += it }
        }
        val input = BackupFormat.open(counting).decrypt(password)
        assertEquals(BackupFormat.HEADER_SIZE, read)
        input.read()
        assertTrue(read < BackupFormat.HEADER_SIZE + 2 * (5 + 1024 + 16))
    }

    /** So schrieb die Kontoübertragung bis Oktober 2026 (Format 1). */
    private fun encryptV1(data: ByteArray, password: CharArray): ByteArray {
        val chunk = 64 * 1024
        val out = ByteArrayOutputStream()
        val sink = DataOutputStream(out)
        val salt = Crypto.randomBytes(16)
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withSalt(salt)
            .withMemoryAsKB(fast.memoryKib)
            .withIterations(fast.iterations)
            .withParallelism(fast.parallelism)
            .build()
        val key = ByteArray(32)
        Argon2BytesGenerator().apply { init(params) }.generateBytes(password, key)
        val cipher = CipherState(key)
        sink.write("MESHUPKB".toByteArray())
        sink.writeByte(1)
        sink.writeInt(fast.memoryKib)
        sink.writeInt(fast.iterations)
        sink.writeByte(fast.parallelism)
        sink.write(salt)
        // Das alte Programm schrieb ein volles Stück erst, wenn weitere Daten kamen, und beim
        // Schließen den Rest als letztes – bei genau vollen Stücken ist das letzte also voll.
        var pos = 0
        do {
            val remaining = data.size - pos
            val last = remaining <= chunk
            val end = pos + minOf(remaining, chunk)
            val flag = if (last) 1 else 0
            val sealed = cipher.encryptWithAd(byteArrayOf(flag.toByte()), data.copyOfRange(pos, end))
            sink.writeInt(sealed.size)
            sink.writeByte(flag)
            sink.write(sealed)
            pos = end
        } while (!last)
        sink.flush()
        return out.toByteArray()
    }
}
