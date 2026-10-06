package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.NetLoginFieldSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cookie-Login (Bridge-Link 1.11): Werte aus den Quellen der Felder sammeln, wann es reicht, Einfügen von Hand und das
 * JavaScript für die WebView. Snapchat nur als Beispiel – die Regeln sind netzneutral.
 */
class CookieLoginTest {

    private val session = NetLoginField(
        id = "session",
        required = true,
        sources = listOf(
            NetLoginFieldSource("cookie", "__Host-sc-a-auth-session", cookieDomain = "www.snapchat.com"),
            NetLoginFieldSource("local_storage", "sc-session"),
        ),
    )
    private val nonce = NetLoginField(id = "nonce", required = true, pattern = "^[0-9a-f]+$", sources = listOf(NetLoginFieldSource("cookie", "sc-a-nonce", cookieDomain = ".snapchat.com")))
    private val bearer = NetLoginField(id = "bearer", sources = listOf(NetLoginFieldSource("request_header", "Authorization", requestUrlRegex = "^https://web\\.snapchat\\.com/")))
    private val body = NetLoginField(id = "user", sources = listOf(NetLoginFieldSource("request_body", "user.id", requestUrlRegex = "graphql")))
    private val special = NetLoginField(id = "x", sources = listOf(NetLoginFieldSource("special", "eu.threedns.meshup.something")))
    private val fields = listOf(session, nonce, bearer, body, special)

    /** Was die WebView gefunden hat: Cookies je Domain, localStorage, mitgeschnittene Anfragen. */
    private class Page(
        val cookies: Map<String?, Map<String, String>> = emptyMap(),
        val storage: Map<String, String> = emptyMap(),
        val headers: Map<String, String> = emptyMap(),
        val bodies: Map<String, String> = emptyMap(),
    ) : CookieLogin.Lookup {
        val asked = mutableListOf<String>()

        override fun cookie(name: String, domain: String?): String? {
            asked += "cookie:$name@$domain"
            return cookies[domain]?.get(name)
        }

        override fun localStorage(name: String): String? = storage[name]

        override fun header(name: String, urlRegex: String?): String? = headers[CookieLogin.capturedKey(CookieLogin.REQUEST_HEADER, name, urlRegex)]

        override fun body(name: String, urlRegex: String?): String? = bodies[CookieLogin.capturedKey(CookieLogin.REQUEST_BODY, name, urlRegex)]
    }

    @Test
    fun valuesFromCookiesStorageAndRequests() {
        val page = Page(
            cookies = mapOf("www.snapchat.com" to mapOf("__Host-sc-a-auth-session" to "S1"), ".snapchat.com" to mapOf("sc-a-nonce" to "beef")),
            headers = mapOf("request_header|Authorization|^https://web\\.snapchat\\.com/" to "Bearer t"),
            bodies = mapOf("request_body|user.id|graphql" to "u42"),
        )
        val values = CookieLogin.collect(fields, emptyMap(), page)
        assertEquals(mapOf("session" to "S1", "nonce" to "beef", "bearer" to "Bearer t", "user" to "u42"), values)
        // „special“ kennt die App nicht – kein Wert, aber auch kein Fehler.
        assertNull(values["x"])
        assertTrue(CookieLogin.complete(fields, values))
    }

    @Test
    fun extractJsGoesFirstThenTheNextSource() {
        // Ergebnis von extractJs vor den Quellen; fehlt ein Feld dort, die Quellen der Reihe nach (Cookie, dann localStorage).
        val page = Page(storage = mapOf("sc-session" to "from-storage"))
        val values = CookieLogin.collect(fields, mapOf("nonce" to "abc123"), page)
        assertEquals("from-storage", values["session"])
        assertEquals("abc123", values["nonce"])
        assertTrue("erst das Cookie gefragt", page.asked.first().startsWith("cookie:__Host-sc-a-auth-session@www.snapchat.com"))
        // Ungültig nach Muster (Großbuchstaben, nicht hex) zählt nicht.
        assertNull(CookieLogin.collect(fields, mapOf("nonce" to "XYZ"), page)["nonce"])
    }

    @Test
    fun requiredFieldsDecide() {
        assertEquals(listOf("session", "nonce"), CookieLogin.missing(fields, emptyMap()).map { it.id })
        assertFalse(CookieLogin.complete(fields, mapOf("session" to "S1")))
        assertTrue(CookieLogin.complete(fields, mapOf("session" to "S1", "nonce" to "ab")))
        assertFalse("Muster gilt auch hier", CookieLogin.complete(fields, mapOf("session" to "S1", "nonce" to "zz")))
        // Ohne Pflichtfelder reicht ein Wert – ganz ohne Werte nicht.
        val optional = listOf(bearer, body)
        assertFalse(CookieLogin.complete(optional, emptyMap()))
        assertTrue(CookieLogin.complete(optional, mapOf("user" to "u")))
        assertFalse(CookieLogin.complete(emptyList(), emptyMap()))
    }

