#!/usr/bin/env python3
"""
Größenabschätzung zu docs/plan-sender-keys.md: Was kostet eine Nachricht an N Mitglieder heute und mit den Varianten
(Sender-Keys, Fan-out am Mesh-Node, Inhaltsschlüssel, Kombination)? Reine Rechnung, keine Messung – die Annahmen stehen
unten als Konstanten und im Plan (Abschnitt 1). Aufruf: python3 tools/sender-keys-estimate.py [--md]

Formeln aus dem Code:
  Umschlag      = 66 (Kopf) + 96 (Noise_X) + Inhalt mit 4-Byte-Länge auf 128 aufgefüllt      (mesh/protocol/Envelope.kt)
  Inventar      = 32 Byte je eigenem wartendem Umschlag, an jede neue Verbindung             (MeshEngine.kt onLinkUp, packInventory)
  Postfach      = Umschlag als Base64 in JSON (mbox-put), 60 Ablagen/min, 64 MB/Tag je Adresse (meshup_node/internal/mailbox)
  Tunnel        = 120 connect/min, höchstens 64 gleichzeitig                                 (meshup_node/internal/relay)

„Akku“ ist eine Untergrenze: Funk aktiv, solange hochgeladen wird bzw. die Grenzen des Nodes warten lassen (das Längere von
beiden) – ohne Weckrufe an Schlafende, ohne die Minute bis zur Postfach-Ablage und ohne Wiederholungen.
"""
import math
import sys

# ---- aus dem Code
HEADER = 66
NOISE = 96
PAD = 128
INV_ENTRY = 32
PUTS_PER_MIN = 60
CONNECTS_PER_MIN = 120
QUOTA_PER_DAY = 64 * 1024 * 1024
NODE_TOTAL = 200 * 1024 * 1024

# ---- Annahmen (Schätzung, auf A063 nachmessen – Etappe 0 im Plan)
DEVICES_PER_MEMBER = 1.2      # Mehrgeräte: je Gerät ein Umschlag
ONLINE_SHARE = 0.3            # Anteil der Empfänger-Geräte, die gerade am Node sind (Tunnel); Rest: Postfach
TUNNEL_OVERHEAD = 3000        # TCP zweimal, Noise_XX mit Hello, PRESENCE/ABOUT/DONE, Pings – je Tunnel
PUT_JSON = 150                # JSON um ein mbox-put
REF_JSON = 130                # je Empfänger in einer Sammel-Ablage: Kennung, Label, Token (Hex) – Variante Fan-out
X25519_MS = 0.25              # eine Skalarmultiplikation (BouncyCastle, Mittelklasse-Handy); 4 je Umschlag
CHACHA_MB_S = 150             # ChaCha20-Poly1305 + SHA-256 über den Chiffretext (Noise MixHash), zusammen
ED25519_SIGN_MS = 0.2
UPLINK_MBIT = 5               # Mobilfunk, effektiv
RADIO_W = 1.2                 # Funk aktiv
BATTERY_WH = 17.0             # ~4500 mAh

# Inhalte (kodiertes Payload.Message, Byte)
TEXT = 250
REACTION = 150
PHOTO = 250 * 1024
MEMBER_ENTRY = 90             # GroupMember im Gruppenstand (Schlüssel, Name, ein Node)

# Variante Sender-Keys: Kopf (Verteilungs-ID 16, Kette 4, Zähler 4, Typ 2) + AEAD-Tag 16 + Ed25519 64 + 32 Zufall für die ID-Regel
SK_OVERHEAD = 26 + 16 + 64 + 32
# Variante Inhaltsschlüssel: Verweis (Blob-ID 16, Schlüssel 32, SHA-256 32, Größe, Node) im kleinen Umschlag
REF_IN_ENVELOPE = 110


def padded(p):
    return math.ceil((4 + p) / PAD) * PAD


def envelope(p):
    return HEADER + NOISE + padded(p)


def group_envelope(p):
    return HEADER + SK_OVERHEAD + padded(p)


def b64(n):
    return math.ceil(n / 3) * 4


def mb(n):
    return n / 1024 / 1024


def battery(bytes_up, minutes_awake):
    seconds = max(bytes_up * 8 / (UPLINK_MBIT * 1e6), minutes_awake * 60)
    return seconds, RADIO_W * seconds / 3600 / BATTERY_WH * 100


def today(n, payload):
    e = round(n * DEVICES_PER_MEMBER)
    env = envelope(payload)
    online = round(e * ONLINE_SHARE)
    mailbox = e - online
    inventory = online * (e / 2) * INV_ENTRY  # jeder neue Tunnel sieht im Mittel die Hälfte der noch wartenden eigenen
    up = online * (env + TUNNEL_OVERHEAD) + inventory + mailbox * (b64(env) + PUT_JSON)
    cpu = e * 4 * X25519_MS + 2 * e * padded(payload) / (CHACHA_MB_S * 1e6) * 1000
    minutes = max(online / CONNECTS_PER_MIN, mailbox / PUTS_PER_MIN)
    return dict(envelopes=e, env=env, up=up, inventory=inventory, cpu_ms=cpu, minutes=minutes,
                db=e * env, node=mailbox * env, requests=online + mailbox)


