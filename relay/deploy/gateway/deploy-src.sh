#!/bin/bash
# Gateway-Code (relay/src) auf den Server bringen – nur geänderte und neue Dateien, mit Sicherung und Prüfung.
#
#   relay/deploy/gateway/deploy-src.sh <host> [--dry-run]   z. B. host = messenger
#
# Ablauf (README, „Gateway-Code aktualisieren“):
#  1. lokal: relay/src ohne ungesicherte Änderungen (die Sicherung trägt den Commit im Namen);
#  2. sha256 aller Dateien unter relay/src und /opt/meshup-gateway/src vergleichen – Sicherungsdateien (*.bak*, *.vor-*)
#     zählen nicht; geändert, neu und „nur auf dem Server“ (bleibt liegen) anzeigen; node --check lokal;
#  3. die geänderten und neuen Dateien in einen Ordner auf dem Server laden und dort mit node --check prüfen (Node des
#     Servers);
#  4. /opt/meshup-gateway/src als /root/meshup-gateway.vor-<commit>-<zeit>.tar.gz sichern;
#  5. die Dateien einspielen – mit Eigentümer und Rechten der vorhandenen (auf messenger matrix:matrix 644; neue Dateien
#     wie src/index.js), je Datei atomar umbenannt;
#  6. meshup-gateway neu starten, Status prüfen, Fehlerzeilen im Journal zeigen und warten, bis so viele Bridge-Links
#     „verbunden“ melden, wie die wirksame Startzeile mit --bridge-socket nennt (sonst MESHUP_GATEWAY_BRIDGE_SOCKET in
#     /etc/meshup-gateway.env); gezählt werden nur die eigenen Links, nicht die der Mandanten („Mandant …: Bridge-Link …“).
#  7. ist alles in Ordnung, ältere Sicherungen aus Schritt 4 löschen – nur die neue bleibt.
# --dry-run: nur lesen und anzeigen (Schritte 1–2 und der Plan), nichts hochladen, nichts ändern.
#
# Anpassbar über die Umgebung: MESHUP_SSH (Standard ssh), MESHUP_GATEWAY_BASE (/opt/meshup-gateway),
# MESHUP_GATEWAY_UNIT (meshup-gateway), MESHUP_BACKUP_DIR (/root), MESHUP_WAIT (Sekunden für die Links, 60).
set -euo pipefail

usage() {
	echo "Aufruf: $0 <host> [--dry-run]" >&2
	exit 2
}

HOST=""
DRY=0
for a in "$@"; do
	case $a in
	--dry-run | -n) DRY=1 ;;
	-h | --help) sed -n '2,22p' "$0"; exit 0 ;;
	-*) usage ;;
	*) [ -z "$HOST" ] || usage; HOST=$a ;;
	esac
done
[ -n "$HOST" ] || usage

SSH=${MESHUP_SSH:-ssh}
BASE=${MESHUP_GATEWAY_BASE:-/opt/meshup-gateway}
UNIT=${MESHUP_GATEWAY_UNIT:-meshup-gateway}
BACKUP_DIR=${MESHUP_BACKUP_DIR:-/root}
WAIT=${MESHUP_WAIT:-60}

say() { printf '%s\n' "$*"; }
die() { printf 'Fehler: %s\n' "$*" >&2; exit 1; }
# r BEFEHL: auf dem Server ausführen (eine Zeichenkette für die entfernte Shell).
r() { $SSH -o BatchMode=yes "$HOST" "$1"; }
q() { printf '%q' "$1"; }

cd "$(dirname "$0")/../.."
[ -f src/index.js ] || die "relay/src nicht gefunden"

# 1. Lokaler Stand
commit=$(git rev-parse --short HEAD)
if ! git diff --quiet HEAD -- src || [ -n "$(git ls-files --others --exclude-standard -- src)" ]; then
	die "relay/src hat ungesicherte Änderungen – erst committen (die Sicherung heißt nach dem Commit)"
fi
say "Lokal: relay/src @ $commit"

