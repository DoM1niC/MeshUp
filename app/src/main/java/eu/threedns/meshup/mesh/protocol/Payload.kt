@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh.protocol

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/** Inhalt eines Umschlags — nur für den Empfänger lesbar. */
@Serializable
sealed class Payload {

    @Serializable
    @SerialName("msg")
    data class Message(
        val id: String,
        val sentAt: Long,
        val groupId: String? = null,
        val text: String? = null,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
        val imageWidth: Int = 0,
        val imageHeight: Int = 0,
        val replyTo: String? = null,
        /** Sprachnachricht (Opus in Ogg). */
        @ByteString @Serializable(with = MediaBytesSerializer::class) val audio: ByteArray? = null,
        val audioDurationMs: Int = 0,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val waveform: ByteArray? = null,
        /** Große Datei: nur das Manifest, die Blöcke kommen P2P. */
        val file: FileOffer? = null,
        val forwarded: Boolean = false,
        /** Linkvorschau, vom Absender erzeugt. */
        val link: LinkPreviewInfo? = null,
        val location: LocationInfo? = null,
        /** Selbstlöschend: Lebensdauer beim Empfänger in ms, 0 = bleibt. */
        val expiresInMs: Long = 0,
        /** Umfrage; die Frage steht in [text]. Ältere Versionen zeigen nur die Frage. */
        val poll: PollInfo? = null,
        /** Antwort auf einen Status des Empfängers. */
        val storyId: String? = null,
        /** Teil eines Albums (mehrere Fotos/Videos auf einmal). */
        val album: AlbumInfo? = null,
        /**
         * „Einmal ansehen“: Foto, Video oder Sprachnachricht stecken hier statt in [image], [file]
         * bzw. [audio]. Ältere Versionen kennen das Feld nicht und zeigen nur den Hinweis aus [text] –
         * das Medium selbst bekommen sie nie zu sehen (sonst bliebe es bei ihnen dauerhaft).
         */
        val viewOnce: ViewOnceMedia? = null,
        /**
         * Sprachnachricht ist die Aufnahme eines Funkspruchs (Funkgerät, siehe [RadioSignal]); ihre ID
         * stand schon im TALK. Ältere Versionen zeigen sie als normale Sprachnachricht.
         */
        val radio: Boolean = false,
        /**
         * Bitte um den Live-Standort des Empfängers (nur Einzelchats). [text] ist der Hinweis für ältere Versionen:
         * Sie überlesen das Feld und zeigen eine gewöhnliche Textnachricht.
         */
        val locationRequest: LocationRequestInfo? = null,
        /**
         * Geteilte Kontakte als vCard (eine oder mehrere, siehe cards.VCard). [text] trägt dann eine lesbare Fassung
         * (Name, Nummern …) – ältere Versionen überlesen das Feld und zeigen nur sie, neuere eine Visitenkarte.
         */
        val vcard: String? = null,
        /** Geteilter Termin als iCalendar mit genau einem VEVENT (siehe cards.ICal); [text] wie bei [vcard]. */
        val ics: String? = null,
        /**
         * Erwähnungen „@Name“ in [text] (Gruppen, siehe [Mention]). Der Name steht immer im Klartext im Text – ältere
         * Versionen überlesen das Feld und zeigen ihn lesbar. Leer = keine, wird dann nicht kodiert (dieselben Bytes wie
         * bisher).
         */
        val mentions: List<Mention> = emptyList(),
        /**
         * Geteilter Status (siehe data.SharedStories): nur seine ID – kein Name, kein Schlüssel, kein Bild. Jeder Empfänger
         * zeigt ihn nur, wenn er ihn selbst vom Verfasser bekommen hat, ihn also sehen darf; sonst „nicht verfügbar“. [text]
         * ist der Hinweis für ältere Versionen, ohne etwas vom Status.
         */
        val sharedStory: String? = null,
        /**
         * Sticker (siehe [StickerInfo], data.Stickers): Das Medium steckt wie ein Foto in [image] (WebP 512×512 mit
         * Transparenz, statisch höchstens 100 KiB) bzw. – zu groß für den Umschlag (animiert bis 500 KiB) oder Lottie aus
         * einem Netz – als Datei-Angebot in [file]. Ältere Versionen überlesen das Feld und zeigen ein Foto bzw. eine Datei.
         */
        val sticker: StickerInfo? = null,
        /**
         * Thread (wie Matrix m.thread): ID der Wurzel-Nachricht, siehe docs/funktionen.md („Threads“) und data.Threads. Immer
         * die Wurzel, nie eine Zwischen-Nachricht; die Wurzel selbst trägt kein Thread-Feld. Ältere Versionen überlesen das Feld
         * und zeigen die Nachricht über [replyTo] als gewöhnliche Antwort in der Haupt-Timeline.
         */
        val thread: String? = null,
        /** true = [replyTo] ist nur der Rückfall für Geräte ohne Threads (Matrix is_falling_back) – kein Zitat zeigen. */
        val replyFallback: Boolean = false,
        /**
         * Geteiltes Sticker-Paket (siehe [StickerPackShare], data.StickerPacks): der Empfänger sieht eine Karte mit Vorschau und
         * „Hinzufügen“. [text] ist der Hinweis für ältere Versionen („Sticker-Paket „Name“ …“) – sie überlesen das Feld und zeigen
         * nur ihn; das Paket selbst steckt nie in [image] bzw. [file].
         */
        val stickerPack: StickerPackShare? = null,
        /**
         * Eigene Emoji eines Netzes in [text] (Steam-Emoticons, Discord-/Matrix-Emoji, siehe [CustomEmoji], data.CustomEmojis): Der
         * Kurzname („:steamhappy:“) steht immer im Text – ältere Versionen überlesen das Feld und zeigen ihn. Nur vom Gateway (aus
         * Netz-Chats); die App schickt es nie. Leer = keine, wird dann nicht kodiert (dieselben Bytes wie bisher).
         */
        val emojis: List<CustomEmoji> = emptyList(),
        /**
         * Einladung in eine MeshUp-Community (docs/communities-meshup.md „Einladungen“, data.CommunityInvites): Der Empfänger
         * sieht sie als Anfrage im Reiter „Communitys“ statt als Nachricht. [text] ist der Hinweis für ältere Versionen samt
         * Community-Link – sie überlesen das Feld und zeigen eine gewöhnliche Textnachricht (wer Communitys kennt, kann den Link
         * öffnen). Nur in Einzelchats zwischen Hauptidentitäten.
         */
        val communityInvite: CommunityInvitation? = null,
        /**
         * Einladung in eine Gruppe bzw. Community eines Netzes (Bridge-Link 1.28, groupinvite.v1, networks.NetGroupInvites): Die App
         * zeigt eine Karte mit „Beitreten“ (net-cmd join_invite). [text] ist der Hinweis der Bridge für ältere Versionen – sie
         * überlesen das Feld. Nur vom Gateway (aus Netz-Chats); die App schickt es nie.
         */
        val groupInvite: GroupInviteInfo? = null,
        /**
         * Ankündigungsgruppe (docs/plan-sender-keys.md Etappe 2, data.Tallies): Der Verfasser (Admin) sammelt Reaktionen und Stimmen
         * zu dieser Nachricht und verteilt den Stand ([Tally]) – Mitglieder schicken sie dann nur an die Admins. false = wie bisher
         * an alle; ältere Versionen überlesen das Feld.
         */
        val tally: Boolean = false,
    ) : Payload()

    /** Lesebestätigung. Zustellbestätigungen laufen über die Umschlag-Quittung (DONE). */
    @Serializable
    @SerialName("read")
    data class ReadReceipt(val ids: List<String>, val at: Long) : Payload()

    @Serializable
    @SerialName("profile")
    data class Profile(
        val name: String,
        val about: String = "",
        @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val banner: ByteArray? = null,
        val version: Long,
        /** Absender hat uns gerade als Kontakt hinzugefügt (QR, NFC, Einladung). */
        val intro: Boolean = false,
        /** UnifiedPush-Adresse, über die man den Absender wecken kann (null = keine). */
        val pushEndpoint: String? = null,
        /** Mit [intro]: gefunden über unsere Telefonnummer/E-Mail im Adressbuch des Absenders (Verzeichnis). */
        val viaDirectory: Boolean = false,
        /**
         * Mesh-Nodes des Absenders („host:port“, höchstens [eu.threedns.meshup.mesh.NodeHints.MAX]): Wer keinen davon nutzt,
         * erreicht ihn als Gast darüber. Leer = er nutzt keine (Mesh-Nodes aus); null = ältere Version, die nichts dazu sagt.
         */
        val nodes: List<String>? = null,
        /**
         * Mit [intro]: Kontaktanfrage aus dieser Gruppe heraus (ID der MeshUp-Gruppe, siehe data.ContactRequests) – nie aus einer
         * Gruppe, in der der Absender als Pseudonym auftritt. Der Empfänger nennt die Gruppe nur, wenn er sie selbst kennt und der
         * Absender dort Mitglied ist, mit ihrem Namen aus der eigenen Datenbank. null = keine; ältere Versionen überlesen es.
         */
        val viaGroup: String? = null,
        /**
         * Postfächer des sendenden Geräts auf seinen Mesh-Nodes – mit Ablage-Token nur für den Empfänger dieses Profils
         * (mesh.Mailbox). Leer = keins (mehr); null = ältere Version, die nichts dazu sagt. Ältere Versionen überlesen es.
         */
        val mailboxes: List<MailboxHint>? = null,
        /** Abwesenheit des Absenders (data.Away); null = nie eine eingetragen bzw. ältere Version. Ältere Versionen überlesen es. */
        val away: AwayInfo? = null,
    ) : Payload()

    /**
     * Abwesenheit eingetragen, geändert oder beendet (data.Away): kleiner Hinweis an Kontakte wie [Nodes] – ohne Weckruf, er geht
     * mit der nächsten Verbindung bzw. über das Postfach mit. Neue Kontakte erfahren sie aus dem Profil ([Profile.away]).
     * Ältere Versionen verwerfen den unbekannten Inhalt still.
     */
    @Serializable
    @SerialName("away")
    data class Away(val info: AwayInfo) : Payload()

    /**
     * Eigene Mesh-Nodes haben sich geändert (oder die Kontakte kennen sie noch nicht): kleiner Hinweis an Kontakte, ohne Profilbild
     * und ohne Weckruf – er geht mit der nächsten Verbindung mit. [version] = wann (neuere ersetzen ältere). Ältere Versionen
     * verwerfen den unbekannten Inhalt still. [mailboxes] wie [Profile.mailboxes] (auch, wenn sich nur das Postfach ändert).
     */
    @Serializable
    @SerialName("nodes")
    data class Nodes(val nodes: List<String>, val version: Long, val mailboxes: List<MailboxHint>? = null) : Payload()

    /**
     * „Zuletzt online“ ([at], ms) für Kontakte, die gerade nicht verbunden sind (data.SeenNotes): beim Schließen der App an die
     * gespeicherten Kontakte und Gegenüber der letzten Einzelchats, die es sehen dürfen – nur über ihr Postfach am Mesh-Node, ohne Weckruf, und dort ersetzt
     * ein neuerer den älteren (Platz „seen“). 0 = nicht mehr sichtbar. Direkt verbunden gilt weiter PresenceSignal. Ältere
     * Versionen verwerfen den unbekannten Inhalt still.
     */
    @Serializable
    @SerialName("seen")
    data class LastSeen(val at: Long) : Payload()

    /**
     * Bridge → Gerät: mehrere Net*-Payloads in einem Umschlag (Schnappschuss mit Chats und Kontakten eines Netzes – sonst je
     * einer, tausende Umschläge). [items] = je Payload 4 Byte Länge (big-endian) und ihre CBOR-Bytes; das Gerät verarbeitet
     * sie der Reihe nach wie einzeln gekommene. Nur an Geräte mit [Hello.FEATURE_NET_BATCH].
     */
    @Serializable
    @SerialName("net-batch")
    data class NetBatch(@ByteString val items: ByteArray) : Payload() {
        companion object {
            fun pack(payloads: List<ByteArray>): ByteArray {
                val out = java.io.ByteArrayOutputStream()
                for (p in payloads) {
                    out.write(java.nio.ByteBuffer.allocate(4).putInt(p.size).array())
                    out.write(p)
                }
                return out.toByteArray()
            }

            /** Die einzelnen Payloads; Abgeschnittenes am Ende fällt weg. */
            fun unpack(items: ByteArray): List<ByteArray> {
                val list = mutableListOf<ByteArray>()
                var i = 0
                while (i + 4 <= items.size) {
                    val n = java.nio.ByteBuffer.wrap(items, i, 4).int
                    if (n < 0 || i + 4 + n > items.size) break
                    list += items.copyOfRange(i + 4, i + 4 + n)
                    i += 4 + n
                }
                return list
            }
        }
    }

    /**
     * Vollständiger Gruppenstand; nur Admins dürfen ihn ändern. In Gruppen mit signierter ID ([GroupStateCodec.isSignedId])
     * gilt er nur mit gültiger Signatur eines Admins ([auth], geprüft in groups.GroupAuth).
     */
    @Serializable
    @SerialName("group")
    data class GroupUpdate(
        val groupId: String,
        val name: String,
        val members: List<GroupMember>,
        val admins: List<ByteArray>,
        val version: Long,
        /** Schlüssel der anonymen (pseudonymen) Mitglieder. */
        val anonymous: List<ByteArray> = emptyList(),
        /** Gesperrte Schlüssel — gilt für alle Admins. */
        val banned: List<GroupMember> = emptyList(),
        /** Einladungsgeheimnis; geht nur an Admins. */
        val invite: ByteArray? = null,
        /** Gruppenbild und -banner: Hash immer (null = keins), Bild nur bei Änderung und für neue Mitglieder. */
        val avatarHash: ByteArray? = null,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
        val bannerHash: ByteArray? = null,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val banner: ByteArray? = null,
        /**
         * Wer Nachrichten anpinnen darf: true = nur Admins, false = alle Mitglieder. null = der Admin
         * hat eine ältere Version, die die Einstellung nicht kennt – dann bleibt sie, wie sie ist.
         */
        val pinAdminsOnly: Boolean? = null,
        /**
         * Signatur des Admins, der den Stand gesetzt hat, samt Nachweis, dass er Admin ist ([GroupAuthInfo]) – nur in Gruppen
         * mit signierter ID. Ältere Versionen überlesen das Feld; ohne es bleibt der Stand bei ihnen gültig wie bisher.
         */
        val auth: GroupAuthInfo? = null,
        // ---- Format 2 (docs/communities-meshup.md, [GroupStateCodec.body2]): signiert mit [GroupAuthInfo.sig2]. Ältere Versionen
        // überlesen die Felder; ihre eigenen Stände tragen sie nicht ([announce] null) – dann bleibt hier alles, wie es ist.
        /** Beschreibung der Gruppe (höchstens [GroupStateCodec.MAX_DESCRIPTION] Zeichen); null = keine. */
        val description: String? = null,
        /**
         * Nur Admins dürfen senden. Neue Versionen schicken es immer (true/false); null = Stand einer älteren Version: Dann
         * bleiben [description], [announce] und [communityId] beim Empfänger, wie sie sind.
         */
        val announce: Boolean? = null,
        /** Community, zu der die Gruppe gehört ([CommunityUpdate.communityId]); null = keine. */
        val communityId: String? = null,
        /**
         * Nicht Teil der Signatur der Gruppe: der Community-Stand (selbst signiert), beigelegt für neue Mitglieder – so kennen
         * sie die Community, bevor ihr eigener Stand kommt (groups.CommunityRules, Einführung über eine Gruppe).
         */
        val community: CommunityUpdate? = null,
        // ---- Format 3 ([GroupStateCodec.body3]): signiert mit [GroupAuthInfo.sig3]; ältere Versionen überlesen es.
        /**
         * Gruppenanrufe erlaubt (true) bzw. aus (false – niemand startet in der Gruppe einen Gruppenanruf; Standard in
         * Ankündigungsgruppen). Neue Versionen schicken es immer; null = Stand einer älteren Version: Dann bleibt es beim
         * Empfänger, wie es ist.
         */
        val calls: Boolean? = null,
        // ---- Format 4 ([GroupStateCodec.body4]): signiert mit [GroupAuthInfo.sig4]; ältere Versionen überlesen es.
        /**
         * Moderatoren der Gruppe (docs/gruppen-moderatoren.md): Mitglieder, die normale Mitglieder entfernen, sperren, entsperren
         * und hinzufügen, fremde Nachrichten für alle löschen und in „Nur Admins senden“ schreiben dürfen – mit eigenen,
         * signierten Moderations-Aktionen ([GroupModeration]), nie mit einem eigenen Gruppenstand. Keine Admins. Neue Versionen
         * schicken die Liste immer (auch leer); null = Stand einer älteren Version: Dann bleibt sie beim Empfänger, wie sie ist.
         */
        val moderators: List<ByteArray>? = null,
    ) : Payload()

