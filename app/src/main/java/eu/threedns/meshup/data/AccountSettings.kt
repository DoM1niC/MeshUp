package eu.threedns.meshup.data

import kotlinx.serialization.Serializable

/**
 * Was ein neues Gerät beim Koppeln an Einstellungen bekommt (Mehrgeräte, Design „Wird abgeglichen“): das Profil und die
 * Konto-Einstellungen. Je Gerät bleiben Transporte und Weiterleiten, Hintergrundbetrieb und Push, Benachrichtigungston,
 * Design und Hintergrund, Medienqualität, App-Sperre, Backup-Ordner, verknüpfte Computer und Entwürfe – sie stehen hier
 * bewusst nicht drin. Als JSON in der Kopplungsdatei (devices.PairingArchive); unbekannte Felder überliest die
 * Gegenseite, fehlende haben die Standardwerte der App.
 */
@Serializable
data class AccountSettings(
    val name: String = "",
    val about: String = "",
    /** Pfade im App-Ordner des Hauptgeräts – das neue Gerät rechnet sie auf seinen um. */
    val avatarPath: String? = null,
    val avatarHash: String? = null,
    val bannerPath: String? = null,
    val bannerHash: String? = null,
    val profileVersion: Long = 0,
    val readReceipts: Boolean = true,
    val typingIndicators: Boolean = true,
    val profilePhotoVisibility: Int = Visibility.EVERYONE,
    val aboutVisibility: Int = Visibility.EVERYONE,
    val lastSeenVisibility: Int = Visibility.EVERYONE,
    val onlineVisibility: Int = OnlineVisibility.EVERYONE,
    val groupsAddPolicy: Int = Visibility.EVERYONE,
    val silenceUnknownCallers: Boolean = false,
    val defaultDisappearingMs: Long = 0,
    val linkPreviews: Boolean = true,
    val mapPreviews: Boolean = true,
    val storyPrivacy: Int = StoryPrivacy.CONTACTS,
    val storyExcept: Set<String> = emptySet(),
    val storyOnly: Set<String> = emptySet(),
    val storyAllowSave: Boolean = true,
    val storyMuted: Set<String> = emptySet(),
    /**
     * Push-Adresse des Hauptgeräts, wie Kontakte sie kennen. Das Zweitgerät nennt sie in seinen Profilen weiter, damit
     * Kontakte das Hauptgerät wecken (siehe AppSettings.primaryPushEndpoint).
     */
    val pushEndpoint: String? = null,
    /**
     * Filter-Chips der Chatliste (devices.ChatFilterOrder): Reihenfolge der eingebauten und Netze („@net:whatsapp“) und
     * ausgeblendete – ältere Geräte lassen die Netze beim Einlesen weg.
     */
    val chatFilterPositions: Map<String, Long> = emptyMap(),
    val chatFiltersHidden: Set<String> = emptySet(),
    /** Eigene Abwesenheit (data.OwnAway als Text); leer = nie eine eingetragen. */
    val away: String = "",
)
