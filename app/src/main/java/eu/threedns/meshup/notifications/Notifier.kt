package eu.threedns.meshup.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.LocusIdCompat
import androidx.core.graphics.drawable.IconCompat
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.location.LiveShare
import eu.threedns.meshup.share.ConversationShortcuts
import eu.threedns.meshup.ui.components.AvatarBitmaps
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.desktop.LinkPresence
import eu.threedns.meshup.mesh.BatteryPolicy
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class Notifier(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    /** Konversations-Shortcuts: Nachrichten-Benachrichtigungen erscheinen damit als Unterhaltung. */
    private val shortcuts: ConversationShortcuts? = null,
    /** Fehlendes Profilbild eines Kontakts im Netz (x:-ID) holen lassen – Networks.ensureAvatar. */
    private val ensureNetAvatar: suspend (String) -> Unit = {},
) {
    private val manager = NotificationManagerCompat.from(context)

    /** Liest aus fertigen Dateien, was die Zeile einer Datei-Nachricht braucht (Titel und Interpret von Musik). */
    @Volatile
    var fileDetails: eu.threedns.meshup.data.FileDetails? = null

    /** Gruppen der Chat- und Reaktions-Benachrichtigungen; alles darunter nur unter [groupLock]. */
    private val groupLock = Any()
    private val groups = NotificationGroups(GROUP_MESSAGES)
    private var restored = false

    /** Zuletzt gezeigte Benachrichtigung, Zeile für die Zusammenfassung, Chat und gezeigte Nachrichten je offener ID. */
    private val shown = HashMap<Int, Notification>()
    private val lines = HashMap<Int, CharSequence>()
    private val chatsOf = HashMap<Int, String>()
    private val messagesOf = HashMap<Int, List<String>>()
    private val postedAt = HashMap<Int, Long>()

    /** Was die Zusammenfassung zuletzt zeigte ([postSummary]); null = nicht gezeigt bzw. unbekannt. */
    private var summaryState: String? = null

    /** Wofür es schon geklingelt hat – über den Prozess hinaus ([AlertedMessages]); geklingelt wird nur für neue Nachrichten. */
    private val alerted = context.getSharedPreferences("notified_messages", Context.MODE_PRIVATE).let { prefs ->
        AlertedMessages({ prefs.getString("alerted", null) }, { prefs.edit().putString("alerted", it).apply() })
    }

    /** Vom Nutzer eben weggewischt ([noteDismissed]): gilt sofort als weg, auch in der Schonfrist nach dem Senden. */
    private val dismissed = HashSet<Int>()

    /** Wessen Bild beim Zeigen fehlte, je offener ID ([NotificationAvatars]) – kommt es, wird still neu gebaut. */
    private val avatarsOf = HashMap<Int, Set<String>>()

    /** Gezeigte Reaktion je offener ID – zum stillen Neubauen, wenn das Bild des Reagierenden ankommt. */
    private val reactionsOf = HashMap<Int, ShownReaction>()

    /** Für kleine Nacharbeiten aus nicht-suspendierenden Aufrufen (Zahl der Benachrichtigung gesperrter Chats). */
    @Volatile
    private var scope: CoroutineScope? = null

    /** Steht (vermutlich) die Benachrichtigung gesperrter Chats ([LockedNotifications]) – erst dann lohnt das Nachzählen. */
    @Volatile
    private var lockedPosted = false

    /**
     * Chats, in denen gerade aus der Benachrichtigung geantwortet wird ([whileReplying]): Das Lesen davor nimmt sie nicht weg –
     * [notifyReplied] zeigt gleich dieselben Nachrichten samt der Antwort.
     */
    private val replying: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private data class ShownReaction(val reactorKey: String, val emoji: String, val preview: String, val messageId: String, val at: Long)

    init {
        ensureChannels()
    }

    /**
     * Beim Start: Kanäle nur anlegen, wenn sich App-Version, Sprache oder Android geändert haben oder einer fehlt – jeder Start
     * im Hintergrund (Push, Wecker, Widget) legte sonst alle neu an.
     */
    private fun ensureChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!eu.threedns.meshup.util.StartupStamps.changed(context, CHANNELS_STAMP, eu.threedns.meshup.util.StartupStamps.stamp()) &&
            nm.getNotificationChannel(CHANNEL_SOS_STATUS) != null
        ) {
            return
        }
        createChannels()
    }

    /**
     * Profilbilder, die nach dem Zeigen ankommen ([MediaFiles.avatarStored]): Benachrichtigungen, denen eines davon fehlte,
     * still neu bauen ([refreshAvatars]). Kurz warten – der Pfad landet erst nach dem Speichern der Datei in der Datenbank.
     */
    fun start(scope: CoroutineScope) {
        this.scope = scope
        lockedPosted = activeIds()?.contains(LockedNotifications.ID) == true
        scope.launch {
            MediaFiles.avatarStored.conflate().collect {
                delay(AVATAR_SETTLE_MS)
                runCatching { refreshAvatars() }.onFailure { Log.w(TAG, "Bilder in Benachrichtigungen", it) }
            }
        }
        // Benachrichtigungen ausgeschaltet bzw. „Inhalt verbergen“ (App-Sperre) eingeschaltet: Was schon offen ist, folgt.
        scope.launch {
            var before = settings.settings.value.let { it.notifications to it.hideNotificationContent }
            settings.settings.collect { s ->
                val now = s.notifications to s.hideNotificationContent
                val (wasOn, wasHidden) = before
                before = now
                runCatching {
                    if (wasOn && !s.notifications) clearShown(withoutContent = false)
                    else if (!wasHidden && s.hideNotificationContent) clearShown(withoutContent = s.notifications)
                }.onFailure { Log.w(TAG, "Offene Benachrichtigungen anpassen", it) }
            }
        }
    }

    /**
     * Offene Benachrichtigungen mit Namen und Text wegnehmen – Benachrichtigungen sind jetzt aus bzw. zeigen keinen Inhalt mehr
     * ([withoutContent]). Chats und Reaktionen gehen; mit [withoutContent] steht dafür still die gemeinsame ohne Inhalt da, und
     * verpasste Anrufe bleiben ohne Namen, Bild und Knöpfe. Feed, Einladungen und Status-Erwähnungen gehen (sie stehen in der App).
     */
    private suspend fun clearShown(withoutContent: Boolean) {
        val hadChats = synchronized(groupLock) {
            restoreGroups()
            val members = groups.members.toList()
            perform(reconcile() + groups.removeAll(members, cancel = true), null)
            members.isNotEmpty()
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        val active = runCatching { nm.activeNotifications.filter { it.tag == null } }.getOrDefault(emptyList())
        for (sbn in active) {
            val group = sbn.notification.group ?: continue
            when {
                group.startsWith(GROUP_ALONE) -> manager.cancel(sbn.id)
                group.startsWith(GROUP_MISSED_CALLS) -> if (!withoutContent) manager.cancel(sbn.id) else {
                    // Gleiche Benachrichtigung, still, nur ohne Namen, Bild und Knöpfe.
                    val bare = Notification.Builder.recoverBuilder(context, sbn.notification)
                        .setContentText(Strings.get(R.string.app_name))
                        .setLargeIcon(null as android.graphics.drawable.Icon?)
                        .setSubText(null)
                        .setActions()
                        .setOnlyAlertOnce(true)
                        .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
                        .build()
                    post(sbn.id, bare)
                }
            }
        }
        if (!withoutContent) {
            manager.cancel(ID_HIDDEN_MESSAGES)
            manager.cancel(LockedNotifications.ID)
            lockedPosted = false
        } else if (hadChats) {
            postHidden(force = false, silent = true, channel = CHANNEL_DIRECT)
        }
    }

    /**
     * Chat stummgeschaltet – hier oder auf einem anderen eigenen Gerät: Seine offene Benachrichtigung zeigt still nur noch, wo
     * ich erwähnt bin ([MentionNotifications]), sonst verschwindet sie samt der Reaktion darin.
     */
    suspend fun onChatMuted(conversationId: String) {
        val conv = db.conversations().get(conversationId)?.takeIf { it.muted } ?: return
        val chat = chatId(conversationId)
        val reaction = reactionId(conversationId)
        val visible = synchronized(groupLock) {
            restoreGroups()
            perform(reconcile(), null)
            groups.members.toSet()
        }
        removeMembers(listOf(reaction).filter { it in visible })
        if (chat !in visible) return
        val s = settings.settings.value
        val mentions = if (!s.notifications || s.hideNotificationContent || conv.locked) {
            emptyList()
        } else {
            MentionNotifications.shown(true, db.messages().unreadForNotification(conversationId, MAX_MESSAGES)).reversed()
        }
        if (mentions.isEmpty()) removeMembers(listOf(chat)) else postConversation(conv, mentions, null, silent = true, onlyIfShown = true)
    }

    /** Kontakt blockiert: Was von ihm noch offen ist (Nachrichten, Reaktion, verpasster Anruf), verschwindet. */
    fun onContactBlocked(key: String) {
        cancelConversation(key)
        cancelMissedCall(key)
    }

    /** Beitrag [postId] im Feed geöffnet: Hinweise dazu (Kommentar, Antwort, Reaktion, Erwähnung) sind gesehen. */
    fun cancelFeedPost(postId: String) {
        for (kind in listOf(FEED_COMMENT, FEED_ANSWER, FEED_REACTION, FEED_MENTION)) cancelAlone(feedId(kind, postId))
    }

    /** Feed von [key] geöffnet: „folgt dir jetzt“, Folge-Anfrage und „angenommen“ sind gesehen. */
    fun cancelFeedPerson(key: String) {
        for (kind in listOf(FEED_FOLLOW, FEED_REQUEST, FEED_ACCEPTED)) cancelAlone(feedId(kind, key))
    }

    /** Offene Chat- und Reaktions-Benachrichtigungen, denen ein Bild fehlte, das jetzt da ist: still neu bauen. */
    suspend fun refreshAvatars() {
        val s = settings.settings.value
        if (!s.notifications || s.hideNotificationContent || !canPost()) return
        val (missing, visible) = synchronized(groupLock) {
            restoreGroups()
            perform(reconcile(), null)
            HashMap(avatarsOf) to groups.members.toSet()
        }
        if (missing.isEmpty()) return
        val ready = missing.values.flatten().toSet().filterTo(HashSet()) { NotificationAvatars.ready(avatarPathOf(it), ::avatarFileReady) }
        for (id in NotificationAvatars.due(missing, visible) { it in ready }) {
            val (conversationId, messageIds, reaction) = synchronized(groupLock) { Triple(chatsOf[id], messagesOf[id], reactionsOf[id]) }
            val conv = conversationId?.let { db.conversations().get(it) }?.takeIf { !it.locked } ?: continue
            when {
                id == chatId(conv.id) -> {
                    val list = db.messages().getMany(messageIds.orEmpty()).filter { !it.deleted }.sortedBy { it.timestamp }
                    if (list.isNotEmpty()) postConversation(conv, list, null, silent = true, onlyIfShown = true)
                }
                id == reactionId(conv.id) && reaction != null -> postReaction(conv, reaction, silent = true, onlyIfShown = true)
            }
        }
    }

    /**
     * [conv] wie angezeigt: Eine Ankündigungsgruppe ohne eigenes Bild trägt das ihrer Community (ConversationDao.communityAvatar) –
     * nur für die Benachrichtigung, gespeichert wird nichts.
     */
    private suspend fun shown(conv: eu.threedns.meshup.data.db.ConversationEntity): eu.threedns.meshup.data.db.ConversationEntity {
        if (conv.avatarPath != null || conv.parentId == null) return conv
        return db.conversations().communityAvatar(conv.id)?.let { conv.copy(avatarPath = it) } ?: conv
    }

    /** Bildpfad zu einem Schlüssel aus [NotificationAvatars]: Kontakt bzw. Kontakt im Netz, sonst das Bild des Chats. */
    private suspend fun avatarPathOf(key: String): String? {
        NotificationAvatars.chatId(key)?.let { id -> return db.conversations().get(id)?.let { shown(it).avatarPath } }
        val person = NotificationAvatars.personKey(key) ?: return null
        return db.contacts().get(person)?.avatarPath
            ?: if (eu.threedns.meshup.networks.NetIds.isExternal(person)) db.net().extContact(person)?.avatarPath else null
    }

    private fun avatarFileReady(path: String): Boolean = File(path).let { it.isFile && it.length() > 0 }

    /**
     * Bild von [key] fehlt (noch): merken ([missing]) und bei Kontakten im Netz holen lassen – kommt es, baut
     * [refreshAvatars] die Benachrichtigung still neu.
     */
    private suspend fun noteAvatar(key: String, path: String?, missing: MutableSet<String>) {
        if (NotificationAvatars.ready(path, ::avatarFileReady)) return
        missing += key
        val person = NotificationAvatars.personKey(key) ?: return
        if (eu.threedns.meshup.networks.NetIds.isExternal(person)) runCatching { ensureNetAvatar(person) }
    }

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        // Wie bei WhatsApp getrennt: Ton, Vibration, Licht und Priorität stellt man je Kanal in Android ein.
        nm.deleteNotificationChannel(LEGACY_CHANNEL_MESSAGES)
        val direct = NotificationChannel(CHANNEL_DIRECT, Strings.get(R.string.notif_channel_direct), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.notif_channel_direct_desc)
            enableVibration(true)
            enableLights(true)
        }
        val groups = NotificationChannel(CHANNEL_GROUPS, Strings.get(R.string.notif_channel_groups), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.notif_channel_groups_desc)
            enableVibration(true)
            enableLights(true)
        }
        val reactions = NotificationChannel(CHANNEL_REACTIONS, Strings.get(R.string.notif_channel_reactions), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = Strings.get(R.string.notif_channel_reactions_desc)
        }
        val calls = NotificationChannel(CHANNEL_CALLS, Strings.get(R.string.notif_channel_calls), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.notif_channel_calls_desc)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
        }
        val ongoing = NotificationChannel(CHANNEL_ONGOING_CALL, Strings.get(R.string.notif_channel_ongoing_calls), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        }
        val missed = NotificationChannel(CHANNEL_MISSED, Strings.get(R.string.notif_channel_missed_calls), NotificationManager.IMPORTANCE_DEFAULT)
        // Ab Android 13 steht der laufende Dienst unter „Aktive Apps“ – die Benachrichtigung darf man ausschalten. Ausblenden
        // kann sie nur der Nutzer: MIN hebt Android für Vordergrunddienste auf LOW an, solange er den Kanal nicht selbst einstellt.
        val service = NotificationChannel(CHANNEL_SERVICE, Strings.get(R.string.notif_channel_service), NotificationManager.IMPORTANCE_MIN).apply {
            description = Strings.get(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) R.string.notif_channel_service_desc_quiet else R.string.notif_channel_service_desc)
            setShowBadge(false)
        }
        // Eigener Kanal für den Hinweis auf die Akku-Optimierung: erscheint auch, wenn der ruhige ausgeschaltet ist.
        val serviceBattery = NotificationChannel(CHANNEL_SERVICE_BATTERY, Strings.get(R.string.notif_channel_service_battery), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.notif_channel_service_battery_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        val live = NotificationChannel(CHANNEL_LIVE_LOCATION, Strings.get(R.string.notif_channel_live_location), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.notif_channel_live_location_desc)
            setShowBadge(false)
        }
        val radio = NotificationChannel(CHANNEL_RADIO, Strings.get(R.string.radio_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.radio_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        // Notrufe: Ton wie ein Wecker (Alarm-Lautstärke), auf dem Sperrbildschirm sichtbar.
        val sos = NotificationChannel(CHANNEL_SOS, Strings.get(R.string.sos_channel), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.sos_channel_desc)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 1000, 500, 1000, 500, 1000)
            enableLights(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val sosStatus = NotificationChannel(CHANNEL_SOS_STATUS, Strings.get(R.string.sos_status_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = Strings.get(R.string.sos_status_channel_desc)
        }
        // In Gruppen wie in den Einstellungen (Nachrichten, Anrufe, Notfall und Standort, Hintergrund).
        // Einladungen zu Communitys (data.CommunityInvites): eigener Kanal, mittlere Wichtigkeit – eine Anfrage, kein Chat.
        val invites = NotificationChannel(CHANNEL_INVITES, Strings.get(R.string.notif_channel_invites), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = Strings.get(R.string.notif_channel_invites_desc)
        }
        ChannelGroups.create(nm, listOf(direct, groups, reactions, invites, feedChannel(), calls, ongoing, missed, service, serviceBattery, live, radio, sos, sosStatus))
        eu.threedns.meshup.util.StartupStamps.remember(context, CHANNELS_STAMP, eu.threedns.meshup.util.StartupStamps.stamp())
    }

    /**
     * Netze über eine Bridge: eigener Kanal „Netze (über Bridge)“ – erst angelegt, wenn eine Bridge gekoppelt ist bzw. die erste
     * Netz-Nachricht kommt, damit er ohne Bridge nirgends auftaucht.
     */
    fun ensureNetworkChannel() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.getNotificationChannel(CHANNEL_NETWORKS)?.let { existing ->
            // Schon da (vor den Kanalgruppen angelegt): nur die Gruppe nachtragen, alles Eingestellte bleibt.
            if (existing.group == null) ChannelGroups.create(nm, existing)
            return
        }
        val channel = NotificationChannel(CHANNEL_NETWORKS, Strings.get(R.string.net_notif_channel), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.net_notif_channel_desc)
            enableVibration(true)
            enableLights(true)
        }
        ChannelGroups.create(nm, channel)
    }

    /** Prüft die Berechtigung direkt vor dem Senden (Android 13+ kann sie jederzeit entziehen). */
    fun post(id: Int, notification: Notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { manager.notify(id, notification) }
    }

    fun cancel(id: Int) = manager.cancel(id)

    private fun canPost(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- Nachrichten
    //
    // Je Chat genau eine Benachrichtigung (MessagingStyle mit Personen, neue Nachrichten hängen sich an),
    // ab Android 11 als Unterhaltung mit Konversations-Shortcut: Profilbild groß links, Name, Nachricht.
    // Früher ohne Shortcut (Android zeigte das App-Symbol mit dem Namen und darunter Profilbild und
    // Nachricht) und ohne Gruppe: Android bündelt ab zwei ungruppierten Benachrichtigungen einer App
    // automatisch unter einer eigenen Zusammenfassung („ranker_group“, ab Android 16 je Bereich, etwa
    // „Aggregate_AlertingSection“) – bis Android 15 zählt die Dauer-Benachrichtigung des
    // Verbindungsdiensts mit, also schon ab der ersten Nachricht. Gruppen und Zusammenfassung regelt
    // jetzt NotificationGroups.

    /**
     * Zeigt bzw. aktualisiert die Benachrichtigung eines Chats aus den ungelesenen Nachrichten. Stumm: nur, wenn ich in einer
     * davon erwähnt bin (persönlich oder „@alle“, wie bei WhatsApp) – dann mit genau diesen ([MentionNotifications]).
     */
    suspend fun notifyConversation(conversationId: String, force: Boolean = false, fallbackText: String? = null) {
        if (!settings.settings.value.notifications || !canPost()) return
        val conv = db.conversations().get(conversationId) ?: return
        val unread = MentionNotifications.shown(conv.muted, db.messages().unreadForNotification(conversationId, MAX_MESSAGES)).reversed()
        if (conv.muted && unread.isEmpty()) return
        // Nichts Neues in diesem Chat (etwa gerade gelesen): Die gemeinsamen Benachrichtigungen melden sich
        // nicht erneut – sonst klingelte „N neue Nachrichten“ wieder, weil andere Chats noch Ungelesenes haben.
        val nothingNew = NotificationRefresh.nothingNew(unread.size, force)
        // Geklingelt wird nur für Neues: Meldet sich der Chat erneut mit denselben ungelesenen Nachrichten (zweiter Weg,
        // Abgleich beim Öffnen der App, neuer Prozess nach dem Weckruf), bleibt es still – eine weggewischte kommt nicht zurück.
        val fresh = alerted.alert(conversationId, unread.map { it.id }) || force
        if (!nothingNew && !fresh) Log.i(TAG, "Chat ${conversationId.take(8)} meldet sich ohne neue Nachricht – still")
        // App-Sperre mit verborgenem Inhalt: eine gemeinsame Benachrichtigung ohne Namen und Text.
        if (settings.settings.value.hideNotificationContent) {
            // cancelConversation nimmt auch die gemeinsame weg – ohne Neues steht sie danach still wieder da, wenn sie zu sehen war.
            val shownChannel = activeChannel(ID_HIDDEN_MESSAGES)
            cancelConversation(conversationId)
            // Gelesen: Die gemeinsame ist damit weg (cancelConversation), wie nach dem Lesen eines MeshUp-Chats.
            if (nothingNew) return
            if (fresh) postHidden(force, channel = messageChannel(conv)) else if (shownChannel != null) postHidden(force = false, silent = true, channel = shownChannel)
            return
        }
        // Gesperrter Chat: „Neue Nachricht“ ohne Absender, Inhalt, Bild und Antworten (LockedNotifications).
        if (conv.locked) {
            cancelConversation(conversationId)
            if (nothingNew || !fresh) refreshLocked() else postLocked(force = force && unread.isNotEmpty(), silent = false, channel = messageChannel(conv))
            return
        }
        if (nothingNew) {
            // Direktantwort unterwegs: stehen lassen, [notifyReplied] baut sie mit der Antwort neu.
            if (NotificationRefresh.removeWhenRead(conversationId in replying)) cancelConversation(conversationId)
            return
        }
        if (fresh) postConversation(conv, unread, fallbackText, silent = false) else postConversation(conv, unread, fallbackText, silent = true, onlyIfShown = true)
    }

    /**
     * Nachrichten eines Chats wurden gelöscht – vom Absender für alle, hier selbst oder weil sie abgelaufen sind
     * ([ids] = null: der ganze Chat). Benachrichtigungen, die eine davon zeigen, werden still mit dem Rest neu
     * aufgebaut oder entfernt ([NotificationRefresh]); weggewischte bleiben weg, und es klingelt nicht noch einmal.
     */
    suspend fun onMessagesDeleted(conversationId: String, ids: Collection<String>?) {
        val chat = chatId(conversationId)
        val reaction = reactionId(conversationId)
        val (visible, shownChat, shownReaction) = synchronized(groupLock) {
            restoreGroups()
            perform(reconcile(), null)
            Triple(groups.members.toSet(), messagesOf[chat], messagesOf[reaction]?.firstOrNull())
        }
        val s = settings.settings.value
        if (s.hideNotificationContent) refreshHidden()
        refreshLocked()
        if (ids == null) {
            removeMembers(listOf(chat, reaction).filter { it in visible })
            // Chat geleert bzw. gelöscht: Auch ein verpasster Anruf daraus ist erledigt.
            cancelMissedCall(conversationId)
            return
        }
        val deleted = ids.toSet()
        if (NotificationRefresh.reaction(reaction in visible, shownReaction, deleted) == NotificationRefresh.Action.Remove) {
            removeMembers(listOf(reaction))
        }
        if (chat !in visible) return
        val conv = db.conversations().get(conversationId)
        // Abgeschaltet oder ohne Inhalt: nichts neu zeigen, nur Gelöschtes entfernen. Stumm: nur, wo ich erwähnt bin.
        val remaining = if (conv == null || !s.notifications || s.hideNotificationContent || conv.locked) {
            emptyList()
        } else {
            NotificationRefresh.remaining(
                db.messages().getMany(shownChat.orEmpty()),
                MentionNotifications.shown(conv.muted, db.messages().unreadForNotification(conversationId, MAX_MESSAGES)),
                deleted,
                MAX_MESSAGES,
            )
        }
        when (NotificationRefresh.chat(visible = true, shownChat, deleted, remaining.map { it.id })) {
            NotificationRefresh.Action.Keep -> Unit
            NotificationRefresh.Action.Remove -> removeMembers(listOf(chat))
            is NotificationRefresh.Action.Update -> postConversation(conv ?: return, remaining, null, silent = true, onlyIfShown = true)
        }
    }

    /**
     * Nachrichten eines Chats wurden hier gelesen ([ids]), etwa nur die Haupt-Timeline, während in einem Thread noch
     * Ungelesenes steht: Die Benachrichtigung verschwindet bzw. zeigt still nur noch den Rest – nie neu gepostet (das
     * klingelte noch einmal und holte eine weggewischte oder beim Antippen geschlossene zurück).
     */
    suspend fun onMessagesRead(conversationId: String, ids: Collection<String>) {
        if (db.messages().hasUnread(conversationId)) return onMessagesDeleted(conversationId, ids)
        // Direktantwort unterwegs: stehen lassen, [notifyReplied] baut sie mit der Antwort neu.
        if (NotificationRefresh.removeWhenRead(conversationId in replying)) cancelConversation(conversationId)
    }

    /**
     * Der Absender hat Nachrichten bearbeitet: Zeigt die Benachrichtigung des Chats eine davon, wird sie still – ohne
     * Ton und Heads-up – mit dem neuen Text neu aufgebaut ([NotificationRefresh.edited]). Weggewischte bleiben weg;
     * stumm, abgeschaltet oder ohne Inhalt (App-Sperre) ändert sich nichts, die Zahl der Ungelesenen bleibt ja gleich.
     */
    suspend fun onMessagesEdited(conversationId: String, ids: Collection<String>) {
        val s = settings.settings.value
        if (!s.notifications || s.hideNotificationContent || !canPost()) return
        val chat = chatId(conversationId)
        val (visible, shownChat) = synchronized(groupLock) {
            restoreGroups()
            perform(reconcile(), null)
            (chat in groups.members) to messagesOf[chat]
        }
        val conv = db.conversations().get(conversationId)?.takeIf { !it.locked } ?: return
        // Stumm: Gezeigt werden nur Nachrichten, in denen ich erwähnt bin.
        val unread = MentionNotifications.shown(conv.muted, db.messages().unreadForNotification(conversationId, MAX_MESSAGES)).map { it.id }.reversed()
        when (val action = NotificationRefresh.edited(visible, shownChat, ids.toSet(), unread)) {
            is NotificationRefresh.Action.Update -> {
                val list = db.messages().getMany(action.messageIds).filter { !it.deleted }.sortedBy { it.timestamp }
                if (list.isNotEmpty()) postConversation(conv, list, null, silent = true, onlyIfShown = true)
            }
            else -> Unit
        }
    }

    /**
     * Eine Datei ist ganz da: Zeigt die Benachrichtigung ihres Chats die Nachricht noch, wird sie still mit dem neu
     * aufgebaut, was erst die fertige Datei verrät – bei Musik Titel und Interpret, bei einer .vcf die Namen
     * ([FilePreview.readsFile]), bei einem als Datei geschickten Foto das ganze Bild statt der Vorschau.
     */
    suspend fun onFileComplete(fileId: String) {
        val f = db.files().get(fileId) ?: return
        // Als Datei geschicktes Foto: statt der Vorschau jetzt das ganze Bild ([notificationImage]).
        if (!eu.threedns.meshup.data.FilePreview.readsFile(f.name, f.mime, f.size) && !f.mime.startsWith("image/")) return
        val m = f.messageId?.let { db.messages().get(it) }?.takeIf { !it.outgoing && !it.deleted } ?: return
        onMessagesEdited(m.conversationId, listOf(m.id))
    }

    /**
     * Foto einer empfangenen Nachricht für ihre Benachrichtigung ([NotificationImages]): Fotos selbst, als Datei geschickte
     * Fotos (ganz da: das Foto, sonst seine Vorschau). Videos, Videonotizen und andere Dateien nicht; null ohne Bild.
     */
    private suspend fun notificationImage(m: MessageEntity): NotificationImages.Image? = withContext(Dispatchers.IO) {
        // Sticker: nur „😀 Sticker“ – das durchsichtige Bild würde in der Benachrichtigung schwarz hinterlegt.
        if (m.sticker != null) return@withContext null
        val source = when (m.kind) {
            MessageKind.IMAGE -> m.mediaPath
            MessageKind.FILE -> {
                val f = m.fileId?.let { db.files().get(it) }
                when {
                    m.videoNote || f == null || !f.mime.startsWith("image/") -> null
                    (f.complete || f.own) && File(f.path).isFile -> f.path
                    else -> m.mediaPath
                }
            }
            else -> null
        } ?: return@withContext null
        NotificationImages.prepare(context, m.id, File(source))
    }

    /** Chat- bzw. Reaktions-Benachrichtigungen selbst entfernen (die Zusammenfassung passt sich an). */
    private fun removeMembers(ids: List<Int>) {
        if (ids.isEmpty()) return
        synchronized(groupLock) {
            restoreGroups()
            perform(reconcile() + groups.removeAll(ids, cancel = true), null)
        }
    }

    /** Gemeinsame Benachrichtigung ohne Inhalt: nur die Zahl still anpassen, ohne Ungelesene entfernen – nie zurückholen. */
    private suspend fun refreshHidden() {
        val visible = activeIds()?.contains(ID_HIDDEN_MESSAGES) == true
        when (NotificationRefresh.hidden(visible, db.conversations().unreadTotal())) {
            NotificationRefresh.Action.Keep -> Unit
            NotificationRefresh.Action.Remove -> manager.cancel(ID_HIDDEN_MESSAGES)
            is NotificationRefresh.Action.Update -> postHidden(force = false, silent = true)
        }
    }

    /**
     * Nach einer Antwort aus der Benachrichtigung: wie bei WhatsApp stehen bleiben und die eigene
     * Antwort (mit eigenem Profilbild) im Verlauf zeigen – ohne erneut zu klingeln. Gezeigt werden dieselben Nachrichten
     * wie bisher und dahinter [sent] (null = nichts gesendet), nicht ältere, schon gelesene des Chats ([NotificationRefresh.replied]).
     */
    /**
     * Für die Direktantwort aus der Benachrichtigung: Während [block] (gelesen markieren) bleibt die Benachrichtigung des Chats
     * stehen. In Netz-Chats meldet das Lesen „nichts Ungelesenes“ – das nähme sie sonst weg, und [notifyReplied] zeigte danach
     * nur noch die eigene Antwort.
     */
    suspend fun <T> whileReplying(conversationId: String, block: suspend () -> T): T {
        replying += conversationId
        try {
            return block()
        } finally {
            replying -= conversationId
        }
    }

    suspend fun notifyReplied(conversationId: String, sent: String?) {
        if (!settings.settings.value.notifications || !canPost() || settings.settings.value.hideNotificationContent) return
        val conv = db.conversations().get(conversationId)?.takeIf { !it.locked } ?: return
        val shown = synchronized(groupLock) {
            restoreGroups()
            messagesOf[chatId(conversationId)]
        }
        val ids = NotificationRefresh.replied(shown, sent, MAX_MESSAGES)
        val byId = db.messages().getMany(ids).associateBy { it.id }
        val list = ids.mapNotNull { byId[it] }.filter { !it.deleted }
        if (list.isEmpty()) return cancelConversation(conversationId)
        postConversation(conv, list, null, silent = true)
    }

    /** [onlyIfShown]: nur auffrischen, solange sie noch zu sehen ist – eine weggewischte nicht zurückholen. */
    private suspend fun postConversation(
        chat: eu.threedns.meshup.data.db.ConversationEntity,
        list: List<MessageEntity>,
        fallbackText: String?,
        silent: Boolean,
        onlyIfShown: Boolean = false,
    ) {
        val conv = shown(chat)
        val conversationId = conv.id
        val unread = list
        // Netz-Chats (über eine Bridge): Gruppen und Kanäle wie Gruppen, Einzelchats mit dem Namen laut Bridge.
        val network = conv.type == ConversationType.NETWORK
        val isGroup = NotificationHead.isGroup(conv)
        // Nur ein Hinweis ohne ungelesene Nachricht (etwa „Du bist der Gruppe beigetreten“): In Gruppen spricht der Chat
        // selbst, mit Gruppenname und -bild – nicht „~<Gruppen-ID>“ (NotificationHead).
        val head = NotificationHead.of(
            conv,
            hintOnly = unread.isEmpty(),
            peerName = if (isGroup) null else contactName(conv.peerKey!!),
            groupFallback = Strings.get(R.string.data_group),
        )
        // Ich bin erwähnt (persönlich oder „@alle“): „@“ vor dem Namen der Gruppe – Android zeigt Unterhaltungen ohne Untertitel.
        val mentioned = MentionNotifications.marked(unread)
        val title = head.title
        val shownTitle = if (mentioned) Strings.get(R.string.notif_mentioned_title, title) else title
        if (network) ensureNetworkChannel()
        val profile = settings.profile.value
        val me = Person.Builder()
            .setName(Strings.get(R.string.data_you))
            .setKey("me")
            .setIcon(personIcon(profile.name, profile.name, profile.avatarPath))
            .build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(if (head.groupStyle) shownTitle else null)
            .setGroupConversation(head.groupStyle)
        val persons = HashMap<String, Person>()
        val missingAvatars = HashSet<String>()
        // Namen wie im Chat: Kontakt, sonst der Name aus dem Gruppenstand – anonyme Mitglieder sind bewusst keine Kontakte.
        val memberNames = if (isGroup) db.groups().members(conversationId).associate { it.memberKey to it.name } else emptyMap()
        suspend fun person(key: String): Person = persons.getOrPut(key) {
            val contact = db.contacts().get(key)
            val name = contact?.displayName() ?: memberNames[key]?.ifBlank { null } ?: contactName(key)
            // Kontakte in Netzen: ihr Profilbild laut Bridge (geholt vom Gateway).
            val avatarPath = contact?.avatarPath ?: if (eu.threedns.meshup.networks.NetIds.isExternal(key)) db.net().extContact(key)?.avatarPath else null
            noteAvatar(NotificationAvatars.person(key), avatarPath, missingAvatars)
            Person.Builder()
                .setKey(key)
                .setName(name)
                .setIcon(personIcon(name, key, avatarPath))
                .setImportant(!isGroup)
                .build()
        }
        var lastText: CharSequence = fallbackText ?: Strings.get(R.string.notif_new_activity)
        var lastTime = System.currentTimeMillis()
        if (unread.isEmpty()) {
            val speaker = if (head.hintFromChat) {
                Person.Builder().setKey(conv.id).setName(title).setIcon(personIcon(title, conv.id, conv.avatarPath)).build()
            } else {
                person(conv.peerKey ?: conv.id)
            }
            style.addMessage(lastText, lastTime, speaker)
        }
        val threadPrefix = Strings.get(R.string.notif_in_thread, "")
        for (m in unread) {
            val viewOnce = eu.threedns.meshup.data.ViewOnce.kindOf(m)
            val body: CharSequence = when {
                // „Einmal ansehen“: nur die Art, kein Dateiname.
                viewOnce == eu.threedns.meshup.data.ViewOnce.Kind.PHOTO -> "📷 " + Strings.get(R.string.vo_preview_photo)
                viewOnce == eu.threedns.meshup.data.ViewOnce.Kind.VIDEO -> "🎬 " + Strings.get(R.string.vo_preview_video)
                viewOnce == eu.threedns.meshup.data.ViewOnce.Kind.VOICE -> "🎤 " + Strings.get(R.string.vo_preview_voice)
                // Text und Bildunterschriften formatiert wie im Chat, ohne Markierungszeichen; Erwähnungen fett.
                // Sticker: „😀 Sticker“ (auch als Datei-Angebot).
                m.sticker != null -> eu.threedns.meshup.data.Stickers.label(eu.threedns.meshup.data.Stickers.decode(m.sticker), Strings.get(R.string.sticker_label))
                m.kind == MessageKind.IMAGE -> notificationText("📷 " + (m.text ?: Strings.get(R.string.data_photo)), mentionsOf(m), offset = "📷 ".length)
                m.kind == MessageKind.VOICE -> if (m.radio) {
                    "📻 " + Strings.get(R.string.radio_message_duration, formatDuration(m.mediaDuration / 1000))
                } else {
                    "🎤 " + Strings.get(R.string.notif_voice_message_duration, formatDuration(m.mediaDuration / 1000))
                }
                // Videonotiz mit Dauer wie eine Sprachnachricht.
                m.kind == MessageKind.FILE && m.videoNote ->
                    "📹 " + Strings.get(R.string.notif_video_note_duration, formatDuration((m.mediaDuration + 500) / 1000))
                // „🎬 Name“, „🎵 Titel – Interpret“ bzw. „👤 Name“ aus einer .vcf (sobald die Datei da ist), „📎 Name“.
                m.kind == MessageKind.FILE -> {
                    val f = m.fileId?.let { db.files().get(it) }
                    val details = f?.let { fileDetails?.read(it.fileId, it.name, it.mime, it.size, it.complete || it.own) }
                    eu.threedns.meshup.data.FilePreview.of(m.text, f?.name, f?.mime, eu.threedns.meshup.data.AppTexts, details).line
                }
                m.kind == MessageKind.LOCATION -> "📍 " + Strings.get(if (m.liveUntil > 0) R.string.data_live_location else R.string.data_location)
                m.kind == MessageKind.POLL -> Strings.get(R.string.poll_preview, m.text ?: "")
                m.kind == MessageKind.LOCATION_REQUEST -> eu.threedns.meshup.data.LocationRequests.preview(m.outgoing)
                m.kind == MessageKind.CONTACT || m.kind == MessageKind.EVENT ->
                    eu.threedns.meshup.cards.Cards.preview(m.kind, m.text, eu.threedns.meshup.data.AppTexts).orEmpty()
                m.kind == MessageKind.TEXT -> notificationText(m.text ?: "", mentionsOf(m))
                else -> m.text ?: ""
            }
            // Thread (data.Threads): „🧵“ davor – Antippen öffnet ihn, die Direktantwort landet darin (siehe unten).
            val text: CharSequence = if (m.threadRootId != null) android.text.TextUtils.concat(threadPrefix, body) else body
            // null = vom Nutzer selbst (MessagingStyle zeigt dann „Du“ mit eigenem Bild).
            val sender = if (m.outgoing) null else person(m.senderKey)
            // Empfangene Fotos wie bei WhatsApp als Bild (aufgeklappt groß), nicht bei „Einmal ansehen“.
            val image = if (viewOnce == null && !m.outgoing) notificationImage(m) else null
            if (image != null) {
                style.addMessage(NotificationCompat.MessagingStyle.Message(text, m.timestamp, sender).setData(image.mime, image.uri))
                // An einer Bild-Nachricht zeigt Android nur das Bild – die Bildunterschrift folgt als eigene Zeile darunter.
                m.text?.takeIf { it.isNotBlank() }?.let { style.addMessage(notificationText(it, mentionsOf(m)), m.timestamp, sender) }
            } else {
                style.addMessage(text, m.timestamp, sender)
            }
            lastText = text
            lastTime = m.timestamp
        }

        val notificationId = chatId(conversationId)
        // Steht die neueste gezeigte Nachricht in einem Thread, öffnet Antippen ihn (dort bei ihr), und die Direktantwort geht hinein.
        val newest = unread.lastOrNull()
        val thread = newest?.threadRootId
        val open = PendingIntent.getActivity(
            context,
            notificationId,
            openChatIntent(conversationId, thread, newest?.id?.takeIf { thread != null })
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val replyIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_REPLY)
                .putExtra(EXTRA_CONVERSATION, conversationId)
                .putExtra(EXTRA_THREAD, thread),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val readIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_MARK_READ)
                .putExtra(EXTRA_CONVERSATION, conversationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val replyAction = NotificationCompat.Action.Builder(R.drawable.ic_reply, Strings.get(R.string.notif_action_reply), replyIntent)
            .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(Strings.get(R.string.notif_reply_label)).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
        val readAction = NotificationCompat.Action.Builder(R.drawable.ic_done_all, Strings.get(R.string.notif_action_mark_read), readIntent)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        // Bild der Unterhaltung: Profilbild des Kontakts bzw. Gruppenbild, sonst Initialen (vor Android 11).
        val avatar = if (isGroup) personIcon(title, conv.id, conv.avatarPath) else persons[conv.peerKey]?.icon ?: person(conv.peerKey!!).icon
        if (isGroup || head.hintFromChat) noteAvatar(NotificationAvatars.chat(conv.id), conv.avatarPath, missingAvatars)
        // Mit Shortcut-ID zeigt Android die Benachrichtigung als Unterhaltung (Profilbild groß links,
        // Bereich „Unterhaltungen“, Prioritäten je Chat) und bündelt sie nie automatisch mit anderen.
        // Die Shortcuts pflegt ConversationShortcuts (auch fürs Teilen); Pseudonym-Chats und
        // Blockierte haben keinen.
        val shortcutId = runCatching { shortcuts?.shortcutFor(conv) }.getOrNull()
        val builder = NotificationCompat.Builder(context, if (network) CHANNEL_NETWORKS else if (isGroup) CHANNEL_GROUPS else CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setStyle(style)
            .setContentTitle(shownTitle)
            .setContentText(lastText)
            .setWhen(lastTime)
            .setShowWhen(true)
            .setContentIntent(open)
            .setDeleteIntent(dismissIntent(notificationId))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silent)
            .setSilent(silent)
            .setNumber(unread.count { !it.outgoing })
            .addAction(replyAction)
            .addAction(readAction)
        // Ich bin erwähnt (persönlich oder „@alle“): „@“ im Kopf der Benachrichtigung, wie bei WhatsApp auch im stummen Chat.
        if (mentioned) builder.setSubText(Strings.get(R.string.notif_mentioned))
        // Offene Bitte um den Live-Standort: „Teilen · 1 Stunde“ gleich hier, wenn Android es aus der Benachrichtigung erlaubt.
        unread.lastOrNull { it.kind == MessageKind.LOCATION_REQUEST && !it.outgoing }?.let { eu.threedns.meshup.location.LocationRequestShare.shareAction(context, it, System.currentTimeMillis()) }
            ?.let(builder::addAction)
        if (shortcutId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setShortcutId(shortcutId)
            builder.setLocusId(LocusIdCompat(shortcutId))
        } else {
            // Vor Android 11 gibt es keine Unterhaltungen: Profilbild als großes Symbol.
            avatar?.let { (it.loadDrawable(context) as? android.graphics.drawable.BitmapDrawable)?.bitmap }?.let(builder::setLargeIcon)
        }
        postMember(notificationId, builder, "$title: $lastText", conversationId, unread.map { it.id }, onlyIfShown, missingAvatars)
    }

    /**
     * App-Sperre mit verborgenem Inhalt: eine Benachrichtigung für alle Chats – ohne Namen, Text und Antworten.
     * [silent]: nur die Zahl auffrischen, ohne erneut zu klingeln.
     */
    private suspend fun postHidden(force: Boolean, silent: Boolean = false, channel: String = activeChannel(ID_HIDDEN_MESSAGES) ?: CHANNEL_DIRECT) {
        val count = db.conversations().unreadTotal()
        if (count == 0 && !force) {
            manager.cancel(ID_HIDDEN_MESSAGES)
            return
        }
        val open = PendingIntent.getActivity(
            context,
            ID_HIDDEN_MESSAGES,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.app_name))
            .setContentText(
                if (count == 0) Strings.get(R.string.notif_new_activity) else Strings.plural(R.plurals.applock_notification_messages, count, count),
            )
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setNumber(count)
            .setOnlyAlertOnce(silent)
            .setSilent(silent)
            // Eigene Gruppe, sonst bündelt Android sie mit der Dienst-Benachrichtigung.
            .setGroup(GROUP_HIDDEN)
            .build()
        post(ID_HIDDEN_MESSAGES, notification)
    }

    /**
     * Gesperrte Chats ([eu.threedns.meshup.data.ChatLocks]): eine gemeinsame Benachrichtigung für alle – „Neue Nachricht“ bzw.
     * „3 neue Nachrichten“, ohne Absender, Inhalt, Bild, Shortcut und Antworten; Antippen öffnet nur die App. Gezählt werden
     * ungelesene Nachrichten gesperrter, nicht stummer Chats. [silent]: nur die Zahl auffrischen, ohne erneut zu klingeln.
     */
    private suspend fun postLocked(force: Boolean, silent: Boolean, channel: String = activeChannel(LockedNotifications.ID) ?: CHANNEL_DIRECT) {
        val count = db.conversations().unreadLockedTotal()
        if (count == 0 && !force) {
            manager.cancel(LockedNotifications.ID)
            lockedPosted = false
            return
        }
        val open = PendingIntent.getActivity(
            context,
            LockedNotifications.ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.app_name))
            .setContentText(LockedNotifications.text(count))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // Auch auf dem Sperrbildschirm nur so viel.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(LockedNotifications.publicVersion(context, channel, BRAND_COLOR, count))
            .setAutoCancel(true)
            .setNumber(count)
            .setOnlyAlertOnce(silent)
            .setSilent(silent)
            // Eigene Gruppe, sonst bündelt Android sie mit der Dienst-Benachrichtigung bzw. den Chats.
            .setGroup(LockedNotifications.GROUP)
            .build()
        post(LockedNotifications.ID, notification)
        lockedPosted = true
    }

    /** Benachrichtigung gesperrter Chats: nur die Zahl still anpassen bzw. entfernen – nie zurückholen. */
    private suspend fun refreshLocked() {
        if (!lockedPosted) return
        val visible = activeIds()?.contains(LockedNotifications.ID) == true
        if (!visible) {
            lockedPosted = false
            return
        }
        when (NotificationRefresh.hidden(true, db.conversations().unreadLockedTotal())) {
            NotificationRefresh.Action.Keep -> Unit
            NotificationRefresh.Action.Remove -> {
                manager.cancel(LockedNotifications.ID)
                lockedPosted = false
            }
            is NotificationRefresh.Action.Update -> postLocked(force = false, silent = true)
        }
    }

    /**
     * Chat gesperrt bzw. entsperrt (hier oder auf einem anderen eigenen Handy, data.ChatLocks): Seine Benachrichtigungen
     * verschwinden, die gemeinsame der gesperrten Chats passt ihre Zahl an. Neu geklingelt wird nicht.
     */
    suspend fun onChatLockChanged(conversationId: String, locked: Boolean) {
        if (locked) cancelConversation(conversationId)
        refreshLocked()
    }

    /**
     * Kanal für eine Nachricht in [conv]: Einzelchats, Gruppen bzw. Netze. Auch die gemeinsamen Benachrichtigungen ohne Inhalt
     * (App-Sperre, gesperrte Chats) melden sich darüber – wer „Gruppen“ in Android leise oder aus hat, hört sie sonst trotzdem.
     */
    private fun messageChannel(conv: eu.threedns.meshup.data.db.ConversationEntity): String = when {
        conv.type == ConversationType.NETWORK -> {
            ensureNetworkChannel()
            CHANNEL_NETWORKS
        }
        NotificationHead.isGroup(conv) -> CHANNEL_GROUPS
        else -> CHANNEL_DIRECT
    }

    /** Kanal der gerade gezeigten Benachrichtigung [id]; null, wenn sie nicht zu sehen ist. */
    private fun activeChannel(id: Int): String? = runCatching {
        context.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.tag == null && it.id == id }?.notification?.channelId
    }.getOrNull()

    /** Erwähnungen einer Nachricht für die fette Hervorhebung im Text (nur die, deren Bereich passt). */
    private fun mentionsOf(m: MessageEntity) = eu.threedns.meshup.util.Mentions.clean(eu.threedns.meshup.util.Mentions.decode(m.mentions), m.text)

    /** Chat öffnen – mit [thread] gleich diesen Thread (data.Threads), dort bei [jumpTo]. */
    private fun openChatIntent(conversationId: String, thread: String? = null, jumpTo: String? = null): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_CHAT)
            .putExtra(EXTRA_CONVERSATION, conversationId)
            .putExtra(EXTRA_THREAD, thread)
            .putExtra(EXTRA_MESSAGE, jumpTo)

    private fun dismissIntent(notificationId: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        notificationId,
        Intent(context, NotificationActionReceiver::class.java)
            .setAction(NotificationActionReceiver.ACTION_DISMISSED)
            .putExtra(EXTRA_NOTIFICATION_ID, notificationId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * Zeigt der Chat gerade eine Benachrichtigung (Nachrichten oder Reaktionen darin)? Mehrgeräte: Wer ihn dann öffnet,
     * lässt sie auch auf den anderen eigenen Geräten verschwinden – auch ohne Ungelesenes.
     */
    fun showing(conversationId: String): Boolean = synchronized(groupLock) {
        restoreGroups()
        perform(reconcile(), null)
        chatId(conversationId) in groups.members || reactionId(conversationId) in groups.members
    }

    /** Benachrichtigung des Chats (und Reaktionen darin) entfernen – Chat geöffnet, gelesen, nichts Ungelesenes. */
    fun cancelConversation(conversationId: String) = synchronized(groupLock) {
        restoreGroups()
        perform(reconcile() + groups.removeAll(listOf(chatId(conversationId), reactionId(conversationId), locationAnswerId(conversationId)), cancel = true), null)
        // Die gemeinsame Benachrichtigung ohne Inhalt verrät keinen Chat – wer liest, braucht sie nicht mehr.
        if (settings.settings.value.hideNotificationContent) manager.cancel(ID_HIDDEN_MESSAGES)
        // Gesperrte Chats: Zahl anpassen (gelesen), still.
        if (lockedPosted) scope?.launch { runCatching { refreshLocked() } }
    }

    /** Reaktionen eines Chats als gesehen („Gelesen“ an der Benachrichtigung) – nur sie, die Nachrichten bleiben. */
    fun cancelReaction(conversationId: String) = synchronized(groupLock) {
        restoreGroups()
        perform(reconcile() + groups.removeAll(listOf(reactionId(conversationId)), cancel = true), null)
    }

    /**
     * Der Lösch-Intent ist da – sofort merken, aufgeräumt wird erst nach [DISMISS_SETTLE_MS] ([onDismissed]). Ohne das zählte
     * eine eben gesendete noch [SETTLE_MS] lang als gezeigt, und eine stille Auffrischung (Profilbild, fertige Datei,
     * bearbeitet, anderswo gelesen) oder das Umhängen in eine andere Gruppe holte die weggewischte zurück.
     */
    fun noteDismissed(notificationId: Int) = synchronized(groupLock) {
        restoreGroups()
        if (notificationId in groups.members) dismissed += notificationId
    }

    /** Vom Nutzer weggewischt (Lösch-Intent), auch mit der ganzen Gruppe. */
    fun onDismissed(notificationId: Int) = synchronized(groupLock) {
        restoreGroups()
        perform(reconcile() + groups.remove(notificationId, cancel = false), null)
    }

    /**
     * Was das System nicht mehr zeigt (weggewischt, mit der Gruppe entfernt, beim Antippen geschlossen),
     * aus dem Stand nehmen – bevor etwas verschoben wird, das sonst wieder auftauchte. Eben Gesendetes
     * zählt noch [SETTLE_MS] lang als gezeigt (das System übernimmt es nicht sofort).
     */
    private fun reconcile(): List<NotificationGroups.Step> {
        val active = activeIds() ?: return emptyList()
        // Das System zeigt sie: Die Schonfrist ist vorbei (fehlt sie danach, ist sie wirklich weg), und was nach dem
        // Wegwischen neu kam, ist nicht mehr weggewischt.
        postedAt.keys.removeAll(active)
        dismissed.removeAll(active)
        val gone = NotificationRefresh.gone(groups.members, active, dismissed, ::recentlyPosted)
        return if (gone.isEmpty()) emptyList() else groups.removeAll(gone, cancel = false)
    }

    /** IDs, die das System gerade von uns zeigt (null, wenn es nicht zu erfahren ist). */
    private fun activeIds(): Set<Int>? = runCatching {
        context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.tag == null }.mapTo(HashSet()) { it.id }
    }.getOrNull()

    private fun recentlyPosted(id: Int): Boolean = postedAt[id]?.let { SystemClock.elapsedRealtime() - it <= SETTLE_MS } ?: false

    /**
     * Chat- oder Reaktions-Benachrichtigung zeigen. [line] steht in der Zusammenfassung, sobald mehr
     * als eine offen ist; Gruppe und Reihenfolge bestimmt [NotificationGroups]. [messageIds] = die gezeigten
     * Nachrichten (für [onMessagesDeleted]); mit [onlyIfShown] nur, solange sie noch zu sehen ist.
     */
    private fun postMember(
        id: Int,
        builder: NotificationCompat.Builder,
        line: CharSequence,
        conversationId: String,
        messageIds: List<String>,
        onlyIfShown: Boolean = false,
        missingAvatars: Set<String> = emptySet(),
        reaction: ShownReaction? = null,
    ) {
        if (!canPost()) return
        builder.addExtras(Bundle().apply {
            putBoolean(EXTRA_MESSAGE_GROUP, true)
            putCharSequence(EXTRA_SUMMARY_LINE, line)
            putString(EXTRA_CONVERSATION, conversationId)
            putStringArrayList(EXTRA_MESSAGE_IDS, ArrayList(messageIds))
            putStringArrayList(EXTRA_MISSING_AVATARS, ArrayList(missingAvatars))
            reaction?.let { putStringArrayList(EXTRA_REACTION, arrayListOf(it.reactorKey, it.emoji, it.preview, it.messageId, it.at.toString())) }
        })
        synchronized(groupLock) {
            restoreGroups()
            val repaired = reconcile()
            if (onlyIfShown && id !in groups.members) {
                perform(repaired, null)
                return
            }
            lines[id] = line
            chatsOf[id] = conversationId
            messagesOf[id] = messageIds
            if (missingAvatars.isEmpty()) avatarsOf.remove(id) else avatarsOf[id] = missingAvatars
            if (reaction == null) reactionsOf.remove(id) else reactionsOf[id] = reaction
            perform(repaired + groups.post(id), id to builder)
        }
    }

    private fun perform(steps: List<NotificationGroups.Step>, posting: Pair<Int, NotificationCompat.Builder>?) {
        for (step in steps) {
            when (step) {
                is NotificationGroups.Step.Post -> {
                    val (id, builder) = posting ?: continue
                    if (id != step.id) continue
                    val n = builder.setGroup(step.group).build()
                    shown[id] = n
                    postedAt[id] = SystemClock.elapsedRealtime()
                    dismissed -= id
                    post(id, n)
                }
                is NotificationGroups.Step.Regroup -> {
                    val old = shown[step.id] ?: continue
                    // Was das System nicht mehr zeigt, nicht verschieben – das zeigte sie neu.
                    val active = activeIds()
                    if (active != null && NotificationRefresh.gone(listOf(step.id), active, dismissed, ::recentlyPosted).isNotEmpty()) continue
                    // Nur noch für Benachrichtigungen aus einem älteren Stand (eigene Gruppe, NotificationGroups) – einmal.
                    // Still verschieben: gleiche Benachrichtigung, nur in der anderen Gruppe, ohne erneut zu klingeln.
                    // „Nur einmal melden“ reicht dafür nicht: Es gilt nur für eine Aktualisierung. Geht gleich danach die
                    // Zusammenfassung weg (die andere wurde angetippt, ihr Chat ist offen), nimmt das System die alte Fassung
                    // – noch in der gemeinsamen Gruppe – mit weg, bevor die verschobene ankommt; die gilt dann als neu und
                    // klingelte wie eben zugestellt. GROUP_ALERT_SUMMARY macht sie selbst stumm (wie setSilent), ob neu oder nicht.
                    val moved = Notification.Builder.recoverBuilder(context, old)
                        .setGroup(step.group)
                        .setOnlyAlertOnce(true)
                        .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
                        .build()
                    shown[step.id] = moved
                    postedAt[step.id] = SystemClock.elapsedRealtime()
                    post(step.id, moved)
                }
                is NotificationGroups.Step.Cancel -> manager.cancel(step.id)
                NotificationGroups.Step.PostSummary -> postSummary()
                NotificationGroups.Step.CancelSummary -> {
                    summaryState = null
                    manager.cancel(ID_MESSAGES_SUMMARY)
                }
            }
        }
        // Entfernte und weggewischte vergessen.
        shown.keys.retainAll(groups.members)
        lines.keys.retainAll(groups.members)
        chatsOf.keys.retainAll(groups.members)
        messagesOf.keys.retainAll(groups.members)
        avatarsOf.keys.retainAll(groups.members)
        reactionsOf.keys.retainAll(groups.members)
        postedAt.keys.retainAll(groups.members)
        dismissed.retainAll(groups.members)
    }

    /** Nach einem Neustart: was das System noch von uns zeigt, als Ausgangsstand übernehmen. */
    private fun restoreGroups() {
        if (restored) return
        restored = true
        val active = runCatching { context.getSystemService(NotificationManager::class.java).activeNotifications.toList() }.getOrDefault(emptyList())
        val members = active.filter { it.tag == null && it.notification.extras.getBoolean(EXTRA_MESSAGE_GROUP) }
        groups.restore(members.associate { it.id to it.notification.group }, active.any { it.tag == null && it.id == ID_MESSAGES_SUMMARY })
        for (sbn in members) {
            shown[sbn.id] = sbn.notification
            lines[sbn.id] = sbn.notification.extras.getCharSequence(EXTRA_SUMMARY_LINE) ?: ""
            sbn.notification.extras.getString(EXTRA_CONVERSATION)?.let { chatsOf[sbn.id] = it }
            sbn.notification.extras.getStringArrayList(EXTRA_MESSAGE_IDS)?.let { messagesOf[sbn.id] = it }
            sbn.notification.extras.getStringArrayList(EXTRA_MISSING_AVATARS)?.takeIf { it.isNotEmpty() }?.let { avatarsOf[sbn.id] = it.toSet() }
            sbn.notification.extras.getStringArrayList(EXTRA_REACTION)?.takeIf { it.size == 5 }?.let {
                reactionsOf[sbn.id] = ShownReaction(it[0], it[1], it[2], it[3], it[4].toLongOrNull() ?: sbn.postTime)
            }
        }
    }

    /** Zusammenfassung über allen offenen (mit nur einer zeigt Android allein sie): meldet sich nie selbst (GROUP_ALERT_CHILDREN), zeigt je eine Zeile. */
    private fun postSummary() {
        val ids = groups.members.toList()
        val chats = ids.mapNotNull { chatsOf[it] }.distinct().size.coerceAtLeast(1)
        val title = Strings.plural(R.plurals.notif_group_title, chats, chats)
        // Unverändert und noch da: nicht erneut senden. Mit nur einer offenen ist die Zusammenfassung nicht zu sehen, ihr Inhalt
        // also gleich – sonst gingen je Nachricht zwei Aktualisierungen ans System, und das verwirft, was zu schnell kommt.
        val state = if (ids.size == 1) "1" else title + "\n" + ids.takeLast(MAX_SUMMARY_LINES).joinToString("\n") { lines[it].toString() }
        if (state == summaryState && activeIds()?.contains(ID_MESSAGES_SUMMARY) == true) return
        summaryState = state
        val style = NotificationCompat.InboxStyle()
        ids.takeLast(MAX_SUMMARY_LINES).forEach { id -> lines[id]?.let(style::addLine) }
        style.setBigContentTitle(title)
        val open = PendingIntent.getActivity(
            context,
            ID_MESSAGES_SUMMARY,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, summaryChannel())
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(ids.mapNotNull { lines[it]?.toString()?.substringBefore(": ") }.distinct().joinToString(", "))
            .setStyle(style)
            .setGroup(GROUP_MESSAGES)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(open)
            .build()
        post(ID_MESSAGES_SUMMARY, n)
    }

    /** Kanal der Zusammenfassung: Einzelchats, außer der Nutzer hat sie abgeschaltet. */
    private fun summaryChannel(): String {
        val direct = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_DIRECT)
        return if (direct != null && direct.importance == NotificationManager.IMPORTANCE_NONE) CHANNEL_GROUPS else CHANNEL_DIRECT
    }

    /**
     * Die eigene Live-Standort-Freigabe ([LiveShare]) als Live-Benachrichtigung: Ab Android 16 hervorgehoben (oben in der
     * Liste, Chip in der Statusleiste mit der rückwärts laufenden Restzeit), darunter wie bisher dauerhaft. Sie gehört zum
     * Vordergrunddienst (LiveLocationService), der die App so lange am Leben hält; „Beenden“ stoppt alle Freigaben, ein
     * Tipp öffnet den Chat (bei mehreren die App). Mit wem, steht wie bei Nachrichten nicht auf einem Sperrbildschirm, der
     * vertrauliche Inhalte verbirgt, und nirgends ohne Inhalte in Benachrichtigungen – dort nur die Zahl der Chats.
     */
    fun liveLocationNotification(share: LiveShare, stop: PendingIntent): Notification {
        val target = share.conversationId?.let { openChatIntent(it) } ?: Intent(context, MainActivity::class.java)
        val open = PendingIntent.getActivity(
            context,
            ID_LIVE_LOCATION,
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val now = System.currentTimeMillis()
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, java.util.Locale.getDefault())
        val count = share.chats.size.coerceAtLeast(1)
        val anonymous = Strings.plural(R.plurals.notif_live_location_chats, count, count)
        val names = if (settings.settings.value.hideNotificationContent) "" else LiveShare.names(share.chats, Strings.get(R.string.notif_live_location_more))
        val detail = when {
            share.sentAt > 0 && share.accuracy > 0 ->
                Strings.get(R.string.notif_live_location_sent_accuracy, time.format(java.util.Date(share.sentAt)), share.accuracy.toInt().coerceAtLeast(1))
            share.sentAt > 0 -> Strings.get(R.string.notif_live_location_sent, time.format(java.util.Date(share.sentAt)))
            else -> Strings.get(R.string.notif_live_location_locating)
        }
        val stopAction = NotificationCompat.Action.Builder(R.drawable.ic_close, Strings.get(R.string.notif_action_stop), stop)
            .setShowsUserInterface(false)
            .build()

        fun builder(with: String): NotificationCompat.Builder {
            val text = if (share.until > now) Strings.get(R.string.notif_live_location_until, with, time.format(java.util.Date(share.until))) else with
            return NotificationCompat.Builder(context, CHANNEL_LIVE_LOCATION)
                .setSmallIcon(R.drawable.ic_location)
                .setColor(BRAND_COLOR)
                .setContentTitle(Strings.get(R.string.notif_live_location_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$text\n$detail"))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setGroup(GROUP_LIVE_LOCATION)
                .setCategory(NotificationCompat.CATEGORY_LOCATION_SHARING)
                .addAction(stopAction)
                // Android 16: als Live-Benachrichtigung hervorheben; die Restzeit läuft im Chip von selbst herunter.
                .setRequestPromotedOngoing(true)
                .apply {
                    if (share.until > now) {
                        setWhen(share.until).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                    } else {
                        setShortCriticalText(Strings.get(R.string.notif_live_location_chip))
                    }
                }
        }
        val public = builder(anonymous).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (names.isEmpty()) return public.build()
        return builder(Strings.get(R.string.notif_live_location_with, names))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public.build())
            .build()
    }

    /** „Laura hat mit ❤️ auf deine Nachricht reagiert" — nur für eigene Nachrichten ([messageId]). */
    suspend fun notifyReaction(conversationId: String, reactorKey: String, emoji: String, preview: String, messageId: String) {
        val s = settings.settings.value
        // Ohne Inhalt in Benachrichtigungen verriete schon die Reaktion zu viel.
        if (!s.notifications || !canPost() || s.hideNotificationContent) return
        // Gesperrte Chats: keine Reaktionen – sie verrieten Namen und Inhalt.
        val conv = db.conversations().get(conversationId)?.takeIf { !it.locked } ?: return
        // Auch Gruppen in einem anderen Netz (WhatsApp über die Bridge: Netz-Chat ohne Gegenüber).
        val isGroup = conv.type == ConversationType.GROUP || (conv.type == ConversationType.NETWORK && conv.peerKey == null)
        if (conv.muted || (isGroup && !s.reactionNotificationsGroup) || (!isGroup && !s.reactionNotificationsDirect)) return
        postReaction(conv, ShownReaction(reactorKey, emoji, preview, messageId, System.currentTimeMillis()), silent = false)
    }

    /**
     * [reactorKey] hat die Reaktion auf [messageId] zurückgenommen: Zeigt die Benachrichtigung des Chats genau sie, verschwindet
     * sie – sonst stünde „… hat mit ❤️ reagiert“ weiter da.
     */
    fun onReactionRemoved(conversationId: String, messageId: String, reactorKey: String) {
        val id = reactionId(conversationId)
        synchronized(groupLock) {
            restoreGroups()
            val r = reactionsOf[id] ?: return
            if (r.messageId != messageId || r.reactorKey != reactorKey) return
            perform(reconcile() + groups.removeAll(listOf(id), cancel = true), null)
        }
    }

    /**
     * Reaktion zeigen bzw. still neu bauen ([silent], [onlyIfShown] – etwa, wenn das Bild des Reagierenden ankam). Wie die
     * Nachrichten als Unterhaltung: Person mit Profilbild und Shortcut des Chats – bisher stand sie ohne jedes Bild da.
     */
    private suspend fun postReaction(chat: eu.threedns.meshup.data.db.ConversationEntity, r: ShownReaction, silent: Boolean, onlyIfShown: Boolean = false) {
        val conv = shown(chat)
        val conversationId = conv.id
        val isGroup = conv.type == ConversationType.GROUP || (conv.type == ConversationType.NETWORK && conv.peerKey == null)
        val contact = db.contacts().get(r.reactorKey)
        // Wie im Chat: Kontakt, sonst der Name aus dem Gruppenstand (nicht „~<Schlüssel>“ für Mitglieder ohne Kontakt).
        val who = contact?.displayName()
            ?: (if (isGroup) db.groups().members(conversationId).firstOrNull { it.memberKey == r.reactorKey }?.name?.ifBlank { null } else null)
            ?: contactName(r.reactorKey)
        val missingAvatars = HashSet<String>()
        val reactorAvatar = contact?.avatarPath
            ?: if (eu.threedns.meshup.networks.NetIds.isExternal(r.reactorKey)) db.net().extContact(r.reactorKey)?.avatarPath else null
        noteAvatar(NotificationAvatars.person(r.reactorKey), reactorAvatar, missingAvatars)
        if (isGroup) noteAvatar(NotificationAvatars.chat(conversationId), conv.avatarPath, missingAvatars)
        val id = reactionId(conversationId)
        val open = PendingIntent.getActivity(
            context,
            id,
            openChatIntent(conversationId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (isGroup) conv.title?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.data_group) else who
        val said = Strings.get(R.string.notif_reaction, r.emoji, r.preview.take(60))
        val text = if (isGroup) Strings.get(R.string.notif_reaction_group, who, r.emoji, r.preview.take(60)) else said
        // „Gelesen“: nur diese Reaktion weg (neue Nachrichten des Chats bleiben in ihrer Benachrichtigung).
        val seen = PendingIntent.getBroadcast(
            context,
            id,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_REACTION_SEEN)
                .putExtra(EXTRA_CONVERSATION, conversationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val seenAction = NotificationCompat.Action.Builder(R.drawable.ic_done_all, Strings.get(R.string.notif_action_seen), seen)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
        // Der Reagierende spricht (Name und Bild zeigt Android selbst), in Gruppen unter dem Namen der Gruppe.
        val reactor = Person.Builder().setKey(r.reactorKey).setName(who).setIcon(personIcon(who, r.reactorKey, reactorAvatar)).setImportant(!isGroup).build()
        val me = Person.Builder().setName(Strings.get(R.string.data_you)).setKey("me").build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(if (isGroup) title else null)
            .setGroupConversation(isGroup)
            .addMessage(said, r.at, reactor)
        val builder = NotificationCompat.Builder(context, CHANNEL_REACTIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setStyle(style)
            .setContentTitle(title)
            .setContentText(text)
            .setWhen(r.at)
            .setShowWhen(true)
            .setContentIntent(open)
            .setDeleteIntent(dismissIntent(id))
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silent)
            .setSilent(silent)
            .addAction(seenAction)
        // Mit dem Shortcut des Chats als Unterhaltung (Profilbild groß links) wie die Nachrichten; vorher als großes Symbol.
        val shortcutId = runCatching { shortcuts?.shortcutFor(conv) }.getOrNull()
        if (shortcutId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setShortcutId(shortcutId)
            builder.setLocusId(LocusIdCompat(shortcutId))
        } else {
            (if (isGroup) personIcon(title, conversationId, conv.avatarPath) else reactor.icon)
                ?.let { (it.loadDrawable(context) as? android.graphics.drawable.BitmapDrawable)?.bitmap }?.let(builder::setLargeIcon)
        }
        postMember(id, builder, "$title: $text", conversationId, listOf(r.messageId), onlyIfShown, missingAvatars, r)
    }

    /**
     * „Ben hat abgelehnt“: Das Gegenüber teilt seinen Live-Standort nicht (Antwort auf die eigene Bitte [requestId]). Leise
     * im Kanal der Einzelchats – kein Ton, kein Heads-up; wie Reaktionen bei den Chat-Benachrichtigungen, weg beim Öffnen
     * des Chats. Stumm, abgeschaltet oder ohne Inhalt (App-Sperre): nichts.
     */
    suspend fun notifyLocationDeclined(conversationId: String, peerKey: String, requestId: String) {
        val s = settings.settings.value
        if (!s.notifications || !canPost() || s.hideNotificationContent) return
        val conv = db.conversations().get(conversationId) ?: return
        if (conv.muted || conv.locked) return
        val contact = db.contacts().get(peerKey)
        val who = contact?.displayName() ?: ChatRepository.fallbackName(peerKey)
        val id = locationAnswerId(conversationId)
        val open = PendingIntent.getActivity(
            context,
            id,
            openChatIntent(conversationId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = Strings.get(R.string.locreq_notif_declined_title, who)
        val text = Strings.get(R.string.locreq_notif_declined_text)
        val builder = NotificationCompat.Builder(context, CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(text)
            .setLargeIcon(AvatarBitmaps.person(who, peerKey, contact?.avatarPath))
            .setContentIntent(open)
            .setDeleteIntent(dismissIntent(id))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(true)
            .setAutoCancel(true)
        postMember(id, builder, "$title: $text", conversationId, listOf(requestId))
    }

    /**
     * In einem Status erwähnt ([story], Payload.Story.mentions): „Anna hat dich in einem Status erwähnt“, Antippen öffnet ihn
     * im Betrachter. Wie bei WhatsApp auch, wenn ihre Status stummgeschaltet sind – die Erwähnung gilt mir. Mit verborgenen
     * Inhalten ohne Namen.
     */
    suspend fun notifyStoryMention(story: StoryEntity) {
        val s = settings.settings.value
        if (!s.notifications || !canPost()) return
        val contact = db.contacts().get(story.authorKey)
        val who = contact?.displayName() ?: ChatRepository.fallbackName(story.authorKey)
        val id = storyMentionId(story.id)
        val open = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_STORY)
                .putExtra(EXTRA_STORY_AUTHOR, story.authorKey)
                .putExtra(EXTRA_STORY_ID, story.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hidden = s.hideNotificationContent
        val title = if (hidden) Strings.get(R.string.story_mention_notif_hidden) else Strings.get(R.string.story_mention_notif_title, who)
        val builder = NotificationCompat.Builder(context, CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(Strings.get(R.string.story_mention_notif_text))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
        if (!hidden) builder.setLargeIcon(AvatarBitmaps.person(who, story.authorKey, contact?.avatarPath))
        // Läuft der Status ab, geht sie von selbst ([cancelStoryMention] bei Ansehen und Löschen).
        val left = story.expiresAt - System.currentTimeMillis()
        if (left <= 0) return
        builder.setTimeoutAfter(left)
        postAlone(id, CHANNEL_DIRECT, builder, title, Strings.get(R.string.story_mention_notif_text), open, timeoutMs = left)
    }

    /** Status angesehen, gelöscht oder abgelaufen: Die Erwähnung darin ist erledigt. */
    fun cancelStoryMention(storyId: String) = cancelAlone(storyMentionId(storyId))

    /**
     * Einzelne Benachrichtigung außerhalb der Chats (Feed, Einladung, Status-Erwähnung) in einer eigenen Gruppe mit stiller
     * Zusammenfassung ([postGroupSummary]) – ohne Gruppe bündelt Android sie mit anderen zu einer Sammlung „MeshUp“.
     * Entfernt wird sie mit [cancelAlone].
     */
    private fun postAlone(id: Int, channel: String, builder: NotificationCompat.Builder, title: CharSequence, text: CharSequence?, open: PendingIntent?, timeoutMs: Long = 0) {
        if (!canPost()) return
        val group = "$GROUP_ALONE.$id"
        postGroupSummary(aloneSummaryId(id), group, channel, R.drawable.ic_notification, BRAND_COLOR, title, text, open, timeoutMs = timeoutMs)
        post(id, builder.setGroup(group).build())
    }

    /** Eine mit [postAlone] gezeigte Benachrichtigung samt ihrer Zusammenfassung entfernen. */
    fun cancelAlone(id: Int) {
        manager.cancel(id)
        manager.cancel(aloneSummaryId(id))
    }

    // ---------------------------------------------------------------- Feed

    /** Kanal „Feed“: neue Follower, Kommentare, Antworten, Reaktionen, Erwähnungen – mittlere Wichtigkeit, kein Chat. */
    private fun feedChannel() = NotificationChannel(CHANNEL_FEED, Strings.get(R.string.feed_notif_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = Strings.get(R.string.feed_notif_channel_desc)
    }

    /**
     * Feed (docs/feeds.md): neuer Follower, Kommentar bzw. Antwort oder Reaktion – „Anna folgt dir jetzt“, „Anna hat kommentiert“
     * mit dem Text, „Anna reagiert mit 👍“. Antippen öffnet den Beitrag ([postId] von [postAuthor]) bzw. ohne Beitrag den Feed von
     * [actor]. Eigener Kanal „Feed“ (mittlere Wichtigkeit). Je Beitrag und Art eine Benachrichtigung; mit verborgenen Inhalten
     * ohne Namen und Text. Kommentar, Antwort und Erwähnung ([itemId] von [actor]) tragen „Gefällt mir“ und „Antworten“ –
     * nicht mit verborgenen Inhalten (App-Sperre).
     */
    suspend fun notifyFeed(kind: Int, actor: String, actorName: String?, postAuthor: String?, postId: String?, text: String?, others: Int = 0, itemId: String? = null) {
        val s = settings.settings.value
        if (!s.notifications || !canPost()) return
        // Für den Fall, dass die Kanäle vor diesem Stand angelegt wurden: nachholen (in der Gruppe „Nachrichten“).
        context.getSystemService(NotificationManager::class.java).let { nm -> if (nm.getNotificationChannel(CHANNEL_FEED) == null) ChannelGroups.create(nm, feedChannel()) }
        val contact = db.contacts().get(actor)
        val who = contact?.displayName()?.ifBlank { null } ?: actorName?.ifBlank { null } ?: ChatRepository.fallbackName(actor)
        val id = feedId(kind, postId ?: actor)
        val open = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_FEED)
                .putExtra(EXTRA_FEED_AUTHOR, postAuthor ?: actor)
                .putExtra(EXTRA_FEED_POST, postId)
                // Kommentar, Antwort, Erwähnung: Der Beitrag öffnet sich bei diesem Kommentar.
                .putExtra(EXTRA_FEED_ITEM, itemId)
                .putExtra(EXTRA_FEED_ITEM_AUTHOR, itemId?.let { actor })
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hidden = s.hideNotificationContent
        val title = when {
            hidden -> Strings.get(R.string.feed_notif_hidden)
            kind == FEED_FOLLOW -> Strings.get(R.string.feed_notif_follow, who)
            kind == FEED_REQUEST -> Strings.get(R.string.feed_notif_request, who)
            kind == FEED_ACCEPTED -> Strings.get(R.string.feed_notif_accepted, who)
            kind == FEED_COMMENT -> Strings.get(R.string.feed_notif_comment, who)
            kind == FEED_ANSWER -> Strings.get(R.string.feed_notif_answer, who)
            kind == FEED_MENTION -> Strings.get(R.string.feed_notif_mention, who)
            others > 0 -> Strings.get(R.string.feed_notif_reaction_more, who, others)
            else -> Strings.get(R.string.feed_notif_reaction, who, text.orEmpty())
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_FEED)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            // Weitere Reaktionen auf denselben Beitrag („Anna und 2 weitere“): Solange die Benachrichtigung noch steht,
            // ändert sich nur ihr Text – geklingelt hat es dafür schon.
            .setOnlyAlertOnce(kind == FEED_REACTION)
        var shownText: CharSequence? = null
        if (!hidden) {
            if (kind != FEED_FOLLOW && kind != FEED_REQUEST && kind != FEED_ACCEPTED && kind != FEED_REACTION && !text.isNullOrBlank()) {
                shownText = text.take(200)
                builder.setContentText(shownText)
            }
            builder.setLargeIcon(AvatarBitmaps.person(who, actor, contact?.avatarPath))
            if (itemId != null && (kind == FEED_COMMENT || kind == FEED_ANSWER || kind == FEED_MENTION)) {
                fun action(name: String, request: Int, flags: Int) = PendingIntent.getBroadcast(
                    context,
                    request,
                    Intent(context, NotificationActionReceiver::class.java)
                        .setAction(name)
                        .putExtra(EXTRA_FEED_AUTHOR, actor)
                        .putExtra(EXTRA_FEED_POST, itemId)
                        .putExtra(EXTRA_NOTIFICATION_ID, id),
                    PendingIntent.FLAG_UPDATE_CURRENT or flags,
                )
                builder.addAction(
                    NotificationCompat.Action.Builder(0, Strings.get(R.string.feed_like), action(NotificationActionReceiver.ACTION_FEED_LIKE, id + 1, PendingIntent.FLAG_IMMUTABLE))
                        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_THUMBS_UP)
                        .setShowsUserInterface(false)
                        .build(),
                )
                builder.addAction(
                    NotificationCompat.Action.Builder(R.drawable.ic_reply, Strings.get(R.string.notif_action_reply), action(NotificationActionReceiver.ACTION_FEED_REPLY, id, PendingIntent.FLAG_MUTABLE))
                        .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(Strings.get(R.string.feed_comment_hint)).build())
                        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                        .setShowsUserInterface(false)
                        .build(),
                )
            }
        }
        postAlone(id, CHANNEL_FEED, builder, title, shownText, open)
    }

    /**
     * Nach „Antworten“ an einer Feed-Benachrichtigung: Android hält sie nach einer Direktantwort fest (ein bloßes Entfernen
     * bliebe ohne Wirkung, sie stünde mit drehendem Kreis da) – also still durch „Antwort gesendet“ mit dem eigenen Text
     * ersetzen, ohne Knöpfe; nach kurzer Zeit verschwindet sie von selbst. [sent] = false: Den Beitrag gibt es nicht mehr.
     */
    fun feedReplied(id: Int, text: String?, sent: Boolean) {
        val builder = NotificationCompat.Builder(context, CHANNEL_FEED)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(if (sent) R.string.feed_notif_replied else R.string.feed_notif_gone))
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(FEED_REPLIED_MS)
        val shownText = text?.take(200)?.takeIf { sent && it.isNotBlank() && !settings.settings.value.hideNotificationContent }
        shownText?.let(builder::setContentText)
        // Samt Zusammenfassung – beide verschwinden nach derselben Zeit.
        postAlone(id, CHANNEL_FEED, builder, Strings.get(if (sent) R.string.feed_notif_replied else R.string.feed_notif_gone), shownText, null, timeoutMs = FEED_REPLIED_MS)
    }

    // ---------------------------------------------------------------- Einladungen zu Communitys

    /**
     * Einladung zu einer Community (data.CommunityInvites, MeshUp bzw. Matrix-Space über die Bridge): „Einladung zu Sportverein“ –
     * „Anna lädt dich ein“ mit dem Bild der Community und „Ablehnen“/„Annehmen“; Antippen öffnet den Reiter „Communitys“. Eigener
     * Kanal „Einladungen“. Mit verborgenen Inhalten (App-Sperre) ohne Namen, Bild und Knöpfe.
     */
    suspend fun notifyCommunityInvite(invite: CommunityInviteEntity) {
        val s = settings.settings.value
        if (!s.notifications || !canPost() || invite.outgoing) return
        val id = communityInviteId(invite.id)
        val open = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_COMMUNITIES)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hidden = s.hideNotificationContent
        val who = invite.peerName.ifBlank { contactName(invite.peerKey) }
        val title = if (hidden) Strings.get(R.string.notif_invite_hidden) else Strings.get(R.string.community_invites_title, invite.name)
        val builder = NotificationCompat.Builder(context, CHANNEL_INVITES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(if (hidden) Strings.get(R.string.notif_invite_hidden_text) else Strings.get(R.string.notif_invite_text, who))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
        if (!hidden) {
            builder.setLargeIcon(AvatarBitmaps.person(invite.name, invite.communityId, invite.avatarPath))
            builder.addAction(0, Strings.get(R.string.community_invites_decline), inviteAction(NotificationActionReceiver.ACTION_DECLINE_INVITE, invite.id, id))
            builder.addAction(0, Strings.get(R.string.community_invites_accept), inviteAction(NotificationActionReceiver.ACTION_ACCEPT_INVITE, invite.id, id))
        }
        postAlone(id, CHANNEL_INVITES, builder, title, if (hidden) Strings.get(R.string.notif_invite_hidden_text) else Strings.get(R.string.notif_invite_text, who), open)
    }

    fun cancelCommunityInvite(inviteId: String) = cancelAlone(communityInviteId(inviteId))

    private fun inviteAction(action: String, inviteId: String, requestBase: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestBase xor action.hashCode(),
        Intent(context, NotificationActionReceiver::class.java).setAction(action).putExtra(EXTRA_INVITE, inviteId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private suspend fun contactName(key: String): String = when {
        // Kontakt in einem anderen Netz (x:…): Name laut Bridge.
        eu.threedns.meshup.networks.NetIds.isExternal(key) -> db.net().extContact(key)?.name?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_unknown_contact)
        else -> db.contacts().get(key)?.displayName() ?: ChatRepository.fallbackName(key)
    }

    // ---------------------------------------------------------------- Anrufe

    private fun callPerson(name: String, avatarPath: String?): Person =
        Person.Builder()
            .setName(name)
            .setImportant(true)
            .setIcon(avatarPath?.let { loadCircle(it) }?.let { IconCompat.createWithBitmap(it) })
            .build()

    /** [text] ersetzt „Eingehender Anruf“, etwa „Gruppenanruf · Anna ruft an“. */
    fun incomingCallNotification(callId: String, name: String, avatarPath: String?, video: Boolean = false, text: String? = null): Notification {
        val fullScreen = PendingIntent.getActivity(
            context,
            REQUEST_CALL_SCREEN,
            CallActivity.intent(context, null),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val answer = PendingIntent.getActivity(
            context,
            REQUEST_CALL_ANSWER,
            CallActivity.intent(context, CallActivity.ACTION_ANSWER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val decline = PendingIntent.getBroadcast(
            context,
            REQUEST_CALL_DECLINE,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_DECLINE_CALL)
                .putExtra(EXTRA_CALL_ID, callId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(if (video) R.drawable.ic_videocam else R.drawable.ic_call)
            .setColor(BRAND_COLOR)
            .setContentTitle(name)
            .setContentText(text ?: Strings.get(if (video) R.string.video_incoming else R.string.notif_incoming_call))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(fullScreen, true)
            .setContentIntent(fullScreen)
            .setOngoing(true)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(callPerson(name, avatarPath), decline, answer).setIsVideo(video))
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        return n
    }

    fun showIncomingCall(callId: String, name: String, avatarPath: String?, video: Boolean = false, text: String? = null) {
        if (!canPost()) return
        post(ID_INCOMING_CALL, incomingCallNotification(callId, name, avatarPath, video, text))
    }

    fun cancelIncomingCall() = manager.cancel(ID_INCOMING_CALL)

    fun ongoingCallNotification(name: String, avatarPath: String?, connectedAt: Long?, status: String, video: Boolean = false): Notification {
        val open = PendingIntent.getActivity(
            context,
            REQUEST_CALL_SCREEN,
            CallActivity.intent(context, null),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hangUp = PendingIntent.getBroadcast(
            context,
            REQUEST_CALL_HANGUP,
            Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.ACTION_HANG_UP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ONGOING_CALL)
            .setSmallIcon(if (video) R.drawable.ic_videocam else R.drawable.ic_call)
            .setColor(BRAND_COLOR)
            .setContentTitle(name)
            .setContentText(status)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(callPerson(name, avatarPath), hangUp).setIsVideo(video))
        if (connectedAt != null) builder.setUsesChronometer(true).setWhen(connectedAt)
        return builder.build()
    }

    /**
     * [peerKey] = Chat, der beim Antippen aufgeht (bei einem Gruppenanruf, [group], die Gruppe). Jeder verpasste Anruf
     * steht in einer eigenen Gruppe mit stiller Zusammenfassung ([postGroupSummary]) – ohne bündelte Android 16 ihn mit
     * anderen hörbaren Benachrichtigungen (etwa einem zweiten verpassten Anruf) zu einer eingeklappten Sammlung. [via] = Anruf
     * in einem anderen Netz (Name des Netzes, Bridge-Link 1.9) – [peerKey] ist dann der Netz-Chat.
     *
     * Knöpfe wie bei WhatsApp ([MissedCallActions]): „Anrufen“ (nicht bei [blocked], in Netz-Chats nur mit [netCallable] – dann
     * über die Bridge) und „Nachricht“.
     */
    fun showMissedCall(
        peerKey: String,
        name: String,
        avatarPath: String?,
        time: Long,
        video: Boolean = false,
        group: Boolean = false,
        via: String? = null,
        blocked: Boolean = false,
        netCallable: Boolean = false,
    ) {
        if (!canPost()) return
        // Ohne Inhalt in Benachrichtigungen (App-Sperre) und für gesperrte Chats: nur „Verpasster Anruf“ – kein Name, kein Bild,
        // keine Knöpfe. Ob der Chat gesperrt ist, steht in der Datenbank, also nicht im aufrufenden Thread.
        val hide = settings.settings.value.hideNotificationContent
        val s = scope
        // Noch nicht gestartet: Ob der Chat gesperrt ist, lässt sich nicht fragen – dann lieber ohne Namen.
        if (hide || s == null) return postMissedCall(peerKey, name, avatarPath, time, video, group, via, blocked, netCallable, hidden = true, locked = false)
        s.launch {
            val locked = runCatching { db.conversations().isLocked(peerKey) == true }.getOrDefault(false)
            postMissedCall(peerKey, name, avatarPath, time, video, group, via, blocked, netCallable, hidden = locked, locked = locked)
        }
    }

    private fun postMissedCall(
        peerKey: String,
        name: String,
        avatarPath: String?,
        time: Long,
        video: Boolean,
        group: Boolean,
        via: String?,
        blocked: Boolean,
        netCallable: Boolean,
        hidden: Boolean,
        locked: Boolean,
    ) {
        val id = missedCallId(peerKey)
        val title = Strings.get(if (group) R.string.data_group_call_missed else if (video) R.string.video_call_missed else R.string.data_call_missed)
        val shownName = if (hidden) Strings.get(R.string.app_name) else name
        val open = PendingIntent.getActivity(
            context,
            peerKey.hashCode() + 7,
            Intent(context, MainActivity::class.java)
                // Gesperrter Chat: nur die App öffnen, wie bei seinen Nachrichten.
                .apply { if (!locked) setAction(ACTION_OPEN_CHAT).putExtra(EXTRA_CONVERSATION, peerKey) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_call_missed)
            .setColor(BRAND_COLOR)
            .setLargeIcon(avatarPath?.takeIf { !hidden }?.let { loadCircle(it) })
            .setContentTitle(title)
            .setContentText(shownName)
            .setWhen(time)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setGroup(missedCallGroup(id))
            .setContentIntent(open)
            .setAutoCancel(true)
            .apply { if (via != null && !hidden) setSubText(Strings.get(R.string.net_badge_via, via)) }
            .apply {
                if (hidden) return@apply
                val callable = group || eu.threedns.meshup.networks.NetIds.isKey(peerKey)
                MissedCallActions.buttons(network = via != null, blocked = blocked, callable = callable, netCallable = netCallable)
                    // Über die Bridge geht der Rückruf nur als Sprachanruf – auch nach einem verpassten Videoanruf.
                    .forEach { addAction(missedCallAction(it, id - ID_MISSED_BASE, peerKey, video && via == null, group)) }
            }
            .build()
        postGroupSummary(missedCallSummaryId(id), missedCallGroup(id), CHANNEL_MISSED, R.drawable.ic_call_missed, BRAND_COLOR, title, shownName, open)
        post(id, n)
    }

    /**
     * Knopf eines verpassten Anrufs: startet MainActivity direkt (ab Android 12 dürfen Receiver und Dienste aus einer
     * Benachrichtigung keine Activity mehr starten); die nimmt die Benachrichtigung samt Zusammenfassung weg und öffnet den
     * Chat bzw. ruft von dort zurück. Auf dem Sperrbildschirm lässt Android vorher entsperren. Der Anfrage-Code ist je
     * Benachrichtigung ([index]) und Knopf eigen – mehrere verpasste Anrufe überschreiben sich so nicht gegenseitig.
     */
    private fun missedCallAction(button: MissedCallActions.Button, index: Int, peerKey: String, video: Boolean, group: Boolean): NotificationCompat.Action {
        val call = button == MissedCallActions.Button.CALL
        // Über den nicht exportierten Alias: Nur so nimmt MainActivity „Anrufen“ an (MissedCallActions.launch).
        val intent = Intent().setClassName(context, MISSED_CALL_ALIAS)
            .setAction(if (call) ACTION_MISSED_CALL_BACK else ACTION_MISSED_MESSAGE)
            .putExtra(EXTRA_CONVERSATION, peerKey)
            .putExtra(EXTRA_VIDEO, video)
            .putExtra(EXTRA_GROUP, group)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context,
            MissedCallActions.requestCode(index, button),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val action = if (call) {
            NotificationCompat.Action.Builder(if (video && !group) R.drawable.ic_videocam else R.drawable.ic_call, Strings.get(R.string.notif_action_call_back), pending)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_CALL)
        } else {
            NotificationCompat.Action.Builder(R.drawable.ic_reply, Strings.get(R.string.notif_action_message), pending)
        }
        return action.setShowsUserInterface(true).build()
    }

    /** Zurückgerufen (bzw. den Gruppenanruf gestartet oder ihm beigetreten): verpasster Anruf samt Zusammenfassung weg. */
    fun cancelMissedCall(peerKey: String) {
        val id = missedCallId(peerKey)
        manager.cancel(id)
        manager.cancel(missedCallSummaryId(id))
    }

    /**
     * Stille Zusammenfassung einer Gruppe mit nur einem Kind (eingehender Notruf, Antwort eines Helfers, verpasster
     * Anruf): Ab Android 16 fasst das System Gruppen ohne Zusammenfassung zu „Aggregate_AlertingSection“ zusammen,
     * sobald zwei hörbare offen sind – eingeklappt, ohne Aktionen (im Emulator gesehen). Mit Zusammenfassung zeigt es
     * nur das Kind. Kommt vor dem Kind (sonst bündelt Android für einen Moment selbst), meldet sich nie selbst und
     * trägt Titel und Text des Kinds, falls sie doch einmal allein zu sehen ist; Wegwischen oder Antippen des Kinds
     * nimmt sie mit. [public] = auch auf dem Sperrbildschirm lesbar (Notrufe).
     */
    fun postGroupSummary(
        id: Int,
        group: String,
        channel: String,
        @DrawableRes icon: Int,
        color: Int,
        title: CharSequence,
        text: CharSequence?,
        open: PendingIntent?,
        public: Boolean = false,
        timeoutMs: Long = 0,
    ) {
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(icon)
            .setColor(color)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setGroup(group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setVisibility(if (public) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE)
            .apply { if (timeoutMs > 0) setTimeoutAfter(timeoutMs) }
            .build()
        post(id, n)
    }

    // ---------------------------------------------------------------- Dienst

    /**
     * Benachrichtigung des Verbindungsdienstes; [radioChats] = Chats mit „Funkgerät im Hintergrund“
     * (dann hört der Dienst mit), [desktop] = verknüpfter Computer, solange er ein Grund für den Dienst ist:
     * verbunden, „Verbindet mit …“ oder „nicht erreichbar · zuletzt …“ (dann steht das vorn).
     *
     * [notice] (mesh.BatteryPolicy): vor Android 13 wie bisher; ab Android 13 ruhig und wegwischbar, mit „Ausblenden“
     * (öffnet den Kanal – der Dienst steht dann nur noch unter „Aktive Apps“). Der Hinweis zur Akku-Optimierung ist eine
     * eigene Benachrichtigung ([showBatteryHint]); hier sieht die des Dienstes dann aus wie ohne ihn.
     */
    fun serviceNotification(
        peers: Int,
        relayed: Int,
        radioChats: Int = 0,
        desktop: LinkPresence.Notice? = null,
        notice: BatteryPolicy.ServiceNotice = BatteryPolicy.ServiceNotice.NORMAL,
    ): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                // Mit „Nachrichten für andere“: Antippen erklärt in „In der Nähe“, was das heißt.
                .apply { if (relayed > 0) action = MainActivity.ACTION_RELAY_INFO },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = buildString {
            desktop?.let { append(desktopText(it)) }
            if (peers > 0 || desktop == null) {
                if (desktop != null) append(" · ")
                append(
                    if (peers == 0) {
                        Strings.get(R.string.notif_service_searching)
                    } else {
                        Strings.plural(R.plurals.notif_service_connected, peers, peers)
                    },
                )
            }
            if (relayed > 0) append(" · ").append(Strings.plural(R.plurals.notif_service_relaying, relayed, relayed))
            if (radioChats > 0) append(" · ").append(Strings.plural(R.plurals.radio_service_listening, radioChats, radioChats))
        }
        val quiet = BatteryPolicy.serviceStyle(Build.VERSION.SDK_INT, notice) == BatteryPolicy.ServiceNotice.QUIET
        val builder = NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.notif_service_title))
            .setContentText(text)
            // Aufgeklappt ganz lesbar (Name des Computers, Stand des Mesh).
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            // Ab Android 13 wegwischbar (der Dienst läuft weiter und steht unter „Aktive Apps“); ab 14 entscheidet ohnehin Android.
            .setOngoing(!quiet)
            .setShowWhen(false)
            .setSilent(true)
            // Eigene Gruppe: sonst bündelt Android diese Dauer-Benachrichtigung mit der ersten Chat-Nachricht.
            .setGroup(GROUP_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            // Nur fürs Handy: Ab Android 13 ist sie wegwischbar und ginge sonst auf die Uhr (Wear OS).
            .setLocalOnly(true)
            // Ruhig erst nach Android-üblichen 10 s – ein kurzer Weckruf zeigt dann gar nichts; sonst sofort.
            .setForegroundServiceBehavior(if (quiet) NotificationCompat.FOREGROUND_SERVICE_DEFERRED else NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setDeleteIntent(
                PendingIntent.getBroadcast(
                    context,
                    0,
                    Intent(context, eu.threedns.meshup.mesh.ServiceNotificationDismissed::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        if (quiet) {
            // Direkt zum Kanal: ein Schalter, und die Benachrichtigung ist weg (der Dienst bleibt unter „Aktive Apps“).
            val channel = PendingIntent.getActivity(
                context,
                REQUEST_SERVICE_CHANNEL,
                serviceChannelSettings(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, Strings.get(R.string.notif_service_hide), channel)
        }
        return builder.build()
    }

    /**
     * Hinweis „Akku-Optimierung ist an“ (Dauer-Dienst gewünscht, aber akku-optimiert): eigene Benachrichtigung im eigenen
     * Kanal mit „Akku-Optimierung ausschalten“ (Antippen ebenso). Eine eigene, damit die App sie nach dem Bestätigen selbst
     * entfernen kann ([cancelBatteryHint]) – die Benachrichtigung des Vordergrunddienstes ließe sich nicht zurückziehen.
     */
    fun showBatteryHint() {
        val request = PendingIntent.getActivity(
            context,
            REQUEST_SERVICE_BATTERY,
            Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_BATTERY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = Strings.get(R.string.notif_service_battery_text)
        val n = NotificationCompat.Builder(context, CHANNEL_SERVICE_BATTERY)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.notif_service_battery_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(request)
            .addAction(0, Strings.get(R.string.notif_service_battery_action), request)
            .setShowWhen(false)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            // Eigene Gruppe: nicht mit Chats oder der Dienst-Benachrichtigung gebündelt.
            .setGroup(GROUP_BATTERY_HINT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // Nur fürs Handy: nicht auf die Uhr (Wear OS) weiterreichen.
            .setLocalOnly(true)
            .build()
        post(ID_BATTERY_HINT, n)
    }

    /** Hinweis zur Akku-Optimierung entfernen – die Ausnahme ist erteilt (bzw. kein Dauer-Dienst mehr gewünscht). */
    fun cancelBatteryHint() {
        manager.cancel(ID_BATTERY_HINT)
    }

    /** Was die Dienst-Benachrichtigung zum Computer sagt. */
    private fun desktopText(n: LinkPresence.Notice): String = when (n.state) {
        LinkPresence.State.CONNECTED -> Strings.get(R.string.desktop_link_notification)
        LinkPresence.State.CONNECTING, LinkPresence.State.IDLE -> Strings.get(R.string.desktop_link_notification_connecting, n.name)
        LinkPresence.State.UNREACHABLE ->
            if (n.lastSeen > 0) {
                Strings.get(R.string.desktop_link_notification_unreachable, n.name, Format.dayTime(n.lastSeen))
            } else {
                Strings.get(R.string.desktop_link_notification_unreachable_never, n.name)
            }
    }

    /** Profilbild rund ausgeschnitten – oder Initialen auf der Farbe des Kontakts (wie in der App). */
    private fun personIcon(name: String?, colorKey: String, avatarPath: String?): IconCompat? =
        AvatarBitmaps.person(name, colorKey, avatarPath)?.let { IconCompat.createWithBitmap(it) }

    private fun loadCircle(path: String): Bitmap? = AvatarBitmaps.circle(path, 192)

    companion object {
        /** Stand der angelegten Kanäle (eu.threedns.meshup.util.StartupStamps). */
        private const val CHANNELS_STAMP = "channels"
        private const val LEGACY_CHANNEL_MESSAGES = "messages"
        const val CHANNEL_DIRECT = "messages_direct"
        const val CHANNEL_GROUPS = "messages_groups"

        /** Netze über eine Bridge (siehe [ensureNetworkChannel]). */
        const val CHANNEL_NETWORKS = "messages_networks"
        const val CHANNEL_REACTIONS = "reactions"

        /** Einladungen zu Communitys ([notifyCommunityInvite]). */
        const val CHANNEL_INVITES = "community_invites"
        const val CHANNEL_LIVE_LOCATION = "live_location"
        const val CHANNEL_CALLS = "calls_incoming"
        const val CHANNEL_ONGOING_CALL = "calls_ongoing"
        const val CHANNEL_MISSED = "calls_missed"
        const val CHANNEL_SERVICE = "service"

        /** Dienst-Benachrichtigung mit Hinweis: akku-optimiert, obwohl „Dauerhaft verbunden“ an ist. */
        const val CHANNEL_SERVICE_BATTERY = "service_battery"
        const val CHANNEL_RADIO = "radio"
        const val CHANNEL_SOS = "sos_alerts"
        const val CHANNEL_SOS_STATUS = "sos_status"

        const val ID_SERVICE = 1
        const val ID_INCOMING_CALL = 2
        const val ID_ONGOING_CALL = 3
        const val ID_LIVE_LOCATION = 4
        const val ID_MESSAGES_SUMMARY = 5

        /** Hinweis „Akku-Optimierung ist an“ ([showBatteryHint]). */
        const val ID_BATTERY_HINT = 13
        private const val ID_HIDDEN_MESSAGES = 6

        /** Gemeinsame Gruppe der Chats und Reaktionen, sobald mehr als eine offen ist. */
        const val GROUP_MESSAGES = "eu.threedns.meshup.MESSAGES"
        private const val GROUP_SERVICE = "eu.threedns.meshup.SERVICE"
        private const val GROUP_BATTERY_HINT = "eu.threedns.meshup.BATTERY_HINT"

        /** Anfrage-Codes der Knöpfe in der Dienst-Benachrichtigung (PendingIntent). */
        private const val REQUEST_SERVICE_BATTERY = 0x62617474 // „batt“
        private const val REQUEST_SERVICE_CHANNEL = 0x7363686e // „schn“

        /** Android-Einstellungen des ruhigen Dienst-Kanals (Benachrichtigung aus- bzw. wieder einschalten). */
        fun serviceChannelSettings(context: Context): Intent = Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, CHANNEL_SERVICE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Ruhige Dienst-Benachrichtigung vom Nutzer ausgeschaltet (Kanal oder alle Benachrichtigungen)? */
        fun serviceNotificationHidden(context: Context): Boolean {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return false
            if (!nm.areNotificationsEnabled()) return true
            return nm.getNotificationChannel(CHANNEL_SERVICE)?.importance == NotificationManager.IMPORTANCE_NONE
        }
        private const val GROUP_LIVE_LOCATION = "eu.threedns.meshup.LIVE_LOCATION"
        /** Vorsilbe der Gruppen verpasster Anrufe – je Anruf eine eigene ([missedCallGroup]). */
        private const val GROUP_MISSED_CALLS = "eu.threedns.meshup.MISSED_CALLS"
        private const val GROUP_HIDDEN = "eu.threedns.meshup.HIDDEN"

        /** Vorsilbe der Gruppen einzelner Benachrichtigungen außerhalb der Chats ([postAlone]). */
        private const val GROUP_ALONE = "eu.threedns.meshup.ALONE"

        /** Zusammenfassung zu einer mit [postAlone] gezeigten Benachrichtigung. */
        private fun aloneSummaryId(id: Int): Int = ("alone:$id").hashCode()

        /**
         * Funk und Notruf je in einer eigenen Gruppe (wie die Chats, siehe NotificationGroups): Ohne Gruppe bündelt
         * Android sie ab zwei Benachrichtigungen der App automatisch mit anderen – ein Notruf verschwände so in einer
         * Sammelbenachrichtigung „MeshUp“, „Anna spricht …“ unter der Dienst-Benachrichtigung. Grenze: Ab Android 16
         * fasst das System auch Gruppen ohne Zusammenfassung je Bereich zusammen, sobald zwei offen sind (im Emulator
         * gesehen: Backup und Dienst als „Aggregate_SilentSection“); verhindern ließe sich das nur mit einer
         * Zusammenfassung je Gruppe – Unterhaltungen (Chats) sind davon ausgenommen. Eingehende Notrufe, Antworten
         * von Helfern und verpasste Anrufe haben deshalb je eine eigene ([postGroupSummary]); der leise Funk und der
         * eigene laufende Notruf nicht.
         */
        const val GROUP_RADIO = "eu.threedns.meshup.RADIO"
        const val GROUP_SOS_ACTIVE = "eu.threedns.meshup.SOS_ACTIVE"
        const val GROUP_SOS_RESPONSE = "eu.threedns.meshup.SOS_RESPONSE"

        /** Jeder eingehende Notruf für sich – zwei in einer Gruppe ohne Zusammenfassung bündelt Android 16 ebenso. */
        fun sosAlertGroup(notificationId: Int) = "eu.threedns.meshup.SOS_ALERT.$notificationId"

        /**
         * Zusammenfassung der Gruppe eines eingehenden Notrufs ([notificationId] ab [ID_SOS_ALERT_BASE]): Ab Android 16
         * fasst das System sonst einen Notruf und eine weitere hörbare Benachrichtigung (etwa „… hat den Notruf
         * beendet“ eines früheren) zu „Aggregate_AlertingSection“ zusammen – eingeklappt, ohne „Gesehen“ und
         * „Ich komme“ (im Emulator gesehen). Mit nur einem Kind zeigt das System nur das Kind.
         */
        fun sosAlertSummaryId(notificationId: Int) = ID_SOS_ALERT_SUMMARY_BASE + (notificationId - ID_SOS_ALERT_BASE)

        /** Verpasster Anruf von [peerKey] (bzw. in der Gruppe): je Gegenüber eine Benachrichtigung, ein neuer ersetzt den alten. */
        fun missedCallId(peerKey: String) = ID_MISSED_BASE + (peerKey.hashCode() and 0xffff)

        /** Eigene Gruppe eines verpassten Anrufs ([notificationId] aus [missedCallId]). */
        fun missedCallGroup(notificationId: Int) = "$GROUP_MISSED_CALLS.$notificationId"

        /** Zusammenfassung dazu (siehe [postGroupSummary]). */
        fun missedCallSummaryId(notificationId: Int) = ID_MISSED_SUMMARY_BASE + (notificationId - ID_MISSED_BASE)
        private const val MAX_SUMMARY_LINES = 6
        private const val SETTLE_MS = 3000L

        /** So lange nach dem Wegwischen warten, bis die Systemoberfläche eine ganze Gruppe entfernt hat. */
        const val DISMISS_SETTLE_MS = 1000L

        /** Merkmale einer Chat- oder Reaktions-Benachrichtigung (auch nach einem Neustart erkennbar). */
        private const val EXTRA_MESSAGE_GROUP = "eu.threedns.meshup.MESSAGE_GROUP"
        private const val EXTRA_SUMMARY_LINE = "eu.threedns.meshup.SUMMARY_LINE"

        /** Gezeigte Nachrichten (IDs) – auch nach einem Neustart weiß der Notifier so, was zu löschen ist. */
        private const val EXTRA_MESSAGE_IDS = "eu.threedns.meshup.MESSAGE_IDS"

        /** Wessen Bild beim Zeigen fehlte ([NotificationAvatars]) und die gezeigte Reaktion – zum stillen Neubauen. */
        private const val EXTRA_MISSING_AVATARS = "eu.threedns.meshup.MISSING_AVATARS"
        private const val EXTRA_REACTION = "eu.threedns.meshup.REACTION"

        /** So lange nach dem Speichern eines Profilbilds warten, bis sein Pfad in der Datenbank steht. */
        private const val AVATAR_SETTLE_MS = 600L

        /** Höchstens so viele Nachrichten je Chat-Benachrichtigung. */
        private const val MAX_MESSAGES = 8

        private const val TAG = "Notifier"

        /** Funkgerät im Hintergrund: „Anna spricht …“. */
        const val ID_RADIO = 7

        /** Eigener laufender Notruf (Vordergrunddienst) und Antworten von Helfern (mit Zusammenfassung). */
        const val ID_SOS_ACTIVE = 8
        const val ID_SOS_RESPONSE = 9
        const val ID_SOS_RESPONSE_SUMMARY = 10

        /** Wiedergabe von Sprachnachrichten: Medien-Benachrichtigung von VoiceMediaSession bzw. VoicePlaybackService. */
        const val ID_VOICE_PLAYBACK = 20

        /** Bitte um den Live-Standort: „Auf dem Handy bestätigen“ (vom Computer) bzw. „nicht geteilt“ (LocationRequestShare). */
        const val ID_LOCATION_REQUEST = 21
        /** Video umwandeln bzw. große Datei vorbereiten (Vordergrunddienst, eu.threedns.meshup.files.MediaPreparation). */
        const val ID_MEDIA_PREPARATION = 11

        /** Stille Zusammenfassung dazu – sonst bündelt Android 16 sie mit der Dienst-Benachrichtigung (siehe [postGroupSummary]). */
        const val ID_MEDIA_PREPARATION_SUMMARY = 12

        /** Eingehende Notrufe: je Notruf eine eigene Benachrichtigung ab hier (bis 204_095), ihre Zusammenfassungen ab 210_000. */
        const val ID_SOS_ALERT_BASE = 200_000
        private const val ID_SOS_ALERT_SUMMARY_BASE = 210_000
        /** Verpasste Anrufe ab hier (bis 165_535), ihre Zusammenfassungen ab 300_000. */
        private const val ID_MISSED_BASE = 100_000
        private const val ID_MISSED_SUMMARY_BASE = 300_000

        private const val REQUEST_CALL_SCREEN = 10
        private const val REQUEST_CALL_ANSWER = 11
        private const val REQUEST_CALL_DECLINE = 12
        private const val REQUEST_CALL_HANGUP = 13

        const val ACTION_OPEN_CHAT = "eu.threedns.meshup.OPEN_CHAT"

        /** Reiter „Communitys“ öffnen ([notifyCommunityInvite]). */
        const val ACTION_OPEN_COMMUNITIES = "eu.threedns.meshup.OPEN_COMMUNITIES"

        /** ID der Einladung an „Annehmen“/„Ablehnen“ ([notifyCommunityInvite]). */
        const val EXTRA_INVITE = "invite"

        /** Feed ([notifyFeed]): Beitrag [EXTRA_FEED_POST] von [EXTRA_FEED_AUTHOR] öffnen – ohne Beitrag den Feed des Kontos. */
        const val ACTION_OPEN_FEED = "eu.threedns.meshup.OPEN_FEED"
        const val EXTRA_FEED_AUTHOR = "feed_author"
        const val EXTRA_FEED_POST = "feed_post"
        /** Kommentar [EXTRA_FEED_ITEM] von [EXTRA_FEED_ITEM_AUTHOR] im Beitrag: dorthin rollen. */
        const val EXTRA_FEED_ITEM = "feed_item"
        const val EXTRA_FEED_ITEM_AUTHOR = "feed_item_author"
        const val CHANNEL_FEED = "feed"
        const val FEED_FOLLOW = 0
        const val FEED_COMMENT = 1
        const val FEED_ANSWER = 2
        const val FEED_REACTION = 3
        const val FEED_MENTION = 4
        const val FEED_REQUEST = 5

        /** Jemand hat meine Folge-Anfrage von Hand angenommen (nur bei Fremden, siehe FeedRepository.receiveFollowed). */
        const val FEED_ACCEPTED = 6
        /** So lange steht „Antwort gesendet“ ([feedReplied]) noch da. */
        const val FEED_REPLIED_MS = 4_000L

        /** Status öffnen ([notifyStoryMention]): [EXTRA_STORY_AUTHOR], [EXTRA_STORY_ID]. */
        const val ACTION_OPEN_STORY = "eu.threedns.meshup.OPEN_STORY"
        const val EXTRA_STORY_AUTHOR = "story_author"
        const val EXTRA_STORY_ID = "story_id"

        /** Knöpfe eines verpassten Anrufs ([missedCallAction]): zurückrufen bzw. den Chat öffnen – samt Benachrichtigung wegnehmen. */
        const val ACTION_MISSED_CALL_BACK = "eu.threedns.meshup.MISSED_CALL_BACK"
        const val ACTION_MISSED_MESSAGE = "eu.threedns.meshup.MISSED_MESSAGE"

        /** Nicht exportierter activity-alias von MainActivity (Manifest) für diese Knöpfe – fremde Apps können ihn nicht starten. */
        const val MISSED_CALL_ALIAS = "eu.threedns.meshup.MissedCallAction"

        /** Art des verpassten Anrufs: Video bzw. Gruppenanruf. */
        const val EXTRA_VIDEO = "video"
        const val EXTRA_GROUP = "group"
        const val EXTRA_CONVERSATION = "conversation"

        /** Thread im Chat (data.Threads): Wurzel – Öffnen zeigt ihn, die Direktantwort geht hinein; dazu die Nachricht darin. */
        const val EXTRA_THREAD = "thread"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val KEY_REPLY = "reply"

        private const val BRAND_COLOR = 0xFF0078D4.toInt()

        /** ID der Benachrichtigung eines Chats bzw. der Reaktionen darin. */
        fun chatId(conversationId: String): Int = conversationId.hashCode()
        fun reactionId(conversationId: String): Int = ("r:" + conversationId).hashCode()

        /** „Ben hat abgelehnt“ (Bitte um den Live-Standort), je Chat eine. */
        fun locationAnswerId(conversationId: String): Int = ("l:" + conversationId).hashCode()
        fun storyMentionId(storyId: String): Int = ("sm:" + storyId).hashCode()

        /** Feed: je Art und Beitrag (bzw. ohne Beitrag je Konto) eine. */
        private fun feedId(kind: Int, about: String): Int = "feed:$kind:$about".hashCode()

        /** Je Einladung zu einer Community eine. */
        fun communityInviteId(inviteId: String): Int = ("ci:" + inviteId).hashCode()

        fun formatDuration(seconds: Int): String {
            val s = seconds.coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
