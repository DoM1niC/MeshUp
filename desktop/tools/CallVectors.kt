// Testvektoren für die Anrufe am Computer (desktop/test/call_vectors.json), erzeugt mit den
// Quellen der App: Adpcm.kt, JitterControl.kt und VideoPackets.kt (VideoReassembler,
// VideoDelayMonitor) aus app/src/main/java/eu/threedns/meshup/call. Übersetzt und gestartet von
// tools/call-vectors.js – so prüft test/call-codec.test.js den JavaScript-Nachbau gegen das Original.

import eu.threedns.meshup.call.Adpcm
import eu.threedns.meshup.call.JitterControl
import eu.threedns.meshup.call.VideoDelayMonitor
import eu.threedns.meshup.call.VideoFrame
import eu.threedns.meshup.call.VideoPackets
import eu.threedns.meshup.call.VideoReassembler
import java.util.Base64
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

private fun b64(b: ByteArray?): String = if (b == null) "null" else "\"" + Base64.getEncoder().encodeToString(b) + "\""

private fun ints(a: IntArray): String = a.joinToString(",", "[", "]")

private fun shorts(a: ShortArray): String = ints(IntArray(a.size) { a[it].toInt() })

private fun bytes(random: Random, n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

private fun frameJson(f: VideoFrame?): String = if (f == null) {
    "null"
} else {
    "{\"seq\":${f.seq},\"ts\":${f.timestampMs},\"keyframe\":${f.keyframe},\"rotation\":${f.rotation}," +
        "\"width\":${f.width},\"height\":${f.height},\"config\":${b64(f.config)},\"data\":${b64(f.data)}}"
}

private fun adpcm(): String {
    val blocks = 8
    val pcm = ShortArray(320 * blocks)
    val random = Random(7)
    for (i in pcm.indices) {
        val t = i / 16000.0
        val v = when (i / 320) {
            0 -> 0.0
            1 -> 8000 * sin(2 * PI * 440 * t)
            2 -> 30000 * sin(2 * PI * 3000 * t)
            3 -> if ((i / 20) % 2 == 0) 32767.0 else -32768.0
            4 -> random.nextInt(65536) - 32768.0
            5 -> 20000 * sin(2 * PI * (200 + 4000 * (i % 320) / 320.0) * t)
            6 -> if (i % 320 < 160) -32768.0 else 32767.0
            else -> (i % 7 - 3).toDouble()
        }
        pcm[i] = v.toInt().coerceIn(-32768, 32767).toShort()
    }
    val state = Adpcm.EncoderState()
    val encoded = (0 until blocks).map { b -> Adpcm.encode(pcm.copyOfRange(b * 320, b * 320 + 320), 320, state) }
    val decoded = encoded.map { block ->
        val out = ShortArray(320)
        val n = Adpcm.decode(block, 0, block.size, out)
        out.copyOf(n)
    }
    val odd = Adpcm.encode(shortArrayOf(100, -200, 3000, -4000, 5), 5, Adpcm.EncoderState().apply { predictor = -1234; index = 17 })
    val garbage = byteArrayOf(0x00, 0x80.toByte(), 200.toByte(), 0x12, 0xF7.toByte(), 0x8C.toByte(), 0x3B, 0x00, 0xFF.toByte())
    val garbageOut = ShortArray(320).let { out -> out.copyOf(Adpcm.decode(garbage, 0, garbage.size, out)) }
    val packet = byteArrayOf(0x12, 0x34) + encoded[1]
    val withOffset = ShortArray(320).let { out -> out.copyOf(Adpcm.decode(packet, 2, packet.size - 2, out)) }
    val partial = ShortArray(320).let { out -> out.copyOf(Adpcm.decode(encoded[2], 0, Adpcm.HEADER + 10, out)) }
    val small = ShortArray(7).let { out -> out.copyOf(Adpcm.decode(encoded[4], 0, encoded[4].size, out)) }
    val tooShort = Adpcm.decode(encoded[1], 0, 2, ShortArray(320))
    return "{\"pcm\":${shorts(pcm)},\"blocks\":${encoded.joinToString(",", "[", "]") { b64(it) }}," +
        "\"decoded\":${decoded.joinToString(",", "[", "]") { shorts(it) }},\"state\":[${state.predictor},${state.index}]," +
        "\"odd\":${b64(odd)},\"garbage\":${b64(garbage)},\"garbageOut\":${shorts(garbageOut)}," +
        "\"packet\":${b64(packet)},\"withOffset\":${shorts(withOffset)},\"partial\":${shorts(partial)}," +
        "\"small\":${shorts(small)},\"tooShort\":$tooShort}"
}

/** Ablauf aus onUnderrun/onPlayed/skip mit Zustand nach jedem Schritt. */
private fun jitter(): String {
    val random = Random(42)
    val j = JitterControl()
    val steps = ArrayList<String>()
    fun played(q: Int) {
        j.onPlayed(q)
        steps += "[\"p\",$q,${j.target}]"
    }
    fun underrun(gap: Long, refilled: Boolean) {
        j.onUnderrun(gap, refilled)
        steps += "[\"u\",$gap,$refilled,${j.target}]"
    }
    fun skip(q: Int, quiet: Boolean) {
        val r = j.skip(q, quiet)
        steps += "[\"s\",$q,$quiet,$r,${j.target},${j.burstLimit}]"
    }
    // Abrisse lassen den Vorlauf wachsen (lange Lücken nicht), bis zur Obergrenze.
    for (gap in listOf(20L, 999L, 1000L, 1001L, 5000L, 60L)) underrun(gap, false)
    repeat(12) { underrun(40L + it, it % 2 == 0) }
    // Ruhige Zeit ohne Abriss: schrumpft wieder – außer der Vorrat wurde knapp.
    repeat(1300) { played(2 + random.nextInt(6)) }
    repeat(600) { played(if (it == 300) 1 else 3) }
    repeat(1600) { played(2 + random.nextInt(3)) }
    // Überschuss: erst nach 50 Blöcken in Pausen, mitten im Satz erst nach 150.
    repeat(400) { skip(j.target + 3 + random.nextInt(4), it in 120..300) }
    repeat(30) { skip(j.target + random.nextInt(4), random.nextBoolean()) }
    // Bunte Mischung.
    repeat(3000) {
        when (random.nextInt(100)) {
            in 0..69 -> played(random.nextInt(20))
            in 70..74 -> underrun(listOf(15L, 300L, 999L, 1000L, 1001L, 4000L)[random.nextInt(6)], random.nextBoolean())
            else -> skip(random.nextInt(30), random.nextBoolean())
        }
    }
    return steps.joinToString(",", "[", "]")
}

private fun packets(): String {
    val random = Random(99)
    val config = bytes(random, 25)
    val frames = listOf(
        "key" to Pair(VideoFrame(0xFFFFFFFEL, 4_000_000_000L, true, 270, 640, 480, config, bytes(random, 20000)), 8192),
        "delta" to Pair(VideoFrame(5, 1234, false, -90, 480, 352, null, bytes(random, 1000)), VideoPackets.MAX_PACKET),
        "emptyConfig" to Pair(VideoFrame(6, 1300, true, 450, 320, 240, ByteArray(0), bytes(random, 300)), 100),
        "exact" to Pair(VideoFrame(7, 1400, false, 180, 16, 16, null, bytes(random, 182)), 100),
        "noData" to Pair(VideoFrame(8, 1500, false, 0, 16, 16, null, ByteArray(0)), 100),
        "tooMany" to Pair(VideoFrame(9, 1600, false, 0, 16, 16, null, bytes(random, 64 * 82 + 1)), 100),
        "maxFragments" to Pair(VideoFrame(10, 1700, false, 0, 16, 16, null, bytes(random, 64 * 82)), 100),
    )
    val split = frames.joinToString(",", "[", "]") { (name, pair) ->
        val (f, max) = pair
        "{\"name\":\"$name\",\"frame\":{\"seq\":${f.seq},\"ts\":${f.timestampMs},\"keyframe\":${f.keyframe},\"rotation\":${f.rotation}," +
            "\"width\":${f.width},\"height\":${f.height},\"config\":${b64(f.config)},\"data\":${b64(f.data)}},\"maxPacket\":$max," +
            "\"packets\":${VideoPackets.split(f, max).joinToString(",", "[", "]") { b64(it) }}}"
    }
    fun header(seq: Long, flags: Int, rotation: Int, index: Int, count: Int, w: Int, h: Int, payload: Int): ByteArray {
        val b = ByteArray(VideoPackets.HEADER + payload)
        for (k in 0 until 4) b[k] = (seq shr (24 - 8 * k)).toByte()
        for (k in 0 until 4) b[4 + k] = (77L shr (24 - 8 * k)).toByte()
        b[8] = flags.toByte()
        b[9] = rotation.toByte()
        b[10] = (index shr 8).toByte(); b[11] = index.toByte()
        b[12] = (count shr 8).toByte(); b[13] = count.toByte()
        b[14] = (w shr 8).toByte(); b[15] = w.toByte()
        b[16] = (h shr 8).toByte(); b[17] = h.toByte()
        for (k in 0 until payload) b[VideoPackets.HEADER + k] = (k * 31 + 7).toByte()
        return b
    }
    val parseCases = listOf(
        header(1, 3, 1, 0, 1, 640, 480, 5),
        header(2, 0, 0, 0, 1, 640, 480, 0),
        header(3, 0, 0, 0, 0, 640, 480, 5),
        header(4, 0, 0, 2, 2, 640, 480, 5),
        header(5, 0, 4, 0, 1, 640, 480, 5),
        header(6, 0, 3, 63, 64, 4096, 1, 5),
        header(7, 0, 0, 0, 65, 640, 480, 5),
        header(8, 0, 0, 0, 1, 0, 480, 5),
        header(9, 0, 0, 0, 1, 640, 4097, 5),
        header(0xFFFFFFFFL, 0xff, 2, 1, 3, 16, 16, 1),
    )
    val parsed = parseCases.joinToString(",", "[", "]") { p ->
        val r = VideoPackets.parse(p)
        val out = if (r == null) "null" else "{\"seq\":${r.seq},\"ts\":${r.timestampMs},\"flags\":${r.flags},\"rotation\":${r.rotation},\"index\":${r.index},\"count\":${r.count},\"width\":${r.width},\"height\":${r.height},\"payload\":${b64(r.payload)},\"keyframe\":${r.keyframe}}"
        "[${b64(p)},$out]"
    }
    val pairs = listOf(1L to 0L, 0L to 1L, 0L to 0L, 0L to 0xFFFFFFFFL, 0xFFFFFFFFL to 0L, 0x80000000L to 0L, 0x7FFFFFFFL to 0L, 5L to 0x80000006L, 5L to 0x80000005L)
    val newer = pairs.joinToString(",", "[", "]") { (a, b) -> "[$a,$b,${VideoPackets.isNewer(a, b)}]" }
    return "{\"split\":$split,\"parse\":$parsed,\"isNewer\":$newer}"
}

/** Ablauf des VideoReassemblers mit eigener Uhr: Lücken, Reihenfolge, Doppeltes, Veraltetes. */
private fun reassembler(): String {
    val random = Random(5)
    var now = 1_000_000L
    val r = VideoReassembler { now }
    val config = bytes(random, 12)
    val steps = ArrayList<String>()
    fun frame(seq: Long, key: Boolean, size: Int, cfg: ByteArray? = if (key) config else null, rotation: Int = 90, w: Int = 640, h: Int = 480) =
        VideoPackets.split(VideoFrame(seq and VideoPackets.U32, (seq * 40) and VideoPackets.U32, key, rotation, w, h, cfg, bytes(random, size)), 18 + 40)
    fun feed(label: String, packet: ByteArray) {
        val f = r.accept(packet)
        steps += "{\"op\":\"accept\",\"label\":\"$label\",\"now\":$now,\"packet\":${b64(packet)},\"frame\":${frameJson(f)},\"request\":${r.takeKeyframeRequest()}}"
    }
    fun op(name: String) {
        if (name == "reset") r.reset() else r.needKeyframe()
        steps += "{\"op\":\"$name\",\"now\":$now,\"request\":${r.takeKeyframeRequest()}}"
    }
    // Erst ein Zwischenbild: ohne Schlüsselbild geht nichts, eines wird angefordert.
    frame(0, false, 30).forEach { feed("delta ohne Anfang", it) }
    // Schlüsselbild in umgekehrter Reihenfolge, dann ein Zwischenbild, dann ein Fragment doppelt.
    frame(1, true, 100).reversed().forEach { feed("key rückwärts", it) }
    val f2 = frame(2, false, 70)
    f2.forEach { feed("delta 2", it) }
    feed("doppelt", f2.first())
    // Lücke (3 fehlt): Zwischenbild 4 wird verworfen; Anforderung erst nach einer Sekunde wieder.
    frame(3, false, 50)
    frame(4, false, 50).forEach { feed("lücke", it) }
    now += 400
    op("need")
    now += 700
    op("need")
    // Verschränkt: erstes Fragment von 6, dann ganz 5 (Schlüsselbild), dann der Rest von 6.
    val f5 = frame(5, true, 90)
    val f6 = frame(6, false, 90)
    feed("6a", f6[0])
    f5.forEach { feed("key 5", it) }
    f6.drop(1).forEach { feed("6 rest", it) }
    // Veraltet: halbes Bild 7, über zwei Sekunden warten, dann der Rest (kommt nie zusammen).
    val f7 = frame(7, false, 90)
    feed("7a", f7[0])
    now += 2001
    f7.drop(1).forEach { feed("7 rest", it) }
    now += 1500
    // Schlüsselbild mit kaputter Längenangabe: wird verworfen, Anforderung.
    val bad = frame(8, true, 60).map { it.copyOf() }
    bad[0][VideoPackets.HEADER] = 0
    bad[0][VideoPackets.HEADER + 1] = 0
    bad.forEach { feed("key kaputt", it) }
    // Fragment passt nicht zum ersten (andere Anzahl) → ignoriert.
    val f9 = frame(9, true, 120)
    feed("9a", f9[0])
    feed("9 fremd", frame(9, true, 30).last())
    f9.drop(1).forEach { feed("9 rest", it) }
    // Zurücksetzen (Kamera der Gegenseite aus): danach kein Zwischenbild, aber auch keine Anforderung.
    op("reset")
    frame(10, false, 40).forEach { feed("nach reset", it) }
    now += 1200
    // Mehr als acht halbe Bilder: das älteste fällt heraus.
    val partials = (11L..20L).map { frame(it, true, 90) }
    partials.forEach { feed("halb", it[0]); now += 1 }
    partials[0].drop(1).forEach { feed("ältestes rest", it) }
    partials[9].drop(1).forEach { feed("neuestes rest", it) }
    // Überlauf der Nummer in Sprüngen unter 2³¹ bis 0xFFFFFFFF, dann 0 und 1; ein Sprung um
    // genau 2³¹ gilt als älter.
    frame(0x7000_0000L, true, 50).forEach { feed("sprung", it) }
    frame(0xF000_0000L, true, 50).forEach { feed("halbe runde", it) }
    frame(0xE000_0000L, true, 50).forEach { feed("sprung", it) }
    frame(0xFFFFFFFFL, true, 50).forEach { feed("vor überlauf", it) }
    frame(0x1_0000_0000L, false, 50).forEach { feed("überlauf", it) }
    frame(1, false, 50, rotation = 0, w = 480, h = 352).forEach { feed("nach überlauf", it) }
    return steps.joinToString(",", "[", "]")
}

/** Stau-Erkennung mit eigener Uhr: gleichmäßig, wachsende Verzögerung, Erholung, reset. */
private fun delayMonitor(): String {
    var now = 50_000L
    val m = VideoDelayMonitor { now }
    val steps = ArrayList<String>()
    var ts = 7_000L
    fun frame(extraDelay: Long) {
        val r = m.onFrame(ts)
        steps += "[$now,$ts,$r]"
        ts += 40
        now += 40 + extraDelay
    }
    repeat(100) { frame(0) }
    repeat(100) { frame(10) }
    repeat(150) { frame(0) }
    repeat(60) { frame(-10) }
    repeat(300) { frame(if (it % 50 == 0) 300 else 0) }
    m.reset()
    steps += "[\"reset\"]"
    repeat(200) { frame(if (it < 100) 15 else -10) }
    repeat(260) { frame(0) }
    return steps.joinToString(",", "[", "]")
}

fun main() {
    println("{\"adpcm\":${adpcm()},\"jitter\":${jitter()},\"packets\":${packets()},\"reassembler\":${reassembler()},\"delay\":${delayMonitor()}}")
}
