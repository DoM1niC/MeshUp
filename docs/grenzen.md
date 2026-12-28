# Grenzen und Hinweise

Was MeshUp nicht kann oder nur mit Einschränkungen – ehrlich aufgeschrieben. Die Funktionen stehen
unter [Funktionen](funktionen.md), die Technik unter [So funktioniert es](so-funktioniert-es.md);
zurück zur [README](../README.md).

- **Reichweite:** Nachrichten erreichen Kontakte über direkte Verbindungen, über andere
  MeshUp-Geräte im Mesh, über feste Adressen (z. B. VPN) oder über Mesh-Nodes im Internet.
  Ohne Mesh-Node müssen beide Geräte einander anders erreichen können. Nutzen zwei Kontakte
  verschiedene Nodes, verbindet sich die App bei Bedarf als Gast mit dem Node des anderen – dazu
  muss sie seine Nodes kennen (aus seinem QR-Code bzw. Link, seinem Profil oder vom Admin einer
  gemeinsamen Gruppe). Ältere Versionen nennen ihre Nodes nicht; mit ihnen geht es nur über einen
  gemeinsamen Node.
- **Mesh-Nodes und Push** sehen Metadaten: Der Node weiß, welche Schlüssel gerade verbunden
  sind und wer wen beobachtet, der Push-Server, dass ein Gerät geweckt wird – mit FCM also
  Google (über das Token, ohne Absender) und der Mesh-Node, der den Weckruf weiterreicht.
  Inhalte sieht niemand davon.
- **Postfach auf dem Mesh-Node:** Damit bewahrt ein Node Nachrichten auf – Ende-zu-Ende-verschlüsselt,
  bis zur Abholung, höchstens einige Tage (`mesh-node1.3xd.eu`: 7 Tage, 200 MB insgesamt). Er speichert
  je Umschlag dessen Kopf (ID, Empfänger-Tag, Zeiten – wer den öffentlichen Schlüssel des Empfängers
  kennt, kann prüfen, wem er gilt), Größe, Zeitpunkt und eine Kurzform des Absender-Labels, je
  Postfach die Kennung, den Besitzer als HMAC und die Push-Adresse des Besitzers. Absenderschlüssel und
  Inhalte speichert er nicht; im Betrieb sieht er – wie bei Tunneln –, welcher angemeldete Schlüssel
  ablegt und abholt. Wer das nicht möchte, schaltet das Postfach unter Einstellungen > Verbindungen ab
  (das eigene wird dann geschlossen, Kontakte erfahren es); Nachrichten an solche Kontakte warten wie
  bisher beim Absender. Der Node bietet es nur an, wenn der Betreiber es einschaltet. Ein Postfach ist
  kein Server-Konto: Fällt der Node aus oder läuft die Aufbewahrung ab, liegt die Nachricht weiter im
  Postausgang des Absenders und geht direkt, sobald beide erreichbar sind. Geht die App als Gast an den Node eines Kontakts, sieht dieser
  fremde Node die eigene IP-Adresse und mit wem sie dort einen Tunnel will (nur diese Kontakte,
  nicht die übrige Kontaktliste). Alles lässt sich unter Einstellungen > Verbindungen abschalten,
  Gastverbindungen einzeln („Nodes von Kontakten nutzen“).
- **Push im Schlaf ohne Netz:** Fällt das Internet weg, während MeshUp schläft, merkt Android
  das einer eingefrorenen App nicht sofort; MeshUp sieht im Schlaf etwa alle 15 Minuten nach
  (Android bündelt das, im Ruhemodus seltener). Den Vordergrunddienst aus dem Hintergrund zu
  starten, erlaubt Android nur ohne Akku-Optimierung oder mit „Wecker und Erinnerungen“ –
  ohne beides bleibt MeshUp dann bis zum nächsten Öffnen über WLAN/Bluetooth unerreichbar.
