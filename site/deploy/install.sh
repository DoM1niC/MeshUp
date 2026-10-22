#!/bin/sh
# Bereitstellung der Landingpage meshup.3xd.eu – zwei Schritte, beide idempotent:
#
#   ./site/deploy/install.sh messenger [--force]
#       Seite prüfen, nach messenger:/opt/meshup-site kopieren, Dienst meshup-site installieren bzw.
#       neu starten, Gesundheitsprüfung auf http://10.0.0.8:8095/.
#       Bricht ab, solange Impressum/Datenschutz Platzhalter enthalten (--force lädt trotzdem hoch).
#
#   ./site/deploy/install.sh router
#       Caddy-Snippet nach router:/etc/caddy/conf.d/services/messenger/meshup-site.caddy,
#       caddy validate, systemctl reload caddy, Prüfung auf https://meshup.3xd.eu/.
#
# SSH-Hostnamen wie in relay/deploy/install.sh (root-Zugang); abweichend per MESSENGER_HOST bzw.
# ROUTER_HOST. Braucht lokal node (Prüfungen); rsync wird genutzt, wenn beide Seiten es haben.
set -eu

TARGET="${1:-}"
FORCE=0
for arg in "$@"; do
	[ "$arg" = "--force" ] && FORCE=1
done

SITE_DIR=/opt/meshup-site
UNIT=meshup-site.service
ADDR=10.0.0.8
PORT=8095
SNIPPET=/etc/caddy/conf.d/services/messenger/meshup-site.caddy
PUBLIC=https://meshup.3xd.eu

cd "$(dirname "$0")/.."   # site/

say() { printf '\n==> %s\n' "$*"; }
ok() { printf '    ok: %s\n' "$*"; }
fail() {
	printf '\nFehler: %s\n' "$*" >&2
	exit 1
}

# Was nicht auf den Server gehört: oben in site/ Werkzeuge, Tests, Bereitstellung und README,
# überall Entwicklungs-Platzhalter und Editor-Reste.
TOP_EXCLUDES="deploy test tools README.md"
ANY_EXCLUDES=".dev .DS_Store *.placeholder.* *.swp *~"

