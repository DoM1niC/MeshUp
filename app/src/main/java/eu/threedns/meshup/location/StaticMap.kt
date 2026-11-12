package eu.threedns.meshup.location

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Build
import android.util.Log
import android.util.LruCache
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

/**
 * Kleine statische Karte als Vorschau in der Chat-Blase — ohne osmdroid: die OSM-Kacheln
 * rund um den Punkt werden geladen und zu einem Bild zusammengesetzt. Der Punkt liegt
 * genau in der Bildmitte; die Stecknadel legt die Oberfläche darüber.
 *
 * Nach den Nutzungsregeln der OSM-Kachelserver: eigener User-Agent, Kacheln mindestens
 * 7 Tage auf der Platte zwischenspeichern, nur wenige Downloads gleichzeitig. Cache und
 * Download-Begrenzung gelten prozessweit, mehrere Instanzen sind also unkritisch.
 */
class StaticMap(context: Context) {
    private val tileDir = File(context.applicationContext.cacheDir, "tiles")
    private val userAgent = userAgent(context.applicationContext)

    /** Fertiges Bild aus dem Speicher, ohne zu laden — gegen Flackern beim Scrollen. */
    fun peek(lat: Double, lon: Double, zoom: Int, widthPx: Int, heightPx: Int): Bitmap? =
        memory.get(cacheKey(lat, lon, zoom.coerceIn(0, MapTiles.MAX_ZOOM), widthPx, heightPx))