    @Test
    fun waitForUrl() {
        val pattern = "^https://www\\.snapchat\\.com/web"
        assertTrue(CookieLogin.urlMatches(null, "https://accounts.snapchat.com/"))
        assertTrue(CookieLogin.urlMatches("", null))
        assertFalse(CookieLogin.urlMatches(pattern, "https://accounts.snapchat.com/accounts/v2/login"))
        assertTrue(CookieLogin.urlMatches(pattern, "https://www.snapchat.com/web/abc"))
        assertTrue("irgendwo in der Adresse (wie RegExp.test)", CookieLogin.urlMatches("snapchat\\.com/web", "https://www.snapchat.com/web"))
        assertFalse("unlesbares Muster trifft nie", CookieLogin.urlMatches("([", "https://www.snapchat.com/web"))
        assertFalse(CookieLogin.urlMatches(pattern, null))
        val values = mapOf("session" to "S1", "nonce" to "ab")
        assertFalse(CookieLogin.autoSubmit(fields, values, pattern, "https://accounts.snapchat.com/"))
        assertTrue(CookieLogin.autoSubmit(fields, values, pattern, "https://www.snapchat.com/web"))
        assertFalse(CookieLogin.autoSubmit(fields, mapOf("session" to "S1"), pattern, "https://www.snapchat.com/web"))
    }

    @Test
    fun cookieUrlsPerDomain() {
        // Je Domain https und Pfad „/“ (auch für __Host-Cookies), dann passende geladene Seiten (engere Pfade).
        assertEquals(listOf("https://snapchat.com/"), CookieLogin.cookieUrls(".snapchat.com", emptyList()))
        assertEquals(listOf("https://accounts.snapchat.com/"), CookieLogin.cookieUrls("accounts.snapchat.com", listOf("https://x/", "https://www.snapchat.com/web")))
        assertEquals(
            listOf("https://snapchat.com/", "https://www.snapchat.com/web/abc", "https://accounts.snapchat.com/v2/login?x=1"),
            CookieLogin.cookieUrls(".snapchat.com", listOf("https://www.snapchat.com/web/abc", "https://evilsnapchat.com/", "https://accounts.snapchat.com/v2/login?x=1")),
        )
        assertEquals(listOf("https://web.snapchat.com/"), CookieLogin.cookieUrls("WEB.snapchat.com", listOf("http://other.org/")))
        assertEquals(
            listOf("https://www.snapchat.com/web", "https://accounts.snapchat.com/login"),
            CookieLogin.cookieUrls(null, listOf("https://www.snapchat.com/web", null, "https://accounts.snapchat.com/login", "https://www.snapchat.com/web", "file:///x")),
        )
        assertEquals(emptyList<String>(), CookieLogin.cookieUrls("bad host/", listOf("https://www.snapchat.com/")))
    }

    @Test
    fun cookieHeader() {
        // So liefert CookieManager.getCookie bzw. die Kopfzeile „Cookie“ – auch HttpOnly-Cookies, Werte mit „=“.
        assertEquals(
            mapOf("a" to "1", "__Host-sc-a-auth-session" to "eyJ==.x", "q" to "with space"),
            CookieLogin.parseCookieHeader("a=1; __Host-sc-a-auth-session=eyJ==.x;q=\"with space\"; broken; =x"),
        )
        assertEquals(mapOf("a" to "1"), CookieLogin.parseCookieHeader("Cookie: a=1"))
        assertEquals(emptyMap<String, String>(), CookieLogin.parseCookieHeader(null))
    }

    @Test
    fun pastedFromADesktopBrowser() {
        // Kopfzeile aus dem Netzwerk-Tab.
        assertEquals(mapOf("a" to "1", "b" to "2"), CookieLogin.parsePasted("cookie: a=1; b=2"))
        // Tabelle aus „Speicher“ bzw. „Application“ (Name, Wert, Domain …), auch mit Kopfzeile.
        assertEquals(
            mapOf("sc-a-nonce" to "beef", "__Host-sc-a-auth-session" to "S1"),
            CookieLogin.parsePasted("Name\tValue\tDomain\nsc-a-nonce\tbeef\t.snapchat.com\t/\n__Host-sc-a-auth-session\tS1\twww.snapchat.com\t/"),
        )
        // cookies.txt (Netscape), auch mit #HttpOnly_.
        assertEquals(
            mapOf("sc-a-nonce" to "beef", "sess" to "S1"),
            CookieLogin.parsePasted("# Netscape HTTP Cookie File\n.snapchat.com\tTRUE\t/\tTRUE\t1893456000\tsc-a-nonce\tbeef\n#HttpOnly_www.snapchat.com\tFALSE\t/\tTRUE\t0\tsess\tS1\n"),
        )
        // JSON-Export einer Cookie-Erweiterung bzw. ein einfaches Objekt.
        assertEquals(mapOf("a" to "1", "b" to "2"), CookieLogin.parsePasted("""[{"name":"a","value":"1","domain":".x"},{"name":"b","value":"2"}]"""))
        assertEquals(mapOf("a" to "1"), CookieLogin.parsePasted("""{"a":"1"}"""))
        assertEquals(emptyMap<String, String>(), CookieLogin.parsePasted("  "))
    }

