package eu.threedns.meshup.call

import eu.threedns.meshup.mesh.TransportKind
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Auflösung (im Sensor-Querformat), Bildrate und Bitrate eines Videoanrufs. [maxPacket] =
 * größtes Fragment: Solange eines geschrieben wird, wartet auch der Ton — auf langsamen
 * Leitungen deshalb kleiner.
 */
data class VideoProfile(val width: Int, val height: Int, val fps: Int, val bitrate: Int, val maxPacket: Int = VideoPackets.MAX_PACKET) {
    companion object {
        /** WLAN und Direktverbindung. */
        val FAST = VideoProfile(640, 480, 24, 800_000)

        /** Über einen Mesh-Node im Internet: kleiner und sparsamer. */
        val RELAY = VideoProfile(480, 360, 20, 350_000, maxPacket = 16 * 1024)

        /** null = kein Video: Bluetooth ist dafür zu langsam (oder gerade keine Verbindung). */
        fun forTransport(kind: TransportKind?): VideoProfile? = when (kind) {
            TransportKind.LAN, TransportKind.DIRECT -> FAST
            TransportKind.RELAY -> RELAY
            TransportKind.BLUETOOTH, null -> null
        }
    }
}

/** Wie das empfangene Bild in die Anzeigefläche kommt. */
object VideoGeometry {
    /**
     * Skalierung für TextureView.setTransform: Die Textur füllt zunächst die ganze Fläche
     * (verzerrt). Geliefert wird (sx, sy) für Matrix.setScale um die Mitte; danach um
     * [rotation] Grad drehen. Hochformat auf Hochformat füllt die Fläche (Ränder werden
     * abgeschnitten, wie bei WhatsApp), ein quer gehaltenes Handy erscheint ganz, mit Rand.
     */
    fun scale(viewWidth: Float, viewHeight: Float, videoWidth: Int, videoHeight: Int, rotation: Int): Pair<Float, Float> {
        if (viewWidth <= 0f || viewHeight <= 0f || videoWidth <= 0 || videoHeight <= 0) return 1f to 1f
        val turned = rotation % 180 != 0
        val shownWidth = (if (turned) videoHeight else videoWidth).toFloat()
        val shownHeight = (if (turned) videoWidth else videoHeight).toFloat()
        val fill = (shownWidth < shownHeight) == (viewWidth < viewHeight)
        val s = if (fill) {
            max(viewWidth / shownWidth, viewHeight / shownHeight)
        } else {
            min(viewWidth / shownWidth, viewHeight / shownHeight)
        }
        return (videoWidth * s / viewWidth) to (videoHeight * s / viewHeight)
    }
}

/**
 * YUV-Ebenen umkopieren: Kamera (ImageProxy) und Encoder (MediaCodec) legen die Werte
 * verschieden ab — NV21, NV12 oder I420, mit eigenen Zeilenlängen.
 */
object YuvCopy {
    /**
     * Kopiert [width]×[height] Werte ab Spalte [x], Zeile [y] aus [src] an den Anfang von
     * [dst]. [row] ist ein Zwischenspeicher, mindestens so groß wie eine Quellzeile.
     * Bei verschränkten Zielebenen (NV12) wird nur jeder zweite Wert geschrieben — die
     * andere Farbebene im selben Speicher bleibt unberührt.
     */
    fun plane(
        src: ByteBuffer,
        srcRowStride: Int,
        srcPixelStride: Int,
        dst: ByteBuffer,
        dstRowStride: Int,
        dstPixelStride: Int,
        width: Int,
        height: Int,
        x: Int,
        y: Int,
        row: ByteArray,
    ) {
        val srcLength = (width - 1) * srcPixelStride + 1
        for (r in 0 until height) {
            src.position((y + r) * srcRowStride + x * srcPixelStride)
            src.get(row, 0, srcLength)
            if (srcPixelStride != 1) {
                for (i in 0 until width) row[i] = row[i * srcPixelStride]
            }
            val at = r * dstRowStride
            if (dstPixelStride == 1) {
                dst.position(at)
                dst.put(row, 0, width)
            } else {
                for (i in 0 until width) dst.put(at + i * dstPixelStride, row[i])
            }
        }
    }
}
