package eu.threedns.meshup.files

import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.BitmapOverlay
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioTags
import eu.threedns.meshup.audio.WavInfo
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class MediaQuality(@StringRes val labelRes: Int) {
    LOW(R.string.files_quality_low),
    MEDIUM(R.string.files_quality_medium),
    HIGH(R.string.files_quality_high),
    ORIGINAL(R.string.files_quality_original),
    ;

    /** Name der Stufe in der Sprache der App. */
    val label: String get() = Strings.get(labelRes)
}

data class VideoInfo(
    /** Abmessungen wie angezeigt (Drehung berücksichtigt). */
    val width: Int,
    val height: Int,
    val fps: Float,
    val durationMs: Long,
    /** Gesamtbitrate des Originals in bit/s, 0 = unbekannt. */
    val bitrate: Int,
    val size: Long,
    val hasAudio: Boolean,
)

data class VideoPlan(
    val quality: MediaQuality,
    val width: Int,
    val height: Int,
    val fps: Float,
    val videoBitrate: Int,
    val audioBitrate: Int,
    val estimatedBytes: Long,
    /** false = Original ist schon kleiner/gleich — unverändert senden. */
    val transcode: Boolean,
)

/**
 * Bitrate aus Auflösung, Bildrate und Qualitätsstufe (H.264):
 *
 *   Bitrate = Breite × Höhe × Bits-pro-Pixel × 30 × (fps / 30)^0,75
 *
 * Höhere Bildraten brauchen weniger als linear mehr Bits, weil sich aufeinander
 * folgende Bilder ähnlicher sind. Die Bildrate selbst bleibt immer erhalten.
 */
object VideoPresets {
    fun shortSideLimit(q: MediaQuality): Int = when (q) {
        MediaQuality.LOW -> 480
        MediaQuality.MEDIUM -> 720
        MediaQuality.HIGH -> 1080
        MediaQuality.ORIGINAL -> Int.MAX_VALUE
    }

    fun bitsPerPixel(q: MediaQuality): Double = when (q) {
        MediaQuality.LOW -> 0.06
        MediaQuality.MEDIUM -> 0.085
        MediaQuality.HIGH -> 0.11
        MediaQuality.ORIGINAL -> 0.0
    }

    fun audioBitrate(q: MediaQuality): Int = when (q) {
        MediaQuality.LOW -> 64_000
        MediaQuality.MEDIUM -> 96_000
        else -> 128_000
    }

    /** Auf die kurze Seite [limit] verkleinern (nie vergrößern), gerade Pixelzahlen für den Encoder. */
    fun scaled(width: Int, height: Int, limit: Int): Pair<Int, Int> {
        val short = min(width, height)
        if (short <= limit) return even(width) to even(height)
        val f = limit.toDouble() / short
        return even((width * f).roundToInt()) to even((height * f).roundToInt())
    }

    private fun even(v: Int) = max(2, v - v % 2)

    fun videoBitrate(width: Int, height: Int, fps: Float, q: MediaQuality): Int {
        val f = (if (fps > 0) fps else 30f).coerceIn(10f, 120f)
        val raw = width.toDouble() * height * bitsPerPixel(q) * 30.0 * (f / 30.0).pow(0.75)
        return raw.toLong().coerceIn(200_000, 20_000_000).toInt()
    }

    fun plan(info: VideoInfo, q: MediaQuality): VideoPlan {
        if (q == MediaQuality.ORIGINAL) {
            return VideoPlan(q, info.width, info.height, info.fps, info.bitrate, 0, info.size, transcode = false)
        }
        val (w, h) = scaled(info.width, info.height, shortSideLimit(q))
        var video = videoBitrate(w, h, info.fps, q)
        val audio = if (info.hasAudio) audioBitrate(q) else 0
        val scaling = w != even(info.width) || h != even(info.height)
        // Nie über dem Original: wer schon klein ist, wird nicht aufgebläht.
        if (info.bitrate > 0) video = min(video, max(200_000, ((info.bitrate - audio) * 0.9).toInt()))
        val bytes = ((video.toLong() + audio) * info.durationMs / 8000.0 * 1.02).toLong()
        val worthIt = scaling || info.size <= 0 || bytes < info.size * 0.85
        return if (worthIt) {
            VideoPlan(q, w, h, info.fps, video, audio, bytes, transcode = true)
        } else {
            VideoPlan(q, info.width, info.height, info.fps, info.bitrate, 0, info.size, transcode = false)
        }
    }
}

