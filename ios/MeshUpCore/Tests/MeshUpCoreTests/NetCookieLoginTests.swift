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
}
