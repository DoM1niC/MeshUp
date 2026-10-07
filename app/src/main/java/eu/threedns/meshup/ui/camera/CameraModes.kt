package eu.threedns.meshup.ui.camera

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** Modi der eigenen Kamera in der Reihenfolge der Pillen unten (wie bei WhatsApp „Video · Foto · Videonotiz“). */
enum class CameraMode { VIDEO, PHOTO, VIDEO_NOTE }

/** Blitz beim Foto: aus, an, automatisch – der Knopf schaltet reihum. Beim Video gibt es nur die Taschenlampe (an/aus). */
enum class PhotoFlash { OFF, ON, AUTO }

/** Was der Knopf oben rechts schaltet: nichts, den Blitz, die Taschenlampe oder vorn das Licht vom Bildschirm. */
enum class LightControl { NONE, FLASH, TORCH, SCREEN }

/**
 * Regeln der Kamera ohne Android – prüfbar: welche Modi es wo gibt, Wechsel per Wischen, Blitz, Zeitanzeige und die
 * Entscheidung, was eine Geste auf dem Sucher war.
 */
object CameraModes {
    /**
     * Modi für einen Chat: Foto immer; Video und Videonotiz nur, wenn Videos dort gehen ([videos] – nicht als Pseudonym,
     * nicht in Netzen ohne Videos) und eine Videonotiz gesendet werden kann ([videoNotes]).
     */
    fun forChat(videos: Boolean, videoNotes: Boolean): List<CameraMode> = buildList {
        if (videos) add(CameraMode.VIDEO)
        add(CameraMode.PHOTO)
        if (videos && videoNotes) add(CameraMode.VIDEO_NOTE)
    }

    /** Status: Foto und Video (die Längenregeln des Status gelten danach im Editor). */
    val STATUS: List<CameraMode> = listOf(CameraMode.VIDEO, CameraMode.PHOTO)

    /** Gewünschter Startmodus, wenn es ihn hier gibt – sonst Foto bzw. der erste. */
    fun initial(modes: List<CameraMode>, wanted: CameraMode): CameraMode =
        wanted.takeIf { it in modes } ?: CameraMode.PHOTO.takeIf { it in modes } ?: modes.first()

    /** Nach links gewischt ([step] = +1) bzw. nach rechts (−1): der Nachbar in der Reihe, am Rand bleibt es. */
    fun step(modes: List<CameraMode>, current: CameraMode, step: Int): CameraMode {
        val i = modes.indexOf(current).takeIf { it >= 0 } ?: return current
        return modes[(i + step).coerceIn(0, modes.lastIndex)]
    }

    /** Videonotizen nimmt man wie bei WhatsApp mit der Frontkamera auf, Fotos und Videos mit der hinteren. */
    fun startsFront(mode: CameraMode): Boolean = mode == CameraMode.VIDEO_NOTE

    fun next(flash: PhotoFlash): PhotoFlash = PhotoFlash.entries[(flash.ordinal + 1) % PhotoFlash.entries.size]

    /**
     * Frontkamera: in jedem Modus Licht vom Bildschirm (weißer Rahmen um den Sucher bei voller Helligkeit, beim Foto
     * zusätzlich kurz ganz weiß) – wie bei Snapchat, auch wenn das Gerät vorn eine LED hätte. Hinten nur mit LED: beim
     * Foto der Blitz, sonst die Taschenlampe.
     */
    fun lightControl(mode: CameraMode, front: Boolean, hasFlash: Boolean): LightControl = when {
        front -> LightControl.SCREEN
        !hasFlash -> LightControl.NONE
        mode == CameraMode.PHOTO -> LightControl.FLASH
        else -> LightControl.TORCH
    }

    /** Zeit in der Pille oben: „00:05“, ab einer Stunde „1:02:03“. */
    fun clock(ms: Long): String {
        val s = max(0L, ms) / 1000
        return if (s >= 3600) {
            String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
        }
    }

    /** Zoom nach einer Zwei-Finger-Geste: der bisherige mal [factor], in den Grenzen der Kamera. */
    fun zoom(current: Float, factor: Float, min: Float, max: Float): Float {
        if (!factor.isFinite() || factor <= 0f) return current
        val lo = if (min > 0f) min else 1f
        val hi = if (max >= lo) max else lo
        return (current * factor).coerceIn(lo, hi)
    }

    /** Was eine Geste mit einem Finger war ([dx], [dy] = gesamte Bewegung in px). */
    enum class Gesture { TAP, SWIPE_NEXT, SWIPE_PREVIOUS, NONE }

    /**
     * Antippen, wenn sich der Finger kaum bewegt hat ([slop]); waagerecht deutlich weiter als [swipe] (und klar mehr als
     * senkrecht) wechselt den Modus – nach links zum nächsten. Alles andere bleibt ohne Wirkung.
     */
    fun gesture(dx: Float, dy: Float, slop: Float, swipe: Float): Gesture = when {
        abs(dx) <= slop && abs(dy) <= slop -> Gesture.TAP
        abs(dx) >= swipe && abs(dx) > abs(dy) * 1.5f -> if (dx < 0) Gesture.SWIPE_NEXT else Gesture.SWIPE_PREVIOUS
        else -> Gesture.NONE
    }

    /** Gerätedrehung (OrientationEventListener, 0–359°) → Drehung der Aufnahme in 90°-Schritten (Surface.ROTATION_…). */
    fun rotationOf(degrees: Int): Int? = when {
        degrees < 0 -> null
        degrees % 360 in 45..134 -> 3
        degrees % 360 in 135..224 -> 2
        degrees % 360 in 225..314 -> 1
        else -> 0
    }
}