    /**
     * Moderations-Aktion in einer Gruppe mit signierter ID (docs/gruppen-moderatoren.md, [GroupStateCodec.moderationMessage],
     * groups.GroupModRules): Moderator [by] (selbst bzw. mit Gerät [signer] samt Geräteliste in [lists]) entfernt Mitglieder
     * ([remove]), sperrt ([ban] – entfernt dabei) bzw. entsperrt ([unban]) und nimmt Mitglieder auf ([add]). Nur normale
     * Mitglieder – nie Admins oder Moderatoren; nichts sonst am Stand. Empfänger, die die Gruppe kennen, prüfen gegen ihren
     * zuletzt angenommenen Stand und übernehmen nur Mitglieder und Sperren mit Version [version]; [base] = Version des
     * Admin-Stands, auf dem die Aktion aufsetzt.
     *
     * Neue Mitglieder kennen die Gruppe noch nicht: Sie bekommen [state] beigelegt – den zuletzt angenommenen, von einem Admin
     * signierten Stand (mit Kette bis zum Gründer, ohne Einladungsgeheimnis; Bilder nur für sie), der [by] als Moderator nennt.
     * Admin-Geräte, die eine Aktion übernehmen, setzen danach einen neuen signierten Stand mit dem Ergebnis – so holen auch
     * ältere Versionen auf, die den Typ nicht kennen und ihn still verwerfen.
     */
    @Serializable
    @SerialName("groupmod")
    data class GroupModeration(
        val groupId: String,
        val base: Long,
        val version: Long,
        val remove: List<ByteArray> = emptyList(),
        val ban: List<GroupMember> = emptyList(),
        val unban: List<ByteArray> = emptyList(),
        val add: List<GroupMember> = emptyList(),
        /** Wer von [add] anonym (mit Pseudonym, über den Einladungslink) beitritt – wie [GroupUpdate.anonymous]. */
        val anonymous: List<ByteArray> = emptyList(),
        @ByteString val by: ByteArray,
        @ByteString val signer: ByteArray? = null,
        @ByteString val sig: ByteArray,
        val lists: List<SignedDeviceList> = emptyList(),
        val state: GroupUpdate? = null,
        /** Nur für Moderatoren unter den Empfängern: Einladungsgeheimnis (wie [GroupUpdate.invite] für Admins). */
        @ByteString val invite: ByteArray? = null,
    ) : Payload()

    /**
     * Stand einer MeshUp-Community (docs/communities-meshup.md): signiert wie ein Gruppenstand ([CommunityCodec], groups.GroupAuth),
     * an alle Mitglieder ihrer Ankündigungsgruppe [announcement]. [groups] = verknüpfte Gruppen ohne die Ankündigungsgruppe – so
     * sehen Mitglieder auch Gruppen, in denen sie nicht sind, und wissen, an welche Admins eine Beitrittsanfrage geht. Bild wie
     * bei Gruppen: Hash immer, Bytes nur bei Änderung und für neue Mitglieder. Ältere Versionen kennen den Typ nicht und verwerfen
     * ihn still.
     *
     * Format 2 (seit DB 55, [CommunityCodec.stateMessage2], zweite Signatur [GroupAuthInfo.sig2]): [dissolved] – ein Admin hat die
     * Community aufgelöst (endgültig: danach nimmt kein Gerät mehr einen Stand an; die Ankündigungsgruppe endet, die Gruppen
     * bleiben als gewöhnliche Gruppen) – und je Gruppe [CommunityGroupInfo.avatarHash] (Vorschaubild für Mitglieder, die nicht in
     * der Gruppe sind). Versionen davor prüfen nur [GroupAuthInfo.sig] über Format 1 und überlesen beides.
     */
    @Serializable
    @SerialName("community")
    data class CommunityUpdate(
        val communityId: String,
        val name: String,
        val version: Long,
        /** Admins der Community (Schlüssel und Name, ohne Nodes). */
        val admins: List<GroupMember>,
        /** ID der Ankündigungsgruppe (eine Gruppe mit signierter ID und [GroupUpdate.announce]). */
        val announcement: String,
        val groups: List<CommunityGroupInfo> = emptyList(),
        val description: String? = null,
        val avatarHash: ByteArray? = null,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
        val auth: GroupAuthInfo? = null,
        /** Format 2: aufgelöst (docs/communities-meshup.md „Löschen“) – ohne Gruppen, endgültig. */
        val dissolved: Boolean = false,
    ) : Payload()

    /**
     * Bitte um Aufnahme über einen Einladungslink — geht an einen Admin. Über eine Community (docs/communities-meshup.md):
     * [community] = deren ID, [secret] leer und [proof] = signierter Stand einer Gruppe der Community, der den Anfragenden nennt
     * (Ankündigungsgruppe bzw. eine verknüpfte Gruppe, ohne Bilder und Geheimnis). Ältere Admins überlesen beides und lehnen
     * das leere Geheimnis ab.
     */
    @Serializable
    @SerialName("join")
    data class JoinRequest(
        val groupId: String,
        val secret: ByteArray,
        val name: String,
        val anonymous: Boolean,
        val community: String? = null,
        val proof: GroupUpdate? = null,
        /**
         * Angenommene Einladung in eine MeshUp-Community ([CommunityInvitation.id]): Der Einladende nimmt auch dann auf, wenn das
         * Geheimnis inzwischen nicht mehr gilt („Link zurücksetzen“), solange die Einladung bei ihm offen ist. Ältere überlesen es.
         */
        val invite: String? = null,
        /**
         * Rückfrage nach einer Aufnahme durch einen Moderator (docs/gruppen-moderatoren.md, groups.GroupModRules.confirm):
         * [via] = dieser Moderator, [secret] leer, ohne [community]. Der Neue kennt die Gruppe nur aus dem Stand, den der
         * Moderator beilegte – der kann alt sein. Ein Admin antwortet mit dem geltenden Stand (der Neue ist bei ihm Mitglied),
         * mit [JoinRejected.NOT_CONFIRMED] (der Aufnehmende ist bei ihm kein Moderator) oder gar nicht (die Aktion kam bei ihm
         * noch nicht an). Ältere überlesen das Feld und lehnen das leere Geheimnis ab – das überliest der Neue.
         */
        @ByteString val via: ByteArray? = null,
    ) : Payload()

    /** Antwort des Admins auf eine abgelehnte Beitrittsanfrage. */
    @Serializable
    @SerialName("join-rejected")
    data class JoinRejected(val groupId: String, val reason: Int) : Payload() {
        companion object {
            const val INVALID_LINK = 1
            const val BANNED = 2

            /** Ankündigungsgruppe einer Community voll (groups.CommunityRules.MAX_MEMBERS). Ältere zeigen „ungültiger Link“. */
            const val FULL = 3

            /** Über die Community: nicht nachweisbar Mitglied (bzw. die Community ist dem Admin unbekannt). */
            const val NOT_IN_COMMUNITY = 4

            /**
             * Auf eine Rückfrage ([JoinRequest.via]): Die Aufnahme durch diesen Moderator gilt beim Admin nicht (er ist dort
             * kein Moderator, bzw. der Anfragende ist gesperrt). Ältere erwarten die Antwort nicht und überlesen sie.
             */
            const val NOT_CONFIRMED = 5
        }
    }

    /**
     * Antwort auf eine Einladung in eine MeshUp-Community ([Message.communityInvite], data.CommunityInvites): [id] = die
     * Einladung, [answer] = [DECLINED] (vom Eingeladenen an den Einladenden), [REVOKED] (vom Einladenden an den Eingeladenen)
     * bzw. – nur an die eigenen Geräte im Abgleich – auch [ACCEPTED]. Angenommen wird eine Einladung mit der
     * Beitrittsanfrage ([JoinRequest.invite]), nicht hiermit. Ältere Versionen kennen den Typ nicht und verwerfen ihn still.
     */
    @Serializable
    @SerialName("community-invite-answer")
    data class CommunityInviteAnswer(val id: String, val communityId: String, val answer: Int, val at: Long) : Payload() {
        companion object {
            const val ACCEPTED = 1
            const val DECLINED = 2
            const val REVOKED = 3
        }
    }

    @Serializable
    @SerialName("leave")
    data class GroupLeave(val groupId: String, val at: Long) : Payload()

    /** „Für alle löschen" — gilt nur für Nachrichten desselben Absenders. */
    @Serializable
    @SerialName("delete")
    data class Delete(val ids: List<String>) : Payload()

    /**
     * Eigene Nachricht nachträglich geändert („Bearbeitet“). [editedAt] in der Uhr des Absenders. [mentions] wie bei
     * [Message.mentions], bezogen auf den neuen [text]; die bisherigen gelten nicht mehr. [emojis] ebenso wie
     * [Message.emojis] (nur vom Gateway): Eine Bearbeitung ersetzt die eigenen Emoji der Nachricht, leer = keine mehr.
     *
     * Neues Medium (nur vom Gateway, Netz-Chats; Bridge-Link 1.22, editmedia.v1): [image] mit Maßen bzw. [file] ersetzen das
     * Foto, Video bzw. die Datei der Nachricht – so reicht WhatsApp die HD-Fassung nach, so wird ein Platzhalter zur später
     * entschlüsselten Nachricht. [hideEdited]: nicht „bearbeitet“ zeigen (das Netz reicht nur etwas nach). Ältere Versionen
     * überlesen die Felder.
     *
     * [caption] (nur ans Gateway, Netz-Chats; Bridge-Link 1.32): Der neue Text ist die Bildunterschrift eines Mediums. Kennt die
     * Bridge das Medium nicht mehr, lehnt sie damit ab, statt es durch den Text zu ersetzen.
     */
    @Serializable
    @SerialName("edit")
    data class Edit(
        val id: String,
        val text: String,
        val editedAt: Long,
        val mentions: List<Mention> = emptyList(),
        val emojis: List<CustomEmoji> = emptyList(),
        @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
        val imageWidth: Int = 0,
        val imageHeight: Int = 0,
        val file: FileOffer? = null,
        val hideEdited: Boolean = false,
        val caption: Boolean = false,
    ) : Payload() {
        /** Bringt die Bearbeitung ein neues Medium mit? */
        val hasMedia: Boolean get() = image != null || file != null
    }

    /**
     * Linkvorschau, die erst nach dem Senden fertig wurde, für die eigene Textnachricht [id] – gilt nur,
     * solange sie noch keine hat. Ältere Versionen kennen das nicht und lassen es einfach liegen.
     */
    @Serializable
    @SerialName("link")
    data class AddLinkPreview(val id: String, val link: LinkPreviewInfo) : Payload()

    /**
     * Neue Position zu einem Live-Standort [messageId] desselben Absenders.
     * [liveUntil] ≤ [at] heißt: Freigabe beendet.
     */
    @Serializable
    @SerialName("loc")
    data class LocationUpdate(
        val messageId: String,
        val lat: Double,
        val lon: Double,
        val accuracy: Float = 0f,
        val at: Long,
        val liveUntil: Long,
    ) : Payload()

    /**
     * Reaktion auf eine Nachricht; leeres [emoji] = zurückgenommen. [at] ordnet Änderungen. [emojiImage] (nur vom Gateway, aus
     * Netz-Chats): Die Reaktion ist ein eigenes Emoji des Netzes (siehe [CustomEmoji]) – [emoji] ist dann sein Kurzname
     * („:steamhappy:“) und bleibt die Kennung der Reaktion (Zählen, Zusammenfassen, Zurücknehmen); gezeigt wird das Bild (PNG,
     * GIF, WebP, APNG; höchstens 256 KiB). Ältere Versionen überlesen es und zeigen den Kurznamen.
     */
    @Serializable
    @SerialName("react")
    data class Reaction(
        val messageId: String,
        val emoji: String,
        val groupId: String? = null,
        val at: Long,
        @ByteString @Serializable(with = MediaBytesSerializer::class) val emojiImage: ByteArray? = null,
    ) : Payload()

    /** Stimme in einer Umfrage: die vollständige Auswahl ([choices] leer = zurückgezogen). [at] ordnet Änderungen. */
    @Serializable
    @SerialName("vote")
    data class Vote(val pollId: String, val choices: List<Int>, val groupId: String? = null, val at: Long) : Payload()

    /**
     * Antwort auf eine Bitte um den Live-Standort ([LocationRequestInfo]) an den, der gefragt hat – bisher nur
     * [DECLINED]; geteilt wird mit einem gewöhnlichen Live-Standort ([LocationInfo.requestId]). [requestId] ist die ID
     * der Anfrage beim Anfragenden, [at] die Uhr des Antwortenden. Anfragen schicken nur Versionen, die das kennen;
     * ältere bekämen den Typ nie (und verwürfen ihn still, die Quittung käme trotzdem).
     */
    @Serializable
    @SerialName("loc-answer")
    data class LocationRequestAnswer(val requestId: String, val answer: Int, val at: Long) : Payload() {
        companion object {
            const val DECLINED = 2
        }
    }

    /**
     * Umfrage beendet – nur vom Ersteller (in anonymen Gruppen von dessen Pseudonym), an alle im Chat wie die
     * Stimmen. [votes] ist der Endstand, wie er beim Ersteller vorliegt: Die Empfänger ersetzen damit ihre eigene
     * Auszählung, so landen alle beim selben Ergebnis, auch wenn unterwegs Stimmen fehlten. [closedAt] in der Uhr
     * des Erstellers. Ältere Versionen kennen den Typ nicht und verwerfen ihn still (die Quittung kommt trotzdem).
     */
    @Serializable
    @SerialName("poll-close")
    data class PollClose(val pollId: String, val groupId: String? = null, val closedAt: Long, val votes: List<PollVoteInfo> = emptyList()) : Payload()

    /** Status (Story) an Kontakte; nach [expiresInMs] ab Empfang wieder weg. */
    @Serializable
    @SerialName("story")
    data class Story(
        val id: String,
        val sentAt: Long,
        val kind: Int,
        val text: String? = null,
        val background: Int = 0,
        val font: Int = 0,
        /** Foto (JPEG) bzw. Vorschaubild eines Videos. */
        @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
        val width: Int = 0,
        val height: Int = 0,
        /** Video: nur das Manifest, die Blöcke kommen P2P. */
        val file: FileOffer? = null,
        val durationMs: Int = 0,
        val expiresInMs: Long,
        /**
         * Textstatus: Schriftgröße relativ zur automatischen nach Länge, per Pinch gewählt. 1 = automatisch und
         * wird dann nicht kodiert (dieselben Bytes wie bisher); ältere Versionen überlesen das Feld und zeigen
         * ihre automatische Größe.
         */
        val textScale: Float = 1f,
        /**
         * Linkvorschau zum ersten Link im Text bzw. in der Bildunterschrift, vom Verfasser erzeugt wie an Nachrichten
         * ([Message.link]) – vor dem Verteilen, ein Status lässt sich danach nicht mehr ändern. Ältere Versionen überlesen
         * das Feld und zeigen nur den Text.
         */
        val link: LinkPreviewInfo? = null,
        /**
         * Der Verfasser möchte nicht, dass man den Status speichert oder als Datei weiterleitet („Status-Datenschutz“, gilt
         * ab dem Posten). Nur eine Bitte an die Apps der Empfänger, kein Schutz: Bildschirmfotos bleiben möglich. false wird
         * nicht kodiert; ältere Versionen überlesen es und bieten Speichern weiter an.
         */
        val noSave: Boolean = false,
        /**
         * Erwähnte Kontakte in [text] (Bildunterschrift bzw. Textstatus) wie [Message.mentions]: [Mention.id] = Konto des
         * Kontakts, Bereich samt „@“. Erwähnen lässt sich nur, wer den Status sehen darf; wer erwähnt ist, bekommt eine
         * Benachrichtigung. Leer wird nicht kodiert; ältere Versionen überlesen das Feld und zeigen „@Name“ als Text.
         */
        val mentions: List<Mention> = emptyList(),
    ) : Payload()

    /**
     * „Angesehen" an den Verfasser eines Status (nur mit Lesebestätigungen) – oder ein Like: [liked] true =
     * gefällt mir, false = zurückgenommen, null = nur angesehen. Jede Änderung geht als neuer StoryView mit
     * späterem [at]; die letzte gewinnt. Ältere Versionen überlesen [liked] und zählen nur den Aufruf.
     */
    @Serializable
    @SerialName("story-view")
    data class StoryView(val storyId: String, val at: Long, val liked: Boolean? = null) : Payload()

    /** Eigenen Status vorzeitig gelöscht. */
    @Serializable
    @SerialName("story-delete")
    data class StoryDelete(val ids: List<String>) : Payload()

    // Feed (docs/feeds.md, data.FeedRepository): Beiträge an alle, die einem folgen – unabhängig vom Chat. Ältere Versionen
    // kennen die Typen nicht und verwerfen sie still (die Quittung kommt trotzdem).

    /**
     * Beitrag im Feed, vom Verfasser an seine Follower (und die anderen eigenen Geräte). [reply] = Kommentar zu diesem Beitrag
     * (geht zusätzlich an dessen Verfasser, der ihn an seine Follower weiterreicht – dann mit [author] = dem eigentlichen
     * Verfasser). [boost] = „im Feed geteilt“: der fremde Beitrag als Abbild, der äußere Beitrag hat dann keinen eigenen Inhalt.
     * [sentAt] ist die Uhr des Verfassers; Empfänger begrenzen sie auf ihre Empfangszeit.
     */
    @Serializable
    @SerialName("feed-post")
    data class FeedPost(
        val id: String,
        val sentAt: Long,
        val text: String? = null,
        /** Foto (JPEG). */
        @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
        val width: Int = 0,
        val height: Int = 0,
        /** Linkvorschau zum ersten Link im Text, vom Verfasser erzeugt wie an Nachrichten. */
        val link: LinkPreviewInfo? = null,
        val reply: FeedRef? = null,
        val boost: FeedBoost? = null,
        /** Weitere Fotos nach [image] (zusammen höchstens data.Feeds.MAX_IMAGES; alle müssen mit in den Umschlag passen). */
        val images: List<FeedImage> = emptyList(),
        /** Video: nur das Manifest (mit Vorschaubild, Maßen und Dauer), die Blöcke kommen P2P – wie beim Status. Dann ohne Fotos. */
        val file: FileOffer? = null,
        /** Nur beim Weiterreichen eines Kommentars durch den Verfasser des kommentierten Beitrags: wer ihn schrieb. */
        val author: FeedAuthor? = null,
        /** Signatur des Verfassers (data.FeedAuth) – Pflicht, sobald jemand anderes den Beitrag weiterreicht oder teilt. */
        val auth: FeedSignature? = null,
        /**
         * Erwähnte Follower in [text] wie [Message.mentions]: [Mention.id] = Konto, Bereich samt „@“. Erwähnen lässt sich nur,
         * wer den Beitrag ohnehin bekommt; wer erwähnt ist, bekommt eine Benachrichtigung. Nicht signiert (der Name steht im Text).
         */
        val mentions: List<Mention> = emptyList(),
        /**
         * Antwort auf einen Kommentar: der Kommentar, auf den dieser antwortet. Nur zusammen mit [reply] – der Kommentar hängt
         * weiter am Beitrag (so bleibt die Zustellung dieselbe), gezeigt wird er mit dem Bezug darüber.
         */
        val quote: FeedRef? = null,
        /** Umfrage am Beitrag (die Frage ist [text]); signiert. Ältere Versionen überlesen sie und zeigen nur den Text. */
        val poll: FeedPoll? = null,
        /**
         * „Fotos in hoher Qualität“: je Foto ([image], dann [images]) ein Datei-Angebot in derselben Reihenfolge – die Fotos im
         * Umschlag sind dann nur Vorschauen, die volle Datei kommt P2P wie ein Video. Signiert (Prüfsumme je Angebot). Leer =
         * die Fotos im Umschlag sind alles; ältere Versionen überlesen das Feld und behalten die Vorschauen.
         */
        val photos: List<FileOffer> = emptyList(),
    ) : Payload()

