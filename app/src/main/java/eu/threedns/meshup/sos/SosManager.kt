package eu.threedns.meshup.sos

import android.content.Context
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.SosAlertEntity
import eu.threedns.meshup.data.db.SosResponseEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.SosHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SosBeacon
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Notruf (SOS): auslösen, mit Standort aktualisieren, beenden – und empfangene Notrufe anzeigen,
 * beantworten und im Mesh weiterreichen.
 *
 * Wege eines Notrufs:
 *  - an die **Notfallkontakte** (Einstellungen) Ende-zu-Ende als [Payload.Sos] über Umschläge – auch
 *    über weiterleitende Geräte und Mesh-Nodes, Store-and-forward; jeder Stand ersetzt den
 *    vorherigen, noch nicht zugestellten;
 *  - nur mit ausdrücklicher Erlaubnis beim Auslösen an **alle Geräte in der Nähe** als signierter
 *    [SosBeacon], den jedes Gerät mit neuer Version weiterreicht ([SosFlood]: Eindeutigkeits-ID,
 *    Hop-Grenze, Ratenbegrenzung, Signatur des Absenders). Fremde sehen Name, Standort und Text.
 *
 * Empfänger bekommen eine Vollbild-Benachrichtigung mit Alarmton ([SosNotifications]) und antworten
 * mit „Gesehen“ oder „Ich komme“ ([Payload.SosReply], Ende-zu-Ende an den Absender). Den Standort
 * aktualisiert der [SosService] (LiveTracker aus dem Live-Standort) alle paar Minuten, bis der
 * Absender beendet.
 *
 * Die Bake trägt und signiert der Kontoschlüssel ([account]) – unter ihm kennen die Kontakte die Person in Not.
 *
 * **Mehrgeräte (Phase 8).** Ein Zweitgerät hat A nicht privat und signiert die Bake mit seinem Geräteschlüssel. Das ist
 * ehrlich: Die Bake sagt genau, welches Gerät sie ausgelöst hat. Kontakte ordnen den Schlüssel über die geprüfte
 * Geräteliste des Kontos ihrem Kontakt zu ([accountOf]) – die Liste beweist mit der Signatur von A und der Zustimmung des
 * Geräts, dass es dazugehört. Eine Bestätigung durch das Hauptgerät kommt nicht in Frage: Im Notfall ist es vielleicht aus
 * oder weit weg, und die Bake muss sofort und ohne Internet funktionieren. Fremde kennen weder Konto noch Liste und sehen
 * wie bisher nur den angegebenen Namen. Baken eines anderen eigenen Geräts zeigt dieses Gerät nicht als fremden Notruf.
 */
