#!/bin/bash
# Schreibt den App-Store-Connect-Schlüssel aus $ASC_KEY nach $1 (für xcodebuild -authenticationKeyPath).
# Im Secret IOS_ASC_KEY darf der .p8-Inhalt als Text stehen (-----BEGIN PRIVATE KEY----- …) oder Base64 davon.
# Prüft den Schlüssel mit openssl und Key-/Issuer-ID auf ihre Form -- ohne etwas davon auszugeben.
set -euo pipefail
out="$1"
# Aus Gitea-Textfeldern kommen Zeilenenden oft als \r\n, und GNU-base64 (Linux) bricht nach 76 Zeichen um -- beides
# vorher entfernen, sonst dekodiert macOS-base64 einen kaputten Schlüssel ("Authentication failed … bearer token").
if printf '%s' "${ASC_KEY:-}" | grep -q "BEGIN PRIVATE KEY"; then
  printf '%s\n' "$ASC_KEY" | tr -d '\r' > "$out"
else
  printf '%s' "${ASC_KEY:-}" | tr -d ' \r\n\t' | base64 -D > "$out" 2>/dev/null || true
fi
if ! openssl pkey -in "$out" -noout 2>/dev/null; then
  echo "FEHLER: IOS_ASC_KEY ist kein lesbarer .p8-Schlüssel (weder der Text der Datei noch Base64 davon)." >&2
  rm -f "$out"
  exit 1
fi
if ! [[ "${ASC_KEY_ID:-}" =~ ^[A-Z0-9]{10}$ ]]; then
  echo "WARNUNG: IOS_ASC_KEY_ID hat nicht die Form einer Key-ID (10 Zeichen A-Z/0-9; Länge ${#ASC_KEY_ID})." >&2
fi
if ! [[ "${ASC_ISSUER_ID:-}" =~ ^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$ ]]; then
  echo "WARNUNG: IOS_ASC_ISSUER_ID hat nicht die Form einer Issuer-ID (UUID; Länge ${#ASC_ISSUER_ID})." >&2
fi
# Fingerabdruck des öffentlichen Schlüssels (nichts Geheimes) -- zum Vergleich mit der .p8 auf dem eigenen Rechner:
#   openssl pkey -in AuthKey_<KeyID>.p8 -pubout -outform DER | openssl dgst -sha256
fp=$(openssl pkey -in "$out" -pubout -outform DER 2>/dev/null | openssl dgst -sha256 | awk '{print $NF}' | cut -c1-16)
echo "App-Store-Connect-Schlüssel gelesen (öffentlicher Schlüssel ${fp})."
