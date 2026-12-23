import JavaScriptCore
import XCTest
@testable import MeshUpCore

/// Regeln des Cookie-Logins (wie CookieLoginTest der App).
final class NetCookieLoginTests: XCTestCase {
    private let session = NetLoginField(id: "session", name: "Sitzung", pattern: "[a-z0-9]+", required: true,
                                        sources: [NetLoginFieldSource(type: "request_header", name: "X-Token"),
                                                  NetLoginFieldSource(type: "cookie", name: "sess", cookieDomain: ".example.com")])
    private let token = NetLoginField(id: "token", sources: [NetLoginFieldSource(type: "local_storage", name: "tok")])

    func testCollectUsesFirstValidSourceAndExtracted() {
        var asked = [String?]()
        let values = NetCookieLogin.collect([session, token], cookie: { name, domain in
            asked.append(domain)
            return name == "sess" ? "abc123" : nil
        }, localStorage: { $0 == "tok" ? "t-1" : nil })
        XCTAssertEqual(values, ["session": "abc123", "token": "t-1"])
        XCTAssertEqual(asked, [".example.com"])
        // Ungültig nach Muster: übersprungen; extractJs geht vor.
        let invalid = NetCookieLogin.collect([session], cookie: { _, _ in "ABC!" }, localStorage: { _ in nil })
        XCTAssertEqual(invalid, [:])
        let extracted = NetCookieLogin.collect([session], extracted: ["session": "fromjs"], cookie: { _, _ in "abc" }, localStorage: { _ in nil })
        XCTAssertEqual(extracted, ["session": "fromjs"])
    }

    func testCompleteAndMissing() {
        XCTAssertFalse(NetCookieLogin.complete([session, token], ["token": "x"]))
        XCTAssertEqual(NetCookieLogin.missing([session, token], ["session": "UPPER"]).map(\.id), ["session"])
        XCTAssertTrue(NetCookieLogin.complete([session, token], ["session": "ok1"]))
        // Ohne Pflichtfelder: wenigstens ein Wert.
        XCTAssertFalse(NetCookieLogin.complete([token], [:]))
        XCTAssertTrue(NetCookieLogin.complete([token], ["token": "x"]))
    }

    func testUrlMatches() {
        XCTAssertTrue(NetCookieLogin.urlMatches(nil, nil))
        XCTAssertTrue(NetCookieLogin.urlMatches("/inbox", "https://example.com/inbox?x=1"))
        XCTAssertFalse(NetCookieLogin.urlMatches("/inbox", "https://example.com/login"))
        XCTAssertFalse(NetCookieLogin.urlMatches("(", "https://example.com/"))
    }