- **Kontakte finden ohne SMS-Bestätigung:** Es gibt keinen SMS-Dienst – der Mesh-Node kann
  nicht prüfen, wem eine Nummer gehört. Wer eine Nummer zuerst verknüpft und erneuert, behält
  sie (andere erst nach 30 Tagen ohne Erneuerung); eine von Hand eingegebene Nummer, die nicht
  zur SIM passt, trägt die App nur nach einem Hinweis ein. Treffer sind Vorschläge, nichts
  geschieht automatisch, die Gegenseite muss annehmen, und die Sicherheitsnummer zeigt, ob es
  wirklich die Person ist. Telefonnummern haben wenige Möglichkeiten: Wer einen Node betreibt,
  könnte mit viel Rechenzeit eingetragene Nummern durchprobieren; von außen bremsen die
  Kontingente des Nodes. Beim Nachschlagen sieht der Node die Prüfsummen aus dem Adressbuch des
  Fragenden (er speichert sie nicht). Gefunden wird nur, wer beim selben Node eingetragen ist.
- **Anrufe, Funkgerät und große Dateien** brauchen eine Verbindung zwischen beiden Geräten
  (direkt oder über einen Mesh-Node); über weitergeleitete Umschläge gehen nur Text, Fotos und
  Sprachnachrichten – beim Funkgerät die Aufnahme danach. Live geht ein Funkspruch an höchstens
  16 Mitglieder zugleich (je ~9 KB/s), in anonym beigetretenen Gruppen gibt es kein Funkgerät.
- **Notruf an Geräte in der Nähe** reicht nur so weit wie WLAN- und Bluetooth-Verbindungen
  zwischen MeshUp-Geräten (nicht über Mesh-Nodes) und höchstens acht Sprünge; er ersetzt keinen
  Anruf bei Rettungsdiensten. Wer ihn weiterreicht, sieht Name, Standort und Text. Die
  Signatur beweist, dass er vom Schlüssel im Notruf stammt – bei Fremden nicht, wer dahintersteht.
  Den Alarmton bei „Nicht stören“ erlaubt man in den Android-Einstellungen des Kanals „Notrufe“.
- **Chats sperren** schützt vor jemandem, der das entsperrte Handy in der Hand hat – nicht vor
  jemandem mit Zugriff auf die App-Daten (die Datenbank ist dieselbe wie ohne Sperre) und nicht vor
  dem Gegenüber. Ohne Displaysperre lässt sich kein Chat sperren; wird sie später entfernt, öffnen
  sich gesperrte Chats ohne Nachfrage (wie die App-Sperre – es gibt nichts zum Ausweisen). Anrufe
  zeigen Namen wie bisher, und Android merkt sich mitunter selbst Teilen-Ziele oder Unterhaltungen
  aus der Zeit vor dem Sperren (Einstellungen → Benachrichtigungen → Unterhaltungen). Ein
  Bildschirmfoto für „Zuletzt verwendet“ verhindert MeshUp erst ab Android 13. Der Geheimcode ist so
  stark wie gewählt: Ein kurzer Code ließe sich aus dem Hash auf einem gerooteten Handy durchprobieren
  – deshalb bleibt er auf dem Gerät und kommt nicht ins Backup. Auf einem weiteren eigenen Handy ist
  ein gesperrter Chat gesperrt, aber erst ausgeblendet, wenn man dort einen Code festlegt.
- **Anonyme Gruppen im Mobilfunk:** Damit ein Mesh-Node-Gegenüber nicht sieht, welche Pseudonyme zu einem Gerät gehören, holt es
  über den Node alles, was an Pseudonyme geht – im Mobilfunk aber nur Kleines (bis 16 KB) und höchstens 4 MB fremde Daten am Tag
  (WLAN: 64 MB). Fotos und Sprachnachrichten in anonymen Gruppen kommen deshalb im Mobilfunk erst im WLAN oder in der Nähe an.
- **Reaktionen in Ankündigungsgruppen:** Mitglieder sehen die Reaktionen und Stimmen der anderen als Zähler ohne Namen, mit
  bis zu einer Minute Verzögerung (der Verfasser sammelt sie); Admins sehen sie wie bisher mit Namen.
- **Anonymität:** In anonymen Gruppen sind große Dateien deaktiviert (die Blöcke liefen
  über Verbindungen mit der Hauptidentität). Geräte in direkter Funkreichweite sehen den
  Profilnamen aus dem Verbindungsaufbau.
