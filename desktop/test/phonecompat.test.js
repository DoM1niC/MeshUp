'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const C = require('../src/renderer/phonecompat');

test('Stufe aus dem Hello: api, sonst calls (Stufe 3), sonst unbekannt', () => {
  assert.equal(C.levelOf({ api: 4, calls: 1 }), 4);
  assert.equal(C.levelOf({ api: 7 }), 7);
  assert.equal(C.levelOf({ calls: 1 }), 3, 'App mit Anrufen, aber ohne Stufe');
  assert.equal(C.levelOf({ name: 'Alt', version: 1 }), null, 'ganz alte App: 1 oder 2');
  assert.equal(C.levelOf({ api: 'x', calls: 0 }), null);
  assert.equal(C.levelOf({ api: 0 }), null);
  assert.equal(C.levelOf(null), null);
});

test('Nötige Stufe je Anfrage und Funktion', () => {
  for (const t of ['profile', 'chats', 'open', 'send', 'react', 'read', 'media', 'avatar']) assert.equal(C.requiredLevel(t), 1, t);
  for (const t of ['upload', 'sendMedia', 'fileChunk', 'stories', 'search', 'poll', 'edit', 'around']) assert.equal(C.requiredLevel(t), 2, t);
  for (const t of ['callStart', 'callSignal', 'callJoin']) assert.equal(C.requiredLevel(t), 3, t);
  assert.equal(C.requiredLevel('broadcast'), 5);
  assert.equal(C.requiredLevel('pollClose'), 6);
  for (const t of ['locationRequest', 'locationShare', 'locationDecline']) assert.equal(C.requiredLevel(t), 7, t);
  assert.equal(C.requiredLevel('neuInZukunft'), 1, 'Unbekanntes nicht sperren');

  assert.ok(C.supports(null, 'media'), 'unbekannte Stufe: erst einmal erlaubt');
  assert.ok(!C.supports(1, 'media'));
  assert.ok(C.supports(1, 'chats'));
  assert.ok(C.supports(2, 'status'));
  assert.ok(!C.supports(2, 'calls'));
  assert.ok(C.supports(3, 'calls'));
  assert.ok(!C.supports(4, 'broadcast'), 'Broadcast-Listen erst ab Stufe 5');
  assert.ok(C.supports(5, 'broadcast'));
  assert.ok(C.supports(null, 'broadcast'));
  assert.ok(!C.supports(5, 'pollEnd'), 'Laufzeit und Beenden von Umfragen erst ab Stufe 6');
  assert.ok(C.supports(6, 'pollEnd'));
  assert.ok(!C.supports(6, 'locationRequest'), 'Bitte um den Live-Standort erst ab Stufe 7');
  assert.ok(C.supports(7, 'locationRequest'));
  assert.ok(C.supports(null, 'locationRequest'));
  assert.ok(!C.supports(9, 'networks'), 'Netz-Chats über eine Bridge erst ab Stufe 10');
  assert.ok(C.supports(10, 'networks'));
  assert.ok(!C.supports(10, 'netMedia'), 'Medien in Netz-Chats erst ab Stufe 11');
  assert.ok(C.supports(11, 'netMedia'));
  assert.ok(!C.supports(11, 'netStatus'), 'Status über die Bridge erst ab Stufe 12');
  assert.ok(C.supports(12, 'netStatus'));
  assert.ok(!C.supports(11, 'netPolls'), 'Umfragen in Netz-Chats erst ab Stufe 12');
  assert.ok(C.supports(12, 'netPolls'));
  assert.ok(!C.supports(12, 'netPresence'), 'Online-Status in Netz-Chats erst ab Stufe 13');
  assert.ok(C.supports(13, 'netPresence'));
  assert.equal(C.requiredLevel('netWatch'), 13);
  // Stufe 14: Menü zum Chat in der Chatliste – als ungelesen markieren, im Netz archivieren.
  for (const t of ['chatUnread', 'netArchive']) assert.equal(C.requiredLevel(t), 14, t);
  for (const f of ['markUnread', 'netArchive']) {
    assert.ok(!C.supports(13, f), `${f} erst ab Stufe 14`);
    assert.ok(C.supports(14, f), f);
    assert.ok(C.supports(null, f), `${f}: unbekannte Stufe erst einmal erlaubt`);
  }
  // Was das Menü sonst kann (stumm, anheften, Favorit, leeren, löschen, blockieren, verlassen), gibt es seit Stufe 2.
  for (const t of ['chatSet', 'clearChat', 'deleteChat', 'block', 'group']) assert.equal(C.requiredLevel(t), 2, t);
  assert.equal(C.requiredLevel('read'), 1, 'Als gelesen markieren geht auf älteren Handys über „read“');
  assert.ok(!C.supports(14, 'forwardContacts'), 'Weiterleiten an Kontakte ohne Chat erst ab Stufe 15');
  assert.ok(C.supports(15, 'forwardContacts'));
  assert.equal(C.requiredLevel('forwardTargets'), 15);
  assert.equal(C.requiredLevel('forward'), 2, '„forward“ selbst bleibt Stufe 2 (mit chats wie bisher)');
  // Stufe 16: „Medien, Links und Doks“ eines Chats, Anrufliste, eigenes Profil bearbeiten.
  for (const t of ['gallery', 'calls', 'profileSet']) assert.equal(C.requiredLevel(t), 16, t);
  for (const f of ['gallery', 'callLog', 'profileEdit']) {
    assert.ok(!C.supports(15, f), `${f} erst ab Stufe 16`);
    assert.ok(C.supports(16, f), f);
    assert.ok(C.supports(null, f), `${f}: unbekannte Stufe erst einmal erlaubt`);
  }
  assert.ok(C.supports(3, 'calls'), 'Anrufe über den Computer bleiben Stufe 3 – die Anrufliste ist „callLog“');
  assert.equal(C.requiredLevel('callStart'), 3);
  // Bilder und Dateien der Übersicht kommen über die Anfragen aus dem Chat.
  for (const t of ['fileInfo', 'fileChunk', 'download']) assert.equal(C.requiredLevel(t), 2, t);
  assert.equal(C.requiredLevel('media'), 1);
  assert.equal(C.requiredLevel('upload'), 2, 'Profilbild vorher per „upload“');
  assert.ok(C.API_LEVEL >= 16, 'Stufe 16: Medien eines Chats, Anrufliste, eigenes Profil');
});

