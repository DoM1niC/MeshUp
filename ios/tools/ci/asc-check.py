#!/usr/bin/env python3
"""Prüft einen App-Store-Connect-API-Schlüssel direkt gegen Apple, ohne etwas Geheimes auszugeben.

    ASC_KEY_FILE=AuthKey_XXXX.p8 ASC_KEY_ID=XXXX ASC_ISSUER_ID=… tools/asc-check.py
    (oder ASC_KEY mit dem Inhalt der .p8 bzw. Base64 davon statt ASC_KEY_FILE)

Probiert den Schlüssel als Team-Schlüssel (iss = Issuer-ID) und als individuellen Schlüssel (sub = "user") und meldet
je den HTTP-Status mit Apples Fehlercode. Braucht nur python3 und openssl (signiert ES256 über `openssl dgst`).
"""
import base64, email.utils, json, os, re, subprocess, sys, tempfile, time, urllib.error, urllib.request


def b64url(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def der_to_raw(der):
    # ECDSA-Signatur: SEQUENCE { INTEGER r, INTEGER s } -> r||s mit je 32 Byte
    assert der[0] == 0x30
    i = 2 if der[1] < 0x80 else 2 + (der[1] & 0x7F)
    out = b""
    for _ in range(2):
        assert der[i] == 0x02
        n = der[i + 1]
        v = der[i + 2:i + 2 + n].lstrip(b"\x00")
        out += v.rjust(32, b"\x00")
        i += 2 + n
    return out


def key_file():
    path = os.environ.get("ASC_KEY_FILE")
    if path:
        return path
    raw = os.environ.get("ASC_KEY", "")
    if "BEGIN PRIVATE KEY" not in raw:
        raw = base64.b64decode(re.sub(r"\s", "", raw)).decode()
    f = tempfile.NamedTemporaryFile("w", suffix=".p8", delete=False)
    f.write(raw.replace("\r", "").strip() + "\n")
    f.close()
    return f.name


def token(key, kid, payload):
    head = b64url(json.dumps({"alg": "ES256", "kid": kid, "typ": "JWT"}).encode())
    body = b64url(json.dumps(payload).encode())
    signing = f"{head}.{body}".encode()
    der = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key], input=signing, capture_output=True, check=True).stdout
    return f"{head}.{body}.{b64url(der_to_raw(der))}"


def probe(tok, path="/v1/bundleIds?limit=1"):
    """(HTTP-Status, Text, Abweichung der eigenen Uhr von Apple in Sekunden oder None)."""
    req = urllib.request.Request("https://api.appstoreconnect.apple.com" + path, headers={"Authorization": f"Bearer {tok}"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, "OK", skew(r.headers)
    except urllib.error.HTTPError as e:
        try:
            err = json.loads(e.read()).get("errors", [{}])[0]
            return e.code, f"{err.get('code')}: {err.get('detail') or err.get('title')}", skew(e.headers)
        except Exception:
            return e.code, e.reason, skew(e.headers)


def skew(headers):
    try:
        return int(time.time() - email.utils.parsedate_to_datetime(headers["Date"]).timestamp())
    except Exception:
        return None


def main():
    raw_kid, raw_iss = os.environ.get("ASC_KEY_ID", ""), os.environ.get("ASC_ISSUER_ID", "")
    kid, iss = raw_kid.strip(), raw_iss.strip()
    for name, a, b in (("Key-ID", raw_kid, kid), ("Issuer-ID", raw_iss, iss)):
        if a != b:
            print(f"WARNUNG: {name} hat Leerraum am Anfang oder Ende -- xcodebuild bekommt ihn mit.")
    key = key_file()
    now = int(time.time())
    print(f"Key-ID: {len(kid)} Zeichen, Issuer-ID: {len(iss)} Zeichen, Uhrzeit (UTC): {time.strftime('%H:%M:%S', time.gmtime(now))}")
    ok = False
    for name, payload in (("Team-Schlüssel", {"iss": iss, "iat": now, "exp": now + 600, "aud": "appstoreconnect-v1"}),
                          ("Individueller Schlüssel", {"sub": "user", "iat": now, "exp": now + 600, "aud": "appstoreconnect-v1"})):
        tok = token(key, kid, payload)
        status, text, off = probe(tok)
        print(f"{name}: HTTP {status} – {text}")
        if off is not None and abs(off) > 60:
            print(f"WARNUNG: Die Uhr hier weicht {off} s von Apple ab -- Apple lehnt Tokens dann ab.")
        if status == 200:
            ok = True
            # Automatisches Signieren legt Bundle-IDs, Geräte und Zertifikate an -- das darf nur Admin
            # (die Benutzerliste sieht ebenfalls nur Admin)
            role, _, _ = probe(tok, "/v1/users?limit=1")
            print("Rolle: Admin" if role == 200 else f"WARNUNG: Rolle reicht nicht zum automatischen Signieren (HTTP {role}), Admin nötig.")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