class MediaCompressor(private val context: Context) {
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun sizeOf(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        } ?: context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
    }.getOrNull() ?: -1L

    fun nameOf(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun open(uri: Uri): java.io.InputStream? = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()

    fun mimeOf(uri: Uri): String = context.contentResolver.getType(uri)
        ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase())
        ?: "application/octet-stream"

    /** Die ersten Bytes der Datei (für [MediaSniffer]); null, wenn sie sich nicht lesen lässt. Nicht auf dem Hauptthread. */
    fun head(uri: Uri): ByteArray? = runCatching { context.contentResolver.openInputStream(uri)?.use(MediaSniffer::head) }.getOrNull()

    /**
     * Foto oder Video – nach den ersten Bytes, sonst nach dem gemeldeten MIME. Ein Bild-Kopf bleibt ein Bild, auch wenn
     * der Anbieter „video/…“ sagt (bewegte Fotos). Nicht auf dem Hauptthread.
     */
    fun kindOf(uri: Uri): MediaSniffer.Kind? = MediaSniffer.resolve(mimeOf(uri), head(uri))

    /** Gemeldeter MIME – außer der Inhalt widerspricht (etwa ein Foto, für das der Anbieter „video/…“ meldet). */
    fun contentMimeOf(uri: Uri, claimed: String = mimeOf(uri)): String = MediaSniffer.contentMime(claimed, head(uri))

    /** Titel, Interpret, Dauer und Cover einer Tondatei vor dem Senden; null, wenn sie sich nicht lesen lässt. Nicht auf dem Hauptthread. */
    fun probeAudio(uri: Uri): AudioTags? = runCatching {
        val r = MediaMetadataRetriever()
        val tags = try {
            r.setDataSource(context, uri)
            AudioTags.from(r)
        } finally {
            runCatching { r.release() }
        }
        // WAV: Titel und Interpret stehen in LIST/INFO (liest MediaMetadataRetriever nicht).
        if (tags.title != null && tags.artist != null) tags else tags.merged(runCatching { wavInfo(uri) }.getOrNull())
    }.onFailure { Log.w(TAG, "Ton nicht lesbar", it) }.getOrNull()

    private fun wavInfo(uri: Uri): WavInfo.Info? = context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
        java.io.FileInputStream(pfd.fileDescriptor).channel.use { channel ->
            WavInfo.read(channel.size()) { offset, length ->
                val buffer = java.nio.ByteBuffer.allocate(length)
                var at = offset
                while (buffer.hasRemaining()) {
                    val n = channel.read(buffer, at)
                    if (n <= 0) break
                    at += n
                }
                if (buffer.position() == 0) null else buffer.array().copyOf(buffer.position())
            }
        }
    }

    fun probe(uri: Uri): VideoInfo? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            fun meta(key: Int) = r.extractMetadata(key)
            var w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            var h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rotation = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) w = h.also { h = w }
            val duration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val bitrate = meta(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val frames = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0
            val hasAudio = meta(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val fps = frameRate(uri) ?: if (frames > 0 && duration > 0) frames * 1000f / duration else 30f
            VideoInfo(w, h, fps, duration, bitrate, sizeOf(uri), hasAudio)
        } finally {
            r.release()
        }
    }.onFailure { Log.w(TAG, "Video nicht lesbar", it) }.getOrNull()

    private fun frameRate(uri: Uri): Float? = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") != true) continue
                if (!f.containsKey(MediaFormat.KEY_FRAME_RATE)) return null
                // Je nach Container Integer oder Float.
                return runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                    .getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE) }
            }
            null
        } finally {
            ex.release()
        }
    }.getOrNull()?.takeIf { it in 1f..240f }

    /**
     * Echte Maße eines Fotos wie angezeigt (Drehung berücksichtigt), ohne es zu dekodieren; null = nicht lesbar. Für das
     * Datei-Angebot eines Originals – [thumbnail] liefert nur die Maße des Vorschaubilds. Nicht auf dem Hauptthread.
     */
    fun imageSize(uri: Uri): Pair<Int, Int>? = runCatching { OrientedImages.header(context, uri) }.getOrNull()
        ?.takeIf { it.width > 0 && it.height > 0 }
        ?.let { it.width to it.height }

    /**
     * Vorschaubild als JPEG samt Breite und Höhe (Video: erstes Bild, Foto: verkleinert). Beides steht wie angezeigt:
     * MediaMetadataRetriever dreht Videobilder selbst, Fotos dreht [OrientedImages] (EXIF bzw. HEIF) – so stimmen
     * Vorschau und Seitenverhältnis der Blase auch beim Empfänger.
     */
    fun thumbnail(uri: Uri, mime: String, maxSide: Int = 480): Pair<ByteArray, Pair<Int, Int>>? = runCatching {
        val bitmap: Bitmap? = if (mime.startsWith("video/")) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, uri)
                r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide)
            } finally {
                r.release()
            }
        } else if (mime.startsWith("image/")) {
            // Das Vorschaubild ist ein JPEG: Durchsichtiges (PNG in „Original“) auf Weiß statt schwarz.
            OrientedImages.decode(context, uri, maxSide)?.withWhiteBackground()
        } else {
            null
        }
        bitmap?.let { b ->
            val out = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 70, out)
            out.toByteArray() to (b.width to b.height)
        }
    }.getOrNull()

    /**
     * Video umkodieren (H.264 + AAC, MP4). Bildrate bleibt, Auflösung und Bitrate
     * nach [plan]. Läuft auf dem Hardware-Encoder; [onProgress] 0..1.
     */
    suspend fun transcode(
        uri: Uri,
        info: VideoInfo,
        plan: VideoPlan,
        softwareDecoder: Boolean = false,
        /** Status: Text, Zeichnungen und Emojis als durchsichtiges Bild über das ganze Video. */
        overlay: Bitmap? = null,
        /** > 0: nur so viele ms vom Anfang. */
        clipMs: Long = 0,
        onProgress: (Float) -> Unit,
    ): File =
        withContext(Dispatchers.Main) {
            val dir = File(context.cacheDir, "compress").apply { mkdirs() }
            val out = File(dir, "VID_${System.currentTimeMillis()}.mp4")
            coroutineScope {
                suspendCancellableCoroutine { cont ->
                    var progressJob: kotlinx.coroutines.Job? = null
                    val encoders = DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(plan.videoBitrate).build())
                        .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(max(plan.audioBitrate, 32_000)).build())
                        .setEnableFallback(true)
                        .build()
                    val builder = Transformer.Builder(context)
                    if (softwareDecoder) {
                        // Zweiter Versuch: Software-Decoder zuerst — manche Hardware-Decoder
                        // scheitern an der Ausgabe auf eine GL-Oberfläche.
                        val selector = MediaCodecSelector { mime, secure, tunneling ->
                            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
                        }
                        val decoders = DefaultDecoderFactory.Builder(context)
                            .setMediaCodecSelector(selector)
                            .setEnableDecoderFallback(true)
                            .build()
                        builder.setAssetLoaderFactory(DefaultAssetLoaderFactory(context, decoders, Clock.DEFAULT, null))
                    }
                    val transformer = builder
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setEncoderFactory(encoders)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                progressJob?.cancel()
                                Log.i(TAG, "Video: ${out.length() / 1024} KB, ${plan.width}×${plan.height}, ${plan.videoBitrate / 1000} kbit/s")
                                if (cont.isActive) cont.resume(out)
                            }

                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                progressJob?.cancel()
                                out.delete()
                                if (cont.isActive) cont.resumeWithException(exportException)
                            }
                        })
                        .build()
                    val limit = VideoPresets.shortSideLimit(plan.quality)
                    val effects = when {
                        // Mit Overlay feste Ausgabegröße: das Bild deckt dann genau das ganze Video ab.
                        overlay != null -> Effects(
                            emptyList(),
                            listOf(
                                Presentation.createForWidthAndHeight(plan.width, plan.height, Presentation.LAYOUT_SCALE_TO_FIT),
                                OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(Bitmap.createScaledBitmap(overlay, plan.width, plan.height, true)))),
                            ),
                        )
                        min(info.width, info.height) > limit -> Effects(emptyList(), listOf(Presentation.createForShortSide(limit)))
                        else -> Effects.EMPTY
                    }
                    val media = MediaItem.Builder().setUri(uri).apply {
                        if (clipMs > 0) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(clipMs).build())
                    }.build()
                    val item = EditedMediaItem.Builder(media).setEffects(effects).build()
                    transformer.start(item, out.absolutePath)
                    progressJob = launch {
                        val holder = ProgressHolder()
                        while (isActive) {
                            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                            delay(250)
                        }
                    }
                    cont.invokeOnCancellation {
                        progressJob?.cancel()
                        // Der Transformer will seinen eigenen Thread (Main); abgebrochen wird womöglich von woanders
                        // („Abbrechen“ in der Benachrichtigung, ein abgebrochenes Album).
                        mainHandler.post {
                            transformer.cancel()
                            out.delete()
                        }
                    }
                }
            }
        }

    companion object {
        private const val TAG = "MediaCompressor"
    }
}
