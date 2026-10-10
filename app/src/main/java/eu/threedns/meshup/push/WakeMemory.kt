package eu.threedns.meshup.push

/**
 * Was die App über ihre Weckrufe je Gerät weiß – damit ein Neustart des Prozesses (Push, Job alle 15 min) die Abstände nicht
 * vergisst: Sonst galt nach jedem Start alles Wartende als „neu“, die Abstände fingen wieder kurz an, und die App weckte
 * und wartete erneut. [lastWake] = letzter Weckruf, [count] = wie viele seit dem letzten neuen Inhalt, [firstWake] = erster
 * Weckruf, seit dem das Gerät nichts abgeholt hat, [lastContent] = neuester wartender Inhalt beim letzten Blick
 * (WakeWait.freshContent). Rein, ohne Android (getestet); gespeichert wird als kurzer Text.
 */
data class WakeMemory(val lastWake: Long = 0, val count: Int = 0, val firstWake: Long = 0, val lastContent: Long = 0) {
    companion object {
        /** Höchstens so viele Geräte merken (die zuletzt geweckten). */
        const val MAX = 200

        fun encode(map: Map<String, WakeMemory>): String =
            map.entries.sortedByDescending { it.value.lastWake }.take(MAX)
                .joinToString(";") { (key, m) -> "$key:${m.lastWake}:${m.count}:${m.firstWake}:${m.lastContent}" }

        fun decode(text: String?): Map<String, WakeMemory> {
            if (text.isNullOrBlank()) return emptyMap()
            return text.split(';').mapNotNull { entry ->
                val p = entry.split(':')
                if (p.size != 5 || p[0].isBlank()) return@mapNotNull null
                val numbers = p.drop(1).map { it.toLongOrNull() ?: return@mapNotNull null }
                p[0] to WakeMemory(numbers[0], numbers[1].toInt().coerceAtLeast(0), numbers[2], numbers[3])
            }.toMap()
        }
    }
}
