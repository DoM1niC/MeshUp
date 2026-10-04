# Verbundene Netze (über eine eigene Bridge)

Optional und bewusst unauffällig: Wer eine eigene Bridge betreibt (`meshup-bridge`, eigenes Repo, Go,
AGPL, plus das Gateway im Mesh-Node-Code, siehe [relay/README.md](../relay/README.md), „Gateway“),
liest und beantwortet Chats aus einem anderen Netz – zunächst WhatsApp – in MeshUp. Ohne gekoppelte
Bridge zeigt die App davon nichts: keine Plakette, kein Filter, kein Benachrichtigungskanal.

**Inhalt:** [Ehrliche Kennzeichnung](#ehrliche-kennzeichnung) · [Koppeln](#koppeln) ·
[Logins](#logins) · [Netz-Chats](#netz-chats) · [Datenmodell](#datenmodell) ·
[Weiche für x:-IDs](#weiche-für-x-ids) · [Computer](#computer) · [Was noch fehlt](#was-noch-fehlt)

## Ehrliche Kennzeichnung

Die MeshUp-Verschlüsselung (Noise X bzw. XX) reicht bis zur eigenen Bridge. Dort entschlüsselt die
Bridge, ab dort gilt die Verschlüsselung des Netzes. Die Bridge sieht Inhalte, der Betreiber des
Netzes Metadaten. Deshalb haben Kontakte in anderen Netzen **keine Sicherheitsnummer**, kein
„bestätigt“ und keine Anrufe über MeshUp; Netz-Chats tragen statt „Ende-zu-Ende-verschlüsselt“ den
Hinweis „Über …: Die MeshUp-Verschlüsselung reicht bis zu deiner Bridge“ und eine Plakette „über
WhatsApp“ mit neutralem Symbol (kein Logo).

## Koppeln

Einstellungen → Erweitert → **Verbundene Netze** → „Bridge koppeln“ (QR-Code von
`meshup-gateway pair`) oder den Link `meshup://bridge?k=<B>&s=<Geheimnis>&a=<Adressen>&n=<Name>&v=1`
öffnen bzw. einfügen. Die App legt B als gespeicherten, bestätigten Kontakt an (ohne Chat in der
Liste), schickt Vorstellung und Geräteliste und dann `NetPair(Geheimnis)`. Das Gateway bindet beim
ersten gültigen Geheimnis das Konto als Besitzer und antwortet mit `NetResult("net-pair")`,
`NetHello` (mit `owner`) und dem Schnappschuss (Zustände, Chats, Ghosts). Erst dann gilt die Bridge
als gekoppelt.

Nur von Bridges in der Tabelle `bridges` (also selbst gekoppelten) nimmt die App Net*-Payloads an;
alles andere verwirft sie wie eine ältere Version. Ein weiteres eigenes Gerät koppelt mit einem neuen
Link (das Gateway erkennt es an der Geräteliste und schickt den Schnappschuss). Die App nennt
`Hello.FEATURE_NETWORKS` (32); erst dann schickt das Gateway Net*-Payloads statt Text.

„Kopplung aufheben“ schickt `NetUnpair` und entfernt hier Logins, Kontakte und Chats dieser Bridge –
im Netz selbst ändert sich nichts.

## Logins

Je Login zeigt die Seite den Zustand in Worten: verbunden, verbindet, unterbrochen, **Handy seit X
Tagen offline** (die Bridge meldet `wa-phone-offline` nach 12 Tagen; die App schätzt den Zeitpunkt),
abgemeldet, gesperrt, veraltet. „Neu verbinden“ und „Abmelden“ (`NetLogout`) gibt es je Login, dazu
Versionen der Bridge und ihrer Netzbibliotheken; ist deren Release älter als 45 Tage oder meldet ein
Login `client-outdated`, warnt die Seite „veraltet“.

Der **Login-Renderer** ist netzneutral und zeigt, was die Bridge als Schritt schickt (`NetLoginStep`):

| Schritt | Anzeige |
|---|---|
| `user_input` | Formular mit den Feldern der Bridge (Telefonnummer mit Telefon-Tastatur, Prüfung nach Muster) |
| `display_and_wait` | QR-Code (zxing, erneuert sich mit jedem Schritt) bzw. Kopplungscode groß mit „… öffnen“ und „Code kopieren“ |
| `cookies`, `webauthn` | Erklärung (Web-Anmeldung bzw. Passkey kann eine fremde App nicht) |
| `complete` | „verbunden“, die Chats folgen |
| `error`, `cancelled` | Text der Bridge, erneut versuchen; nach einem abgelehnten Kopplungscode der QR-Weg |

Bei WhatsApp ist der **Kopplungscode** Standard (WhatsApp läuft meist auf demselben Handy) – mit dem
Weg in WhatsApp: Einstellungen → Verknüpfte Geräte → Gerät hinzufügen → „Stattdessen mit
Telefonnummer verknüpfen“. Sehr neue Nummern bekommen keinen Kopplungscode; dann den QR-Code auf
einem Tablet oder am Computer zeigen. Verlassen der Seite bricht den Vorgang ab
(`NetLoginCancel`), ein bestehender Login bleibt unberührt.

## Netz-Chats

- **Chatliste:** gemischt mit den MeshUp-Chats, mit Plakette; Filter je Netz. Status-Sammelchat und
  Communities stehen nicht in der Liste (kommen mit dem Status bzw. später).
- **Senden:** Text, Antworten, Reaktionen, Bearbeiten und Löschen gehen als `NetSend` an die Bridge
  (`inner` = der gewohnte Payload). Zeitfenster für Bearbeiten und Löschen kommen aus den Fähigkeiten
  des Chats (`NetChat.caps`, bei WhatsApp 15 Minuten bzw. 48 Stunden); ohne Angabe gilt, was MeshUp
  selbst kann. Medien zeigen bis zur nächsten Stufe nur ihre Beschreibung („📷 Bild – …“).
- **Haken:** ✓ = `NetAck` der Bridge, ✓✓ = `deliveredTo` (beim Gegenüber angekommen), blau =
  `NetReceipt` (gelesen; wie bei MeshUp nur mit eigenen Lesebestätigungen). Die Nachricht trägt
  danach die Ereignis-ID der Bridge, die ursprüngliche Kennung bleibt in `netTxn`. Lehnt die Bridge
  ab, steht der Grund am Ausrufezeichen („nicht im Netz angemeldet“ …).
- **Lesen** in der App schickt `NetRead`; das Gateway spiegelt es als `NetReceipt` an die anderen
  eigenen Geräte. **Tippen** geht in beide Richtungen als Frame `NET_SIGNAL` (0x32).
- **Echo:** Was man auf einem anderen eigenen Gerät oder auf dem Handy im Netz schreibt, kommt als
  `NetEvent(fromMe)` und erscheint als ausgehend.
- **Benachrichtigungen** im eigenen Kanal „Netze (über Bridge)“, angelegt erst mit der ersten Bridge;
  stumme Chats wecken nicht.

## Datenmodell

DB-Version 22 (`MIGRATION_NETWORKS`): Tabellen `bridges`, `net_logins`, `ext_contacts`;
`ConversationType.NETWORK` (3) mit `network`, `bridgeKey`, `remoteChatId`, `netKind`, `parentId`,
`capabilities`; `messages.netTxn` (mit Index) und `netError`; `stories.network`. Chat-IDs
`x:<b8>:<raum>`, Kontakte `x:<b8>:<netz>:<id>` (`networks/NetIds.kt`), Teilnehmer in
`group_members` mit `x:`-IDs bzw. dem eigenen Konto.

## Weiche für x:-IDs

`NetIds.isExternal()` bzw. `isKey()` trennen: Ein `x:`-ID wird nie in Bytes umgewandelt, nie als
Empfänger eines Umschlags benutzt (Outbox), nie dem Mesh-Node gemeldet (Beobachten, Tunnel), nie
angerufen, nie in eine Geräteliste, ein Profil, eine Sicherheitsnummer oder den Abgleich der eigenen
Geräte (`Payload.Own`, OwnState) gesteckt; Blockieren und Bestätigen gibt es für sie nicht, die
Kontaktinfo zeigt die Netz-Info. Netz-Chats gleichen sich über die Bridge ab, nicht über den Abgleich.

## Computer

Desktop-API Stufe 10: Chats tragen `network`, `netLabel` und `netKind` (`peerKey` dann leer), der
Computer zeigt die Plakette, keine Anrufknöpfe und in der Chatinfo die Kennzeichnung. Lesen und
Schreiben laufen über dieselben Anfragen wie bei anderen Chats.

## Was noch fehlt

Medien und Verlauf (P5: FileOffer aus dem Gateway, Fortschritt des Verlaufs), Status in beide
Richtungen (P6), Umfragen, Standort senden, Communities, Gruppenverwaltung, Kontakte zusammenführen
(P7), Optionen der Bridge und QR-Login am Computer (P8).
