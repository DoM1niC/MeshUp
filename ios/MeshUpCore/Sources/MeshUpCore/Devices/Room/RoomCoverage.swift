import Foundation

/// Jede Tabelle der App und was aus ihr wird, wenn ein Konto mit Backup oder Umzug hierher kommt. Kommt in der App eine Tabelle dazu,
/// steht sie in keiner der Listen, und RoomCoverageTests schlägt an (Schema aus app/schemas): Dann ist zu entscheiden, wohin sie
/// gehört – und ob der Text vor der Übernahme (AndroidTakeoverText in der App) sie nennen muss.
enum RoomCoverage {
    /// Übernommen: Tabelle → wo.
    static let imported: [String: String] = [
        "contacts": "contacts (nur gespeicherte, blockierte, mit Chat oder in einer Broadcast-Liste; sonst bloß Mitglied einer Gruppe)",
        "conversations": "chat_settings, groups, broadcast_lists, cm_communities, net_chats",
        "group_members": "group_members, Empfänger der Broadcast-Listen, cm_admins, Mitglieder der Netz-Chats",
        "group_bans": "group_members (gesperrt), Netz-Chats",
        "group_trust": "Vertrauensdaten der Gruppen und Communitys",
        "identities": "group_pseudonyms – der Schlüssel kommt aus keys/pseudonyms.json, nicht aus der Zeile",
        "pseudonym_devices": "pseudonym_devices – nur die anderer eigener Geräte, den eigenen legt dieses Gerät neu an",
        "messages": "messages, media, attachments, net_messages",
        "receipts": "receipts (ohne Weg und envelopeId – iOS findet den Umschlag über Nachricht und Empfänger)",
        "reactions": "messages.reactions, reaction_images",
        "polls": "messages.poll",
        "poll_votes": "messages.votes",
        "files": "files; fertige Dateien entschlüsselt",
        "pins": "messages.pinned_until, cv_pins",
        "calls": "calls",
        "call_deletions": "call_deletions",
        "peer_nodes": "Nodes und Postfächer an Kontakten und ihren Geräten",
        "device_lists": "Gerätelisten (jede noch einmal geprüft)",
        "revoked_devices": "Widerrufe an den Gerätelisten",
        "push_endpoints": "Push-Adressen der Geräte von Kontakten",
        "own_clocks": "own_clocks",
        "own_pending": "own_pending",
        "own_relays": "own_relays, soweit ihr Umschlag mitkommt",
        "envelopes": "envelopes – nur eigene, noch gültige, Byte für Byte",
        "tombstones": "tombstones, noch gültige",
        "stickers": "my_stickers",
        "sticker_packs": "Sticker-Pakete",
        "sticker_pack_items": "Sticker-Pakete",
        "chat_lists": "Chatlisten (ohne gelöschte)",
        "chat_list_members": "Chatlisten",
        "chat_wallpapers": "Hintergründe der Oberfläche (WallpaperHandover)",
        "scheduled_messages": "scheduled samt Dateien",
        "feed_posts": "fd_posts",
        "feed_likes": "fd_likes",
        "feed_people": "fd_people",
        "feed_votes": "fd_votes",
        "feed_scheduled": "fd_scheduled samt Dateien",
        "stories": "stories, net_stories – laufende; Fotostatus nur mit ihrem Foto",
        "story_views": "story_views",
        "story_net_links": "net_story_sends",
        "sos_alerts": "sos – ein eigener laufender endet, empfangene gelten als gesehen",
        "sos_responses": "sos",
        "bridges": "net_bridges (nur gekoppelte), dazu der Kontakt der Bridge",
        "net_logins": "net_logins",
        "ext_contacts": "net_ghosts samt Bild",
        "net_read_marks": "net_read_marks",
        "community_groups": "cm_groups",
        "community_invites": "cm_invites, net_space_invites",
    ]

    /// Auf iOS gegenstandslos: Tabelle → warum.
    static let notApplicable: [String: String] = [
        "devices": "steht schon in device_lists",
        "device_list_shares": "wer die eigene Liste hat – nach der Übernahme stellt dieses Gerät eine neue aus und verteilt sie",
        "receipt_envelopes": "iOS findet zu einer Bestätigung über Nachricht und Empfänger, nicht über den Umschlag",
    ]

    /// Bewusst weggelassen: Tabelle → warum. Zurzeit keine – Einzelheiten je Spalte in [leftOut].
    static let skipped: [String: String] = [:]

    /// Was innerhalb übernommener Tabellen bleibt (Tabelle.Spalte → warum).
    static let leftOut: [String: String] = [
        "conversations.draftMentions": "Entwürfe haben hier keine Erwähnungen; der Text kommt mit",
        "conversations.netSendLevel": "iOS urteilt nach Rolle und readOnly",
        "conversations.netOwnLevel": "iOS urteilt nach Rolle und readOnly",
        "ext_contacts.business": "iOS zeigt keine Unternehmensnamen",
        "ext_contacts.linkedContactKey": "nutzt die App selbst noch nicht",
        "messages.liveDevice": "welches eigene Gerät einen Live-Standort teilt – eigene enden mit der Übernahme",
        "messages.netViewOnceElsewhere": "iOS hat dafür keine eigene Darstellung; der Satz („nur am Handy zu öffnen“) steht als Text da",
        "envelopes (own = 0)": "Fremdes, das das alte Handy nur weiterträgt – dafür ist es weiter da bzw. andere",
    ]
}