def sender_keys_only(n, payload):
    """(a) ohne Fan-out: einmal verschlüsseln, aber jedes Gerät bekommt die Kopie weiter einzeln (Tunnel/Postfach)."""
    e = round(n * DEVICES_PER_MEMBER)
    env = group_envelope(payload)
    online = round(e * ONLINE_SHARE)
    mailbox = e - online
    inventory = online * INV_ENTRY  # ein gemeinsamer Umschlag statt e eigener
    up = online * (env + TUNNEL_OVERHEAD) + inventory + mailbox * (b64(env) + PUT_JSON)
    cpu = ED25519_SIGN_MS + padded(payload) / (CHACHA_MB_S * 1e6) * 1000
    minutes = max(online / CONNECTS_PER_MIN, mailbox / PUTS_PER_MIN)
    return dict(envelopes=1, env=env, up=up, inventory=inventory, cpu_ms=cpu, minutes=minutes,
                db=env, node=mailbox * env, requests=online + mailbox)


def fanout_bundled(n, payload):
    """(b) Fan-out am Node, ohne gemeinsamen Chiffretext: alle Umschläge in einer Sammel-Ablage (spart Anfragen, nicht Bytes)."""
    e = round(n * DEVICES_PER_MEMBER)
    env = envelope(payload)
    up = e * (b64(env) + REF_JSON)
    cpu = e * 4 * X25519_MS + 2 * e * padded(payload) / (CHACHA_MB_S * 1e6) * 1000
    return dict(envelopes=e, env=env, up=up, inventory=0, cpu_ms=cpu, minutes=0.1,
                db=e * env, node=e * env, requests=1)


def content_key_fanout(n, payload, meta=TEXT):
    """(e)+(b): Inhalt einmal verschlüsselt als Blob am Node, je Gerät ein kleiner Umschlag mit Schlüssel und Verweis."""
    e = round(n * DEVICES_PER_MEMBER)
    blob = payload - meta + 16 if payload > meta else 0
    small = envelope(meta + (REF_IN_ENVELOPE if blob else 0))
    up = e * (b64(small) + REF_JSON) + b64(blob)
    cpu = e * 4 * X25519_MS + (2 * e * padded(meta) + blob) / (CHACHA_MB_S * 1e6) * 1000
    return dict(envelopes=e, env=small, up=up, inventory=0, cpu_ms=cpu, minutes=0.1,
                db=e * small + blob, node=e * small + blob, requests=1)


def sender_keys_fanout(n, payload):
    """(c) Sender-Keys + Fan-out: ein Gruppen-Chiffretext, je Gerät nur der Verweis aufs Postfach."""
    e = round(n * DEVICES_PER_MEMBER)
    env = group_envelope(payload)
    up = b64(env) + e * REF_JSON
    cpu = ED25519_SIGN_MS + padded(payload) / (CHACHA_MB_S * 1e6) * 1000
    return dict(envelopes=1, env=env, up=up, inventory=0, cpu_ms=cpu, minutes=0.1,
                db=env, node=env + e * 48, requests=1)


# ---- So wie umgesetzt (Etappe 1, Nebenbefunde): mesh/FanOut.kt, mesh/SharedContent.kt, meshup_node/internal/mailbox mbox-fan
# Kleiner Umschlag: Payload.Shared (Blob-ID 16, Schlüssel 32, Größe, ID 16 und Quittungsgeheimnis 32 des gewöhnlichen Umschlags,
# CBOR) ≈ 130 B Inhalt. Der Blob ist der ganze Inhalt (auch Text) + 16 B Tag. Der gewöhnliche Umschlag bleibt im Postausgang.
SHARED_POINTER = 130
FAN_ITEM_JSON = 130           # je Eintrag in mbox-fan: Kennung, Label, Token (Hex), wake


def implemented(n, payload):
    """Umgesetzt: Sammel-Ablage sofort für alle nicht verbundenen Geräte mit Hinweis „shared“ (Annahme: alle). Wer am Node ist,
    hört „neu“ und holt ab; Tunnel zu ihnen entstehen trotzdem (wartende Umschläge), tragen aber 10 min nichts davon. Das Inventar
    über den Node enthält nur noch Umschläge an Pseudonyme (hier keine)."""
    e = round(n * DEVICES_PER_MEMBER)
    online = round(e * ONLINE_SHARE)
    small = envelope(SHARED_POINTER)
    blob = payload + 16
    up = b64(blob) + e * (b64(small) + FAN_ITEM_JSON) + online * TUNNEL_OVERHEAD
    # Versiegelt wird wie bisher je Gerät (Postausgang), dazu je Gerät der kleine Umschlag und einmal der Blob.
    cpu = e * 8 * X25519_MS + (2 * e * padded(payload) + blob) / (CHACHA_MB_S * 1e6) * 1000
    return dict(envelopes=e, env=small, up=up, inventory=0, cpu_ms=cpu, minutes=online / CONNECTS_PER_MIN,
                db=e * envelope(payload), node=e * small + blob, requests=1 + online)


