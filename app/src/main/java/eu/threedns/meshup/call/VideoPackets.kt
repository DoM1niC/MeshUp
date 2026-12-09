package eu.threedns.meshup.call

/**
 * Ein kodiertes Videobild (H.264, Annex B). [config] = SPS/PPS des Encoders; geht mit jedem
 * Schlüsselbild mit, damit der Empfänger jederzeit (wieder) einsteigen kann.
 */
class VideoFrame(
    /** Laufende Nummer (u32) — daran erkennt der Empfänger Lücken. */
    val seq: Long,
    /** Aufnahmezeit in ms seit Beginn des Anrufs (u32). */
    val timestampMs: Long,
    val keyframe: Boolean,
    /** Drehung im Uhrzeigersinn, mit der das Bild aufrecht steht: 0, 90, 180 oder 270. */
    val rotation: Int,
    val width: Int,
    val height: Int,
    val config: ByteArray?,
    val data: ByteArray,
    /** Bildschirm statt Kamera: der Empfänger zeigt es ganz (eingepasst) statt beschnitten. */
    val screen: Boolean = false,
)

/**
 * Videobilder auf dem Draht (Frame-Typ CALL_VIDEO). Große Bilder werden in Fragmente zu
 * höchstens [MAX_PACKET] Byte geteilt, damit Ton und Signale nie lange hinter einem
 * Schlüsselbild warten.
 *
 * Kopf, 18 Byte, Big Endian:
 * ```
 * u32 seq | u32 Zeitstempel ms | u8 Flags | u8 Drehung/90 | u16 Fragment | u16 Fragmente | u16 Breite | u16 Höhe
 * ```
 * Flags: Bit 0 = Schlüsselbild, Bit 1 = mit SPS/PPS, Bit 2 = Bildschirm (ältere Versionen überlesen es).
 * Der Inhalt aller Fragmente zusammen ist
 * mit SPS/PPS `u16 Länge | SPS/PPS | Bild`, sonst nur das Bild.
 */
object VideoPackets {
    const val HEADER = 18
    const val MAX_PACKET = 48 * 1024
    const val FLAG_KEYFRAME = 0x01
    const val FLAG_CONFIG = 0x02
    const val FLAG_SCREEN = 0x04

    /** Obergrenze je Bild — schützt den Empfänger vor unsinnigen Anzahlen. */
    const val MAX_FRAGMENTS = 64
    private const val MAX_DIMENSION = 4096

    /** Ein empfangenes Fragment. */
    class Packet(
        val seq: Long,
        val timestampMs: Long,
        val flags: Int,
        val rotation: Int,
        val index: Int,
        val count: Int,
        val width: Int,
        val height: Int,
        val payload: ByteArray,
    ) {
        val keyframe: Boolean get() = flags and FLAG_KEYFRAME != 0
    }

    /** Teilt ein Bild in Pakete; leer, wenn es zu groß ist (dann lieber verwerfen). */
    fun split(frame: VideoFrame, maxPacket: Int = MAX_PACKET): List<ByteArray> {
        require(maxPacket > HEADER) { "Paket zu klein" }
        val config = frame.config?.takeIf { it.isNotEmpty() && it.size <= 0xffff }
        val payloadSize = (if (config != null) 2 + config.size else 0) + frame.data.size
        val chunk = maxPacket - HEADER
        val count = maxOf(1, (payloadSize + chunk - 1) / chunk)
        if (count > MAX_FRAGMENTS || frame.data.isEmpty()) return emptyList()
        val payload = ByteArray(payloadSize)
        var offset = 0
        if (config != null) {
            payload[0] = (config.size shr 8).toByte()
            payload[1] = config.size.toByte()
            System.arraycopy(config, 0, payload, 2, config.size)
            offset = 2 + config.size
        }
        System.arraycopy(frame.data, 0, payload, offset, frame.data.size)
        val flags = (if (frame.keyframe) FLAG_KEYFRAME else 0) or (if (config != null) FLAG_CONFIG else 0) or
            (if (frame.screen) FLAG_SCREEN else 0)
        val rotation = Math.floorMod(frame.rotation / 90, 4)
        return List(count) { i ->
            val start = i * chunk
            val n = minOf(chunk, payloadSize - start)
            val packet = ByteArray(HEADER + n)
            putInt(packet, 0, frame.seq)
            putInt(packet, 4, frame.timestampMs)
            packet[8] = flags.toByte()
            packet[9] = rotation.toByte()
            putShort(packet, 10, i)
            putShort(packet, 12, count)
            putShort(packet, 14, frame.width)
            putShort(packet, 16, frame.height)
            System.arraycopy(payload, start, packet, HEADER, n)
            packet
        }
    }