    @Test
    fun manualForm() {
        val pasted = CookieLogin.parsePasted("__Host-sc-a-auth-session=S1; sc-a-nonce=beef; session=wrong")
        // Eingefügtes über die Cookie-Namen der Quellen; ein eigener Eintrag im Feld geht vor.
        assertEquals(mapOf("session" to "S1", "nonce" to "beef"), CookieLogin.fromManual(fields, emptyMap(), pasted))
        assertEquals("typed", CookieLogin.fromManual(fields, mapOf("session" to "  typed "), pasted)["session"])
        // Ohne Quellen (älteres Gateway): über die Feld-ID.
        val bare = listOf(NetLoginField("session", required = true))
        assertEquals(mapOf("session" to "wrong"), CookieLogin.fromManual(bare, emptyMap(), pasted))
    }

    @Test
    fun pollResultFromTheWebView() {
        // evaluateJavascript liefert den zurückgegebenen Text JSON-kodiert, also doppelt.
        val raw = "\"{\\\"x\\\":{\\\"state\\\":\\\"done\\\",\\\"result\\\":{\\\"session\\\":\\\"S1\\\"}},\\\"c\\\":{\\\"request_body|user.id|graphql\\\":\\\"u42\\\"},\\\"l\\\":{\\\"sc-session\\\":\\\"L\\\"}}\""
        val state = CookieLogin.parsePoll(raw)!!
        assertEquals(mapOf("session" to "S1"), state.extracted)
        assertFalse(state.extractFailed)
        assertEquals("u42", state.captured["request_body|user.id|graphql"])
        assertEquals("L", state.localStorage["sc-session"])
        val running = CookieLogin.parsePoll("\"{\\\"x\\\":{\\\"state\\\":\\\"running\\\"},\\\"c\\\":{},\\\"l\\\":{}}\"")!!
        assertNull(running.extracted)
        assertTrue(CookieLogin.parsePoll("\"{\\\"x\\\":{\\\"state\\\":\\\"error\\\",\\\"error\\\":\\\"SyntaxError\\\"},\\\"c\\\":{},\\\"l\\\":{}}\"")!!.extractFailed)
        assertNull(CookieLogin.parsePoll("null"))
        assertNull(CookieLogin.parsePoll(null))
        assertNull(CookieLogin.parsePoll("\"kaputt\""))
    }

    @Test
    fun scriptsForTheWebView() {
        val code = "new Promise(r => setTimeout(() => r({session: localStorage.getItem('s')}), 10))"
        val expr = CookieLogin.extractScript(code, viaEval = false)
        assertTrue(expr.contains(code))
        assertFalse(expr.contains("eval("))
        val viaEval = CookieLogin.extractScript("var a = 1;\nPromise.resolve({a})", viaEval = true)
        assertTrue(viaEval.contains("eval(\"var a = 1;\\nPromise.resolve({a})\")"))
        // Kopfzeilen und Inhalte nur, wenn eine Quelle sie verlangt.
        assertNull(CookieLogin.hookScript(session.sources))
        val hook = CookieLogin.hookScript(bearer.sources + body.sources)!!
        assertTrue(hook.contains("\"Authorization\"") && hook.contains("\"user.id\""))
        assertTrue(CookieLogin.pollScript(listOf("sc-session", "sc-session")).contains("[\"sc-session\"]"))
    }

    @Test
    fun jsStringEscapes() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u003c/script>\\u2028\"", CookieLogin.jsString("a\"b\\c\nd</script>\u2028"))
        assertEquals("\"\\u0001\"", CookieLogin.jsString("\u0001"))
    }

    @Test
    fun onlyWebPagesLoad() {
        assertTrue(CookieLogin.loadable("https://accounts.snapchat.com/"))
        assertTrue(CookieLogin.loadable("HTTP://example.org"))
        for (bad in listOf(null, "", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "content://x", "snapchat://login")) {
            assertFalse(bad.toString(), CookieLogin.loadable(bad))
        }
    }

    @Test
    fun sourcesForTheHint() {
        assertEquals(listOf("cookie" to "__Host-sc-a-auth-session (www.snapchat.com)", "local_storage" to "sc-session"), CookieLogin.describeSources(session))
        assertEquals(listOf("cookie" to "sc-a-nonce (snapchat.com)"), CookieLogin.describeSources(nonce))
        assertTrue(CookieLogin.describeSources(special).isEmpty())
    }
}
