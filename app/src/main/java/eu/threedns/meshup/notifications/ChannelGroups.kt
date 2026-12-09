package eu.threedns.meshup.notifications

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.VoiceMediaSession
import eu.threedns.meshup.backup.BackupNotifications
import eu.threedns.meshup.devices.DeviceSyncNotifications
import eu.threedns.meshup.files.PreparationNotifications
import eu.threedns.meshup.share.ShareNotifications
import eu.threedns.meshup.update.UpdateNotifications
import eu.threedns.meshup.util.Strings

/**
 * Benachrichtigungs-Kanäle nach Bereich: Nachrichten, Anrufe, Notfall und Standort, Hintergrund. Dieselbe Gliederung zeigen
 * die Einstellungen der App (Benachrichtigungen) und – als Kanalgruppen – die von Android. Jeder Kanal wird über [create]
 * angelegt; schon vorhandene Kanäle ohne Gruppe bekommen sie dabei nachträglich (Android erlaubt das, solange noch keine
 * gesetzt ist; Ton, Wichtigkeit und alles, was der Nutzer eingestellt hat, bleiben).
 */
object ChannelGroups {
    enum class Group(val id: String, val title: Int) {
        MESSAGES("group_messages", R.string.notif_group_messages),
        CALLS("group_calls", R.string.notif_group_calls),
        SAFETY("group_safety", R.string.notif_group_safety),
        BACKGROUND("group_background", R.string.notif_group_background),
    }

    /** Kanäle je Bereich in der Reihenfolge der Einstellungen. */
    val channels: Map<Group, List<String>> = linkedMapOf(
        Group.MESSAGES to listOf(Notifier.CHANNEL_DIRECT, Notifier.CHANNEL_GROUPS, Notifier.CHANNEL_NETWORKS, Notifier.CHANNEL_REACTIONS, Notifier.CHANNEL_INVITES, Notifier.CHANNEL_FEED),
        Group.CALLS to listOf(Notifier.CHANNEL_CALLS, Notifier.CHANNEL_MISSED, Notifier.CHANNEL_ONGOING_CALL),
        Group.SAFETY to listOf(Notifier.CHANNEL_SOS, Notifier.CHANNEL_SOS_STATUS, Notifier.CHANNEL_LIVE_LOCATION, Notifier.CHANNEL_RADIO),
        Group.BACKGROUND to listOf(
            Notifier.CHANNEL_SERVICE,
            Notifier.CHANNEL_SERVICE_BATTERY,
            ShareNotifications.CHANNEL,
            PreparationNotifications.CHANNEL,
            VoiceMediaSession.CHANNEL_ID,
            DeviceSyncNotifications.CHANNEL,
            BackupNotifications.CHANNEL,
            UpdateNotifications.CHANNEL,
        ),
    )

    fun groupOf(channel: String): Group = channels.entries.firstOrNull { channel in it.value }?.key ?: Group.BACKGROUND

    /** Legt die Gruppen an (Namen in der App-Sprache) und die Kanäle in ihrer Gruppe. */
    fun create(nm: NotificationManager, list: List<NotificationChannel>) {
        nm.createNotificationChannelGroups(Group.entries.map { NotificationChannelGroup(it.id, Strings.get(it.title)) })
        for (c in list) if (c.group == null) c.group = groupOf(c.id).id
        nm.createNotificationChannels(list)
    }

    fun create(nm: NotificationManager, channel: NotificationChannel) = create(nm, listOf(channel))
}
