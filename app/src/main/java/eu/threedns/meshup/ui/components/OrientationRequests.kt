package eu.threedns.meshup.ui.components

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.OrientationEventListener
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * Wünsche einzelner Bildschirme an die Ausrichtung der Activity. Die App dreht frei mit; nur wo Querformat wirklich
 * nichts bringt (Zeichnen im Status-Editor) oder der Nutzer es per Knopf will (Video-Vollbild), wird für die Dauer
 * eine Ausrichtung angefordert. Der jüngste Wunsch gilt; ohne Wunsch dreht die Activity wieder frei
 * (UNSPECIFIED – nicht „wie vorher gemerkt“: so bleibt nach mehreren Seiten der Lightbox nichts hängen).
 */
class OrientationRequests {
    private val requests = LinkedHashMap<Any, Int>()

    /** Setzt (oder mit null: entfernt) den Wunsch von [owner] und liefert die nun gültige Ausrichtung. */
    fun set(owner: Any, orientation: Int?): Int {
        if (orientation == null) {
            requests.remove(owner)
        } else if (requests[owner] != orientation) {
            requests.remove(owner)
            requests[owner] = orientation
        }
        return current()
    }

    fun current(): Int = requests.values.lastOrNull() ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    companion object {
        private val perActivity = WeakHashMap<Activity, OrientationRequests>()

        fun of(activity: Activity): OrientationRequests = perActivity.getOrPut(activity) { OrientationRequests() }
    }
}

/**
 * Fordert [orientation] (ActivityInfo.SCREEN_ORIENTATION_…) an, solange dieser Aufruf in der Komposition ist; null
 * nimmt den Wunsch zurück. Nur auf Handys – auf Tablets und Faltgeräten ignoriert Android 16+ solche Wünsche ohnehin,
 * und dort ist auch quer genug Platz.
 */
@Composable
fun RequestOrientation(orientation: Int?) {
    val activity = LocalActivity.current ?: return
    val phone = LocalConfiguration.current.smallestScreenWidthDp < 600
    val owner = remember { Any() }
    val wanted = orientation.takeIf { phone }
    LaunchedEffect(activity, wanted) {
        val next = OrientationRequests.of(activity).set(owner, wanted)
        if (activity.requestedOrientation != next) activity.requestedOrientation = next
    }
    DisposableEffect(activity) {
        onDispose {
            val next = OrientationRequests.of(activity).set(owner, null)
            if (activity.requestedOrientation != next) activity.requestedOrientation = next
        }
    }
}

/** Hochformat, solange [active] (etwa beim Zeichnen im Status-Editor); danach wieder frei. */
@Composable
fun KeepPortrait(active: Boolean = true) = RequestOrientation(if (active) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else null)

/**
 * Vollbild-Knopf bei freier Drehung (wie bei YouTube): Er dreht ins jeweils andere Format, auch bei gesperrter
 * Drehung. Mit Auto-Drehen gibt die App die Ausrichtung wieder frei, sobald das Gerät so gehalten wird – danach folgt
 * sie wieder dem Gerät, statt im erzwungenen Format festzuhängen. Reine Logik, testbar.
 */
object FullscreenRotation {
    /** Gehaltene Lage aus dem Sensorwinkel (OrientationEventListener, 0–359°): quer, hoch oder unklar (null). */
    fun heldLandscape(degrees: Int): Boolean? {
        if (degrees < 0) return null
        val d = degrees % 360
        return when {
            d <= 30 || d >= 330 || d in 150..210 -> false
            d in 60..120 || d in 240..300 -> true
            else -> null
        }
    }

    /** Darf die erzwungene Lage ([forcedLandscape]) wieder frei werden? Nur mit Auto-Drehen und passend gehalten. */
    fun release(forcedLandscape: Boolean, degrees: Int, autoRotate: Boolean): Boolean =
        autoRotate && heldLandscape(degrees) == forcedLandscape

    /** Nach dem Knopf: liegt schon ein Wunsch vor, wird er zurückgenommen, sonst ins andere Format. */
    fun toggle(forced: Boolean?, landscapeNow: Boolean): Boolean? = if (forced != null) null else !landscapeNow

    /** ActivityInfo-Wert zum Wunsch: quer folgt dem Sensor (beide Seiten), hoch bleibt aufrecht. */
    fun orientationOf(forced: Boolean?): Int? = when (forced) {
        true -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        false -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        null -> null
    }
}

/**
 * Beobachtet, wie das Gerät gehalten wird, solange [forced] gesetzt ist, und meldet [onRelease], sobald die Lage dazu
 * passt (siehe [FullscreenRotation.release]).
 */
@Composable
fun ReleaseWhenHeld(forced: Boolean?, onRelease: () -> Unit) {
    val context = LocalContext.current
    val release by rememberUpdatedState(onRelease)
    DisposableEffect(forced) {
        if (forced == null) return@DisposableEffect onDispose { }
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) {
                if (FullscreenRotation.release(forced, degrees, autoRotate(context))) release()
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
}

private fun autoRotate(context: Context): Boolean =
    runCatching { Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1 }.getOrDefault(false)