    /**
     * Karte mit [widthPx] × [heightPx] Pixeln um ([lat], [lon]) in Zoomstufe [zoom] (0–19).
     * Fehlende Kacheln bleiben hellgrau; null, wenn gar keine Kachel zu bekommen war.
     * Das Bild kann aus dem Cache stammen und darf weder verändert noch recycelt werden.
     */
    suspend fun render(lat: Double, lon: Double, zoom: Int, widthPx: Int, heightPx: Int): Bitmap? {
        if (widthPx <= 0 || heightPx <= 0 || !lat.isFinite() || !lon.isFinite()) return null
        val z = zoom.coerceIn(0, MapTiles.MAX_ZOOM)
        val key = cacheKey(lat, lon, z, widthPx, heightPx)
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            prune()
            // Linke obere Bildecke in Weltpixeln, ganzzahlig, damit die Kacheln scharf bleiben.
            val left = floor(MapTiles.lonToX(lon, z) - widthPx / 2.0)
            val top = floor(MapTiles.latToY(lat, z) - heightPx / 2.0)
            val tiles = buildList {
                for (ty in MapTiles.tileIndex(top)..MapTiles.tileIndex(top + heightPx - 1)) {
                    if (!MapTiles.isValidTileY(ty, z)) continue // jenseits der Grenzbreite
                    for (tx in MapTiles.tileIndex(left)..MapTiles.tileIndex(left + widthPx - 1)) add(tx to ty)
                }
            }
            val loaded = coroutineScope {
                tiles.map { (tx, ty) -> async { tile(z, MapTiles.wrapTileX(tx, z), ty) } }.awaitAll()
            }
            if (loaded.all { it == null }) return@withContext null
            val bitmap = createBitmap(widthPx, heightPx)
            val canvas = Canvas(bitmap)
            canvas.drawColor(MISSING_TILE)
            tiles.forEachIndexed { i, (tx, ty) ->
                val image = loaded[i] ?: return@forEachIndexed
                val x = (tx * MapTiles.TILE_SIZE - left).toFloat()
                val y = (ty * MapTiles.TILE_SIZE - top).toFloat()
                canvas.drawBitmap(image, x, y, null)
            }
            // Lückenhafte Bilder nicht merken: beim nächsten Mal die fehlenden Kacheln erneut versuchen.
            if (loaded.none { it == null }) memory.put(key, bitmap)
            bitmap
        }
    }

    /**
     * Eine Kachel als PNG, so wie der Server sie schickt – für die Karte am Computer (DesktopApi „mapTile“), die selbst
     * nichts aus dem Netz lädt. Dieselbe Platte und dieselben Regeln wie [render]; null, wenn es sie nicht gibt.
     */
    suspend fun tilePng(z: Int, x: Int, y: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (z !in 0..MapTiles.MAX_ZOOM || x !in 0 until MapTiles.tileCount(z) || !MapTiles.isValidTileY(y, z)) return@withContext null
        prune()
        val file = File(tileDir, "$z/$x/$y.png")
        if (!file.isFresh()) lockFor(z, x, y).withLock { if (!file.isFresh()) download(z, x, y, file) }
        file.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
    }

    /** Kachel von der Platte, wenn jünger als 7 Tage; sonst frisch vom Server, notfalls die alte. */
    private suspend fun tile(z: Int, x: Int, y: Int): Bitmap? {
        val file = File(tileDir, "$z/$x/$y.png")
        if (file.isFresh()) decode(file)?.let { return it }
        // Gleichzeitige Anfragen derselben Kachel warten aufeinander und laden sie nur einmal.
        return lockFor(z, x, y).withLock {
            if (file.isFresh()) decode(file)?.let { return@withLock it }
            download(z, x, y, file) ?: decode(file)
        }
    }

    private suspend fun download(z: Int, x: Int, y: Int, target: File): Bitmap? = downloads.withPermit {
        try {
            val connection = eu.threedns.meshup.net.NetProxy.open(URI(MapTiles.tileUrl(z, x, y)).toURL()) as HttpURLConnection
            try {
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.setRequestProperty("User-Agent", userAgent)
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    Log.d(TAG, "Kachel $z/$x/$y: HTTP $code")
                    return@withPermit null
                }
                val bytes = connection.inputStream.use { it.readBytes() }
                // Nur echte Bilder speichern, keine Fehlerseiten.
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withPermit null
                store(target, bytes)
                bitmap
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            Log.d(TAG, "Kachel $z/$x/$y: ${e.message}")
            null
        }
    }

    /** Erst in eine Temp-Datei, dann umbenennen — so liest niemand eine halbe Kachel. */
    private fun store(target: File, bytes: ByteArray) {
        val dir = target.parentFile ?: return
        runCatching {
            dir.mkdirs()
            val tmp = File.createTempFile("tile", ".tmp", dir)
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) tmp.delete()
        }.onFailure { Log.d(TAG, "Kachel nicht gespeichert: ${it.message}") }
    }

    /** Einmal pro Prozess: Kacheln, die 30 Tage lang niemand gebraucht hat, wegräumen. */
    private fun prune() {
        if (!pruned.compareAndSet(false, true)) return
        val limit = System.currentTimeMillis() - PRUNE_AFTER_MS
        tileDir.walkBottomUp().filter { it.isFile && it.lastModified() < limit }.forEach { it.delete() }
    }

    private fun File.isFresh(): Boolean = System.currentTimeMillis() - lastModified() < MAX_AGE_MS

    private fun decode(file: File): Bitmap? = if (file.isFile) BitmapFactory.decodeFile(file.path) else null

    companion object {
        private const val TAG = "StaticMap"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 8_000
        private const val MISSING_TILE = 0xFFE5E5E5.toInt()
        private val MAX_AGE_MS = TimeUnit.DAYS.toMillis(7)
        private val PRUNE_AFTER_MS = TimeUnit.DAYS.toMillis(30)

        /** Fertige Vorschaubilder. */
        private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }

        /** Höchstens sechs Kachel-Downloads gleichzeitig. */
        private val downloads = Semaphore(6)

        /** Sperren je Kachel, auf eine feste Anzahl verteilt. */
        private val tileLocks = Array(64) { Mutex() }

        private val pruned = AtomicBoolean(false)

        private fun lockFor(z: Int, x: Int, y: Int): Mutex =
            tileLocks[Math.floorMod(31 * (31 * z + x) + y, tileLocks.size)]

        private fun cacheKey(lat: Double, lon: Double, zoom: Int, widthPx: Int, heightPx: Int): String =
            "%.5f,%.5f@%d:%dx%d".format(Locale.US, lat, lon, zoom, widthPx, heightPx)

        /** „MeshUp/0.1.0 (eu.threedns.meshup)“ — so verlangen es die OSM-Regeln. */
        private fun userAgent(context: Context): String {
            val version = runCatching {
                val pm = context.packageManager
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, 0)
                }
                info.versionName
            }.getOrNull() ?: "0"
            return "MeshUp/$version (${context.packageName})"
        }
    }
}