case "$TARGET" in
messenger)
	HOST="${MESSENGER_HOST:-messenger}"

	say "Seite vorbereiten (Bildschirmfotos, Prüfsummen, JSON-LD)"
	node tools/build.mjs
	# MeshUp im Browser vorkomprimiert (.br/.gz neben den Dateien, nicht eingecheckt) – der Server liefert sie direkt,
	# statt nach jedem Neustart beim ersten Abruf selbst zu komprimieren.
	node tools/precompress.cjs web
	say "Seite prüfen"
	if [ "$FORCE" = 1 ]; then
		node tools/check.mjs || fail "Prüfung fehlgeschlagen"
	else
		node tools/check.mjs --no-todo || fail "Prüfung fehlgeschlagen – Platzhalter in Impressum/Datenschutz erst ausfüllen (oder bewusst --force)"
	fi
	node --test test/ >/dev/null 2>&1 || fail "Tests fehlgeschlagen (node --test site/test/)"
	ok "Tests bestanden"
	if command -v git >/dev/null 2>&1 && [ -n "$(git status --porcelain -- . 2>/dev/null)" ]; then
		printf '    Hinweis: site/ hat nicht eingecheckte Änderungen (z. B. von tools/build.mjs) – bitte committen.\n'
	fi

	say "Ziel prüfen: $HOST"
	ssh "$HOST" 'test -x /usr/bin/node' || fail "$HOST: /usr/bin/node fehlt"
	ok "Node $(ssh "$HOST" '/usr/bin/node --version')"

	say "Dateien nach $HOST:$SITE_DIR"
	set -f
	if command -v rsync >/dev/null 2>&1 && ssh "$HOST" 'command -v rsync' >/dev/null 2>&1; then
		RSYNC_EX=""
		for e in $TOP_EXCLUDES; do RSYNC_EX="$RSYNC_EX --exclude=/$e"; done
		for e in $ANY_EXCLUDES; do RSYNC_EX="$RSYNC_EX --exclude=$e"; done
		ssh "$HOST" "mkdir -p '$SITE_DIR'"
		# shellcheck disable=SC2086
		rsync -rlt --delete --chmod=D755,F644 $RSYNC_EX ./ "$HOST:$SITE_DIR/"
		ok "per rsync"
	else
		# Oberste Ebene ohne die ausgeschlossenen Einträge (auch ohne versteckte Dateien).
		ENTRIES=""
		set +f
		for f in *; do
			skip=0
			for e in $TOP_EXCLUDES; do [ "$f" = "$e" ] && skip=1; done
			[ "$skip" = 0 ] && ENTRIES="$ENTRIES $f"
		done
		set -f
		TAR_EX=""
		for e in $ANY_EXCLUDES; do TAR_EX="$TAR_EX --exclude=$e"; done
		# shellcheck disable=SC2086
		tar -cf - $TAR_EX $ENTRIES | ssh "$HOST" "set -e
			rm -rf '$SITE_DIR.neu'
			mkdir -p '$SITE_DIR.neu'
			tar -xf - -C '$SITE_DIR.neu' --no-same-owner
			chmod -R u=rwX,go=rX '$SITE_DIR.neu'
			rm -rf '$SITE_DIR.alt'
			if [ -d '$SITE_DIR' ]; then mv '$SITE_DIR' '$SITE_DIR.alt'; fi
			mv '$SITE_DIR.neu' '$SITE_DIR'
			rm -rf '$SITE_DIR.alt'"
		ok "per tar über ssh (rsync fehlt)"
	fi
	set +f

	say "Dienst $UNIT"
	# SupplementaryGroups=meshup-provision (Seite /bridge, provision-Socket des Gateways): Ohne die Gruppe startete der
	# Dienst nicht – also anlegen, falls das Gateway sie noch nicht angelegt hat (idempotent).
	ssh "$HOST" 'getent group meshup-provision >/dev/null || groupadd --system meshup-provision'
	scp -q deploy/meshup-site.service "$HOST:/etc/systemd/system/$UNIT"
	ssh "$HOST" "systemctl daemon-reload && systemctl enable '$UNIT' >/dev/null 2>&1 && systemctl restart '$UNIT'"
	ok "installiert und (neu) gestartet"

	say "Gesundheitsprüfung http://$ADDR:$PORT/"
	ssh "$HOST" "for i in 1 2 3 4 5 6 7 8 9 10; do
			/usr/bin/node -e \"require('http').get('http://$ADDR:$PORT/', r => { console.log('    HTTP ' + r.statusCode + ' ' + (r.headers['content-security-policy'] ? 'mit CSP' : 'OHNE CSP')); process.exit(r.statusCode === 200 ? 0 : 1); }).on('error', () => process.exit(2))\" && exit 0
			sleep 1
		done
		exit 1" || {
		ssh "$HOST" "systemctl --no-pager --lines=15 status '$UNIT'" || true
		fail "Dienst antwortet nicht auf $ADDR:$PORT"
	}
	ssh "$HOST" "systemctl --no-pager --lines=3 status '$UNIT'" || true
	printf '\nFertig. Router noch nicht eingerichtet? ./site/deploy/install.sh router\n'
	;;

router)
	HOST="${ROUTER_HOST:-router}"

	say "Caddy-Snippet nach $HOST:$SNIPPET"
	ssh "$HOST" "mkdir -p '$(dirname "$SNIPPET")'"
	scp -q deploy/meshup-site.caddy "$HOST:$SNIPPET"
	ok "kopiert"

	say "Caddy prüfen und neu laden"
	ssh "$HOST" 'caddy validate --config /etc/caddy/Caddyfile >/dev/null && systemctl reload caddy' || fail "caddy validate/reload fehlgeschlagen – Snippet prüfen"
	ok "neu geladen"

	say "Erreicht der Router den Dienst?"
	ssh "$HOST" "curl -fsS -o /dev/null -w '    HTTP %{http_code} von $ADDR:$PORT\n' http://$ADDR:$PORT/" || fail "Router erreicht $ADDR:$PORT nicht – erst ./site/deploy/install.sh messenger"

	say "Öffentlich prüfen: $PUBLIC/"
	sleep 1
	curl -fsS -o /dev/null -w '    HTTPS %{http_code}\n' "$PUBLIC/" || fail "$PUBLIC/ nicht erreichbar (DNS, Zertifikat, Weiterleitung?)"
	curl -sS -o /dev/null -w '    HTTP  %{http_code} → %{redirect_url}\n' "http://meshup.3xd.eu/" || true
	curl -fsSI "$PUBLIC/" | grep -i -E '^(strict-transport-security|content-security-policy|content-encoding):' | sed 's/^/    /' || true
	printf '\nFertig: %s/\n' "$PUBLIC"
	;;

*)
	sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'
	exit 2
	;;
esac
