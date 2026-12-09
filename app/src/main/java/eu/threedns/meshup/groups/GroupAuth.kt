package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList

/**
 * Signierte Gruppenstände prüfen und erzeugen (Format siehe mesh.protocol.GroupStateCodec) – reine Logik ohne Android.
 *
 * Vertrauen kommt allein aus der Gruppen-ID: Sie bindet den Gründer F. Ein Stand gilt, wenn
 *  - Gründer und Zufall in [GroupAuthInfo] die ID ergeben,
 *  - der Admin B, der ihn gesetzt hat, im Stand Admin (und Mitglied) ist,
 *  - B ihn signiert hat – selbst oder mit einem Gerät, das die mitgeschickte, von B signierte Geräteliste nennt (und das
 *    hier nicht als widerrufen bekannt ist),
 *  - und (für Geräte, die die Gruppe noch nicht kennen) eine Kette von Ernennungen B ← X ← … ← F führt, jede vom damals
 *    ernennenden Admin signiert (ebenso gern von einem seiner Geräte).
 *
 * Ein Mitglied ohne Admin-Rechte hat weder eine Ernennung noch kann es fremde signieren – einen Stand, den ein Neuling annimmt,
 * kann es nicht fälschen. Ob ein Admin inzwischen abgesetzt ist, weiß nur, wer einen neueren Stand kennt (groups.GroupStateRules).
 *
 * Grenzen gegen Aufwand: höchstens [MAX_CERTS] Ernennungen und [MAX_LISTS] Gerätelisten je Stand, Ketten bis [MAX_CHAIN]
 * Glieder, beim Prüfen höchstens [MAX_CHECKS] Signaturen je Kette.
 *
 * Dasselbe gilt für Communitys ([verifyCommunity], [signCommunity], docs/communities-meshup.md) – mit eigenen Etiketten für ID,
 * Stand und Ernennungen ([Domain]). Gruppenstände tragen seit Format 2 eine zweite Signatur ([GroupAuthInfo.sig2]).
 */
object GroupAuth {
    const val MAX_CERTS = 128

    /** Länge der Prüfsumme eines Vorschaubilds im Community-Stand (MediaFiles.avatarHash: 16 Byte). */
    const val GROUP_THUMB_HASH_SIZE = 16
    const val MAX_LISTS = 8
    const val MAX_CHAIN = 16
    const val MAX_CHECKS = 64

    sealed interface Check {
        /** Gültig, gesetzt von Admin [by] (Hex); [chained] = Kette bis zum Gründer geprüft. */
        data class Valid(val by: String, val chained: Boolean) : Check

        data class Invalid(val reason: String) : Check
    }

    /** Wofür signiert wird: Gruppen und Communitys haben eigene Etiketten für ID und Ernennungen. */
    enum class Domain {
        GROUP,
        COMMUNITY;

        /** Passen Gründer und Zufall zur ID [id]? */
        fun binds(id: String, founder: ByteArray?, nonce: ByteArray?): Boolean = when (this) {
            GROUP -> GroupStateCodec.binds(id, founder, nonce)
            COMMUNITY -> CommunityCodec.binds(id, founder, nonce)
        }

        fun certMessage(id: String, admin: ByteArray, by: ByteArray): ByteArray = when (this) {
            GROUP -> GroupStateCodec.certMessage(id, admin, by)
            COMMUNITY -> CommunityCodec.certMessage(id, admin, by)
        }

        fun cert(id: String, admin: ByteArray, by: ByteArray, keys: KeyPair, random: ByteArray): AdminCert = when (this) {
            GROUP -> GroupStateCodec.cert(id, admin, by, keys, random)
            COMMUNITY -> CommunityCodec.cert(id, admin, by, keys, random)
        }
    }

