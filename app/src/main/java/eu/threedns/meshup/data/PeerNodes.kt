package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.PeerNodeDao
import eu.threedns.meshup.data.db.PeerNodesEntity
import eu.threedns.meshup.mesh.NodeHints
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
        dao.upsert(PeerNodesEntity(key, NodeHints.encode(merged), source, maxOf(version, stored?.version ?: 0), now))
    }

    private companion object {
        const val CHUNK = 500
    }
}
