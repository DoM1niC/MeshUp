package eu.threedns.meshup.mesh

/**
 * Was eine Verbindung im Inventar angeboten bekommt (MeshEngine.onLinkUp, distribute) – ohne Android, getestet.
 *
 * In der Nähe (WLAN, Bluetooth) wie bisher: eigene Umschläge an alle, fremde (zum Weiterreichen) auch. Über eine Verbindung, die
 * nicht in der Nähe ist (Tunnel am Mesh-Node, feste Adresse), holt niemand Umschläge zum Weiterreichen (MeshEngine.relayAllowed) –
 * dort nützt der Kopf eines eigenen Umschlags an jemand anderen nur, wenn ihn das Gegenüber öffnen könnte, ohne dass wir es ihm
 * ansehen: an ein Pseudonym (anonymes Mitglied einer Gruppe, sein Gerät kennen wir nicht) oder an einen Zustellschlüssel eines
 * eigenen Geräts (nur eigene Geräte, Mehrgeräte Phase 7). Bisher bekam jeder Tunnel die Köpfe **aller** eigenen wartenden
 * Umschläge: Eine Nachricht an N Geräte, zugestellt über N Tunnel, kostete so N² Köpfe (bei 255 Mitgliedern ~0,44 MB, bei 1000
 * über 7 MB). Jetzt gehen über solche Verbindungen nur noch Umschläge an Pseudonyme mit (an eigene Geräte alles Eigene); was an
 * das Gerät selbst geht, schickt onLinkUp ohnehin direkt.
 *
 * Für ältere Gegenüber ändert sich nichts außer der Länge des Inventars; ein Gerät mit Pseudonymen bekommt weiter alles, was es
 * öffnen könnte, und fordert es wie bisher zur Tarnung vollständig an (siehe [CoverRules]).
 */
object InventoryRules {
    /**
     * Gehört ein Umschlag ins Inventar für eine Verbindung? [own] = eigener Umschlag, [tag] = sein Empfänger-Tag; [nearby] =
     * Verbindung in der Nähe, [ownDevice] = Gegenüber ist ein eigenes Gerät, [hiddenTags] = Tags der Pseudonyme (anonyme
     * Mitglieder), deren Gerät wir nicht kennen. Was direkt an das Gegenüber geht (sein Tag), schickt onLinkUp vorher selbst.
     */
    fun offer(own: Boolean, tag: String, nearby: Boolean, ownDevice: Boolean, hiddenTags: Set<String>): Boolean = when {
        nearby -> true
        !own -> false
        ownDevice -> true
        else -> tag in hiddenTags
    }
}
