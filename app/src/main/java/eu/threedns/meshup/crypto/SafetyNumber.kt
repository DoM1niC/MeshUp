package eu.threedns.meshup.crypto

/**
 * Sicherheitsnummer zweier Schlüssel: 60 Ziffern in 12 Fünfergruppen. Beide
 * Seiten sehen dieselbe Nummer (Schlüssel werden sortiert); stimmt sie beim
 * Vergleich überein, sitzt niemand dazwischen.
 */
object SafetyNumber {
    /**
     * Nur für zwei MeshUp-Schlüssel (64 Hex-Zeichen). Kontakte in einem anderen Netz (x:…, über eine Bridge) haben keine
     * Sicherheitsnummer (Plan „MeshUp-Bridges“ §7.5) – für sie wirft es, statt eine bedeutungslose Nummer zu zeigen.
     */
    fun of(a: String, b: String): List<String> {
        require(eu.threedns.meshup.networks.NetIds.isKey(a) && eu.threedns.meshup.networks.NetIds.isKey(b)) { "Sicherheitsnummer nur für MeshUp-Schlüssel" }
        val (first, second) = if (a < b) a to b else b to a
        val digest = Crypto.sha512("MeshUp-safety/1".toByteArray(), first.hexToBytes(), second.hexToBytes())
        return List(12) { i ->
            var value = 0L
            for (j in 0 until 5) value = (value shl 8) or (digest[i * 5 + j].toLong() and 0xff)
            "%05d".format(value % 100_000)
        }
    }
}
