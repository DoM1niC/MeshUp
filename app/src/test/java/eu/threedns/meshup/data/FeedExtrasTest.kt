package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.data.db.FeedScheduledEntity
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FeedBoost
import eu.threedns.meshup.mesh.protocol.FeedPoll
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Feed, zweiter Teil (docs/feeds.md): Umfragen (zählen, Ende, Stimme wechseln), „Fotos in hoher Qualität“ (Datei-Angebote je
 * Foto), geplante Beiträge (Inhalt, Fälligkeit, frühere Ablage) – die Regeln ohne Datenbank und Netz, die Signatur mit und ohne
 * die neuen Felder und die Kodierung der neuen Inhalte.
 */
class FeedExtrasTest {
    private val anna = KeyPair.generate()
    private val annaKey = anna.publicKey.toHex()
    private val ben = "c".repeat(64)
    private val now = 1_800_000_000_000L
    private val day = 24L * 3600_000

    private fun offer(seed: Int, mime: String = "image/jpeg", size: Long = 300_000) = FileOffer(
        fileId = ByteArray(16) { seed.toByte() },
        name = "Feed_$seed.jpg",
        mime = mime,
        size = size,
        chunkSize = 256 * 1024,
        key = ByteArray(32) { (seed + 1).toByte() },
        hashes = ByteArray(64) { (seed + 2).toByte() },
    )

    // ---------------------------------------------------------------- Umfragen

    @Test
    fun aPollNeedsTwoToSixAnswers() {
        val poll = Feeds.newPoll(listOf(" Ja ", "", "Nein\nvielleicht", "x".repeat(200)), 3, now)
        assertNotNull(poll)
        assertEquals(listOf("Ja", "Nein vielleicht", "x".repeat(Feeds.MAX_POLL_OPTION)), poll!!.options)
        assertEquals(now + 3 * day, poll.endsAt)
        // Ohne Ende.
        assertEquals(0L, Feeds.newPoll(listOf("a", "b"), 0, now)!!.endsAt)
        // Zu wenige bzw. zu viele Antworten.
        assertNull(Feeds.newPoll(listOf("nur eine", "  "), 1, now))
        assertNull(Feeds.newPoll(List(7) { "a$it" }, 1, now))
        assertNotNull(Feeds.newPoll(List(6) { "a$it" }, 1, now))
        assertEquals(listOf(1, 3, 7, 0), Feeds.POLL_DAYS)
    }

    @Test
    fun receivedPollsAreTakenAsSignedOrNotAtAll() {
        val good = FeedPoll(listOf("Ja", "Nein"), now + day)
        assertEquals(good, Feeds.validPoll(good))
        assertNull(Feeds.validPoll(null))
        assertNull(Feeds.validPoll(FeedPoll(listOf("Ja"))))
        assertNull(Feeds.validPoll(FeedPoll(List(7) { "a$it" })))
        assertNull(Feeds.validPoll(FeedPoll(listOf("Ja", " "))))
        assertNull(Feeds.validPoll(FeedPoll(listOf("Ja", " Nein"))))
        assertNull(Feeds.validPoll(FeedPoll(listOf("Ja", "Nein\nDoch"))))
        assertNull(Feeds.validPoll(FeedPoll(listOf("Ja", "x".repeat(81)))))
        assertNull(Feeds.validPoll(FeedPoll(listOf("Ja", "Nein"), -5)))
        // Durch die Datenbank und zurück: dieselben Antworten in derselben Reihenfolge – sonst stimmte die Signatur nicht mehr.
        assertEquals(good, Feeds.pollOf(Feeds.encodeOptions(good.options), good.endsAt))
        assertNull(Feeds.pollOf(null, 0))
        assertNull(Feeds.encodeOptions(emptyList()))
    }

