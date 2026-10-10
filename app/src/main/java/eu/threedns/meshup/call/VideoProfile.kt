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
        /**
         * Eigene Kamera im 1:1-Anruf je Videoqualität ([VideoQuality], Einstellungen → Verbindungen) und Weg. Alles 4:3 wie
         * die Kamera (VideoViews). Bei Stau senkt die Regelung die Bitrate ohnehin (VideoSender); die Stufe legt fest, wie
         * weit es hinaufgeht. Über Bluetooth gibt es kein Bild – zu langsam, der Ton hätte das Nachsehen.
         */
        private val LAN = listOf(
            VideoProfile(480, 360, 20, 400_000),
            VideoProfile(960, 720, 24, 1_500_000),
            VideoProfile(1280, 960, 30, 2_500_000),
        )

        /** Über einen Mesh-Node im Internet (oft mobile Daten): sparsamer, kleine Fragmente. */
        private val INTERNET = listOf(
            VideoProfile(320, 240, 15, 200_000, maxPacket = 16 * 1024),
            VideoProfile(640, 480, 24, 600_000, maxPacket = 16 * 1024),
            VideoProfile(960, 720, 24, 1_200_000, maxPacket = 16 * 1024),
        )

        /**
         * Anruf in einem anderen Netz über die eigene Bridge: Das Gegenüber sieht das Bild im Vollbild wie von einem Handy –
         * 480×360 mit 350 kbit/s war dort zu unscharf. Der Weg führt über Mesh-Node und Gateway (kleine Fragmente).
         */
        private val NET = listOf(
            VideoProfile(640, 480, 20, 600_000, maxPacket = 16 * 1024),
            VideoProfile(960, 720, 24, 1_200_000, maxPacket = 16 * 1024),
            VideoProfile(1280, 960, 30, 2_000_000, maxPacket = 16 * 1024),
        )

        /** null = kein Video: Bluetooth ist dafür zu langsam (oder gerade keine Verbindung). */
        fun forTransport(kind: TransportKind?, quality: Int = VideoQuality.MEDIUM): VideoProfile? = when (kind) {
            TransportKind.LAN, TransportKind.DIRECT -> LAN[VideoQuality.index(quality)]
            TransportKind.RELAY -> INTERNET[VideoQuality.index(quality)]
            TransportKind.BLUETOOTH, null -> null
        }

        /** Netz-Anruf über eine Bridge: wie im Internet, aber schärfer (siehe [NET]); über Bluetooth kein Video. */
        fun forNetCall(kind: TransportKind?, quality: Int = VideoQuality.MEDIUM): VideoProfile? =
            forTransport(kind)?.let { NET[VideoQuality.index(quality)] }

        /** 1:1-Anruf: in MeshUp nach dem Weg ([forTransport]), über eine Bridge [forNetCall]. */
        fun forCall(kind: TransportKind?, net: Boolean, quality: Int = VideoQuality.MEDIUM): VideoProfile? =
            if (net) forNetCall(kind, quality) else forTransport(kind, quality)

        /**
         * Gruppen-Video je Videoqualität: Jeder schickt sein Bild an jeden – deshalb kleiner und sparsamer als im
         * 1:1-Anruf ([GROUP_LAN] im WLAN, [GROUP_INTERNET] über einen Mesh-Node).
         */
        private val GROUP_LAN = listOf(
            VideoProfile(320, 240, 15, 250_000),
            VideoProfile(480, 360, 20, 450_000),
            VideoProfile(640, 480, 24, 800_000),
        )
        private val GROUP_INTERNET = listOf(
            VideoProfile(320, 240, 12, 150_000, maxPacket = 16 * 1024),
            VideoProfile(320, 240, 15, 200_000, maxPacket = 16 * 1024),
            VideoProfile(480, 360, 20, 400_000, maxPacket = 16 * 1024),
        )

        /** Gruppen-Video bei mittlerer Qualität (Standard). */
        val GROUP = GROUP_LAN[VideoQuality.MEDIUM]
        val GROUP_RELAY = GROUP_INTERNET[VideoQuality.MEDIUM]

        /**
         * Ein Encoder für alle Empfänger: Der langsamste Weg bestimmt das Profil. Über Bluetooth geht
         * kein Bild (diese Empfänger bekommen nur Ton); null = an niemanden.
         */
        fun forGroup(kinds: Collection<TransportKind?>, quality: Int = VideoQuality.MEDIUM): VideoProfile? {
            val usable = kinds.filter { it != null && it != TransportKind.BLUETOOTH }
            return when {
                usable.isEmpty() -> null
                TransportKind.RELAY in usable -> GROUP_INTERNET[VideoQuality.index(quality)]
                else -> GROUP_LAN[VideoQuality.index(quality)]
            }
        }

        /**
         * Geteilter Bildschirm: Schrift muss lesbar bleiben – mehr Pixel, dafür wenige Bilder je Sekunde.
         * [longSide] begrenzt die längere Seite.
         */
        fun screen(camera: VideoProfile): VideoProfile = when {
            camera.width <= GROUP_RELAY.width -> VideoProfile(720, 720, 6, 300_000, maxPacket = 16 * 1024)
            camera.bitrate <= 700_000 -> VideoProfile(960, 960, 8, 600_000, maxPacket = camera.maxPacket)
            else -> VideoProfile(1280, 1280, 12, 1_200_000, maxPacket = camera.maxPacket)
        }

        /** Größe für den Bildschirm-Encoder: Seitenverhältnis wie [width]×[height], längere Seite höchstens [longSide], Vielfache von 16. */
        fun screenSize(width: Int, height: Int, longSide: Int): Pair<Int, Int> {
            val scale = minOf(1.0, longSide.toDouble() / maxOf(width, height))
            val w = maxOf(16, (width * scale).toInt() and 15.inv())
            val h = maxOf(16, (height * scale).toInt() and 15.inv())
            return w to h
        }
    }
}

/** Videoqualität in Anrufen, 1:1 wie in Gruppen (Einstellungen → Verbindungen → Anrufe), Werte wie gespeichert. */
object VideoQuality {
    const val LOW = 0
    const val MEDIUM = 1
    const val HIGH = 2

    /** Gespeicherter Wert als Index (Unbekanntes = [MEDIUM]). */
    fun index(quality: Int): Int = if (quality in LOW..HIGH) quality else MEDIUM
}

/** Wie das empfangene Bild in die Anzeigefläche kommt. */
object VideoGeometry {
    /** Wie [scale], aber immer ganz zu sehen (geteilter Bildschirm), mit Rand. */
    fun fit(viewWidth: Float, viewHeight: Float, videoWidth: Int, videoHeight: Int, rotation: Int): Pair<Float, Float> {
        if (viewWidth <= 0f || viewHeight <= 0f || videoWidth <= 0 || videoHeight <= 0) return 1f to 1f
        val turned = rotation % 180 != 0
        val shownWidth = (if (turned) videoHeight else videoWidth).toFloat()
        val shownHeight = (if (turned) videoWidth else videoHeight).toFloat()
        val s = min(viewWidth / shownWidth, viewHeight / shownHeight)
        return (videoWidth * s / viewWidth) to (videoHeight * s / viewHeight)
    }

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