class SosManager(
    private val context: Context,
    private val account: KeyPair,
    private val engine: MeshEngine,
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val outbox: Outbox,
    private val settings: SettingsRepository,
    private val notifications: SosNotifications,
    /** Konto hinter dem Schlüssel einer Bake (devices.DeviceLists.accountOf); unbekannte bleiben, wie sie sind. */
    private val accountOf: (String) -> String = { it },
    /** Das eigene Konto (auf einem Zweitgerät nicht der Schlüssel der eigenen Bake). */
    private val ownAccount: String = account.publicKey.toHex(),
) : SosHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dao = db.sos()
    private val myKey = account.publicKey.toHex()
    private val flood = SosFlood(myKey)

    /** Eigener Notruf: Auslösen, Aktualisieren und Beenden nacheinander. */
    private val ownLock = Mutex()

    /** Empfang: nacheinander, damit sich Stände (Umschlag und Flutung) nicht überholen. */
    private val inLock = Mutex()

    /** Zuletzt angenommene Umschlag-Stände bzw. Antworten je Absender (Ratenbegrenzung). */
    private val envelopeLog = HashMap<String, ArrayDeque<Long>>()

    @Volatile private var lastSent = 0L

    init {
        engine.sos = this
        scope.launch {
            runCatching { restoreOwn() }.onFailure { Log.w(TAG, "Eigenen Notruf wiederherstellen", it) }
            // Lebenszeichen: Ohne Standort-Dienst (keine Berechtigung) oder im Stillstand kämen sonst keine
            // Stände mehr – Empfänger schließen einen stummen Notruf nach zwei Stunden. Nur, solange ein eigener läuft.
            launch {
                dao.observeActiveOwn().map { it != null }.distinctUntilChanged().collectLatest { active ->
                    while (active) {
                        delay((lastSent + HEARTBEAT_MS - System.currentTimeMillis()).coerceIn(HEARTBEAT_MIN_WAIT_MS, HEARTBEAT_MS))
                        runCatching { heartbeat() }.onFailure { Log.w(TAG, "Lebenszeichen des Notrufs", it) }
                    }
                }
            }
            // Aufräumen nach Fristen statt alle fünf Minuten: empfangene Notrufe schließen, sobald einer verstummt bzw. zu lange
            // läuft; alte Einträge löschen beim Start und danach selten. Ohne laufende Notrufe ruht die Schleife.
            var lastPurge = 0L
            dao.observeIncoming(Long.MAX_VALUE).distinctUntilChanged().collectLatest { incoming ->
                while (true) {
                    val now = System.currentTimeMillis()
                    val purge = now - lastPurge >= PURGE_MS
                    if (purge) lastPurge = now
                    runCatching {
                        closeStale()
                        if (purge) {
                            dao.deleteOld(now - KEEP_MS)
                            dao.deleteOrphanResponses()
                        }
                    }.onFailure { Log.w(TAG, "Notrufe aufräumen", it) }
                    val stale = incoming.filter { it.endedAt == 0L }.minOfOrNull { minOf(it.updatedAt + STALE_MS, it.receivedAt + MAX_DURATION_MS) }
                    val wait = minOf(stale ?: Long.MAX_VALUE, lastPurge + PURGE_MS) - System.currentTimeMillis()
                    // Schon fällig und trotzdem noch da (Fehler beim Schließen): nicht im Sekundentakt erneut versuchen.
                    delay(if (wait <= 0) RETRY_MS else wait + CLEANUP_SLACK_MS)
                }
            }
        }
    }

    // ---------------------------------------------------------------- Für die Oberfläche

    fun observeActiveOwn(): Flow<SosAlertEntity?> = dao.observeActiveOwn()

    fun observe(id: String): Flow<SosAlertEntity?> = dao.observe(id)

    fun responses(id: String): Flow<List<SosResponseEntity>> = dao.observeResponses(id)

    /** Empfangene Notrufe: laufende und die der letzten Stunde. */
    fun incoming(): Flow<List<SosAlertEntity>> = dao.observeIncoming(System.currentTimeMillis() - RECENT_MS)

    suspend fun activeOwn(): SosAlertEntity? = dao.activeOwn()

    // ---------------------------------------------------------------- Eigener Notruf

    /**
     * Notruf auslösen: an die Notfallkontakte und – nur wenn [nearby] (ausdrücklich erlaubt) – an alle
     * Geräte in der Nähe. [position] = schon bekannter Standort (lat, lon, Genauigkeit). Liefert die ID.
     */
    suspend fun trigger(text: String?, nearby: Boolean, position: Triple<Double, Double, Float>?): String = detached {
        triggerNow(text, nearby, position)
    }

    private suspend fun triggerNow(text: String?, nearby: Boolean, position: Triple<Double, Double, Float>?): String = ownLock.withLock {
        dao.activeOwn()?.let { return@withLock it.id }
        val now = System.currentTimeMillis()
        val contacts = emergencyContacts()
        val alert = SosAlertEntity(
            id = Crypto.randomBytes(SosBeacon.ID_SIZE).toHex(),
            senderKey = myKey,
            name = myName(),
            own = true,
            text = clean(text, SosBeacon.MAX_TEXT),
            startedAt = now,
            receivedAt = now,
            updatedAt = now,
            latitude = position?.first,
            longitude = position?.second,
            accuracy = position?.third ?: 0f,
            locatedAt = if (position != null) now else 0,
            direct = contacts.isNotEmpty(),
            nearby = nearby,
        )
        dao.upsert(alert)
        send(alert, contacts)
        Log.i(TAG, "Notruf ${alert.id.take(8)} ausgelöst: ${contacts.size} Notfallkontakte" + if (nearby) ", Geräte in der Nähe" else "")
        // Standort-Updates im Vordergrunddienst – ausgelöst wird aus der App, also im Vordergrund (Android-Vorgabe).
        if (eu.threedns.meshup.location.LocationProvider(context).hasPermission()) {
            withContext(Dispatchers.Main) { SosService.start(context, now) }
        }
        alert.id
    }

    /** Neuer Standort (vom [SosService]): an alle Empfänger, höchstens alle [MIN_UPDATE_MS]. */
    suspend fun updateLocation(lat: Double, lon: Double, accuracy: Float, force: Boolean = false): Boolean = ownLock.withLock {
        val a = dao.activeOwn() ?: return@withLock false
        val now = System.currentTimeMillis()
        val moved = a.copy(latitude = lat, longitude = lon, accuracy = accuracy, locatedAt = now, updatedAt = now)
        // Der erste Standort ist der wichtigste: sofort, auch kurz nach dem Auslösen.
        val first = a.latitude == null
        if (!force && !first && now - lastSent < MIN_UPDATE_MS) {
            dao.upsert(moved)
            return@withLock true
        }
        val updated = moved.copy(seq = a.seq + 1)
        dao.upsert(updated)
        send(updated, emergencyContacts())
        true
    }

    /** Seit [HEARTBEAT_MS] nichts gesendet: denselben Stand noch einmal (mit neuem Zähler). */
    private suspend fun heartbeat() = ownLock.withLock {
        val a = dao.activeOwn() ?: return@withLock
        if (System.currentTimeMillis() - lastSent < HEARTBEAT_MS) return@withLock
        val again = a.copy(seq = a.seq + 1, updatedAt = System.currentTimeMillis())
        dao.upsert(again)
        send(again, emergencyContacts())
    }

    /** Notruf beenden: Alle Empfänger erfahren es, der Standort wird nicht mehr geteilt. */
    suspend fun end() = detached { endNow() }

    private suspend fun endNow() = ownLock.withLock {
        val a = dao.activeOwn() ?: return@withLock
        val now = System.currentTimeMillis()
        val ended = a.copy(seq = a.seq + 1, endedAt = now, updatedAt = now)
        dao.upsert(ended)
        send(ended, emergencyContacts())
        notifications.cancelOwn()
        SosService.stop(context)
        Log.i(TAG, "Notruf ${a.id.take(8)} beendet")
    }

    /**
     * Stand an die Notfallkontakte (Umschläge) und, falls erlaubt, an alle in der Nähe (Flutung).
     * Updates gehen an die jetzigen Notfallkontakte, das Ende an alle, die den Notruf je bekommen haben.
     */
    private suspend fun send(a: SosAlertEntity, current: List<String>) {
        lastSent = System.currentTimeMillis()
        val ended = a.endedAt > 0
        val recipients = mergeRecipients(a.recipients, current)
        if (recipients != a.recipients) dao.upsert(a.copy(recipients = recipients))
        val contacts = if (ended) splitRecipients(recipients).filter { repo.getContact(it)?.blocked != true } else current
        val payload = Payload.Sos(
            id = a.id,
            startedAt = a.startedAt,
            seq = a.seq,
            at = lastSent,
            lat = a.latitude,
            lon = a.longitude,
            accuracy = a.accuracy,
            locatedAt = a.locatedAt,
            text = a.text,
            ended = ended,
            nearby = a.nearby,
        )
        if (contacts.isNotEmpty()) {
            // Nur der neueste Stand zählt: noch nicht zugestellte ältere ersetzen.
            val tag = "sos:${a.id}"
            db.envelopes().deleteOwnForMessages(listOf(tag))
            val ids = contacts.flatMap { outbox.seal(it, payload, messageId = tag, ttlMillis = ENVELOPE_TTL_MS) }
            outbox.announce(ids)
        }
        if (a.nearby) {
            val beacon = beaconOf(a, lastSent)
            val sent = engine.sendSos(flood.originate(beacon))
            Log.i(TAG, "Notruf ${a.id.take(8)} (Stand ${a.seq}) an $sent Geräte in der Nähe")
        }
    }

    private fun beaconOf(a: SosAlertEntity, sentAt: Long) = SosBeacon(
        id = a.id.hexToBytes(),
        key = account.publicKey,
        name = clean(a.name, SosBeacon.MAX_NAME).orEmpty(),
        startedAt = a.startedAt,
        seq = a.seq,
        sentAt = sentAt,
        lat = a.latitude,
        lon = a.longitude,
        accuracy = a.accuracy,
        locatedAt = if (a.locatedAt > 0) a.locatedAt else 0,
        text = a.text,
        ended = a.endedAt > 0,
    ).signed(account.privateKey)

    /** Nach einem Neustart: Ein laufender eigener Notruf geht weiter an neue Verbindungen in der Nähe. */
    private suspend fun restoreOwn() {
        val a = dao.activeOwn() ?: return
        if (System.currentTimeMillis() - a.startedAt > MAX_DURATION_MS) {
            endNow()
            return
        }
        if (a.nearby) flood.originate(beaconOf(a, a.updatedAt))
    }

    private suspend fun emergencyContacts(): List<String> =
        settings.settings.value.emergencyContacts.filter { key ->
            key != myKey && repo.getContact(key)?.blocked != true
        }

    private fun myName(): String = settings.profile.value.name.ifBlank { ChatRepository.fallbackName(myKey) }

    /**
     * Empfangene Notrufe ohne Lebenszeichen schließen: Der Absender schickt laufend Stände (spätestens
     * alle zwei Minuten); kommt [STALE_MS] lang nichts oder läuft er länger als [MAX_DURATION_MS], ging
     * das Ende wohl verloren. Still, ohne Meldung – ein späterer Stand öffnet ihn wieder.
     */
    private suspend fun closeStale() = inLock.withLock {
        val now = System.currentTimeMillis()
        dao.activeIncoming()
            .filter { now - it.updatedAt > STALE_MS || now - it.receivedAt > MAX_DURATION_MS }
            .forEach {
                dao.upsert(it.copy(endedAt = now))
                notifications.cancelAlarm(it.id)
            }
    }

    // ---------------------------------------------------------------- Flutung

    override fun onSosFrame(peerKey: String, transport: TransportKind, body: ByteArray) {
        if (!transport.nearby) return
        when (val r = flood.receive(peerKey, body)) {
            is SosFlood.Result.Accepted -> {
                if (settings.settings.value.sosRelayActive) r.forward?.let { engine.sendSos(it, except = peerKey) }
                scope.launch { runCatching { onBeacon(r.beacon) }.onFailure { Log.w(TAG, "Notruf aus der Nähe", it) } }
            }
            is SosFlood.Result.Dropped -> when (r.reason) {
                SosFlood.Reason.DUPLICATE, SosFlood.Reason.OUTDATED, SosFlood.Reason.OWN -> Unit
                else -> Log.d(TAG, "Notruf von ${peerKey.take(8)} verworfen: ${r.reason}")
            }
        }
    }

    override fun onSosPeerUp(peerKey: String, transport: TransportKind) {
        if (!transport.nearby) return
        val relay = settings.settings.value.sosRelayActive
        val replay = flood.replay().filter { relay || SosBeacon.decode(it)?.key?.toHex() == myKey }
        if (replay.isEmpty()) return
        scope.launch { replay.forEach { engine.sendSosTo(peerKey, it) } }
    }

    private suspend fun onBeacon(b: SosBeacon) = inLock.withLock {
        // Signiert hat ein Gerät; gemeint ist sein Konto, wenn die geprüfte Geräteliste es nennt (Zweitgeräte).
        val key = accountOf(b.key.toHex())
        if (key == ownAccount) return@withLock
        val contact = repo.getContact(key)
        if (contact?.blocked == true) return@withLock
        // Notrufe von Kontakten kommen immer an, die von Fremden nur mit eingeschalteter Funktion und wenn man das möchte.
        if (contact?.saved != true && !settings.settings.value.sosNearbyActive) return@withLock
        apply(
            id = b.idHex,
            senderKey = key,
            claimedName = b.name,
            seq = b.seq,
            startedAt = b.startedAt,
            lat = b.lat,
            lon = b.lon,
            accuracy = b.accuracy,
            text = b.text,
            ended = b.ended,
            direct = false,
            hops = b.hops,
        )
    }

    // ---------------------------------------------------------------- Notfallkontakt (Umschlag)

    /** Notruf Ende-zu-Ende von [senderKey] (ich bin dort Notfallkontakt). */
    suspend fun onContactSos(senderKey: String, p: Payload.Sos) = inLock.withLock {
        if (!ID.matches(p.id) || !allowed(senderKey)) return@withLock
        val contact = repo.getContact(senderKey)
        if (contact?.saved != true && !settings.settings.value.sosNearbyActive) return@withLock
        val validLocation = p.lat != null && p.lon != null && p.lat in -90.0..90.0 && p.lon in -180.0..180.0
        apply(
            id = p.id,
            senderKey = senderKey,
            claimedName = "",
            seq = p.seq.coerceAtLeast(0),
            startedAt = p.startedAt,
            lat = p.lat.takeIf { validLocation },
            lon = p.lon.takeIf { validLocation },
            accuracy = p.accuracy.takeIf { it.isFinite() }?.coerceIn(0f, 100_000f) ?: 0f,
            text = p.text,
            ended = p.ended,
            direct = true,
            hops = 0,
        )
    }

    /** Einen Stand übernehmen (aus Umschlag oder Flutung, beide mit geprüftem Absender). */
    private suspend fun apply(
        id: String,
        senderKey: String,
        claimedName: String,
        seq: Int,
        startedAt: Long,
        lat: Double?,
        lon: Double?,
        accuracy: Float,
        text: String?,
        ended: Boolean,
        direct: Boolean,
        hops: Int,
    ) {
        if (senderKey == myKey) return
        val existing = dao.get(id)
        // Eine ID gehört dem, der sie zuerst benutzt hat.
        if (existing != null && (existing.senderKey != senderKey || existing.own)) return
        val now = System.currentTimeMillis()
        val contact = repo.getContact(senderKey)
        val name = contact?.displayName() ?: clean(claimedName, SosBeacon.MAX_NAME) ?: existing?.name ?: ChatRepository.fallbackName(senderKey)
        if (existing != null && seq <= existing.seq) {
            // Derselbe Stand auf anderem Weg: nur vermerken, woher er (auch) kam.
            val merged = existing.copy(direct = existing.direct || direct, nearby = existing.nearby || !direct, hops = if (!direct) minOf(existing.hops, hops) else existing.hops)
            if (merged != existing) dao.upsert(merged)
            return
        }
        val hasLocation = lat != null && lon != null
        val alert = SosAlertEntity(
            id = id,
            senderKey = senderKey,
            name = name,
            own = false,
            text = clean(text, SosBeacon.MAX_TEXT),
            startedAt = startedAt,
            receivedAt = existing?.receivedAt ?: now,
            updatedAt = now,
            seq = seq,
            latitude = if (hasLocation) lat else existing?.latitude,
            longitude = if (hasLocation) lon else existing?.longitude,
            accuracy = if (hasLocation) accuracy else existing?.accuracy ?: 0f,
            locatedAt = if (hasLocation) now else existing?.locatedAt ?: 0,
            endedAt = if (ended) existing?.endedAt?.takeIf { it > 0 } ?: now else 0,
            direct = (existing?.direct ?: false) || direct,
            nearby = (existing?.nearby ?: false) || !direct,
            hops = if (!direct) minOf(existing?.hops ?: hops, hops) else existing?.hops ?: 0,
            response = existing?.response ?: 0,
            seenAt = existing?.seenAt ?: 0,
        )
        dao.upsert(alert)
        when {
            existing == null && !ended -> {
                Log.i(TAG, "Notruf ${id.take(8)} von ${senderKey.take(8)}" + if (direct) " (Notfallkontakt)" else " (Nähe, $hops Hops)")
                notifications.alarm(alert)
                if (contact != null) chatNote(senderKey, Strings.get(R.string.sos_chat_started, name))
            }
            // Nur das Ende eines Notrufs, den man gesehen hat, ist eine Nachricht wert.
            ended && existing != null && existing.endedAt == 0L -> {
                Log.i(TAG, "Notruf ${id.take(8)} beendet")
                notifications.ended(alert)
                if (contact != null) chatNote(senderKey, Strings.get(R.string.sos_chat_ended, name))
            }
            // Laufender Notruf mit neuem Stand: Benachrichtigung still auffrischen, solange noch niemand reagiert hat.
            !ended && alert.seenAt == 0L -> notifications.alarm(alert, update = true)
        }
    }

    /** Eintrag im Chat mit dem Absender (Kontakt), damit der Notruf auch im Verlauf steht. */
    private suspend fun chatNote(senderKey: String, text: String) {
        runCatching {
            val conv = repo.ensureDirectConversation(senderKey)
            repo.addSystemMessage(conv.id, text)
        }.onFailure { Log.w(TAG, "Chat-Eintrag zum Notruf", it) }
    }

    // ---------------------------------------------------------------- Antworten

    /** „Gesehen“ ([Payload.SosReply.SEEN]) bzw. „Ich komme“ ([Payload.SosReply.COMING]) an die Person in Not. */
    suspend fun respond(id: String, kind: Int) = detached { respondNow(id, kind) }

    private suspend fun respondNow(id: String, kind: Int) {
        if (kind != Payload.SosReply.SEEN && kind != Payload.SosReply.COMING) return
        val a = dao.get(id) ?: return
        if (a.own) return
        val now = System.currentTimeMillis()
        dao.upsert(a.copy(response = maxOf(a.response, kind), seenAt = a.seenAt.takeIf { it > 0 } ?: now))
        notifications.cancelAlarm(a.id)
        if (a.response >= kind) return
        val reply = Payload.SosReply(id = id, kind = kind, at = now, name = myName())
        outbox.announce(outbox.seal(a.senderKey, reply, ttlMillis = REPLY_TTL_MS))
        Log.i(TAG, "Antwort $kind auf Notruf ${id.take(8)}")
    }

    /** Alarm angesehen: Ton aus, ohne zu antworten. */
    suspend fun markSeen(id: String) {
        val a = dao.get(id) ?: return
        notifications.cancelAlarm(id)
        if (!a.own && a.seenAt == 0L) dao.upsert(a.copy(seenAt = System.currentTimeMillis()))
    }

    /** Antwort auf meinen Notruf – auch von Fremden aus der Nähe. */
    suspend fun onReply(senderKey: String, r: Payload.SosReply) {
        if (!ID.matches(r.id) || (r.kind != Payload.SosReply.SEEN && r.kind != Payload.SosReply.COMING)) return
        val a = dao.get(r.id) ?: return
        val now = System.currentTimeMillis()
        if (!a.own || (a.endedAt > 0 && now - a.endedAt > RECENT_MS) || !allowed(senderKey)) return
        val contact = repo.getContact(senderKey)
        if (contact?.blocked == true) return
        val name = contact?.displayName() ?: clean(r.name, SosBeacon.MAX_NAME) ?: ChatRepository.fallbackName(senderKey)
        val old = dao.response(r.id, senderKey)
        if (old != null && old.kind >= r.kind) return
        dao.upsertResponse(SosResponseEntity(r.id, senderKey, name, r.kind, now))
        notifications.response(name, r.kind)
        Log.i(TAG, "Antwort ${r.kind} von ${senderKey.take(8)} auf meinen Notruf")
    }

    /**
     * Läuft im eigenen Scope zu Ende, auch wenn der Aufrufer abbricht: Die Oberfläche wechselt etwa
     * beim Beenden sofort die Ansicht – ihr Scope endet, das Ende muss trotzdem hinaus.
     */
    private suspend fun <T> detached(block: suspend () -> T): T = scope.async { block() }.await()

    /** Höchstens [MAX_ENVELOPES_PER_MINUTE] Notruf-Umschläge je Absender und Minute. */
    @Synchronized
    private fun allowed(senderKey: String): Boolean {
        val now = System.currentTimeMillis()
        val log = envelopeLog.getOrPut(senderKey) { ArrayDeque() }
        while (log.isNotEmpty() && now - log.first() > 60_000) log.removeFirst()
        if (log.size >= MAX_ENVELOPES_PER_MINUTE) return false
        log.addLast(now)
        if (envelopeLog.size > 256) envelopeLog.entries.removeIf { it.value.isEmpty() }
        return true
    }

    companion object {
        private const val TAG = "Sos"
        private val ID = Regex("[0-9a-f]{32}")

        /** Updates höchstens so oft (Bewegung); dazwischen bleibt der Standort lokal. */
        const val MIN_UPDATE_MS = 30_000L

        /** Länger läuft ein Notruf nicht – danach endet er von selbst. */
        const val MAX_DURATION_MS = 24 * 3600_000L

        /** Notruf-Umschläge leben einen Tag, Antworten sechs Stunden. */
        private const val ENVELOPE_TTL_MS = 24 * 3600_000L
        private const val REPLY_TTL_MS = 6 * 3600_000L
        private const val RECENT_MS = 3600_000L
        private const val KEEP_MS = 7 * 24 * 3600_000L

        /** Alte Notrufe so oft löschen; empfangene schließt die Frist ihres Verstummens ([STALE_MS]). */
        private const val PURGE_MS = 12 * 3600_000L
        private const val CLEANUP_SLACK_MS = 1_000L
        private const val RETRY_MS = 5 * 60_000L

        /** So lange ohne neuen Stand gilt ein empfangener Notruf als nicht mehr laufend. */
        private const val STALE_MS = 2 * 3600_000L
        private const val MAX_ENVELOPES_PER_MINUTE = 20

        /** Ohne neuen Standort spätestens so oft ein Lebenszeichen (geprüft, wenn es fällig wird). */
        const val HEARTBEAT_MS = 3 * 60_000L
        private const val HEARTBEAT_MIN_WAIT_MS = 5_000L

        fun splitRecipients(recipients: String): List<String> = recipients.split(',').filter { it.isNotBlank() }

        /** Bisherige Empfänger plus [current], ohne Doppelte, in fester Reihenfolge. */
        fun mergeRecipients(recipients: String, current: Collection<String>): String =
            (splitRecipients(recipients) + current).distinct().joinToString(",")

        /** Steuerzeichen raus, auf [max] Zeichen kürzen; leer = null. */
        fun clean(text: String?, max: Int): String? =
            text?.filter { it == '\n' || !it.isISOControl() }?.trim()?.take(max)?.ifBlank { null }
    }
}
