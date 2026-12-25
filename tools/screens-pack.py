#!/usr/bin/env python3
"""
Bildschirmfotos für die Landingpage verpacken: unverkleinerte PNGs aus tools/screens-android.sh und
desktop/tools/screens.js → WebP in assets/screens/ der Landingpage (Repo meshup_landing) samt screens.json.

    tools/screens-pack.py <Ordner mit PNGs> [Zielordner, Standard: ../meshup-landing/assets/screens]

Dateinamen (Vertrag mit der Landingpage): <gerät>-<szene>-<theme>-<sprache>.webp mit gerät ∈ {android, desktop},
theme ∈ {dark, light}, sprache ∈ {de, en}. Android bleibt 1080 px breit, der Computer wird auf höchstens 2400 px
verkleinert; Qualität 85, bei Bedarf weniger bzw. kleiner, bis eine Datei unter 250 KB liegt. Braucht Pillow.
"""
import json
import re
import sys
from io import BytesIO
from pathlib import Path

from PIL import Image

LIMIT = 250 * 1024
NAME = re.compile(r'^(android|desktop)-([a-z]+)-(dark|light)-(de|en)\.png$')

# Alternativtexte je Szene (deutsch, englisch).
ALT = {
    ('android', 'chats'): (
        'MeshUp auf Android: Chatliste mit Einzel- und Gruppenchats, Profilbildern, ungelesenen Nachrichten und angehefteten Chats',
        'MeshUp on Android: chat list with direct and group chats, profile pictures, unread messages and pinned chats',
    ),
    ('android', 'chat'): (
        'MeshUp auf Android: Einzelchat mit Foto, Sprachnachricht mit Wellenform, Antwort mit Zitat, Reaktionen und Lesebestätigungen',
        'MeshUp on Android: one-to-one chat with a photo, a voice message with waveform, a quoted reply, reactions and read receipts',
    ),
    ('android', 'group'): (
        'MeshUp auf Android: Gruppenchat mit Umfrage, geteiltem Kontakt und Reaktionen',
        'MeshUp on Android: group chat with a poll, a shared contact card and reactions',
    ),
    ('android', 'status'): (
        'MeshUp auf Android: Status eines Kontakts mit Foto und Bildunterschrift',
        "MeshUp on Android: a contact's status update with photo and caption",
    ),
    ('android', 'call'): (
        'MeshUp auf Android: Ende-zu-Ende-verschlüsselter Videoanruf direkt von Gerät zu Gerät',
        'MeshUp on Android: end-to-end encrypted video call directly between devices',
    ),
    ('android', 'offline'): (
        'MeshUp auf Android: Nachrichteninfo zeigt den Zustellweg je Empfänger – über Bluetooth, WLAN oder über andere Geräte weitergereicht, ohne Server',
        'MeshUp on Android: message info shows how it reached each recipient – via Bluetooth, Wi-Fi or relayed by other devices, without any server',
    ),
    ('android', 'location'): (
        'MeshUp auf Android: Live-Standort eines Kontakts auf der OpenStreetMap-Karte',
        "MeshUp on Android: a contact's live location on an OpenStreetMap map",
    ),
    ('android', 'security'): (
        'MeshUp auf Android: Sicherheitsnummer zum Prüfen der Ende-zu-Ende-Verschlüsselung',
        'MeshUp on Android: safety number for verifying end-to-end encryption',
    ),
    ('android', 'devices'): (
        'MeshUp auf Android: verknüpfte Geräte – MeshUp am Computer ist direkt mit dem Handy verbunden',
        'MeshUp on Android: linked devices – MeshUp on the computer is connected directly to the phone',
    ),
    ('desktop', 'chat'): (
        'MeshUp am Computer: Chatliste und Gespräch mit Foto, Sprachnachricht und Antwort',
        'MeshUp on the computer: chat list and conversation with a photo, a voice message and a reply',
    ),
    ('desktop', 'group'): (
        'MeshUp am Computer: Gruppenchat mit Umfrage und Visitenkarte, daneben die Gruppeninfo mit den Mitgliedern',
        'MeshUp on the computer: group chat with a poll and a contact card, next to the group info with its members',
    ),
}
THEME = {'dark': (' (dunkles Design)', ' (dark theme)'), 'light': (' (helles Design)', ' (light theme)')}
OSM = 'Kartendaten © OpenStreetMap-Mitwirkende, ODbL (openstreetmap.org/copyright)'
SOURCES = {
    ('android', 'call'): ['Kamerabild: virtuelle Szene des Android-Emulators (Android SDK)'],
    ('android', 'location'): [OSM],
}
COMMON = 'Alle Personen, Chats und Bilder sind erfunden bzw. selbst gemalt (DemoData.kt, desktop/tools/screens-paint.js).'


def encode(img: Image.Image, device: str) -> tuple[bytes, Image.Image]:
    widths = [1080] if device == 'android' else [2400, 2160, 1920, 1600]
    for width in widths:
        scaled = img if img.width <= width else img.resize((width, round(img.height * width / img.width)), Image.LANCZOS)
        for quality in (85, 82, 78, 74, 70):
            out = BytesIO()
            scaled.save(out, 'WEBP', quality=quality, method=6)
            if out.tell() <= LIMIT:
                return out.getvalue(), scaled
    return out.getvalue(), scaled


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    src = Path(sys.argv[1])
    dst = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(__file__).resolve().parent.parent.parent / 'meshup-landing' / 'assets' / 'screens'
    dst.mkdir(parents=True, exist_ok=True)
    entries = []
    for png in sorted(src.glob('*.png')):
        m = NAME.match(png.name)
        if not m:
            continue
        device, scene, theme, lang = m.groups()
        img = Image.open(png).convert('RGB')
        data, scaled = encode(img, device)
        name = png.with_suffix('.webp').name
        (dst / name).write_bytes(data)
        alt_de, alt_en = ALT.get((device, scene), (scene, scene))
        entry = {
            'file': name,
            'gerät': device,
            'szene': scene,
            'theme': theme,
            'sprache': lang,
            'breite': scaled.width,
            'höhe': scaled.height,
            'alt_de': alt_de + THEME[theme][0],
            'alt_en': alt_en + THEME[theme][1],
        }
        entry['quellen'] = [COMMON] + SOURCES.get((device, scene), [])
        entries.append(entry)
        print(f'{name}: {scaled.width}×{scaled.height}, {len(data) // 1024} KB')
    (dst / 'screens.json').write_text(json.dumps(entries, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'{len(entries)} Dateien, screens.json in {dst}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
