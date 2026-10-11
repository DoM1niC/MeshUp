package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.mesh.protocol.AdminCert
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
 */
object GroupAuth {
    const val MAX_CERTS = 128
    const val MAX_LISTS = 8
    const val MAX_CHAIN = 16
    const val MAX_CHECKS = 64

    sealed interface Check {
        /** Gültig, gesetzt von Admin [by] (Hex); [chained] = Kette bis zum Gründer geprüft. */
        data class Valid(val by: String, val chained: Boolean) : Check

        data class Invalid(val reason: String) : Check
    }

    /**
     * Prüft Stand [u] einer Gruppe mit signierter ID. [chain] = auch die Kette der Ernennungen bis zum Gründer verlangen (für
     * Geräte, die die Gruppe noch nicht kennen); [isRevokedDevice] = hier als widerrufen bekannte Geräteschlüssel (Hex).
     */
    fun verify(u: Payload.GroupUpdate, chain: Boolean, isRevokedDevice: (String) -> Boolean = { false }): Check {
        val a = u.auth ?: return Check.Invalid("unsigniert")
        val by = a.by ?: return Check.Invalid("ohne Admin")
        val sig = a.sig ?: return Check.Invalid("ohne Signatur")
        if (by.size != GroupStateCodec.KEY_SIZE || sig.size != XEdDSA.SIGNATURE_SIZE) return Check.Invalid("Länge")
        if (a.signer != null && a.signer.size != GroupStateCodec.KEY_SIZE) return Check.Invalid("Länge des Geräts")
        if (!GroupStateCodec.isSignedId(u.groupId)) return Check.Invalid("keine signierte Gruppen-ID")
        if (!GroupStateCodec.binds(u.groupId, a.founder, a.nonce)) return Check.Invalid("Gründer passt nicht zur Gruppen-ID")
        if (a.certs.size > MAX_CERTS || a.lists.size > MAX_LISTS) return Check.Invalid("zu viele Ernennungen")
        structureProblem(u)?.let { return Check.Invalid(it) }
        if (u.admins.none { it.contentEquals(by) }) return Check.Invalid("kein Admin im eigenen Stand")
        val verifier = Verifier(u.groupId, a.certs, a.lists, isRevokedDevice, MAX_CHECKS)
        val signer = a.signer?.takeUnless { it.contentEquals(by) }
        if (signer != null && !verifier.deviceOf(by, signer)) return Check.Invalid("Gerät gehört nicht zum Admin")
        if (!XEdDSA.verify(signer ?: by, GroupStateCodec.stateMessage(u, by), sig)) return Check.Invalid("Signatur ungültig")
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
    ): List<AdminCert>? = Verifier(groupId, certs, lists, isRevokedDevice, MAX_CHECKS).chain(admin, founder)

    /** Wer signiert: Admin [by] (Konto bzw. Pseudonym) mit [keys] – by selbst oder ein Gerät von by mit [deviceList]. */
    class Signer(val by: ByteArray, val keys: KeyPair, val deviceList: SignedDeviceList? = null) {
        val device: ByteArray? get() = keys.publicKey.takeUnless { it.contentEquals(by) }
    }

    /**
     * Ergebnis von [sign]: [update] mit Signatur; [certs] und [lists] = was dieses Gerät danach weiß (neue Ernennungen
     * dazu); [unchained] = Admins des Stands ohne Kette bis zum Gründer (Neulinge nähmen ihre Stände nicht an).
     */
    class Signed(val update: Payload.GroupUpdate, val certs: List<AdminCert>, val lists: List<SignedDeviceList>, val unchained: List<String>)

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
        if (!GroupStateCodec.isSignedId(u.groupId) || !GroupStateCodec.binds(u.groupId, founder, nonce)) return null
        val by = signer.by
        if (u.admins.none { it.contentEquals(by) }) return null
        val device = signer.device
        if (device != null && signer.deviceList == null) return null
        val allLists = (listOfNotNull(signer.deviceList) + lists).distinctBy { it.sig.toHex() }
        val certs = known.map { c ->
            if (device == null && c.by.contentEquals(by) && c.signer != null) GroupStateCodec.cert(u.groupId, c.admin, by, signer.keys, random()) else c
        }.distinctBy { it.sig.toHex() }.toMutableList()
        // Beim Signieren ohne Obergrenze: Die Ernennungen kennt dieses Gerät schon, jede wird höchstens einmal geprüft.
        val verifier = Verifier(u.groupId, certs, allLists, isRevokedDevice, Int.MAX_VALUE)
        val own = verifier.chain(by, founder)
        val chains = LinkedHashMap<String, AdminCert>()
        val unchained = mutableListOf<String>()
        for (admin in u.admins.sortedWith(DeviceListCodec::compareBytes)) {
            var chain = verifier.chain(admin, founder)
            if (chain == null && own != null && !admin.contentEquals(by)) {
                val issued = GroupStateCodec.cert(u.groupId, admin, by, signer.keys, random())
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
        val sig = GroupStateCodec.signState(u, by, signer.keys, random())
        val auth = GroupAuthInfo(
            founder = founder.copyOf(),
            nonce = nonce.copyOf(),
            by = by.copyOf(),
            signer = device?.copyOf(),
            sig = sig,
            certs = included.take(MAX_CERTS),
            lists = usedLists,
        )
        return Signed(u.copy(auth = auth), certs, allLists, unchained)
    }

    /** Prüft Ernennungen und Geräte eines Stands; merkt sich Ergebnisse, zählt Signaturprüfungen bis [budget]. */
    private class Verifier(
        groupId: String,
        certs: List<AdminCert>,
        private val lists: List<SignedDeviceList>,
        private val isRevokedDevice: (String) -> Boolean,
        private val budget: Int,
    ) {
        private val groupId = groupId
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
            spend() && XEdDSA.verify(signer ?: c.by, GroupStateCodec.certMessage(groupId, c.admin, c.by), c.sig)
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