VARIANTS = [
    ("heute", today),
    ("(a) Sender-Keys allein", sender_keys_only),
    ("(b) Fan-out, Umschläge gebündelt", fanout_bundled),
    ("(e)+(b) Inhaltsschlüssel + Fan-out", content_key_fanout),
    ("(c) Sender-Keys + Fan-out", sender_keys_fanout),
    ("umgesetzt (Etappe 1)", implemented),
]

ADMINS = 2


def reaction_line(n, md):
    """Etappe 2: Reaktion eines Mitglieds nur an die Admins; der Verfasser verteilt je Entprell-Fenster einen Stand an alle."""
    before = today(n, REACTION)
    admins = round(ADMINS * DEVICES_PER_MEMBER + 0.5)
    member_up = admins * (envelope(REACTION) + TUNNEL_OVERHEAD)
    tally = implemented(n, 40 + 12 * 3)  # Stand: Kopf + drei Emoji mit Zählern
    print(f"\nReaktion eines Mitglieds an {n} (Etappe 2): heute {before['requests']} Zustellungen / {fmt_bytes(before['up'])} Upload beim "
          f"Mitglied; jetzt {admins} Umschläge an die Admins / {fmt_bytes(member_up)}. Der Verfasser verteilt je Fenster (20 s, dann "
          f"höchstens minütlich) einen Stand: {fmt_bytes(tally['up'])} in einer Sammel-Ablage – für beliebig viele Reaktionen darin.")


def fmt_bytes(n):
    if n >= 1024 * 1024:
        return f"{mb(n):.1f} MB"
    if n >= 1024:
        return f"{n / 1024:.0f} KB"
    return f"{n:.0f} B"


def table(title, n, payload, md):
    rows = []
    for name, fn in VARIANTS:
        r = fn(n, payload)
        seconds, pct = battery(r["up"], r["minutes"])
        rows.append((name, r["envelopes"], fmt_bytes(r["env"]), fmt_bytes(r["up"]), f"{r['cpu_ms']:.0f} ms",
                     r["requests"], f"{r['minutes']:.1f}", fmt_bytes(r["db"]), fmt_bytes(r["node"]), f"{pct:.2f} %"))
    head = ("Variante", "versiegelt", "je Stück", "Upload", "CPU Krypto", "Anfragen", "min (Limits)", "Postausgang", "am Node", "Akku")
    if md:
        print(f"\n**{title}**\n")
        print("| " + " | ".join(head) + " |")
        print("|" + "---|" * len(head))
        for r in rows:
            print("| " + " | ".join(str(x) for x in r) + " |")
    else:
        print(f"\n{title}")
        print("  " + " | ".join(head))
        for r in rows:
            print("  " + " | ".join(str(x) for x in r))


def fill_community(n_final, md):
    """Community von 1 auf n_final Mitglieder füllen: je Beitritt der volle Gruppenstand an alle (broadcastGroup)."""
    total_today = 0
    total_fan = 0
    for k in range(1, n_final):
        state = 600 + MEMBER_ENTRY * (k + 1)
        total_today += today(k, state)["up"]
        # Stand einmal verschlüsselt als Blob, je Gerät ein kleiner Umschlag mit Schlüssel und Verweis, eine Sammel-Ablage.
        total_fan += b64(state + 16) + round(k * DEVICES_PER_MEMBER) * (b64(envelope(REF_IN_ENVELOPE)) + REF_JSON)
    line = (f"Community auf {n_final} füllen (je Beitritt voller Stand an alle): heute ≈ {fmt_bytes(total_today)} Upload beim Admin, "
            f"mit Stand einmal verschlüsselt + Fan-out ≈ {fmt_bytes(total_fan)}")
    print("\n" + line)


def main():
    md = "--md" in sys.argv
    for n in (64, 255, 1000):
        table(f"Text an {n} Mitglieder ({TEXT} B)", n, TEXT, md)
    table(f"Foto an 255 Mitglieder ({PHOTO // 1024} KB)", 255, PHOTO, md)
    table(f"Reaktion eines Mitglieds an 255 ({REACTION} B)", 255, REACTION, md)
    state = 600 + MEMBER_ENTRY * 256
    table(f"Gruppenstand (256 Mitglieder, {fmt_bytes(state)}) nach einem Beitritt an 255", 255, state, md)
    fill_community(256, md)
    reaction_line(255, md)
    photo = today(255, PHOTO)
    print(f"\nFoto an 255 heute: {fmt_bytes(photo['node'])} im Postfach – Kontingent je Adresse und Tag {fmt_bytes(QUOTA_PER_DAY)}, "
          f"Postfach-Speicher des Nodes insgesamt {fmt_bytes(NODE_TOTAL)}")


if __name__ == "__main__":
    main()