    @Test
    fun countingVotes() {
        fun one(i: Int) = Feeds.maskOf(listOf(i))
        // Eine Stimme je Konto: gezählt wird die Antwort jedes Kontos; zurückgenommene und Unsinn zählen nicht.
        assertEquals(listOf(2, 0, 1), Feeds.tally(3, listOf(one(0), one(2), one(0), Feeds.NO_VOTES, one(5), -3)))
        assertEquals(listOf(0, 0), Feeds.tally(2, emptyList()))
        assertEquals(emptyList<Int>(), Feeds.tally(0, listOf(one(0), one(1))))
        // Mehrfachauswahl: Eine Stimme zählt bei jeder gewählten Antwort.
        assertEquals(listOf(2, 1, 1), Feeds.tally(3, listOf(Feeds.maskOf(listOf(0, 1)), Feeds.maskOf(listOf(0, 2)))))
        assertEquals("2,0,1", Feeds.encodeCounts(listOf(2, 0, 1)))
        assertNull(Feeds.encodeCounts(emptyList()))
        assertEquals(listOf(2, 0, 1), Feeds.decodeCounts("2,0,1", 3))
        // Fehlendes und Unsinn zählen 0; mehr Zahlen als Antworten fallen weg.
        assertEquals(listOf(0, 0, 0), Feeds.decodeCounts(null, 3))
        assertEquals(listOf(4, 0), Feeds.decodeCounts("4,x,9", 2))
        assertEquals(listOf(1, 0, 0), Feeds.decodeCounts("1,-2", 3))
        assertEquals(0.5f, Feeds.share(listOf(2, 1, 1), 0), 0.0001f)
        assertEquals(0f, Feeds.share(listOf(0, 0), 1), 0f)
        assertEquals(0f, Feeds.share(listOf(1, 1), 5), 0f)
        // Mehrfachauswahl: Anteil an denen, die abgestimmt haben – nicht an der Summe der Kreuze.
        assertEquals(2, Feeds.voters(listOf(2, 1, 1), 2, multi = true))
        assertEquals(1f, Feeds.share(listOf(2, 1, 1), 0, 2), 0f)
        assertEquals(4, Feeds.voters(listOf(2, 1, 1), 0, multi = false))
        // Ein Stand ohne Zahl der Abstimmenden: mindestens so viele wie die meistgewählte Antwort.
        assertEquals(3, Feeds.voters(listOf(3, 1), 0, multi = true))
    }

    @Test
    fun votesAsMasks() {
        assertEquals(listOf(0, 2), Feeds.chosen(Feeds.maskOf(listOf(2, 0, 2))))
        assertEquals(emptyList<Int>(), Feeds.chosen(Feeds.NO_VOTES))
        assertEquals(emptyList<Int>(), Feeds.chosen(-1))
        assertEquals(Feeds.NO_VOTES, Feeds.maskOf(listOf(-1, 6, 99)))
        // Tippen: Einfachauswahl wechselt bzw. nimmt zurück, Mehrfachauswahl schaltet die Antwort um.
        assertEquals(Feeds.maskOf(listOf(1)), Feeds.toggle(Feeds.NO_VOTES, 1, multi = false))
        assertEquals(Feeds.maskOf(listOf(2)), Feeds.toggle(Feeds.maskOf(listOf(1)), 2, multi = false))
        assertEquals(Feeds.NO_VOTES, Feeds.toggle(Feeds.maskOf(listOf(1)), 1, multi = false))
        assertEquals(Feeds.maskOf(listOf(1)), Feeds.toggle(-1, 1, multi = false))
        assertEquals(Feeds.maskOf(listOf(1, 2)), Feeds.toggle(Feeds.maskOf(listOf(1)), 2, multi = true))
        assertEquals(Feeds.maskOf(listOf(2)), Feeds.toggle(Feeds.maskOf(listOf(1, 2)), 1, multi = true))
        assertEquals(Feeds.NO_VOTES, Feeds.toggle(Feeds.maskOf(listOf(2)), 2, multi = true))
    }