    /**
     * Prüft Stand [u] einer Gruppe mit signierter ID. [chain] = auch die Kette der Ernennungen bis zum Gründer verlangen (für
     * Geräte, die die Gruppe noch nicht kennen); [isRevokedDevice] = hier als widerrufen bekannte Geräteschlüssel (Hex).
     * Format 2: Trägt der Stand Beschreibung, „nur Admins senden“, Community oder [GroupAuthInfo.sig2], muss auch sig2 stimmen.
     * Format 3: ebenso sig3 bei „Gruppenanrufe“ bzw. [GroupAuthInfo.sig3]; Format 4: sig4 bei Moderatoren bzw. [GroupAuthInfo.sig4].
     */
    fun verify(u: Payload.GroupUpdate, chain: Boolean, isRevokedDevice: (String) -> Boolean = { false }): Check {
        val a = u.auth
        val format2 = GroupStateCodec.needsFormat2(u)
        val format3 = GroupStateCodec.needsFormat3(u)
        val format4 = GroupStateCodec.needsFormat4(u)
        return verifyCore(Domain.GROUP, u.groupId, a, u.admins, { structureProblem(u) }, chain, isRevokedDevice) { by ->
            buildList {
                add(a?.sig to GroupStateCodec.stateMessage(u, by))
                if (format2) add(a?.sig2 to GroupStateCodec.stateMessage2(u, by))
                if (format3) add(a?.sig3 to GroupStateCodec.stateMessage3(u, by))
                if (format4) add(a?.sig4 to GroupStateCodec.stateMessage4(u, by))
            }
        }
    }

    /**
     * Signatur einer Moderations-Aktion [m] (docs/gruppen-moderatoren.md): vom Moderator [Payload.GroupModeration.by] selbst
     * bzw. von einem Gerät, das eine mitgeschickte, von ihm signierte Geräteliste nennt (und das hier nicht widerrufen ist). Ob
     * by Moderator ist und was die Aktion ändern darf, prüft groups.GroupModRules gegen den eigenen Stand.
     */
    fun verifyModeration(m: Payload.GroupModeration, isRevokedDevice: (String) -> Boolean = { false }): Check {
        if (m.by.size != GroupStateCodec.KEY_SIZE) return Check.Invalid("Länge")
        if (m.signer != null && m.signer.size != GroupStateCodec.KEY_SIZE) return Check.Invalid("Länge des Geräts")
        if (m.sig.size != XEdDSA.SIGNATURE_SIZE) return Check.Invalid("Länge der Signatur")
        if (m.lists.size > MAX_LISTS) return Check.Invalid("zu viele Gerätelisten")
        if (!GroupStateCodec.isSignedId(m.groupId)) return Check.Invalid("keine signierte Gruppen-ID")
        val signer = m.signer?.takeUnless { it.contentEquals(m.by) }
        if (signer != null) {
            val verifier = Verifier(Domain.GROUP, m.groupId, emptyList(), m.lists, isRevokedDevice, MAX_CHECKS)
            if (!verifier.deviceOf(m.by, signer)) return Check.Invalid("Gerät gehört nicht zum Moderator")
        }
        if (!XEdDSA.verify(signer ?: m.by, GroupStateCodec.moderationMessage(m), m.sig)) return Check.Invalid("Signatur ungültig")
        return Check.Valid(m.by.toHex(), chained = false)
    }

    /**
     * Moderations-Aktion [m] (ohne Signatur) als Moderator signieren – mit [keys] (er selbst) bzw. als Gerät mit [deviceList].
     * null = Gerät ohne Geräteliste.
     */
    fun signModeration(m: Payload.GroupModeration, keys: KeyPair, deviceList: SignedDeviceList? = null, random: ByteArray = Crypto.randomBytes(64)): Payload.GroupModeration? {
        val device = keys.publicKey.takeUnless { it.contentEquals(m.by) }
        if (device != null && deviceList == null) return null
        val bare = m.copy(signer = device?.copyOf(), lists = listOfNotNull(deviceList.takeIf { device != null }), sig = ByteArray(XEdDSA.SIGNATURE_SIZE))
        return bare.copy(sig = GroupStateCodec.signModeration(bare, keys, random))
    }

    /**
     * Prüft Stand [c] einer Community (wie [verify]). Format 2: Ist sie aufgelöst, trägt sie Vorschaubilder der Gruppen oder
     * [GroupAuthInfo.sig2], muss auch sig2 stimmen.
     */
    fun verifyCommunity(c: Payload.CommunityUpdate, chain: Boolean, isRevokedDevice: (String) -> Boolean = { false }): Check {
        val a = c.auth
        val format2 = CommunityCodec.needsFormat2(c)
        return verifyCore(Domain.COMMUNITY, c.communityId, a, c.admins.map { it.key }, { communityStructureProblem(c) }, chain, isRevokedDevice) { by ->
            buildList {
                add(a?.sig to CommunityCodec.stateMessage(c, by))
                if (format2) add(a?.sig2 to CommunityCodec.stateMessage2(c, by))
            }
        }
    }

