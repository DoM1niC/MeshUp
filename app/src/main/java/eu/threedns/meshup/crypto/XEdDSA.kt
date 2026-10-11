package eu.threedns.meshup.crypto

import org.bouncycastle.math.ec.rfc7748.X25519Field
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.math.BigInteger

/**
 * XEdDSA nach der Signal-Spezifikation: Signaturen mit dem vorhandenen X25519-Identitätsschlüssel,
 * ohne zweites Schlüsselpaar. Wer den öffentlichen X25519-Schlüssel kennt (Kontakte, aber auch jedes
 * Gerät, das einen Notruf weiterreicht), prüft die Signatur wie eine Ed25519-Signatur – mit dem daraus
 * umgerechneten Edwards-Punkt (Vorzeichenbit 0). Das Prüfen übernimmt BouncyCastles Ed25519.
 *
 * Beim Signieren läuft die Punktrechnung (Montgomery-Leiter über die vollständigen
 * Additionsformeln aus RFC 8032, Feldarithmetik aus BouncyCastle) in konstanter Zeit; nur die
 * Skalare mod q rechnet BigInteger. Signiert wird selten (Notruf, Geräteliste des Kontos), und nur auf
 * dem eigenen Gerät. Fehler hier machten Gerätelisten fälschbar (Risiko R1 im Mehrgeräte-Design):
 * XEdDSATest prüft deshalb gegen BouncyCastles Ed25519, gegen RFC 8032 und mit festen Vektoren.
 */