    @Test
    fun votesFromTheNetwork() {
        // Einfachauswahl: genau eine Antwort oder zurückgenommen.
        assertEquals(Feeds.maskOf(listOf(2)), Feeds.voteMask(2, emptyList(), multi = false, count = 3))
        assertEquals(Feeds.NO_VOTES, Feeds.voteMask(Feeds.NO_VOTE, emptyList(), multi = false, count = 3))
        assertNull(Feeds.voteMask(3, emptyList(), multi = false, count = 3))
        assertNull(Feeds.voteMask(-2, emptyList(), multi = false, count = 3))
        assertNull(Feeds.voteMask(0, emptyList(), multi = false, count = 0))
        // Mehrere Antworten gelten nur bei Mehrfachauswahl.
        assertNull(Feeds.voteMask(0, listOf(0, 1), multi = false, count = 3))
        assertEquals(Feeds.maskOf(listOf(0, 1)), Feeds.voteMask(0, listOf(0, 1), multi = true, count = 3))
        assertEquals(Feeds.maskOf(listOf(1)), Feeds.voteMask(1, emptyList(), multi = true, count = 3))
        assertEquals(Feeds.NO_VOTES, Feeds.voteMask(Feeds.NO_VOTE, emptyList(), multi = true, count = 3))
        assertNull(Feeds.voteMask(0, listOf(0, 3), multi = true, count = 3))
        assertNull(Feeds.voteMask(0, listOf(0, 0), multi = true, count = 3))
    }

    @Test
    fun changingAndWithdrawingMyVote() {
        fun one(i: Int) = Feeds.maskOf(listOf(i))
        // Erste Stimme, wechseln, zurücknehmen – sofort sichtbar, bis der Verfasser neu zählt.
        assertEquals(listOf(1, 3), Feeds.switchVote(listOf(0, 3), Feeds.NO_VOTES, one(0)))
        assertEquals(listOf(0, 4), Feeds.switchVote(listOf(1, 3), one(0), one(1)))
        assertEquals(listOf(0, 3), Feeds.switchVote(listOf(0, 4), one(1), Feeds.NO_VOTES))
        // Nie unter null (der Stand des Verfassers kannte meine Stimme noch nicht).
        assertEquals(listOf(0, 1), Feeds.switchVote(listOf(0, 0), one(0), one(1)))
        // Mehrfachauswahl: eine Antwort dazu.
        assertEquals(listOf(1, 4), Feeds.switchVote(listOf(1, 3), one(0), Feeds.maskOf(listOf(0, 1))))
        assertEquals(1, Feeds.switchVoters(0, Feeds.NO_VOTES, one(0)))
        assertEquals(1, Feeds.switchVoters(1, one(0), Feeds.maskOf(listOf(0, 1))))
        assertEquals(0, Feeds.switchVoters(1, one(0), Feeds.NO_VOTES))
        assertEquals(0, Feeds.switchVoters(0, one(0), Feeds.NO_VOTES))
    }

    @Test
    fun noVotesAfterTheEnd() {
        val end = now + day
        assertFalse(Feeds.pollEnded(0, now))
        assertFalse(Feeds.pollEnded(end, now))
        assertTrue(Feeds.pollEnded(end, end))
        assertTrue(Feeds.pollEnded(end, end + 1))
        assertTrue(Feeds.acceptVote(3, end, now))
        assertTrue(Feeds.acceptVote(2, 0, now + 1000 * day))
        assertFalse(Feeds.acceptVote(0, 0, now))
        // Zu Ende: auch kein Zurücknehmen mehr – der Endstand bleibt.
        assertFalse(Feeds.acceptVote(3, end, end))
        assertFalse(Feeds.acceptVote(3, end, end + 5))
        // Vom Verfasser vorzeitig beendet – auch ohne bzw. vor dem geplanten Ende.
        assertTrue(Feeds.pollEnded(0, now, closedAt = now - 1))
        assertTrue(Feeds.pollEnded(end, now, closedAt = 1))
        assertFalse(Feeds.acceptVote(3, end, now, closedAt = now))
        assertFalse(Feeds.acceptVote(3, 0, now, closedAt = 5))
    }