    /** null = kein gültiges Fragment. */
    fun parse(packet: ByteArray): Packet? {
        if (packet.size <= HEADER) return null
        val index = getShort(packet, 10)
        val count = getShort(packet, 12)
        val rotation = packet[9].toInt() and 0xff
        val width = getShort(packet, 14)
        val height = getShort(packet, 16)
        if (count !in 1..MAX_FRAGMENTS || index >= count || rotation > 3) return null
        if (width !in 1..MAX_DIMENSION || height !in 1..MAX_DIMENSION) return null
        return Packet(
            seq = getInt(packet, 0),
            timestampMs = getInt(packet, 4),
            flags = packet[8].toInt() and 0xff,
            rotation = rotation * 90,
            index = index,
            count = count,
            width = width,
            height = height,
            payload = packet.copyOfRange(HEADER, packet.size),
        )
    }

    /** Ist die Nummer [a] neuer als [b]? Mit Überlauf bei 2³². */
    fun isNewer(a: Long, b: Long): Boolean {
        val d = (a - b) and U32
        return d != 0L && d < 0x8000_0000L
    }

    const val U32 = 0xffff_ffffL

    private fun putInt(b: ByteArray, at: Int, v: Long) {
        b[at] = (v shr 24).toByte()
        b[at + 1] = (v shr 16).toByte()
        b[at + 2] = (v shr 8).toByte()
        b[at + 3] = v.toByte()
    }

    private fun putShort(b: ByteArray, at: Int, v: Int) {
        b[at] = (v shr 8).toByte()
        b[at + 1] = v.toByte()
    }

    private fun getInt(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    private fun getShort(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xff) shl 8) or (b[at + 1].toInt() and 0xff)
}

/**
 * Setzt Videobilder aus Fragmenten zusammen und liefert nur, was der Decoder auch verarbeiten
 * kann: Unvollständige und veraltete Bilder fallen weg, und nach einer Lücke geht es erst mit
 * dem nächsten Schlüsselbild weiter — dann wird eines angefordert, höchstens einmal pro Sekunde.
 *
 * Fragmente können aus zwei Verbindungen gemischt kommen (beim Wechsel z. B. vom Relay ins
 * WLAN), deshalb auch in falscher Reihenfolge. Nicht thread-sicher.
 */
class VideoReassembler(private val now: () -> Long = System::currentTimeMillis) {
    private class Partial(val first: VideoPackets.Packet, val since: Long) {
        val parts = arrayOfNulls<ByteArray>(first.count)
        var received = 0

        fun matches(p: VideoPackets.Packet) =
            p.count == first.count && p.flags == first.flags && p.timestampMs == first.timestampMs &&
                p.rotation == first.rotation && p.width == first.width && p.height == first.height
    }

    private val pending = HashMap<Long, Partial>()
    private var lastSeq = -1L
    private var waitingForKeyframe = true
    private var keyframeWanted = false
    private var lastRequestAt = 0L
    private var requested = false

    /** Ein Paket von der Leitung; liefert ein vollständiges, dekodierbares Bild oder null. */
    fun accept(packet: ByteArray): VideoFrame? {
        val p = VideoPackets.parse(packet) ?: return null
        val t = now()
        // Schon geliefert oder älter als das zuletzt gelieferte Bild.
        if (lastSeq >= 0 && !VideoPackets.isNewer(p.seq, lastSeq)) return null
        pending.values.removeAll { t - it.since > STALE_MS }
        var partial = pending[p.seq]
        if (partial == null) {
            if (pending.size >= MAX_PENDING) pending.minByOrNull { it.value.since }?.let { pending.remove(it.key) }
            partial = Partial(p, t)
            pending[p.seq] = partial
        }
        if (!partial.matches(p) || partial.parts[p.index] != null) return null
        partial.parts[p.index] = p.payload
        partial.received++
        if (partial.received < partial.parts.size) return null

        pending.remove(p.seq)
        // Ältere, noch unvollständige Bilder sind jetzt wertlos.
        pending.keys.removeAll { !VideoPackets.isNewer(it, p.seq) }
        val frame = assemble(p.seq, partial)
        if (frame == null) {
            needKeyframe()
            return null
        }
        return deliver(frame)
    }

    private fun deliver(frame: VideoFrame): VideoFrame? {
        val contiguous = lastSeq >= 0 && frame.seq == ((lastSeq + 1) and VideoPackets.U32)
        if (!frame.keyframe && (waitingForKeyframe || !contiguous)) {
            // Ohne das fehlende Bild wäre dieses nur Bildsalat.
            needKeyframe()
            return null
        }
        lastSeq = frame.seq
        if (frame.keyframe) {
            waitingForKeyframe = false
            keyframeWanted = false
        }
        return frame
    }