    /**
     * Gemeinsam für Gruppen und Communitys: [signatures] = je verlangte Signatur (null = fehlt) und was sie signiert, für den Admin
     * aus [a] (Konto bzw. Pseudonym).
     */
    private fun verifyCore(
        domain: Domain,
        id: String,
        a: GroupAuthInfo?,
        admins: List<ByteArray>,
        structure: () -> String?,
        chain: Boolean,
        isRevokedDevice: (String) -> Boolean,
        signatures: (ByteArray) -> List<Pair<ByteArray?, ByteArray>>,
    ): Check {
        if (a == null) return Check.Invalid("unsigniert")
        val by = a.by ?: return Check.Invalid("ohne Admin")
        if (a.sig == null) return Check.Invalid("ohne Signatur")
        if (by.size != GroupStateCodec.KEY_SIZE) return Check.Invalid("Länge")
        if (a.signer != null && a.signer.size != GroupStateCodec.KEY_SIZE) return Check.Invalid("Länge des Geräts")
        val label = if (domain == Domain.GROUP) "Gruppen-ID" else "Community-ID"
        if (!GroupStateCodec.isSignedId(id)) return Check.Invalid("keine signierte $label")
        if (!domain.binds(id, a.founder, a.nonce)) return Check.Invalid("Gründer passt nicht zur $label")
        if (a.certs.size > MAX_CERTS || a.lists.size > MAX_LISTS) return Check.Invalid("zu viele Ernennungen")
        structure()?.let { return Check.Invalid(it) }
        if (admins.none { it.contentEquals(by) }) return Check.Invalid("kein Admin im eigenen Stand")
        val verifier = Verifier(domain, id, a.certs, a.lists, isRevokedDevice, MAX_CHECKS)
        val signer = a.signer?.takeUnless { it.contentEquals(by) }
        if (signer != null && !verifier.deviceOf(by, signer)) return Check.Invalid("Gerät gehört nicht zum Admin")
        for ((sig, message) in signatures(by)) {
            if (sig == null) return Check.Invalid("ohne Signatur (Format 2)")
            if (sig.size != XEdDSA.SIGNATURE_SIZE) return Check.Invalid("Länge")
            if (!XEdDSA.verify(signer ?: by, message, sig)) return Check.Invalid("Signatur ungültig")
        }
        if (chain && verifier.chain(by, a.founder) == null) return Check.Invalid("keine Kette von Ernennungen bis zum Gründer")
        return Check.Valid(by.toHex(), chained = chain)
    }

    /**
     * Aufbau eines signierten Stands: alle Schlüssel 32 Byte, keiner doppelt, Admins und anonyme sind Mitglieder. Ältere,
     * unsignierte Stände prüft das nicht (dort filtert der Empfang wie bisher).
     */
    fun structureProblem(u: Payload.GroupUpdate): String? {
        val keys = u.members.map { it.key } + u.admins + u.anonymous + u.banned.map { it.key }
        if (keys.any { it.size != GroupStateCodec.KEY_SIZE }) return "Schlüssellänge"
        val members = u.members.map { it.key.toHex() }.toSet()
        if (members.size != u.members.size) return "Mitglied doppelt"
        val admins = u.admins.map { it.toHex() }
        val anonymous = u.anonymous.map { it.toHex() }
        if (admins.toSet().size != admins.size || anonymous.toSet().size != anonymous.size) return "Admin doppelt"
        if (u.banned.map { it.key.toHex() }.toSet().size != u.banned.size) return "Sperre doppelt"
        if (!members.containsAll(admins) || !members.containsAll(anonymous)) return "Admin ohne Mitgliedschaft"
        // Format 4: Moderatoren sind Mitglieder, keine Admins, keiner doppelt.
        u.moderators?.let { list ->
            if (list.any { it.size != GroupStateCodec.KEY_SIZE }) return "Schlüssellänge"
            val mods = list.map { it.toHex() }
            if (mods.toSet().size != mods.size) return "Moderator doppelt"
            if (!members.containsAll(mods)) return "Moderator ohne Mitgliedschaft"
            if (mods.any { it in admins }) return "Moderator ist Admin"
        }
        u.description?.let { if (it.length > GroupStateCodec.MAX_DESCRIPTION) return "Beschreibung zu lang" }
        u.communityId?.let { if (!CommunityCodec.isValidId(it)) return "Community-ID" }
        return null
    }