test('Stufe 17: Neuer Chat auch mit Kontakten im Netz', () => {
  assert.ok(C.API_LEVEL >= 17);
  assert.equal(C.requiredLevel('startTarget'), 17);
  assert.ok(C.supports(17, 'newChatTargets'));
  assert.ok(!C.supports(16, 'newChatTargets'), 'ältere Handys: Netz-Kontakte ohne Chat gesperrt');
  assert.ok(C.supports(15, 'forwardContacts'), 'die Liste selbst gibt es seit Stufe 15');
});

test('Stufe 18: Status am Computer erstellen wie in der App', () => {
  assert.ok(C.API_LEVEL >= 18);
  for (const t of ['storyPrivacy', 'storyPrivacySet']) assert.equal(C.requiredLevel(t), 18, t);
  for (const f of ['storyVideo', 'storyPrivacy']) {
    assert.ok(!C.supports(17, f), `${f} erst ab Stufe 18`);
    assert.ok(C.supports(18, f), f);
    assert.ok(C.supports(null, f), `${f}: unbekannte Stufe erst einmal erlaubt`);
  }
  // Videos gehen über dieselbe Anfrage wie Fotos – ältere Handys läsen sie als Foto, darum die Funktion storyVideo.
  assert.equal(C.requiredLevel('storyPost'), 2);
  assert.equal(C.requiredLevel('upload'), 2);
  assert.ok(C.supports(2, 'status'), 'Text- und Fotostatus wie bisher');
});

