package eu.threedns.meshup.push

import eu.threedns.meshup.data.db.PendingDevice

/**
 * Wen die App per Push weckt und wie lange sie danach auf ihn wartet – rein, ohne Android (getestet).
 *
 * Der Mesh-Node bewahrt nichts auf, er vermittelt nur Tunnel zwischen Geräten, die gerade online sind: Nach einem
 * Weckruf muss die App kurz wach bleiben, bis sich der Geweckte verbunden und abgeholt hat
 * (SleepPolicy.Reason.WOKEN_CONTACTS).
 * - Geweckt wird nur für Inhalte. Wartet für ein Gerät nur noch eine Bestätigung (Lesebestätigung, „Abgespielt“,
 *   Zustellweg – [eu.threedns.meshup.data.Outbox.RECEIPT_TAG]), weckt die App es nicht und bleibt dafür auch nicht wach:
 *   Die Bestätigung geht beim nächsten Kontakt mit – wenn er schreibt, uns weckt oder beide zugleich am Mesh-Node sind
 *   (den Tunnel fragt die App dafür weiter an). Vorher weckte eine einzelne Lesebestätigung den Kontakt und hielt die App
 *   danach drei Minuten wach, nach jedem Weckruf aufs Neue, solange der Kontakt sich nicht meldete (Handy aus).
 * - Für Inhalte wartet sie [STAY_MS] nach dem letzten Weckruf. Ein geweckter Kontakt braucht für Weckruf, Start der App,
 *   Mesh-Node und Handshake meist nur Sekunden – und bleibt selbst eine Minute wach (MeshController.WAKE_MS); 90 s lassen
 *   Luft für einen kalten Start auf einem langsamen Handy oder einen verspäteten Weckruf. Wer bis dahin nicht kommt, kommt
 *   meist gar nicht (Handy aus, kein Netz) – dann wartet die Nachricht, und geweckt wird erneut mit wachsenden Abständen,
 *   solange die App ohnehin wach ist. Ein zweiter Weckruf an dasselbe Gerät kommt frühestens nach zwei Minuten
 *   (PushManager.BACKOFF_MS) – ein einzelner Weckruf hält die App also nie länger als [STAY_MS].
 * - Die Abstände zwischen wiederholten Weckrufen an ein Gerät fangen erst wieder kurz an, wenn Neues für es wartet
 *   ([freshContent]) bzw. es alles abgeholt hat – nicht schon, weil es sich verbunden hat. Sonst weckte die App ein Gerät,
 *   das sich zwar verbindet, aber nicht abholt (der Umschlag scheitert dort, der Tunnel bricht ab), nach jedem Einschlafen
 *   sofort wieder: etwa jede Minute, bis der Umschlag nach 14 Tagen abläuft.
 */
object WakeWait {
    /** So lange bleibt die App nach einem Weckruf wach, damit der Geweckte abholen kann. */
    const val STAY_MS = 90_000L

    /** Höchstens so oft ein Weckruf an dasselbe Gerät, auch wenn Neues die Abstände wieder kurz anfangen lässt. */
    const val MIN_REWAKE_MS = 30_000L

    /** Abstände zwischen wiederholten Weckrufen an denselben Kontakt. */
    val BACKOFF_MS = longArrayOf(2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L, 60 * 60_000L)

    /** Abstand bis zum nächsten Weckruf an ein Gerät, das schon [count]-mal geweckt wurde. */
    fun gap(count: Int): Long = if (count <= 0) MIN_REWAKE_MS else BACKOFF_MS[minOf(count - 1, BACKOFF_MS.lastIndex)]

    /** Ist der nächste Weckruf fällig ([lastWake] = letzter, null = noch keiner, [count] = wie viele bisher)? */
    fun due(lastWake: Long?, count: Int, now: Long): Boolean = now - (lastWake ?: 0) >= gap(count)

    /** Geräte, die geweckt werden: Inhalte warten (nicht nur Bestätigungen), nicht verbunden ([linked]), per Push weckbar. */
    fun sleepers(pending: List<PendingDevice>, linked: Set<String>, wakeable: Set<String>): Set<String> =
        pending.filter { !it.receiptOnly && it.device !in linked && it.device in wakeable }.mapTo(HashSet()) { it.device }

    /** Bis wann die App auf geweckte Kontakte wartet (ms seit 1970), null = gar nicht (niemand schläft, nie geweckt). */
    fun until(sleepers: Set<String>, lastWakeSentAt: Long): Long? =
        if (sleepers.isEmpty() || lastWakeSentAt <= 0) null else lastWakeSentAt + STAY_MS

    /** Wartet für ein Gerät Neues seit dem letzten Blick ([before] = damals neuester Inhalt, null = noch nie gesehen)? */
    fun freshContent(before: Long?, latest: Long): Boolean = before == null || latest > before

    /** Wartet die App gerade auf einen geweckten Kontakt? */
    fun waiting(sleepers: Set<String>, lastWakeSentAt: Long, now: Long): Boolean = until(sleepers, lastWakeSentAt)?.let { now < it } == true
}