    /**
     * Folgen ([follow]) bzw. nicht mehr folgen – an das Konto, dessen Feed gemeint ist. [at] = Uhr der Änderung, die letzte
     * gewinnt. Im Abgleich zwischen den eigenen Geräten ([Own], Chat = das Konto) heißt es: „ich folge … (nicht mehr)“.
     */
    @Serializable
    @SerialName("feed-follow")
    data class FeedFollow(val follow: Boolean, val at: Long) : Payload()

    /**
     * Antwort auf [FeedFollow] mit follow = true: angenommen ([at] daraus). Danach kommen die letzten Beiträge nach.
     * [approved] = von Hand bestätigt (Folgen nur nach Bestätigung) – nur dann gibt es beim Anfragenden einen Hinweis.
     */
    @Serializable
    @SerialName("feed-followed")
    data class FeedFollowed(val at: Long, val approved: Boolean = false) : Payload()

    /**
     * Reaktion auf Beitrag [id] von [author] (Konto, Hex) – an den Verfasser: [liked] = gesetzt bzw. zurückgenommen, [emoji] =
     * womit (null = Herz). Je Konto gilt eine Reaktion; die letzte Änderung nach [at] (Uhr des Reagierenden) gewinnt. Im
     * Abgleich zwischen den eigenen Geräten: meine eigene Reaktion.
     */
    @Serializable
    @SerialName("feed-like")
    data class FeedLike(val author: String, val id: String, val at: Long, val liked: Boolean, val emoji: String? = null) : Payload()

    /**
     * Stimme in der Umfrage am Beitrag [id] von [author] (Konto, Hex) – nur an den Verfasser: [option] = Nummer der Antwort
     * (ab 0), −1 = Stimme zurückgenommen. Je Konto gilt eine Stimme; die letzte Änderung nach [at] (Uhr des Abstimmenden)
     * gewinnt. Der Verfasser zählt und verteilt nur die Zahlen ([FeedStats.votes]). Im Abgleich zwischen den eigenen Geräten:
     * meine eigene Stimme. Bei Mehrfachauswahl ([FeedPoll.multi]) nennt [options] alle gewählten Antworten ([option] ist dann
     * die erste davon bzw. −1); die Stimme ersetzt die bisherige als Ganzes.
     */
    @Serializable
    @SerialName("feed-vote")
    data class FeedVote(val author: String, val id: String, val option: Int, val at: Long, val options: List<Int> = emptyList()) : Payload()

    /**
     * Umfrage am eigenen Beitrag [id] vorzeitig beendet – an alle Follower (und die eigenen Geräte): Ab jetzt gilt der Stand als
     * Endstand, Stimmen nimmt der Verfasser nicht mehr an. [at] = Uhr des Verfassers. Ältere Versionen verwerfen den Typ still;
     * bei ihnen läuft die Umfrage dem Anschein nach weiter, ihre Stimmen zählen aber nicht mehr.
     */
    @Serializable
    @SerialName("feed-poll-end")
    data class FeedPollEnd(val id: String, val at: Long) : Payload()

    /** Eigene Beiträge gelöscht – an alle Follower. Weitergereichte Kommentare löscht auch, wer sie weitergereicht hat. */
    @Serializable
    @SerialName("feed-delete")
    data class FeedDelete(val ids: List<String>) : Payload()

    /**
     * Text eines eigenen Beitrags bzw. Kommentars [id] geändert – an alle, die ihn bekommen haben. Fotos, Video und Bezug
     * bleiben; [auth] ist die neue Signatur des Verfassers über den Beitrag mit dem neuen [text] (data.FeedAuth). Die spätere
     * Änderung nach [at] gewinnt. [author]: nur beim Weiterreichen einer Kommentar-Änderung durch den Verfasser des
     * kommentierten Beitrags – wer den Kommentar schrieb; dann gilt die Änderung nur mit gültiger Signatur.
     */
    @Serializable
    @SerialName("feed-edit")
    data class FeedEdit(
        val id: String,
        val text: String? = null,
        val at: Long,
        val auth: FeedSignature? = null,
        val author: String? = null,
        /** Erwähnungen im neuen [text] (wie [FeedPost.mentions]). */
        val mentions: List<Mention> = emptyList(),
    ) : Payload()

    /**
     * Nur im Abgleich zwischen den eigenen Geräten ([Own]): Beiträge des Kontos (Chat im Abgleich) im eigenen Feed ausgeblendet
     * bzw. wieder gezeigt ([muted] gesetzt) – oder der Feed bis [seenAt] angesehen (Punkt am Reiter). Kontakte schicken das nie.
     */
    @Serializable
    @SerialName("feed-own")
    data class FeedOwn(
        val muted: Boolean? = null,
        val seenAt: Long = 0,
        /** Folge-Anfrage des Kontos anderswo angenommen (true) bzw. abgelehnt oder der Follower entfernt (false). */
        val follower: Boolean? = null,
    ) : Payload()

    /**
     * Stand eines eigenen Beitrags an die Follower: wie vielen er gefällt und wie viele Kommentare er hat – damit alle
     * dieselben Zahlen sehen, ohne dass jemand erfährt, wem er gefällt (das weiß nur der Verfasser).
     */
    @Serializable
    @SerialName("feed-stats")
    data class FeedStats(
        val id: String,
        /** Reaktionen insgesamt. */
        val likes: Int,
        val replies: Int,
        val at: Long,
        /** Reaktionen je Emoji, häufigste zuerst; leer bei älteren Ständen (dann zählen alle als Herz). */
        val reactions: List<FeedReactionCount> = emptyList(),
        /** Umfrage: Stimmen je Antwort in der Reihenfolge der Antworten; leer = kein Stand dazu (keine Umfrage bzw. ältere Version). */
        val votes: List<Int> = emptyList(),
        /** Umfrage: wie viele Konten abgestimmt haben – bei Mehrfachauswahl die Basis der Anteile; 0 = nicht genannt. */
        val voters: Int = 0,
    ) : Payload()

    /**
     * Selbstlöschende Nachrichten an/aus; in Gruppen nur von Admins. [at] = logische Uhr der Änderung (Mehrgeräte
     * Phase 4: die letzte gewinnt auch zwischen den eigenen Geräten); 0 = ältere Version, wird dann nicht kodiert.
     */
    @Serializable
    @SerialName("timer")
    data class ChatTimer(val groupId: String? = null, val disappearingMs: Long, val at: Long = 0) : Payload()

    /**
     * Nachricht für alle im Chat angepinnt ([durationMs] > 0: so lange ab Empfang) bzw. gelöst
     * ([durationMs] = 0). In Gruppen dürfen das Admins immer, die anderen nur, wenn die Gruppe es
     * erlaubt. [at] (Uhr des Absenders) ordnet Änderungen. Ältere Versionen kennen den Typ nicht und
     * verwerfen ihn – andere Nachrichten berührt das nicht.
     */
    @Serializable
    @SerialName("pin")
    data class Pin(val messageId: String, val durationMs: Long, val groupId: String? = null, val at: Long) : Payload()

    /**
     * „Einmal ansehen“ geöffnet bzw. Sprachnachricht zum ersten Mal abgespielt – an den Absender, nur
     * mit Lesebestätigungen (wie bei WhatsApp). Ältere Versionen kennen den Typ nicht und verwerfen
     * ihn; „Abgespielt“ für gewöhnliche Sprachnachrichten überspringen sie.
     */
    @Serializable
    @SerialName("opened")
    data class Opened(val ids: List<String>, val at: Long) : Payload()

    /**
     * Notruf an einen Notfallkontakt – Ende-zu-Ende und authentifiziert wie jede Nachricht. Jedes
     * Update ([seq] höher) ist ein vollständiger Stand: Wer nur das neueste bekommt, weiß alles.
     * [id] ist dieselbe wie im [SosBeacon], falls der Absender auch Geräte in der Nähe alarmiert.
     * Ältere Versionen können den Inhalt nicht lesen und verwerfen ihn.
     */
    @Serializable
    @SerialName("sos")
    data class Sos(
        /** 32 Hex-Zeichen. */
        val id: String,
        val startedAt: Long,
        val seq: Int = 0,
        /** Zeitpunkt dieses Stands (Uhr des Absenders). */
        val at: Long,
        val lat: Double? = null,
        val lon: Double? = null,
        val accuracy: Float = 0f,
        val locatedAt: Long = 0,
        val text: String? = null,
        val ended: Boolean = false,
        /** Der Absender alarmiert auch Geräte in der Nähe (dort wird der Notruf weitergereicht). */
        val nearby: Boolean = false,
    ) : Payload()

    /**
     * Antwort auf einen Notruf an die Person in Not: [SEEN] oder [COMING]. [name] braucht es für
     * Helfer, die der Absender nicht kennt (Notruf aus der Nähe).
     */
    @Serializable
    @SerialName("sos-reply")
    data class SosReply(val id: String, val kind: Int, val at: Long, val name: String = "") : Payload() {
        companion object {
            const val SEEN = 1
            const val COMING = 2
        }
    }

    /**
     * Mehrgeräte: die signierte Geräteliste des Absender-Kontos ([SignedDeviceList]). Geht an Kontakte und
     * Gruppenmitglieder mit, bis die Zustellquittung die aktuelle Version bestätigt. Ältere Versionen kennen
     * den Typ nicht und verwerfen ihn still (die Quittung kommt trotzdem).
     */
    @Serializable
    @SerialName("devices")
    data class DeviceList(@ByteString val body: ByteArray, @ByteString val sig: ByteArray) : Payload() {
        fun signed(): SignedDeviceList = SignedDeviceList(body, sig)

        companion object {
            fun of(signed: SignedDeviceList) = DeviceList(signed.body, signed.sig)
        }
    }

    /**
     * Mehrgeräte-Hülle: Der Absender kennt die geprüfte Geräteliste des Empfängers in Version [listVersion] und
     * hat für jedes Gerät einen eigenen Umschlag versiegelt (jeder mit eigener Zustellquittung); [inner] ist der
     * eigentliche Inhalt, ein kodierter Payload. Kommt etwas ohne Hülle (ältere Absender, veraltete Liste), hat
     * es nur ein Gerät bekommen – das Hauptgerät reicht es dann weiter ([Bridged]). Hüllen gehen nur an Konten mit
     * mehreren Geräten, die Gerätelisten verstehen; ältere Versionen sehen sie nie.
     *
     * [features] = Fähigkeiten des Absender-Geräts wie im Hello (ab Phase 3; 0 = ältere Version) – so erfährt ein
     * Zweitgerät, ob das Gegenüber die Absender-Hülle „mdd“ versteht, auch ohne direkte Verbindung.
     */
    @Serializable
    @SerialName("md")
    data class MultiDevice(val listVersion: Long, @ByteString val inner: ByteArray, val features: Int = 0) : Payload()

    /**
     * Mehrgeräte: Absender-Hülle eines Zweitgeräts. Der Absender-Schlüssel des Umschlags ist ein Geräteschlüssel, nicht
     * das Konto; [listBody]/[listSig] ist die signierte Geräteliste seines Kontos (mit diesem Gerät), solange der
     * Empfänger sie nicht bestätigt hat. Der Empfänger übernimmt erst die Liste und ordnet dann den Inhalt dem Konto zu –
     * auch wenn dieser Umschlag vor jeder anderen Nachricht ankommt. Ohne Liste und ohne bekannte Zuordnung verwirft er
     * den Inhalt, statt einen Kontakt für den Geräteschlüssel anzulegen.
     *
     * [listVersion] und [inner] wie in [MultiDevice] (Version der Liste des Empfängers, für die je Gerät versiegelt
     * wurde; 0 = ein Umschlag an das Konto), [senderVersion] = Version der Liste des Absenders. Ältere Versionen – auch
     * Phase 1 – kennen den Typ nicht und verwerfen ihn still: Ein Zweitgerät schickt ihnen deshalb nichts direkt, sondern
     * über sein Hauptgerät ([Own.relay]), das als Konto neu versiegelt.
     *
     * Ab Phase 3: [push] = Push-Adresse dieses Geräts (ntfy oder FCM), solange die Liste mitgeht – Kontakte wecken damit
     * jedes Gerät des Kontos einzeln; [features] wie in [MultiDevice].
     */
    @Serializable
    @SerialName("mdd")
    data class FromDevice(
        val listVersion: Long,
        @ByteString val inner: ByteArray,
        val senderVersion: Long,
        @ByteString val listBody: ByteArray? = null,
        @ByteString val listSig: ByteArray? = null,
        val push: String? = null,
        val features: Int = 0,
    ) : Payload() {
        fun senderList(): SignedDeviceList? = if (listBody != null && listSig != null) SignedDeviceList(listBody, listSig) else null
    }

    /**
     * Mehrgeräte: Ein Zweitgerät meldet sich bei seinem Hauptgerät ab (Absender = sein Geräteschlüssel). Das Hauptgerät
     * entfernt es daraufhin aus der Geräteliste – ein Widerruf, der dauerhaft gilt. Ältere Versionen kennen den Typ nicht.
     */
    @Serializable
    @SerialName("devices-leave")
    data class DeviceLeave(val at: Long) : Payload()

    /**
     * Zustellweg an den Absender: wie Umschläge ankamen, die nicht direkt von seinem Gerät kamen (über andere Geräte
     * weitergereicht) – für seine Nachrichteninfo. Kam ein Umschlag direkt, weiß er das selbst; dann geht nichts
     * zurück. Ältere Versionen kennen den Typ nicht und verwerfen ihn still (die Quittung kommt trotzdem).
     */
    @Serializable
    @SerialName("route")
    data class Route(val entries: List<RouteInfo>) : Payload()

    /**
     * Sammel-Ablage (docs/plan-sender-keys.md Etappe 1, mesh.SharedContent): Derselbe Inhalt an viele Geräte liegt **einmal**
     * verschlüsselt als Blob im Postfach des Mesh-Nodes; dieser kleine Inhalt im Umschlag an dieses Gerät nennt die Blob-ID
     * ([blob], SHA-256 des Blobs, 16 Byte), seinen Schlüssel ([key], 32 Byte, gilt nur für diesen Blob) und die Größe. Der Blob
     * kommt beim Abholen mit dem Umschlag (mbox-item.blob); sein Inhalt gilt als vom Absender dieses Umschlags – wie die Hülle
     * selbst nie verschachtelt.
     *
     * [replaces] und [ack]: Der Absender hat denselben Inhalt auch als gewöhnlichen Umschlag an dieses Gerät im Postausgang (die
     * Wahrheit, falls die Sammel-Ablage verloren geht) – dessen ID und Quittungsgeheimnis. Der Empfänger merkt ihn sich als
     * zugestellt (Grabstein mit Geheimnis: kommt er später doch direkt, geht nur die Quittung zurück) und meldet ihn im
     * Zustellweg mit diesem Geheimnis – so verwirft ihn der Absender wie nach jeder Quittung (✓✓). Nur an Geräte, deren
     * Postfach-Hinweis [MailboxHint.shared] nennt; ältere Versionen sehen es nie (sie verwürfen es still und quittierten).
     */
    /**
     * Stand der Reaktionen und Stimmen zu Nachricht [messageId] in Ankündigungsgruppe [groupId] (docs/plan-sender-keys.md Etappe 2,
     * data.Tallies): vom Verfasser (Admin) gesammelt und entprellt an alle Mitglieder – Zähler je Emoji ([reactions]), je Antwort
     * einer Umfrage ([votes]) und die Zahl der Abstimmenden ([voters]), ohne Namen. [at] in der Uhr des Verfassers ordnet Stände.
     * Ersetzt beim Empfänger die Reaktionen bzw. Stimmen der anderen. Ältere Versionen verwerfen den Typ still.
     */
    @Serializable
    @SerialName("tally")
    data class Tally(
        val messageId: String,
        val groupId: String,
        val at: Long,
        val reactions: List<TallyCount> = emptyList(),
        val votes: List<Int> = emptyList(),
        val voters: Int = 0,
    ) : Payload()

    @Serializable
    @SerialName("shared")
    data class Shared(
        @ByteString val blob: ByteArray,
        @ByteString val key: ByteArray,
        val size: Int,
        @ByteString val replaces: ByteArray? = null,
        @ByteString val ack: ByteArray? = null,
    ) : Payload()