test('Stufe 19: Videos zuschneiden – nur Felder, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 19);
  assert.ok(!C.supports(18, 'videoTrim'), 'ältere Handys überlesen trimStartMs/trimEndMs');
  assert.ok(C.supports(19, 'videoTrim'));
  assert.ok(C.supports(null, 'videoTrim'), 'unbekannte Stufe erst einmal erlaubt');
  // Dieselben Anfragen wie bisher.
  for (const t of ['storyPost', 'sendMedia', 'upload']) assert.equal(C.requiredLevel(t), 2, t);
  assert.ok(!Object.values(C.REQUEST_LEVEL).includes(19), 'keine Anfrage der Stufe 19');
  assert.ok(C.supports(18, 'storyVideo'), 'Videostatus selbst gibt es seit Stufe 18');
});

test('Stufe 20: aus dem Status in den Chat mit dem Verfasser', () => {
  assert.ok(C.API_LEVEL >= 20);
  assert.equal(C.requiredLevel('storyChat'), 20);
  assert.ok(!C.supports(19, 'storyChat'), 'ältere Handys kennen „storyChat“ nicht');
  assert.ok(C.supports(20, 'storyChat'));
  assert.ok(C.supports(null, 'storyChat'), 'unbekannte Stufe erst einmal erlaubt');
  // Ausweg älterer Handys bei MeshUp-Kontakten: „startChat“ gibt es seit Stufe 2.
  assert.equal(C.requiredLevel('startChat'), 2);
  assert.ok(Math.max(...Object.values(C.REQUEST_LEVEL)) >= 20);
});

test('Stufe 21: Erwähnungen in Gruppen – Felder an send, edit, schedule und chatInfo, dazu „mentionChat“', () => {
  assert.ok(C.API_LEVEL >= 21);
  assert.equal(C.requiredLevel('mentionChat'), 21);
  assert.ok(!C.supports(20, 'mentions'), 'ältere Handys überlesen mentions und kennen mentionName nicht');
  assert.ok(C.supports(21, 'mentions'));
  assert.ok(C.supports(null, 'mentions'), 'unbekannte Stufe erst einmal erlaubt');
  // Gesendet wird mit denselben Anfragen wie bisher.
  for (const t of ['send', 'schedule']) assert.equal(C.requiredLevel(t), 1, t);
  assert.equal(C.requiredLevel('edit'), 2);
  assert.ok(Math.max(...Object.values(C.REQUEST_LEVEL)) >= 21);
});

test('Stufe 22: Mitglieder einer Netz-Gruppe verwalten – „netMember“ und „netMemberCandidates“', () => {
  assert.ok(C.API_LEVEL >= 22);
  for (const t of ['netMember', 'netMemberCandidates']) assert.equal(C.requiredLevel(t), 22, t);
  assert.ok(!C.supports(21, 'netMembers'), 'ältere Handys kennen die Anfragen nicht');
  assert.ok(C.supports(22, 'netMembers'));
  // Die Info selbst (samt memberCount) gibt es wie bisher.
  assert.equal(C.requiredLevel('chatInfo'), 2);
  assert.ok(Math.max(...Object.values(C.REQUEST_LEVEL)) >= 22);
});

test('Stufe 23: Status in Chats teilen und weiterleiten – „storyShare“ und „storyForward“', () => {
  assert.ok(C.API_LEVEL >= 23);
  for (const t of ['storyShare', 'storyForward']) assert.equal(C.requiredLevel(t), 23, t);
  assert.ok(!C.supports(22, 'storyShare'), 'ältere Handys kennen die Anfragen nicht');
  assert.ok(C.supports(23, 'storyShare'));
  // Die Auswahl kommt wie beim Weiterleiten über „forwardTargets“ (mit for: storyShare).
  assert.equal(C.requiredLevel('forwardTargets'), 15);
  assert.ok(Math.max(...Object.values(C.REQUEST_LEVEL)) >= 23);
});

test('Stufe 24: Karte wie in der App – „mapTile“, „liveStop“ und „liveMap“', () => {
  assert.ok(C.API_LEVEL >= 24);
  for (const t of ['mapTile', 'liveStop', 'liveMap']) assert.equal(C.requiredLevel(t), 24, t);
  assert.ok(!C.supports(23, 'liveMap'), 'ältere Handys: Standorte wie bisher bei OpenStreetMap');
  assert.ok(C.supports(24, 'liveMap'));
  // Das Kartenbild in der Blase kommt wie bisher über „media“ (map: true).
  assert.equal(C.requiredLevel('media'), 1);
  assert.ok(Math.max(...Object.values(C.REQUEST_LEVEL)) >= 24);
});

