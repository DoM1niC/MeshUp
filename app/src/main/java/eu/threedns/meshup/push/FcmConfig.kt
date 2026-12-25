package eu.threedns.meshup.push

import android.content.Context
import com.google.firebase.FirebaseOptions
import eu.threedns.meshup.BuildConfig

/**
 * Angaben für Firebase Cloud Messaging aus google-services.json, zur Bauzeit in BuildConfig geschrieben
 * (app/build.gradle.kts). Leer, wenn die Datei fehlt oder darin kein Client für die applicationId dieser
 * Variante steht – dann gibt es hier schlicht kein FCM: keine Frage, kein Schalter.
 */
object FcmConfig {
    /** Der Mesh-Node des Nutzers sendet die Weckrufe (meshup_node/internal/push/fcm.go): Adresse = <GATEWAY>/<Token>. */
    val GATEWAY: String = BuildConfig.FCM_GATEWAY

    /** Paket der Google-Play-Dienste – auch microG nutzt diesen Namen. */
    const val PLAY_SERVICES = "com.google.android.gms"

    /** FCM-Tokens: Base64url mit Doppelpunkt; dieselbe Regel wie beim Mesh-Node. */
    private val TOKEN = Regex("[A-Za-z0-9_:.-]{20,1024}")

    /** Für diese Variante eingerichtet? */
    val configured: Boolean
        get() = BuildConfig.FCM_APP_ID.isNotEmpty() && BuildConfig.FCM_API_KEY.isNotEmpty() &&
            BuildConfig.FCM_PROJECT_ID.isNotEmpty() && BuildConfig.FCM_SENDER_ID.isNotEmpty()

    /** Firebase von Hand starten statt über FirebaseInitProvider – erst nach Einwilligung. */
    fun options(): FirebaseOptions = FirebaseOptions.Builder()
        .setApplicationId(BuildConfig.FCM_APP_ID)
        .setApiKey(BuildConfig.FCM_API_KEY)
        .setProjectId(BuildConfig.FCM_PROJECT_ID)
        .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
        .build()

    /**
     * Google-Play-Dienste (oder microG) installiert und eingeschaltet? Ohne sie gibt es kein FCM und kein Android Auto
     * (notifications.AndroidAuto); MeshUp selbst braucht sie sonst nirgends. Ob FCM damit wirklich geht, zeigt erst der Token-Abruf.
     */
    fun playServicesInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(PLAY_SERVICES, 0).enabled
    }.getOrDefault(false)

    /** Eigene Push-Adresse zum Token; null, wenn das Token nicht wie ein FCM-Token aussieht. */
    fun address(gateway: String, token: String): String? {
        if (!TOKEN.matches(token)) return null
        return PushManager.validEndpoint("${gateway.trimEnd('/')}/$token")
    }

    /** Ist [url] eine FCM-Adresse über [gateway] (und nicht die eines UnifiedPush-Verteilers)? */
    fun isAddress(gateway: String, url: String?): Boolean = url != null && url.startsWith("${gateway.trimEnd('/')}/")
}