    /**
     * Aufbau eines Community-Stands: Admins 32 Byte und nicht doppelt, Ankündigungsgruppe und Gruppen mit gültiger ID, keine
     * doppelt, höchstens [CommunityCodec.MAX_GROUPS] Gruppen und [CommunityCodec.MAX_ADMINS] Admins.
     */
    fun communityStructureProblem(c: Payload.CommunityUpdate): String? {
        if (c.admins.any { it.key.size != GroupStateCodec.KEY_SIZE }) return "Schlüssellänge"
        if (c.admins.map { it.key.toHex() }.toSet().size != c.admins.size) return "Admin doppelt"
        if (c.admins.isEmpty() || c.admins.size > CommunityCodec.MAX_ADMINS) return "Zahl der Admins"
        if (!GroupStateCodec.isSignedId(c.announcement)) return "Ankündigungsgruppe"
        if (c.groups.size > CommunityCodec.MAX_GROUPS) return "zu viele Gruppen"
        val ids = c.groups.map { it.groupId }
        if (ids.toSet().size != ids.size || c.announcement in ids) return "Gruppe doppelt"
        if (ids.any { !GroupStateCodec.isSignedId(it) }) return "Gruppen-ID"
        if (c.groups.any { g -> g.admins.size > CommunityCodec.MAX_GROUP_ADMINS || g.admins.any { it.size != GroupStateCodec.KEY_SIZE } }) return "Admins einer Gruppe"
        if (c.groups.any { g -> g.avatarHash != null && g.avatarHash.size != GROUP_THUMB_HASH_SIZE }) return "Vorschaubild einer Gruppe"
        c.description?.let { if (it.length > GroupStateCodec.MAX_DESCRIPTION) return "Beschreibung zu lang" }
        return null
    }

    /**
     * Kürzeste gültige Kette von Ernennungen für [admin] bis zum Gründer [founder] aus [certs] (leer, wenn [admin] der Gründer
     * ist); null = keine.
     */
    fun chainOf(
        groupId: String,
        admin: ByteArray,
        founder: ByteArray,
        certs: List<AdminCert>,
        lists: List<SignedDeviceList>,
        isRevokedDevice: (String) -> Boolean = { false },
        domain: Domain = Domain.GROUP,
    ): List<AdminCert>? = Verifier(domain, groupId, certs, lists, isRevokedDevice, MAX_CHECKS).chain(admin, founder)

    /** Wer signiert: Admin [by] (Konto bzw. Pseudonym) mit [keys] – by selbst oder ein Gerät von by mit [deviceList]. */
    class Signer(val by: ByteArray, val keys: KeyPair, val deviceList: SignedDeviceList? = null) {
        val device: ByteArray? get() = keys.publicKey.takeUnless { it.contentEquals(by) }
    }

    /**
     * Ergebnis von [sign]: [update] mit Signatur; [certs] und [lists] = was dieses Gerät danach weiß (neue Ernennungen
     * dazu); [unchained] = Admins des Stands ohne Kette bis zum Gründer (Neulinge nähmen ihre Stände nicht an).
     */
    class Signed(val update: Payload.GroupUpdate, val certs: List<AdminCert>, val lists: List<SignedDeviceList>, val unchained: List<String>)

    /** Wie [Signed], für eine Community ([signCommunity]). */
    class SignedCommunity(val update: Payload.CommunityUpdate, val certs: List<AdminCert>, val lists: List<SignedDeviceList>, val unchained: List<String>)

    /** Gemeinsames Ergebnis beim Signieren: Vertrauensdaten (ohne Signatur des Stands) und was das Gerät danach weiß. */
    private class Parts(val auth: GroupAuthInfo, val certs: List<AdminCert>, val lists: List<SignedDeviceList>, val unchained: List<String>)

