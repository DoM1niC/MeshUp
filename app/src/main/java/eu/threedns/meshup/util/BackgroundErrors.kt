package eu.threedns.meshup.util

import android.util.Log
import eu.threedns.meshup.BuildConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName

/**
 * Für den App-Scope ([eu.threedns.meshup.AppContainer.appScope]): Eine unbehandelte Ausnahme in einem Hintergrund-Job
 * (Senden, Abgleich, Aufräumen) beendet sonst die ganze App. In Release-Builds wird sie protokolliert und nur der eine Job
 * endet; Debug-Builds stürzen weiter ab, damit der Fehler beim Testen auffällt.
 */
val BackgroundErrors = CoroutineExceptionHandler { context, e ->
    if (BuildConfig.DEBUG) {
        val thread = Thread.currentThread()
        thread.uncaughtExceptionHandler?.uncaughtException(thread, e)
    } else {
        Log.e("MeshUp", "Unbehandelter Fehler im Hintergrund (${context[CoroutineName]?.name ?: "ohne Namen"})", e)
    }
}