    /**
     * Mehrgeräte Phase 3: Abgleich zwischen den eigenen Geräten. Gilt nur von Geräten der eigenen aktuellen Liste – nie
     * von Kontakten; ältere Versionen sehen es nie (eigene Geräte haben mindestens Phase 2 und verwerfen den unbekannten
     * Typ still).
     *
     * [inner] ist ein kodierter Payload: was dieses Gerät in Chat [chat] an die anderen schickte (Nachricht, Reaktion,
     * Bearbeitung, Stimme, Gruppenstand …) oder ein reines Abgleich-Ereignis ([DeleteForMe], [OwnReceipt],
     * [ReadReceipt] als „gelesen“; ab Phase 4 auch Kontakte, Chats, Einstellungen, Profil, Status und Anrufliste).
     * [chat] = Konto des Gegenübers im Einzelchat bzw. die Gruppen-ID (bei [StoryView] der Verfasser); null = kein Chat.
     * [mirror] = als eigenes Ereignis übernehmen; false = nur weiterreichen.
     *
     * Brücke zu älteren Gegenübern (nur an das Hauptgerät): [relay] = Konten (Hex), die die Absender-Hülle eines
     * Zweitgeräts nicht verstehen – das Hauptgerät versiegelt [inner] an sie neu als Konto. [tag] ordnet die Umschläge
     * dort einer Nachricht zu (Zustellstand, Löschen), [ttl] ist ihre Lebensdauer (0 = Standard).
     *
     * [push] = Push-Adresse des sendenden Geräts: Die eigenen Geräte wecken einander damit.
     *
     * Phase 7: [broadcast] = die Nachricht in [inner] ist die Kopie einer Rundnachricht aus einer Broadcast-Liste – die
     * anderen Geräte zeigen dann auch das Original in der Liste. Ältere eigene Geräte überlesen das Feld und zeigen die
     * Kopie wie bisher nur im Einzelchat.
     */
    @Serializable
    @SerialName("own")
    data class Own(
        val chat: String? = null,
        @ByteString val inner: ByteArray,
        val mirror: Boolean = true,
        val relay: List<String> = emptyList(),
        val tag: String? = null,
        val ttl: Long = 0,
        val push: String? = null,
        val broadcast: BroadcastRef? = null,
    ) : Payload()

    /**
     * Mehrgeräte Phase 3, Brücke: Inhalt von Konto [from] (Gerät [device], auf dessen Hauptgerät gleich [from]), der nur
     * das Hauptgerät erreichte – der Absender hat eine ältere Version oder eine veraltete Liste dieses Kontos. Das
     * Hauptgerät reicht ihn an die übrigen eigenen Geräte weiter; die verarbeiten [inner], als käme es von [from]. Gilt nur
     * von Geräten der eigenen aktuellen Liste. [features] = Fähigkeiten des Absenders, soweit das Hauptgerät sie kennt.
     *
     * Phase 5b: [quiet] = nachgeliefert an ein Gerät, das gerade gekoppelt wurde (kam an, während die Kopplung lief) – ohne
     * Benachrichtigung, ungelesen bleibt es trotzdem. Ältere eigene Geräte überlesen das Feld.
     */
    @Serializable
    @SerialName("bridged")
    data class Bridged(
        val from: String,
        val device: String,
        @ByteString val inner: ByteArray,
        val features: Int = 0,
        val quiet: Boolean = false,
    ) : Payload()

    /** Mehrgeräte Phase 3, nur in [Own]: Nachrichten „für mich“ gelöscht – auch auf den anderen eigenen Geräten weg. */
    @Serializable
    @SerialName("delete-me")
    data class DeleteForMe(val ids: List<String>) : Payload()

    /**
     * Mehrgeräte Phase 3, nur in [Own]: Zustellstand eigener Nachrichten [ids] bei Empfänger [recipient] (Konto, Hex),
     * wie ein anderes eigenes Gerät ihn erfahren hat – etwa das Hauptgerät, das an ältere Gegenüber weitergereicht hat.
     * [delivered]/[read] = Zeitpunkt in der Uhr des meldenden Geräts, 0 = (noch) nicht.
     */
    @Serializable
    @SerialName("own-receipt")
    data class OwnReceipt(val ids: List<String>, val recipient: String, val delivered: Long = 0, val read: Long = 0) : Payload()

    /**
     * Mehrgeräte Phase 6, nur in [Own]: ein Anruf für die Anrufliste der anderen eigenen Geräte – das Gerät, das ihn
     * geführt hat, meldet ihn nach dem Ende (ausgehend: damit man von überall zurückrufen kann; angenommen: mit Dauer statt
     * „auf anderem Gerät angenommen“). Felder wie in der Anrufliste: [id] = Anruf-ID, [peer] = Konto des Gegenübers (Hex;
     * im Gruppenanruf wer eingeladen hat bzw. das eigene Konto), [status] = data.db.CallStatus, [groupId] = die Gruppe.
     * Gibt es den Anruf schon, gewinnt der aussagekräftigere Eintrag (call.OwnCalls) – ohne Benachrichtigung.
     */
    @Serializable
    @SerialName("own-call")
    data class OwnCall(
        val id: String,
        val peer: String,
        val outgoing: Boolean,
        val startedAt: Long,
        val durationSec: Int = 0,
        val status: Int = 0,
        val video: Boolean = false,
        val groupId: String? = null,
    ) : Payload()

    /**
     * Nur in [Own]: Einträge der Anrufliste, die ein anderes eigenes Gerät gelöscht hat – [ids] (Anruf-IDs) bzw. mit
     * [upTo] > 0 die ganze Liste bis zum Anruf mit diesem Beginn („Anrufliste löschen“). Nur die Liste; die Hinweise in den
     * Chats bleiben. Ältere eigene Geräte kennen den Typ nicht und verwerfen ihn still.
     */
    @Serializable
    @SerialName("own-call-delete")
    data class OwnCallDelete(val ids: List<String> = emptyList(), val upTo: Long = 0) : Payload()

    /**
     * Nur in [Own]: ein laufender Status aus dem Netz einer Bridge (WhatsApp …), den das Hauptgerät einem eigenen Gerät
     * nachreicht – das Gateway schickt einem neuen Gerät nur Chats, Kontakte und Anmeldungen, keine Status von vorher.
     * Felder wie beim Empfang vom Gateway (data.StoryRepository.receiveNet): [bridge] (Schlüssel B), [author] (`x:`-ID bzw.
     * das eigene Konto), [network], [chat] (Status-Chat der App), [event] (Ereignis-ID der Bridge, daraus die ID des
     * Status), [at] (Zeit laut Netz), [story] (Bilder klein im Inhalt, große und Videos als Angebot – die Blöcke hat das
     * Gateway); [viewed] = auf dem Hauptgerät schon angesehen. Ältere eigene Geräte verwerfen den Typ still.
     */
    /**
     * Nur in [Own]: die eigene Sticker-Sammlung (data.StickerSync) – Pakete ([packs]: angelegt, umbenannt, Sticker darin und
     * ihre Reihenfolge, gelöscht), die Reihenfolge der Pakete ([order] mit Uhr [orderAt]; null = unverändert) und Favoriten
     * ([favorites]), je Wert mit logischer Uhr (devices.LogicalClock, die letzte Änderung gewinnt). [stickers] = Medien von
     * Stickern, die die anderen Geräte vielleicht noch nicht haben (neu in ein Paket bzw. zu den Favoriten); [want] = Sticker,
     * die dem sendenden Gerät fehlen – wer sie hat, schickt sie ihm mit [stickers]. [merge] = Erstabgleich einer Sammlung, die
     * vor dem Abgleich entstand: zusammenführen statt ersetzen (nichts geht verloren); der Empfänger antwortet einmal mit seinem
     * eigenen Erstabgleich ([reply] – der wird nicht wieder beantwortet). „Zuletzt benutzt“ bleibt je Gerät. Ältere eigene Geräte
     * kennen den Typ nicht und verwerfen ihn still.
     */
    @Serializable
    @SerialName("own-stickers")
    data class OwnStickers(
        val packs: List<OwnStickerPack> = emptyList(),
        val order: List<String>? = null,
        val orderAt: Long = 0,
        val favorites: List<OwnStickerFavorite> = emptyList(),
        val stickers: List<StickerData> = emptyList(),
        val want: List<String> = emptyList(),
        val merge: Boolean = false,
        val reply: Boolean = false,
    ) : Payload()

    @Serializable
    @SerialName("own-net-story")
    data class OwnNetStory(
        val bridge: String,
        val author: String,
        val network: String,
        val chat: String,
        val event: String,
        val at: Long,
        val story: Story,
        val viewed: Boolean = false,
    ) : Payload()

    // Mehrgeräte Phase 4 – Zustand der eigenen Geräte abgleichen. Alles nur in [Own] und nur von Geräten der eigenen
    // aktuellen Liste; [at] ist jeweils die logische Uhr der Änderung (devices.LogicalClock, je Wert gewinnt die letzte).
    // Eigene Geräte mit Phase 3 kennen die Typen nicht: Ihr OwnSync verwirft den unlesbaren Inhalt still. Was es schon
    // gab, geht unverändert in [Own]: Profil ([Profile], Version = Uhr), Status ([Story], [StoryDelete], [StoryView]),
    // „abgespielt“ bzw. „Einmal ansehen“ geöffnet ([Opened]), Live-Standort ([LocationUpdate]); die Anrufliste kommt mit
    // [OwnCall] (Phase 6).

    /**
     * Mehrgeräte Phase 4, nur in [Own]: Kontakt [key] (Konto, Hex) auf einem anderen eigenen Gerät geändert – nur die
     * gesetzten Felder: [saved] gespeichert bzw. gelöscht, [alias] eigener Name ("" = keiner), [blocked], [verified].
     * [name] = Name aus seinem Profil, wie ihn das ändernde Gerät kennt – für Kontakte, die das andere Gerät noch nicht hat.
     */
    @Serializable
    @SerialName("own-contact")
    data class OwnContact(
        val key: String,
        val at: Long,
        val saved: Boolean? = null,
        val alias: String? = null,
        val blocked: Boolean? = null,
        val verified: Boolean? = null,
        val name: String = "",
    ) : Payload()

    /**
     * Mehrgeräte Phase 4, nur in [Own]: Chat [chat] (Konto im Einzelchat bzw. Gruppen-ID) anderswo geändert – [pinned]
     * angeheftet, [muted] stumm, [favorite] Favorit (nur die gesetzten). [cleared] > 0: geleert (Uhr des Geräts), und zwar
     * bis einschließlich Nachricht [upTo] – Neueres bleibt; [deleted]: zugleich gelöscht (verschwindet, wenn danach nichts
     * mehr darin steht). Entwürfe gleichen sich nicht ab. [locked]: gesperrt (data.ChatLocks) – ältere Versionen überlesen es;
     * der Geheimcode zum Ausblenden bleibt auf jedem Gerät für sich.
     */
    @Serializable
    @SerialName("own-chat")
    data class OwnChat(
        val chat: String,
        val at: Long,
        val pinned: Boolean? = null,
        val muted: Boolean? = null,
        val favorite: Boolean? = null,
        val cleared: Long = 0,
        val upTo: String? = null,
        val deleted: Boolean = false,
        val locked: Boolean? = null,
        /** Archiviert (seit DB 47); ältere Versionen kennen das Feld nicht und lassen es aus. */
        val archived: Boolean? = null,
    ) : Payload()

    /** Mehrgeräte Phase 4, nur in [Own]: geänderte Konto-Einstellungen (data.AccountSync), je Eintrag mit eigener Uhr. */
    @Serializable
    @SerialName("own-settings")
    data class OwnSettings(val entries: List<OwnSettingInfo>) : Payload()

    /**
     * Mehrgeräte Phase 4, nur in [Own]: Zustellstände eigener Nachrichten, gesammelt – was dieses Gerät per Umschlag-Quittung
     * erfahren hat, damit die Häkchen auf allen eigenen Geräten stimmen (ein Umschlag statt einem je Empfänger).
     */
    @Serializable
    @SerialName("own-receipts")
    data class OwnReceipts(val receipts: List<OwnReceipt>) : Payload()

    // Mehrgeräte Phase 7 – Gruppen-Admin von jedem eigenen Gerät, Broadcast-Listen im Abgleich, Pseudonyme auf allen
    // eigenen Geräten. [OwnGroup] und [OwnBroadcast] gehen nur in [Own]; eigene Geräte mit älteren Phasen kennen sie nicht
    // und verwerfen den Abgleich still.

    /**
     * Mehrgeräte Phase 7, nur in [Own]: Gruppenstand [group], wie dieses Gerät ihn an die Mitglieder geschickt hat (mit
     * Einladungsgeheimnis, Bilder nur bei Änderung), dazu die logische Uhr je Eintrag ([clocks], Namen siehe
     * devices.GroupSync: Name, Bild, Banner, Anpinnen, Einladungslink, je Mitglied und je Sperre). So führen die eigenen
     * Geräte gleichzeitige Admin-Aktionen zusammen, statt dass die höhere Version die andere verdrängt (Risiko R3); fehlt
     * den Mitgliedern danach etwas, schickt das Hauptgerät den zusammengeführten Stand. [joined] = über den Einladungslink
     * aufgenommen, [rejected] = Beitrittsanfrage abgelehnt (Konten bzw. Pseudonyme, Hex) – beides ist damit für alle
     * eigenen Geräte entschieden. Ältere eigene Geräte verstehen weiter nur [GroupUpdate] in [Own].
     */
    @Serializable
    @SerialName("own-group")
    data class OwnGroup(
        val group: GroupUpdate,
        val clocks: List<OwnClockInfo> = emptyList(),
        val joined: List<String> = emptyList(),
        val rejected: List<String> = emptyList(),
    ) : Payload()

    /**
     * Mehrgeräte Phase 7, nur in [Own]: Broadcast-Liste [id] auf einem anderen eigenen Gerät angelegt bzw. geändert –
     * vollständig: [name] ("" = automatisch „N Empfänger“), [recipients] und die logische Uhr je Eintrag ([clocks]: Name
     * und je Empfänger, siehe devices.BroadcastSync). Gelöscht wird eine Liste wie jeder Chat ([OwnChat] mit deleted); die
     * Rundnachrichten selbst kommen als Kopien mit [Own.broadcast].
     */
    @Serializable
    @SerialName("own-broadcast")
    data class OwnBroadcast(
        val id: String,
        val name: String = "",
        val recipients: List<GroupMember> = emptyList(),
        val clocks: List<OwnClockInfo> = emptyList(),
        val createdAt: Long = 0,
    ) : Payload()

    /**
     * Nur in [Own]: eigene Liste der Chatliste [id] („Eigene Listen“, data.ChatLists) auf einem anderen eigenen Gerät angelegt,
     * geändert bzw. gelöscht – vollständig: [name], [emoji] ("" = keins), [color] (devices.ChatListSync.COLORS), [position]
     * (Reihenfolge der Chips), [chats] (Chat-IDs wie auf allen eigenen Geräten: Konto, Gruppen- bzw. Listen-UUID, `x:`-ID eines
     * Netz-Chats) und die logische Uhr je Eintrag ([clocks], siehe devices.ChatListSync). [deleted] = gelöscht (dann ohne
     * Chats). Listen gelten nur in MeshUp, nie in einem Netz. Ältere eigene Geräte kennen den Typ nicht und verwerfen ihn still.
     */
    @Serializable
    @SerialName("own-chat-list")
    data class OwnChatList(
        val id: String,
        val name: String = "",
        val emoji: String = "",
        val color: String = "",
        val position: Long = 0,
        val chats: List<String> = emptyList(),
        val deleted: Boolean = false,
        val clocks: List<OwnClockInfo> = emptyList(),
        val createdAt: Long = 0,
    ) : Payload()

    /**
     * Mehrgeräte Phase 7: Abgleich eines Pseudonyms P zwischen den eigenen Geräten, die es haben (anonyme Gruppen auf
     * allen Geräten). Absender des Umschlags ist P selbst, Empfänger der Zustellschlüssel Q eines anderen eigenen Geräts
     * für P – frisch je Gerät und Pseudonym, nur den eigenen Geräten bekannt. Kein Kontoschlüssel, kein Geräteschlüssel und
     * keine Geräteliste stehen darin oder davor: Mitglieder kennen nur P und schicken wie bisher einen Umschlag an P; das
     * Gerät, das ihn öffnet, reicht den Inhalt weiter.
     *
     * [items] = was ein Gerät als P geschickt ([PseudonymItem.from] null) bzw. als P von einem Mitglied bekommen hat;
     * [devices] = der aktuelle Satz der Zustellschlüssel von P (null = unverändert). Gilt nur an einen eigenen
     * Zustellschlüssel von P und nur von P. Ältere Versionen bekommen den Typ nie.
     */
    @Serializable
    @SerialName("pseudo")
    data class PseudonymSync(
        val items: List<PseudonymItem> = emptyList(),
        val devices: List<PseudonymDevice>? = null,
    ) : Payload()

    // Netze über eine Bridge (Plan „MeshUp-Bridges“ §5.4) – WhatsApp und später Signal, Telegram, Discord. Die Bridge ist
    // ein eigener Kontakt B des Kontos (meshup-bridge + Gateway im Mesh-Node-Code, siehe meshup_node/README.md, „Gateway“), kein
    // Gerät: Sie bekommt die Geräteliste wie jeder Kontakt und versiegelt je Gerät. Feldnamen wie im Bridge-Link der Bridge
    // (docs/bridge-link.md), IDs unverändert von dort (Chat „!…:bridge.meshup.invalid“, Ereignis „$…“, Ghost „@netz_…“);
    // die Ereignis-IDs sind zugleich die Nachrichten-IDs. Frei geformte Maps der Bridge (Fähigkeiten, Befehlsdaten) stehen
    // als JSON-Text darin, damit spätere Felder nichts brechen.
    //
    // Ältere Versionen kennen die Typen nicht und verwerfen sie still (die Quittung kommt trotzdem). Das Gateway schickt
    // sie nur Geräten, die [Hello.FEATURE_NETWORKS] nennen. Angenommen werden sie nur von Bridges, die man selbst gekoppelt hat
    // (networks.Networks, Tabelle bridges).