- **Chat exportieren:** Antworten erscheinen ohne Zitat, Reaktionen und Lesebestätigungen fehlen (wie bei
  WhatsApp). Videos und Dateien kommen nur mit, wenn sie ganz geladen sind, Fotos nur in der Größe, in
  der sie auf dem Gerät liegen (auf einem Zweitgerät vielleicht nur als Vorschau). Am Computer gibt es
  „Chat exportieren“ noch nicht – dort exportiert man am Handy. Die Datei ist nicht verschlüsselt:
  Wer sie bekommt, kann alles darin lesen.
- **Speicher verwalten:** Ein auf diesem Gerät gelöschtes Foto lässt sich nicht von selbst neu laden –
  Fotos reisen im Umschlag, und es gibt keinen Server, der sie aufhebt; im Chat bleibt ein Platzhalter.
  Videos und Dateien lädt nur neu, wer mit einem Gerät verbunden ist, das sie noch hat; sonst bleiben
  sie „nicht geladen“.
- **Vorwärtsgeheimnis:** Umschläge nutzen pro Nachricht einen neuen ephemeren Schlüssel,
  aber keinen Double Ratchet; wird ein privater Schlüssel kompromittiert, sind
  mitgeschnittene Umschläge an ihn lesbar.
- **MeshUp-Communitys:** höchstens 256 Mitglieder in der Ankündigungsgruppe und 50 Gruppen je Community – jede Ankündigung
  geht einzeln verschlüsselt an jedes Mitglied. Ohne Server prüft jedes Gerät nur, was es selbst weiß: Ein Gruppen-Admin, der
  die Community nicht kennt, lehnt Beitritte über sie ab; Namen und Mitgliederzahlen nicht beigetretener Gruppen sind so alt
  wie der letzte Stand der Community, ihre Bilder gibt es nur als kleines Vorschaubild, wenn ein Admin der Community das Bild
  kennt (seit DB 55). Ältere Versionen sehen Ankündigungen und Gruppen als gewöhnliche Gruppen (dort können sie in den
  Ankündigungen schreiben – neuere verwerfen das), Community-Links öffnen sie nicht. Anonym einer Community beitreten geht
  nicht. Löschen (seit DB 55) ist endgültig und braucht keine Zustimmung der übrigen Admins; ältere Versionen sehen eine
  gelöschte Community ohne Gruppen weiter.
  Einzelheiten: [MeshUp-Communitys](communities-meshup.md#grenzen)
- **Gruppenstand:** Neue Gruppen haben eine ID, die ihren Gründer bindet; jeden Stand signiert
  ein Admin, und Ernennungen belegen bis zum Gründer, dass er Admin ist (siehe
  [So funktioniert es](so-funktioniert-es.md#gruppenstand)). Ein Mitglied ohne Admin-Rechte kann
  damit auch einem Neuling keinen Stand mehr unterschieben – die frühere Lücke, dass beim
  *Hinzufügen* der erste empfangene Stand galt, ist für diese Gruppen geschlossen. Was bleibt:
  - Ein *abgesetzter* Admin behält seine alte Ernennung. Wer die Gruppe kennt, nimmt von ihm
    nichts mehr an (und sieht einen Hinweis, wenn er die Gruppe an sich reißen will); einen
    Neuling, den er vor dem echten Admin erreicht, könnte er aber in einen abweichenden Stand
    holen. Sobald dort ein neuerer echter Stand ankommt, zeigt die App „Widersprüchlicher
    Gruppenstand …“, wählt aber nicht selbst – wer die Gruppe verwaltet, klärt man dann direkt.
    Hat der abgesetzte Admin den echten Admin in seinem Stand gelassen, gilt der nächste neuere
    echte Stand ohne Weiteres; mit einer Version bis zu einem Tag in der Zukunft verzögert er
    das. Dasselbe gilt für das widerrufene Zweitgerät eines Admins, solange der Neuling den
    Widerruf nicht kennt.
  - Ältere Gruppen (vor dieser Version angelegt) behalten ihre ID ohne Gründer: Dort gilt für
    Neulinge weiter der erste Stand (Vertrauen beim ersten Mal), widersprüchliche Stände erkennt
    die App aber und weist darauf hin. Wer eine Gruppe schon kennt, nimmt – wie bisher – Stände
    nur von ihren Admins an.
  - Ältere App-Versionen signieren nicht: Werden sie in einer neuen Gruppe Admin, übernehmen
    neuere ihre Änderungen nicht (die App weist beim Ernennen darauf hin); das gilt auch für ein
    eigenes Zweitgerät mit älterer Version. Geht der letzte Admin ohne Übergabe (etwa mit einer
    älteren Version), werden alle Mitglieder wie bisher Admin – ohne Ernennung: Die Mitglieder
    nehmen ihre Stände an, Neulinge nicht.
  - Im Stand stehen der Schlüssel des Gründers und wer wen zum Admin ernannt hat; signiert ein
    Zweitgerät, sehen die Mitglieder die Geräteliste des Kontos (die sie als Mitglieder ohnehin
    bekommen).
- **Gruppenbeitritt über einen Link:** Den ersten Gruppenstand nimmt man nur vom Admin aus dem
  Link an – in neuen Gruppen zusätzlich nur mit gültiger Signatur und Ernennung.
- **Karten:** Kartenausschnitte kommen von den Kachelservern von OpenStreetMap — die sehen,
  welche Gegend angezeigt wird. Abschaltbar unter Datenschutz. Die Kartenbibliothek
  osmdroid (6.1.20) ist die neueste Version, das Projekt wird aber nicht mehr weiterentwickelt.
- **Wetter im Status:** Ortssuche und Wetter kommen von wetter.3xd.eu. Der Dienst sieht die IP-Adresse und den gesuchten bzw. gewählten
  Ort, den eigenen Standort nur auf etwa einen Kilometer gerundet und nur, wenn man ihn antippt. Abschaltbar unter Erweitert.
  Am Computer fragt das Handy; „Aktueller Standort“ geht dort nur, solange MeshUp am Handy offen ist (sonst gibt Android ihn nicht her).
- **Sticker:** Das genauere Freistellen (MagicTouch, 6,2 MB) lädt die App beim ersten Gebrauch von meshup.3xd.eu – der
  Server sieht dabei die IP-Adresse, sonst nichts; das Freistellen selbst läuft nur auf dem Gerät. Die Sammlung (Favoriten,
  Pakete) gleicht sich zwischen eigenen Geräten nicht ab (nur beim Koppeln kommt sie einmal mit), ein ganzes Paket lässt sich
  noch nicht teilen. Ohne die Laufzeit für die Prozessorart (die App liefert sie nur für ARM) gibt es kein automatisches
  Freistellen, nur Radierer und Zuschneiden; animierte Sticker lassen sich nicht selbst erstellen.
- **Backup:** Ohne Passwort lässt sich ein Backup nicht öffnen – es gibt keine Hintertür.
  Beim Wiederherstellen fehlt, was seit dem Backup dazukam; danach sollte MeshUp nur noch auf
  einem Gerät laufen. Ordner-Berechtigung und Backup-Schlüssel gelten je Gerät: nach dem
  Wiederherstellen auf einem neuen Handy das automatische Backup neu einrichten. Automatische
  Backups laufen als Job des Systems mit dessen Zeitlimit (etwa 10 Minuten); sehr große
  Mediensammlungen besser von Hand sichern. Über Cloud-Apps landet die Datei (verschlüsselt)
  bei deren Anbieter.
- **Live-Standort** läuft als Vordergrunddienst mit der Berechtigung „während der Nutzung";
  nach einem Neustart des Geräts nimmt die App ihn beim nächsten Öffnen wieder auf. Auf eine
  Anfrage teilen geht in der App und über „Teilen“ in der Benachrichtigung (startet der Dienst
  durch Antippen einer Benachrichtigung, darf er den Standort nutzen); vom Computer aus nur bei
  offener App, sonst bestätigt man auf dem Handy. Hintergrund-Standort fragt MeshUp nicht an.
- **Android 17:** Der Zugriff aufs lokale Netz ist eine eigene Berechtigung
  (`ACCESS_LOCAL_NETWORK`); die App fragt sie beim Start und im Tab „In der Nähe" an.
- **Bluetooth-LE-L2CAP** verhält sich je nach Hersteller unterschiedlich; WLAN ist der
  schnellere und robustere Weg.
- **Emulator:** Der Video-Decoder des Emulators scheitert ohne GPU-Beschleunigung; Player
  und Kompressor weichen dann automatisch auf Software-Decoder aus.
