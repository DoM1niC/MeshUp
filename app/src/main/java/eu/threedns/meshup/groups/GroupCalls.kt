package eu.threedns.meshup.groups

/**
 * Gruppenanrufe ein/aus in MeshUp-Gruppen (Format 3 des Gruppenstands, Payload.GroupUpdate.calls; docs/communities-meshup.md
 * „Format 3: Gruppenanrufe ein/aus“) – welche Einstellung nach einem Stand gilt. Reine Logik ohne Android.
 *
 * Aus heißt: niemand startet in der Gruppe einen Gruppenanruf (auch Admins nicht), eingehende klingeln nicht. In
 * Ankündigungsgruppen (und sobald „nur Admins senden“ an geht) sind sie zunächst aus.
 */
object GroupCalls {
    /**
     * Gruppenanrufe aus nach einem empfangenen Stand mit [calls] (null = Stand einer Version ohne Format 3) und [announce] (null =
     * ohne Format 2), wenn hier bisher [wasOff] bzw. [wasAnnounce] galt (null = Gruppe neu). Ohne `calls` bleibt es, wie es ist –
     * nur „nur Admins senden“ neu an schaltet sie wie bei einem Admin mit Format 3 aus (ChatRepository.setAnnounce).
     */
    fun offAfter(calls: Boolean?, announce: Boolean?, wasOff: Boolean?, wasAnnounce: Boolean?): Boolean =
        calls?.let { !it } ?: ((wasOff ?: false) || (announce == true && wasAnnounce != true))

    /**
     * Gruppenanrufe aus nach dem Abgleich eigener Geräte (devices.GroupSync): [calls] laut zusammengeführtem Stand, sonst wie
     * bisher ([wasOff]); bei einer Gruppe, die hier neu ist, wie bei neuen Gruppen: aus, wenn nur Admins senden ([announce]).
     */
    fun offAfterSync(calls: Boolean?, announce: Boolean?, wasOff: Boolean?): Boolean =
        calls?.let { !it } ?: wasOff ?: (announce == true)

    /** Neue Gruppe: Gruppenanrufe aus, wenn nur Admins senden (Ankündigungsgruppe einer Community). */
    fun offForNew(announce: Boolean): Boolean = announce
}