    /** Bridge → Geräte: wer die Bridge ist – nach der Kopplung, wenn sich etwas ändert, und für neue Geräte. */
    @Serializable
    @SerialName("net-hello")
    data class NetHello(
        /** Version von meshup-bridge; leer, solange das Gateway die Bridge noch nie erreicht hat. */
        val version: String = "",
        /** Quellcode der Bridge (AGPL §13). */
        val sourceUrl: String = "",
        /** Netzbibliotheken und ihre Versionen (Modul → Version). */
        val upstream: Map<String, String> = emptyMap(),
        val networks: List<NetNetwork> = emptyList(),
        /** Version des Gateways. */
        val gateway: String = "",
        /** Das Gateway ist gerade mit der Bridge verbunden. */
        val connected: Boolean = false,
        /** Optionale Teile des Bridge-Links, die beide Seiten können (z. B. "media.v1"). */
        val features: List<String> = emptyList(),
        /** Wie die Bridge den Besitzer nennt („@a_…:bridge.meshup.invalid“) – Absender eigener Nachrichten, Leser „ich“. */
        val owner: String = "",
        /** Name des Gateways (etwa „MeshUp-Bridge“) – ändert sich mit dessen Einstellung; leer bei älteren Gateways. */
        val name: String = "",
    ) : Payload()

    /** Bridge → Geräte: Zustand eines Logins ([state] etwa CONNECTED, TRANSIENT_DISCONNECT, BAD_CREDENTIALS, LOGGED_OUT). */
    @Serializable
    @SerialName("net-state")
    data class NetState(
        val login: String,
        val network: String,
        val state: String,
        val error: String? = null,
        val message: String? = null,
        val remoteName: String? = null,
        val phone: String? = null,
        val at: Long = 0,
        /** Wann sich das Handy zuletzt beim Netz gemeldet hat (ms, 0 = unbekannt; Bridge-Link 1.1). */
        val phoneLastSeen: Long = 0,
    ) : Payload()

    /**
     * Bridge → Geräte: ein Schritt des Logins ([type]: user_input, cookies, display_and_wait, webauthn, complete, error,
     * cancelled) – flüchtig, geht nur an verbundene Geräte. Die App rendert ihn generisch (Plan §5.6).
     *
     * Cookie-Login (Bridge-Link 1.11, cookielogin.v1; wie LoginCookiesParams von bridgev2): Die App lädt [url] in einer
     * frischen WebView mit [userAgent] (null = der der WebView), führt [extractJs] aus (ergibt ein Promise mit Feld-ID →
     * Wert), sammelt die Werte der [fields] aus ihren [NetLoginField.sources] und schickt sie als
     * [NetLoginSubmit.cookies] (Schlüssel = Feld-ID), sobald alle Pflichtfelder da sind und die Seite [waitForUrl] (Regex,
     * null = egal) erreicht hat. [hidden]: die Seite unsichtbar laden – ohne Zutun des Nutzers. Ältere Gateways schicken die
     * Felder nicht; dann bleibt nur das Einfügen von Hand.
     */
    @Serializable
    @SerialName("net-login")
    data class NetLoginStep(
        val process: String,
        val type: String,
        val network: String = "",
        val flow: String = "",
        val step: String? = null,
        val instructions: String? = null,
        val display: NetLoginDisplay? = null,
        val fields: List<NetLoginField> = emptyList(),
        /** WebAuthn-Optionen als JSON-Bytes. */
        @ByteString val webauthn: ByteArray? = null,
        /** Cookie-Login: Seite für die WebView. */
        val url: String? = null,
        /** Bei [type] complete: der neue Login. */
        val loginId: String? = null,
        val error: NetError? = null,
        /** Cookie-Login (Bridge-Link 1.11): User-Agent der WebView, etwa der eines Desktop-Browsers; null = Standard. */
        val userAgent: String? = null,
        /** Cookie-Login: Regex für die Adresse, ab der die Anmeldung als fertig gilt; null = ohne. */
        val waitForUrl: String? = null,
        /** Cookie-Login: JavaScript, das zu einem Promise mit Feld-ID → Wert auswertet (einige oder alle Felder). */
        val extractJs: String? = null,
        /** Cookie-Login: Seite unsichtbar laden und auswerten (kein Eingreifen des Nutzers nötig). */
        val hidden: Boolean = false,
    ) : Payload()

    /** Gerät → Bridge: Login beginnen ([flow] aus [NetNetwork.loginFlows]; [override] = Login, der neu angemeldet wird). */
    @Serializable
    @SerialName("net-login-start")
    data class NetLoginStart(val flow: String, val network: String? = null, val override: String? = null) : Payload()

    /** Gerät → Bridge: Eingaben, Cookies bzw. WebAuthn-Antwort (JSON-Bytes) für den laufenden Schritt. */
    @Serializable
    @SerialName("net-login-submit")
    data class NetLoginSubmit(
        val process: String,
        val input: Map<String, String> = emptyMap(),
        val cookies: Map<String, String> = emptyMap(),
        @ByteString val webauthn: ByteArray? = null,
    ) : Payload()

    @Serializable
    @SerialName("net-login-cancel")
    data class NetLoginCancel(val process: String) : Payload()

    /** Gerät → Bridge: abmelden – entfernt das verknüpfte Gerät beim Netz. */
    @Serializable
    @SerialName("net-logout")
    data class NetLogout(val login: String) : Payload()

    /**
     * Bridge → Geräte: vollständiger Stand eines Chats ([kind]: dm, group, status, channel, space). [caps] = Fähigkeiten des
     * Chats (Auszug aus den RoomFeatures der Bridge) als JSON-Text, [disappearingMs] = Timer (0 = aus). [memberCount] = Zahl
     * aller Mitglieder (Bridge-Link 1.14), wenn [members] gekürzt ist (große Gruppen: höchstens 1000, Admins und Aktive
     * zuerst); 0 = keine Angabe, dann zählt die Liste. Ältere Versionen überlesen das Feld. [blocked] (Bridge-Link 1.21,
     * block.v1): Der Kontakt dieses Einzelchats ist im Netz blockiert (false = nicht bzw. unbekannt).
     *
     * Communitys (community.v1, networks.NetCommunity): Eine Community ist ein Chat mit [kind] „space“ ([topic] = ihre
     * Beschreibung), ihre Gruppen tragen [parent]. [announce] = nur Admins dürfen senden, [locked] = nur Admins ändern Name,
     * Beschreibung und Bild, [defaultSub] = die Ankündigungsgruppe ihrer Community, [selfAdmin] = ich bin Admin (beim Space:
     * Admin der Community). Alle optional, ohne Angabe false.
     *
     * Schreibrechte (Bridge-Link 1.25, readonly.v1, networks.NetWriteAccess): [readOnly] = das eigene Konto darf hier keine
     * Nachrichten senden (true bzw. false; null = unbekannt, ältere Bridge – dann gilt [announce]/[selfAdmin]). Nur bei
     * readOnly true wegen der Stufen: [sendRole] = wer schreiben darf („admin“ bzw. „moderator“), bei Matrix dazu [sendLevel]
     * (nötige Stufe) und [ownLevel] (eigene Stufe). Neue Felder stehen am Ende (kotlinx liest nach Namen, das Gateway schreibt in
     * dieser Reihenfolge).
     */
    @Serializable
    @SerialName("net-chat")
    data class NetChat(
        val chatId: String,
        val network: String,
        val kind: String,
        val login: String? = null,
        val remoteId: String? = null,
        val name: String? = null,
        val topic: String? = null,
        val avatar: String? = null,
        val dmWith: String? = null,
        val members: List<NetMember> = emptyList(),
        val parent: String? = null,
        val caps: String? = null,
        val disappearingMs: Long = 0,
        val userLocal: NetUserLocal? = null,
        val memberCount: Int = 0,
        val blocked: Boolean = false,
        val announce: Boolean = false,
        val locked: Boolean = false,
        val defaultSub: Boolean = false,
        val selfAdmin: Boolean = false,
        val readOnly: Boolean? = null,
        val sendRole: String? = null,
        val sendLevel: Int? = null,
        val ownLevel: Int? = null,
        /**
         * Einladung in einen Space (Bridge-Link 1.27, spaceinvite.v1, data.CommunityInvites): kein Chat, sondern eine Anfrage im
         * Reiter „Communitys“; [chatId] ist die ID der Einladung (nach dem Annehmen kommt der Space als eigener Chat, die Einladung
         * geht mit NetChatGone). Das Gateway schickt sie nur an Geräte mit Hello.FEATURE_COMMUNITY_INVITES.
         */
        val invite: NetInvite? = null,
        /**
         * In Threads darf ich trotz [readOnly] antworten (Bridge-Link 1.28, threadreplies.v1, networks.NetWriteAccess): Kommentare in
         * der Ankündigungsgruppe einer WhatsApp-Community. Nur zusammen mit readOnly true.
         */
        val threadReplies: Boolean = false,
    ) : Payload()

    /** Bridge → Geräte: Chat entfernt. */
    @Serializable
    @SerialName("net-chat-gone")
    data class NetChatGone(val chatId: String, val reason: String? = null) : Payload()

    /**
     * Bridge → Geräte: ein Kontakt im Netz („Ghost“); [identifiers] etwa „tel:+49…“, [avatar] = Medien-URI der Bridge
     * (das Bild holt die App per NetCommand „avatar“). Info laut Netz, nur wenn es sie liefert (Bridge-Link 1.1, nach
     * NetCommand „ghost_info“): [about] seit [aboutAt], bestätigter Unternehmensname [business], zuletzt online [lastSeen],
     * abgefragt um [infoAt].
     */
    @Serializable
    @SerialName("net-ghost")
    data class NetGhost(
        val ghostId: String,
        val network: String,
        val name: String? = null,
        val avatar: String? = null,
        val identifiers: List<String> = emptyList(),
        val isBot: Boolean = false,
        val about: String? = null,
        val aboutAt: Long = 0,
        val business: String? = null,
        val lastSeen: Long = 0,
        val infoAt: Long = 0,
    ) : Payload()

    /**
     * Bridge → Geräte: ein Ereignis in einem Netz-Chat. [inner] = ein kodierter, schon vorhandener Payload ([Message],
     * [Edit], [Delete], [Reaction], [ChatTimer] …; dessen ID = [eventId]), sonst [notice] (Anruf, nicht unterstützter
     * Inhalt). [fromMe] = vom eigenen Konto (auf dem Handy im Netz oder von einem MeshUp-Gerät, dann mit [txn] = die ID der
     * gesendeten Nachricht – erst dieses Echo heißt „gesendet“). [silent] = nicht benachrichtigen (stumme Chats, Status).
     * [call] = ein Anruf im Netz (Bridge-Link 1.9, call.v1): ein Zustand des Anrufs [NetCall.id], gezeigt in Anrufliste und
     * Chat; ein [notice] daneben ist nur für ältere Versionen gedacht, die [call] nicht kennen.
     */
    @Serializable
    @SerialName("net-ev")
    data class NetEvent(
        val chatId: String,
        val eventId: String,
        val sender: String,
        val at: Long,
        val network: String = "",
        val login: String? = null,
        val fromMe: Boolean = false,
        val txn: String? = null,
        @ByteString val inner: ByteArray? = null,
        val notice: NetNotice? = null,
        val silent: Boolean = false,
        val call: NetCall? = null,
    ) : Payload()

    /**
     * Bridge → Geräte: [reader] hat bis [upTo] gelesen bzw. es wurde zugestellt ([delivered]). [played] (Bridge-Link 1.20,
     * played.v1): genau die Sprachnachricht [upTo] wurde abgespielt – nicht alle davor; ältere Apps nehmen es als „gelesen“.
     * [opened] (Bridge-Link 1.21, viewonce.v1): genau die Einmal-Ansicht [upTo] wurde geöffnet (vom Besitzer: am Handy im Netz
     * bzw. auf einem anderen eigenen Gerät).
     */
    @Serializable
    @SerialName("net-rr")
    data class NetReceipt(
        val chatId: String,
        val reader: String,
        val upTo: String,
        val at: Long = 0,
        val delivered: Boolean = false,
        val played: Boolean = false,
        val opened: Boolean = false,
    ) : Payload()

    /**
     * Bridge → Geräte: Ergebnis einer Sendung ([txn] aus [NetSend]); [deliveredTo] = beim Netz zugestellt an. [at] = wann das
     * Gateway die Meldung von der Bridge bekam (das Netz nennt für Zustellungen keine Zeit); 0 = älteres Gateway.
     */
    @Serializable
    @SerialName("net-ack")
    data class NetAck(
        val chatId: String,
        val ok: Boolean,
        val txn: String? = null,
        val eventId: String? = null,
        val error: NetError? = null,
        val deliveredTo: List<String> = emptyList(),
        val at: Long = 0,
    ) : Payload()

    /** Bridge → Geräte: ein Stück Verlauf eines Chats. */
    @Serializable
    @SerialName("net-bf")
    data class NetBackfill(
        val chatId: String,
        val events: List<NetEvent> = emptyList(),
        val forward: Boolean = false,
        val more: Boolean = false,
    ) : Payload()

    /**
     * Gerät → Bridge: senden. [txn] = ID der Nachricht in MeshUp (Idempotenzschlüssel), [inner] = kodierter Payload
     * ([Message], [Edit], [Delete], [Reaction], [Vote] …). Das Ergebnis kommt als [NetAck] und als Echo [NetEvent].
     */
    @Serializable
    @SerialName("net-send")
    data class NetSend(
        val chatId: String,
        val txn: String,
        @ByteString val inner: ByteArray,
        val login: String? = null,
    ) : Payload()

    /**
     * Gerät → Bridge: gelesen bis [eventId]; das Gateway spiegelt es als [NetReceipt] an die anderen Geräte. [mirrorOnly]
     * (nur mit dem Merkmal `readmirror.v1` des Gateways): ohne Lesebestätigung ins Netz, nur an die eigenen Geräte. [played]
     * (nur mit played.v1): genau die Sprachnachricht [eventId] wurde abgespielt. [opened] (nur mit viewonce.v1): genau die
     * Einmal-Ansicht [eventId] wurde geöffnet.
     */
    @Serializable
    @SerialName("net-read")
    data class NetRead(val chatId: String, val eventId: String, val at: Long = 0, val mirrorOnly: Boolean = false, val played: Boolean = false, val opened: Boolean = false) : Payload()

    /**
     * Gerät → Bridge: Verwaltungsbefehl ([cmd] etwa contacts, resolve_identifier, create_dm, create_group, leave), [args]
     * als JSON-Text. Antwort [NetResult] mit derselben [id].
     */
    @Serializable
    @SerialName("net-cmd")
    data class NetCommand(val id: String, val cmd: String, val args: String? = null) : Payload()

    /**
     * Bridge → Gerät: Antwort auf [NetCommand] bzw. [NetPair] ([id] "net-pair"); [data] als JSON-Text. Mit [id]
     * „file:<Datei-ID>“ meldet das Gateway ein Problem mit einem Medium (etwa media_expired: nicht mehr auf dem Server des
     * Netzes, beim Handy nachfordern) bzw. dass es wieder da ist.
     */
    @Serializable
    @SerialName("net-result")
    data class NetResult(val id: String, val ok: Boolean, val error: NetError? = null, val data: String? = null) : Payload()

    /**
     * Bridge → verbundene Geräte: Fortschritt des Verlaufs („Verlauf wird übertragen …“) – [chatsDone] von [chats] Chats,
     * [messages] Nachrichten bisher; [active] false = fertig (eine Weile kein neuer Verlauf). Flüchtig, kurze Lebensdauer.
     */
    @Serializable
    @SerialName("net-sync")
    data class NetSync(
        val active: Boolean,
        val chats: Int = 0,
        val chatsDone: Int = 0,
        val messages: Long = 0,
        val at: Long = 0,
    ) : Payload()

    /**
     * Gerät → Bridge: Kopplung mit dem Einmalgeheimnis aus dem Kopplungslink (meshup://bridge?…&s=…). Der erste gültige
     * Kontakt bindet das Konto als Besitzer; danach nimmt die Bridge nur noch von dessen Geräten etwas an.
     */
    @Serializable
    @SerialName("net-pair")
    data class NetPair(@ByteString val secret: ByteArray, val name: String = "") : Payload()

    /** Gerät → Bridge: Kopplung aufheben. */
    @Serializable
    @SerialName("net-unpair")
    data class NetUnpair(val at: Long) : Payload()
}

/** Ein Netz der Bridge ([Payload.NetHello]); [caps] als JSON-Text. */
@Serializable
data class NetNetwork(
    val id: String,
    val displayName: String,
    val loginFlows: List<NetLoginFlow> = emptyList(),
    val caps: String? = null,
)

@Serializable
data class NetLoginFlow(val id: String, val name: String, val description: String = "")

/** Fehler der Bridge ([code] siehe docs/bridge-link.md §7 der Bridge, z. B. not_logged_in, too_old, unsupported). */
@Serializable
data class NetError(val code: String, val message: String? = null, val retryable: Boolean = false)

/** Was die App bei einem Login-Schritt anzeigt ([type] qr, code, emoji). */
@Serializable
data class NetLoginDisplay(val type: String, val data: String? = null, val expiresAt: Long = 0)

/**
 * Feld eines Login-Schritts. Beim Cookie-Login (Bridge-Link 1.11) zusätzlich: [required] = ohne diesen Wert geht die
 * Anmeldung nicht, [sources] = woher die App den Wert nehmen kann (eine Quelle genügt). [type] und [name] dürfen dort
 * fehlen (bridgev2 kennt für Cookie-Felder nur die ID).
 */
@Serializable
data class NetLoginField(
    val id: String,
    val type: String = "",
    val name: String = "",
    val description: String? = null,
    val pattern: String? = null,
    val options: List<String> = emptyList(),
    val required: Boolean = false,
    val sources: List<NetLoginFieldSource> = emptyList(),
)

/**
 * Quelle eines Cookie-Felds (Bridge-Link 1.11, wie LoginCookieFieldSource von bridgev2). [type]: cookie (Cookie [name]
 * der Domain [cookieDomain]), local_storage (Schlüssel [name]), request_header bzw. request_body (Kopfzeile bzw. Feld
 * [name] einer Anfrage an eine Adresse, die [requestUrlRegex] trifft), special (eigene Behandlung, [name] mit Namensraum).
 * Unbekannte Arten überliest die App.
 */
@Serializable
data class NetLoginFieldSource(
    val type: String,
    val name: String,
    val cookieDomain: String? = null,
    val requestUrlRegex: String? = null,
)

