#!/usr/bin/env bash
# Release „nightly“ auf Gitea: anlegen, falls es fehlt, die eigenen Dateien ersetzen und den eigenen Abschnitt im
# Release-Text aktualisieren. Android-, Desktop- und Mac-Workflow (android.yml, desktop.yml, desktop-mac.yml) laufen
# getrennt und nutzen alle dieses Skript – keiner löscht das Release oder die Dateien der anderen. Läuft unter Linux und
# macOS (Mac-Runner): nur Werkzeuge, die es auf beiden gibt.
#
#   nightly-release.sh <abschnitt> <textdatei> <datei>…
#     abschnitt  android | desktop | macos (iPhone: eigenes Release in meshup_ios)
#     textdatei  Markdown für den eigenen Abschnitt im Release-Text
#     datei…     in dieser Reihenfolge hochladen (Update-Infos zuletzt: Clients sehen eine neue Version erst,
#                wenn die Datei dazu schon liegt); gleichnamige Dateien eines früheren Laufs werden ersetzt
#
# Umgebung: TOKEN (secrets.GITEA_TOKEN) oder GH_TOKEN (github.token), API (…/api/v1/repos/<owner>/<repo>),
# SHA (Commit, nur beim ersten Anlegen des Releases).
set -euo pipefail

SECTION=$1
TEXT_FILE=$2
shift 2

AUTH_TOKEN="${TOKEN:-${GH_TOKEN:-}}"
if [ -z "$AUTH_TOKEN" ]; then
  echo "Kein API-Token verfügbar (weder secrets.GITEA_TOKEN noch github.token)." >&2
  exit 1
fi
if ! command -v jq >/dev/null; then
  # macOS bringt jq ab 15 mit, sonst Homebrew; Linux über apt.
  if [ "$(uname)" = Darwin ]; then
    brew install jq
  else
    (sudo apt-get update -qq && sudo apt-get install -y -qq jq) \
      || (apt-get update -qq && apt-get install -y -qq jq)
  fi
fi
AUTH=(-H "Authorization: token $AUTH_TOKEN")
release() { curl -s "${AUTH[@]}" "$API/releases/tags/nightly"; }

# 1) Release suchen bzw. anlegen. Läuft der andere Workflow gleichzeitig, legt vielleicht er es an – danach so oder so
#    neu lesen.
REL=$(release)
REL_ID=$(jq -r '.id // empty' <<<"$REL")
if [ -z "$REL_ID" ]; then
  echo "Lege Release „nightly“ an"
  jq -n --arg target "${SHA:-main}" \
    '{tag_name:"nightly", name:"Nightly", body:"", target_commitish:$target, prerelease:true, draft:false}' \
    | curl -s -X POST "${AUTH[@]}" -H "Content-Type: application/json" -d @- "$API/releases" >/dev/null || true
  sleep 2
  REL=$(release)
  REL_ID=$(jq -r '.id // empty' <<<"$REL")
  if [ -z "$REL_ID" ]; then
    echo "FEHLER: Release „nightly“ ließ sich nicht anlegen." >&2
    exit 1
  fi
fi
echo "Nightly-Release #$REL_ID"

# 2) Eigene Dateien ersetzen.
for f in "$@"; do
  [ -s "$f" ] || { echo "FEHLER: $f fehlt." >&2; exit 1; }
  name=$(basename "$f")
  for old in $(jq -r --arg n "$name" '.assets[]? | select(.name == $n) | .id' <<<"$REL"); do
    curl -sSf -X DELETE "${AUTH[@]}" "$API/releases/$REL_ID/assets/$old" >/dev/null
  done
  curl -sSf -X POST "${AUTH[@]}" -F "attachment=@$f" "$API/releases/$REL_ID/assets?name=$name" >/dev/null
  echo "$name hochgeladen ($(wc -c <"$f" | tr -d ' ') Bytes)."
done

# 3) Release-Text: Kopf, dann die Abschnitte android, desktop und macos in fester Reihenfolge; nur der eigene wird ersetzt.
#    Frisch lesen – der andere Workflow hat seinen Abschnitt vielleicht gerade geschrieben.
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
release | jq -r '.body // ""' >"$TMP/old"
python3 - "$SECTION" "$TEXT_FILE" "$TMP/old" >"$TMP/new" <<'PY'
import re
import sys

section, text_file, old_file = sys.argv[1:4]
old = open(old_file, encoding='utf-8').read()
parts = {}
for name in ('android', 'desktop', 'macos'):
    m = re.search(r'<!-- %s -->\n(.*?)\n<!-- /%s -->' % (name, name), old, re.S)
    if m:
        parts[name] = m.group(1).strip()
parts[section] = open(text_file, encoding='utf-8').read().strip()
out = ['Automatische Nightly-Builds. Android-App, Computer (Linux, Windows) und Mac werden getrennt gebaut '
       '(eigene Workflows), jeder Abschnitt nennt seinen Commit. iPhone: '
       '[meshup_ios](https://git.3dns.eu/dom1nic/meshup_ios/releases/tag/nightly).']
for name in ('android', 'desktop', 'macos'):
    if name in parts:
        out.append('<!-- %s -->\n%s\n<!-- /%s -->' % (name, parts[name], name))
print('\n\n'.join(out))
PY
jq -n --rawfile body "$TMP/new" '{name: "Nightly", body: $body}' \
  | curl -sSf -X PATCH "${AUTH[@]}" -H "Content-Type: application/json" -d @- "$API/releases/$REL_ID" >/dev/null
echo "Release-Text aktualisiert ($SECTION)."
