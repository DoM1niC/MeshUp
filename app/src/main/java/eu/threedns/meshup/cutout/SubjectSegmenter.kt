package eu.threedns.meshup.cutout

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Motiv freistellen auf dem Gerät – ohne Google-Dienste: quelloffene Modelle ([CutoutModels]) über die eigenständige Laufzeit
 * LiteRT (TensorFlow Lite, Apache-2.0, `com.google.ai.edge.litert:litert`; nicht die Play-Services-Variante).
 *
 *  - [auto]: „Freistellen“ – U²-Netp (eingebaut) schätzt das Motiv; ist MagicTouch geladen, zeichnet es die Kanten genau nach
 *    ([CutoutPipeline]).
 *  - [tap]: „Motiv antippen“ – MagicTouch schneidet aus, was unter dem Finger liegt (nur mit geladenem MagicTouch).
 *
 * Gerechnet wird im Hintergrund, immer nur eine Aufgabe zugleich; die Modelle bleiben geladen, bis [close] (Editor zu). Fehlt
 * die Laufzeit für die Prozessorart des Geräts (die App liefert sie nur für ARM, in Testbauten auch x86_64), ist das
 * Freistellen nicht verfügbar – Radierer und Zuschneiden gehen trotzdem.
 */
class SubjectSegmenter(private val context: Context) {
    private val lock = Mutex()
    private var saliency: Interpreter? = null
    private var touch: Interpreter? = null
    private var saliencyFailed = false
    private var touchFailed = false

    /** Eingabe für MagicTouch (RGB 0…1, 512²) des zuletzt benutzten Bilds – mehrere Tipps rechnen sie nicht neu. */
    private var touchImage: Bitmap? = null
    private var touchRgb: FloatArray? = null

    /** Ist MagicTouch (genaue Kanten, Motiv antippen) auf dem Gerät? */
    fun touchAvailable(): Boolean = CutoutModels.magicTouch(context) != null

    /**
     * Motiv von [bitmap] automatisch – Maske in der Größe des Bilds; null = Freistellen nicht verfügbar bzw. fehlgeschlagen.
     */
    suspend fun auto(bitmap: Bitmap): CutoutMask? = withContext(Dispatchers.Default) {
        lock.withLock {
            val u2 = loadSaliency() ?: return@withLock null
            runCatching {
                val prob = runSaliency(u2, bitmap)
                val mt = loadTouch()
                val result = CutoutPipeline.auto(prob, { x, y -> mt?.let { runTouch(it, bitmap, x, y) } })
                CutoutMask.fromModel(result, CutoutPipeline.TOUCH_SIDE, CutoutPipeline.TOUCH_SIDE, bitmap.width, bitmap.height)
            }.onFailure { Log.w(TAG, "Freistellen fehlgeschlagen", it) }.getOrNull()
        }
    }

