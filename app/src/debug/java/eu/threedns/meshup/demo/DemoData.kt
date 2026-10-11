package eu.threedns.meshup.demo

import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.VoiceWaveform
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.MyProfile
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.ThemeMode
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.GroupBanEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.data.db.StoryViewEntity
import eu.threedns.meshup.delivery.DeliveryPath
import eu.threedns.meshup.demo.DemoImages.Motif
import eu.threedns.meshup.demo.DemoImages.Scene
import eu.threedns.meshup.networks.NetIds
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Nur Debug-Builds: Demodaten für Bildschirmfotos (Landingpage, Store) – erfundene Kontakte, Gruppen, Verläufe über
 * mehrere Tage, Fotos, Sprachnachrichten, Reaktionen, Umfrage, Standorte, Status und Anrufliste, auf Deutsch oder
 * Englisch. Alles geht über die DAOs der App, so ist es genauso konsistent wie echte Daten; gesendet wird nichts
 * (keine Umschläge, keine Vorstellung bei den erfundenen Kontakten).
 *
 * Wiederholbar: Schlüssel, Gruppen- und Nachrichten-IDs sind aus festen Namen abgeleitet (sehen zufällig aus, sind
 * aber bei jeder Runde gleich). Ein neuer Lauf räumt zuerst die Demodaten des letzten weg – auch die der anderen
 * Sprache – und legt sie neu an; andere Chats bleiben unberührt. Uhrzeiten beziehen sich auf „heute 09:41“ (wie die
 * Uhr im Demo-Modus der Statusleiste), ist es noch früher, auf jetzt.
 *
 * Auslösen per adb, siehe [DemoDataReceiver].
 */
class DemoData(private val c: AppContainer) {
    private val db = c.db
    private val media: MediaFiles = c.media
    private val me = c.myKey

    /** Zwei Sprachen: [de] oder Englisch. */
    private var de = true
    private fun tr(german: String, english: String) = if (de) german else english

    private lateinit var res: Resources

    /** Bezugszeit: heute 09:41, höchstens jetzt. */
    private var reference = 0L
    private var nine41 = 0L

    // ------------------------------------------------------------------ Personen

    private class Person(
        val slot: String,
        val de: String,
        val en: String,
        val aboutDe: String,
        val aboutEn: String,
        val motif: Motif? = null,
        val from: Int = 0,
        val to: Int = 0,
        /** Banner im Profil (3:1). */
        val banner: Scene? = null,
    )

    private val people = listOf(
        Person("lena", "Lena Hoffmann", "Emma Clarke", "Immer unterwegs 🌍", "Always on the move 🌍", Motif.SUN_HILLS, 0xFFFF8A65.toInt(), 0xFF8E24AA.toInt(), Scene.ALPINE_DAY),
        Person("jonas", "Jonas Weber", "Noah Turner", "Radfahren, Kaffee, Code ☕", "Cycling, coffee, code ☕", Motif.PEAK, 0xFF4FC3F7.toInt(), 0xFF1565C0.toInt(), Scene.FOREST_FOG),
        Person("sophie", "Sophie Krüger", "Olivia Bennett", "Lieber Meer als mehr 🌊", "Salt in the air 🌊", Motif.WAVES, 0xFF26C6DA.toInt(), 0xFF00695C.toInt(), Scene.BEACH),
        Person("mehmet", "Mehmet Yılmaz", "Liam Patel", "Bei der Arbeit", "At work"),
        Person("clara", "Clara Neumann", "Grace Miller", "📚✨", "📚✨", Motif.FLOWER, 0xFFF48FB1.toInt(), 0xFFAD1457.toInt()),
        Person("lukas", "Lukas Schmidt", "Ethan Brooks", "Verfügbar", "Available"),
        Person("paul", "Paul Fischer", "Lucas Reed", "🎸 Proberaum Do 19 Uhr", "🎸 Rehearsal Thu 7 pm", Motif.PLANET, 0xFF7986CB.toInt(), 0xFF283593.toInt()),
        Person("mia", "Mia Wagner", "Chloe Adams", "Hallo! Ich benutze MeshUp.", "Hey there! I'm using MeshUp."),
        Person("ben", "Ben Richter", "Jack Wilson", "🏃", "🏃", Motif.LEAF, 0xFF9CCC65.toInt(), 0xFF2E7D32.toInt()),
        Person("mama", "Mama", "Mom", "❤️", "❤️", Motif.BOKEH, 0xFFFFB74D.toInt(), 0xFFE65100.toInt()),
        Person("papa", "Papa", "Dad", "", ""),
        Person("tom", "Tom Becker", "Ryan Cooper", "", ""),
        Person("nina", "Nina Schulz", "Hannah Price", "🌙", "🌙", Motif.MOON, 0xFF9575CD.toInt(), 0xFF311B92.toInt()),
    )

    /** Schlüssel je Platz; [peerKey] ersetzt den von „jonas“ – dann ist er die echte zweite Instanz (Anrufe). */
    private val keys = HashMap<String, String>()
    private fun key(slot: String) = keys.getValue(slot)
    private fun name(slot: String) = people.first { it.slot == slot }.let { if (de) it.de else it.en }

    private fun demoKey(slot: String) = Crypto.sha256("meshup-demo/contact/$slot".toByteArray()).toHex()
    private fun demoGroup(slot: String) = UUID.nameUUIDFromBytes("meshup-demo/group/$slot".toByteArray()).toString()
    private fun demoId(what: String) = UUID.nameUUIDFromBytes("meshup-demo/$what".toByteArray()).toString()

    private val groupSlots = listOf("hiking", "family", "band", "neighbors")

    // ------------------------------------------------------------------ Ablauf

    /** Legt die Demodaten an; [theme] = ThemeMode oder null (unverändert). */
    suspend fun seed(lang: String, peerKey: String?, theme: Int?) {
        de = !lang.startsWith("en")
        val locale = if (de) Locale.GERMANY else Locale.US
        res = c.app.createConfigurationContext(Configuration(c.app.resources.configuration).apply { setLocale(locale) }).resources
        val now = System.currentTimeMillis()
        nine41 = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 41)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        reference = minOf(now, nine41)
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        peerKey?.takeIf { it.length == 64 && it != me }?.let { keys["jonas"] = it }