test('Stufe 25: WhatsApp-Anrufe über die Bridge – nur Felder, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 25);
  assert.equal(C.FEATURE_LEVEL.netCalls, 25);
  assert.ok(!C.supports(24, 'netCalls'), 'ältere Handys schicken canCall nicht – keine Knöpfe');
  assert.ok(C.supports(25, 'netCalls'));
  // Angerufen wird wie bisher mit „callStart“ (Stufe 3), nur mit einem Netz-Chat.
  assert.equal(C.requiredLevel('callStart'), 3);
  assert.equal(Math.max(...Object.entries(C.REQUEST_LEVEL).filter(([, n]) => n <= 25).map(([, n]) => n)), 24, 'Stufe 25 bringt keine neue Anfrage');
});

test('Stufe 26: Info zu einem Gruppenmitglied – „memberInfo“', () => {
  assert.ok(C.API_LEVEL >= 26);
  assert.equal(C.requiredLevel('memberInfo'), 26);
  assert.equal(C.FEATURE_LEVEL.memberInfo, 26);
  assert.ok(!C.supports(25, 'memberInfo'), 'ältere Handys: Klick auf ein Mitglied öffnet wie bisher seinen Chat');
  assert.ok(C.supports(26, 'memberInfo'));
  // Der Rückweg für ältere Handys bleibt „mentionChat“ (Stufe 21).
  assert.equal(C.requiredLevel('mentionChat'), 21);
  assert.equal(Math.max(...Object.values(C.REQUEST_LEVEL).filter((n) => n <= 26)), 26, 'memberInfo ist die neueste Anfrage bis 26');
});

test('Stufe 27: In einem Netz anmelden am Computer – „netLogins“ …', () => {
  assert.ok(C.API_LEVEL >= 27);
  for (const r of ['netLogins', 'netLoginStart', 'netLoginSubmit', 'netLoginClose']) assert.equal(C.requiredLevel(r), 27, r);
  assert.equal(C.FEATURE_LEVEL.netLogin, 27);
  assert.ok(!C.supports(26, 'netLogin'), 'ältere Handys: keine Seite „Verbundene Netze“');
  assert.ok(C.supports(27, 'netLogin'));
  assert.equal(Math.max(...Object.values(C.REQUEST_LEVEL).filter((n) => n <= 27)), 27);
});

test('Stufe 28: Teil-Updates der Ereignisse „chats“ und „messages“ – keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 28);
  assert.equal(C.FEATURE_LEVEL.partialEvents, 28);
  assert.ok(!C.supports(27, 'partialEvents'));
  // Der Computer versteht beide Formen; das Handy schickt partial erst an Computer ab 28 (DesktopDiff.wanted).
  assert.equal(Math.max(...Object.values(C.REQUEST_LEVEL).filter((n) => n <= 28)), 27, 'keine neue Anfrage');
});

test('Stufe 30: Fotos, Videos und Dateien planen – „scheduleMedia“', () => {
  assert.ok(C.API_LEVEL >= 30);
  assert.equal(C.requiredLevel('scheduleMedia'), 30);
  assert.equal(C.FEATURE_LEVEL.scheduleMedia, 30);
  assert.ok(!C.supports(28, 'scheduleMedia'), 'ältere Handys: „Senden planen“ nur für Text');
  assert.ok(C.supports(30, 'scheduleMedia'));
  assert.equal(Math.max(...Object.values(C.REQUEST_LEVEL).filter((n) => n <= 30)), 30, 'scheduleMedia ist die neueste Anfrage bis 30');
  // Text planen gibt es seit jeher – ohne Stufe.
  assert.equal(C.requiredLevel('schedule'), 1);
});