# 2. Prüfsummen vergleichen
sums_cmd="find . -type f ! -name '*.bak*' ! -name '*.vor-*' ! -name '.*.neu' -print0 | sort -z | xargs -0 -r sha256sum"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
(cd src && eval "$sums_cmd") >"$tmp/lokal"
r "cd $(q "$BASE/src") && $sums_cmd" >"$tmp/server" || die "Prüfsummen auf $HOST nicht lesbar ($BASE/src)"

changed=() added=() only_server=()
while read -r kind path; do
	case $kind in
	G) changed+=("$path") ;;
	N) added+=("$path") ;;
	S) only_server+=("$path") ;;
	esac
done < <(awk '
	FNR == NR { sub(/^\.\//, "", $2); server[$2] = $1; next }
	{ sub(/^\.\//, "", $2); seen[$2] = 1
	  if (!($2 in server)) print "N", $2
	  else if (server[$2] != $1) print "G", $2 }
	END { for (p in server) if (!(p in seen)) print "S", p }
' "$tmp/server" "$tmp/lokal" | sort -k2)

for p in "${changed[@]+"${changed[@]}"}"; do say "  geändert:  $p"; done
for p in "${added[@]+"${added[@]}"}"; do say "  neu:       $p"; done
for p in "${only_server[@]+"${only_server[@]}"}"; do say "  nur auf dem Server (bleibt): $p"; done
files=("${changed[@]+"${changed[@]}"}" "${added[@]+"${added[@]}"}")
if [ ${#files[@]} -eq 0 ]; then
	say "Nichts zu tun: $BASE/src auf $HOST entspricht relay/src ($commit)."
	exit 0
fi
for p in "${files[@]}"; do
	case $p in *.js) node --check "src/$p" || die "node --check (lokal): src/$p" ;; esac
done
stamp=$(date +%Y%m%d-%H%M%S)
backup="$BACKUP_DIR/meshup-gateway.vor-$commit-$stamp.tar.gz"
say "${#changed[@]} geändert, ${#added[@]} neu → $HOST:$BASE/src"

if [ "$DRY" -eq 1 ]; then
	say "[Probelauf] würde hochladen und prüfen: node --check für die .js-Dateien darunter"
	say "[Probelauf] würde sichern: tar -C $BASE -czf $backup src"
	say "[Probelauf] würde einspielen (Eigentümer/Rechte der vorhandenen Datei, neue wie src/index.js):"
	for p in "${files[@]}"; do say "             $BASE/src/$p"; done
	say "[Probelauf] würde neu starten: systemctl restart $UNIT, dann Status, Journal und Bridge-Links prüfen"
	exit 0
fi

# 3. Hochladen in einen Ordner auf dem Server und dort prüfen
stage=$(r "mktemp -d $(q "$BACKUP_DIR/meshup-gateway-src.XXXXXX")")
[ -n "$stage" ] || die "kein Ordner auf $HOST"
tar -C src -czf - -- "${files[@]}" | r "tar -C $(q "$stage") -xzf -"
js=()
for p in "${files[@]}"; do
	case $p in *.js) js+=("$(q "$stage/$p")") ;; esac
done
if [ ${#js[@]} -gt 0 ]; then
	if ! r "for f in ${js[*]}; do node --check \"\$f\" || exit 1; done"; then
		r "rm -rf -- $(q "$stage")" || true
		die "node --check auf $HOST gescheitert – nichts eingespielt (Dateien lagen in $stage)"
	fi
fi
say "Hochgeladen und geprüft (node --check): ${#files[@]} Datei(en)"

# 4. Sicherung
r "tar -C $(q "$BASE") -czf $(q "$backup") src && chmod 600 $(q "$backup")"
say "Gesichert: $HOST:$backup"

# 5. Einspielen – je Datei mit Eigentümer und Rechten der vorhandenen (neue: wie src/index.js)
list=""
for p in "${files[@]}"; do list+=" $(q "$p")"; done
r "set -e
src=$(q "$BASE/src"); stage=$(q "$stage")
for p in$list; do
	dst=\"\$src/\$p\"; dir=\$(dirname \"\$dst\")
	if [ -e \"\$dst\" ]; then ref=\$dst
	else
		ref=\"\$src/index.js\"
		if [ ! -d \"\$dir\" ]; then install -d -o \"\$(stat -c %U \"\$src\")\" -g \"\$(stat -c %G \"\$src\")\" -m 755 \"\$dir\"; fi
	fi
	tmpf=\"\$dir/.\$(basename \"\$p\").neu\"
	install -o \"\$(stat -c %U \"\$ref\")\" -g \"\$(stat -c %G \"\$ref\")\" -m \"\$(stat -c %a \"\$ref\")\" \"\$stage/\$p\" \"\$tmpf\"
	mv -f \"\$tmpf\" \"\$dst\"
	echo \"  eingespielt: \$p (\$(stat -c '%U:%G %a' \"\$dst\"))\"
done
rm -rf -- \"\$stage\""

# 6. Neustart und Prüfung
since=$(r "date +%s")
r "systemctl restart $(q "$UNIT")"
say "$UNIT neu gestartet – warte auf die Bridge-Links (bis ${WAIT}s)"
# Erwartete Bridge-Links: aus der wirksamen Startzeile (--bridge-socket a,b=…,…; auf messenger steht sie in einem
# Drop-in, nicht in der env-Datei), sonst MESHUP_GATEWAY_BRIDGE_SOCKET aus /etc/meshup-gateway.env, sonst 1.
want=$(r "systemctl show -p ExecStart --value $(q "$UNIT") | grep -o -- '--bridge-socket [^ ;]*' | tail -n 1 | cut -d' ' -f2" || true)
if [ -z "$want" ]; then
	want=$(r "sed -n 's/^MESHUP_GATEWAY_BRIDGE_SOCKET=//p' /etc/meshup-gateway.env 2>/dev/null | tail -n 1" || true)
fi
want=${want//\"/}
if [ -n "$want" ]; then
	want=$(awk -F, '{ print NF }' <<<"$want")
else
	want=1
fi
links=""
for ((i = 0; i < WAIT; i += 2)); do
	links=$(r "journalctl -u $(q "$UNIT") --since @$since -o cat --no-pager -q | grep -E '^Bridge-Link.* verbunden: ' | sed 's/ verbunden: .*//' | sort -u" || true)
	if [ "$(grep -c . <<<"$links")" -ge "$want" ]; then
		break
	fi
	sleep 2
done
fail=0
state=$(r "systemctl is-active $(q "$UNIT")" || true)
if [ "$state" = active ]; then
	say "Status: $UNIT active"
else
	say "Status: $UNIT $state"
	fail=1
fi
r "journalctl -u $(q "$UNIT") --since @$since -o cat --no-pager -q | grep -E 'Bridge-Link.* verbunden: '" || true
got=$(grep -c . <<<"$links" || true)
if [ "$got" -ge "$want" ]; then
	say "Bridge-Links verbunden: $got von $want"
else
	say "Bridge-Links verbunden: nur $got von $want nach ${WAIT}s"
	fail=1
fi
errors=$(r "journalctl -u $(q "$UNIT") --since @$since -p err -o cat --no-pager -q" || true)
if [ -n "$errors" ]; then
	say "Fehlerzeilen im Journal seit dem Neustart:"
	printf '%s\n' "$errors" | sed 's/^/  /'
	fail=1
fi
if [ "$fail" -ne 0 ]; then
	say "PRÜFEN: Zurück mit  ssh $HOST 'tar -C $BASE -xzf $backup && systemctl restart $UNIT'"
	exit 1
fi
# Alles in Ordnung: ältere Sicherungen dieses Skripts löschen, nur die eben angelegte bleibt.
r "cd $(q "$BACKUP_DIR") && for f in meshup-gateway.vor-*.tar.gz; do
	[ -f \"\$f\" ] && [ \"\$f\" != $(q "${backup##*/}") ] || continue
	printf '%s\n' \"\$f\" | grep -qE '^meshup-gateway\.vor-[0-9a-f]{7,40}-[0-9]{8}-[0-9]{6}\.tar\.gz\$' || continue
	rm -f -- \"\$f\" && echo \"alte Sicherung gelöscht: \$f\"
done" || say "Alte Sicherungen nicht aufgeräumt"
say "Fertig: $HOST:$BASE/src auf $commit (Sicherung $backup)."