        clear(peerKey)
        if (keys["jonas"] != demoKey("jonas")) peerFile.writeText(key("jonas"))
        profile(theme)
        contacts()
        chats()
        calls()
        stories()
        ids["lena"] = key("lena")
        ids["jonas"] = key("jonas")
        ids["sophie"] = key("sophie")
        Log.i(TAG, "Demodaten angelegt (${if (de) "de" else "en"}${if (peerKey != null) ", Jonas = zweite Instanz" else ""})")
        Log.i(TAG, "Demo-IDs: " + ids.entries.joinToString(" ") { "${it.key}=${it.value}" })
    }

    /**
     * Eine Nachricht mit allen Formaten wie bei WhatsApp (fett, kursiv, durchgestrichen, Code, Monospace, Zitat, Listen,
     * Link) von Lena, dazu eine formatierte Antwort – für Bildschirmfotos der Formatierung. Braucht die Demodaten.
     */
    suspend fun formatSample(lang: String) {
        de = !lang.startsWith("en")
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        val lena = key("lena")
        if (db.conversations().get(lena) == null) {
            Log.w(TAG, "Formatbeispiel: erst Demodaten anlegen")
            return
        }
        val now = System.currentTimeMillis()
        val sample = demoId("format/$now")
        val text = tr(
            "*Packliste* fürs Wochenende 🏕️\n- _Zelt_ und Schlafsack\n- ~Gaskocher~ Spirituskocher\n1. Treffpunkt `Gleis 4`, *7:30 Uhr*\n" +
                "> Wetter: _sonnig_, nachts 8 °C\n```Route: B12 → Seeufer```\nMehr unter *3dns.eu*",
            "*Packing list* for the weekend 🏕️\n- _Tent_ and sleeping bag\n- ~Gas stove~ spirit stove\n1. Meet at `platform 4`, *7:30 am*\n" +
                "> Weather: _sunny_, 8 °C at night\n```Route: B12 → lakeside```\nMore at *3dns.eu*",
        )
        // Ungelesen – die Benachrichtigung zeigt sie formatiert, ohne Markierungszeichen.
        message(lena, lena, now - 2 * minute, text = text, read = false) { it.copy(id = sample) }
        val reply = demoId("format/$now/reply")
        message(lena, null, now - minute, text = tr("*Super!* Ich bring ~Kaffee~ _Tee_ mit.", "*Great!* I'll bring ~coffee~ _tea_."), status = MessageStatus.READ) {
            it.copy(id = reply, replyToId = sample)
        }
        db.conversations().setLast(lena, reply, now - minute)
        c.notifier.notifyConversation(lena)
        Log.i(TAG, "Formatbeispiel angelegt: lena=$lena")
    }

    /**
     * Ein ungelesenes Foto mit Bildunterschrift von Lena (bzw. [from]) – für die Benachrichtigung mit Bild (aufgeklappt groß,
     * die Bildunterschrift darunter). [daysAgo] > 0: so alt – der Chat rückt dann nicht unter die letzten Chats, bleibt aber
     * als Unterhaltung der Benachrichtigung im Teilen-Menü (zwischengespeicherter Shortcut). Braucht die Demodaten.
     */
    suspend fun photoSample(lang: String, from: String = "lena", daysAgo: Int = 0) {
        de = !lang.startsWith("en")
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        val chat = key(from)
        if (db.conversations().get(chat) == null) {
            Log.w(TAG, "Fotobeispiel: erst Demodaten anlegen (bzw. kein Chat mit $from)")
            return
        }
        val now = System.currentTimeMillis() - daysAgo * 24 * 3600_000L
        // Eigene ID (wie beim Formatbeispiel): Die fortlaufenden beginnen je Aufruf neu und gäbe es schon.
        val id = demoId("photo/$now")
        val bitmap = DemoImages.scene(Scene.LAKE_SUNSET, 1600, 1200, (now % 1000).toInt())
        val bytes = DemoImages.jpeg(bitmap, 86)
        message(chat, chat, now, MessageKind.IMAGE, tr("Abendstimmung am See 🌅", "Sunset at the lake 🌅"), read = false) { m ->
            m.copy(id = id, mediaPath = media.saveMessageImage(id, bytes), mediaWidth = bitmap.width, mediaHeight = bitmap.height)
        }
        db.conversations().setLast(chat, id, now)
        c.notifier.notifyConversation(chat)
        Log.i(TAG, "Fotobeispiel angelegt: $from=$chat")
    }

    /**
     * Bilder in Benachrichtigungen nachstellen (nach den Demodaten): [from] (Standard Mehmet, ohne Profilbild) schreibt,
     * ohne dass sein Bild da ist – die Benachrichtigung zeigt Initialen; Jonas reagiert auf eine eigene Nachricht (mit
     * Bild). [afterMs] später kommt das Bild von [from] an (wie ein vom Gateway geholtes; wer keins hatte, bekommt eins) –
     * die Benachrichtigung baut sich still mit dem Foto neu.
     */
    suspend fun notifyAvatarsSample(lang: String, from: String, afterMs: Long) {
        de = !lang.startsWith("en")
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        val sender = key(from)
        val jonas = key("jonas")
        val contact = db.contacts().get(sender)
        val own = db.messages().latestForNotification(jonas, 20).firstOrNull { it.outgoing && !it.deleted }
        if (contact == null || own == null || db.conversations().get(sender) == null) {
            Log.w(TAG, "Bilder in Benachrichtigungen: erst Demodaten anlegen (bzw. kein Chat mit $from)")
            return
        }
        val bytes = contact.avatarPath?.let { runCatching { File(it).readBytes() }.getOrNull() }
            ?: DemoImages.jpeg(DemoImages.avatar(Motif.LEAF, 0xFF9CCC65.toInt(), 0xFF2E7D32.toInt(), seed = from.hashCode()))
        contact.avatarPath?.let { File(it).delete() }
        db.contacts().upsert(contact.copy(avatarPath = null, avatarHash = null))
        val now = System.currentTimeMillis()
        val id = demoId("avatar/$now")
        message(sender, sender, now, text = tr("Bin gleich da 🚲", "On my way 🚲"), read = false) { it.copy(id = id) }
        db.conversations().setLast(sender, id, now)
        c.notifier.notifyConversation(sender)
        c.notifier.notifyReaction(jonas, jonas, "❤️", own.text ?: "", own.id)
        Log.i(TAG, "Bilder in Benachrichtigungen: $from ohne Bild, Reaktion von Jonas")
        kotlinx.coroutines.delay(afterMs)
        val (path, hash) = media.saveAvatar(sender, bytes)
        db.contacts().upsert(db.contacts().get(sender)!!.copy(avatarPath = path, avatarHash = hash))
        Log.i(TAG, "Bilder in Benachrichtigungen: Bild von $from ist da")
    }

    /**
     * Sprachnachrichten in allen Zuständen für Bildschirmfotos der Sprachblase: bei Lena eine eigene, die sie abgespielt
     * hat (blaues Mikrofon), eine abgespielte von ihr und eine eigene, die sie noch nicht gehört hat (graues Mikrofon); in
     * den Wanderfreunden eine ungehörte von Jonas (grün), eine abgespielte von Sophie und eine eigene, die alle gehört
     * haben. Alle mit echtem Ton (WAV), damit sie sich abspielen lassen. Braucht die Demodaten.
     */
    suspend fun voiceSample(lang: String) {
        de = !lang.startsWith("en")
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        val lena = key("lena")
        val hiking = demoGroup("hiking")
        if (db.conversations().get(lena) == null || db.conversations().get(hiking) == null) {
            Log.w(TAG, "Sprachbeispiel: erst Demodaten anlegen")
            return
        }
        val now = System.currentTimeMillis()
        // Eigener Nummernkreis: Die IDs der Demodaten (1, 2, …) sind schon vergeben.
        counters[lena] = 900
        counters[hiking] = 900
        voice(lena, null, now - 9 * minute, 7, seed = 21, played = true, recipients = listOf(lena), audio = true, opened = setOf(lena))
        voice(lena, lena, now - 6 * minute, 12, seed = 22, played = true, audio = true)
        voice(lena, null, now - 2 * minute, 4, seed = 23, played = true, recipients = listOf(lena), audio = true)
        finish(lena)
        val members = listOf("lena", "jonas", "sophie", "mehmet", "clara").map { key(it) }
        voice(hiking, key("sophie"), now - 8 * minute, 9, seed = 24, played = true, audio = true)
        voice(hiking, null, now - 5 * minute, 6, seed = 25, played = true, recipients = members, audio = true, opened = members.toSet())
        voice(hiking, key("jonas"), now - 3 * minute, 16, seed = 26, played = false, audio = true)
        finish(hiking)
        Log.i(TAG, "Sprachbeispiel angelegt: lena=$lena hiking=$hiking")
    }

    /**
     * Threads (data.Threads) in den Wanderfreunden: an Sophies „Treffpunkt für Samstag 📍“ vier Antworten (zwei davon ungelesen,
     * eine echte Antwort im Thread), an Jonas' „Wer kommt am Samstag mit?“ eine eigene. Zeigt die Zusammenfassung unter der
     * Wurzel, die Thread-Ansicht und „Threads“ im Menü. Braucht die Demodaten.
     */
    suspend fun threadSample(lang: String) {
        de = !lang.startsWith("en")
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        val g = demoGroup("hiking")
        // Wurzeln wie in [hiking] angelegt: 4. Nachricht (Treffpunkt) und 8. (Abstimmung).
        val meeting = demoId("msg/$g/4")
        val vote = demoId("msg/$g/8")
        if (db.messages().get(meeting) == null || db.messages().get(vote) == null) {
            Log.w(TAG, "Threadbeispiel: erst Demodaten anlegen")
            return
        }
        counters[g] = 950
        // Zeiten wie in [seed]: „heute 9:41“ als Bezug.
        val now = System.currentTimeMillis()
        nine41 = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 41)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        reference = minOf(now, nine41)
        val keys = listOf("lena", "jonas", "sophie", "mehmet", "clara").map { key(it) }
        fun inThread(root: String, reply: String, fallback: Boolean): (MessageEntity) -> MessageEntity = { it.copy(threadRootId = root, replyToId = reply, replyFallback = fallback) }
        val m1 = message(g, key("mehmet"), at(1, 18, 45), text = tr("Parken wir am Wanderparkplatz oder im Ort?", "Do we park at the trailhead or in town?"), fill = inThread(meeting, meeting, true))
        val m2 = message(g, null, at(1, 18, 52), text = tr("Am Wanderparkplatz – der ist kostenlos 👍", "At the trailhead – it's free 👍"), recipients = keys, fill = inThread(meeting, m1, false))
        react(m2, key("mehmet"), "👍", at(1, 18, 53))
        val m3 = message(g, key("lena"), at(0, 9, 40), text = tr("Ich nehme Clara mit, wir sind um 7:20 da 🚗", "I'll give Clara a lift, we'll be there at 7:20 🚗"), read = false, fill = inThread(meeting, m2, true))
        message(g, key("clara"), at(0, 9, 42), text = tr("Danke, Lena! 🙏", "Thanks, Lena! 🙏"), read = false, fill = inThread(meeting, m3, true))
        message(g, null, at(0, 9, 12), text = tr("Herzogstand hat meine Stimme – die Aussicht ist der Hammer", "Eagle Ridge gets my vote – the view is stunning"), recipients = keys, fill = inThread(vote, vote, true))
        finish(g)
        // Benachrichtigung mit den ungelesenen Thread-Nachrichten („🧵“, Antippen öffnet den Thread).
        c.notifier.notifyConversation(g)
        Log.i(TAG, "Threadbeispiel angelegt: hiking=$g meeting=$meeting vote=$vote")
    }

    /** Merkdatei: die zweite Instanz der letzten Runde – ihr Chat gehört zu den Demodaten. */
    private val peerFile = media.stateFile("demo-peer")

    /** Entfernt alle Demodaten (auch die einer früheren Runde mit zweiter Instanz). */
    suspend fun clear(peerKey: String? = null) {
        val lastPeer = runCatching { peerFile.readText().trim() }.getOrNull()?.takeIf { it.length == 64 }
        val contactKeys = people.map { demoKey(it.slot) } + listOfNotNull(peerKey, lastPeer)
        val conversations = contactKeys + groupSlots.map { demoGroup(it) }
        // Videos der Status liegen als P2P-Datei vor – nach dem Aufräumen der Datenbank löschen.
        val storyFiles = mutableListOf<String>()
        db.withWriteTransaction {
            for (id in conversations) {
                val ids = db.messages().idsUpTo(id, Long.MAX_VALUE)
                db.messages().mediaPaths(id).forEach { media.delete(it) }
                db.receipts().deleteForMessages(ids)
                db.reactions().deleteForConversation(id)
                db.polls().deleteVotesForConversation(id)
                db.polls().deleteForConversation(id)
                db.pins().deleteForConversation(id)
                db.messages().deleteConversation(id)
                db.groups().deleteAll(id)
                db.conversations().delete(id)
            }
            for (key in contactKeys + me) {
                val stories = db.stories().byAuthor(key).filter { key != me || it.id.startsWith(DEMO_PREFIX) }
                stories.forEach { media.delete(it.mediaPath) }
                stories.mapNotNullTo(storyFiles) { it.fileId }
                db.stories().deleteViews(stories.map { it.id })
                db.stories().delete(stories.map { it.id })
            }
            people.forEach { db.contacts().delete(demoKey(it.slot)) }
            lastPeer?.let { db.contacts().delete(it) }
        }
        peerFile.delete()
        storyFiles.forEach { runCatching { c.transfers.delete(it) } }
        // Profilbilder und Banner liegen unter dem Schlüssel (bzw. der Gruppen-ID) als Besitzer.
        conversations.forEach {
            media.deleteAvatar(it)
            media.deleteBanner(it)
        }
    }

    private suspend fun profile(theme: Int?) {
        val (path, hash) = media.saveAvatar("me", DemoImages.jpeg(DemoImages.avatar(Motif.BOKEH, 0xFF4DB6AC.toInt(), 0xFF1E3A8A.toInt(), seed = 7)))
        val (bannerPath, bannerHash) = media.saveBanner("me", DemoImages.jpeg(DemoImages.scene(Scene.AURORA, MediaFiles.BANNER_WIDTH, MediaFiles.BANNER_WIDTH / 3, 99), 84))
        // Direkt in die Einstellungen – ChatRepository.updateProfile schickte das Profil auch an Kontakte.
        c.settings.updateProfile(
            MyProfile(
                name = tr("Anna Berger", "Sarah Collins"),
                about = tr("Hier und jetzt ✨", "Here and now ✨"),
                avatarPath = path,
                avatarHash = hash,
                bannerPath = bannerPath,
                bannerHash = bannerHash,
            ),
        )
        c.settings.setOnboarded()
        // Karten in der Chatliste („Nummer verknüpfen“, FCM) gelten als beantwortet.
        c.settings.setDiscoveryAsked()
        c.settings.setFcmAsked()
        theme?.let { c.settings.setTheme(it) }
    }

    // ------------------------------------------------------------------ Zeit

    /** Uhrzeit [hour]:[minute] vor [daysAgo] Tagen, auf die Bezugszeit verschoben (siehe Klassenbeschreibung). */
    private fun at(daysAgo: Int, hour: Int, minute: Int): Long {
        val scripted = Calendar.getInstance().apply {
            timeInMillis = nine41
            add(Calendar.DAY_OF_YEAR, -daysAgo)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }.timeInMillis
        return reference - (nine41 - scripted)
    }

    private val minute = 60_000L

    // ------------------------------------------------------------------ Kontakte

    private suspend fun contacts() {
        val now = System.currentTimeMillis()
        people.forEachIndexed { i, p ->
            val key = key(p.slot)
            val avatar = p.motif?.let { media.saveAvatar(key, DemoImages.jpeg(DemoImages.avatar(it, p.from, p.to, seed = i + 1))) }
            val banner = p.banner?.let { media.saveBanner(key, DemoImages.jpeg(DemoImages.scene(it, MediaFiles.BANNER_WIDTH, MediaFiles.BANNER_WIDTH / 3, 100 + i), 84)) }
            db.contacts().upsert(
                ContactEntity(
                    key = key,
                    name = if (de) p.de else p.en,
                    // Hat Vorrang vor dem Profil der zweiten Instanz, falls sie „jonas“ ist.
                    alias = if (key != demoKey(p.slot)) (if (de) p.de else p.en) else null,
                    about = if (de) p.aboutDe else p.aboutEn,
                    avatarPath = avatar?.first,
                    avatarHash = avatar?.second,
                    bannerPath = banner?.first,
                    bannerHash = banner?.second,
                    // Ein echtes Profil (zweite Instanz) soll Name und Bild nicht überschreiben.
                    profileVersion = Long.MAX_VALUE / 2,
                    saved = true,
                    verified = p.slot in setOf("lena", "jonas", "mama"),
                    lastSeen = now - (5 + i * 37) * minute,
                    createdAt = now - (30L + i) * 24 * 60 * minute,
                ),
            )
        }
    }

    // ------------------------------------------------------------------ Nachrichten

    private val counters = HashMap<String, Int>()

    /** IDs, die das Skript für Bildschirmfotos braucht (stehen am Ende im Log). */
    private val ids = LinkedHashMap<String, String>()
    private fun nextId(conv: String) = demoId("msg/$conv/${counters.merge(conv, 1, Int::plus)}")

    private suspend fun insert(m: MessageEntity) {
        db.messages().insertIgnore(m)
    }

    /** Empfangsstand für eigene Nachrichten: je Empfänger gesendet, zugestellt (Weg) und gelesen. */
    private suspend fun receipts(id: String, at: Long, recipients: List<String>, status: Int, paths: Map<String, Triple<Int, Int, Int>> = emptyMap()) {
        db.receipts().insertAll(
            recipients.mapIndexed { i, key ->
                val (sentPath, routeVia, stations) = paths[key] ?: Triple(DeliveryPath.WIFI, 0, -1)
                val delivered = at + (8 + i * 11) * 1000L
                ReceiptEntity(
                    messageId = id,
                    recipientKey = key,
                    envelopeId = null,
                    sentAt = at + 1000,
                    deliveredAt = delivered.takeIf { status >= MessageStatus.DELIVERED },
                    readAt = (delivered + (2 + i * 3) * minute).takeIf { status >= MessageStatus.READ },
                    sentPath = sentPath,
                    routeVia = routeVia,
                    routeStations = stations,
                )
            },
        )
    }

    private suspend fun message(
        conv: String,
        from: String?,
        at: Long,
        kind: Int = MessageKind.TEXT,
        text: String? = null,
        status: Int = MessageStatus.READ,
        read: Boolean = true,
        recipients: List<String> = emptyList(),
        paths: Map<String, Triple<Int, Int, Int>> = emptyMap(),
        fill: (MessageEntity) -> MessageEntity = { it },
    ): String {
        val id = nextId(conv)
        val outgoing = from == null
        insert(
            fill(
                MessageEntity(
                    id = id,
                    conversationId = conv,
                    senderKey = from ?: me,
                    outgoing = outgoing,
                    kind = kind,
                    text = text,
                    timestamp = at,
                    sentAt = at - 2000,
                    status = if (outgoing) status else MessageStatus.READ,
                    read = outgoing || read,
                ),
            ),
        )
        if (outgoing && recipients.isNotEmpty()) receipts(id, at, recipients, status, paths)
        return id
    }

    private suspend fun image(
        conv: String,
        from: String?,
        at: Long,
        scene: Scene,
        seed: Int,
        caption: String?,
        read: Boolean = true,
        recipients: List<String> = emptyList(),
        width: Int = 1600,
        height: Int = 1200,
    ): String {
        val bitmap = DemoImages.scene(scene, width, height, seed)
        val bytes = DemoImages.jpeg(bitmap, 86)
        return message(conv, from, at, MessageKind.IMAGE, caption, read = read, recipients = recipients) { m ->
            m.copy(mediaPath = media.saveMessageImage(m.id, bytes), mediaWidth = bitmap.width, mediaHeight = bitmap.height)
        }
    }

    /**
     * Sprachnachricht mit glaubwürdiger Wellenform: Silben, Wörter, Atempausen – gerechnet wie bei echten Aufnahmen. Mit
     * [audio] auch der Ton dazu (WAV mit derselben Hüllkurve), [opened]: Empfänger, die die eigene schon abgespielt haben.
     */
    private suspend fun voice(
        conv: String,
        from: String?,
        at: Long,
        seconds: Int,
        seed: Int,
        played: Boolean,
        read: Boolean = true,
        recipients: List<String> = emptyList(),
        audio: Boolean = false,
        opened: Set<String> = emptySet(),
    ): String {
        val r = Random(seed)
        val frames = FloatArray(seconds * 1000 / VoiceWaveform.FRAME_MS)
        var i = 0
        // Sätze aus Wörtern mit Silben; zwischen Sätzen Atempausen. Lautstärke schwankt je Satz und Wort.
        while (i < frames.size) {
            val sentence = 0.35f + r.nextFloat() * 0.65f
            repeat(3 + r.nextInt(6)) {
                val word = 6 + r.nextInt(14)
                val loud = sentence * (0.4f + r.nextFloat() * 0.6f)
                for (k in 0 until word) if (i + k < frames.size) {
                    val syllable = abs(sin(k * (0.9f + r.nextFloat() * 0.5f)))
                    frames[i + k] = loud * (0.25f + 0.75f * syllable) * (0.8f + r.nextFloat() * 0.2f)
                }
                i += word
                val gap = 1 + r.nextInt(4)
                for (k in 0 until gap) if (i + k < frames.size) frames[i + k] = 0.01f + r.nextFloat() * 0.02f
                i += gap
            }
            val breath = 8 + r.nextInt(14)
            for (k in 0 until breath) if (i + k < frames.size) frames[i + k] = 0.003f + r.nextFloat() * 0.004f
            i += breath
        }
        val waveform = VoiceWaveform.fromFrames(frames)
        val id = message(conv, from, at, MessageKind.VOICE, read = read, recipients = recipients) { m ->
            m.copy(
                mediaDuration = seconds * 1000,
                waveform = waveform,
                played = played,
                mediaPath = if (audio) media.saveVoice(m.id, voiceWav(frames, seed)) else null,
            )
        }
        opened.forEachIndexed { i, key -> db.receipts().markOpened(id, key, at + (3 + i) * minute) }
        return id
    }

    /** Ton zur Hüllkurve [frames] (je 50 ms): summende Stimme um 150 Hz mit Obertönen, 16 kHz mono als WAV. */
    private fun voiceWav(frames: FloatArray, seed: Int): ByteArray {
        val rate = 16_000
        val perFrame = rate * VoiceWaveform.FRAME_MS / 1000
        val samples = frames.size * perFrame
        val pitch = 130.0 + seed % 5 * 12
        val out = java.io.ByteArrayOutputStream(44 + samples * 2)
        fun int32(v: Int) = repeat(4) { out.write(v shr (8 * it) and 0xFF) }
        fun int16(v: Int) = repeat(2) { out.write(v shr (8 * it) and 0xFF) }
        out.write("RIFF".toByteArray())
        int32(36 + samples * 2)
        out.write("WAVEfmt ".toByteArray())
        int32(16)
        int16(1) // PCM
        int16(1) // mono
        int32(rate)
        int32(rate * 2)
        int16(2)
        int16(16)
        out.write("data".toByteArray())
        int32(samples * 2)
        for (n in 0 until samples) {
            val f = n / perFrame
            // Weich zwischen den Fenstern überblenden, damit es nicht knackt.
            val next = frames[minOf(f + 1, frames.size - 1)]
            val level = frames[f] + (next - frames[f]) * ((n % perFrame).toFloat() / perFrame)
            val t = n.toDouble() / rate
            val vibrato = 1 + 0.03 * sin(2 * Math.PI * 5 * t)
            val tone = 0.6 * sin(2 * Math.PI * pitch * vibrato * t) + 0.3 * sin(4 * Math.PI * pitch * t) + 0.1 * sin(6 * Math.PI * pitch * t)
            int16((tone * level * 26_000).toInt().coerceIn(-32_768, 32_767))
        }
        return out.toByteArray()
    }

    private suspend fun react(messageId: String, who: String, emoji: String, at: Long) =
        db.reactions().upsert(ReactionEntity(messageId, who, emoji, at))

    private suspend fun direct(slot: String, pinned: Boolean = false, muted: Boolean = false, favorite: Boolean = false) {
        val key = key(slot)
        db.conversations().upsert(
            ConversationEntity(id = key, type = ConversationType.DIRECT, peerKey = key, createdAt = at(30, 12, 0), lastActivity = 0, pinned = pinned, muted = muted, favorite = favorite),
        )
    }

    private suspend fun group(slot: String, title: String, members: List<String>, admins: Set<String>, motif: Motif, from: Int, to: Int, pinned: Boolean = false, muted: Boolean = false): String {
        val id = demoGroup(slot)
        val (path, hash) = media.saveAvatar(id, DemoImages.jpeg(DemoImages.avatar(motif, from, to, seed = slot.hashCode())))
        db.conversations().upsert(
            ConversationEntity(
                id = id,
                type = ConversationType.GROUP,
                title = title,
                createdAt = at(20, 18, 0),
                lastActivity = 0,
                pinned = pinned,
                muted = muted,
                groupVersion = at(20, 18, 0),
                inviteSecret = if (me in admins) Crypto.randomBytes(16).toHex() else null,
                avatarPath = path,
                avatarHash = hash,
            ),
        )
        val myName = tr("Anna Berger", "Sarah Collins")
        db.groups().upsertAll(
            (listOf(me) + members.map { key(it) }).map { k ->
                GroupMemberEntity(id, k, if (k == me) myName else name(members.first { key(it) == k }), admin = k in admins)
            },
        )
        return id
    }

    /** Letzte Nachricht und Ungelesene aus den eingefügten Nachrichten übernehmen. */
    private suspend fun finish(conv: String) {
        val last = db.messages().latestId(conv) ?: return
        val time = db.messages().get(last)?.timestamp ?: return
        db.conversations().setLast(conv, last, time)
        db.conversations().recountUnread(conv)
    }

    private suspend fun chats() {
        lena()
        hiking()
        jonas()
        band()
        sophie()
        family()
        simpleChats()
        neighbors()
    }

    /** Hauptchat für das Bildschirmfoto „chat“: Text, Foto, Sprachnachricht, Zitat, Reaktionen, Häkchen, Datumstrenner. */
    private suspend fun lena() {
        val lena = key("lena")
        direct("lena", pinned = true)
        message(lena, lena, at(3, 18, 2), text = tr("Hast du am Wochenende schon was vor?", "Any plans for the weekend?"))
        message(lena, null, at(3, 18, 10), text = tr("Noch nicht – warum? 😊", "Not yet – why? 😊"), recipients = listOf(lena))
        message(lena, lena, at(3, 18, 11), text = tr("Wir fahren an den See. Komm doch mit!", "We're heading to the lake. Come along!"))
        message(lena, null, at(3, 18, 25), text = tr("Ich schau mal, ob ich freibekomme 🤞", "Let me check if I can get the day off 🤞"), recipients = listOf(lena))
        // Breitformat: So passen Datumstrenner, Foto, Sprachnachricht und Zitat auf einen Bildschirm.
        val photo = image(lena, lena, at(1, 19, 12), Scene.LAKE_SUNSET, 11, tr("Unser Ausblick heute Abend 😍", "Our view tonight 😍"), width = 1600, height = 900)
        react(photo, me, "❤️", at(1, 19, 14))
        message(lena, null, at(1, 19, 15), text = tr("Wow, wie schön! Wo ist das?", "Wow, gorgeous! Where is that?"), recipients = listOf(lena))
        voice(lena, lena, at(0, 9, 12), 23, seed = 5, played = false)
        val reply = message(lena, null, at(0, 9, 30), text = tr("Da will ich auch hin! Nimmst du mich nächstes Mal mit? 😄", "I need to go there! Take me along next time? 😄"), recipients = listOf(lena)) {
            it.copy(replyToId = photo)
        }
        react(reply, lena, "😂", at(0, 9, 33))
        message(lena, lena, at(0, 9, 36), text = tr("Na klar! Samstag geht's los 🚗", "Of course! We're leaving on Saturday 🚗"))
        message(lena, null, at(0, 9, 38), text = tr("Bis gleich! 😊", "See you soon! 😊"), recipients = listOf(lena), paths = mapOf(lena to Triple(DeliveryPath.BLUETOOTH, 0, -1)))
        finish(lena)
    }

    /** Gruppe für „group“ und „offline“: Umfrage, Treffpunkt, Visitenkarte, Zustellwege je Mitglied. */
    private suspend fun hiking() {
        val members = listOf("lena", "jonas", "sophie", "mehmet", "clara")
        val title = tr("Wanderfreunde 🏔️", "Hiking Crew 🏔️")
        val g = group("hiking", title, members, admins = setOf(me), Motif.PEAK, 0xFF81C784.toInt(), 0xFF1B5E20.toInt(), pinned = true)
        val keys = members.map { key(it) }
        message(g, "", at(4, 20, 15), MessageKind.SYSTEM, res.getString(R.string.data_sys_group_created_you, title))
        message(g, null, at(4, 20, 16), text = tr("Hallo zusammen! Hier planen wir unsere Touren 🥾", "Hi all! Let's plan our hikes here 🥾"), recipients = keys)
        message(g, key("lena"), at(4, 20, 20), text = tr("Super Idee! 🙌", "Great idea! 🙌"))
        // Treffpunkt: Ortsmitte am See (öffentlicher Ort).
        val (lat, lon) = if (de) 47.6587 to 11.3667 else 54.4325 to -2.9631
        message(g, key("sophie"), at(1, 18, 30), text = tr("Treffpunkt für Samstag 📍", "Meeting point for Saturday 📍"))
        message(g, key("sophie"), at(1, 18, 31), MessageKind.LOCATION) { it.copy(latitude = lat, longitude = lon, accuracy = 12f) }
        // Visitenkarte (vCard) – erfunden, mit Nummer aus dem Bereich für fiktive Rufnummern.
        val cardName = tr("Bergschule Gipfelglück", "Summit Guides")
        val vcard = buildString {
            append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
            append("FN:$cardName\r\nN:;$cardName;;;\r\n")
            append("ORG:${tr("Bergführer & Kurse", "Mountain guides & courses")}\r\n")
            append("TEL;TYPE=WORK:${tr("+49 30 23125 555", "+44 20 7946 0958")}\r\n")
            append("EMAIL:${tr("info@gipfelglueck.example", "hello@summitguides.example")}\r\n")
            append("END:VCARD\r\n")
        }
        message(g, key("mehmet"), at(1, 18, 40), text = tr("Falls wir mal einen Führer brauchen:", "In case we ever need a guide:"))
        message(g, key("mehmet"), at(1, 18, 41), MessageKind.CONTACT, cardName) { m -> m.copy(mediaPath = media.saveCard(m.id, vcard, contact = true)) }
        message(g, key("jonas"), at(0, 8, 55), text = tr("Wer kommt am Samstag mit? Stimmt mal ab 👇", "Who's in for Saturday? Vote below 👇"))
        val poll = message(g, key("jonas"), at(0, 8, 56), MessageKind.POLL, tr("Wohin geht's am Samstag?", "Where are we heading on Saturday?"))
        val options = if (de) listOf("Herzogstand – Heimgarten", "Rund um den Tegernsee", "Alpspitze (Klettersteig)") else listOf("Eagle Ridge trail", "Loop around Crystal Lake", "Granite Spire via ferrata")
        db.polls().insert(PollEntity(poll, Polls.encodeOptions(options), multiple = false))
        db.polls().insertVotes(
            listOf(
                PollVoteEntity(poll, key("jonas"), "0", at(0, 8, 57)),
                PollVoteEntity(poll, key("lena"), "0", at(0, 9, 1)),
                PollVoteEntity(poll, key("mehmet"), "1", at(0, 9, 4)),
                PollVoteEntity(poll, key("clara"), "0", at(0, 9, 9)),
                PollVoteEntity(poll, me, "0", at(0, 9, 11)),
            ),
        )
        // Eigene Nachricht mit Zustellwegen je Mitglied – zeigt in der Nachrichteninfo, dass es ohne Server geht.
        val routes = mapOf(
            key("lena") to Triple(DeliveryPath.BLUETOOTH, 0, -1),
            key("jonas") to Triple(DeliveryPath.WIFI, 0, -1),
            key("sophie") to Triple(DeliveryPath.RELAYED, DeliveryPath.BLUETOOTH, 2),
            key("mehmet") to Triple(DeliveryPath.RELAYED, DeliveryPath.WIFI, 1),
            key("clara") to Triple(DeliveryPath.BLUETOOTH, 0, -1),
        )
        val mine = message(g, null, at(0, 9, 16), text = tr("Ich bin dabei! Bringe Brotzeit mit 🥨", "Count me in! I'll bring snacks 🥨"), recipients = keys, paths = routes)
        react(mine, key("jonas"), "👍", at(0, 9, 18))
        react(mine, key("lena"), "❤️", at(0, 9, 19))
        message(g, key("sophie"), at(0, 9, 35), text = tr("Super, dann 7:30 am Parkplatz! 🚗", "Great, 7:30 at the car park then! 🚗"), read = false)
        message(g, key("clara"), at(0, 9, 37), text = tr("Ich bin auch dabei 🙋‍♀️", "I'm in too 🙋‍♀️"), read = false)
        finish(g)
        ids["hiking"] = g
        ids["hikingMine"] = mine
        ids["hikingPoll"] = poll
    }

    private suspend fun jonas() {
        val jonas = key("jonas")
        direct("jonas")
        message(jonas, null, at(1, 17, 40), text = tr("Wie war die Radtour?", "How was the bike ride?"), recipients = listOf(jonas))
        message(jonas, jonas, at(1, 17, 52), text = tr("Mega! 42 km bei bestem Wetter ☀️", "Amazing! 42 km in perfect weather ☀️"))
        callEntry(jonas, at(0, 8, 30), outgoing = true, video = true, durationSec = 12 * 60 + 4, status = CallStatus.COMPLETED, id = "jonas-video")
        voice(jonas, jonas, at(0, 9, 21), 14, seed = 9, played = false, read = false)
        finish(jonas)
    }

    private suspend fun band() {
        val members = listOf("paul", "ben", "mia")
        val title = tr("Band-Probe 🎸", "Band Practice 🎸")
        val g = group("band", title, members, admins = setOf(key("paul")), Motif.MUSIC, 0xFFFFB74D.toInt(), 0xFFD84315.toInt())
        message(g, key("paul"), at(2, 19, 30), text = tr("Danke für gestern, war richtig gut! 🤘", "Thanks for yesterday, that was great! 🤘"))
        message(g, null, at(2, 19, 41), text = tr("Fand ich auch! Nächstes Mal mit Zugabe 😄", "Agreed! Encore next time 😄"), recipients = members.map { key(it) })
        message(g, key("ben"), at(0, 8, 40), text = tr("Proberaum ist Donnerstag frei", "The rehearsal room is free on Thursday"), read = false)
        message(g, key("mia"), at(0, 8, 44), text = tr("Passt mir 👍", "Works for me 👍"), read = false)
        message(g, key("ben"), at(0, 8, 51), text = tr("Ich bring die neuen Saiten mit", "I'll bring the new strings"), read = false)
        message(g, key("paul"), at(0, 9, 2), text = tr("Neue Setlist ist online 🎶", "New setlist is up 🎶"), read = false)
        finish(g)
    }

    /** Live-Standort für „location“. */
    private suspend fun sophie() {
        val sophie = key("sophie")
        direct("sophie")
        message(sophie, null, at(0, 8, 10), text = tr("Bist du schon unterwegs?", "Are you on your way?"), recipients = listOf(sophie))
        message(sophie, sophie, at(0, 8, 20), text = tr("Fast da, hole noch Brezn 🥨", "Almost there, grabbing pastries 🥐"))
        val (lat, lon) = if (de) 48.1642 to 11.6056 else 51.5313 to -0.1570
        ids["live"] = message(sophie, sophie, at(0, 8, 47), MessageKind.LOCATION) {
            it.copy(
                latitude = lat,
                longitude = lon,
                accuracy = 9f,
                liveUntil = System.currentTimeMillis() + 52 * minute,
                locationUpdatedAt = System.currentTimeMillis() - minute,
            )
        }
        finish(sophie)
    }

    private suspend fun family() {
        val members = listOf("mama", "papa")
        val title = tr("Familie ❤️", "Family ❤️")
        val g = group("family", title, members, admins = setOf(key("mama")), Motif.HEART, 0xFFFF8A80.toInt(), 0xFFC62828.toInt(), muted = true)
        message(g, key("papa"), at(1, 20, 30), text = tr("Sonntag Mittagessen bei uns? 🍝", "Sunday lunch at our place? 🍝"))
        message(g, null, at(1, 20, 41), text = tr("Wir kommen gerne! ❤️", "We'd love to! ❤️"), recipients = members.map { key(it) })
        image(g, key("mama"), at(0, 8, 15), Scene.FOREST_FOG, 21, tr("Morgenspaziergang 🌲", "Morning walk 🌲"))
        finish(g)
    }

    private suspend fun simpleChats() {
        val mehmet = key("mehmet")
        direct("mehmet")
        message(mehmet, mehmet, at(1, 16, 2), text = tr("Kannst du mir die Unterlagen schicken?", "Could you send me the documents?"))
        message(mehmet, null, at(1, 16, 20), text = tr("Klar, schicke ich dir heute Abend", "Sure, I'll send them tonight"), recipients = listOf(mehmet))
        message(mehmet, mehmet, at(1, 21, 5), text = tr("Danke dir, bis morgen! 🙏", "Thanks, see you tomorrow! 🙏"))
        finish(mehmet)

        val clara = key("clara")
        direct("clara", favorite = true)
        message(clara, clara, at(1, 12, 30), text = tr("Und, wie war das Konzert?", "So, how was the concert?"))
        image(clara, null, at(1, 12, 48), Scene.CITY_NIGHT, 31, tr("Unvergesslich! 🎶", "Unforgettable! 🎶"), recipients = listOf(clara))
        finish(clara)

        val lukas = key("lukas")
        direct("lukas")
        message(lukas, lukas, at(4, 10, 0), text = tr("Hast du kurz Zeit?", "Got a minute?"))
        message(lukas, null, at(4, 10, 6), text = tr("Gleich, bin noch im Meeting", "In a bit, still in a meeting"), recipients = listOf(lukas))
        callEntry(lukas, at(1, 11, 15), outgoing = false, video = false, durationSec = 0, status = CallStatus.MISSED, id = "lukas-missed")
        finish(lukas)

        val paul = key("paul")
        direct("paul")
        message(paul, null, at(2, 18, 20), text = tr("Soll ich den Verstärker mitbringen?", "Should I bring the amp?"), recipients = listOf(paul))
        message(paul, paul, at(2, 18, 30), text = tr("Klingt gut 👍", "Sounds good 👍"))
        finish(paul)

        val mia = key("mia")
        direct("mia")
        message(mia, mia, at(3, 14, 0), text = tr("Hast du das Buch noch? 📖", "Do you still have the book? 📖"))
        message(mia, null, at(3, 14, 20), text = tr("Ja, bring ich dir mit!", "Yes, I'll bring it!"), recipients = listOf(mia))
        finish(mia)

        val ben = key("ben")
        direct("ben")
        message(ben, ben, at(5, 7, 30), text = tr("Laufen morgen früh? 🏃", "Run tomorrow morning? 🏃"))
        message(ben, null, at(5, 7, 45), text = tr("Bin dabei, 7 Uhr am Park", "I'm in, 7 am at the park"), recipients = listOf(ben))
        finish(ben)
    }

    private suspend fun neighbors() {
        val members = listOf("tom", "nina", "ben")
        val title = tr("Nachbarn Lindenstraße 🏡", "Maple Street Neighbors 🏡")
        val g = group("neighbors", title, members, admins = setOf(key("tom")), Motif.HOUSE, 0xFF90CAF9.toInt(), 0xFF1565C0.toInt())
        message(g, key("tom"), at(4, 19, 0), text = tr("Hat jemand ein Paket für Nr. 12 angenommen?", "Did anyone take in a parcel for No. 12?"))
        message(g, key("nina"), at(4, 19, 12), text = tr("Flohmarkt am Sonntag – wer macht mit? 🧺", "Yard sale on Sunday – who's joining? 🧺"))
        finish(g)
    }

    // ------------------------------------------------------------------ Anrufe

    private suspend fun callEntry(peer: String, at: Long, outgoing: Boolean, video: Boolean, durationSec: Int, status: Int, id: String, groupId: String? = null) {
        val call = CallEntity(id = demoId("call/$id"), peerKey = peer, outgoing = outgoing, startedAt = at, durationSec = durationSec, status = status, video = video, groupId = groupId)
        db.calls().insert(call)
        if (groupId != null) return
        val text = res.getString(
            when {
                status == CallStatus.MISSED -> if (video) R.string.video_call_missed else R.string.data_call_missed
                video -> R.string.video_call
                else -> R.string.data_call_voice
            },
        )
        insert(
            MessageEntity(
                id = "call-" + call.id,
                conversationId = peer,
                senderKey = if (outgoing) me else peer,
                outgoing = outgoing,
                kind = MessageKind.CALL,
                text = text,
                mediaDuration = durationSec,
                timestamp = at,
                sentAt = at,
                status = MessageStatus.READ,
                read = true,
            ),
        )
    }

    private suspend fun calls() {
        // Nur Anrufliste (ohne Eintrag im Verlauf): sonst stünde er mitten im Hauptchat.
        listOf(
            CallEntity(demoId("call/lena"), key("lena"), false, at(1, 19, 40), 7 * 60 + 12, CallStatus.COMPLETED),
            CallEntity(demoId("call/family"), key("mama"), false, at(2, 19, 0), 23 * 60, CallStatus.COMPLETED, video = true, groupId = demoGroup("family")),
            CallEntity(demoId("call/mehmet"), key("mehmet"), true, at(2, 9, 10), 3 * 60 + 41, CallStatus.COMPLETED),
            CallEntity(demoId("call/sophie"), key("sophie"), false, at(3, 20, 5), 15 * 60 + 30, CallStatus.COMPLETED, video = true),
            CallEntity(demoId("call/paul"), key("paul"), true, at(4, 17, 50), 0, CallStatus.MISSED),
        ).forEach { db.calls().insert(it) }
    }

    // ------------------------------------------------------------------ Status

    /**
     * Foto-Status aus einem gemalten Motiv; [slot] null = eigener. [network] wie bei [textStory]. [height]: 1920 (16:9)
     * oder so hoch wie ein Handy-Bildschirm (2340) – dann reicht das Foto bis unter Balken und Antwortfeld.
     */
    private suspend fun imageStory(
        slot: String?,
        id: String,
        scene: Scene,
        seed: Int,
        caption: String,
        created: Long,
        viewed: Boolean,
        network: String? = null,
        height: Int = 1920,
    ) {
        val bitmap = DemoImages.scene(scene, 1080, height, seed)
        val storyId = DEMO_PREFIX + id
        db.stories().insert(
            StoryEntity(
                id = storyId,
                authorKey = slot?.let { key(it) } ?: me,
                kind = StoryKind.IMAGE,
                text = caption,
                mediaPath = media.saveMessageImage("story_$storyId", DemoImages.jpeg(bitmap, 84)),
                width = bitmap.width,
                height = bitmap.height,
                createdAt = created,
                sentAt = created,
                expiresAt = created + Stories.TTL_MS,
                viewed = viewed,
                network = network,
            ),
        )
    }

    /** Textstatus; [slot] null = eigener. [network]: aus dem Netz einer Bridge (fremd) bzw. dort gepostet (eigen). */
    private suspend fun textStory(slot: String?, id: String, text: String, background: Int, font: Int, created: Long, viewed: Boolean, network: String? = null) {
        db.stories().insert(
            StoryEntity(
                id = DEMO_PREFIX + id,
                authorKey = slot?.let { key(it) } ?: me,
                kind = StoryKind.TEXT,
                text = text,
                background = background,
                font = font,
                createdAt = created,
                sentAt = created,
                expiresAt = created + Stories.TTL_MS,
                viewed = viewed,
                network = network,
            ),
        )
    }

    /**
     * Video-Status mit Ton (Lautsprecher-Symbol, Speichern): kurzes Video aus den Debug-Assets – mit ffmpeg erzeugt,
     * Farbverlauf und Töne, 6 s – als eigene P2P-Datei wie beim Senden. [asset]: demo_story.mp4 (bunt, 360 × 640) bzw.
     * demo_story_light.mp4 (fast weiß, 360 × 780 – so hoch wie ein Handy-Bildschirm).
     */
    private suspend fun videoStory(slot: String, id: String, caption: String, created: Long, viewed: Boolean, asset: String = "demo_story.mp4") {
        val storyId = DEMO_PREFIX + id
        val file = File(c.app.cacheDir, asset)
        c.app.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            val uri = Uri.fromFile(file)
            val thumb = c.compressor.thumbnail(uri, "video/mp4")
            val info = c.compressor.probe(uri)
            val offer = file.inputStream().use { c.transfers.prepareOutgoing(it, "Status_$storyId.mp4", "video/mp4", file.length(), Stories.envelopeTag(storyId)) }
            db.stories().insert(
                StoryEntity(
                    id = storyId,
                    authorKey = key(slot),
                    kind = StoryKind.VIDEO,
                    text = caption,
                    mediaPath = thumb?.first?.let { media.saveThumbnail("story_$storyId", it) },
                    fileId = offer.fileId.toHex(),
                    width = info?.width ?: 360,
                    height = info?.height ?: 640,
                    durationMs = (info?.durationMs ?: 6000L).toInt(),
                    createdAt = created,
                    sentAt = created,
                    expiresAt = created + Stories.TTL_MS,
                    viewed = viewed,
                ),
            )
        } finally {
            file.delete()
        }
    }

    private suspend fun stories() {
        // Der Status muss noch laufen: höchstens knapp 24 Stunden alt, relativ zu jetzt.
        val now = System.currentTimeMillis()
        fun ago(minutes: Int) = minOf(now, reference) - minutes * minute
        imageStory("lena", "lena", Scene.ALPINE_DAY, 41, tr("Gipfelglück ⛰️", "On top of the world ⛰️"), ago(110), viewed = false)
        imageStory("sophie", "sophie", Scene.BEACH, 42, tr("Erinnerungen an den Sommer 🏖️", "Missing summer already 🏖️"), ago(190), viewed = false)
        textStory("sophie", "sophie-text", tr("Wer kommt mit an die Ostsee? 🌊", "Who's up for a beach weekend? 🌊"), Stories.BACKGROUNDS[2], 1, ago(150), viewed = false)
        textStory("jonas", "jonas", tr("Neuer Rekord: 42 km mit dem Rad! 🚴", "New record: 42 km by bike! 🚴"), Stories.BACKGROUNDS[0], 2, ago(16 * 60), viewed = false)
        textStory("clara", "clara", tr("Wer hat Lust auf Kino heute Abend? 🍿", "Anyone up for a movie tonight? 🍿"), Stories.BACKGROUNDS[1], 0, ago(100), viewed = true)
        textStory("nina", "nina", tr("Flohmarkt Sonntag ab 10 Uhr 🧺", "Yard sale Sunday from 10 am 🧺"), Stories.BACKGROUNDS[4], 2, ago(5 * 60), viewed = false)
        imageStory("mama", "mama", Scene.FOREST_FOG, 45, tr("Herbst im Wald 🍂", "Autumn in the woods 🍂"), ago(4 * 60), viewed = true)
        imageStory("paul", "paul", Scene.CITY_NIGHT, 43, tr("Gestern auf der Bühne 🎸", "On stage last night 🎸"), ago(10 * 60), viewed = true)
        imageStory(null, "me", Scene.AURORA, 44, tr("Polarlichter! 💚", "Northern lights! 💚"), ago(160), viewed = true)
        videoStory("ben", "ben-video", tr("Abendrunde im Park 🌳🎶", "Evening run in the park 🌳🎶"), ago(40), viewed = false)
        val mine = DEMO_PREFIX + "me"
        listOf("lena" to true, "jonas" to false, "sophie" to true, "clara" to false, "mama" to true).forEachIndexed { i, (slot, liked) ->
            val t = ago(150 - i * 20)
            db.stories().upsertView(StoryViewEntity(mine, key(slot), t, liked = liked, likedAt = if (liked) t + 5000 else 0))
        }
    }

    /**
     * Status auf Hellem für Bildschirmfotos des Status-Betrachters (Balken, Name, Symbole, Aufrufe und Antwortfeld müssen
     * lesbar bleiben): bei Mehmet ein fast weißes Foto, bei Mia ein fast weißes Video, bei Lukas Textstatus aus WhatsApp
     * auf Weiß und Gelb, dazu eigene – ein weißes Foto und ein in WhatsApp geposteter Textstatus auf Hellgrau, beide mit
     * Aufrufen. Braucht die Demodaten; bewusst nicht Teil von [seed], damit die Bildschirmfotos der Landingpage bleiben.
     */
    suspend fun lightStories(lang: String) {
        de = !lang.startsWith("en")
        people.forEach { keys[it.slot] = demoKey(it.slot) }
        if (db.conversations().get(key("lena")) == null) {
            Log.w(TAG, "Helle Status: erst Demodaten anlegen")
            return
        }
        val now = System.currentTimeMillis()
        fun ago(minutes: Int) = now - minutes * minute
        // Fotos und Video so hoch wie ein Handy-Bildschirm: Weiß liegt dann direkt unter Balken, Kopf und Antwortfeld.
        imageStory("mehmet", "mehmet-snow", Scene.SNOW, 46, tr("Neuschnee über Nacht ❄️", "Fresh snow overnight ❄️"), ago(30), viewed = false, height = 2340)
        videoStory("mia", "mia-light", tr("Morgenlicht ☀️", "Morning light ☀️"), ago(25), viewed = false, asset = "demo_story_light.mp4")
        textStory("lukas", "lukas-white", tr("Heute ganz in Weiß 🤍", "All white today 🤍"), 0xFFFFFFFF.toInt(), 0, ago(20), viewed = false, network = "whatsapp")
        textStory("lukas", "lukas-yellow", tr("Sonne satt! 🌻", "Sunshine all day! 🌻"), 0xFFFFEB3B.toInt(), 1, ago(15), viewed = false, network = "whatsapp")
        imageStory(null, "me-snow", Scene.SNOW, 47, tr("Winterspaziergang ⛄", "Winter walk ⛄"), ago(12), viewed = true, height = 2340)
        textStory(null, "me-light", tr("Gruß vom Handy 📱", "Hello from my phone 📱"), 0xFFE0E0E0.toInt(), 0, ago(10), viewed = true, network = "whatsapp")
        for (story in listOf("me-snow", "me-light")) {
            listOf("lena" to true, "jonas" to false, "sophie" to false).forEachIndexed { i, (slot, liked) ->
                val t = ago(9 - i * 2)
                db.stories().upsertView(StoryViewEntity(DEMO_PREFIX + story, key(slot), t, liked = liked, likedAt = if (liked) t + 5000 else 0))
            }
        }
        Log.i(TAG, "Helle Status angelegt")
    }

    /**
     * Eine Matrix-Gruppe über eine Schein-Bridge ohne Gegenstelle – für die Mitgliederverwaltung (Bridge-Link 1.14): 40 von
     * 1234 Mitgliedern, ich Admin, eine Gebannte. Info, Suche, Menü und Rückfragen lassen sich so ansehen; Befehle laufen
     * ins Leere (nach einer Weile „Bridge antwortet nicht“). Entfernen mit cmd netgroup-clear.
     */
    suspend fun netGroup() {
        clearNetGroup()
        val now = System.currentTimeMillis()
        val net = db.net()
        net.upsertBridge(BridgeEntity(key = DEMO_BRIDGE, name = "Demo-Bridge", ownerAccount = me, pairedAt = now, features = """["member.v1"]""", createdAt = now))
        val id = NetIds.chat(DEMO_BRIDGE, DEMO_NET_CHAT)
        db.conversations().upsert(
            ConversationEntity(
                id = id,
                type = ConversationType.NETWORK,
                title = "Projekt (Matrix)",
                createdAt = now,
                lastActivity = now,
                network = "matrix",
                bridgeKey = DEMO_BRIDGE,
                remoteChatId = DEMO_NET_CHAT,
                netKind = "group",
                capabilities = """{"reply":2,"member_actions":{"ban":2.0,"invite":2,"kick":2,"leave":2,"revoke_invite":2}}""",
                netMemberCount = 1234,
            ),
        )
        val first = listOf("Carl", "José", "Zoë", "Jürgen", "Mia", "Noah", "Lea", "Ben", "Emma", "Paul", "Lina", "Finn", "Ida", "Tim", "Ella", "Jan", "Nora", "Leo", "Ava", "Max")
        val people = listOf("Chefin" to "chefin") + (0 until 38).map { i -> "${first[i % first.size]} ${'A' + i / first.size}." to "user$i" }
        val members = mutableListOf(GroupMemberEntity(id, me, "Anna", admin = true))
        for ((index, p) in people.withIndex()) {
            val (name, user) = p
            val ghost = "@matrix_=40$user=3aexample.org:bridge.meshup.invalid"
            val key = NetIds.ghost(DEMO_BRIDGE, "matrix", ghost)
            val identifiers = if (index == 4) """["tel:+491701234567"]""" else "[\"@$user:example.org\"]"
            net.upsertExtContact(ExtContactEntity(key, DEMO_BRIDGE, "matrix", ghost, name = name, identifiers = identifiers, updatedAt = now))
            members += GroupMemberEntity(id, key, name, admin = index == 0)
        }
        db.groups().upsertAll(members)
        val dora = NetIds.ghost(DEMO_BRIDGE, "matrix", "@matrix_=40dora=3aexample.org:bridge.meshup.invalid")
        db.groups().upsertBans(listOf(GroupBanEntity(id, dora, "Dora", now)))
        Log.i(TAG, "Netz-Gruppe angelegt: $id")
    }

    /** Die Demo-Netz-Gruppe samt Schein-Bridge wieder entfernen. */
    suspend fun clearNetGroup() {
        val id = NetIds.chat(DEMO_BRIDGE, DEMO_NET_CHAT)
        db.groups().deleteAll(id)
        db.groups().deleteBans(id)
        db.conversations().delete(id)
        db.net().deleteExtContacts(DEMO_BRIDGE)
        db.net().deleteBridge(DEMO_BRIDGE)
    }

    companion object {
        const val TAG = "MeshUpDemo"
        const val DEMO_PREFIX = "demo-"

        /** Schein-Bridge der Demo-Netz-Gruppe (ohne Gegenstelle). */
        val DEMO_BRIDGE: String = Crypto.sha256("meshup-demo/bridge".toByteArray()).toHex()
        const val DEMO_NET_CHAT = "!demoprojekt:bridge.meshup.invalid"

        fun themeOf(value: String?): Int? = when (value?.lowercase()) {
            "dark" -> ThemeMode.DARK
            "light" -> ThemeMode.LIGHT
            "system" -> ThemeMode.SYSTEM
            else -> null
        }
    }
}