/** Mitglied eines Netz-Chats ([membership] join, invite, leave …; [role] admin, member). */
@Serializable
data class NetMember(val id: String, val name: String? = null, val membership: String = "join", val role: String? = null)

/**
 * Einladung in einen Space ([Payload.NetChat.invite], Bridge-Link 1.27): [by] = Ghost-ID des Einladenden (fehlt, wenn unbekannt),
 * [byName] = sein Name laut Netz, [at] = wann eingeladen (0 = unbekannt).
 */
@Serializable
data class NetInvite(val by: String? = null, val byName: String? = null, val at: Long = 0)

/**
 * Nutzerbezogener Stand eines Netz-Chats; [mutedUntil] -1 = für immer. [favorite] (Bridge-Link 1.6, favorites.v1): steht in
 * den Favoriten des Netzes – null, solange die Bridge sie nicht kennt (nicht „kein Favorit“).
 */
@Serializable
data class NetUserLocal(
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val mutedUntil: Long = 0,
    val markedUnread: Boolean = false,
    val readUpTo: String? = null,
    val favorite: Boolean? = null,
)

/** Systemhinweis in einem Netz-Chat ([kind] call, system, unsupported …). */
@Serializable
data class NetNotice(val kind: String, val text: String)

/**
 * Anruf in einem Netz-Chat ([Payload.NetEvent.call], Bridge-Link 1.9, call.v1). Jeder Zustand kommt als eigenes Ereignis mit
 * derselben [id] (Anruf-ID des Netzes): [state] ringing (klingelt am Handy), accepted_elsewhere (dort angenommen), rejected,
 * missed, ended (mit [durationMs], soweit bekannt), failed – unbekannte Zustände überliest die App. Wer anruft, steht im
 * Ereignis (sender bzw. fromMe). [startedAt] = Beginn des Klingelns (ms); [elsewhere] = auf einem anderen eigenen Gerät im
 * Netz (meist dem Handy) angenommen bzw. abgelehnt. Seit Stufe 3 (call.v2) klingelt die App über [CallSignal.net] selbst;
 * den Verlauf meldet trotzdem nur die Bridge, mit [here] für Anrufe, die in MeshUp geführt wurden.
 */
@Serializable
data class NetCall(
    val id: String,
    val state: String,
    val video: Boolean = false,
    val group: Boolean = false,
    val startedAt: Long = 0,
    val durationMs: Long = 0,
    val elsewhere: Boolean = false,
    /**
     * In MeshUp angenommen, abgelehnt bzw. aus MeshUp gestartet (Stufe 3, Bridge-Link 1.15 call.v2) – nur für den Verlauf.
     * Bewusst das letzte Feld (Feldreihenfolge im Gateway, payload.js).
     */
    val here: Boolean = false,
)

/**
 * „tippt …“ bzw. „nimmt auf …“ in einem Netz-Chat – Frame NET_SIGNAL (0x32), nur über direkte Verbindungen zwischen Bridge
 * und Geräten. Die vorhandenen TYPING-Frames kennen keine Netz-Chats. Ältere Versionen ignorieren den Frame-Typ.
 */
@Serializable
data class NetSignal(
    val chatId: String,
    val typing: Boolean,
    val user: String? = null,
    val recording: Boolean = false,
    val timeoutMs: Long = 0,
)

/**
 * Online-Status eines Kontakts in einem Netz – Frame NET_PRESENCE (0x33), Bridge → Geräte, nur über direkte Verbindungen
 * (Bridge-Link 1.4, Feature presence.v1). [ghostId] = der Kontakt (Ghost-ID der Bridge); [online] = gerade online, sonst
 * [lastSeen] = zuletzt online (ms; 0 = verborgen bzw. unbekannt); [at] = wann die Bridge es erfahren hat. Weckt nie und
 * wird für schlafende Geräte nicht aufgehoben; ältere Versionen ignorieren den Frame-Typ.
 */
@Serializable
data class NetPresence(
    val ghostId: String,
    val online: Boolean = false,
    val lastSeen: Long = 0,
    val at: Long = 0,
    /** Nur bei [online], wenn das Netz es kennt (Steam): "away" (abwesend) bzw. "busy" (beschäftigt); null = einfach online. */
    val status: String? = null,
    /** Nur bei [online]: was der Kontakt gerade tut, etwa das laufende Spiel (Steam). */
    val activity: String? = null,
)

/**
 * „Jemand schaut in diesen Netz-Chat“ – Frame NET_WATCH (0x34), Gerät → Bridge, nur über direkte Verbindungen. [watching]
 * true wiederholt das Gerät alle 30 s, solange die App im Vordergrund den Chat bzw. seine Info zeigt (oder das Fenster
 * des Computers mit dem Chat fokussiert ist); false, sobald nicht mehr. Das Gateway macht daraus net.cmd presence
 * (Bridge-Link 1.4): Solange jemand hinschaut, ist man im Netz „online“ und sieht den Online-Status des Gegenübers.
 * Ältere Gateways ignorieren den Frame-Typ.
 */
@Serializable
data class NetWatch(val chatId: String, val watching: Boolean)

/**
 * Logische Uhr eines Eintrags im Abgleich ([Payload.OwnGroup], [Payload.OwnBroadcast]): Name des Eintrags und Zeitpunkt
 * seiner letzten Änderung. Unbekannte Namen überliest der Empfänger.
 */
@Serializable
data class OwnClockInfo(val item: String, val at: Long)

/**
 * Ein eigenes Sticker-Paket im Abgleich ([Payload.OwnStickers]): [at] = Uhr seines Bestehens (angelegt bzw. [deleted]),
 * [name]/[publisher] mit Uhr [nameAt], die Sticker-IDs in ihrer Reihenfolge ([items], höchstens data.Stickers.MAX_PER_PACK)
 * mit Uhr [itemsAt] – null heißt jeweils unverändert. [createdAt] nur zur Anzeige der Reihenfolge neuer Pakete.
 */
@Serializable
data class OwnStickerPack(
    val id: String,
    val at: Long,
    val deleted: Boolean = false,
    val name: String? = null,
    val publisher: String? = null,
    val nameAt: Long = 0,
    val items: List<String>? = null,
    val itemsAt: Long = 0,
    val createdAt: Long = 0,
)

/** Favorit im Abgleich ([Payload.OwnStickers]): Sticker [id] (SHA-256, Hex) ist seit [at] Favorit bzw. nicht mehr. */
@Serializable
data class OwnStickerFavorite(val id: String, val at: Long, val favorite: Boolean)

/**
 * Ein Sticker samt Medium – in einem geteilten Paket ([StickerPackFile]) und im Abgleich der eigenen Geräte
 * ([Payload.OwnStickers.stickers]). [id] = SHA-256 des Mediums (Hex; der Empfänger rechnet sie nach), [mime] = image/webp,
 * image/png bzw. application/x-lottie+json, [data] = das Medium – Lottie mit [deflated] gepackt (Deflate, wie bei .tgs um ein
 * Vielfaches kleiner), [still] = Standbild eines Lottie-Stickers (WebP), [emoji] wie in [StickerInfo].
 */
@Serializable
data class StickerData(
    val id: String,
    val mime: String,
    @ByteString val data: ByteArray,
    val deflated: Boolean = false,
    @ByteString val still: ByteArray? = null,
    val emoji: String? = null,
)

/**
 * Paketdatei eines geteilten Sticker-Pakets (data.StickerPacks, CBOR): im Umschlag ([StickerPackShare.data]) bzw. als P2P-Datei
 * ([StickerPackShare.file], Typ application/x-meshup-stickers). [id] = Paket-ID beim Absender, [count] = Zahl aller Sticker;
 * [preview] = nur die ersten Sticker verkleinert (Vorschau der Karte), das ganze Paket kommt dann als Datei.
 */
@Serializable
data class StickerPackFile(
    val id: String,
    val name: String,
    val publisher: String? = null,
    val count: Int = 0,
    val stickers: List<StickerData> = emptyList(),
    val preview: Boolean = false,
)

/**
 * Geteiltes Sticker-Paket ([Payload.Message.stickerPack]): [data] = Paketdatei ([StickerPackFile], CBOR) – passt das ganze
 * Paket in den Umschlag, ist sie es selbst, sonst nur die Vorschau, und das Paket kommt als P2P-Datei [file] (wie Videos).
 */
@Serializable
data class StickerPackShare(
    @ByteString val data: ByteArray,
    val file: FileOffer? = null,
)

/** Kopie der Rundnachricht [master] (ID des Originals) aus der Broadcast-Liste [list], nur in [Payload.Own]. */
@Serializable
data class BroadcastRef(val list: String, val master: String)

/**
 * Ein Eintrag im Pseudonym-Abgleich ([Payload.PseudonymSync]): kodierter Inhalt [inner] in Gruppe [chat]; [from] = Absender
 * (Konto bzw. Pseudonym eines Mitglieds, Hex), null = vom Pseudonym selbst auf einem anderen eigenen Gerät geschickt.
 */
@Serializable
data class PseudonymItem(val chat: String, @ByteString val inner: ByteArray, val from: String? = null)

/** Zustellschlüssel [delivery] eines Pseudonyms auf dem eigenen Gerät [device] (beide 32 Byte). */
@Serializable
data class PseudonymDevice(@ByteString val delivery: ByteArray, @ByteString val device: ByteArray)

/**
 * Mehrgeräte Phase 7: Übergabe eines Pseudonyms an ein anderes eigenes Gerät (Frame PSEUDONYM) – nur über eine direkte
 * Verbindung in der Nähe (WLAN, Bluetooth; Noise mit den Geräteschlüsseln), nie über einen Mesh-Node und nie in Umschlägen.
 *
 * [OFFER]: [pseudonym] mit privatem Schlüssel [privateKey], Name [name], Gruppe [groupId], [createdAt], der Gruppenstand
 * [group] (kodierter Payload.GroupUpdate mit Bildern, Einladungsgeheimnis nur, wenn P Admin ist), [disappearingMs] und
 * die bekannten Zustellschlüssel [devices]. [ACCEPT]: Das andere Gerät hat P (jetzt) und nennt seinen Zustellschlüssel
 * [delivery].
 */
@Serializable
data class PseudonymTransfer(
    val kind: Int,
    @ByteString val pseudonym: ByteArray,
    @ByteString val privateKey: ByteArray? = null,
    val name: String = "",
    val groupId: String = "",
    val createdAt: Long = 0,
    @ByteString val group: ByteArray? = null,
    val disappearingMs: Long = 0,
    val devices: List<PseudonymDevice> = emptyList(),
    @ByteString val delivery: ByteArray? = null,
) {
    companion object {
        const val OFFER = 1
        const val ACCEPT = 2
    }
}

/** Konto-Einstellung im Abgleich ([Payload.OwnSettings]): Name, Wert als Text, logische Uhr. Unbekannte Namen überliest der Empfänger. */
@Serializable
data class OwnSettingInfo(val key: String, val value: String, val at: Long)

/**
 * Ein Umschlag ([envelope], die 16 Byte seiner ID) kam über [via] (letzte Strecke, delivery.DeliveryPath) mit [hops]
 * Weiterreichungen im Kopf – samt dem zufälligen Startwert, den nur der Absender kennt; -1 = unbekannt. Kam er aus dem
 * Postfach eines Mesh-Nodes ([via] = DeliveryPath.MAILBOX), trägt [ack] sein Quittungsgeheimnis (32 Byte, wie in DONE): Der
 * Absender verwirft den Umschlag dann wie nach einer Quittung, statt bis zum nächsten Treffen zu warten. Ältere Versionen
 * überlesen das Feld.
 */
@Serializable
data class RouteInfo(@ByteString val envelope: ByteArray, val via: Int = 0, val hops: Int = -1, @ByteString val ack: ByteArray? = null)

/**
 * Postfach eines Geräts auf einem Mesh-Node (mesh.Mailbox): Ist das Gerät nicht erreichbar, darf der Empfänger dieses Hinweises
 * dort Umschläge an es ablegen. [node] wie in [Payload.Nodes.nodes] („host:port“), [id] = Postfach-Kennung (16 Byte), [label]
 * und [token] (je 16 Byte) = Ablage-Berechtigung nur für diesen Kontakt. Reist nur Ende-zu-Ende-verschlüsselt (Profil,
 * Node-Hinweis); der Node sieht beim Ablegen Kennung, Label und Token, aber nicht, wem sie gehören.
 */
@Serializable
data class MailboxHint(
    val node: String,
    @ByteString val id: ByteArray,
    @ByteString val label: ByteArray,
    @ByteString val token: ByteArray,
    /**
     * Dieses Gerät nimmt in diesem Postfach Sammel-Ablagen an ([Payload.Shared], Blob beim Abholen) – nur dann legt der Absender
     * dort per mbox-fan ab. Ältere Versionen nennen es nicht (false) und bekommen weiter gewöhnliche Umschläge.
     */
    val shared: Boolean = false,
)

/** Medium einer „Einmal ansehen“-Nachricht: genau eins von Foto, Sprachnachricht oder Video (Manifest ohne Vorschaubild). */
@Serializable
data class ViewOnceMedia(
    /** Foto (JPEG). */
    @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    /** Sprachnachricht (Opus in Ogg). */
    @ByteString @Serializable(with = MediaBytesSerializer::class) val audio: ByteArray? = null,
    val audioDurationMs: Int = 0,
    /** Video: nur das Manifest, die Blöcke kommen P2P. */
    val file: FileOffer? = null,
    /**
     * Netz-Chats (Bridge-Link 1.21, viewonce.v1, NetContent.viewLimit): wie oft bzw. wie lange nach dem Öffnen das Netz es
     * zeigt (0 = keine Angabe) – nur zur Anzeige; geöffnet wird in MeshUp immer genau einmal.
     */
    val limitCount: Int = 0,
    val limitMs: Long = 0,
)

/**
 * Angaben zu einem Sticker ([Payload.Message.sticker]); das Medium selbst reist wie ein Foto bzw. als Datei-Angebot.
 * Alles außer dem Kennzeichen ist optional – Empfänger prüfen und rechnen [id] selbst nach (data.Stickers.accept).
 */
@Serializable
data class StickerInfo(
    /** SHA-256 des Mediums (WebP bzw. Lottie-JSON) als Hex, zugleich die Sticker-ID; null = dem Absender unbekannt (Gateway). */
    val id: String? = null,
    /** Emoji(s), die der Sticker ausdrückt (Suche, Chatliste „😀 Sticker“); null = keins. */
    val emoji: String? = null,
    /** Animiert (animiertes WebP bzw. Lottie). */
    val animated: Boolean = false,
    /** Lottie aus einem Netz (Telegram .tgs, WhatsApp .was): Datei-Angebot mit application/x-lottie+json, Standbild als Vorschau. */
    val lottie: Boolean = false,
    /** Sticker-Paket: ID, Name und Ersteller, wie der Absender sie kennt. */
    val packId: String? = null,
    val packName: String? = null,
    val publisher: String? = null,
    /** Beschreibung für Screenreader bzw. als Ersatztext (WhatsApp „accessibilityLabel“, Name eines Discord-Stickers); null = keine. */
    val label: String? = null,
)

/**
 * Eigenes Emoji eines Netzes (Steam-Emoticon, Discord-/Matrix-Emoji) im Text: steht für [start, start + length) in
 * UTF-16-Einheiten des Texts; dort steht [name] (etwa „:steamhappy:“) als Rückfall für ältere Versionen. [image] ist das
 * Bild (PNG, GIF, WebP, APNG; klein, höchstens 256 KiB). Fehlt [image], gilt das Bild des ersten früheren Eintrags derselben
 * Nachricht mit demselben [name] (das Gateway schickt jedes Bild je Nachricht nur einmal). [animated]: das Bild ist animiert.
 */
@Serializable
data class CustomEmoji(
    val start: Int,
    val length: Int,
    val name: String,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
    val animated: Boolean = false,
)

/**
 * Einladung in eine Gruppe bzw. Community eines Netzes ([Payload.Message.groupInvite], Bridge-Link 1.28 groupinvite.v1): [jid] und
 * [code] nur zum Weiterreichen an join_invite, [expiresAt] Ablauf (ms, 0 = unbekannt), [name] der Gruppe, [inviter] = Kennung des
 * Einladenden im Netz, [parent] = Community, [caption] = Text des Einladenden, [thumbnail] = kleines Bild der Gruppe.
 */
@Serializable
data class GroupInviteInfo(
    val jid: String,
    val code: String,
    val expiresAt: Long = 0,
    val name: String? = null,
    val inviter: String? = null,
    val parent: Boolean = false,
    val caption: String? = null,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val thumbnail: ByteArray? = null,
) {
    // Von Hand: [thumbnail] ist ein Array (nach Inhalt vergleichen).
    override fun equals(other: Any?): Boolean = other is GroupInviteInfo && jid == other.jid && code == other.code &&
        expiresAt == other.expiresAt && name == other.name && inviter == other.inviter && parent == other.parent &&
        caption == other.caption && thumbnail.contentEquals(other.thumbnail)

    override fun hashCode(): Int = listOf(jid, code, expiresAt, name, inviter, parent, caption).hashCode() * 31 + thumbnail.contentHashCode()
}

/** Verweis auf einen Beitrag im Feed: Konto des Verfassers (Hex) und seine ID. */
@Serializable
data class FeedRef(val author: String, val id: String)

/**
 * Signatur an einem Feed-Beitrag (data.FeedAuth): [sig] vom Konto des Verfassers – oder von einem seiner Geräte ([signer]),
 * dann mit dessen vom Konto signierter Geräteliste ([list]).
 */
@Serializable
data class FeedSignature(
    @ByteString val sig: ByteArray,
    @ByteString val signer: ByteArray? = null,
    val list: SignedDeviceList? = null,
)