    func testParsePasted() {
        XCTAssertEqual(NetCookieLogin.parsePasted("Cookie: a=1; b=\"2=3\"; bad; c d=4"), ["a": "1", "b": "2=3"])
        XCTAssertEqual(NetCookieLogin.parsePasted(#"[{"name":"a","value":"1"},{"name":"b"}]"#), ["a": "1"])
        XCTAssertEqual(NetCookieLogin.parsePasted(#"{"a":"1","n":2}"#), ["a": "1"])
        XCTAssertEqual(NetCookieLogin.parsePasted("Name\tValue\tDomain\nsess\tabc\t.example.com"), ["sess": "abc"])
        XCTAssertEqual(NetCookieLogin.parsePasted("# Netscape HTTP Cookie File\n#HttpOnly_.example.com\tTRUE\t/\tTRUE\t1999999999\tsess\tabc"),
                       ["sess": "abc"])
    }

    func testFromManualAndOrder() {
        let values = NetCookieLogin.fromManual([session, token], perField: ["token": " typed "], pasted: ["sess": "abc", "token": "ignored"])
        XCTAssertEqual(values, ["session": "abc", "token": "typed"])
        XCTAssertEqual(NetCookieLogin.ordered([token, session], values), [NetKeyValue(key: "token", value: "typed"), NetKeyValue(key: "session", value: "abc")])
    }

    // MARK: - Anfragen, Skripte und Stand der Seite (wie CookieLoginTest der App)

    private let snapSession = NetLoginField(id: "session", required: true, sources: [
        NetLoginFieldSource(type: "cookie", name: "__Host-sc-a-auth-session", cookieDomain: "www.snapchat.com"),
        NetLoginFieldSource(type: "local_storage", name: "sc-session"),
    ])
    private let bearer = NetLoginField(id: "bearer", sources: [
        NetLoginFieldSource(type: "request_header", name: "Authorization", requestUrlRegex: "^https://web\\.snapchat\\.com/"),
    ])
    private let body = NetLoginField(id: "user", sources: [NetLoginFieldSource(type: "request_body", name: "user.id", requestUrlRegex: "graphql")])
    private let special = NetLoginField(id: "x", sources: [NetLoginFieldSource(type: "special", name: "eu.threedns.meshup.something")])

    func testValuesFromRequests() {
        let values = NetCookieLogin.collect([snapSession, bearer, body, special], cookie: { _, _ in nil }, localStorage: { _ in "S1" }, captured: [
            "request_header|Authorization|^https://web\\.snapchat\\.com/": "Bearer t",
            "request_body|user.id|graphql": "u42",
            "request_body|user.id|": "anderes Muster",
        ])
        XCTAssertEqual(values, ["session": "S1", "bearer": "Bearer t", "user": "u42"])
    }

    func testAutoSubmit() {
        let pattern = "^https://www\\.snapchat\\.com/web"
        let values = ["session": "S1"]
        XCTAssertFalse(NetCookieLogin.autoSubmit([snapSession], values, waitForUrl: pattern, url: "https://accounts.snapchat.com/"))
        XCTAssertTrue(NetCookieLogin.autoSubmit([snapSession], values, waitForUrl: pattern, url: "https://www.snapchat.com/web"))
        XCTAssertFalse(NetCookieLogin.autoSubmit([snapSession], [:], waitForUrl: pattern, url: "https://www.snapchat.com/web"))
        // Ohne Ziel der Bridge genügen die Werte.
        XCTAssertTrue(NetCookieLogin.autoSubmit([snapSession], values, waitForUrl: nil, url: nil))
    }

    func testPollResult() {
        let done = NetCookieLogin.parsePoll(#"{"x":{"state":"done","result":{"session":"S1","n":5}},"c":{"request_body|user.id|graphql":"u42"},"l":{"sc-session":"L"}}"#)
        XCTAssertEqual(done?.extracted, ["session": "S1", "n": "5"])
        XCTAssertEqual(done?.extractFailed, false)
        XCTAssertEqual(done?.captured, ["request_body|user.id|graphql": "u42"])
        XCTAssertEqual(done?.localStorage, ["sc-session": "L"])
        let running = NetCookieLogin.parsePoll(#"{"x":{"state":"running"},"c":{},"l":{}}"#)
        XCTAssertNotNil(running)
        XCTAssertNil(running?.extracted)
        XCTAssertEqual(NetCookieLogin.parsePoll(#"{"x":{"state":"error","error":"SyntaxError"},"c":{},"l":{}}"#)?.extractFailed, true)
        XCTAssertNil(NetCookieLogin.parsePoll(nil))
        XCTAssertNil(NetCookieLogin.parsePoll("kaputt"))
    }

    func testScripts() throws {
        XCTAssertNil(NetCookieLogin.hookScript(snapSession.sources))
        let hook = try XCTUnwrap(NetCookieLogin.hookScript(bearer.sources + body.sources))
        XCTAssertTrue(hook.contains("\"Authorization\"") && hook.contains("\"user.id\""))
        XCTAssertTrue(NetCookieLogin.pollScript(["sc-session", "sc-session"]).contains("[\"sc-session\"]"))
        XCTAssertEqual(NetCookieLogin.jsString("a\"b\\c\nd</script>\u{2028}\u{1}"), "\"a\\\"b\\\\c\\nd\\u003c/script>\\u2028\\u0001\"")
    }

    /// Die Skripte laufen wirklich (JavaScriptCore): mitschneiden, extractJs als Ausdruck und über eval, Stand abholen.
    func testScriptsRun() throws {
        let js = try XCTUnwrap(JSContext())
        js.evaluateScript("""
        var window = this;
        window.localStorage = {getItem: function(k){ return k === 'sc-session' ? 'L' : null; }};
        window.fetch = function(){ return 'ok'; };
        window.XMLHttpRequest = function(){};
        window.XMLHttpRequest.prototype = {open: function(){}, setRequestHeader: function(){}, send: function(){}};
        """)
        js.evaluateScript(try XCTUnwrap(NetCookieLogin.hookScript(bearer.sources + body.sources)))
        XCTAssertEqual(js.evaluateScript("fetch('https://web.snapchat.com/a', {headers: {authorization: 'Bearer t'}})")?.toString(), "ok")
        js.evaluateScript("fetch('https://andere.example/', {headers: {Authorization: 'falsch'}})")
        js.evaluateScript("var r = new XMLHttpRequest(); r.open('POST', '/graphql'); r.send(JSON.stringify({user: {id: 'u42'}}))")
        XCTAssertEqual(js.evaluateScript(NetCookieLogin.extractScript("Promise.resolve({session: 'S1', n: {a: 1}, leer: null})", viaEval: false))?.toString(), "started")
        XCTAssertEqual(js.evaluateScript(NetCookieLogin.extractScript("1", viaEval: false))?.toString(), "running")
        var state = try XCTUnwrap(NetCookieLogin.parsePoll(js.evaluateScript(NetCookieLogin.pollScript(["sc-session", "fehlt"]))?.toString()))
        XCTAssertEqual(state.extracted, ["session": "S1", "n": "{\"a\":1}"])
        XCTAssertEqual(state.captured, ["request_header|Authorization|^https://web\\.snapchat\\.com/": "Bearer t", "request_body|user.id|graphql": "u42"])
        XCTAssertEqual(state.localStorage, ["sc-session": "L"])
        // Mehrere Anweisungen: nicht als Ausdruck lesbar, über eval schon.
        js.evaluateScript(NetCookieLogin.forgetExtract)
        let code = "var a = 1;\nPromise.resolve({a: String(a)})"
        js.exception = nil
        XCTAssertNotEqual(js.evaluateScript(NetCookieLogin.extractScript(code, viaEval: false))?.toString(), "started")
        js.evaluateScript(NetCookieLogin.extractScript(code, viaEval: true))
        state = try XCTUnwrap(NetCookieLogin.parsePoll(js.evaluateScript(NetCookieLogin.pollScript([]))?.toString()))
        XCTAssertEqual(state.extracted, ["a": "1"])
    }

    func testLoadableAndSourceHints() {
        XCTAssertTrue(NetCookieLogin.loadable("https://accounts.snapchat.com/"))
        XCTAssertTrue(NetCookieLogin.loadable("HTTP://example.org"))
        for bad in [nil, "", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "snapchat://login"] {
            XCTAssertFalse(NetCookieLogin.loadable(bad), bad ?? "nil")
        }
        XCTAssertEqual(NetCookieLogin.describeSources(snapSession).map(\.text), ["__Host-sc-a-auth-session (www.snapchat.com)", "sc-session"])
        XCTAssertTrue(NetCookieLogin.describeSources(special).isEmpty)
        // Älteres Gateway ohne Felder: das Eingefügte, wie es ist.
        XCTAssertEqual(NetCookieLogin.ordered([], ["b": "2", "a": "1"]).map(\.key), ["a", "b"])
    }
}
