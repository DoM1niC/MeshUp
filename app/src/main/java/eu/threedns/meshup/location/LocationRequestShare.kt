package eu.threedns.meshup.location

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import androidx.core.app.NotificationCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.LocationRequests
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Teilen als Antwort auf eine Bitte um den Live-Standort ([LocationRequests]): erste Messung abwarten, dann den
 * Live-Standort im Chat der Anfrage starten ([ChatRepository.shareLocationForRequest]).
 *
 * Wo das geht (Android-Grenzen): Den Standort darf ein Vordergrunddienst nur „während der Nutzung“ verwenden – also
 * wenn er aus der geöffneten App startet oder durch Antippen einer eigenen Benachrichtigung (Ausnahme von den
 * Hintergrund-Grenzen ab Android 11/12; ACCESS_BACKGROUND_LOCATION fragt MeshUp nicht an). Deshalb:
 *  - In der App (Blase „Teilen“) immer; fehlt die Berechtigung, fragt die App vorher.
 *  - Aus der Benachrichtigung eines Chats mit offener Anfrage per Aktion „Teilen · 1 Stunde“ ([shareAction]) – nur
 *    mit schon erteilter Standortberechtigung und eingeschaltetem Standort; der Dienst misst dann selbst.
 *  - Vom Computer: direkt nur, solange die App offen ist; sonst „Auf dem Handy bestätigen“ – eine Benachrichtigung mit
 *    derselben Aktion ([startForRequest]). Eine Verbindung zum Computer zählt für Android nicht als Nutzung.
 * Klappt es aus dem Hintergrund doch nicht (Berechtigung entzogen, Hersteller-Sperren, kein Fix), sagt es eine
 * Benachrichtigung, die in den Chat führt ([failed]).
 */
object LocationRequestShare {
    enum class Result { SHARED, NO_PERMISSION, LOCATION_OFF, NO_FIX, NOT_OPEN }

    /** Vom Computer gewählt: gleich gestartet, auf dem Handy zu bestätigen oder nicht (mehr) möglich. */
    enum class Start { STARTED, CONFIRM_ON_PHONE, NOT_OPEN }

    /** So lange wird auf die erste Messung gewartet (drinnen braucht GPS etwas). */
    const val FIRST_FIX_TIMEOUT_MS = 30_000L

    /** Messen und teilen; den Vordergrunddienst startet der Aufrufer (bzw. er läuft schon). */
    suspend fun share(context: Context, repo: ChatRepository, requestId: String, durationMs: Long): Result {
        val provider = LocationProvider(context)
        if (!provider.hasPermission()) return Result.NO_PERMISSION
        if (!provider.isEnabled()) return Result.LOCATION_OFF
        // Erst prüfen, ob die Anfrage noch offen ist – sonst liefe das GPS umsonst.
        val request = repo.getMessage(requestId)
        if (request == null || !LocationRequests.canAnswer(request, System.currentTimeMillis())) return Result.NOT_OPEN
        val fix = provider.firstFix() ?: return Result.NO_FIX
        val accuracy = if (fix.hasAccuracy()) fix.accuracy else 0f
        // Versiegeln nicht auf dem Main-Thread (der Dienst ruft hier aus seinem Lebenszyklus auf).
        withContext(Dispatchers.Default) { repo.shareLocationForRequest(requestId, fix.latitude, fix.longitude, accuracy, durationMs) }
            ?: return Result.NOT_OPEN
        return Result.SHARED
    }

    /**
     * „Teilen“ am Computer: Ist die App offen, darf der Dienst gleich starten; sonst eine Benachrichtigung zum
     * Bestätigen (mit der Aktion „Teilen“, wenn sie dort erlaubt ist – sonst führt sie in den Chat).
     */
    suspend fun startForRequest(context: Context, requestId: String, durationMs: Long): Start {
        val container = (context.applicationContext as MeshUpApp).container
        val request = container.repository.getMessage(requestId)
        if (request == null || !LocationRequests.canAnswer(request, System.currentTimeMillis()) || !LocationRequests.validDuration(durationMs)) {
            return Start.NOT_OPEN
        }
        val provider = LocationProvider(context)
        if (container.presence.active.value && provider.hasPermission() && provider.isEnabled() &&
            LiveLocationService.shareForRequest(context, requestId, durationMs)
        ) {
            return Start.STARTED
        }
        // Gesperrter Chat bzw. kein Inhalt in Benachrichtigungen (App-Sperre): ohne Namen.
        val hidden = container.settings.settings.value.hideNotificationContent || container.repository.getConversation(request.conversationId)?.locked == true
        val name = if (hidden) Strings.get(R.string.app_name) else container.repository.displayName(request.senderKey)
        confirm(context, container.notifier, request, name, durationMs)
        return Start.CONFIRM_ON_PHONE
    }