/**
 * Umfrage an einem Feed-Beitrag ([Payload.FeedPost.poll]): 2 bis 6 Antworten, eine Stimme je Konto. [endsAt] = Ende nach der
 * Uhr des Verfassers (0 = ohne Ende); danach nimmt er keine Stimmen mehr an. [multi] = Mehrfachauswahl: Eine Stimme darf
 * mehrere Antworten nennen. [closedAt] = vom Verfasser vorzeitig beendet ([Payload.FeedPollEnd]; 0 = nicht) – als einziges
 * Feld nicht signiert, weil es sich nach dem Posten ändert; wer es fälscht, hält höchstens jemanden vom Abstimmen ab.
 */
@Serializable
data class FeedPoll(val options: List<String>, val endsAt: Long = 0, val multi: Boolean = false, val closedAt: Long = 0)

/** Ein weiteres Foto (JPEG) eines Beitrags ([Payload.FeedPost.images]). */
@Serializable
data class FeedImage(
    @ByteString @Serializable(with = MediaBytesSerializer::class) val bytes: ByteArray,
    val width: Int = 0,
    val height: Int = 0,
)

/** Zahl der Reaktionen mit [emoji] an einem Beitrag ([Payload.FeedStats.reactions]). */
@Serializable
data class FeedReactionCount(val emoji: String, val count: Int)

/** Verfasser eines weitergereichten Kommentars ([Payload.FeedPost.author]): Konto (Hex) und Name, wie ihn der Weiterreichende kennt. */
@Serializable
data class FeedAuthor(
    val key: String,
    val name: String = "",
    /** Kleines Profilbild (JPEG), wie es der Weiterreichende kennt – für Empfänger, bei denen der Verfasser kein Kontakt ist. */
    @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
)

/** Im Feed geteilter Beitrag ([Payload.FeedPost.boost]) als Abbild: Verfasser, Zeit und Inhalt des Originals. */
@Serializable
data class FeedBoost(
    val author: String,
    val name: String = "",
    val id: String,
    val sentAt: Long,
    val text: String? = null,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    val link: LinkPreviewInfo? = null,
    val images: List<FeedImage> = emptyList(),
    /** Video des Originals als Manifest – die Blöcke hält, wer teilt (und der Verfasser). */
    val file: FileOffer? = null,
    /** Signatur des Verfassers des Originals über dessen Felder (data.FeedAuth) – ohne gültige nimmt niemand das Abbild an. */
    val auth: FeedSignature? = null,
    /** Kleines Profilbild des Verfassers (JPEG), wie es der Teilende kennt – für Empfänger, bei denen er kein Kontakt ist. */
    @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
    /** Umfrage des Originals ([Payload.FeedPost.poll]) – Stimmen gehen an dessen Verfasser. */
    val poll: FeedPoll? = null,
    /** Datei-Angebote der Fotos des Originals ([Payload.FeedPost.photos]) – die Dateien hält, wer teilt (und der Verfasser). */
    val photos: List<FileOffer> = emptyList(),
)

@Serializable
data class LinkPreviewInfo(
    val url: String,
    val title: String? = null,
    val description: String? = null,
    /** Kleines JPEG. */
    @ByteString @Serializable(with = MediaBytesSerializer::class) val image: ByteArray? = null,
)

@Serializable
data class LocationInfo(
    val lat: Double,
    val lon: Double,
    val accuracy: Float = 0f,
    /** > 0: Live-Standort bis zu diesem Zeitpunkt. */
    val liveUntil: Long = 0,
    /**
     * Live-Standort als Antwort auf diese Bitte um den Live-Standort ([Payload.Message.locationRequest], ID beim
     * Anfragenden). Ältere Versionen überlesen das; beim Anfragenden gilt jeder Live-Standort des Gegenübers als
     * Antwort auf eine offene Anfrage – mit der ID auch noch, wenn sie dort schon abgelaufen ist.
     */
    val requestId: String? = null,
    /** Name des Ortes (z. B. „Zwinger“) – bisher nur aus Netzen über eine Bridge; ältere Versionen überlesen das. */
    val name: String? = null,
    /** Anschrift des Ortes, wie das Netz sie mitschickt. */
    val address: String? = null,
    /**
     * Beginn eines Live-Standorts in einem Netz über eine Bridge (etwa WhatsApp): [lat]/[lon] sind die Startposition,
     * die weiteren Positionen zeigt nur die App des Netzes – verknüpfte Geräte wie die Bridge bekommen sie nicht.
     */
    val liveInNetwork: Boolean = false,
)

/**
 * Bitte um den Live-Standort ([Payload.Message.locationRequest]): gilt bis [until] (Uhr des Absenders; beim Empfänger
 * zählt die Restlaufzeit ab Empfang wie beim Live-Standort). Antwort: ein Live-Standort mit [LocationInfo.requestId]
 * oder [Payload.LocationRequestAnswer].
 */
@Serializable
data class LocationRequestInfo(val until: Long)

/**
 * Album: gemeinsame ID und Position; der Empfänger zeigt die Teile in dieser Reihenfolge als Raster. [count] = Zahl aller
 * Teile, [videos] = Zahl der Videos darunter (0 = unbekannt bzw. keine). Netze wie WhatsApp kündigen ein Album mit diesen
 * Zahlen an, bevor das erste Bild kommt (Bridge-Link 1.8, album.v1); ältere Versionen überlesen sie.
 */
@Serializable
data class AlbumInfo(val id: String, val index: Int, val count: Int = 0, val videos: Int = 0)

@Serializable
data class PollInfo(
    val options: List<String>,
    /** Mehrere Antworten wählbar. */
    val multiple: Boolean = true,
    /**
     * Ende der Laufzeit in der Uhr des Erstellers; null = läuft, bis er sie beendet. Ab dann stimmt kein Gerät mehr
     * ab (jedes nach seiner Uhr), den Endstand schickt der Ersteller ([Payload.PollClose]). Ältere Versionen
     * überlesen das Feld und zeigen die Umfrage wie bisher.
     */
    val endsAt: Long? = null,
)

/** Eine Stimme im Endstand einer Umfrage ([Payload.PollClose]): wer ([voter], öffentlicher Schlüssel), was und wann. */
@Serializable
data class PollVoteInfo(@ByteString val voter: ByteArray, val choices: List<Int>, val at: Long)

/** Ein Zähler im Stand einer Ankündigung ([Payload.Tally]): so viele haben mit [emoji] reagiert. */
@Serializable
data class TallyCount(val emoji: String, val n: Int)

@Serializable
data class GroupMember(
    val key: ByteArray,
    val name: String,
    /**
     * Mesh-Nodes des Mitglieds, soweit der Admin sie kennt – damit Mitglieder ohne gemeinsamen Node einander erreichen
     * ([eu.threedns.meshup.mesh.NodeHints]). Nie für anonyme Mitglieder.
     */
    val nodes: List<String> = emptyList(),
)

/**
 * Eine Gruppe im Community-Stand ([Payload.CommunityUpdate.groups]): so, wie der Community-Admin sie zuletzt kannte – [admins]
 * bekommen Beitrittsanfragen über die Community, [members] = Zahl der Mitglieder (0 = unbekannt). Format 2: [avatarHash] =
 * Prüfsumme (MediaFiles.avatarHash, 16 Byte) eines kleinen Vorschaubilds der Gruppe (JPEG, höchstens
 * [CommunityCodec.MAX_GROUP_THUMB_BYTES]) für Mitglieder, die nicht in der Gruppe sind; [avatar] = die Bytes dazu, nur bei Änderung
 * und für neue Mitglieder (wie das Bild der Community; nicht signiert, geprüft über den Hash).
 */
@Serializable
data class CommunityGroupInfo(
    val groupId: String,
    val name: String,
    val admins: List<ByteArray> = emptyList(),
    val members: Int = 0,
    val avatarHash: ByteArray? = null,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
)

/**
 * Einladung in eine MeshUp-Community ([Payload.Message.communityInvite], docs/communities-meshup.md „Einladungen“): trägt, was der
 * Community-Link trägt (Community [communityId], Ankündigungsgruppe [announcement], deren Einladungsgeheimnis [secret]; Admin ist
 * der Absender), dazu zum Anzeigen und als Nachweis den signierten Stand der Community [state] (mit Bild) und die Zahl der
 * Mitglieder laut Absender ([members], unsigniert, 0 = unbekannt). Gültig nur, wenn [state] gültig signiert ist (Kette bis zum
 * Gründer) und den Absender als Admin nennt; [until] = Ablauf in der Uhr des Absenders (beim Empfänger zählt die Restlaufzeit ab
 * Empfang). Im Abgleich der eigenen Geräte des Einladenden fehlen [state] und [secret].
 */
@Serializable
data class CommunityInvitation(
    val id: String,
    val communityId: String,
    val announcement: String,
    @ByteString val secret: ByteArray? = null,
    val until: Long,
    val state: Payload.CommunityUpdate? = null,
    val members: Int = 0,
)

/** Manifest einer großen Datei: wer es hat, kann die Blöcke anfordern und entschlüsseln. */
@Serializable
data class FileOffer(
    val fileId: ByteArray,
    val name: String,
    val mime: String,
    val size: Long,
    val chunkSize: Int,
    val key: ByteArray,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val hashes: ByteArray,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val thumbnail: ByteArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Int = 0,
    /**
     * Das Video ist eine Videonotiz (rund im Chat, wie bei WhatsApp): quadratisch, H.264 + AAC in MP4, höchstens 60 s, mit
     * JPEG-Vorschaubild ([eu.threedns.meshup.files.VideoNote]). Ältere Versionen überlesen das Feld und zeigen ein
     * gewöhnliches Video. Netz-Chats: Das Gateway reicht es als NetContent „videoNote“ durch (Bridge-Link 1.12, videonote.v1).
     */
    val videoNote: Boolean = false,
    /**
     * Das Video ist ein GIF (kurz, ohne Ton): im Chat stumm in Schleife, wie bei WhatsApp. Netz-Chats: NetContent-Medium mit
     * gif (WhatsApp, Telegram & Co. schicken GIFs als MP4). Ältere Versionen überlesen das Feld und zeigen ein Video.
     */
    val gif: Boolean = false,
)

/** Wird im Noise-Handshake einer Verbindung ausgetauscht (verschlüsselt). */
@Serializable
data class Hello(
    val name: String,
    val about: String = "",
    val avatarHash: ByteArray? = null,
    val bannerHash: ByteArray? = null,
    /** Ob dieses Gerät Umschläge für andere zwischenspeichert. */
    val relay: Boolean = true,
    val protocol: Int = PROTOCOL_VERSION,
    /** Info nur für Kontakte: leeres [about] heißt dann nicht „gelöscht". */
    val aboutHidden: Boolean = false,
    /**
     * Mehrgeräte: Version der signierten Geräteliste des eigenen Kontos, 0 = keine. Wer eine ältere
     * gespeichert hat, fragt die neue an (FrameType.DEVICES_REQUEST); die Liste selbst bekommen nur
     * Kontakte und Gruppenmitglieder.
     */
    val devices: Long = 0,
    /** Fähigkeiten als Bitfeld ([FEATURE_DEVICE_LISTS] …), 0 = keine bzw. ältere Version. */
    val features: Int = 0,
    /**
     * Mehrgeräte: Konto A, wenn dieses Gerät ein Zweitgerät ist (Geräteschlüssel ≠ A); auf Hauptgeräten fehlt es
     * (D0 = A). Nur ein Hinweis: Kontakte von A fragen daraufhin die Geräteliste an ([devices] = deren Version) und
     * ordnen das Gerät erst nach geprüfter Liste dem Konto zu.
     */
    val account: ByteArray? = null,
) {
    /** Kennt die Gegenseite [feature]? */
    fun supports(feature: Int): Boolean = features and feature == feature

    companion object {
        const val PROTOCOL_VERSION = 1

        /**
         * Gerätelisten (Mehrgeräte Phase 1): versteht FrameType.DEVICES_REQUEST/DEVICES, [Payload.DeviceList]
         * und die Mehrgeräte-Hülle [Payload.MultiDevice].
         */
        const val FEATURE_DEVICE_LISTS = 1

        /**
         * Mehrgeräte Phase 2: versteht die Absender-Hülle eines Zweitgeräts ([Payload.FromDevice]), die Abmeldung
         * [Payload.DeviceLeave] und die Kopplung (FrameType.PAIR, PAIR_DATA).
         */
        const val FEATURE_MULTI_DEVICE = 2

        /**
         * Mehrgeräte Phase 3: Abgleich der eigenen Geräte ([Payload.Own]), Brücke über das Hauptgerät
         * ([Payload.Bridged], [Payload.Own.relay]) und Push-Adressen je Gerät ([Payload.FromDevice.push]).
         */
        const val FEATURE_DEVICE_SYNC = 4

        /**
         * Mehrgeräte Phase 6: Anrufe mit mehreren Geräten je Konto. Der Anrufer klingelt jedes Gerät eines Kontos an, das es
         * versteht (das erste „Annehmen“ gewinnt, die anderen bekommen END mit [CallSignal.REASON_ELSEWHERE]), ordnet Signale
         * von Zweitgeräten ihrem Konto zu, und die eigenen Geräte melden einander ihren Anrufstand
         * ([CallSignal.DEVICE_STATE]) – telefoniert eins, ist das ganze Konto besetzt.
         */
        const val FEATURE_DEVICE_CALLS = 8

        /**
         * Mehrgeräte Phase 7: Gruppenstand mit Uhren im Abgleich ([Payload.OwnGroup]), Broadcast-Listen im Abgleich
         * ([Payload.OwnBroadcast]) und Pseudonyme auf allen eigenen Geräten (Frame PSEUDONYM, [Payload.PseudonymSync]).
         * Ein Pseudonym bekommen nur eigene Geräte, deren Hello das nennt.
         */
        const val FEATURE_DEVICE_GROUPS = 16

        /**
         * Netze über eine Bridge (Plan „MeshUp-Bridges“, P3): versteht die Net*-Payloads ([Payload.NetEvent] …) und den Frame
         * NET_SIGNAL. Nur dann schickt das Gateway sie; Geräte ohne das Merkmal bekommen höchstens Textnachrichten im
         * Kompatibilitätsmodus.
         */
        const val FEATURE_NETWORKS = 32

        /**
         * Anrufe über eine Bridge (WhatsApp …, Stufe 3): versteht [CallSignal.net] und die Gründe
         * [CallSignal.REASON_NET_FAILED] bis [CallSignal.REASON_NO_ANSWER]. Nur solche Geräte bekommen ein OFFER der Bridge –
         * ältere klingelten als „Anruf der Bridge“. Knöpfe und Klingeln richten sich trotzdem nach der Bridge (NetHello
         * „call.v2“ und Fähigkeit „call“ des Chats), nicht nach diesem Merkmal.
         */
        const val FEATURE_NET_CALLS = 64

        /**
         * Gebündelte Net*-Payloads ([Payload.NetBatch]): Das Gateway schickt den Schnappschuss eines Netzes (Chats, Kontakte,
         * Logins) in wenigen Umschlägen statt in tausenden.
         */
        const val FEATURE_NET_BATCH = 128

        /**
         * Signierte Gruppenstände ([Payload.GroupUpdate.auth], [GroupStateCodec]): legt neue Gruppen mit signierter ID an,
         * signiert als Admin jeden Stand und nimmt in solchen Gruppen nur signierte an. Ältere Versionen bleiben Mitglied,
         * ihre Änderungen als Admin übernehmen neuere dort aber nicht – die App weist beim Ernennen darauf hin.
         */
        const val FEATURE_GROUP_SIGNATURES = 256

        /**
         * MeshUp-Communitys (docs/communities-meshup.md): versteht Format 2 des Gruppenstands ([GroupAuthInfo.sig2] –
         * Beschreibung, „nur Admins senden“, Community-Bezug), [Payload.CommunityUpdate], Community-Links und Beitrittsanfragen
         * über eine Community ([Payload.JoinRequest.community]). Ältere Versionen sehen Ankündigungsgruppe und Gruppen der
         * Community als gewöhnliche Gruppen.
         */
        const val FEATURE_COMMUNITIES = 512

        /**
         * Einladungen zu Communitys als Anfrage (docs/communities-meshup.md „Einladungen“): versteht
         * [Payload.Message.communityInvite], [Payload.CommunityInviteAnswer] und [Payload.JoinRequest.invite] – und Einladungen in
         * Matrix-Spaces über eine Bridge (Payload.NetChat.invite, Bridge-Link 1.27): Das Gateway schickt sie nur an Geräte mit
         * diesem Merkmal. Ältere Versionen sehen eine MeshUp-Einladung als Textnachricht mit dem Community-Link.
         */
        const val FEATURE_COMMUNITY_INVITES = 1024

        /**
         * Sammel-Ablage (docs/plan-sender-keys.md Etappe 1): versteht [Payload.Shared] samt Blob aus dem Postfach. Maßgeblich für den
         * Absender ist der Postfach-Hinweis des Geräts ([MailboxHint.shared]) – das Merkmal im Hello sagt es zusätzlich.
         */
        const val FEATURE_SHARED_CONTENT = 2048

        /**
         * Reaktionen und Stimmen in Ankündigungsgruppen (docs/plan-sender-keys.md Etappe 2): Als Admin markiert diese Version ihre
         * Nachrichten ([Payload.Message.tally]) und verteilt den Stand ([Payload.Tally]); als Mitglied schickt sie an Verfasser mit
         * diesem Merkmal nur an die Admins. Gelernt auch aus markierten Nachrichten (ohne direkte Verbindung).
         */
        const val FEATURE_ANNOUNCE_TALLY = 4096

        /** Feed (docs/feeds.md): versteht [Payload.FeedPost], Folgen, „Gefällt mir“ und Kommentare. */
        const val FEATURE_FEEDS = 8192

        /** Was diese Version kann – im Hello und in den Mehrgeräte-Hüllen. */
        const val FEATURES = FEATURE_DEVICE_LISTS or FEATURE_MULTI_DEVICE or FEATURE_DEVICE_SYNC or FEATURE_DEVICE_CALLS or FEATURE_DEVICE_GROUPS or
            FEATURE_NETWORKS or FEATURE_NET_CALLS or FEATURE_NET_BATCH or FEATURE_GROUP_SIGNATURES or FEATURE_COMMUNITIES or
            FEATURE_COMMUNITY_INVITES or FEATURE_SHARED_CONTENT or FEATURE_ANNOUNCE_TALLY or FEATURE_FEEDS
    }
}