test('Stufe 31: Kontaktanfrage aus einer Gruppe heraus – „contactRequest“', () => {
  assert.ok(C.API_LEVEL >= 31);
  assert.equal(C.requiredLevel('contactRequest'), 31);
  assert.equal(C.FEATURE_LEVEL.contactRequest, 31);
  assert.ok(!C.supports(30, 'contactRequest'), 'ältere Handys: Klick auf eine Erwähnung öffnet wie bisher die Info');
  assert.ok(C.supports(31, 'contactRequest'));
  // Die Info zum Mitglied (Rückfall) gibt es weiter ab Stufe 26.
  assert.ok(C.supports(30, 'memberInfo'));
  assert.ok(Object.values(C.REQUEST_LEVEL).includes(31));
});

test('Stufe 32: im laufenden Sprachanruf zu Video wechseln – „callVideoRequest“, „callVideoAnswer“', () => {
  assert.ok(C.API_LEVEL >= 32);
  assert.equal(C.requiredLevel('callVideoRequest'), 32);
  assert.equal(C.requiredLevel('callVideoAnswer'), 32);
  assert.equal(C.FEATURE_LEVEL.videoSwitch, 32);
  assert.ok(!C.supports(31, 'videoSwitch'), 'ältere Handys: kein Knopf');
  assert.ok(C.supports(32, 'videoSwitch'));
  // Die übrigen Anruf-Anfragen bleiben bei Stufe 3.
  assert.equal(C.requiredLevel('callCamera'), 3);
});

test('Stufe 33: aus „Gesehen von“ in den Chat – nur viewer an „storyChat“, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 33);
  assert.equal(C.FEATURE_LEVEL.viewerChat, 33);
  assert.ok(!C.supports(32, 'viewerChat'), 'ältere Handys: nur MeshUp-Kontakte über „startChat“');
  assert.ok(C.supports(33, 'viewerChat'));
  assert.equal(C.requiredLevel('storyChat'), 20);
  assert.ok(C.supports(2, 'startChat'));
});

test('Stufe 35: Sticker – anzeigen, senden, Favoriten, Pakete und am Computer erstellen', () => {
  assert.ok(C.API_LEVEL >= 35);
  for (const t of ['stickers', 'stickerMedia', 'stickerSend', 'stickerFav', 'stickerToPack', 'stickerCreate']) assert.equal(C.requiredLevel(t), 35, t);
  assert.equal(C.FEATURE_LEVEL.stickers, 35);
  assert.ok(!C.supports(34, 'stickers'), 'ältere Handys: Sticker wie bisher als Foto bzw. Datei');
  assert.ok(C.supports(35, 'stickers'));
  // Das Medium eines Stickers kommt über „media“ (mit sticker: true) – das gibt es seit Stufe 1.
  assert.equal(C.requiredLevel('media'), 1);
  assert.equal(C.requiredLevel('upload'), 2);
});

test('Stufe 29: Erwähnungen in Bildunterschriften – nur ein Feld an „sendMedia“, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 29);
  assert.equal(C.FEATURE_LEVEL.captionMentions, 29);
  assert.ok(!C.supports(28, 'captionMentions'), 'ältere Handys überlesen mentions an den Teilen – keine Vorschläge');
  assert.ok(C.supports(29, 'captionMentions'));
  assert.ok(C.supports(21, 'mentions'), 'im Eingabefeld weiter ab Stufe 21');
  assert.equal(C.requiredLevel('sendMedia'), 2);
  assert.ok(!Object.values(C.REQUEST_LEVEL).includes(29), 'keine neue Anfrage');
});

test('Stufe 48: „Einmal ansehen“ senden – nur ein Feld an „sendMedia“/„scheduleMedia“, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 48);
  assert.equal(C.FEATURE_LEVEL.viewOnceSend, 48);
  assert.ok(!C.supports(47, 'viewOnceSend'), 'ältere Handys überlesen viewOnce – kein Schalter');
  assert.ok(C.supports(48, 'viewOnceSend'));
  assert.equal(C.requiredLevel('sendMedia'), 2);
  assert.equal(C.requiredLevel('scheduleMedia'), 30);
  assert.ok(!Object.values(C.REQUEST_LEVEL).includes(48), 'keine neue Anfrage');
});

test('Stufe 56: Gruppenanrufe ein/aus – callsOff an „chats“, Schalter nur mit neuem Handy', () => {
  assert.ok(C.API_LEVEL >= 56);
  assert.equal(C.FEATURE_LEVEL.groupCalls, 56);
  assert.ok(!C.supports(55, 'groupCalls'), 'ältere Handys kennen settings {calls} nicht – kein Schalter');
  assert.ok(C.supports(56, 'groupCalls'));
});

