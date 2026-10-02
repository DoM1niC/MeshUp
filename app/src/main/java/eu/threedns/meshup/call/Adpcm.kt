package eu.threedns.meshup.call

/**
 * IMA-ADPCM (4 Bit je Abtastwert) für Sprachanrufe: 16 kHz mono ergibt 8 KB/s —
 * wenig genug für Bluetooth LE und ohne native Bibliothek. Jeder Block trägt
 * Prädiktor und Schrittindex im Kopf und ist damit einzeln dekodierbar; ein
 * verlorener Block reißt keine Folgefehler nach sich.
 *
 * Block: predictor(i16 LE) | index(u8) | Nibbles (erstes Sample im unteren Nibble)
 */
object Adpcm {
    private val STEPS = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
        253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
        3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
        12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )
    private val INDEX_TABLE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8)

    const val HEADER = 3

    class EncoderState {
        var predictor = 0
        var index = 0
    }

    fun encode(pcm: ShortArray, count: Int, state: EncoderState): ByteArray {
        val out = ByteArray(HEADER + (count + 1) / 2)
        out[0] = (state.predictor and 0xff).toByte()
        out[1] = ((state.predictor shr 8) and 0xff).toByte()
        out[2] = state.index.toByte()
        var predictor = state.predictor
        var index = state.index
        for (i in 0 until count) {
            val sample = pcm[i].toInt()
            var step = STEPS[index]
            var diff = sample - predictor
            var nibble = 0
            if (diff < 0) {
                nibble = 8
                diff = -diff
            }
            var delta = step shr 3
            if (diff >= step) { nibble = nibble or 4; diff -= step; delta += step }
            step = step shr 1
            if (diff >= step) { nibble = nibble or 2; diff -= step; delta += step }
            step = step shr 1
            if (diff >= step) { nibble = nibble or 1; delta += step }
            predictor = if (nibble and 8 != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(-32768, 32767)
            index = (index + INDEX_TABLE[nibble]).coerceIn(0, 88)
            val pos = HEADER + i / 2
            out[pos] = if (i % 2 == 0) nibble.toByte() else (out[pos].toInt() or (nibble shl 4)).toByte()
        }
        state.predictor = predictor
        state.index = index
        return out
    }

    /** Liefert die Anzahl dekodierter Samples in [out]. */
    fun decode(block: ByteArray, offset: Int, length: Int, out: ShortArray): Int {
        if (length < HEADER) return 0
        var predictor = ((block[offset].toInt() and 0xff) or (block[offset + 1].toInt() shl 8)).toShort().toInt()
        var index = (block[offset + 2].toInt() and 0xff).coerceIn(0, 88)
        val samples = minOf(out.size, (length - HEADER) * 2)
        for (i in 0 until samples) {
            val byte = block[offset + HEADER + i / 2].toInt()
            val nibble = if (i % 2 == 0) byte and 0x0f else (byte shr 4) and 0x0f
            val step = STEPS[index]
            var delta = step shr 3
            if (nibble and 4 != 0) delta += step
            if (nibble and 2 != 0) delta += step shr 1
            if (nibble and 1 != 0) delta += step shr 2
            predictor = if (nibble and 8 != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(-32768, 32767)
            index = (index + INDEX_TABLE[nibble]).coerceIn(0, 88)
            out[i] = predictor.toShort()
        }
        return samples
    }
}