/**
 * Erwähnung eines Mitglieds in einem Text ([Payload.Message.mentions], [Payload.Edit.mentions]). [id] = Schlüssel des
 * Mitglieds, wie es in dieser Gruppe auftritt (Konto bzw. Pseudonym, Hex), in Netz-Chats die ID aus NetChat.members
 * (Ghost-ID bzw. Besitzer-ID der Bridge = ich), [ALL] = alle im Chat. [start] und [length] in UTF-16-Einheiten des Texts
 * (wie String-Indizes in Kotlin und JavaScript); der Bereich umfasst das sichtbare „@Name“ samt „@“. Mit Formatierung
 * (util.TextFormat) bezieht er sich auf den Rohtext samt Markierungszeichen.
 */
@Serializable
data class Mention(val id: String, val start: Int, val length: Int) {
    /** Ende des Bereichs – ohne Überlauf: [start] und [length] kommen aus dem Netz (Int.MAX_VALUE ergäbe sonst ein negatives Ende). */
    val end: Int get() = (start.toLong() + length).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    companion object {
        /** „@alle“: erwähnt jedes Mitglied – jede/r bekommt die Benachrichtigung wie bei einer persönlichen Erwähnung. */
        const val ALL = "*"
    }
}

@Serializable
data class LinkProfile(
    val name: String,
    val about: String = "",
    @ByteString @Serializable(with = MediaBytesSerializer::class) val avatar: ByteArray? = null,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val banner: ByteArray? = null,
    /** Nur an bekannte Kontakte: UnifiedPush-Adresse zum Wecken. */
    val pushEndpoint: String? = null,
)

/**
 * Abwesenheit eines Kontos: [from] bis [until] (ms) mit optionalem [text] (höchstens data.Away.MAX_TEXT); beide 0 = nicht (mehr)
 * abwesend. [version] = wann zuletzt geändert – neuere ersetzen ältere.
 */
@Serializable
data class AwayInfo(val from: Long = 0, val until: Long = 0, val text: String = "", val version: Long = 0)

/** „tippt …“; [recording] = nimmt gerade eine Sprachnachricht auf (ältere Versionen zeigen dann „tippt …“). */
@Serializable
data class TypingSignal(val groupId: String? = null, val typing: Boolean, val recording: Boolean = false)

/**
 * Online-Status über direkte Verbindungen: [active] = App gerade geöffnet. [lastActiveAgoMs] =
 * wie lange das her ist — relativ, damit falsch gehende Uhren nicht stören; null = verborgen.
 */
@Serializable
data class PresenceSignal(val active: Boolean, val lastActiveAgoMs: Long? = null)

/** Info nach dem Handshake (FrameType.ABOUT): [hidden] = darf sie nicht sehen – ein leeres [about] heißt dann nicht „gelöscht“. */
@Serializable
data class AboutSignal(val about: String = "", val hidden: Boolean = false)

object Codec {
    val cbor = Cbor { ignoreUnknownKeys = true }

    fun encodePayload(payload: Payload): ByteArray = cbor.encodeToByteArray(Payload.serializer(), payload)
    fun decodePayload(bytes: ByteArray): Payload = cbor.decodeFromByteArray(Payload.serializer(), bytes)
}

/**
 * Passt ein Inhalt in einen Umschlag ([Envelope.MAX_SIZE])? Gezählt wird die echte Kodierung, nicht die
 * Größe der Datei: CBOR legt ByteArrays (Bilder, Sprachnachrichten) als Liste einzelner Zahlen ab, jedes
 * Byte kostet dort ein bis zwei – ein JPEG im Mittel das 1,8-Fache. Ein Foto mit 700 KB passt deshalb nicht
 * in 768 KB. Das Format bleibt vorerst so, sonst könnten ältere Versionen solche Nachrichten nicht mehr lesen;
 * lesen kann die App schon den kompakten Byte-String ([MediaBytesSerializer], Schritt 1 von 2).
 */
object PayloadBudget {
    /**
     * Spielraum für Felder, die sich bis zum Versiegeln noch ändern können (Zeitstempel, Restlaufzeit), und für die
     * Mehrgeräte-Hüllen um den Inhalt: Absender-Hülle eines Zweitgeräts samt Geräteliste und Push-Adresse, Abgleich an die
     * eigenen Geräte mit den Konten, an die das Hauptgerät weiterreicht (Payload.Own). 4 KB von 768 KB – kaum sichtbar.
     */
    const val RESERVE = 4096

    fun fits(payload: Payload): Boolean = fitsEncoded(Codec.encodePayload(payload).size)

    fun fitsEncoded(encodedSize: Int): Boolean = EnvelopeCrypto.sealedSize(encodedSize) + RESERVE <= Envelope.MAX_SIZE
}

/**
 * Anruf-Signalisierung, nur über direkte Verbindungen. Ältere Versionen kennen [video] und die
 * Video-Typen nicht: Das Feld überlesen sie, unbekannte Typen ignorieren sie — ein Videoanruf
 * wird mit ihnen zum Sprachanruf.
 *
 * Gruppenanrufe (nur Ton) laufen als Vollvermaschung: Jeder Teilnehmer schickt seinen Ton an jeden.
 * Dafür gibt es [INVITE], [JOIN], [PRESENT] und [LEAVE]; RINGING und REJECT gelten auch dort.
 * Ältere Versionen ignorieren die neuen Typen – bei ihnen klingelt es dann einfach nicht.
 *
 * Wechsel zu Video mitten im 1:1-Anruf: [VIDEO_REQUEST], [VIDEO_ACCEPT] und [VIDEO_DECLINE] – nur, wenn die Gegenseite in
 * OFFER bzw. ACCEPT [upgrade] gesagt hat. Signale gehen nur an das Gerät, das im Anruf ist (docs/call-link.md §4).
 *
 * Mehrgeräte (Hello.FEATURE_DEVICE_CALLS): Signale kommen von Geräten, Teilnehmer sind Konten – [members] und
 * [invited] nennen weiter Konten. Der Anrufer klingelt jedes Gerät des Kontos an; wer zuerst annimmt, gewinnt, die
 * übrigen bekommen END mit [REASON_ELSEWHERE] (abgelehnt: [REASON_DECLINED_ELSEWHERE], besetzt: [REASON_BUSY]). Die
 * eigenen Geräte melden einander ihren Anrufstand mit [DEVICE_STATE].
 */
@Serializable
data class CallSignal(
    val callId: String,
    val type: Int,
    val reason: Int = 0,
    /** OFFER: Videoanruf. ACCEPT: Angerufener kann Video (fehlt bei älteren Versionen). */
    val video: Boolean = false,
    /** Gruppenanruf: die Gruppe. */
    val groupId: String? = null,
    /** INVITE/PRESENT: wer laut Absender gerade im Anruf ist (Schlüssel, Absender eingeschlossen). */
    val members: List<String>? = null,
    /** INVITE: wer außerdem eingeladen ist und noch nicht angenommen hat. */
    val invited: List<String>? = null,
    /** JOIN/PRESENT im Gruppen-Videoanruf: meine Kamera (bzw. mein geteilter Bildschirm) sendet gerade. */
    val camera: Boolean = false,
    /**
     * INVITE: ausdrücklich (erneut) eingeladen, während der Anruf schon läuft – es klingelt auch bei dem, der ihn verlassen
     * oder abgelehnt hat. Ältere Versionen überlesen es (dort klingelt es dann nicht noch einmal).
     */
    val again: Boolean = false,
    /**
     * Anruf über eine Bridge (WhatsApp …, Stufe 3, [Hello.FEATURE_NET_CALLS]): Bezug auf den Netz-Chat. Die Bridge B ist dann
     * das Gerät der Gegenseite, das Gegenüber ein Kontakt im Netz. Die Bridge schickt es in jedem Signal, die App in jedem
     * Signal eines Netz-Anrufs (das Gateway wählt danach die Bridge). Kam als letztes Feld dazu (danach nur [upgrade]); ältere
     * Versionen überlesen es.
     */
    val net: NetCallRef? = null,
    /**
     * OFFER und ACCEPT eines 1:1-Anrufs: Der Absender versteht den Wechsel zu Video mitten im Anruf ([VIDEO_REQUEST],
     * [VIDEO_ACCEPT], [VIDEO_DECLINE]). Nur dann bietet die Gegenseite im Sprachanruf „Video“ an – ältere Versionen ignorieren
     * die Typen, ohne das Feld gäbe es kein Angebot. Die Bridge setzt es, wenn der Anruf im Netz Video kann. Die App setzt es
     * außerdem in RESUME (falls das ACCEPT verloren ging) und im Gruppenanruf in INVITE, JOIN und PRESENT (Kamera einschalten
     * macht dort ohne Rückfrage einen Gruppen-Videoanruf, wenn alle es können). Neues letztes Feld nach [net].
     */
    val upgrade: Boolean = false,
) {
    companion object {
        const val OFFER = 1
        const val RINGING = 2
        const val ACCEPT = 3
        const val REJECT = 4
        const val END = 5

        /** Eigene Kamera sendet wieder bzw. nicht mehr ([reason]: aus oder nur pausiert). */
        const val VIDEO_ON = 6
        const val VIDEO_OFF = 7

        /** Bitte um ein Schlüsselbild, z. B. nach einer Lücke im Bild. */
        const val KEYFRAME = 8

        /** Bilder kommen mit wachsender Verzögerung an: bitte die Bitrate senken. */
        const val VIDEO_SLOW = 9

        /**
         * Nach einer Unterbrechung (neue Verbindung): Ich bin noch in diesem Anruf, [reason] = mein Stand
         * ([STATE_WAITING] oder [STATE_CONNECTED]). Wer den Anruf nicht (mehr) hat, antwortet mit END.
         * Ältere Versionen ignorieren es.
         */
        const val RESUME = 10

        /** Einladung in einen Gruppenanruf ([groupId], [members], [invited]). Antwort: RINGING oder REJECT. */
        const val INVITE = 11

        /** Ich bin jetzt im Gruppenanruf – geht an alle Mitglieder. Wer schon drin ist, antwortet mit [PRESENT]. */
        const val JOIN = 12

        /**
         * Ich bin im Gruppenanruf: Antwort auf JOIN, nach einer neuen Verbindung und alle 30 s als Lebenszeichen an
         * Mitglieder, die nicht teilnehmen (damit sie noch beitreten können). Wer den Anruf verlassen hat, antwortet mit LEAVE.
         */
        const val PRESENT = 13

        /** Ich habe den Gruppenanruf verlassen. */
        const val LEAVE = 14

        /**
         * Mehrgeräte (Hello.FEATURE_DEVICE_CALLS), nur zwischen den eigenen Geräten: mein Anrufstand. [reason] =
         * [DEVICE_IDLE], [DEVICE_BUSY] (ich telefoniere in [callId] – das ganze Konto ist besetzt; klingelt es hier für
         * denselben Anruf, verstummt es) oder [DEVICE_DECLINED] (ich habe [callId] abgelehnt – hier auch nicht mehr klingeln).
         * Ältere Versionen ignorieren den Typ.
         */
        const val DEVICE_STATE = 15

        /**
         * 1:1-Sprachanruf: Ich möchte zu Video wechseln. Meine Kamera läuft hier schon als Vorschau, das Bild geht erst nach
         * [VIDEO_ACCEPT] hinaus. Ohne Antwort verfällt die Anfrage nach 30 s (dann [VIDEO_DECLINE] mit [UPGRADE_EXPIRED]).
         * Wer selbst gerade fragt und so eine Anfrage bekommt, wertet sie als Annahme. Nur an Gegenseiten, die [upgrade]
         * gesagt haben; ältere Versionen ignorieren den Typ.
         */
        const val VIDEO_REQUEST = 16

        /**
         * Angenommen: Ab jetzt läuft der Anruf auf beiden Seiten als Videoanruf ([video] = true), der Annehmende schaltet
         * seine Kamera ein; danach wie gewohnt [VIDEO_ON]/[VIDEO_OFF]. Mehrfach bzw. bei schon laufendem Video: nichts Neues.
         */
        const val VIDEO_ACCEPT = 17

        /** Nicht gewechselt, es bleibt beim Ton; [reason] = [UPGRADE_DECLINED], [UPGRADE_WITHDRAWN] oder [UPGRADE_EXPIRED]. */
        const val VIDEO_DECLINE = 18

        /**
         * Ich halte den Anruf: Android hat ihn angehalten, weil ich ein anderes Gespräch angenommen habe (Telefon, andere
         * App). Von mir kommt bis [UNHOLD] weder Ton noch Bild, ich höre nichts. Im Gruppenanruf mit [groupId] an alle
         * Teilnehmer. Ältere Versionen ignorieren den Typ – bei ihnen ist es dann einfach still.
         */
        const val HOLD = 19

        /** Ich bin zurück im Anruf ([HOLD] vorbei). */
        const val UNHOLD = 20

        const val REASON_DECLINED = 0

        /** REJECT: besetzt. END (Mehrgeräte): Ein anderes Gerät des angerufenen Kontos ist besetzt – also das ganze Konto. */
        const val REASON_BUSY = 1

        /**
         * END an die übrigen angeklingelten Geräte eines Kontos (Mehrgeräte): Ein anderes Gerät hat angenommen bzw. ist dem
         * Gruppenanruf beigetreten. Ältere Versionen sehen ein gewöhnliches END.
         */
        const val REASON_ELSEWHERE = 2

        /** END an die übrigen angeklingelten Geräte eines Kontos (Mehrgeräte): Ein anderes Gerät hat abgelehnt. */
        const val REASON_DECLINED_ELSEWHERE = 3

        /** REJECT/END eines Netz-Anrufs: Netz bzw. Bridge konnte nicht verbinden; Einzelheit in [NetCallRef.error]. */
        const val REASON_NET_FAILED = 4

        /** REJECT/END eines Netz-Anrufs: Die Anruffunktion der Bridge ist nicht erreichbar (Ersatz-Ablehnung des Gateways). */
        const val REASON_NET_UNAVAILABLE = 5

        /** END eines Netz-Anrufs: Das Gegenüber im Netz hat nicht abgenommen. */
        const val REASON_NO_ANSWER = 6

        /** DEVICE_STATE: frei, telefoniert gerade, hat eben abgelehnt. */
        const val DEVICE_IDLE = 0
        const val DEVICE_BUSY = 1
        const val DEVICE_DECLINED = 2

        /** RESUME: Es klingelt noch bzw. das Gespräch läuft. */
        const val STATE_WAITING = 0
        const val STATE_CONNECTED = 1

        /** VIDEO_OFF: Kamera ausgeschaltet bzw. nur pausiert (Anrufbildschirm verlassen, Bluetooth). */
        const val REASON_CAMERA_OFF = 0
        const val REASON_PAUSED = 1

        /** VIDEO_DECLINE: vom Angefragten abgelehnt, vom Anfragenden zurückgezogen bzw. abgelaufen (30 s ohne Antwort). */
        const val UPGRADE_DECLINED = 0
        const val UPGRADE_WITHDRAWN = 1
        const val UPGRADE_EXPIRED = 2
    }
}

/**
 * Bezug eines Anrufsignals auf einen Anruf über eine Bridge ([CallSignal.net], Stufe 3 „Bridge in der Mitte“): Für die App ist
 * die Bridge B die Gegenstelle (Signale und Ton gehen wie bei jedem 1:1-Anruf an B), das Gegenüber ist ein Kontakt im Netz.
 * Feldnamen und Bedeutung wie `meshcall.NetRef` der Bridge (pkg/meshcall/signal.go, Testvektoren signal_vectors.json).
 *
 * [chatId] = Chat-ID im Gateway („!…:bridge.meshup.invalid“, ConversationEntity.remoteChatId); die Bridge schreibt sie immer,
 * auch leer – deshalb wird sie auch hier immer kodiert, gelesen wird sie tolerant (fehlt sie, ist sie leer).
 * [callId] = Anruf-ID des Netzes (eingehend im OFFER, ausgehend ab RINGING), [login] = eigener Login im Netz, [sender] =
 * Ghost-ID des Anrufers (eingehend), [name] = Anzeigename, falls der Chat noch unbekannt ist, [network] etwa „whatsapp“,
 * [error] = Einzelheit zu [CallSignal.REASON_NET_FAILED] ([ERROR_PRIVACY] …), [where] = bei END mit
 * [CallSignal.REASON_ELSEWHERE] bzw. [CallSignal.REASON_DECLINED_ELSEWHERE], wo angenommen bzw. abgelehnt wurde
 * ([WHERE_PHONE], [WHERE_MESHUP]), [group] = Gruppenanruf des Netzes (Stufe 4; bis dahin abgelehnt).
 */
@Serializable
data class NetCallRef(
    @EncodeDefault val chatId: String = "",
    val callId: String? = null,
    val login: String? = null,
    val sender: String? = null,
    val name: String? = null,
    val network: String? = null,
    val error: String? = null,
    val where: String? = null,
    val group: Boolean = false,
) {
    companion object {
        /** Am Handy (in der App des Netzes) angenommen bzw. abgelehnt. */
        const val WHERE_PHONE = "phone"

        /** Auf einem anderen MeshUp-Gerät angenommen. */
        const val WHERE_MESHUP = "meshup"

        /** Einzelheiten zu [CallSignal.REASON_NET_FAILED]; Netze können auch „server:<code>“ o. Ä. liefern. */
        const val ERROR_PRIVACY = "privacy"
        const val ERROR_NOT_ON_NETWORK = "not_on_network"
        const val ERROR_UNSUPPORTED = "unsupported"
        const val ERROR_MEDIA = "media"
        const val ERROR_BUSY_HERE = "busy_here"
        const val ERROR_RATE_LIMITED = "rate_limited"
        const val ERROR_TIMEOUT = "timeout"
        const val ERROR_FAILED = "failed"
    }
}
