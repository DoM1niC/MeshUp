package eu.threedns.meshup.cutout

import android.content.Context
import eu.threedns.meshup.crypto.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Die Modelle zum Freistellen (Lizenzen in docs/funktionen.md „Sticker“ und unter Einstellungen → Hilfe → Lizenzen):
 *
 *  - **U²-Netp** (Apache-2.0, github.com/xuebinqin/U-2-Net; nach TFLite mit fp16-Gewichten konvertiert, 2,3 MB) – eingebaut,
 *    schätzt das Motiv. Allein genügt es für klare Motive; Haare und unruhige Hintergründe gelingen schlechter.
 *  - **MagicTouch** (MediaPipe, Apache-2.0, 6,2 MB) – „Motiv an diesem Punkt“ mit genauen Kanten. Wird beim ersten Gebrauch
 *    von [MAGIC_TOUCH_URL] geladen (die Datei ist nicht in der APK, damit sie klein bleibt), geprüft gegen [MAGIC_TOUCH_SHA256]
 *    und unter filesDir/models abgelegt (nicht im Backup – sie lässt sich jederzeit neu laden).
 */
object CutoutModels {
    const val U2NETP_ASSET = "cutout/u2netp_320_fp16.tflite"

    const val MAGIC_TOUCH_FILE = "magic_touch_512.tflite"
    const val MAGIC_TOUCH_URL = "https://meshup.3xd.eu/models/magic_touch_512.tflite"
    const val MAGIC_TOUCH_SHA256 = "e24338a717c1b7ad8d159666677ef400babb7f33b8ad60c4d96db4ecf694cd25"
    const val MAGIC_TOUCH_BYTES = 6_227_884L

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    fun dir(context: Context): File = File(context.filesDir, "models")

    /** MagicTouch, wenn es vollständig geladen ist; sonst null. */
    fun magicTouch(context: Context): File? = File(dir(context), MAGIC_TOUCH_FILE).takeIf { it.isFile && it.length() == MAGIC_TOUCH_BYTES }

    /**
     * MagicTouch laden (abbrechbar über die Coroutine): [onProgress] mit 0…1. Erst unter einem vorläufigen Namen, geprüft per
     * SHA-256, dann an seinen Platz – eine halbe oder fremde Datei wird nie benutzt. Wirft bei Netz- oder Prüffehler.
     */
    suspend fun download(context: Context, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        magicTouch(context)?.let { return@withContext it }
        val dir = dir(context).apply { mkdirs() }
        val target = File(dir, MAGIC_TOUCH_FILE)
        val tmp = File(dir, "$MAGIC_TOUCH_FILE.part")
        val connection = eu.threedns.meshup.net.NetProxy.open(URL(MAGIC_TOUCH_URL)) as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            connection.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MAGIC_TOUCH_BYTES) throw IOException("Modell größer als erwartet")
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        onProgress(done.toFloat() / MAGIC_TOUCH_BYTES)
                    }
                }
            }
            if (done != MAGIC_TOUCH_BYTES || digest.digest().toHex() != MAGIC_TOUCH_SHA256) throw IOException("Prüfsumme des Modells stimmt nicht")
            if (!tmp.renameTo(target)) throw IOException("Modell nicht abgelegt")
            target
        } finally {
            connection.disconnect()
            tmp.delete()
        }
    }

    /** Geladenes MagicTouch wieder löschen (Speicher verwalten). */
    fun deleteMagicTouch(context: Context) {
        File(dir(context), MAGIC_TOUCH_FILE).delete()
    }
}