    /**
     * Aktion „Teilen · 1 Stunde“ für die Benachrichtigung einer offenen Anfrage – nur, wenn Android den Standort aus
     * der Benachrichtigung heraus erlaubt: Berechtigung schon erteilt, Standort an. Mit Entsperren (ab Android 12).
     */
    fun shareAction(context: Context, request: MessageEntity, now: Long, durationMs: Long = LocationRequests.DEFAULT_DURATION): NotificationCompat.Action? {
        if (!LocationRequests.canAnswer(request, now)) return null
        val provider = LocationProvider(context)
        if (!provider.hasPermission() || !provider.isEnabled()) return null
        // Über einen Empfänger statt direkt an den Dienst: Bei kaltem Prozess läuft sonst schon der App-Start gegen die
        // 10 Sekunden, in denen ein Vordergrunddienst startForeground aufrufen muss.
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode(request.id),
            Intent(context, LocationRequestShareReceiver::class.java)
                .putExtra(LocationRequestShareReceiver.EXTRA_REQUEST, request.id)
                .putExtra(LocationRequestShareReceiver.EXTRA_DURATION, durationMs),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(R.drawable.ic_location, Strings.get(R.string.locreq_action_share, durationLabel(durationMs)), pending)
            .setAuthenticationRequired(true)
            .setShowsUserInterface(false)
            .build()
    }

    /** Vom Computer „Teilen“ gewählt, die App ist aber nicht offen: auf dem Handy bestätigen. */
    private fun confirm(context: Context, notifier: Notifier, request: MessageEntity, name: String, durationMs: Long) {
        // Ohne erteilte Berechtigung (oder mit ausgeschaltetem Standort) gibt es die Aktion nicht – dann geht es im Chat weiter.
        val action = shareAction(context, request, System.currentTimeMillis(), durationMs)
        val text = if (action != null) R.string.locreq_notif_confirm_text else R.string.locreq_notif_confirm_text_open
        val builder = NotificationCompat.Builder(context, Notifier.CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.locreq_notif_confirm_title, name))
            .setContentText(Strings.get(text, durationLabel(durationMs)))
            .setContentIntent(openChat(context, request.conversationId))
            .setCategory(NotificationCompat.CATEGORY_LOCATION_SHARING)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
        action?.let(builder::addAction)
        notifier.post(Notifier.ID_LOCATION_REQUEST, builder.build())
    }

    /** Aus dem Hintergrund nicht geteilt: kurz sagen, warum – Antippen führt in den Chat, dort geht es in der App. */
    fun failed(context: Context, notifier: Notifier, conversationId: String?, result: Result) {
        val text = when (result) {
            Result.SHARED -> return
            Result.NOT_OPEN -> R.string.locreq_notif_failed_closed
            Result.NO_FIX, Result.LOCATION_OFF -> R.string.locreq_notif_failed_no_fix
            Result.NO_PERMISSION -> R.string.locreq_notif_failed_denied
        }
        val builder = NotificationCompat.Builder(context, Notifier.CHANNEL_LIVE_LOCATION)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.locreq_notif_failed_title))
            .setContentText(Strings.get(text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(Strings.get(text)))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setGroup(GROUP)
            .setAutoCancel(true)
        conversationId?.let { builder.setContentIntent(openChat(context, it)) }
        notifier.post(Notifier.ID_LOCATION_REQUEST, builder.build())
    }

    /** „1 Stunde“, „15 Minuten“ – wie im Dialog „Live-Standort teilen“. */
    fun durationLabel(ms: Long): String {
        val minutes = (ms / 60_000L).toInt()
        return if (minutes % 60 == 0) Strings.plural(R.plurals.loc_hours, minutes / 60, minutes / 60) else Strings.plural(R.plurals.loc_minutes, minutes, minutes)
    }

    private fun openChat(context: Context, conversationId: String): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode(conversationId),
        Intent(context, MainActivity::class.java)
            .setAction(Notifier.ACTION_OPEN_CHAT)
            .putExtra(Notifier.EXTRA_CONVERSATION, conversationId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Eigene Request-Codes (die Chat-Benachrichtigungen nutzen ihre ID und ID + 1). */
    private fun requestCode(id: String): Int = ("locreq:" + id).hashCode()

    private const val GROUP = "eu.threedns.meshup.LOCATION_REQUEST"
    private const val BRAND_COLOR = 0xFF0078D4.toInt()
}

/**
 * „Teilen · 1 Stunde“ in der Benachrichtigung ([LocationRequestShare.shareAction]): startet den Live-Standort-Dienst
 * sofort, noch während Android dem Antippen die Nutzung des Standorts zugesteht; der Dienst misst und teilt dann
 * selbst. Verweigert Android den Start, sagt eine Benachrichtigung, dass es in der App geht.
 */
class LocationRequestShareReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val request = intent.getStringExtra(EXTRA_REQUEST) ?: return
        val duration = intent.getLongExtra(EXTRA_DURATION, LocationRequests.DEFAULT_DURATION)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        val container = (context.applicationContext as MeshUpApp).takeIf { it.ready }?.container ?: return
        if (LiveLocationService.shareForRequest(context, request, duration)) return
        val pending = goAsync()
        container.appScope.launch {
            try {
                val chat = container.repository.getMessage(request)?.conversationId
                LocationRequestShare.failed(context, container.notifier, chat, LocationRequestShare.Result.NO_PERMISSION)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_REQUEST = "request"
        const val EXTRA_DURATION = "duration"
    }
}

/** Erste brauchbare Messung (die letzte bekannte, höchstens 2 Minuten alt, zählt) – null nach [timeoutMs] ohne. */
suspend fun LocationProvider.firstFix(timeoutMs: Long = LocationRequestShare.FIRST_FIX_TIMEOUT_MS): Location? = withTimeoutOrNull(timeoutMs) {
    val filter = FixFilter()
    locate(LocationProvider.PRECISE).firstOrNull { filter.accept(it.toFix()) }
}
