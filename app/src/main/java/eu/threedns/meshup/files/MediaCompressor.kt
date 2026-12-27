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
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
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
    /** Bitrate der Tonspur des Originals in bit/s, 0 = unbekannt oder kein Ton. */
    val audioBitrate: Int = 0,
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

    /** Mehr bekommt der AAC-Encoder nie – auch nicht bei unkomprimiertem Ton im Original. */
    const val MAX_AUDIO_BITRATE = 320_000

    /**
     * Ton, der nicht schlechter werden soll (Status): die Vorgabe der Stufe, aber nie weniger kbit/s als die Tonspur des
     * Originals – umgewandelt wird sie ohnehin (AAC), mit weniger Bits käme hörbar Schlechteres heraus. 0 ohne Ton.
     */
    fun audioBitrateKeeping(info: VideoInfo, q: MediaQuality): Int =
        if (!info.hasAudio) 0 else max(audioBitrate(q), min(info.audioBitrate, MAX_AUDIO_BITRATE))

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
            VideoInfo(w, h, fps, duration, bitrate, sizeOf(uri), hasAudio, if (hasAudio) audioBitrate(uri) else 0)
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
     * Bitrate der Tonspur in bit/s, 0 = nicht zu ermitteln. Die Angabe der Datei, sonst (Opus in MP4 trägt oft keine)
     * gemessen an den ersten [AUDIO_MEASURE_US] der Spur – nur die Größen der Pakete, ohne sie zu lesen.
     */
    private fun audioBitrate(uri: Uri): Int = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
                if (f.containsKey(MediaFormat.KEY_BIT_RATE)) f.getInteger(MediaFormat.KEY_BIT_RATE).takeIf { it > 0 }?.let { return it }
                ex.selectTrack(i)
                val first = ex.sampleTime
                if (first < 0) return 0
                var bytes = 0L
                var last = first
                while (ex.sampleTime in first..first + AUDIO_MEASURE_US) {
                    bytes += max(0L, ex.sampleSize)
                    last = ex.sampleTime
                    if (!ex.advance()) break
                }
                // Das letzte gezählte Paket dauert auch noch: bis zum nächsten bzw. zum Ende der Spur.
                val end = ex.sampleTime.takeIf { it > last }
                    ?: if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else last
                val span = end - first
                return if (span > 0) (bytes * 8_000_000 / span).toInt() else 0
            }
            0
        } finally {
            ex.release()
        }
    }.getOrDefault(0)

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
     * Bilder für den Filmstreifen des Video-Editors: je eins zu [timesMs] (ms der Quelle), höchstens [maxSide] Pixel, wie
     * angezeigt gedreht. Das nächste Schlüsselbild – schnell statt genau. [onFrame] bekommt jedes, sobald es da ist (im
     * Kontext des Aufrufers); was sich nicht lesen lässt, fehlt einfach.
     */
    suspend fun frames(uri: Uri, timesMs: List<Long>, maxSide: Int, onFrame: suspend (Int, Bitmap) -> Unit) {
        val r = MediaMetadataRetriever()
        try {
            val opened = withContext(Dispatchers.IO) { runCatching { r.setDataSource(context, uri) }.isSuccess }
            if (!opened) return
            timesMs.forEachIndexed { i, ms ->
                val frame = withContext(Dispatchers.IO) {
                    runCatching { r.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide) }.getOrNull()
                }
                if (frame != null) onFrame(i, frame)
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { r.release() } }
        }
    }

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
        /** Nur dieser Ausschnitt (Anfang und Ende in ms der Quelle); null = das ganze Video. */
        clip: ClipRange? = null,
        /** Musik statt des Tons aus dem Video (Status); endet spätestens mit dem Bild. */
        sound: Soundtrack? = null,
        onProgress: (Float) -> Unit,
    ): File {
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
        return export(
            uri,
            encoders(plan.videoBitrate, if (sound != null) StillVideo.AUDIO_BITRATE else max(plan.audioBitrate, 32_000)),
            effects,
            reencode = true,
            trimOptimization = false,
            softwareDecoder = softwareDecoder,
            clip = clip,
            sound = sound?.limited(clip?.lengthMs ?: info.durationMs),
            summary = "${plan.width}×${plan.height}, ${plan.videoBitrate / 1000} kbit/s",
            onProgress = onProgress,
        )
    }

    /**
     * Status mit Musik: aus dem fertigen Bild [image] und dem Ausschnitt [sound] ein Video (H.264 + AAC, MP4) – so hört die Musik
     * auch, wer eine ältere Version oder ein anderes Netz (WhatsApp) benutzt. So lang wie der Ausschnitt.
     */
    suspend fun stillVideo(image: Bitmap, sound: Soundtrack, softwareDecoder: Boolean = false, onProgress: (Float) -> Unit): File {
        val (width, height) = StillVideo.size(image.width, image.height)
        val picture = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "compress").apply { mkdirs() }
            File.createTempFile("bild", ".png", dir).also { file ->
                file.outputStream().use { Bitmap.createScaledBitmap(image, width, height, true).withWhiteBackground().compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        try {
            val video = VideoEncoderSettings.Builder().setBitrate(StillVideo.VIDEO_BITRATE).setiFrameIntervalSeconds(StillVideo.KEYFRAME_SECONDS).build()
            return export(
                Uri.fromFile(picture),
                encoders(video, StillVideo.AUDIO_BITRATE),
                Effects.EMPTY,
                reencode = true,
                trimOptimization = false,
                softwareDecoder = softwareDecoder,
                clip = null,
                sound = sound,
                still = true,
                summary = "Bild mit Musik ${width}×$height, ${sound.clip.lengthMs} ms",
                onProgress = onProgress,
            )
        } finally {
            picture.delete()
        }
    }

    /**
     * Videonotiz ([VideoNote]): quadratisch aus der Mitte zugeschnitten (die kurze Seite, höchstens [VideoNote.SIZE]),
     * H.264 + AAC, feste mäßige Bitrate; [clip] = nur der Anfang einer zu langen Aufnahme. Die Bildrate bleibt.
     */
    suspend fun transcodeVideoNote(uri: Uri, info: VideoInfo, clip: ClipRange?, softwareDecoder: Boolean = false, onProgress: (Float) -> Unit): File {
        val side = VideoNote.side(info.width, info.height).takeIf { it > 0 } ?: VideoNote.SIZE
        val effects = Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(side, side, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)))
        return export(
            uri,
            encoders(VideoNote.VIDEO_BITRATE, VideoNote.AUDIO_BITRATE),
            effects,
            reencode = true,
            trimOptimization = false,
            softwareDecoder = softwareDecoder,
            clip = clip,
            summary = "Videonotiz ${side}×$side, ${VideoNote.VIDEO_BITRATE / 1000} kbit/s",
            onProgress = onProgress,
        )
    }

    /**
     * Video in „Original“ zuschneiden (Chat): so wenig wie möglich anfassen. Nur das Ende weg – die Spuren werden unverändert
     * umgepackt (MP4). Mit Anfang neu umgewandelt wird nur das Stück bis zum nächsten Schlüsselbild, der Rest umgepackt
     * (Media3-Trim-Optimierung); geht das nicht (Format, Spuren), wandelt der Transformer das Ganze um – im Codec und in
     * der Auflösung des Originals, mit dessen Bitrate. Ohne Effekte, ohne erzwungenes H.264.
     */
    suspend fun trim(uri: Uri, info: VideoInfo?, clip: ClipRange, softwareDecoder: Boolean = false, onProgress: (Float) -> Unit): File {
        val video = info?.bitrate?.takeIf { it > 0 }?.let { max(MIN_KEEP_BITRATE, it - VideoPresets.audioBitrate(MediaQuality.ORIGINAL)) }
        return export(
            uri,
            encoders(video, VideoPresets.audioBitrate(MediaQuality.ORIGINAL)),
            Effects.EMPTY,
            reencode = false,
            trimOptimization = clip.startMs > 0,
            softwareDecoder = softwareDecoder,
            clip = clip,
            summary = "Original zugeschnitten, ${clip.startMs}–${clip.endMs} ms",
            onProgress = onProgress,
        )
    }

    /** Encoder mit Bitrate [videoBitrate] (null = Vorgabe des Encoders) und [audioBitrate]; Rückfall auf andere Encoder. */
    private fun encoders(videoBitrate: Int?, audioBitrate: Int): DefaultEncoderFactory =
        encoders(videoBitrate?.let { VideoEncoderSettings.Builder().setBitrate(it).build() } ?: VideoEncoderSettings.DEFAULT, audioBitrate)

    private fun encoders(video: VideoEncoderSettings, audioBitrate: Int): DefaultEncoderFactory =
        DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(video)
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(audioBitrate).build())
            .setEnableFallback(true)
            .build()

    /**
     * Ein Durchlauf des Transformers nach `cache/compress/VID_….mp4`. [reencode]: H.264 + AAC erzwingen (sonst bleiben
     * Codecs, wo es geht); [trimOptimization]: beim Schneiden am Anfang nur das erste Stück umwandeln; [clip]: Anfang und
     * Ende (ClippingConfiguration – ab dem Anfang wird umgewandelt, sonst nur umgepackt); [sound]: Musik statt des Tons aus
     * [uri]; [still]: [uri] ist ein Bild und steht so lange, wie [sound] dauert.
     */
    // experimentalSetTrimOptimizationEnabled trägt einen eigenen Marker (nicht UnstableApi, den lint.xml schon freigibt).
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.ExperimentalApi::class])
    private suspend fun export(
        uri: Uri,
        encoders: DefaultEncoderFactory,
        effects: Effects,
        reencode: Boolean,
        trimOptimization: Boolean,
        softwareDecoder: Boolean,
        clip: ClipRange?,
        summary: String,
        sound: Soundtrack? = null,
        still: Boolean = false,
        onProgress: (Float) -> Unit,
    ): File =
        withContext(Dispatchers.Main) {
            val dir = File(context.cacheDir, "compress").apply { mkdirs() }
            val out = File(dir, "VID_${System.currentTimeMillis()}.mp4")
            coroutineScope {
                suspendCancellableCoroutine { cont ->
                    var progressJob: kotlinx.coroutines.Job? = null
                    val builder = Transformer.Builder(context)
                    if (softwareDecoder || sound != null) {
                        val decoders = DefaultDecoderFactory.Builder(context).setEnableDecoderFallback(true)
                        if (softwareDecoder) {
                            // Zweiter Versuch: Software-Decoder zuerst — manche Hardware-Decoder
                            // scheitern an der Ausgabe auf eine GL-Oberfläche.
                            decoders.setMediaCodecSelector { mime, secure, tunneling ->
                                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
                            }
                        }
                        builder.setAssetLoaderFactory(
                            if (sound == null) {
                                DefaultAssetLoaderFactory(context, decoders.build(), Clock.DEFAULT, null)
                            } else {
                                DefaultAssetLoaderFactory(
                                    context,
                                    decoders.build(),
                                    Clock.DEFAULT,
                                    exactAudio(context),
                                    DataSourceBitmapLoader.Builder(context).build(),
                                )
                            },
                        )
                    }
                    if (reencode) builder.setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    if (trimOptimization) builder.experimentalSetTrimOptimizationEnabled(true)
                    val transformer = builder
                        .setEncoderFactory(encoders)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                progressJob?.cancel()
                                val optimized = if (trimOptimization) ", Trim-Optimierung ${exportResult.optimizationResult}" else ""
                                Log.i(TAG, "Video: ${out.length() / 1024} KB, $summary$optimized")
                                if (cont.isActive) cont.resume(out)
                            }

                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                progressJob?.cancel()
                                out.delete()
                                if (cont.isActive) cont.resumeWithException(exportException)
                            }
                        })
                        .build()
                    val media = MediaItem.Builder().setUri(uri).apply {
                        clip?.let { setClippingConfiguration(clipping(it)) }
                        if (still && sound != null) setImageDurationMs(sound.clip.lengthMs)
                    }.build()
                    val item = EditedMediaItem.Builder(media).setEffects(effects)
                    if (sound == null) {
                        transformer.start(item.build(), out.absolutePath)
                    } else {
                        if (still) item.setFrameRate(StillVideo.FPS) else item.setRemoveAudio(true)
                        val music = MediaItem.Builder().setUri(Uri.fromFile(sound.file)).setClippingConfiguration(clipping(sound.clip)).build()
                        val sequences = listOf(
                            EditedMediaItemSequence.withVideoFrom(listOf(item.build())),
                            EditedMediaItemSequence.withAudioFrom(listOf(EditedMediaItem.Builder(music).setRemoveVideo(true).build())),
                        )
                        transformer.start(Composition.Builder(sequences).build(), out.absolutePath)
                    }
                    progressJob = launch {
                        val holder = ProgressHolder()
                        while (isActive) {
                            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                            delay(250)
                        }
                    }
                    cont.invokeOnCancellation {
                        progressJob.cancel()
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

    /** Ausschnitt für Media3: Anfang nur, wenn er nicht 0 ist (sonst bliebe Umpacken möglich), Ende wie gewünscht. */
    private fun clipping(clip: ClipRange): MediaItem.ClippingConfiguration =
        MediaItem.ClippingConfiguration.Builder().apply {
            if (clip.startMs > 0) setStartPositionMs(clip.startMs)
            setEndPositionMs(clip.endMs)
        }.build()

    companion object {
        private const val TAG = "MediaCompressor"

        /**
         * Quelle für Musik, die an einer bestimmten Stelle beginnt: MP3 springt sonst nur ungefähr (bei variabler Bitrate Sekunden
         * daneben). Editor und Umwandlung nehmen beide diese – so klingt der Status genau wie beim Aussuchen.
         */
        fun exactAudio(context: Context): DefaultMediaSourceFactory =
            DefaultMediaSourceFactory(context, DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING))

        /** Original zugeschnitten: Videobitrate nie darunter, falls die Angabe der Datei Unsinn ist. */
        private const val MIN_KEEP_BITRATE = 500_000

        /** So viel vom Anfang der Tonspur reicht, um ihre Bitrate zu messen (auch bei stundenlangen Videos schnell). */
        private const val AUDIO_MEASURE_US = 60_000_000L
    }
}
