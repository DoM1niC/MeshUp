package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex

/**
 * Sammel-Ablage beim Absender (docs/plan-sender-keys.md Etappe 1) – ohne Android, getestet.
 *
 * Geht derselbe Inhalt an viele Geräte (Gruppennachricht, Ankündigung, Gruppen- und Community-Stand), versiegelt die Outbox ihn
 * wie bisher je Gerät als gewöhnlichen Umschlag – der Postausgang bleibt die Wahrheit, Häkchen und Quittungen laufen wie immer.
 * Zusätzlich merkt sie sich hier den Inhalt **einmal** als verschlüsselten Blob ([Content], [SharedContent]) und je Umschlag einen
 * Verweis ([Ref]: Gerät, der kleine Inhalt [eu.threedns.meshup.mesh.protocol.Payload.Shared] samt Hülle, Ablauf). Die Mailbox legt
 * für nicht verbundene Geräte, deren Postfach-Hinweis es erlaubt, dann **eine** Sammel-Ablage je Inhalt und Node ab (mbox-fan,
 * [FanPlan]) statt je Gerät den ganzen Umschlag.
 *
 * Nur im Speicher und begrenzt ([MAX_BYTES], [MAX_AGE_MS]): Nach einem Neustart oder wenn der Platz knapp wird, gehen die
 * Umschläge eben einzeln ins Postfach bzw. direkt – wie bisher, nur teurer. Nach einer Sammel-Ablage gehen die vollständigen
 * Umschläge [GRACE_MS] lang nicht über Tunnel am Mesh-Node ([recentlyFanned], MeshEngine.onLinkUp): Der Empfänger holt sie
 * gerade aus dem Postfach; danach (falls er es doch nicht tat) wieder wie bisher.
 */
class FanStore(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = MAX_BYTES,
    private val maxAgeMs: Long = MAX_AGE_MS,
) {
    /** Ein Inhalt: [key] = SHA-256 des kodierten Inhalts (gleiche Inhalte fallen zusammen), [blob] verschlüsselt. */
    class Content(val key: String, val blob: SharedContent.Blob, val createdAt: Long) {
        /** Nodes, die den Blob schon haben – weitere Anfragen nennen dort nur seine ID. */
        val nodes: MutableSet<String> = HashSet()
    }

    /**
     * Verweis eines gewöhnlichen Umschlags [envelopeId] an Gerät [device] auf [content]: [payload] = der kleine Inhalt für dieses
     * Gerät (Payload.Shared mit ID und Quittungsgeheimnis des Umschlags, in derselben Hülle), [expiresAt] und [hops] wie der
     * Umschlag.
     */
    class Ref(val envelopeId: String, val content: String, val device: String, val payload: ByteArray, val expiresAt: Long, val hops: Int)

    private val contents = LinkedHashMap<String, Content>()
    private val refs = HashMap<String, Ref>()
    private val fanned = LinkedHashMap<String, Long>()
    private var bytes = 0L

    /** Blob zu [inner] (kodierter Inhalt) – neu verschlüsselt oder der vorhandene. */
    @Synchronized
    fun contentFor(inner: ByteArray): Content {
        prune()
        val key = Crypto.sha256(inner).toHex()
        contents[key]?.let { return it }
        val c = Content(key, SharedContent.seal(inner), clock())
        contents[key] = c
        bytes += c.blob.data.size
        trim()
        return c
    }

    @Synchronized
    fun add(ref: Ref) {
        if (ref.content in contents) refs[ref.envelopeId] = ref
    }

    @Synchronized
    fun ref(envelopeId: String): Ref? = refs[envelopeId]?.takeIf { it.content in contents && it.expiresAt > clock() }

    @Synchronized
    fun content(key: String): Content? = contents[key]

    /** Umschlag [envelopeId] ist erledigt – per Sammel-Ablage im Postfach ([viaFan]) oder auf anderem Weg. */
    @Synchronized
    fun done(envelopeId: String, viaFan: Boolean) {
        refs.remove(envelopeId)
        if (viaFan) {
            fanned[envelopeId] = clock()
            while (fanned.size > MAX_FANNED) fanned.remove(fanned.keys.first())
        }
    }

    /** Eben per Sammel-Ablage abgelegt: den vollständigen Umschlag vorerst nicht über einen Tunnel schicken. */
    @Synchronized
    fun recentlyFanned(envelopeId: String): Boolean = fanned[envelopeId]?.let { clock() - it < GRACE_MS } == true

    @Synchronized
    fun size(): Int = refs.size

    /** Alte Inhalte (und solche ohne Verweis nach [IDLE_MS]) samt ihren Verweisen weg. */
    private fun prune() {
        val now = clock()
        val used = refs.values.mapTo(HashSet()) { it.content }
        contents.values.filter { now - it.createdAt > maxAgeMs || (it.key !in used && now - it.createdAt > IDLE_MS) }.forEach { drop(it.key) }
        refs.values.removeAll { it.expiresAt <= now }
        fanned.values.removeAll { now - it >= GRACE_MS }
    }

    /** Über [maxBytes]: die ältesten Inhalte zuerst. */
    private fun trim() {
        while (bytes > maxBytes && contents.size > 1) drop(contents.keys.first())
    }

    private fun drop(key: String) {
        val c = contents.remove(key) ?: return
        bytes -= c.blob.data.size
        refs.values.removeAll { it.content == key }
    }

    companion object {
        const val MAX_BYTES = 32L * 1024 * 1024
        const val MAX_AGE_MS = 6 * 3600_000L
        const val IDLE_MS = 10 * 60_000L
        const val GRACE_MS = 10 * 60_000L
        private const val MAX_FANNED = 20_000
    }
}

