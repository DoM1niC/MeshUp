package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.NetLoginFieldSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Cookie-Login über eine Bridge (Bridge-Link 1.11, cookielogin.v1; wie LoginCookiesParams von bridgev2) – die Regeln ohne
 * Android, damit sie sich testen lassen. Netzneutral: Welche Werte gebraucht werden und woher sie kommen, sagt die Bridge
 * je Feld ([NetLoginField.sources]); Snapchat ist nur ein Beispiel.
 *
 * Die WebView (ui.networks.NetCookieLogin) lädt die Anmeldeseite in einer frischen Sitzung, sammelt Cookies (über den
 * CookieManager, auch HttpOnly), Werte aus dem localStorage, Kopfzeilen und Felder von Anfragen und das Ergebnis von
 * extractJs; [collect] macht daraus die Werte je Feld-ID, [complete] sagt, ob sie für das Absenden reichen. Wer die
 * Cookies lieber am Computer aus dem Browser kopiert, fügt sie von Hand ein ([parsePasted], [fromManual]).
 */
object CookieLogin {
    const val COOKIE = "cookie"
    const val LOCAL_STORAGE = "local_storage"
    const val REQUEST_HEADER = "request_header"
    const val REQUEST_BODY = "request_body"
    const val SPECIAL = "special"

    /** Was die Seite bisher hergibt; je Quelle eine Abfrage (null = nicht gefunden). */
    interface Lookup {
        /** Cookie [name] für die Domain [domain] (null = die der Anmeldeseite bzw. der gerade geladenen Seite). */
        fun cookie(name: String, domain: String?): String?

        fun localStorage(name: String): String?

        /** Kopfzeile [name] einer Anfrage an eine Adresse, die [urlRegex] trifft (null = jede). */
        fun header(name: String, urlRegex: String?): String?

        /** Feld [name] im Inhalt einer Anfrage an eine Adresse, die [urlRegex] trifft (null = jede). */
        fun body(name: String, urlRegex: String?): String?
    }