    /**
     * Motiv unter dem Punkt ([x], [y] als Anteile 0…1 des Bilds) – Maske in der Größe des Bilds; null = MagicTouch nicht da
     * bzw. fehlgeschlagen.
     */
    suspend fun tap(bitmap: Bitmap, x: Float, y: Float): CutoutMask? = withContext(Dispatchers.Default) {
        lock.withLock {
            val mt = loadTouch() ?: return@withLock null
            runCatching {
                val prob = runTouch(mt, bitmap, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                CutoutMask.fromModel(prob, CutoutPipeline.TOUCH_SIDE, CutoutPipeline.TOUCH_SIDE, bitmap.width, bitmap.height)
            }.onFailure { Log.w(TAG, "Antippen fehlgeschlagen", it) }.getOrNull()
        }
    }

    private fun runSaliency(model: Interpreter, bitmap: Bitmap): FloatArray {
        val side = CutoutPipeline.SALIENCY_SIDE
        val pixels = pixelsOf(bitmap, side)
        val input = ByteBuffer.allocateDirect(side * side * 3 * 4).order(ByteOrder.nativeOrder())
        // RGB/255, dann (x − mean) / std wie beim Training von U²-Net (NHWC).
        for (p in pixels) {
            input.putFloat((((p shr 16) and 0xFF) / 255f - MEAN[0]) / STD[0])
            input.putFloat((((p shr 8) and 0xFF) / 255f - MEAN[1]) / STD[1])
            input.putFloat(((p and 0xFF) / 255f - MEAN[2]) / STD[2])
        }
        return run(model, input, side)
    }

    private fun runTouch(model: Interpreter, bitmap: Bitmap, x: Float, y: Float): FloatArray {
        val side = CutoutPipeline.TOUCH_SIDE
        val rgb = touchRgb?.takeIf { touchImage === bitmap } ?: run {
            val pixels = pixelsOf(bitmap, side)
            FloatArray(pixels.size * 3) { i ->
                val p = pixels[i / 3]
                when (i % 3) {
                    0 -> ((p shr 16) and 0xFF) / 255f
                    1 -> ((p shr 8) and 0xFF) / 255f
                    else -> (p and 0xFF) / 255f
                }
            }.also {
                touchRgb = it
                touchImage = bitmap
            }
        }
        // Vierter Kanal: eine gefüllte Kreisscheibe (Radius 5 px) um den Tipp, sonst 0.
        val cx = x * side
        val cy = y * side
        val input = ByteBuffer.allocateDirect(side * side * 4 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until side * side) {
            input.putFloat(rgb[i * 3])
            input.putFloat(rgb[i * 3 + 1])
            input.putFloat(rgb[i * 3 + 2])
            val dx = i % side + 0.5f - cx
            val dy = i / side + 0.5f - cy
            input.putFloat(if (dx * dx + dy * dy <= TAP_RADIUS * TAP_RADIUS) 1f else 0f)
        }
        return run(model, input, side)
    }

    private fun run(model: Interpreter, input: ByteBuffer, side: Int): FloatArray {
        input.rewind()
        val output = ByteBuffer.allocateDirect(side * side * 4).order(ByteOrder.nativeOrder())
        model.run(input, output)
        output.rewind()
        return FloatArray(side * side).also { output.asFloatBuffer().get(it) }
    }

    private fun loadSaliency(): Interpreter? {
        saliency?.let { return it }
        if (saliencyFailed) return null
        return open { mapAsset(CutoutModels.U2NETP_ASSET) }.also {
            saliency = it
            saliencyFailed = it == null
        }
    }

    private fun loadTouch(): Interpreter? {
        touch?.let { return it }
        if (touchFailed) return null
        val file = CutoutModels.magicTouch(context) ?: return null
        return open { mapFile(file) }.also {
            touch = it
            touchFailed = it == null
        }
    }

    private fun open(model: () -> MappedByteBuffer): Interpreter? = try {
        Interpreter(model(), Interpreter.Options().apply { setNumThreads(max(1, min(4, Runtime.getRuntime().availableProcessors()))) })
    } catch (e: Throwable) {
        // UnsatisfiedLinkError (keine Laufzeit für diese Prozessorart), fehlende oder kaputte Modelldatei.
        Log.w(TAG, "Modell nicht geladen", e)
        null
    }

    private fun mapAsset(name: String): MappedByteBuffer =
        context.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }

    private fun mapFile(file: File): MappedByteBuffer = FileInputStream(file).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()) }

    /** Modelle freigeben (Editor geschlossen) – der Speicher (einige hundert MB) gehört dann wieder dem Rest der App. */
    suspend fun close() = lock.withLock {
        saliency?.close()
        touch?.close()
        saliency = null
        touch = null
        touchFailed = false
        touchImage = null
        touchRgb = null
    }

    companion object {
        private const val TAG = "SubjectSegmenter"
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private const val TAP_RADIUS = 5f

        /**
         * Pixel (ARGB) von [bitmap] gestreckt auf [side]² – mit Glättung: erst halbieren (2×2-Mittel, so filtert Android beim
         * genauen Halbieren), solange das Bild mindestens doppelt so groß ist, dann ein bilinearer Schritt. Ohne das kippten die
         * Masken bei großen Fotos (Treppeneffekte verwirren die Modelle).
         */
        fun pixelsOf(bitmap: Bitmap, side: Int): IntArray {
            var current = bitmap
            while (min(current.width, current.height) >= 2 * side) {
                val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
                if (current !== bitmap) current.recycle()
                current = half
            }
            val scaled = if (current.width == side && current.height == side) current else Bitmap.createScaledBitmap(current, side, side, true)
            if (current !== bitmap && current !== scaled) current.recycle()
            val pixels = IntArray(side * side)
            scaled.getPixels(pixels, 0, side, 0, 0, side, side)
            if (scaled !== bitmap) scaled.recycle()
            return pixels
        }
    }
}
