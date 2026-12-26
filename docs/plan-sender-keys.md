# Plan: Sender-Keys und Fan-out für große Gruppen und Communitys

Stand 2026-11-09 · **Etappe 0 (Nebenbefunde), 1 und 2 umgesetzt, 3 (Sender-Keys) und MLS zurückgestellt** – siehe
[Umsetzung](#umsetzung-stand-2026-11-09) · Rechnung: `tools/sender-keys-estimate.py`
(`python3 tools/sender-keys-estimate.py --md` druckt die Tabellen aus Abschnitt 1.3, samt Zeile „umgesetzt“).

Bezug: [MeshUp-Communitys](communities-meshup.md) · [So funktioniert es](so-funktioniert-es.md) ·
[Mehrere Geräte](mehrgeraete.md) · [Grenzen](grenzen.md)

**Inhalt:** [Umsetzung](#umsetzung-stand-2026-11-09) · [Kurzfassung](#kurzfassung) · [1. Ist-Analyse](#1-ist-analyse) ·
[2. Varianten](#2-varianten) · [3. Sicherheit](#3-sicherheit) · [4. Rückwärtsverträglichkeit](#4-rückwärtsverträglichkeit) ·
[5. Empfehlung](#5-empfehlung) · [6. Entscheidungen](#6-entscheidungen-für-den-nutzer) · [Anhang: Formate](#anhang-formatentwürfe)

## Umsetzung (Stand 2026-11-09)

Entscheidungen des Nutzers (Abschnitt 6): Nebenbefunde gleich beheben; Sammel-Ablage zuerst (Etappe 1), Fan-out am Node
**standardmäßig an, abschaltbar mit dem Postfach**; Reaktionen und Stimmen in Ankündigungsgruppen nur an die Admins mit
gesammeltem Stand (Etappe 2); Sender-Keys und MLS **jetzt nicht**. Keine Datenbank-Änderung nötig (DB bleibt 53).

| Etappe | Stand | Wo |
|---|---|---|
| 0 Nebenbefund Inventar | **umgesetzt** | `mesh/InventoryRules.kt`, `MeshEngine.onLinkUp`/`distribute` |
| 0 Nebenbefund Tarnabruf | **umgesetzt** | `mesh/CoverRules.kt`, Frame `INVENTORY_SIZES` (0x14), `MeshEngine.handleInventory` |
| 0 Messen auf A063 | offen (live) | – |
| 1 Sammel-Ablage, Node | **umgesetzt** | `meshup_node/internal/mailbox` (`mbox-fan`, `blobs/`), `meshup_node/README.md` |
| 1 Sammel-Ablage, App | **umgesetzt** (Gruppen-, Community-Stände, alle Gruppeninhalte) | `mesh/SharedContent.kt`, `mesh/FanOut.kt`, `mesh/Mailbox.kt`, `data/Outbox.kt`, `data/IncomingHandler.kt` |
| 2 Reaktionen/Stimmen an Admins | **umgesetzt** | `data/Tallies.kt`, `Payload.Tally`, `ChatRepository.react`/`vote` |
| 3 Sender-Keys | zurückgestellt | (Merkmal-Bit dann 8192) |
| 4, MLS | zurückgestellt | – |

**Nebenbefund Inventar (1.5):** Über Verbindungen, die nicht in der Nähe sind, bietet das Inventar nur noch eigene Umschläge
an, die das Gegenüber öffnen könnte, ohne dass wir es ihm ansehen: an Pseudonyme (anonyme Mitglieder) – an ein eigenes Gerät
alles Eigene. Gewählt statt „nur Neues seit dem letzten Abruf“ oder Paging, weil schon die **erste** Verbindung je Empfänger
quadratisch wuchs (306 Tunnel × 305 Köpfe); so fällt es bei Gruppennachrichten ganz weg. Rein beim Absender, ältere Gegenüber
merken nur ein kürzeres Inventar. Der Mesh-Node selbst reicht nur Bytes durch – dort war nichts zu ändern.

**Nebenbefund Tarnabruf (1.5):** Entscheidung: Tarnung bleibt, aber mit einer **einheitlichen** Regel für alles außer dem
eigenen Gerätetag (die Auswahl verrät also nicht, welche Pseudonym-Tags uns gehören). Neuere Absender nennen vor dem Inventar die
Größen (`INVENTORY_SIZES`, ältere ignorieren den Frame). Über den Mesh-Node gilt dann: im **Mobilfunk** (getaktetes Netz) nur
Umschläge bis 16 KB (Text, Reaktionen, Stände), ohne bekannte Größe höchstens 4 zufällige je Inventar; im WLAN alles; dazu ein
Tagesbudget fremder Bytes (4 MB Mobilfunk, 64 MB WLAN), danach bis zum nächsten Tag nichts für Pseudonyme. Folge: Große Medien an
Pseudonyme – auch die eigenen – kommen im Mobilfunk erst im WLAN bzw. in der Nähe an. Von eigenen Geräten nur Eigenes (keine
Tarnung nötig). In der Nähe unverändert.

**Etappe 1 – wie gebaut, Abweichungen vom Entwurf:**

- **Postausgang unverändert:** Die Outbox versiegelt weiter je Gerät den gewöhnlichen Umschlag (Wahrheit, Häkchen, Quittung,
  Ablauf wie bisher). Zusätzlich merkt sie sich den Inhalt einmal als Blob und je Umschlag einen Verweis – nur im Speicher
  (`FanStore`, 32 MB, 6 h); nach einem Neustart geht eben einzeln. Der Postausgang spart deshalb nichts (Foto an 255: weiter
  ~75 MB lokal), Upload, Anfragen und Node-Speicher schon.
- **Quittung ohne neue Zuordnung:** `Payload.Shared` trägt neben Blob-ID, Schlüssel und Größe die ID und das
  **Quittungsgeheimnis des gewöhnlichen Umschlags** (`replaces`, `ack`) – das kennt nur der Empfänger dieses Umschlags ohnehin.
  Er merkt ihn als zugestellt (Grabstein mit Geheimnis) und meldet ihn im Zustellweg; der Absender verwirft ihn wie nach jeder
  Quittung (✓✓). Kommt der gewöhnliche Umschlag doch noch direkt, geht nur DONE zurück. Keine Tabelle, kein neuer Zustand.
- **Fähigkeit am Postfach-Hinweis statt `Payload.Nodes.features`:** Maßgeblich ist `MailboxHint.shared` – je Gerät und Postfach,
  von der Version, die das Postfach betreibt. So bekommt nie ein älteres Gerät (oder ein älteres Zweitgerät eines neueren Kontos)
  ein `Shared`. `FEATURE_SHARED_CONTENT = 2048` steht zusätzlich im Hello. Der Fingerabdruck der Hinweise bekam den Zusatz
  „shared;“ – einmal nach dem Update gehen die Hinweise neu an alle Kontakte.
- **Admins bekommen die Hinweise:** Ein Mitglied schickt jedem Admin seiner Gruppen einmal `Payload.Nodes` mit seinen
  Postfächern (ohne Weckruf; nicht an Admins, die schon sein Profil haben); Änderungen gehen ihnen danach mit `announceNodes` zu.
- **Sofort** (einzelne Umschläge damals erst nach einer Minute, seit 2026-12-26 nach einer Sekunde)**:** Was per Sammel-Ablage gehen kann, legt die Mailbox gleich ab (wer am Node ist, hört „neu“
  und holt ab); danach gehen die gewöhnlichen Umschläge 10 min nicht über Tunnel am Mesh-Node. Tunnel zu Empfängern, die gerade
  am Node sind, entstehen weiter (wartende Umschläge, Bestätigungen zurück), tragen den Inhalt aber nicht mehr.
- **Geltungsbereich:** jeder Inhalt, den `sealToChat` an mindestens zwei Empfänger versiegelt (Gruppen- und
  Ankündigungsnachrichten, Reaktionen und Stimmen von Admins, Stände der Reaktionen), Gruppenstände (`broadcastGroup`, ohne
  Admins und neue Mitglieder, die ihren eigenen bekommen) und Community-Stände. In gewöhnlichen Gruppen greift es nur für
  Mitglieder, deren Hinweis man hat (meist Kontakte) – sonst wie bisher. Nie von Pseudonymen.
- **Node:** ein Blob bis 768 KiB, bis 1024 Einträge, ein Eintrag bis 16 KiB, Nachricht bis 2 MiB; Blob einmal für Adresse und
  Gesamtspeicher, je Postfach mit; Ratenbremse je angefangene 32 Einträge eine Ablage. Die Grenzen (64 MB/Tag, 200 MB) mussten
  nicht steigen. Es gibt einen öffentlichen Node (`mesh-node1.3xd.eu`); Nutzer können weitere nennen – die Mailbox bildet je
  Inhalt **und Node** eine Sammel-Ablage (eigene wie Gast-Nodes).

**Etappe 2 – wie gebaut:** Der Verfasser (Admin) markiert seine Nachrichten in Gruppen mit „nur Admins senden“
(`Payload.Message.tally`); Mitglieder merken sich daraus `FEATURE_ANNOUNCE_TALLY = 4096` und schicken Reaktionen und Stimmen
dann nur an die Admins. Das Hauptgerät des Verfassers schickt entprellt (20 s, dann höchstens minütlich je Nachricht) einen
Stand `Payload.Tally` an die Mitglieder ohne Admin-Rolle: **Zähler je Emoji bzw. Antwort und Zahl der Abstimmenden, ohne
Namen**. Mitglieder ersetzen damit die Reaktionen bzw. Stimmen der anderen durch Platzhalter-Zeilen (Schlüssel „#t:…“, die
Oberfläche zählt sie wie bisher und zeigt „N weitere Mitglieder“); die eigene bleibt sofort sichtbar und zählt nicht doppelt.
Admins behalten die echten Zeilen. Ältere Apps schicken weiter an alle und verwerfen den Stand; ältere Verfasser markieren nicht
(dann wie bisher). Ein beendetes Poll gilt mit dem Endstand (`PollClose`, mit Namen) wie bisher.

**Computer:** Zahlen in der Blase stimmen ohne Änderung (das Handy zählt die Platzhalter mit). `reactors` liefert die anderen je
Emoji als einen Eintrag `{name: "N weitere Mitglieder", emoji, others: N}`, `votes` je Antwort zusätzlich `count` und `others`;
Platzhalter tauchen nie als Person auf (auch nicht in `recent`). Neuere Computer zeigen „N weitere Mitglieder“ mit
Gruppensymbol statt Profilbild (`desktop/src/renderer/actions.js`), ältere den Namen samt Emoji. Geprüft in
`desktop/tools/mesh-community-e2e.js` (Sonntagslauf: ❤️ 4, „3 weitere Mitglieder“, Stimmen „2 bzw. 3 weitere Mitglieder“).

**Zahlen** (`tools/sender-keys-estimate.py`, Zeile „umgesetzt“; Annahmen wie in 1.3, alle Empfänger mit neuer Version):

| 255 Mitglieder | heute | umgesetzt |
|---|---|---|
| Foto: Upload beim Admin | 93 MB | **0,8 MB** |
| Foto: im Postfach des Nodes | 52 MB | **0,4 MB** |
| Text: Upload / Anfragen | 0,9 MB / 306 | 0,5 MB / 1 Sammel-Ablage + Tunnel zu den gerade Verbundenen |
| Gruppenstand nach einem Beitritt | 9,3 MB | **0,5 MB** |
| Reaktion eines Mitglieds | 306 Zustellungen, 0,9 MB | 3 Umschläge an die Admins, ~10 KB |
| Inventar über den Node (eine Ankündigung) | ~0,4–0,9 MB | 0 |
| Pseudonym-Tarnabruf eines Fotos an 255, Mobilfunk | bis ~75 MB | 0 (im WLAN bzw. in der Nähe) |

Der Text-Upload bleibt höher als im Entwurf (0,2 MB), weil Tunnel zu den gerade am Node verbundenen Empfängern weiter entstehen
(Verwaltung ~3 KB je Tunnel); ihren Inhalt tragen sie nicht mehr. Gemessen ist davon noch nichts (Etappe 0, live).

**Tests:** App `InventoryRulesTest`, `CoverRulesTest`, `SharedContentTest` (gemeinsamer Vektor der Blob-ID mit dem Node),
`FanOutTest`, `TalliesTest`; Node `test/mailbox-fan.test.js` (einmal gespeichert, Token je Eintrag, Kontingente, Abholen in
Teilen, Neustart, Ratenbremse, 255 Postfächer in einer Anfrage, ältere Clients unverändert).

**Ausrollen:** zuerst den Mesh-Node (neue Fähigkeit `fan`; ältere Apps merken nichts), dann die Apps. Apps ohne `fan` am Node
legen wie bisher einzeln ab. **Live zu prüfen:** Ankündigung mit Foto an mehrere Mitglieder mit neuer App (Häkchen ✓ nach der
Ablage, ✓✓ nach Abholen), ein Mitglied mit älterer App (bekommt den gewöhnlichen Umschlag), Mitglied im Flugmodus (Weckruf
durch den Node), Reaktion eines Mitglieds (erscheint beim Admin sofort, bei den anderen nach ~20 s als Zähler), Postfach aus
(dann einzeln wie bisher), anonyme Gruppe mit Foto im Mobilfunk (kommt erst im WLAN).

## Kurzfassung

- Heute versiegelt das Handy jede Gruppennachricht **je Gerät jedes Mitglieds** (Noise_X) und bringt jede Kopie einzeln an:
  über einen eigenen Tunnel am Mesh-Node oder eine eigene Ablage im Postfach. Teuer ist dabei nicht das Rechnen (Text an 255
  Mitglieder ≈ 0,3 s), sondern **die Zahl der Zustellungen** (306 Tunnel bzw. Ablagen; die Grenzen des Nodes strecken das auf
  ≥ 3,6 min) und bei Medien **die Bytes**: ein Foto an 255 ≈ 93 MB Upload und 52 MB im Postfach – das Tageskontingent je
  Adresse ist 64 MB, der ganze Postfach-Speicher von `mesh-node1` 200 MB.
- Unbemerkt am teuersten ist der **Gruppenstand**: Jeder Beitritt schickt den vollständigen Stand (~23 KB bei 256 Mitgliedern) an
  alle. Eine Community auf 256 zu füllen kostet den Admin ≈ 820 MB Upload.
- **Sender-Keys allein sparen bei MeshUp kaum Daten.** Signal und WhatsApp sparen, weil ihr Server die eine Gruppen-Chiffre
  verteilt. MeshUp hat keinen Verteiler: Das Handy müsste die eine Chiffre trotzdem jedem Gerät einzeln bringen. Sie sparen
  Rechenzeit, Platz im Postausgang und im Nahbereichs-Mesh Kopien – nicht Upload, nicht Zustellungen.
- Gespart wird erst mit einem **Verteiler am Mesh-Node** (Fan-out: einmal hochladen, der Node legt in alle Postfächer). Der
  braucht einen gemeinsamen Chiffretext – entweder Sender-Keys oder, einfacher, einen **Inhaltsschlüssel je Nachricht**: Inhalt
  einmal verschlüsselt, je Gerät nur ein kleiner Umschlag mit dem Schlüssel (so arbeiten die Dateien heute schon).
- **Empfehlung:** Etappe 1 „Sammel-Ablage“ = Fan-out am Node + Inhaltsschlüssel, zuerst für Ankündigungsgruppen und
  Gruppenstände: Foto an 255 **93 MB → 0,6 MB**, Text **306 Anfragen → 1**, Beitritt **9,3 MB → 0,3 MB** – ohne neuen
  Schlüsselzustand, Häkchen und Sicherheit wie heute. Etappe 2 Reaktionen in Ankündigungen nur an Admins. Etappe 3
  **Sender-Keys** obendrauf (Text 206 KB → 39 KB, keine Einzel-DH, eine Kopie im Nahbereich) – nötig, wenn Communitys über 256
  wachsen sollen. MLS jetzt nicht.

## 1. Ist-Analyse

### 1.1 Weg einer Gruppennachricht heute

1. **Empfänger:** `recipientsOf` nimmt alle Mitglieder außer den eigenen Identitäten (`data/ChatRepository.kt:525-534`).
   Ankündigungsgruppen sind gewöhnliche Gruppen mit `announce`; eine Community selbst schickt nichts (`:532`).
2. **Versiegeln:** `sealToChat` (`ChatRepository.kt:549`) → `Outbox.sealToChat` (`data/Outbox.kt:231`) plant mit
   `DeviceRouting.chatPlan` je Empfänger; `sealDirect` (`Outbox.kt:102`) packt mit `DeviceEnvelopes.plan` (`Outbox.kt:117`,
   `devices/DeviceEnvelopes.kt:23-42`) **je Gerät** eine Hülle, `sealOne` (`Outbox.kt:141`) ruft je Gerät
   `EnvelopeCrypto.seal` (`mesh/protocol/Envelope.kt:112`): frischer Ephemeral, Noise_X (es, ss), Quittungsgeheimnis aus einem
   weiteren DH (`Envelope.kt:123`) – rund **4 X25519-Skalarmultiplikationen je Gerät** und eine ChaCha20-Poly1305- plus
   SHA-256-Runde über den ganzen Inhalt. Jeder Umschlag liegt **vollständig** in der Tabelle `envelopes`, bis er quittiert ist
   (`Outbox.kt:166`, Gültigkeit 14 Tage, `mesh/MeshEngine.kt:1870`).
3. **Erstkontakt:** Nachrichten gehen mit `withProfile = true` (`ChatRepository.kt:1711`): Wer das Profil noch nicht hat, bekommt
   zusätzlich Profil (mit Postfach-Hinweisen, `Outbox.kt:432`) und Geräteliste.
4. **Reaktionen und Stimmen** gehen ebenso an alle (`ChatRepository.kt:2402`, `:749`) – auch in Ankündigungsgruppen, wo sie
   erlaubt bleiben (`docs/communities-meshup.md:153`). Jede Reaktion eines Mitglieds kostet *sein* Handy N Zustellungen.
5. **Gruppenstand:** `broadcastGroup` (`ChatRepository.kt:3610-3657`) schickt bei jeder Änderung – also bei **jedem Beitritt** –
   den vollständigen Stand (alle Mitglieder mit Schlüssel, Name, Nodes; `Payload.kt:1652`) je Mitglied einzeln
   (`ChatRepository.kt:3640`).
6. **Zustellen** (`MeshEngine.announce`/`distribute`, `MeshEngine.kt:1482-1508`):
   - **direkt** (WLAN, Bluetooth, schon offener Tunnel): Umschlag an die Verbindung mit passendem Empfänger-Tag;
   - **Mesh-Node:** Für jedes Gerät, an das etwas wartet, fragt die App einen **eigenen Tunnel** an (`wanted`,
     `mesh/transport/RelayTransport.kt:679`, `requestTunnel` `:554`): neue TCP-Datenverbindung, Noise_XX samt Hello, PRESENCE,
     ABOUT, Inventar, DONE-Abgleich. Der Node erlaubt 120 Anfragen je Minute und 64 Tunnel gleichzeitig (`meshup_node/internal/relay`);
   - **Inventar:** Jede neue Verbindung bekommt die Köpfe **aller** eigenen wartenden Umschläge (32 Byte je Eintrag,
     `MeshEngine.kt:1169`, `packInventory` `:1761`) – bei einer Nachricht an N Geräte wächst das mit N²;
   - **Postfach:** Ist ein Gerät eine Minute nicht erreichbar (`mesh/MailboxRules.kt:71`), legt die App jeden Umschlag **einzeln**
     als Base64 in JSON ab (`mbox-put`, `meshup_node/internal/mailbox`) – höchstens 60 je Minute und 64 MB je Adresse und Tag, 200 MB
     für alle Postfächer zusammen (`mailbox.js:77-89`). Abgelegt wird nur bei Geräten, deren Postfach-Hinweis man hat – und den
     schickt nur, wer einem sein Profil geschickt hat (`Outbox.kt:432`, `data/PeerNodes.kt:42`);
   - **Wecken:** Schlafende weckt der Node nach der Ablage, sonst das Handy selbst per POST an jede Push-Adresse
     (`push/PushManager.kt:32-42`) und bleibt danach bis zu 90 s wach (`push/WakeWait.kt:16-21`);
   - **Nahbereich:** Weiterleitende Geräte speichern jede Kopie einzeln (`MeshEngine.kt:1373-1391`).
7. **Rückweg:** je Umschlag eine Quittung (DONE mit Quittungsgeheimnis), aus dem Postfach gesammelte Wegmeldungen je Absender
   (`delivery/RouteReports.kt`), Lesebestätigungen nur an den Absender (`ChatRepository.kt:2669`).

### 1.2 Was das für große Gruppen heißt

- **Ankündigungen erreichen Offline-Mitglieder zeitnah nur über das Postfach** – sofern der Admin deren Postfach-Hinweis hat; sonst
  erst, wenn beide zugleich erreichbar sind (Weckruf vom Handy des Admins, Umschlag wartet bis zu 14 Tage in seinem Postausgang).
  Den Hinweis hat in der Regel nur der Admin, der das Mitglied aufgenommen hat (`JoinRequest` geht mit Profil an ihn,
  `ChatRepository.kt:3594`, `data/MeshCommunities.kt:338`); weitere Admins nicht.
- **Reaktionen in Ankündigungsgruppen** erreichen Offline-Mitglieder praktisch nie zeitnah: Mitglieder schicken einander keine
  Profile, haben also keine Postfach-Hinweise voneinander. Die Reaktion wartet beim Reagierenden, bis beide zugleich online sind.
- **Die Grenze 256** (`groups/CommunityRules.kt:16`, `:110`) steht ausdrücklich wegen des Fan-outs
  (`docs/communities-meshup.md:304`).

### 1.3 Zahlen

Annahmen (Schätzung, Etappe 0 misst nach): 1,2 Geräte je Mitglied; 30 % der Empfänger-Geräte gerade am Node (Tunnel), der
Rest übers Postfach; je Tunnel ~3 KB Verwaltung (TCP zweimal, Noise_XX mit Hello, Signale); X25519 0,25 ms, ChaCha20-Poly1305
plus SHA-256 150 MB/s (BouncyCastle auf einem Mittelklasse-Handy); Mobilfunk 5 Mbit/s hoch; Funk aktiv 1,2 W, Akku 17 Wh.
„Akku“ ist eine **Untergrenze** (Funk aktiv, solange hochgeladen wird bzw. die Grenzen des Nodes warten lassen – ohne die Minute
bis zur Ablage, ohne Weckrufe und Wiederholungen). Inhalte: Text 250 B, Reaktion 150 B, Foto 250 KB, Gruppenstand 90 B je
Mitglied + 600 B.

**Heute, Ankündigung an 255 Mitglieder (306 Geräte):**

| Fall | Umschläge | je Stück | Upload | Krypto-CPU | Zustellungen | min. Dauer (Node-Grenzen) | Postausgang | im Postfach |
|---|---|---|---|---|---|---|---|---|
| Text | 306 | 418 B | 0,9 MB (davon ~0,44 MB Inventar) | ~0,3 s | 306 | 3,6 min | 125 KB | 87 KB |
| Foto | 306 | 250 KB | **93 MB** | ~1,4 s | 306 | 3,6 min (Upload allein 2,5 min) | **75 MB** | **52 MB** |
| Reaktion eines Mitglieds | 306 | 418 B | 0,9 MB | ~0,3 s | 306 | (meist kein Postfach, s. o.) | 125 KB | – |
| Gruppenstand nach einem Beitritt | 306 | 23 KB | **9,3 MB** | ~0,4 s | 306 | 3,6 min | 7 MB | 4,9 MB |
| Community von 1 auf 256 füllen | Σ | | **≈ 820 MB** | | | | | |

Mit der Gruppengröße: Text an 64 Mitglieder 142 KB / 77 Zustellungen / 0,9 min; an 1000 Mitglieder **8,3 MB** (Inventar wächst
mit N²) / 1200 Zustellungen / 14 min. Akku je Ankündigung an 255 ≥ 0,4 % – zehn am Tag ≥ 4 %.

**Varianten im Vergleich (255 Mitglieder):**

| Variante | Text: Upload / Anfragen | Foto: Upload | Beitritt: Upload | Krypto-CPU | Foto im Postfach | Akku (Text) |
|---|---|---|---|---|---|---|
| heute | 0,9 MB / 306 | 93 MB | 9,3 MB | 0,3–1,4 s | 52 MB | ≥ 0,42 % |
| (a) Sender-Keys allein | 0,47 MB / 306 | 92,5 MB | 8,9 MB | ≈ 0 | 52 MB | ≥ 0,42 % |
| (b) Fan-out, Umschläge nur gebündelt | 0,2 MB / 1 | 100 MB | 9,3 MB | wie heute | 75 MB | ≥ 0,01 % |
| (e)+(b) Inhaltsschlüssel + Fan-out | 0,2 MB / 1 | **0,6 MB** | **0,29 MB** | ~0,3 s | 0,4 MB | ≥ 0,01 % |
| (c) Sender-Keys + Fan-out | **0,04 MB / 1** | 0,37 MB | 0,07 MB | ≈ 0 | 0,27 MB | ≥ 0,01 % |
| (d) MLS + Fan-out | je Nachricht wie (c); Mitgliederwechsel O(log N) Commit + Welcome | | | | | |

Community auf 256 füllen: heute ≈ 820 MB, mit Stand einmal verschlüsselt + Fan-out ≈ 23 MB.

### 1.4 Wo die Kosten wirklich liegen

1. **Zustellungen, nicht Rechnen.** Für Text ist die Krypto-CPU (0,3 s im Hintergrund) Nebensache. Was zählt: 306 Tunnel bzw.
   Ablagen, die Grenzen des Nodes (60 Ablagen/min) halten das Handy Minuten wach, und das Inventar wächst mit N².
2. **Bytes bei Medien.** Ein Foto an 255 sprengt fast das Tageskontingent des Nodes und belegt ein Viertel seines
   Postfach-Speichers; im Postausgang des Admins liegen bis zur Quittung 75 MB.
3. **Gruppenstand bei Beitritten** – größter Einzelposten, vor allem beim Aufbau einer Community.
4. **Reaktionen** verteilen dieselbe Last auf jedes Mitglied und erreichen Offline-Mitglieder kaum.
5. Folgerung: Ein gemeinsamer Chiffretext (Sender-Keys oder Inhaltsschlüssel) hilft nur **zusammen mit einem Verteiler**.

### 1.5 Nebenbefunde (unabhängig vom Plan prüfen)

- **Inventar O(N²) über den Node:** Eigene Umschläge an *andere* gehen als Inventar an jede Verbindung, auch über den Mesh-Node
  (`MeshEngine.kt:1169`, Bedingung `it.own || s.kind.nearby`). Dort holt sie niemand zum Weiterreichen (`relayAllowed` nur in der
  Nähe, `:1497`) – außer:
- **Tarnabruf über den Mobilfunk:** Wer ein Pseudonym hat, fordert *alle* angebotenen Umschläge an (`wantAll` bei
  `ownTags.size > 1`, `MeshEngine.kt:1291`), auch über einen Tunnel, und verwirft sie dann (`:1366-1371`). Wartet beim Gegenüber
  gerade ein Foto an 255 Mitglieder, lädt ein Mitglied mit anonymer Gruppe bis zu 305 fremde Umschläge (~75 MB; je Abruf höchstens 1000) über den Node.
  Das ist wohl als Tarnung gewollt, sollte aber über den Node gedeckelt werden (etwa nur Umschläge unter 4 KB oder nur Köpfe).
- **Vorwärtsgeheimnis** gibt es heute nicht gegenüber einem erbeuteten Empfängerschlüssel (`docs/grenzen.md:77-79`) – wichtig
  für die Bewertung in Abschnitt 3.

## 2. Varianten

### (a) Sender-Keys wie Signal

**Ablauf, auf MeshUp übertragen:**

- Jedes **sendende Gerät** hat je Gruppe eine Kette: Ketten-ID (16 Byte Zufall), Kettenschlüssel `ck` (32 Byte), Zähler und ein
  eigenes **Ed25519-Signaturschlüsselpaar** (BouncyCastle `Ed25519`, schon im Projekt – *nicht* XEdDSA: dessen Signieren
  rechnet mit BigInteger und ist für „selten“ gebaut, `crypto/XEdDSA.kt:14-16`).
- Nachrichtenschlüssel wie bei Signal: `mk = HMAC(ck, 0x01)`, danach `ck = HMAC(ck, 0x02)`; aus `mk` per HKDF Schlüssel und Nonce
  für ChaCha20-Poly1305 (`crypto/Crypto.kt:52`, `:73`, `:97`). Benutzte Schlüssel werden gelöscht.
- **Verteilung** (`SenderKey`: Gruppe, Ketten-ID, Zähler, `ck`, Signatur-Schlüssel) **paarweise** in gewöhnlichen Umschlägen an
  jedes Gerät jedes Mitglieds – Noise_X belegt, von welchem Gerät sie kommt; die Mehrgeräte-Hüllen bleiben, wie sie sind.
- **Gruppen-Umschlag:** Kopf wie Umschlag Version 1 (damit ältere Weiterleitende, Nodes und `mailbox.js` ihn annehmen, siehe
  Abschnitt 4), Inhalt: Ketten-ID, Zähler, Chiffre, Ed25519-Signatur über alles.
- **Wechsel** der Kette bei Entfernen, Sperren, Verlassen und widerrufenen Geräten, periodisch und nach Wiederherstellen
  (Abschnitt 3.2); neue Mitglieder bekommen nur die aktuelle Kette.

| Vorteile | Nachteile |
|---|---|
| Versiegeln einmal: keine DH je Empfänger, ein Umschlag im Postausgang statt N | **Spart ohne Verteiler weder Upload noch Zustellungen** (Tabelle: 92,5 MB statt 93 MB je Foto) |
| Im Nahbereichs-Mesh trägt ein Weiterleitender eine Kopie für alle | Neuer Zustand je Gruppe × Absendergerät × Empfängergerät; Fehler darin = unlesbare Nachrichten |
| Vorwärtsgeheimnis innerhalb der Kette (nur begrenzt wirksam, Abschnitt 3.1) | Jeder Wechsel kostet N paarweise Umschläge je Absendergerät |
| Signatur je Absender: Mitglieder können einander nicht fälschen | Keine Quittung je Empfänger am Gruppen-Umschlag (Weiterleitende dürften ihn sonst nach der ersten verwerfen) |
| Reife, gut verstandene Bauweise (Signal, WhatsApp) | Verteilung und Gruppen-Umschlag reisen getrennt: Halten und Nachfordern nötig |

### (b) Fan-out am Mesh-Node

Das Handy lädt **einmal** hoch, mit einer Liste von Postfach-Einträgen (Kennung, Label, Ablage-Token je Empfänger-Gerät); der
Node legt in jedes Postfach, weckt wie heute je Postfach und meldet verbundenen Besitzern „neu“. Vorhandene Bausteine: Postfach,
Ablage-Token je Kontakt, Wecken, Plätze (`meshup_node/internal/mailbox`, `mesh/Mailbox.kt`).

| Vorteile | Nachteile |
|---|---|
| **Eine Anfrage** statt N Tunnel bzw. Ablagen; das Handy ist nach Sekunden fertig, wecken übernimmt der Node | Hilft nur mit **gemeinsamem Chiffretext** bei den Bytes – mit N verschiedenen Umschlägen bleibt der Upload gleich (100 MB je Foto) |
| Spart auch dem Node Speicher (Foto: 0,4 MB statt 52 MB, mit gemeinsamem Inhalt) | Node-Funktion nötig (Betreiber muss aktualisieren); ältere Nodes: heutiger Weg |
| Unabhängig von der Kryptografie, passt zu (a), (e) und (d) | Nur für Empfänger mit Postfach an einem Node, mit dem das Handy verbunden ist (eigener oder Gast) |
| Online-Empfänger hören „neu“ und holen sofort ab – Tunnel entfallen | **Metadaten:** Der Node sieht die Empfängerliste (Postfach-Kennungen) einer Nachricht in *einer* Anfrage (Abschnitt 3.6) |
| | Der Admin braucht die Postfach-Hinweise aller Mitglieder (heute nur vom Aufnehmenden, Abschnitt 1.2) |

### (e) Inhaltsschlüssel je Nachricht (Zwischenweg, zusätzlich untersucht)

Der Inhalt (Foto, Gruppenstand, alles über ~1 KB) wird **einmal** mit einem zufälligen Schlüssel verschlüsselt (ein „Blob“); jedes
Empfänger-Gerät bekommt wie heute einen eigenen Noise_X-Umschlag, darin aber nur Schlüssel, Prüfsumme und Verweis (~0,5 KB). So
arbeiten die großen Dateien schon: Blöcke einmal verschlüsselt, Schlüssel im Ende-zu-Ende-Manifest (`files/FileTransfers.kt:60-65`).

| Vorteile | Nachteile |
|---|---|
| **Kein neuer Schlüsselzustand**, kein Wechsel bei Mitgliederänderung: Der nächste Schlüssel geht nur an die aktuellen Mitglieder | Weiter N kleine Umschläge und 4N X25519 je Nachricht (0,3 s bei 255 – unkritisch) |
| Quittungen, Häkchen, Zustellweg, Postfach-Logik je Empfänger bleiben unverändert | Der Blob braucht einen Ablageort – sinnvoll nur mit (b) (oder später P2P-Blöcke wie bei Dateien) |
| Sicherheit exakt wie heute (Absender je Umschlag belegt, Blob über Prüfsumme gebunden) | Für reinen Text kein Gewinn an Bytes (der Umschlag ist schon klein) – dort hilft nur (b) |
| Gilt für jeden Inhaltstyp: Nachricht, Gruppenstand, Community-Stand | |

### (c) Kombination: Sender-Keys + Fan-out

Bauweise von Signal und WhatsApp: ein Gruppen-Umschlag, der Node legt ihn in alle Postfächer; paarweise gehen nur die Verteilungen
(bei Wechseln). Größte Ersparnis (Text an 255: 39 KB statt 0,9 MB; Foto 0,37 MB), aber alle Nachteile von (a) und (b) zusammen. Der
Mehrgewinn gegenüber (e)+(b) ist bei 255 Mitgliedern klein (Text 206 KB → 39 KB, 0,3 s CPU → 0), wird aber bei 1000+ und bei vielen
kleinen Nachrichten (Reaktionen) spürbar und ist der einzige Weg, der im Nahbereichs-Mesh Kopien spart.

### (d) MLS (RFC 9420)

- **Kosten:** Nachrichten O(1) wie Sender-Keys; Mitgliederwechsel O(log N) (Commit) plus Welcome für Neue (enthält den Baum, O(N)).
  Echte **Post-Compromise-Sicherheit** durch Updates – der einzige echte Sicherheitsgewinn gegenüber (a).
- **Bibliotheken ohne Google:** BouncyCastle `bcmls-jdk18on` (reines Java, seit 1.78, 2024; gleiche Familie wie unser `bcprov`
  1.86, `gradle/libs.versions.toml:26`) – wenig verbreitet; awslabs `mls-rs` (Rust) mit `mls-rs-uniffi` 0.1.0 (2024) für Kotlin –
  bräuchte Rust/NDK-Bau, JNI und einen Krypto-Anbieter (OpenSSL); OpenMLS (Rust) – eigene Bindungen nötig.
- **Grundproblem:** MLS setzt einen Zustelldienst voraus, der Commits **in eine Reihenfolge** bringt. Ohne Server entstehen Gabeln
  (zwei Admins committen gleichzeitig), und ein Mitglied, das einen Commit verpasst (Postfach nach 7 Tagen leer), kommt nicht mehr
  hinein. Dezentrale Ansätze sind Entwürfe: „Decentralized MLS“ (draft-kohbrok-mls-dmls-03, Einzelentwurf, abgelaufen) und
  „Distributed MLS“ (draft-xue-distributed-mls). Teilbar wäre: nur *ein* Admin-Gerät committet – das widerspricht Mehrgeräten und
  mehreren Admins.
- **Aufwand:** 2–3 Monate plus offene Protokollfragen. **Nicht jetzt**; (a) so bauen, dass ein späterer Wechsel über ein neues
  Fähigkeits-Bit und einen neuen Umschlag-Inhalt möglich bleibt.

### Gesamtbild

| | Upload | Zustellungen | neuer Zustand | FS/PCS | Aufwand | Reife ohne Server |
|---|---|---|---|---|---|---|
| (a) allein | ≈ heute | heute | groß | FS begrenzt, kein PCS | ~4 Wochen | gut |
| (b) allein | Text −75 %, Medien ≈ heute | **1** | keiner (Node: wenig) | wie heute | ~1,5 Wochen | gut |
| (e)+(b) | **−95…99 % bei Medien und Ständen** | **1** | keiner | wie heute | ~2–3 Wochen | gut |
| (c) | −99 % | 1 | groß | FS begrenzt | (e)+(b) + ~4 Wochen | gut |
| (d) | wie (c) | 1 | sehr groß | FS + PCS | Monate | schwach |

## 3. Sicherheit

### 3.1 Vertraulichkeit, Forward Secrecy, Post-Compromise

- **Heute:** Noise_X mit frischem Ephemeral je Umschlag. Wer den Schlüssel des *Absenders* erbeutet, liest nichts nach; wer den
  eines *Empfänger-Geräts* erbeutet, liest alle mitgeschnittenen Umschläge an dieses Gerät (`docs/grenzen.md:77-79`) und alle
  künftigen. Mitschneiden ist leicht: Weiterleitende und Nodes speichern Umschläge.
- **(e) Inhaltsschlüssel:** exakt wie heute – der Blob-Schlüssel steckt im Noise_X-Umschlag.
- **(a)/(c) Sender-Keys:** Innerhalb einer Kette schützt die Ratsche frühere Nachrichten, wenn nur der **Gerätezustand** erbeutet
  wird. Wer aber den Identitätsschlüssel eines Empfängers erbeutet *und* die Verteilung mitgeschnitten hat, öffnet die Verteilung
  und rechnet die ganze Kette ab ihrem Start nach. Ehrlich: **kein nennenswerter FS-Gewinn, solange der paarweise Kanal keine
  Ratsche hat** (eigenes Projekt: X3DH/PQXDH + Double Ratchet paarweise – dann erben Sender-Keys deren Schutz). Kein PCS – heute
  auch nicht; ein Wechsel alle 7 Tage begrenzt, wie lange ein erbeuteter Kettenzustand künftige Nachrichten öffnet.
- **(d) MLS:** FS und PCS echt, sofern Mitglieder regelmäßig Updates committen – siehe Grundproblem oben.
- Kettenschlüssel lägen wie die Nachrichten selbst in der Datenbank (nicht eigens verschlüsselt, `docs/grenzen.md` „Chats
  sperren“); das ist kein neues Risiko gegenüber den gespeicherten Klartexten.

### 3.2 Entfernen von Mitgliedern und Schlüsselwechsel

- **(e):** nichts zu tun – der nächste Inhaltsschlüssel geht nur an die aktuelle Liste. Ein Entfernter kann einen schon bekommenen
  Blob lesen, keinen späteren.
- **(a):** Nach Entfernen, Sperren, Verlassen (`GroupLeave`) oder einem widerrufenen Gerät eines Mitglieds **verwirft jedes
  Gerät seine ausgehende Kette** und verteilt vor der nächsten Nachricht eine neue an die verbleibenden Geräte. Regel: Nach einer
  Mitgliederänderung im eigenen Stand wird **nie** mehr mit der alten Kette gesendet. Kosten je Wechsel: N kleine Umschläge je
  sendendem Gerät – mit Fan-out eine Anfrage. In Ankündigungsgruppen senden nur Admins (mit Etappe 2 auch keine Reaktionen
  mehr an alle), also zahlen nur sie.
- Mehrere Admins: Erfährt Admin B die Entfernung später als Admin A, sendet B solange mit der alten Kette – genau so lange, wie er
  heute noch paarweise an den Entfernten schickt. Kein neues Fenster.
- Ein **Entfernter** kann mit seiner alten Kette weiter Gruppen-Umschläge erzeugen: Empfänger prüfen wie heute die Mitgliedschaft
  des Absenders laut eigenem Stand (`data/PendingGroupMessages.kt:22`, `GroupArrival.decide` `:41`) und in Ankündigungsgruppen
  die Admin-Rolle.
- **Beitritt:** neue Mitglieder bekommen die aktuelle Kette ab dem aktuellen Zähler (kein Lesen von Früherem). Was zwischen
  Beitritt beim Admin und Ankunft des Stands geschrieben wurde, reicht `GroupCatchUp` weiter paarweise nach (`data/GroupCatchUp.kt`).
- **Periodisch** (Vorschlag: 7 Tage oder 10 000 Nachrichten) und **nach Wiederherstellen eines Backups** neue Kette: Ein
  zurückgespielter Kettenstand würde Zähler – und damit Schlüssel und Nonce – wiederverwenden. Ausgehende Ketten kommen deshalb
  **nie** ins Backup und nie per Koppeln auf ein anderes Gerät.

### 3.3 Mehrere Geräte

- Ketten gehören **Geräten**, nicht Konten: Jedes eigene Gerät hat eine eigene ausgehende Kette (zwei Geräte mit derselben Kette
  wären Nonce-Wiederverwendung). Die eigenen anderen Geräte sind Mitglieder wie alle und bekommen die Verteilung wie jedes
  Empfänger-Gerät (`deviceLists.syncDevices()`).
- **Neues Gerät** eines Mitglieds (neue geprüfte Geräteliste): Absender verteilen ihm ihre aktuelle Kette vor ihrer nächsten
  Nachricht; Früheres kommt beim Koppeln über den Verlauf.
- **Widerrufenes Gerät:** wie Entfernen (Wechsel bei allen Absendern).
- **Zweitgerät an ältere Gegenüber** (`Outbox.needsRelay`, `Outbox.kt:129-135`): Diese Empfänger bekommen wie heute den
  paarweisen Weg, das Hauptgerät reicht weiter. Der Sammel-Weg gilt nur für Empfänger-Geräte, die ihn können.
- **(e):** je Empfänger-Gerät ein kleiner Umschlag wie heute – Mehrgeräte ändert sich nicht.

### 3.4 Offline-Mitglieder, Postfach, Reihenfolge und Verlust

- **(e):** Der kleine Umschlag und der Blob liegen am selben Postfach-Eintrag. Fehlt der Blob (Node verlor ihn, abgelaufen),
  quittiert der Empfänger den kleinen Umschlag nicht (wie `EnvelopeHeldBack`); der Absender ersetzt ihn bei der nächsten direkten
  Verbindung durch den vollständigen Umschlag von heute – doppelt Ankommendes fällt über Nachrichten-ID bzw. Standversion weg.
  Der Blob-Weg ist nur eine Abkürzung, der Postausgang bleibt die Wahrheit.
- **(a):** Verteilung und Gruppen-Umschlag gehen **in derselben Sammel-Ablage, Verteilung zuerst** – im Postfach kommen sie in
  dieser Reihenfolge an. Fehlt die Kette doch, **hält** der Empfänger den Gruppen-Umschlag (wie `EnvelopeHeldBack`,
  `MeshEngine.kt:1346`), bittet nach 2 Minuten mit `SenderKeyRequest` um die Kette und verwirft nach 3 Tagen. Der Absender
  antwortet mit der aktuellen Kette und reicht verpasste Nachrichten paarweise nach (wie `GroupCatchUp`); ältere Kettenstände
  hebt er nicht auf (sonst wäre die Ratsche wertlos).
- **Reihenfolge:** Der Zähler erlaubt Nachrechnen; übersprungene Schlüssel werden aufgehoben – höchstens 2000 je Kette und bis zum
  Ablauf des Umschlags (14 Tage), danach gelöscht. Doppeltes fällt über Zähler und Umschlag-ID (Grabsteine) weg.
- **Bestätigung der Kette:** Ein Empfänger-Gerät, das eine Verteilung verarbeitet hat, schickt `SenderKeyAck` (gebündelt je
  Absender wie `RouteReports`). Erst danach bekommt es Gruppen-Umschläge statt paarweiser – das ist zugleich der verlässliche
  Fähigkeitsnachweis (die Umschlag-Quittung allein beweist nichts: Ältere Versionen quittieren auch, was sie verwerfen,
  `docs/so-funktioniert-es.md:139`).
- **Quittungen:** Ein Gruppen-Umschlag trägt einen Quittungs-Hash ohne bekanntes Geheimnis – niemand quittiert ihn, Weiterleitende
  verwerfen ihn nach Ablauf (Vorschlag 7 statt 14 Tage). Den Zustellstand je Mitglied liefert die Wegmeldung, die jedes Gerät
  schon heute für Abgeholtes zurückschickt (`Payload.Route`, gebündelt in `delivery/RouteReports.kt`) – hier ohne
  Quittungsgeheimnis, mit Umschlag-ID; direkt vom Absender Empfangenes (dort gibt es heute keine Wegmeldung) bestätigt eine
  kleine Quittung. Häkchen je Mitglied bleiben damit möglich.

### 3.5 Schutz gegen Fälschung und Wiedereinspielen

- **Heute und (e):** Noise_X (ss) belegt das Absendergerät je Umschlag; der Blob ist über seine Prüfsumme im authentischen Umschlag
  gebunden – der Node kann ihn nicht tauschen.
- **(a):** Ed25519-Signatur je Gruppen-Umschlag mit dem Schlüssel aus der Verteilung, die paarweise authentisch kam. Ein reiner
  Gruppenschlüssel ohne Signatur ließe jedes Mitglied im Namen jedes anderen schreiben – deshalb ist die Signatur Pflicht.
  Signiert werden Ketten-ID, Zähler, Gruppen-ID und Chiffre (Etikett `MeshUp-sender-key/1`, verschieden von allen bisherigen).
- Wiedereinspielen: Zähler je Kette nur einmal; die Umschlag-ID bleibt aus dem Inhalt abgeleitet (Weiterleitende verwerfen
  Fälschungen wie heute, `Envelope.kt:144-158`).

### 3.6 Was der Mesh-Node erfährt

| | heute | mit Fan-out (b) |
|---|---|---|
| wer sendet | angemeldeter Schlüssel der Steuerverbindung | gleich |
| an wen | bei Tunneln die **Geräteschlüssel** der Empfänger (`connect`, `meshup_node/internal/relay`); bei Ablagen Postfach-Kennung und Label je Ablage, zeitlich gebündelt | Postfach-Kennungen und Labels **in einer Anfrage** – keine Geräteschlüssel; Tunnel entfallen für diese Empfänger |
| Gruppengröße | aus Zeit und gleicher (aufgefüllter) Größe ableitbar | ausdrücklich |
| Inhalt, Gruppen-ID, Namen | nein | nein |
| Größe | je Umschlag (auf 128 B aufgefüllt) | Blob-Größe – Vorschlag: auf Stufen (16 KB, dann +25 %) auffüllen |
| Zusammenhang Postfach ↔ Gerät | Besitzer holen angemeldet ab – also ja | gleich |

Ehrlich: Ein Node-Betreiber kann heute schon die Mitgliederliste einer großen Gruppe (als Geräteschlüssel) aus Tunneln und
Ablagen ableiten; der Fan-out macht das bequemer, nicht neu möglich, und spart die Tunnel, die sogar die Schlüssel nennen.
Wer das nicht will, schaltet das Postfach ab (Einstellungen > Verbindungen) – dann gilt der heutige Weg. Für **Gast-Nodes** gilt
dasselbe; dort nur für Empfänger, die diesen Node selbst nennen.

### 3.7 Nahbereich und Pseudonyme

- **Nahbereich (a):** Der Gruppen-Umschlag braucht ein Tag, das Mitglieder wiedererkennen. Vorschlag: aus Ketten-ID und Datum
  abgeleitet (`MeshUp-group-tag/1`), damit es sich täglich ändert. Wer es anfordert, verrät Nachbarn eine Mitgliedschaft – heute
  verrät das dauerhafte Empfänger-Tag (`Envelope.kt:104`) mehr. Gewinn: ein Weiterleitender trägt eine Kopie statt N.
- **Anonyme Gruppen** bleiben in allen Etappen beim heutigen Weg: Pseudonyme legen nie im Postfach ab (`mesh/MailboxRules.kt:24-25`),
  und eigene Ketten für Pseudonyme brächten neue Verknüpfungsrisiken.

## 4. Rückwärtsverträglichkeit

- **Fähigkeits-Bits:** höchstes heute ist `FEATURE_COMMUNITY_INVITES = 1024` (`mesh/protocol/Payload.kt:1828`, nicht 512).
  Vorschlag: `FEATURE_SHARED_CONTENT = 2048` (versteht `Payload.Shared` und holt Blobs aus dem Postfach, Etappe 1),
  `FEATURE_SENDER_KEYS = 8192` (Etappe 3; 4096 ist inzwischen `FEATURE_ANNOUNCE_TALLY`). Am Node die Fähigkeit `fan` in den Postfach-Features (wie `slots`).
- **Woher der Absender die Fähigkeit kennt:** heute nur aus Hello und Mehrgeräte-Hüllen (`data/IncomingHandler.kt:244`, `:450`, `:296-302`)
  – wer nur übers Postfach erreicht wird, verbindet sich nie mit dem Admin, und ein Hauptgerät schickt keine Hülle. Deshalb: `Payload.Nodes` bekommt `features`; ein
  Mitglied schickt es (mit Postfach-Hinweisen) einmal an **jeden Admin** seiner Ankündigungsgruppen und erneut, wenn sich
  `Hello.FEATURES` nach einem Update ändert. Für Etappe 3 zählt nur `SenderKeyAck` (3.4).
- **Gemischte Gruppen:** Der Plan wählt **je Empfänger-Gerät**: Sammel-Weg nur, wenn (1) die Fähigkeit bekannt ist, (2) ein
  Postfach-Hinweis an einem verbundenen Node mit `fan` vorliegt, (3) gerade keine direkte Nahbereichs-Verbindung besteht (die ist
  schneller und billiger). Alle anderen bekommen **genau den heutigen Umschlag** – eine Nachricht geht also als eine
  Sammel-Ablage plus K Einzelumschläge raus. Unbekannt heißt immer: heutiger Weg.
- **Ältere Weiterleitende und Nodes:** Gruppen- und Blob-Umschläge behalten Kopf Version 1 und die ID-Regel (32 Zufallsbyte an der
  Stelle des Ephemerals), damit `Envelope.decode`/`hasValidId` in alten Apps und `parseEnvelope` in `meshup_node/internal/mailbox`
  sie annehmen und weiterreichen. Ältere Nodes ohne `fan`: heutiger Weg.
- **Ältere Apps als Absender** schicken weiter paarweise – neue Empfänger nehmen beides an.
- **Ein neuer Inhalt `Shared` darf nie an ältere Geräte gehen:** Sie würden ihn still verwerfen und trotzdem quittieren
  (`docs/so-funktioniert-es.md:139-141`) – die Nachricht wäre verloren, der Absender sähe ✓✓. Daher die strenge Regel „nur bei
  bekannter Fähigkeit“.
- **Computer und Gateway:** Der Computer bekommt Nachrichten über das Handy (keine Änderung); das Bridge-Gateway
  (`meshup_node/gateway/src/mesh/envelope.js`) ist in keiner MeshUp-Gruppe und überliest Unbekanntes.
- Kein Herabstufungs-Problem: Der Rückfall auf den heutigen Weg ist genauso sicher, nur teurer.

## 5. Empfehlung

**Kern:** Erst den Verteiler bauen, dann die Kryptografie verfeinern. Die Sammel-Ablage mit Inhaltsschlüssel ((e)+(b)) holt den
größten Teil der Ersparnis ohne neuen Schlüsselzustand; Sender-Keys kommen danach für Ankündigungsgruppen, wenn die Grenze über
256 steigen soll. Klein anfangen: nur Ankündigungsgruppen von MeshUp-Communitys, nur ab 8 Empfänger-Geräten, nur bei Admins.

### Etappe 0 – Messen und Nebenbefunde (1–2 Tage)

- Auf A063 messen: X25519, ChaCha20-Poly1305, Ed25519, Einfügen großer Umschläge in `envelopes`; Upload (TrafficStats) und
  Wachzeit einer Ankündigung an simulierte Mitglieder (lokaler Node + `meshup_node/gateway/test/sim-device.js`).
- Nebenbefunde 1.5 entscheiden: Inventar über den Node auf Umschläge an dieses Gegenüber beschränken bzw. Tarnabruf über den Node
  deckeln.

### Etappe 1 – Sammel-Ablage mit Inhaltsschlüssel (≈ 2–3 Wochen)

- **Node** (`meshup_node/internal/mailbox`): `mbox-fan` – ein Blob plus bis zu 1024 Einträge (Kennung, Label, Token, kleiner Umschlag),
  Blob einmal gespeichert mit Referenzzähler, gelöscht nach der letzten Abholung bzw. nach Ablauf; `mbox-item` nennt Blob-ID und
  Größe, `mbox-blob` liefert ihn nur an Besitzer eines Postfachs mit passendem Eintrag. Kontingente: Blob einmal (Adresse/Tag,
  Gesamtspeicher), Einträge je Postfach wie heute (`boxItems`, `senderItems`); eine Sammel-Ablage zählt für die Ratenbremse wie
  wenige Ablagen. Fähigkeit `fan`.
- **App:** `Payload.Shared` (Blob-ID, Schlüssel, Größe) als Hülle um einen gewöhnlichen Inhalt; Sammel-Plan in `Outbox` (wer
  welchen Weg bekommt, Abschnitt 4), `Mailbox` lernt `mbox-fan`/`mbox-blob`, Empfang öffnet den Blob und verarbeitet den inneren
  Inhalt **mit dem Absender des äußeren Umschlags**. Erst für Nachrichten mit Medien und für Gruppen- und Community-Stände (Admins
  und neue Mitglieder mit Bildern bzw. Einladungsgeheimnis weiter einzeln), Text in Ankündigungen nur gebündelt.
- **Voraussetzung:** Postfach-Hinweise und Fähigkeiten aller Mitglieder bei allen Admins (`Payload.Nodes` mit `features`, s. o.).
- **Ergebnis** (255 Mitglieder): Foto 93 MB → 0,6 MB, Text 306 Anfragen → 1, Beitritt 9,3 MB → 0,3 MB, Community füllen
  820 MB → 23 MB; der Node speichert ein Foto einmal statt 255-mal.

### Etappe 2 – Reaktionen und Stimmen in Ankündigungen (3–5 Tage, nach Entscheidung)

Vorschlag: Reaktionen und Stimmen von Mitgliedern gehen in Ankündigungsgruppen **nur an die Admins** (und die eigenen Geräte); ein
Admin verteilt gesammelt einen kleinen Reaktions- und Umfragestand per Sammel-Ablage (signiert bzw. als Admin-Aussage). So zahlt
ein Mitglied 1–3 statt 255 Zustellungen, und Offline-Mitglieder sehen Reaktionen überhaupt. Ändert, was Mitglieder sehen
(Reaktionen anderer mit Verzögerung), deshalb Entscheidung des Nutzers.

### Etappe 3 – Sender-Keys für Ankündigungsgruppen (≈ 4 Wochen)

Format und Kette (3 Tage), Zustand und Migration (Tabellen für ausgehende/eingehende Ketten und übersprungene Schlüssel, 3 Tage),
Verteilung, Wechsel, `SenderKeyAck` (4 Tage), Halten und Nachfordern (3 Tage), Gruppen-Tag und Nahbereich in `MeshEngine`
(3 Tage), Tests und Doku (4 Tage). Gruppen-Umschläge gehen über dieselbe Sammel-Ablage; Absender sind nur Admin-Geräte.
Ergebnis: Text an 255 206 KB → 39 KB, keine DH je Empfänger, eine Kopie im Nahbereich. Danach Grenze 256 → 1000 prüfen.

### Etappe 4 – später

- Große **normale** Gruppen (alle senden): Fan-out braucht Postfach-Token aller Mitglieder bei allen. Idee: je Gruppe ein eigenes
  Ablage-Label mit Token, das ein Mitglied in seiner Verteilung (bzw. im Stand) nur der Gruppe gibt und beim Verlassen sperrt.
- Blobs auch im Nahbereich (ein Blob-Umschlag statt N) und große Dateien als Blöcke am Node.
- MLS neu bewerten, wenn ein dezentrales MLS standardisiert ist.

### Aufwand (grob, Arbeitstage)

| Etappe | Node | App | Tests/Doku | Summe |
|---|---|---|---|---|
| 0 Messen | – | 1 | 0,5 | 1–2 |
| 1 Sammel-Ablage + Inhaltsschlüssel | 3–4 | 6–8 | 2–3 | **11–15** |
| 2 Reaktionen an Admins | – | 2–4 | 1 | 3–5 |
| 3 Sender-Keys | – | 16 | 4 | **~20** |
| 4 normale Gruppen, Grenzen | 1–2 | 4–6 | 1–2 | 6–10 |
| (d) MLS statt 3 | – | 40–60 | + | Monate, Ausgang offen |

### Risiken

- **Node wird wichtiger:** Fällt er aus, greift der heutige Weg (Postausgang bleibt die Wahrheit) – langsamer, aber korrekt.
- **Metadaten** (3.6) – bewusst abwägen; abschaltbar mit dem Postfach.
- **Missbrauch des Fan-outs:** Ohne gültiges Token je Postfach legt niemand ab (wie heute); Grenzen je Anfrage (1024 Einträge) und
  je Blob verhindern Speicherverstärkung.
- **Verlorene Nachrichten durch falsche Fähigkeit** (`Shared` an Altgeräte) – strenge „nur wenn bekannt“-Regel, Tests mit alter APK.
- **Sender-Keys-Zustand:** Ketten nicht da, doppelt, nach Backup wiederverwendet – Halten/Nachfordern, Rotation nach Restore,
  nie Ketten kopieren; Vektortests.
- **Gemischte Wege** machen Häkchen und Fehlersuche schwerer – Zustellweg „Sammel-Ablage“ in der Nachrichteninfo zeigen.
- **Kontingente am Node** müssen für Blobs neu gedacht werden (Betreiber).

### Testplan

- **Unit (JVM, reine Logik wie bisher):** Sammel-Plan je Empfänger-Gerät (Fähigkeit, Postfach, Nahbereich, Schwelle, Pseudonyme,
  Zweitgerät/`needsRelay`); `Shared` ver- und entschlüsseln, falscher Schlüssel, manipulierter Blob, falsche Größe; gemeinsame
  Testvektoren App ↔ Node für Blob-ID und Kopf (wie `MailboxKeysTest`); Kette mit Vektoren, Zähler, übersprungene Schlüssel
  (Grenze 2000, Ablauf), Doppeltes; Wechselregeln (Entfernen, Sperren, Verlassen, Gerät widerrufen, Restore); `GroupArrival` mit
  Ketten entfernter und abgesetzter Absender; Halten und Nachfordern.
- **Node (`node --test` in `meshup_node/gateway/test`):** `mbox-fan` speichert einmal, zählt Referenzen, löscht nach letzter Abholung bzw. Ablauf;
  Token je Eintrag geprüft (falsche fallen einzeln durch); Kontingente; Wecken je Postfach; `mbox-blob` nur für Besitzer; ältere
  Clients ohne `fan` unverändert.
- **Ende-zu-Ende:** `tools/e2e-mailbox.js` erweitern bzw. `tools/e2e-fanout.js`: lokaler Node, 255 simulierte Mitglieder
  (`meshup_node/gateway/test/sim-device.js`), die App auf A063 als Admin – Ankündigung mit Foto, Beitritte, Entfernen; messen: Upload,
  Anfragen, Wachzeit, Häkchen je Mitglied.
- **Geräte:** A063 (Admin) und – nach Okay – Pixel 9 Pro als Mitglied; ein Gerät mit älterer APK (Rückfall); Zweitgerät als
  Mitglied; Flugmodus/Schlaf (Postfach, Weckruf); gleiches WLAN (direkter Weg bleibt). Akku vorher/nachher über `batterystats`.

## 6. Entscheidungen für den Nutzer

1. **Reihenfolge:** Erst Sammel-Ablage mit Inhaltsschlüssel (Etappe 1), Sender-Keys danach (Etappe 3) – statt Sender-Keys zuerst?
   (Empfehlung: ja, weil Sender-Keys allein kaum Daten sparen.)
2. **Fan-out am Mesh-Node:** Ist es in Ordnung, dass der Node die Empfänger-Postfächer einer Nachricht in einer Anfrage sieht?
   Standard an wie das Postfach und mit ihm abschaltbar?
3. **Reaktionen und Stimmen in Ankündigungsgruppen:** weiter an alle (heute, teuer, erreicht Offline-Mitglieder kaum) oder nur an
   die Admins, die sie gesammelt weitergeben (Etappe 2)?
4. **Grenzen:** bei 256 Mitgliedern bleiben oder Ziel 1000+ (dann Etappe 3 nötig)?
5. **`mesh-node1.3xd.eu`:** Blob-Speicher und Kontingente (heute 64 MB je Adresse und Tag, 200 MB gesamt, 7 Tage) anpassen?
6. **Sender-Keys-Einstellungen** (Etappe 3): Wechsel alle 7 Tage und bei jeder Mitgliederänderung; Nachrichten ohne Kette 3 Tage
   halten?
7. **MLS** zurückstellen?
8. **Nebenbefunde** (1.5) gleich angehen?

## Anhang: Formatentwürfe

Nur Skizzen zur Abschätzung – nicht verbindlich.

**Node (`fan` in mbox):**

    Gerät → Node: {t:"mbox-fan", ref, blob?: <Base64>, wake, items:[{id, label, token, env: <Base64>}]}
    Node → Gerät: {t:"mbox-fanned", ref, blob: "stored"|"duplicate"|…, status:[…je Eintrag…], retryAfter?}
    Node → Besitzer: {t:"mbox-item", …, blob?: <Blob-ID>, blobSize?}
    Gerät → Node: {t:"mbox-blob", id, ref}  →  {t:"mbox-blob-data", ref, data} | {…, error}

Blob-ID = SHA-256(Chiffre)[0..16) – der Node prüft sie, Gleiches fällt zusammen.

**App, Etappe 1:**

    Payload.Shared(blobId: 16 B, key: 32 B, size: Int)        // im Noise_X-Umschlag je Empfänger-Gerät
    Blob   = ChaCha20-Poly1305(key, Nonce 0, AD = "MeshUp-shared/1", Codec.encodePayload(Inhalt))   // key gilt nur für diesen Blob
    blobId = SHA-256(Blob)[0..16)                                                                  // Empfänger prüft vor dem Öffnen

Der innere Inhalt gilt als vom Absender des äußeren Umschlags; `Shared` ist (wie `MultiDevice`) nie verschachtelt.

**App, Etappe 3:**

    Payload.SenderKey(groupId, chain: 16 B, iteration: Int, chainKey: 32 B, signKey: 32 B (Ed25519), createdAt)
    Payload.SenderKeyAck(groupId, chains: [16 B])
    Payload.SenderKeyRequest(groupId, chain: 16 B, iteration: Int)
    Gruppen-Umschlag: Kopf wie Version 1 (Tag = SHA-256("MeshUp-group-tag/1" ‖ chain ‖ Tag-Datum)[0..16),
                      ackHash ohne Geheimnis) | 32 B Zufall | chain | iteration | AEAD(mk, aufgefüllter Inhalt)
                      | Ed25519(signKey, "MeshUp-sender-key/1" ‖ groupId ‖ chain ‖ iteration ‖ Chiffre)
    mk = HMAC-SHA256(ck, 0x01), ck' = HMAC-SHA256(ck, 0x02); Schlüssel und Nonce per HKDF aus mk