    /**
     * Werte je Feld-ID: zuerst das Ergebnis von extractJs ([extracted]), sonst die erste Quelle des Felds, die einen
     * gültigen Wert liefert (Muster des Felds). Unbekannte Quellen (auch „special“) überspringt die App.
     */
    fun collect(fields: List<NetLoginField>, extracted: Map<String, String>, lookup: Lookup): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (f in fields) {
            val fromJs = extracted[f.id]?.takeIf { it.isNotBlank() && valid(f, it) }
            val value = fromJs ?: f.sources.firstNotNullOfOrNull { s -> valueOf(s, lookup)?.takeIf { it.isNotBlank() && valid(f, it) } }
            if (value != null) out[f.id] = value
        }
        return out
    }

    private fun valueOf(s: NetLoginFieldSource, lookup: Lookup): String? = when (s.type) {
        COOKIE -> lookup.cookie(s.name, s.cookieDomain?.takeIf { it.isNotBlank() })
        LOCAL_STORAGE -> lookup.localStorage(s.name)
        REQUEST_HEADER -> lookup.header(s.name, s.requestUrlRegex?.takeIf { it.isNotBlank() })
        REQUEST_BODY -> lookup.body(s.name, s.requestUrlRegex?.takeIf { it.isNotBlank() })
        else -> null
    }

    /** Muster des Felds (Regex der Bridge); ein unlesbares Muster prüft nichts. */
    fun valid(f: NetLoginField, value: String): Boolean {
        val pattern = f.pattern?.takeIf { it.isNotBlank() } ?: return true
        return runCatching { Regex(pattern).matches(value) }.getOrDefault(true)
    }

    /** Pflichtfelder ohne gültigen Wert. */
    fun missing(fields: List<NetLoginField>, values: Map<String, String>): List<NetLoginField> =
        fields.filter { f -> f.required && values[f.id].let { it.isNullOrBlank() || !valid(f, it) } }

    /**
     * Reicht es zum Absenden? Alle Pflichtfelder da – und gibt es keine, wenigstens ein Wert (sonst schickte die App
     * nichts, und die Bridge lehnte ab).
     */
    fun complete(fields: List<NetLoginField>, values: Map<String, String>): Boolean =
        missing(fields, values).isEmpty() && (fields.any { it.required } || fields.any { !values[it.id].isNullOrBlank() })

    /**
     * Ist die Seite dort, wo die Bridge die Anmeldung als fertig ansieht ([pattern] = waitForUrl, Regex, irgendwo in der
     * Adresse wie RegExp.test)? Ohne Muster ja; ein unlesbares Muster trifft nie – dann geht es nur mit „Übernehmen“.
     */
    fun urlMatches(pattern: String?, url: String?): Boolean {
        if (pattern.isNullOrBlank()) return true
        if (url.isNullOrBlank()) return false
        return runCatching { Regex(pattern).containsMatchIn(url) }.getOrDefault(false)
    }

    /** Von selbst absenden: Werte vollständig und die Seite am Ziel (siehe LoginCookiesParams.WaitForURLPattern). */
    fun autoSubmit(fields: List<NetLoginField>, values: Map<String, String>, waitForUrl: String?, url: String?): Boolean =
        complete(fields, values) && urlMatches(waitForUrl, url)

    /**
     * Adressen, unter denen CookieManager.getCookie die Cookies einer Domain liefert (auch HttpOnly): „.snapchat.com“ bzw.
     * „accounts.snapchat.com“ → „https://snapchat.com/“ bzw. „https://accounts.snapchat.com/“ – immer https und Pfad „/“,
     * so kommen auch __Host-Cookies. Danach die gerade geladene Seite bzw. die Anmeldeseite ([fallback]), wenn sie zu der
     * Domain gehören (für Cookies mit engerem Pfad); ohne Domain nur diese. Andere Schemata als http(s) nie.
     */
    fun cookieUrls(domain: String?, fallback: List<String?>): List<String> {
        val pages = fallback.filterNotNull().filter { it.startsWith("https://") || it.startsWith("http://") }
        val host = domain?.trim()?.trimStart('.')?.lowercase()?.takeIf { it.isNotEmpty() && it.none { c -> c == '/' || c.isWhitespace() } }
        if (host == null) return if (domain.isNullOrBlank()) pages.distinct() else emptyList()
        val same = pages.filter { page ->
            val h = hostOf(page) ?: return@filter false
            h == host || h.endsWith(".$host")
        }
        return (listOf("https://$host/") + same).distinct()
    }

    private fun hostOf(url: String): String? =
        url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':').lowercase().takeIf { it.isNotEmpty() }

    /** Cookie-Kopfzeile bzw. Ergebnis von CookieManager.getCookie („a=1; b=2“) → Name → Wert (Wert ab dem ersten „=“). */
    fun parseCookieHeader(text: String?): Map<String, String> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in text.trim().removePrefix("Cookie:").removePrefix("cookie:").split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim()
            if (name.isEmpty() || name.any { it.isWhitespace() }) continue
            out[name] = part.substring(eq + 1).trim().removeSurrounding("\"")
        }
        return out
    }

    /**
     * Von Hand eingefügte Cookies (aus einem Browser am Computer kopiert) → Name → Wert. Erkannt werden die Kopfzeile
     * „Cookie: a=1; b=2“, die Tabelle der Entwicklerwerkzeuge (Zeilen „Name⇥Wert⇥Domain …“), cookies.txt (Netscape,
     * sieben Spalten) und JSON-Exporte von Cookie-Erweiterungen ([{"name":…,"value":…}] bzw. {"name": "value"}).
     */
    fun parsePasted(text: String?): Map<String, String> {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return emptyMap()
        if (t.startsWith("[") || t.startsWith("{")) parseJson(t)?.let { return it }
        val lines = t.lines().map { it.trimEnd('\r') }.filter { it.isNotBlank() && !it.startsWith("# ") && !it.startsWith("#\t") }
        if (lines.any { '\t' in it }) {
            val out = LinkedHashMap<String, String>()
            for (line in lines) {
                val cols = line.removePrefix("#HttpOnly_").split('\t')
                when {
                    // cookies.txt: Domain, Unterdomains, Pfad, Secure, Ablauf, Name, Wert.
                    cols.size == 7 && cols[4].trim().all { it.isDigit() || it == '-' } -> out[cols[5].trim()] = cols[6].trim()
                    cols.size >= 2 && cols[0].isNotBlank() && !cols[0].trim().equals("Name", ignoreCase = true) -> out[cols[0].trim()] = cols[1].trim()
                }
            }
            return out.filterKeys { it.isNotEmpty() }
        }
        return parseCookieHeader(lines.joinToString("; "))
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun parseJson(text: String): Map<String, String>? {
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return null
        val out = LinkedHashMap<String, String>()
        when (element) {
            is JsonArray -> for (item in element) {
                val o = item as? JsonObject ?: continue
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: continue
                val value = (o["value"] as? JsonPrimitive)?.contentOrNull ?: continue
                out[name] = value
            }
            is JsonObject -> for ((k, v) in element) (v as? JsonPrimitive)?.contentOrNull?.let { out[k] = it }
            else -> return null
        }
        return out
    }

    /**
     * Werte aus dem Formular „von Hand“: je Feld der Eintrag dort ([perField]); fehlt er, aus den eingefügten Cookies
     * ([pasted], [parsePasted]) – über die Cookie-Namen der Quellen des Felds, sonst seine ID.
     */
    fun fromManual(fields: List<NetLoginField>, perField: Map<String, String>, pasted: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (f in fields) {
            val typed = perField[f.id]?.trim()?.takeIf { it.isNotEmpty() }
            val names = f.sources.filter { it.type == COOKIE || it.type == LOCAL_STORAGE }.map { it.name } + f.id
            val value = typed ?: names.firstNotNullOfOrNull { n -> pasted[n]?.takeIf { it.isNotBlank() } }
            if (value != null) out[f.id] = value
        }
        return out
    }

    // ---------------------------------------------------------------- JavaScript für die WebView

    /** Name des Zustands auf der Seite (window.…) – Ergebnis von extractJs und mitgeschnittene Anfragen. */
    private const val STATE = "__meshupLogin"

    /**
     * Startet extractJs als Ausdruck ([viaEval] false) bzw. über eval (für Code aus mehreren Anweisungen; scheitert, wenn
     * die Seite eval per CSP verbietet). Das Promise legt sein Ergebnis in window.__meshupLogin ab; [pollScript] holt es.
     * Läuft je Seite einmal.
     */
    fun extractScript(code: String, viaEval: Boolean): String {
        val run = if (viaEval) "eval(${jsString(code)})" else "(function(){return (\n$code\n);})()"
        return """
            (function(){
              var s = window.$STATE = window.$STATE || {};
              if (s.x) return 'running';
              s.x = {state: 'running'};
              var fail = function(e){ s.x = {state: 'error', error: String(e)}; };
              try {
                Promise.resolve($run).then(function(r){
                  var o = {};
                  if (r && typeof r === 'object') Object.keys(r).forEach(function(k){ var v = r[k]; if (v !== null && v !== undefined) o[k] = typeof v === 'string' ? v : JSON.stringify(v); });
                  s.x = {state: 'done', result: o};
                }, fail);
              } catch (e) { fail(e); }
              return 'started';
            })()
        """.trimIndent()
    }

    /**
     * Schneidet Kopfzeilen und Inhalte von fetch- und XHR-Anfragen mit, die eine Quelle verlangt ([sources] mit
     * request_header bzw. request_body). Nach dem Laden der Seite eingesetzt – frühe Anfragen fehlen dann; Kopfzeilen sieht
     * die App zusätzlich in shouldInterceptRequest.
     */
    fun hookScript(sources: List<NetLoginFieldSource>): String? {
        val rules = sources.filter { it.type == REQUEST_HEADER || it.type == REQUEST_BODY }.distinct()
        if (rules.isEmpty()) return null
        val list = rules.joinToString(",") { "{t:${jsString(it.type)},n:${jsString(it.name)},r:${jsString(it.requestUrlRegex.orEmpty())}}" }
        return """
            (function(){
              var s = window.$STATE = window.$STATE || {};
              if (s.hooked) return;
              s.hooked = true;
              s.c = s.c || {};
              var rules = [$list];
              var pick = function(body, name){
                try {
                  if (body === null || body === undefined) return null;
                  if (typeof FormData !== 'undefined' && body instanceof FormData) return body.get(name);
                  if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) return body.get(name);
                  if (typeof body === 'string') {
                    try { var o = JSON.parse(body); var v = name.split('.').reduce(function(a, k){ return a == null ? null : a[k]; }, o); if (v !== null && v !== undefined) return typeof v === 'string' ? v : JSON.stringify(v); } catch (e) {}
                    return new URLSearchParams(body).get(name);
                  }
                } catch (e) {}
                return null;
              };
              var check = function(url, headers, body){
                rules.forEach(function(x){
                  try {
                    if (x.r && !new RegExp(x.r).test(url)) return;
                    var v = x.t === 'request_header' ? headers[x.n.toLowerCase()] : pick(body, x.n);
                    if (v !== null && v !== undefined && v !== '') s.c[x.t + '|' + x.n + '|' + x.r] = String(v);
                  } catch (e) {}
                });
              };
              var lower = function(h){
                var o = {};
                try {
                  if (!h) return o;
                  if (typeof h.forEach === 'function') h.forEach(function(v, k){ o[String(k).toLowerCase()] = v; });
                  else Object.keys(h).forEach(function(k){ o[k.toLowerCase()] = h[k]; });
                } catch (e) {}
                return o;
              };
              if (window.fetch) {
                var f = window.fetch;
                window.fetch = function(input, init){
                  try {
                    var url = typeof input === 'string' ? input : (input && input.url) || '';
                    var h = lower(init && init.headers ? init.headers : input && input.headers);
                    check(String(url), h, init && init.body);
                  } catch (e) {}
                  return f.apply(this, arguments);
                };
              }
              var X = window.XMLHttpRequest && window.XMLHttpRequest.prototype;
              if (X) {
                var open = X.open, set = X.setRequestHeader, send = X.send;
                X.open = function(m, url){ this.__mu = {url: String(url), h: {}}; return open.apply(this, arguments); };
                X.setRequestHeader = function(k, v){ try { if (this.__mu) this.__mu.h[String(k).toLowerCase()] = v; } catch (e) {} return set.apply(this, arguments); };
                X.send = function(body){ try { if (this.__mu) check(this.__mu.url, this.__mu.h, body); } catch (e) {} return send.apply(this, arguments); };
              }
            })()
        """.trimIndent()
    }

    /** Liest den Stand der Seite: Ergebnis von extractJs, mitgeschnittene Anfragen und die gefragten localStorage-Werte. */
    fun pollScript(localStorageKeys: List<String>): String {
        val keys = localStorageKeys.distinct().joinToString(",") { jsString(it) }
        return """
            (function(){
              var s = window.$STATE || {};
              var l = {};
              try { [$keys].forEach(function(k){ var v = window.localStorage.getItem(k); if (v !== null) l[k] = v; }); } catch (e) {}
              return JSON.stringify({x: s.x || null, c: s.c || {}, l: l});
            })()
        """.trimIndent()
    }

    /** Stand der Seite laut [pollScript]. */
    data class PageState(
        /** extractJs: null = läuft noch bzw. nicht gestartet; sonst sein Ergebnis (auch leer). */
        val extracted: Map<String, String>?,
        /** extractJs ist gescheitert (etwa SyntaxError als Ausdruck oder eval per CSP verboten). */
        val extractFailed: Boolean,
        /** Mitgeschnittene Anfragen: „Art|Name|Regex“ → Wert. */
        val captured: Map<String, String>,
        val localStorage: Map<String, String>,
    )

    /**
     * Antwort von evaluateJavascript auf [pollScript] lesen: Die WebView liefert den zurückgegebenen Text JSON-kodiert
     * (also doppelt). Unlesbares → null.
     */
    fun parsePoll(raw: String?): PageState? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val inner = runCatching { (json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull }.getOrNull() ?: return null
        val o = runCatching { json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return null
        val x = o["x"] as? JsonObject
        val state = (x?.get("state") as? JsonPrimitive)?.contentOrNull
        return PageState(
            extracted = if (state == "done") strings(x["result"]) else null,
            extractFailed = state == "error",
            captured = strings(o["c"]),
            localStorage = strings(o["l"]),
        )
    }

    private fun strings(e: kotlinx.serialization.json.JsonElement?): Map<String, String> =
        (e as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()

    /** Schlüssel eines mitgeschnittenen Werts wie im Hook ([hookScript]). */
    fun capturedKey(type: String, name: String, urlRegex: String?): String = "$type|$name|${urlRegex.orEmpty()}"

    /** Text als JavaScript-Zeichenkette (mit Anführungszeichen, alles Nötige maskiert – auch </script> und Zeilentrenner). */
    fun jsString(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '\\' -> b.append("\\\\")
                '"' -> b.append("\\\"")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                '<' -> b.append("\\u003c")
                ' ' -> b.append("\\u2028")
                ' ' -> b.append("\\u2029")
                else -> if (c < ' ') b.append("\\u%04x".format(c.code)) else b.append(c)
            }
        }
        return b.append('"').toString()
    }

    /** Darf die WebView diese Adresse laden? Nur Webseiten (https, http) – keine intent:, file:, javascript: usw. */
    fun loadable(url: String?): Boolean {
        val u = url?.trim()?.lowercase() ?: return false
        return u.startsWith("https://") || u.startsWith("http://")
    }

    /** Für die Anleitung „von Hand“: woher ein Feld kommt (Cookie-Namen mit Domain, localStorage-Schlüssel). */
    fun describeSources(f: NetLoginField): List<Pair<String, String>> =
        f.sources.filter { it.type == COOKIE || it.type == LOCAL_STORAGE || it.type == REQUEST_HEADER }
            .map { s -> s.type to (s.name + (s.cookieDomain?.takeIf { it.isNotBlank() }?.let { " (${it.trimStart('.')})" } ?: "")) }
}