    /**
     * Stand [u] (ohne [Payload.GroupUpdate.auth]) als Admin signieren. Für jeden Admin des Stands geht eine Kette bis zum
     * Gründer mit; fehlt einem eine (eben ernannt, oder nach dem Weggang des letzten Admins), ernennt ihn der Signierende –
     * sofern er selbst eine hat. Signiert das Hauptgerät als Konto, ersetzt es Ernennungen, die eins seiner Geräte für das
     * Konto ausgestellt hat, durch eigene: Sie hängen dann an keiner Geräteliste mehr (ein später widerrufenes Gerät nähme
     * seine Ernennungen sonst mit). null = keine signierte Gruppe, Gründer passt nicht oder [signer] ist kein Admin im Stand.
     */
    fun sign(
        u: Payload.GroupUpdate,
        founder: ByteArray,
        nonce: ByteArray,
        signer: Signer,
        known: List<AdminCert>,
        lists: List<SignedDeviceList>,
        isRevokedDevice: (String) -> Boolean = { false },
        random: () -> ByteArray = { Crypto.randomBytes(64) },
    ): Signed? {
        if (!GroupStateCodec.isSignedId(u.groupId)) return null
        val parts = signCore(Domain.GROUP, u.groupId, u.admins, founder, nonce, signer, known, lists, isRevokedDevice, random) ?: return null
        // Format 1 für ältere Versionen, Format 2 (mit Beschreibung, „nur Admins senden“, Community), 3 („Gruppenanrufe“) und 4
        // (Moderatoren) für neue.
        val bare = u.copy(auth = null)
        val sig = GroupStateCodec.signState(bare, signer.by, signer.keys, random())
        val sig2 = GroupStateCodec.signState2(bare, signer.by, signer.keys, random())
        val sig3 = GroupStateCodec.signState3(bare, signer.by, signer.keys, random())
        val sig4 = GroupStateCodec.signState4(bare, signer.by, signer.keys, random())
        return Signed(u.copy(auth = parts.auth.copy(sig = sig, sig2 = sig2, sig3 = sig3, sig4 = sig4)), parts.certs, parts.lists, parts.unchained)
    }

    /** Community-Stand [c] als Admin signieren – wie [sign], mit den Ernennungen der Community. */
    fun signCommunity(
        c: Payload.CommunityUpdate,
        founder: ByteArray,
        nonce: ByteArray,
        signer: Signer,
        known: List<AdminCert>,
        lists: List<SignedDeviceList>,
        isRevokedDevice: (String) -> Boolean = { false },
        random: () -> ByteArray = { Crypto.randomBytes(64) },
    ): SignedCommunity? {
        if (!CommunityCodec.isValidId(c.communityId)) return null
        val parts = signCore(Domain.COMMUNITY, c.communityId, c.admins.map { it.key }, founder, nonce, signer, known, lists, isRevokedDevice, random) ?: return null
        // Format 1 für ältere Versionen, Format 2 (aufgelöst, Vorschaubilder der Gruppen) für neue.
        val bare = c.copy(auth = null)
        val sig = CommunityCodec.signState(bare, signer.by, signer.keys, random())
        val sig2 = CommunityCodec.signState2(bare, signer.by, signer.keys, random())
        return SignedCommunity(c.copy(auth = parts.auth.copy(sig = sig, sig2 = sig2)), parts.certs, parts.lists, parts.unchained)
    }

    private fun signCore(
        domain: Domain,
        id: String,
        admins: List<ByteArray>,
        founder: ByteArray,
        nonce: ByteArray,
        signer: Signer,
        known: List<AdminCert>,
        lists: List<SignedDeviceList>,
        isRevokedDevice: (String) -> Boolean,
        random: () -> ByteArray,
    ): Parts? {
        if (!domain.binds(id, founder, nonce)) return null
        val by = signer.by
        if (admins.none { it.contentEquals(by) }) return null
        val device = signer.device
        if (device != null && signer.deviceList == null) return null
        val allLists = (listOfNotNull(signer.deviceList) + lists).distinctBy { it.sig.toHex() }
        val certs = known.map { c ->
            if (device == null && c.by.contentEquals(by) && c.signer != null) domain.cert(id, c.admin, by, signer.keys, random()) else c
        }.distinctBy { it.sig.toHex() }.toMutableList()
        // Beim Signieren ohne Obergrenze: Die Ernennungen kennt dieses Gerät schon, jede wird höchstens einmal geprüft.
        val verifier = Verifier(domain, id, certs, allLists, isRevokedDevice, Int.MAX_VALUE)
        val own = verifier.chain(by, founder)
        val chains = LinkedHashMap<String, AdminCert>()
        val unchained = mutableListOf<String>()
        for (admin in admins.sortedWith(DeviceListCodec::compareBytes)) {
            var chain = verifier.chain(admin, founder)
            if (chain == null && own != null && !admin.contentEquals(by)) {
                val issued = domain.cert(id, admin, by, signer.keys, random())
                certs += issued
                verifier.trust(issued)
                chain = listOf(issued) + own
            }
            if (chain == null) unchained += admin.toHex() else chain.forEach { chains[it.sig.toHex()] = it }
        }
        val included = chains.values.toList()
        // Gerätelisten nur, soweit Geräte signiert haben: dieses selbst und Geräte in den Ketten.
        val devices = (included.mapNotNull { c -> c.signer?.let { c.by to it } } + listOfNotNull(device?.let { by to it }))
            .filter { (account, key) -> !account.contentEquals(key) }
        val usedLists = allLists.filter { list ->
            val body = DeviceListCodec.decodeBody(list.body) ?: return@filter false
            devices.any { (account, key) -> body.account.contentEquals(account) && body.devices.any { it.key.contentEquals(key) } }
        }.take(MAX_LISTS)
        val auth = GroupAuthInfo(
            founder = founder.copyOf(),
            nonce = nonce.copyOf(),
            by = by.copyOf(),
            signer = device?.copyOf(),
            certs = included.take(MAX_CERTS),
            lists = usedLists,
        )
        return Parts(auth, certs, allLists, unchained)
    }