    @Test
    fun multipleChoiceIsSignedAndEndingEarlyIsNot() {
        val anna = "a1".repeat(32)
        fun message(poll: FeedPoll) = FeedAuth.message(anna, "p1", 5, "Wohin?", emptyList(), null, null, null, poll)
        val single = FeedPoll(listOf("See", "Berge"), 99)
        // Mehrfachauswahl lässt sich nicht nachträglich umstellen …
        assertFalse(message(single).contentEquals(message(single.copy(multi = true))))
        // … das vorzeitige Ende ändert die Signatur nicht (sonst ließe sich der Beitrag danach nicht mehr teilen).
        assertTrue(message(single).contentEquals(message(single.copy(closedAt = 77))))
        assertEquals(single.copy(multi = true, closedAt = 7), Feeds.pollOf("See\nBerge", 99, multi = true, closedAt = 7))
        assertEquals(0, Feeds.validPoll(single.copy(closedAt = -4))!!.closedAt)
        val end = Payload.FeedPollEnd("p1", 8)
        assertEquals(end, Codec.decodePayload(Codec.encodePayload(end)))
        val vote = Payload.FeedVote(anna, "p1", 0, 7, listOf(0, 2))
        assertEquals(vote, Codec.decodePayload(Codec.encodePayload(vote)))
    }

    @Test
    fun aPollKeepsItsQuestion() {
        // Beim Bearbeiten darf der Text nur fallen, wenn ein Foto oder Video bleibt – und nie mit Umfrage.
        val post = FeedPostEntity(authorKey = ben, id = "p1", at = now, receivedAt = now, text = "Frage?")
        assertFalse(Feeds.canLoseText(post))
        assertTrue(Feeds.canLoseText(post.copy(mediaPath = "/f/a.jpg")))
        assertTrue(Feeds.canLoseText(post.copy(fileId = "f1")))
        assertFalse(Feeds.canLoseText(post.copy(mediaPath = "/f/a.jpg", pollOptions = "Ja\nNein")))
    }

    // ---------------------------------------------------------------- Fotos in hoher Qualität

    @Test
    fun onePhotoFilePerPhoto() {
        val ids = listOf("0a".repeat(16), "0b".repeat(16))
        assertEquals(ids, Feeds.decodeFiles(Feeds.encodeFiles(ids)))
        assertNull(Feeds.encodeFiles(emptyList()))
        assertEquals(emptyList<String>(), Feeds.decodeFiles(null))
        // Nur Datei-IDs – nichts, was als Pfad oder Muster taugt.
        assertEquals(listOf("0a".repeat(16)), Feeds.decodeFiles("0a".repeat(16) + "\n../x\n%\n" + "0A".repeat(16)))
        assertTrue(Feeds.photoOffersFit(listOf(offer(1), offer(2)), 2))
        // Nicht genau eins je Foto, kein Bild, zu groß, zweimal dieselbe Datei: dann bleiben die Fotos im Umschlag alles.
        assertFalse(Feeds.photoOffersFit(emptyList(), 0))
        assertFalse(Feeds.photoOffersFit(listOf(offer(1)), 2))
        assertFalse(Feeds.photoOffersFit(listOf(offer(1), offer(2)), 1))
        assertFalse(Feeds.photoOffersFit(listOf(offer(1, mime = "video/mp4")), 1))
        assertFalse(Feeds.photoOffersFit(listOf(offer(1, size = Feeds.MAX_PHOTO_FILE_BYTES + 1)), 1))
        assertFalse(Feeds.photoOffersFit(listOf(offer(1), offer(1)), 2))
        assertFalse(Feeds.photoOffersFit(List(5) { offer(it) }, 5))
        // Vier Vorschauen passen bequem in einen Umschlag.
        assertTrue(Feeds.PREVIEW_LIMIT * Feeds.MAX_IMAGES < Feeds.IMAGE_BUDGET)
    }

    @Test
    fun theSettingIsOffByDefaultAndSurvivesTheFile() {
        assertFalse(FeedPrefs().hqPhotos)
        assertFalse(FeedPrefs.decode(null).hqPhotos)
        // Eine Datei aus der Zeit vor der Einstellung.
        assertFalse(FeedPrefs.decode("keepDays=30\nautoplayVideos=false").hqPhotos)
        val on = FeedPrefs.decode(FeedPrefs(keepDays = 30, hqPhotos = true).encode())
        assertTrue(on.hqPhotos)
        assertEquals(30, on.keepDays)
    }

    // ---------------------------------------------------------------- Signatur

