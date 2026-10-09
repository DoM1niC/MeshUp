package eu.threedns.meshup.desktop

import eu.threedns.meshup.call.CallState

/**
 * WhatsApp-Anrufe am Computer (Funktionsstufe 25, Anrufe Stufe 3 „Bridge in der Mitte“). Der Anruf läuft wie jeder andere im
 * CallManager des Handys (call.CallManager.startNetCall, Gegenstelle ist die eigene Bridge); der Computer ist Mikrofon und
 * Lautsprecher und kann annehmen, anrufen, holen und abgeben wie bei MeshUp-Anrufen. Ohne Android, damit es sich testen
 * lässt; benutzt in [DesktopApi] und [DesktopCalls].
 *
 * Keine neue Anfrage, nur Felder:
 *  - Netz-Chats in „chats“ und „chatInfo“ tragen `canCall`: lässt sich der Chat aus MeshUp anrufen (Einzelchat, Bridge mit
 *    call.v2, Fähigkeit call.audio – networks.NetCalls.callable)? Nur Sprache, Video gibt es dort noch nicht.
 *  - „callStart“ mit einem Netz-Chat ruft über die Bridge an (immer als Sprachanruf; `video` zählt dort nicht).
 *  - Das Ereignis „call“ nennt bei Netz-Anrufen `network` und `netLabel` ([callFields]); `chat` ist der Netz-Chat, `name`
 *    und `avatar` die des Kontakts im Netz, `peerKey` dessen x:-ID (auch Absender `k` des Tons). `transport` bleibt der Weg
 *    zur Bridge – der Computer zeigt „über WhatsApp“ und „Ton über deine Bridge“ statt „Ende-zu-Ende-verschlüsselt“.
 *    Gründe wie „WhatsApp-Anruf fehlgeschlagen (…)“, „Keine Antwort“ oder „Am Handy angenommen“ kommen fertig übersetzt
 *    in `endReason`.
 *
 * Ältere Computer (unter [API]) bekommen Netz-Anrufe gar nicht zu sehen ([shown]): Sie zeigten „Ende-zu-Ende-
 * verschlüsselt“ und den Weg zur Bridge – dort klingelt es dann nur am Handy. Ältere Handys schicken `canCall` nicht; der
 * Computer zeigt den Knopf dann gesperrt mit dem Hinweis, MeshUp auf dem Handy zu aktualisieren (phonecompat.js, `netCalls`).
 */
internal object DesktopNetCalls {
    /** Ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 25

    /**
     * Sieht dieser Computer ([remoteApi] aus seiner Info im Handshake) den Anruf [s]? MeshUp-Anrufe immer, Anrufe über eine
     * Bridge erst ab [API].
     */
    fun shown(remoteApi: Int?, s: CallState?): Boolean = s?.net == null || (remoteApi ?: 0) >= API

    /** Felder des Ereignisses „call“ für Anrufe über eine Bridge (null bei MeshUp-Anrufen). */
    fun callFields(s: CallState): Array<Pair<String, Any?>> = arrayOf(
        "network" to s.net?.network,
        "netLabel" to s.net?.label,
    )

    /** `canCall` an einem Chat der Liste bzw. seiner Info: nur bei Netz-Chats ([network]), sonst kein Feld (null). */
    fun canCallField(network: Boolean, callable: Boolean): Boolean? = if (network) callable else null
}
