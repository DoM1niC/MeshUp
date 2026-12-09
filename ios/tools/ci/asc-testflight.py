#!/usr/bin/env python3
"""Nach dem Hochladen zu App Store Connect: wartet, bis Apple den Build verarbeitet hat, trägt „Was testen?“ ein, gibt
ihn den TestFlight-Gruppen und reicht ihn für externe Gruppen (öffentlicher Link) zur Beta-Prüfung ein.

Umgebung:
  ASC_KEY_FILE, ASC_KEY_ID, ASC_ISSUER_ID   Team-Schlüssel (wie asc-check.py)
  BUNDLE_ID                                 eu.threedns.meshup.ios
  MARKETING, BUILD                          CFBundleShortVersionString und CFBundleVersion des hochgeladenen Builds
  GROUPS                                    optional: Namen der Gruppen, mit Komma getrennt (Vorgabe: alle der App)
  WHATS_NEW                                 optional: Text für „Was testen?“

Die erste Version eines neuen Versionszugs prüft Apple von Hand (meist innerhalb eines Tages), weitere Builds derselben
Version gehen in der Regel ohne Wartezeit an die externen Tester. Interne Tester bekommen den Build sofort.
"""
import importlib.util, json, os, sys, time, urllib.error, urllib.request

sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location("asc_check", os.path.join(os.path.dirname(__file__), "asc-check.py"))
asc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(asc)

API = "https://api.appstoreconnect.apple.com"
KEY, KID, ISS = os.environ["ASC_KEY_FILE"], os.environ["ASC_KEY_ID"].strip(), os.environ["ASC_ISSUER_ID"].strip()


def call(method, path, body=None):
    """(HTTP-Status, JSON oder {}); das Token gilt 10 Minuten und entsteht je Aufruf neu."""
    now = int(time.time())
    tok = asc.token(KEY, KID, {"iss": ISS, "iat": now, "exp": now + 600, "aud": "appstoreconnect-v1"})
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method,
                                 headers={"Authorization": f"Bearer {tok}", "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw = r.read()
            return r.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read())
        except Exception:
            return e.code, {}


def errors(b):
    return "; ".join(f"{e.get('code')}: {e.get('detail') or e.get('title')}" for e in b.get("errors", [])) or "?"


def wait_for_build(app_id, marketing, build):
    """Wartet, bis der Build in App Store Connect auftaucht und verarbeitet ist (bis 45 Minuten)."""
    q = (f"/v1/builds?filter[app]={app_id}&filter[version]={build}"
         f"&filter[preReleaseVersion.version]={marketing}&fields[builds]=processingState,version&limit=1")
    deadline, last = time.time() + 45 * 60, None
    while time.time() < deadline:
        st, b = call("GET", q)
        if st == 200 and b.get("data"):
            x = b["data"][0]
            state = x["attributes"]["processingState"]
            if state != last:
                print(f"Build {marketing} ({build}): {state}")
                last = state
            if state == "VALID":
                return x["id"]
            if state in ("FAILED", "INVALID"):
                print("FEHLER: Apple hat den Build verworfen (E-Mail an den Account-Inhaber nennt den Grund).", file=sys.stderr)
                return None
        elif st != 200:
            print(f"WARNUNG: Abfrage der Builds: HTTP {st} – {errors(b)}", file=sys.stderr)
        elif last is None:
            print("Warte, bis Apple den Build anzeigt …")
            last = "unbekannt"
        time.sleep(30)
    print("FEHLER: Nach 45 Minuten ist der Build nicht verarbeitet. In App Store Connect › TestFlight nachsehen.", file=sys.stderr)
    return None


def set_whats_new(build_id, locale, text):
    st, b = call("GET", f"/v1/builds/{build_id}/betaBuildLocalizations?limit=50")
    existing = next((x for x in b.get("data", []) if x["attributes"].get("locale") == locale), None)
    if existing:
        st, b = call("PATCH", f"/v1/betaBuildLocalizations/{existing['id']}",
                     {"data": {"type": "betaBuildLocalizations", "id": existing["id"], "attributes": {"whatsNew": text}}})
    else:
        st, b = call("POST", "/v1/betaBuildLocalizations",
                     {"data": {"type": "betaBuildLocalizations", "attributes": {"locale": locale, "whatsNew": text},
                               "relationships": {"build": {"data": {"type": "builds", "id": build_id}}}}})
    print("„Was testen?“ eingetragen" if st in (200, 201) else f"WARNUNG: „Was testen?“: HTTP {st} – {errors(b)}")


def main():
    bundle, marketing, build = os.environ["BUNDLE_ID"], os.environ["MARKETING"], os.environ["BUILD"]
    wanted = [g.strip() for g in os.environ.get("GROUPS", "").split(",") if g.strip()]
    whats_new = os.environ.get("WHATS_NEW", "").strip()[:4000]

    st, b = call("GET", f"/v1/apps?filter[bundleId]={bundle}&fields[apps]=name,primaryLocale")
    if st != 200 or not b.get("data"):
        print(f"FEHLER: keine App {bundle} in App Store Connect (HTTP {st}).", file=sys.stderr)
        return 1
    app = b["data"][0]
    app_id, locale = app["id"], app["attributes"].get("primaryLocale") or "de-DE"
    print(f"App: {app['attributes']['name']} ({bundle})")

    build_id = wait_for_build(app_id, marketing, build)
    if not build_id:
        return 1
    if whats_new:
        set_whats_new(build_id, locale, whats_new)

    st, b = call("GET", f"/v1/apps/{app_id}/betaGroups?limit=50"
                        "&fields[betaGroups]=name,isInternalGroup,hasAccessToAllBuilds,publicLinkEnabled,publicLink")
    groups = b.get("data", [])
    if wanted:
        missing = set(wanted) - {g["attributes"]["name"] for g in groups}
        if missing:
            print(f"WARNUNG: Gruppen nicht gefunden: {', '.join(sorted(missing))}")
        groups = [g for g in groups if g["attributes"]["name"] in wanted]
    ok, external = True, False
    for g in groups:
        a = g["attributes"]
        if a.get("isInternalGroup") and a.get("hasAccessToAllBuilds"):
            print(f"Gruppe {a['name']}: bekommt alle Builds von selbst")
            continue
        st, b = call("POST", f"/v1/betaGroups/{g['id']}/relationships/builds",
                     {"data": [{"type": "builds", "id": build_id}]})
        if st in (200, 204):
            print(f"Gruppe {a['name']}: Build hinzugefügt")
            external = external or not a.get("isInternalGroup")
        else:
            print(f"WARNUNG: Gruppe {a['name']}: HTTP {st} – {errors(b)}")
            ok = False

    if external:
        st, b = call("POST", "/v1/betaAppReviewSubmissions",
                     {"data": {"type": "betaAppReviewSubmissions",
                               "relationships": {"build": {"data": {"type": "builds", "id": build_id}}}}})
        if st in (200, 201):
            print("Zur Beta-Prüfung eingereicht (externe Tester bekommen den Build nach der Freigabe)")
        elif st == 409 or st == 422:
            # schon eingereicht oder diese Version ist bereits freigegeben
            print(f"Beta-Prüfung: {errors(b)}")
        else:
            print(f"WARNUNG: Beta-Prüfung: HTTP {st} – {errors(b)}")
            ok = False

    for g in groups:
        a = g["attributes"]
        if a.get("publicLinkEnabled") and a.get("publicLink"):
            print(f"Öffentlicher Link ({a['name']}): {a['publicLink']}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
