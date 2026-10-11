package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.PeerNodeDao
import eu.threedns.meshup.data.db.PeerNodesEntity
import eu.threedns.meshup.mesh.MailboxRules
import eu.threedns.meshup.mesh.NodeHints
import eu.threedns.meshup.mesh.protocol.MailboxHint
import eu.threedns.meshup.networks.NetIds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Mesh-Nodes der Gegenüber merken und nachschlagen ([NodeHints], [PeerNodesEntity]): aus Kontaktkarten, Profilen,
 * Node-Hinweisen und Gruppenständen. Angaben des Gegenübers selbst gelten vor Kontaktkarte und Gruppenstand; eine ältere
 * Angabe des Gegenübers (vertauscht angekommen) ersetzt keine neuere.
 */
class PeerNodes(private val dao: PeerNodeDao) {

    /** Alle bekannten Nodes je Schlüssel (Konto bzw. Gerät) – leer heißt: hat selbst gesagt, dass es keine nutzt. */
    fun observe(): Flow<Map<String, List<String>>> =
        dao.observeAll().map { rows -> rows.associate { it.key to NodeHints.decode(it.nodes) } }.distinctUntilChanged()

    /** Bekannte Nodes zu [keys] (nur die mit Angabe). */
    suspend fun forKeys(keys: Collection<String>): Map<String, List<String>> =
        keys.distinct().chunked(CHUNK).flatMap { dao.getAll(it) }.associate { it.key to NodeHints.decode(it.nodes) }.filterValues { it.isNotEmpty() }

    /** [nodes] aus [source] für [key] übernehmen, soweit sie gelten; [version] = Zeitpunkt laut Gegenüber (0 = unbekannt). */
    suspend fun learn(key: String, nodes: List<String>, source: Int, version: Long = 0, now: Long = System.currentTimeMillis()) {
        if (!NetIds.isKey(key)) return
        val stored = dao.get(key)
        if (source == NodeHints.SOURCE_SELF && stored != null && version < stored.version) return
        val merged = NodeHints.merge(stored?.let { NodeHints.decode(it.nodes) }, stored?.source ?: 0, NodeHints.clean(nodes), source) ?: return
        // Postfächer bleiben – sie ändert nur [learnMailboxes].
        dao.upsert(PeerNodesEntity(key, NodeHints.encode(merged), source, maxOf(version, stored?.version ?: 0), now, stored?.mailboxes))
    }

    /**
     * Postfächer, die [key] selbst nennt (Profil, Node-Hinweis, siehe mesh.Mailbox), übernehmen – nach [learn] mit derselben
     * Angabe; eine ältere Angabe ([version]) ersetzt keine neuere. Leer = er hat keins (mehr).
     */
    suspend fun learnMailboxes(key: String, hints: List<MailboxHint>, version: Long = 0) {
        if (!NetIds.isKey(key)) return
        val stored = dao.get(key) ?: return
        if (version < stored.version) return
        val encoded = MailboxRules.encodeHints(MailboxRules.cleanHints(hints))
        if (encoded != stored.mailboxes) dao.setMailboxes(key, encoded)
    }

    /** Ein Postfach von [key] gilt nicht mehr (der Node kennt es nicht oder lehnt das Token ab) – bis [key] ein neues nennt. */
    suspend fun forgetMailbox(key: String, node: String) {
        val stored = dao.get(key) ?: return
        val left = MailboxRules.decodeHints(stored.mailboxes).filter { it.node != node }
        dao.setMailboxes(key, MailboxRules.encodeHints(left))
    }

    /** Geräte, deren Postfach wir kennen. */
    suspend fun keysWithMailboxes(): List<String> = dao.keysWithMailboxes()

    /** Bekannte Postfächer je Gerät (nur die mit Angabe). */
    suspend fun mailboxesFor(keys: Collection<String>): Map<String, List<MailboxRules.Hint>> =
        keys.distinct().chunked(CHUNK).flatMap { dao.getAll(it) }
            .associate { it.key to MailboxRules.decodeHints(it.mailboxes) }.filterValues { it.isNotEmpty() }

    private companion object {
        const val CHUNK = 500
    }
}