test('Stufe 57: Suche in den Communitys – nicht beigetretene Gruppen, Nachrichten nur aus Community-Chats', () => {
  assert.ok(C.API_LEVEL >= 57);
  assert.equal(C.FEATURE_LEVEL.communitySearch, 57);
  assert.ok(!C.supports(56, 'communitySearch'), 'ältere Handys schicken kein groupNames');
  assert.ok(C.supports(57, 'communitySearch'));
});

test('Stufe 59: Moderatoren in MeshUp-Gruppen – ernennen, Mitglieder verwalten', () => {
  assert.ok(C.API_LEVEL >= 59);
  assert.equal(C.FEATURE_LEVEL.groupModerators, 59);
  assert.ok(!C.supports(58, 'groupModerators'), 'ältere Handys kennen „group“ moderator nicht');
  assert.ok(C.supports(59, 'groupModerators'));
});

test('Stufe 61: Schriftgröße eines Textstatus – nur ein Feld an „storyPost“, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 61);
  assert.equal(C.FEATURE_LEVEL.storyTextScale, 61);
  assert.ok(!C.supports(60, 'storyTextScale'), 'ältere Handys überlesen textScale – keine Größenwahl');
  assert.ok(C.supports(61, 'storyTextScale'));
  assert.equal(C.requiredLevel('storyPost'), 2);
  assert.ok(!Object.values(C.REQUEST_LEVEL).includes(61), 'keine neue Anfrage');
});

test('Stufe 68: Wetter, Musik und fertig gezeichnete Ebenen über einem Video im Status-Editor', () => {
  assert.ok(C.API_LEVEL >= 68);
  for (const t of ['storyTools', 'storyWeather', 'storyMusic']) assert.equal(C.requiredLevel(t), 68, t);
  for (const f of ['storyTools', 'storyOverlay']) {
    assert.ok(!C.supports(67, f), f);
    assert.ok(C.supports(68, f), f);
  }
  assert.equal(C.requiredLevel('storyPost'), 2, 'nur Felder kommen dazu – Fotos und Farbflächen gehen an jedes Handy');
});

test('Stufe 69: KI-Assistent und eigene Abwesenheit', () => {
  assert.ok(C.API_LEVEL >= 69);
  for (const t of ['assistant', 'assistantSet', 'assistantLists', 'assistantMode', 'transcribe', 'speak', 'away', 'awaySet']) assert.equal(C.requiredLevel(t), 69, t);
  for (const f of ['assistant', 'awayEdit']) {
    assert.ok(!C.supports(68, f), f);
    assert.ok(C.supports(69, f), f);
  }
});

test('Veraltet ist, was eine Funktion dieses Computers nicht kann', () => {
  assert.equal(C.NEEDED, 3);
  assert.ok(C.isOutdated(1));
  assert.ok(C.isOutdated(2));
  assert.ok(!C.isOutdated(3));
  assert.ok(!C.isOutdated(4));
  assert.ok(!C.isOutdated(null), 'unbekannt: kein Hinweis, bis es feststeht');
  assert.match(C.UPDATE_URL, /^https:\/\/git\.3dns\.eu\/.*nightly$/);
});

test('„Unbekannte Anfrage“ mit Code oder – bei älteren Apps – am Text erkannt', () => {
  assert.ok(C.isUnknownRequest('UNKNOWN_REQUEST', 'egal'));
  assert.ok(C.isUnknownRequest(undefined, 'Unbekannte Anfrage'));
  assert.ok(C.isUnknownRequest(null, 'Unknown request'));
  assert.ok(C.isUnknownRequest(undefined, ' unknown request '));
  assert.ok(!C.isUnknownRequest('CHAT_NOT_FOUND', 'Unbekannte Anfrage'), 'Code geht vor');
  assert.ok(!C.isUnknownRequest(undefined, 'Chat nicht gefunden'));
  assert.ok(!C.isUnknownRequest(undefined, undefined));
});