    /** Prüft Ernennungen und Geräte eines Stands; merkt sich Ergebnisse, zählt Signaturprüfungen bis [budget]. */
    private class Verifier(
        private val domain: Domain,
        private val groupId: String,
        certs: List<AdminCert>,
        private val lists: List<SignedDeviceList>,
        private val isRevokedDevice: (String) -> Boolean,
        private val budget: Int,
    ) {
        private val certs = certs.toMutableList()
        private val valid = HashMap<Int, Boolean>()
        private val devices = HashMap<String, Boolean>()
        private var checks = 0

        /** Selbst eben ausgestellt – gilt ohne Prüfung. */
        fun trust(cert: AdminCert) {
            certs += cert
            valid[certs.lastIndex] = true
        }

        private fun spend(): Boolean = checks++ < budget

        /** Gehört Gerät [device] laut einer mitgeschickten, von [account] signierten Liste zu [account]? */
        fun deviceOf(account: ByteArray, device: ByteArray): Boolean {
            val accountHex = account.toHex()
            val deviceHex = device.toHex()
            return devices.getOrPut("$accountHex/$deviceHex") {
                if (isRevokedDevice(deviceHex)) return@getOrPut false
                lists.any { list ->
                    // Erst billig vorsortieren: nur Listen dieses Kontos, die das Gerät nennen.
                    val body = DeviceListCodec.decodeBody(list.body) ?: return@any false
                    if (!body.account.contentEquals(account) || body.devices.none { it.key.contentEquals(device) }) return@any false
                    if (!spend()) return@any false
                    val checked = (DeviceListRules.check(accountHex, list) as? DeviceListRules.Check.Valid)?.list ?: return@any false
                    checked.devices.any { it.key == deviceHex } && deviceHex !in checked.revoked
                }
            }
        }

        private fun valid(i: Int): Boolean = valid.getOrPut(i) {
            val c = certs[i]
            if (c.admin.size != GroupStateCodec.KEY_SIZE || c.by.size != GroupStateCodec.KEY_SIZE || c.sig.size != XEdDSA.SIGNATURE_SIZE) {
                return@getOrPut false
            }
            val signer = c.signer?.takeUnless { it.contentEquals(c.by) }
            if (signer != null && (signer.size != GroupStateCodec.KEY_SIZE || !deviceOf(c.by, signer))) return@getOrPut false
            spend() && XEdDSA.verify(signer ?: c.by, domain.certMessage(groupId, c.admin, c.by), c.sig)
        }

        /** Kürzeste Kette für [admin] bis [founder] (Breitensuche rückwärts über die Ernennungen); null = keine. */
        fun chain(admin: ByteArray, founder: ByteArray): List<AdminCert>? {
            val founderHex = founder.toHex()
            val start = admin.toHex()
            if (start == founderHex) return emptyList()
            val byAdmin = certs.indices.groupBy { certs[it].admin.toHex() }
            val visited = hashSetOf(start)
            val queue = ArrayDeque(listOf(start to emptyList<Int>()))
            while (queue.isNotEmpty()) {
                val (key, path) = queue.removeFirst()
                if (path.size >= MAX_CHAIN) continue
                for (i in byAdmin[key].orEmpty()) {
                    val next = certs[i].by.toHex()
                    if (next in visited || !valid(i)) continue
                    val longer = path + i
                    if (next == founderHex) return longer.map { certs[it] }
                    visited += next
                    queue += next to longer
                }
            }
            return null
        }
    }
}