    private fun assemble(seq: Long, partial: Partial): VideoFrame? {
        val parts = partial.parts.requireNoNulls()
        val payload = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            System.arraycopy(part, 0, payload, at, part.size)
            at += part.size
        }
        val first = partial.first
        var offset = 0
        var config: ByteArray? = null
        if (first.flags and VideoPackets.FLAG_CONFIG != 0) {
            if (payload.size < 2) return null
            val len = ((payload[0].toInt() and 0xff) shl 8) or (payload[1].toInt() and 0xff)
            if (len == 0 || 2 + len >= payload.size) return null
            config = payload.copyOfRange(2, 2 + len)
            offset = 2 + len
        }
        return VideoFrame(
            seq = seq,
            timestampMs = first.timestampMs,
            keyframe = first.keyframe,
            rotation = first.rotation,
            width = first.width,
            height = first.height,
            config = config,
            data = if (offset == 0) payload else payload.copyOfRange(offset, payload.size),
            screen = first.flags and VideoPackets.FLAG_SCREEN != 0,
        )
    }

    /** Bis zum nächsten Schlüsselbild nichts mehr liefern und eines anfordern (Lücke, Decoderfehler). */
    fun needKeyframe() {
        waitingForKeyframe = true
        keyframeWanted = true
    }

    /** Gegenseite hat ihr Bild ausgeschaltet: neu mit einem Schlüsselbild beginnen, ohne nachzufragen. */
    fun reset() {
        pending.clear()
        waitingForKeyframe = true
        keyframeWanted = false
    }

    /**
     * Der Absender zählt wieder ab 0 (dem Gruppenanruf erneut beigetreten): Die bisherige Bildnummer gilt nicht mehr – sonst
     * fiele alles Neue als „älter“ weg. Weiter mit dem nächsten Schlüsselbild.
     */
    fun restart() {
        pending.clear()
        lastSeq = -1
        waitingForKeyframe = true
        keyframeWanted = false
    }

    /** Soll jetzt ein Schlüsselbild angefordert werden? Höchstens einmal pro Sekunde. */
    fun takeKeyframeRequest(): Boolean {
        if (!keyframeWanted) return false
        val t = now()
        if (requested && t - lastRequestAt < KEYFRAME_REQUEST_INTERVAL_MS) return false
        requested = true
        lastRequestAt = t
        return true
    }

    companion object {
        const val KEYFRAME_REQUEST_INTERVAL_MS = 1000L

        /** Fragmente eines Bildes, das so lange nicht fertig wird, kommen nicht mehr. */
        const val STALE_MS = 2000L
        private const val MAX_PENDING = 8
    }
}

/**
 * Erkennt Stau unterwegs: Ankunft minus Aufnahmezeit, verglichen mit dem kleinsten Wert der
 * letzten Sekunden (die Uhren beider Geräte sind beliebig versetzt, das hebt sich dabei auf).
 * Liegt der Abstand eine Weile deutlich darüber, staut sich etwas auf dem Weg — dann soll die
 * Gegenseite die Bitrate senken. Meldet höchstens alle zwei Sekunden. Nicht thread-sicher.
 */
class VideoDelayMonitor(private val now: () -> Long = System::currentTimeMillis) {
    /** (Zeit, Abstand), nach Abstand aufsteigend — vorne steht das Minimum des Fensters. */
    private val window = ArrayDeque<LongArray>()
    private var congestedSince = -1L
    private var lastReport = 0L
    private var reported = false

    /** true = jetzt eine niedrigere Bitrate anfordern. */
    fun onFrame(timestampMs: Long): Boolean {
        val t = now()
        val offset = t - timestampMs
        while (window.isNotEmpty() && window.last()[1] >= offset) window.removeLast()
        window.addLast(longArrayOf(t, offset))
        while (window.first()[0] < t - WINDOW_MS) window.removeFirst()
        val excess = offset - window.first()[1]
        if (excess < CONGESTED_MS / 2) {
            congestedSince = -1
            return false
        }
        if (excess < CONGESTED_MS) return false
        if (congestedSince < 0) congestedSince = t
        if (t - congestedSince < SUSTAIN_MS) return false
        if (reported && t - lastReport < REPORT_INTERVAL_MS) return false
        reported = true
        lastReport = t
        return true
    }

    fun reset() {
        window.clear()
        congestedSince = -1
    }

    companion object {
        const val WINDOW_MS = 10_000L
        const val CONGESTED_MS = 400L
        const val SUSTAIN_MS = 500L
        const val REPORT_INTERVAL_MS = 2000L
    }
}