    /** Die signierten Bytes, wie sie vor Umfragen und Foto-Dateien gebildet wurden – unabhängig von FeedAuth nachgebaut. */
    private fun legacyMessage(author: String, id: String, sentAt: Long, text: String?, images: List<ByteArray>, file: FileOffer?, reply: FeedRef?, quote: FeedRef?): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        fun field(bytes: ByteArray?) {
            if (bytes == null) data.writeInt(-1) else {
                data.writeInt(bytes.size)
                data.write(bytes)
            }
        }
        field(author.lowercase().toByteArray())
        field(id.toByteArray())
        data.writeLong(sentAt)
        field(text?.toByteArray())
        data.writeInt(images.size)
        images.forEach { field(Crypto.sha256(it)) }
        field(file?.let { Crypto.sha256(it.fileId, it.key, it.hashes) })
        field(reply?.let { "${it.author}/${it.id}".toByteArray() })
        field(quote?.let { "${it.author}/${it.id}".toByteArray() })
        data.flush()
        return "MeshUp-feed-post/1".toByteArray() + Crypto.sha256(out.toByteArray())
    }

    @Test
    fun postsWithoutPollOrPhotoFilesSignTheSameBytesAsBefore() {
        val images = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4))
        val reply = FeedRef(ben, "x")
        val quote = FeedRef(annaKey, "c1")
        assertArrayEquals(legacyMessage(annaKey, "p1", now, "Hallo", images, null, null, null), FeedAuth.message(annaKey, "p1", now, "Hallo", images, null, null, null))
        assertArrayEquals(legacyMessage(annaKey, "p1", now, null, emptyList(), offer(9, "video/mp4"), reply, quote), FeedAuth.message(annaKey, "p1", now, null, emptyList(), offer(9, "video/mp4"), reply, quote))
        // Ausdrücklich „keine“: dasselbe.
        assertArrayEquals(legacyMessage(annaKey, "p1", now, "Hallo", images, null, null, null), FeedAuth.message(annaKey, "p1", now, "Hallo", images, null, null, null, poll = null, photos = emptyList()))
        // Eine Signatur von früher gilt weiter.
        val old = FeedAuth.sign(annaKey, legacyMessage(annaKey, "p1", now, "Hallo", images, null, null, null), anna, null)
        assertTrue(FeedAuth.verify(annaKey, old, FeedAuth.message(annaKey, "p1", now, "Hallo", images, null, null, null)))
    }

    @Test
    fun pollAndPhotoFilesAreSigned() {
        val images = listOf(byteArrayOf(1, 2, 3))
        val poll = FeedPoll(listOf("Ja", "Nein"), now + day)
        fun message(poll: FeedPoll? = null, photos: List<FileOffer> = emptyList()) = FeedAuth.message(annaKey, "p1", now, "Frage?", images, null, null, null, poll, photos)
        val plain = message()
        val auth = FeedAuth.sign(annaKey, message(poll, listOf(offer(1))), anna, null)
        assertTrue(FeedAuth.verify(annaKey, auth, message(poll, listOf(offer(1)))))
        // Weglassen, andere Antworten, andere Reihenfolge, anderes Ende: alles bricht die Signatur.
        assertFalse(FeedAuth.verify(annaKey, auth, plain))
        assertFalse(FeedAuth.verify(annaKey, auth, message(null, listOf(offer(1)))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll)))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll.copy(options = listOf("Ja", "Doch")), listOf(offer(1)))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll.copy(options = listOf("Nein", "Ja")), listOf(offer(1)))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll.copy(options = listOf("Ja", "Nein", "Egal")), listOf(offer(1)))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll.copy(endsAt = 0), listOf(offer(1)))))
        // Eine andere Datei (ID, Schlüssel oder Block-Prüfsummen), eine mehr, eine andere Reihenfolge.
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll, listOf(offer(2)))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll, listOf(offer(1).copy(key = ByteArray(32))))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll, listOf(offer(1).copy(hashes = ByteArray(64))))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(poll, listOf(offer(1), offer(2)))))
        val two = FeedAuth.sign(annaKey, message(null, listOf(offer(1), offer(2))), anna, null)
        assertFalse(FeedAuth.verify(annaKey, two, message(null, listOf(offer(2), offer(1)))))
        // Name, Typ und Maße des Angebots sind nicht signiert (wie beim Video) – der Inhalt schon.
        assertTrue(FeedAuth.verify(annaKey, auth, message(poll, listOf(offer(1).copy(name = "anders.jpg", width = 9, height = 9)))))
        // Umfrage und Foto-Dateien lassen sich nicht gegeneinander tauschen (Marken davor).
        assertFalse(message(FeedPoll(emptyList())).contentEquals(plain))
    }

    // ---------------------------------------------------------------- Kodierung

    @Test
    fun newPayloadsSurviveTheCodec() {
        val poll = FeedPoll(listOf("Ja", "Nein", "Vielleicht"), now + day)
        val post = Payload.FeedPost("p1", now, "Frage?", image = byteArrayOf(1), poll = poll, photos = listOf(offer(1)))
        val decoded = Codec.decodePayload(Codec.encodePayload(post)) as Payload.FeedPost
        assertEquals(poll, decoded.poll)
        assertArrayEquals(offer(1).fileId, decoded.photos.single().fileId)
        assertArrayEquals(offer(1).hashes, decoded.photos.single().hashes)
        assertEquals("image/jpeg", decoded.photos.single().mime)
        // Ohne die neuen Felder bleibt ein Beitrag, wie er war.
        val plain = Codec.decodePayload(Codec.encodePayload(Payload.FeedPost("p2", now, "Text"))) as Payload.FeedPost
        assertNull(plain.poll)
        assertTrue(plain.photos.isEmpty())
        val boost = Payload.FeedPost("p3", now, boost = FeedBoost(ben, "Ben", "orig", 1, "Frage?", poll = poll, photos = listOf(offer(2), offer(3))))
        val shared = (Codec.decodePayload(Codec.encodePayload(boost)) as Payload.FeedPost).boost!!
        assertEquals(poll, shared.poll)
        assertEquals(2, shared.photos.size)
        assertEquals(Payload.FeedVote(ben, "p1", 2, 7), Codec.decodePayload(Codec.encodePayload(Payload.FeedVote(ben, "p1", 2, 7))))
        assertEquals(Payload.FeedVote(ben, "p1", Feeds.NO_VOTE, 8), Codec.decodePayload(Codec.encodePayload(Payload.FeedVote(ben, "p1", Feeds.NO_VOTE, 8))))
        val stats = Payload.FeedStats("p1", 4, 2, 9, votes = listOf(3, 0, 1))
        assertEquals(stats, Codec.decodePayload(Codec.encodePayload(stats)))
        assertTrue((Codec.decodePayload(Codec.encodePayload(Payload.FeedStats("p1", 4, 2, 9))) as Payload.FeedStats).votes.isEmpty())
        // Ein Abbild mit Umfrage hat Inhalt wie jedes andere (die Frage ist der Text).
        assertTrue(Feeds.hasContent(boost))
    }

    // ---------------------------------------------------------------- Geplante Beiträge

    @Test
    fun whatCanBeScheduled() {
        val at = now + 3600_000
        assertTrue(FeedSchedule.valid("Text", 0, false, emptyList(), at, now))
        assertTrue(FeedSchedule.valid("", 4, false, emptyList(), at, now))
        assertTrue(FeedSchedule.valid("", 0, true, emptyList(), at, now))
        assertTrue(FeedSchedule.valid("Frage?", 2, false, listOf("Ja", "Nein"), at, now))
        // Nichts zu posten, zu viele Fotos, Fotos und Video zugleich.
        assertFalse(FeedSchedule.valid(" ", 0, false, emptyList(), at, now))
        assertFalse(FeedSchedule.valid("Text", 5, false, emptyList(), at, now))
        assertFalse(FeedSchedule.valid("Text", 1, true, emptyList(), at, now))
        // Eine Umfrage braucht ihre Frage und mindestens zwei Antworten.
        assertFalse(FeedSchedule.valid("", 1, false, listOf("Ja", "Nein"), at, now))
        assertFalse(FeedSchedule.valid("Frage?", 0, false, listOf("Ja"), at, now))
        // Zeitpunkt vorbei bzw. mehr als ein Jahr hin – wie bei geplanten Nachrichten.
        assertFalse(FeedSchedule.valid("Text", 0, false, emptyList(), now, now))
        assertFalse(FeedSchedule.valid("Text", 0, false, emptyList(), now - 1, now))
        assertFalse(FeedSchedule.valid("Text", 0, false, emptyList(), now + Scheduling.MAX_AHEAD_MS + 1, now))
    }

    @Test
    fun scheduledContentSurvivesTheDatabase() {
        // Nur Text: keine Spalte nötig.
        assertNull(FeedSchedule.encode(FeedSchedule.Content()))
        assertEquals(FeedSchedule.Content(), FeedSchedule.decode(null))
        assertEquals(FeedSchedule.Content(), FeedSchedule.decode("kein json"))
        val photos = FeedSchedule.Content(images = listOf("0.jpg", "1.png"), pollOptions = listOf("Ja", "Nein"), pollDays = 3, mentions = "[]")
        assertEquals(photos, FeedSchedule.decode(FeedSchedule.encode(photos)))
        assertTrue(photos.hasMedia && photos.hasPoll)
        val video = FeedSchedule.Content(video = "0.mp4", clipStartMs = 1000, clipEndMs = 5000)
        val back = FeedSchedule.decode(FeedSchedule.encode(video))
        assertEquals("0.mp4", back.video)
        assertEquals(1000L, back.clip?.startMs)
        assertEquals(5000L, back.clip?.endMs)
        // Kein Ausschnitt ohne Ende nach dem Anfang; Unbekanntes aus einer späteren Version wird überlesen.
        assertNull(FeedSchedule.Content(video = "0.mp4", clipStartMs = 5000, clipEndMs = 1000).clip)
        assertEquals(listOf("0.jpg"), FeedSchedule.decode("""{"images":["0.jpg"],"spaeter":true}""").images)
    }

    @Test
    fun dueWhenTheTimeHasComeAndNotGivenUp() {
        val post = FeedScheduledEntity("s1", sendAt = now, createdAt = now - 1000, text = "Text")
        assertFalse(FeedSchedule.due(post, now - 1))
        assertTrue(FeedSchedule.due(post, now))
        assertTrue(FeedSchedule.due(post, now + day))
        // Ein begonnener Versuch (Prozess endete mittendrin): einmal von selbst erneut, danach bleibt er mit „Jetzt posten“ stehen.
        assertTrue(FeedSchedule.due(post.copy(attempts = 1), now))
        assertFalse(FeedSchedule.due(post.copy(attempts = FeedSchedule.MAX_ATTEMPTS), now + day))
        assertFalse(FeedSchedule.failed(post.copy(attempts = 1)))
        assertTrue(FeedSchedule.failed(post.copy(attempts = FeedSchedule.MAX_ATTEMPTS)))
    }

    @Test
    fun oneAlarmForMessagesAndPosts() {
        assertNull(Scheduling.earliest(null, null))
        assertEquals(5L, Scheduling.earliest(5, null))
        assertEquals(7L, Scheduling.earliest(null, 7))
        assertEquals(5L, Scheduling.earliest(5, 7))
        assertEquals(5L, Scheduling.earliest(7, 5))
    }

    @Test
    fun theFormerFileIsTakenOver() {
        val stored = FeedSchedule.encodeLegacy(
            listOf(FeedSchedule.Item("b", now + 2000, "Zweiter\nmit Umbruch"), FeedSchedule.Item("a", now + 1000, "Erster")),
        )
        val items = FeedSchedule.decodeLegacy(stored)
        assertEquals(listOf("a", "b"), items.map { it.id })
        assertEquals("Zweiter\nmit Umbruch", items[1].text)
        // Kaputte Zeilen und IDs, die keine sind, fallen weg.
        assertEquals(emptyList<FeedSchedule.Item>(), FeedSchedule.decodeLegacy(null))
        assertEquals(emptyList<FeedSchedule.Item>(), FeedSchedule.decodeLegacy("x\tkeine-zahl\tQQ==\nnur-zwei\t5\n../x\t5\tQQ=="))
    }
}