/** Wer per Sammel-Ablage geht und wie die Anfragen aussehen – ohne Android, getestet. */
object FanPlan {
    /** Ab so vielen Geräten mit demselben Inhalt am selben Node lohnt eine Sammel-Ablage (eine Anfrage statt mehrerer). */
    const val MIN_ITEMS = 2

    /** Platz in einer Anfrage für JSON drumherum (Typ, ref, blobId). */
    private const val OVERHEAD = 4096

    /** Ein Umschlag [envelopeId] an Gerät [device] mit Inhalt [content], abzulegen im Postfach [hint]. */
    data class Pick(val envelopeId: String, val device: String, val content: String, val hint: MailboxRules.Hint)

    /**
     * Geht [envelopeId] per Sammel-Ablage? Nur mit Verweis ([ref], also ein Inhalt an mehrere), nur in ein Postfach, dessen
     * Hinweis es erlaubt ([MailboxRules.Hint.shared] – ältere Versionen nennen es nicht), an einem verbundenen Node mit der
     * Fähigkeit ([fanNodes]). null = wie bisher einzeln.
     */
    fun pick(envelopeId: String, device: String, ref: FanStore.Ref?, hints: List<MailboxRules.Hint>, fanNodes: Set<String>): Pick? {
        if (ref == null || ref.device != device) return null
        val hint = MailboxRules.target(hints.filter { it.shared }, fanNodes) ?: return null
        return Pick(envelopeId, device, ref.content, hint)
    }

    /** Sammel-Ablagen je Inhalt und Node – nur ab [min] Geräten; alles andere geht einzeln. */
    fun groups(picks: List<Pick>, min: Int = MIN_ITEMS): List<List<Pick>> =
        picks.groupBy { it.content to it.hint.node }.values.filter { it.size >= min }

    /**
     * Einträge (JSON-Längen [sizes]) auf Anfragen verteilen: höchstens [maxItems] je Anfrage, und jede passt samt Blob ([blobChars]
     * als Base64) in eine Nachricht von [limit] Zeichen – auch eine, die den Blob erneut mitschicken muss (`missing`).
     */
    fun chunks(sizes: List<Int>, blobChars: Int, limit: Int, maxItems: Int): List<IntRange> {
        val room = limit - blobChars - OVERHEAD
        if (room <= 0 || maxItems <= 0) return emptyList()
        val out = mutableListOf<IntRange>()
        var start = 0
        var used = 0
        for (i in sizes.indices) {
            val n = sizes[i] + 1
            if (n > room) return out.also { if (start < i) it += start until i } // ein einzelner Eintrag zu groß: Rest einzeln
            if (i > start && (used + n > room || i - start >= maxItems)) {
                out += start until i
                start = i
                used = 0
            }
            used += n
        }
        if (start < sizes.size) out += start until sizes.size
        return out
    }
}