object XEdDSA {
    const val SIGNATURE_SIZE = 64

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val Q: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))

    /** 2·d der Kurve −x² + y² = 1 + d·x²·y² (d = −121665/121666). */
    private val D2 = field(BigInteger("16295367250680780974490674513165176452449235426866156013048779062215315747161"))
    private val BASE_X = field(BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"))
    private val BASE_Y = field(BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"))

    /** hash1 aus der Spezifikation: SHA-512 über 2^256 − 2 (32 Byte, Little Endian) vor den Daten. */
    private val HASH1_PREFIX = ByteArray(32) { if (it == 0) 0xFE.toByte() else 0xFF.toByte() }

    /** Fester Skalar für [hasSmallOrder] – ein Geheimnis ist er nicht. */
    private val SMALL_ORDER_PROBE = ByteArray(32) { 0x55 }

    /** Signiert [message] mit dem privaten X25519-Schlüssel; [random] = 64 Byte frischer Zufall. */
    fun sign(privateKey: ByteArray, message: ByteArray, random: ByteArray = Crypto.randomBytes(64)): ByteArray {
        require(privateKey.size == 32) { "X25519-Schlüssel muss 32 Byte lang sein" }
        require(random.size == 64) { "64 Byte Zufall nötig" }
        // Wie X25519 selbst: Der Skalar ist der „geklemmte“ private Schlüssel.
        val k = privateKey.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val k0 = scalar(k).mod(Q)
        val e = multiplyBase(k0)
        // Der öffentliche Edwards-Schlüssel hat immer Vorzeichenbit 0; sonst rechnet man mit −k.
        val negative = (e[31].toInt() and 0x80) != 0
        val a = if (negative) Q.subtract(k0).mod(Q) else k0
        val publicKey = e.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
        val aBytes = bytes(a)
        val r = scalar(Crypto.sha512(HASH1_PREFIX, aBytes, message, random)).mod(Q)
        val rPoint = multiplyBase(r)
        val h = scalar(Crypto.sha512(rPoint, publicKey, message)).mod(Q)
        val s = r.add(h.multiply(a)).mod(Q)
        aBytes.fill(0)
        k.fill(0)
        return rPoint + bytes(s)
    }

    /**
     * Prüft eine XEdDSA-Signatur gegen den öffentlichen X25519-Schlüssel [publicKey]. Schlüssel kleiner
     * Ordnung (u = 0, 1 und die Punkte der Ordnung 8) lehnt sie ab: Zu ihnen passt fast jede Signatur.
     */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != SIGNATURE_SIZE) return false
        if (hasSmallOrder(publicKey)) return false
        val edwards = edwardsKey(publicKey) ?: return false
        return runCatching { Ed25519.verify(signature, 0, edwards, 0, message, 0, message.size) }.getOrDefault(false)
    }

    /**
     * Punkt kleiner Ordnung? X25519 mit einem beliebigen (geklemmten, also durch 8 teilbaren) Skalar
     * ergibt genau dann 0 – BouncyCastle meldet das als Fehler (siehe [Crypto.dh]).
     */
    private fun hasSmallOrder(montgomery: ByteArray): Boolean =
        runCatching { Crypto.dh(SMALL_ORDER_PROBE, montgomery) }.isFailure

    /**
     * Öffentlicher Edwards-Schlüssel zum Montgomery-u (X25519): y = (u − 1)/(u + 1), Vorzeichenbit 0.
     * null, wenn u nicht kanonisch ist oder es keinen Punkt gibt.
     */
    fun edwardsKey(montgomery: ByteArray): ByteArray? {
        if (montgomery.size != 32) return null
        // Wie bei X25519 zählt das oberste Bit nicht.
        val u = scalar(montgomery.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() })
        if (u >= P) return null
        val denominator = u.add(BigInteger.ONE).mod(P)
        if (denominator.signum() == 0) return null
        val y = u.subtract(BigInteger.ONE).mod(P).multiply(denominator.modInverse(P)).mod(P)
        return bytes(y)
    }

    // ---------------------------------------------------------------- Punktrechnung

    /** Punkt in erweiterten Koordinaten (X : Y : Z : T) mit x = X/Z, y = Y/Z, x·y = T/Z. */
    private class Point(
        val x: IntArray = X25519Field.create(),
        val y: IntArray = X25519Field.create(),
        val z: IntArray = X25519Field.create(),
        val t: IntArray = X25519Field.create(),
    )

    private class Temp {
        val a: IntArray = X25519Field.create()
        val b: IntArray = X25519Field.create()
        val c: IntArray = X25519Field.create()
        val d: IntArray = X25519Field.create()
        val e: IntArray = X25519Field.create()
        val f: IntArray = X25519Field.create()
        val g: IntArray = X25519Field.create()
        val h: IntArray = X25519Field.create()
        val u: IntArray = X25519Field.create()
        val v: IntArray = X25519Field.create()
    }

    /** k·B in konstanter Zeit (k < 2^256), kodiert nach RFC 8032: y mit dem Vorzeichen von x im obersten Bit. */
    private fun multiplyBase(k: BigInteger): ByteArray {
        val bits = bytes(k)
        val r0 = Point().also {
            X25519Field.one(it.y)
            X25519Field.one(it.z)
        }
        val r1 = Point().also {
            X25519Field.copy(BASE_X, 0, it.x, 0)
            X25519Field.copy(BASE_Y, 0, it.y, 0)
            X25519Field.one(it.z)
            X25519Field.mul(it.x, it.y, it.t)
        }
        val tmp = Temp()
        for (i in 255 downTo 0) {
            val bit = (bits[i ushr 3].toInt() ushr (i and 7)) and 1
            swap(bit, r0, r1)
            add(r0, r1, r1, tmp)
            add(r0, r0, r0, tmp)
            swap(bit, r0, r1)
        }
        bits.fill(0)
        return encode(r0)
    }

    private fun swap(bit: Int, p: Point, q: Point) {
        X25519Field.cswap(bit, p.x, q.x)
        X25519Field.cswap(bit, p.y, q.y)
        X25519Field.cswap(bit, p.z, q.z)
        X25519Field.cswap(bit, p.t, q.t)
    }

    /**
     * r = p + q mit den vollständigen Formeln aus RFC 8032 (gelten auch fürs Verdoppeln und den
     * neutralen Punkt). [r] darf [p] oder [q] sein: geschrieben wird erst, wenn alles gelesen ist.
     */
    private fun add(p: Point, q: Point, r: Point, t: Temp) {
        X25519Field.sub(p.y, p.x, t.u)
        X25519Field.carry(t.u)
        X25519Field.sub(q.y, q.x, t.v)
        X25519Field.carry(t.v)
        X25519Field.mul(t.u, t.v, t.a) // A = (Y1 − X1)(Y2 − X2)
        X25519Field.add(p.y, p.x, t.u)
        X25519Field.carry(t.u)
        X25519Field.add(q.y, q.x, t.v)
        X25519Field.carry(t.v)
        X25519Field.mul(t.u, t.v, t.b) // B = (Y1 + X1)(Y2 + X2)
        X25519Field.mul(p.t, q.t, t.c)
        X25519Field.mul(t.c, D2, t.c) // C = T1 · 2d · T2
        X25519Field.mul(p.z, q.z, t.d)
        X25519Field.add(t.d, t.d, t.d)
        X25519Field.carry(t.d) // D = 2 · Z1 · Z2
        X25519Field.sub(t.b, t.a, t.e)
        X25519Field.carry(t.e) // E = B − A
        X25519Field.sub(t.d, t.c, t.f)
        X25519Field.carry(t.f) // F = D − C
        X25519Field.add(t.d, t.c, t.g)
        X25519Field.carry(t.g) // G = D + C
        X25519Field.add(t.b, t.a, t.h)
        X25519Field.carry(t.h) // H = B + A
        X25519Field.mul(t.e, t.f, r.x)
        X25519Field.mul(t.g, t.h, r.y)
        X25519Field.mul(t.f, t.g, r.z)
        X25519Field.mul(t.e, t.h, r.t)
    }

    private fun encode(p: Point): ByteArray {
        val zInv = X25519Field.create()
        val x = X25519Field.create()
        val y = X25519Field.create()
        X25519Field.inv(p.z, zInv)
        X25519Field.mul(p.x, zInv, x)
        X25519Field.mul(p.y, zInv, y)
        X25519Field.normalize(x)
        X25519Field.normalize(y)
        val out = ByteArray(32)
        X25519Field.encode(y, out, 0)
        val xBytes = ByteArray(32)
        X25519Field.encode(x, xBytes, 0)
        out[31] = (out[31].toInt() or ((xBytes[0].toInt() and 1) shl 7)).toByte()
        return out
    }

    // ---------------------------------------------------------------- Umrechnungen

    /** Little-Endian-Bytes → nichtnegative Zahl. */
    private fun scalar(littleEndian: ByteArray): BigInteger = BigInteger(1, littleEndian.reversedArray())

    /** Zahl < 2^256 → 32 Byte Little Endian. */
    private fun bytes(v: BigInteger): ByteArray {
        val big = v.toByteArray()
        val out = ByteArray(32)
        val n = minOf(big.size, 32)
        for (i in 0 until n) out[i] = big[big.size - 1 - i]
        return out
    }

    private fun field(v: BigInteger): IntArray = X25519Field.create().also { X25519Field.decode255(bytes(v), 0, it, 0) }
}
