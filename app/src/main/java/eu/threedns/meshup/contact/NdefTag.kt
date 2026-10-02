package eu.threedns.meshup.contact

/**
 * Emulation eines NFC-Forum-Type-4-Tags (NDEF-Applikation D2760000850101) nach
 * „Type 4 Tag Technical Specification 2.0" — reine Logik, ohne Android-Abhängigkeit.
 *
 * Ablauf eines Lesers: SELECT Applikation → SELECT CC-Datei (E103) → READ BINARY
 * → SELECT NDEF-Datei (E104) → READ BINARY (2 Byte Länge, dann die Nachricht).
 */
class NdefTag(ndefMessage: ByteArray) {
    private val ndefFile: ByteArray = byteArrayOf(
        (ndefMessage.size shr 8).toByte(),
        ndefMessage.size.toByte(),
    ) + ndefMessage

    private val ccFile: ByteArray = byteArrayOf(
        0x00, 0x0F, // CCLEN
        0x20, // Mapping-Version 2.0
        (MAX_LE shr 8).toByte(), MAX_LE.toByte(), // MLe
        0x00, 0x34, // MLc
        0x04, 0x06, // NDEF File Control TLV
        0xE1.toByte(), 0x04, // Datei-ID
        (MAX_NDEF shr 8).toByte(), MAX_NDEF.toByte(), // maximale NDEF-Größe
        0x00, // Lesen erlaubt
        0xFF.toByte(), // Schreiben verboten
    )

    private var appSelected = false
    private var selected: ByteArray? = null

    fun process(apdu: ByteArray): ByteArray {
        if (apdu.size < 4) return SW_WRONG_LENGTH
        val ins = apdu[1].toInt() and 0xff
        val p1 = apdu[2].toInt() and 0xff
        val p2 = apdu[3].toInt() and 0xff
        return when (ins) {
            0xA4 -> select(apdu, p1)
            0xB0 -> read(apdu, (p1 shl 8) or p2)
            else -> SW_INS_NOT_SUPPORTED
        }
    }

    private fun select(apdu: ByteArray, p1: Int): ByteArray {
        if (apdu.size < 5) return SW_WRONG_LENGTH
        val lc = apdu[4].toInt() and 0xff
        if (apdu.size < 5 + lc) return SW_WRONG_LENGTH
        val data = apdu.copyOfRange(5, 5 + lc)
        return when {
            p1 == 0x04 && data.contentEquals(AID) -> {
                appSelected = true
                selected = null
                SW_OK
            }
            p1 == 0x00 && appSelected && data.contentEquals(CC_ID) -> {
                selected = ccFile
                SW_OK
            }
            p1 == 0x00 && appSelected && data.contentEquals(NDEF_ID) -> {
                selected = ndefFile
                SW_OK
            }
            else -> SW_NOT_FOUND
        }
    }

    private fun read(apdu: ByteArray, offset: Int): ByteArray {
        val file = selected ?: return SW_NOT_ALLOWED
        if (offset > file.size) return SW_WRONG_PARAMS
        var le = if (apdu.size >= 5) apdu[apdu.size - 1].toInt() and 0xff else 0
        if (le == 0) le = 256
        val end = minOf(file.size, offset + minOf(le, MAX_LE))
        return file.copyOfRange(offset, end) + SW_OK
    }

    companion object {
        val AID = byteArrayOf(0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01)
        private val CC_ID = byteArrayOf(0xE1.toByte(), 0x03)
        private val NDEF_ID = byteArrayOf(0xE1.toByte(), 0x04)
        private const val MAX_LE = 0xF0
        private const val MAX_NDEF = 0x0400

        val SW_OK = byteArrayOf(0x90.toByte(), 0x00)
        val SW_NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        private val SW_WRONG_LENGTH = byteArrayOf(0x67, 0x00)
        private val SW_WRONG_PARAMS = byteArrayOf(0x6B, 0x00)
        private val SW_NOT_ALLOWED = byteArrayOf(0x69, 0x86.toByte())
        private val SW_INS_NOT_SUPPORTED = byteArrayOf(0x6D, 0x00)

        fun selectAid(): ByteArray = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + byteArrayOf(0x00)
        fun selectFile(id: ByteArray): ByteArray = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02) + id
        fun readBinary(offset: Int, length: Int): ByteArray =
            byteArrayOf(0x00, 0xB0.toByte(), (offset shr 8).toByte(), offset.toByte(), length.toByte())

        val CC_FILE_ID get() = CC_ID.copyOf()
        val NDEF_FILE_ID get() = NDEF_ID.copyOf()

        fun isOk(response: ByteArray) =
            response.size >= 2 && response[response.size - 2] == 0x90.toByte() && response[response.size - 1] == 0x00.toByte()

        /**
         * Liest eine NDEF-Nachricht über rohe APDUs — für Lesegeräte, bei denen
         * Android den emulierten Tag nicht selbst als NDEF erkennt.
         */
        fun readVia(transceive: (ByteArray) -> ByteArray): ByteArray? {
            if (!isOk(transceive(selectAid()))) return null
            if (!isOk(transceive(selectFile(NDEF_ID)))) return null
            val lenResp = transceive(readBinary(0, 2))
            if (!isOk(lenResp) || lenResp.size < 4) return null
            val len = ((lenResp[0].toInt() and 0xff) shl 8) or (lenResp[1].toInt() and 0xff)
            if (len <= 0 || len > MAX_NDEF) return null
            val out = java.io.ByteArrayOutputStream()
            var offset = 2
            while (out.size() < len) {
                val chunk = minOf(MAX_LE, len - out.size())
                val resp = transceive(readBinary(offset, chunk))
                if (!isOk(resp) || resp.size <= 2) return null
                out.write(resp, 0, resp.size - 2)
                offset += resp.size - 2
            }
            return out.toByteArray()
        }
    }
}
