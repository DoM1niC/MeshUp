import Foundation
import Network
import XCTest
@testable import MeshUpCore

/// Proxy (Transport/Proxy.swift) mit den Fällen aus NetProxyTest der App: Angabe als URL, Prüfungen, lokale Ziele, SOCKS5 und
/// HTTP CONNECT gegen kleine Test-Proxys auf diesem Rechner – samt der Fehlerarten für „Verbindung testen“.
final class ProxyTests: XCTestCase {
    override func tearDown() {
        NetProxy.update(nil)
        super.tearDown()
    }

    // ---------------------------------------------------------------- Angabe als URL

    func testParsesAndWritesUrls() throws {
        let c = try XCTUnwrap(ProxyConfig.parse("socks5://anna:p%40ss%3Aw%C3%B6rd@127.0.0.1:9050"))
        XCTAssertEqual(c, ProxyConfig(type: .socks5, host: "127.0.0.1", port: 9050, user: "anna", password: "p@ss:wörd"))
        XCTAssertEqual(ProxyConfig.parse(c.toUrl()), c)
        XCTAssertEqual(ProxyConfig.parse("socks5h://proxy.example:1080")?.type, .socks5)
        XCTAssertEqual(ProxyConfig.parse("http://[::1]:8080"), ProxyConfig(type: .http, host: "::1", port: 8080))
        XCTAssertEqual(ProxyConfig(type: .http, host: "::1", port: 8080).toUrl(), "http://[::1]:8080")
        XCTAssertEqual(ProxyConfig.parse("http://u@proxy:3128/"), ProxyConfig(type: .http, host: "proxy", port: 3128, user: "u"))
    }

    func testRejectsBadUrls() {
        XCTAssertNil(ProxyConfig.parse("socks5://127.0.0.1"), "ohne Port")
        XCTAssertNil(ProxyConfig.parse("socks5://127.0.0.1:0"), "Port 0")
        XCTAssertNil(ProxyConfig.parse("ftp://127.0.0.1:21"), "falsche Art")
        XCTAssertNil(ProxyConfig.parse("https://proxy:443"), "https-Proxy nicht unterstützt")
        XCTAssertNil(ProxyConfig.parse("http://proxy:8080/pfad"), "Pfad")
        XCTAssertNil(ProxyConfig.parse("socks5://a%zz@proxy:1080"), "kaputte Kodierung")
        XCTAssertFalse(ProxyConfig.validHost("pro xy"))
        XCTAssertFalse(ProxyConfig.validHost(""))
        XCTAssertTrue(ProxyConfig.validHost("abc.onion"))
    }

    func testCredentialsAndPrefs() {
        XCTAssertTrue(ProxyConfig.validCredential("p@ss:wörd !~"))
        XCTAssertTrue(ProxyConfig.validCredential(""))
        XCTAssertFalse(ProxyConfig.validCredential("a\nb"), "Steuerzeichen")
        XCTAssertFalse(ProxyConfig.validCredential(String(repeating: "ä", count: 128)), "zu lang")
        XCTAssertTrue(ProxyPrefs(enabled: true, type: .socks5, host: "127.0.0.1", port: 9050, user: "anna", password: "pässwort").complete)
        XCTAssertFalse(ProxyPrefs(enabled: true, type: .socks5, host: "127.0.0.1", port: 9050, user: "anna", password: "a\nb").complete)
        XCTAssertNil(ProxyPrefs(enabled: false, type: .socks5, host: "127.0.0.1", port: 9050).active)
        // Eingeschaltet, aber unvollständig: trotzdem Proxy – Verbindungen scheitern, statt still direkt zu gehen.
        XCTAssertNotNil(ProxyPrefs(enabled: true, type: .socks5, host: "", port: 0).active)
        let c = ProxyConfig(type: .socks5, host: "10.0.0.1", port: 1080, user: "u", password: "geheim")
        XCTAssertEqual(c.label, "SOCKS5 · 10.0.0.1:1080")
        XCTAssertFalse(c.description.contains("geheim"))
    }

    func testPrefsRoundTripInDefaults() throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "meshup-proxy-test-\(UUID().uuidString)"))
        XCTAssertEqual(ProxyPrefs.load(defaults), ProxyPrefs())
        ProxyPrefs.save(ProxyPrefs(enabled: true, type: .http, host: " proxy.example ", port: 3128, user: "a", password: "b"), defaults)
        XCTAssertEqual(ProxyPrefs.load(defaults), ProxyPrefs(enabled: true, type: .http, host: "proxy.example", port: 3128, user: "a", password: "b"))
        XCTAssertEqual(NetProxy.current, ProxyConfig(type: .http, host: "proxy.example", port: 3128, user: "a", password: "b"))
        // Unvollständig wird nie eingeschaltet gespeichert.
        ProxyPrefs.save(ProxyPrefs(enabled: true, type: .http, host: "proxy.example", port: 0), defaults)
        XCTAssertFalse(ProxyPrefs.load(defaults).enabled)
        XCTAssertNil(NetProxy.current)
    }

    // ---------------------------------------------------------------- Lokale Ziele

    func testLocalLiteralsStayDirect() {
        for h in ["localhost", "127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.178.20", "169.254.1.1", "100.64.0.1", "100.127.1.1",
                  "::1", "fe80::1", "fd12:3456::1", "::ffff:10.0.0.1", "[::1]"] {
            XCTAssertTrue(NetProxy.isLocalLiteral(h), h)
        }
        for h in ["8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:db8::1", "mesh-node1.3xd.eu", "abc.onion", "10.example"] {
            XCTAssertFalse(NetProxy.isLocalLiteral(h), h)
        }
        let c = ProxyConfig(type: .socks5, host: "127.0.0.1", port: 9050)
        XCTAssertNil(NetProxy.forHost("192.168.1.5", c))
        XCTAssertEqual(NetProxy.forHost("mesh-node1.3xd.eu", c), c)
        XCTAssertNil(NetProxy.forHost("mesh-node1.3xd.eu", nil))
        XCTAssertEqual(NetProxy.ipLiteral("1.2.3.4"), Data([1, 2, 3, 4]))
        XCTAssertNil(NetProxy.ipLiteral("1.2.3.256"))
        XCTAssertNil(NetProxy.ipLiteral("example.com"))
        XCTAssertNil(NetProxy.ipLiteral("cafe.example"))
        XCTAssertEqual(NetProxy.ipLiteral("2001:db8::1")?.count, 16)
    }

    func testGuestAddressesNeverPointHere() {
        for a in ["127.0.0.1", "0.0.0.0", "169.254.3.4", "224.0.0.1", "::1", "::", "fe80::1", "ff02::1", "::ffff:127.0.0.1", "kein-literal"] {
            XCTAssertTrue(NetProxy.blockedForGuest(a), a)
        }
        for a in ["8.8.8.8", "10.0.0.8", "192.168.1.2", "2001:db8::1"] {
            XCTAssertFalse(NetProxy.blockedForGuest(a), a)
        }
    }

    // ---------------------------------------------------------------- SOCKS5

    func testSocks5TunnelsAndSendsNamesToTheProxy() async throws {
        let proxy = try await TestProxy.start(.socks5())
        defer { proxy.stop() }
        let c = ProxyConfig(type: .socks5, host: "127.0.0.1", port: proxy.port)
        try await assertEcho(try await NetProxy.connect(c, host: "mesh-node1.3xd.eu", port: 47480, timeout: 5))
        XCTAssertEqual(proxy.targets, ["mesh-node1.3xd.eu:47480"])
        XCTAssertEqual(proxy.methods, [0])
    }

    func testSocks5WithLogin() async throws {
        let proxy = try await TestProxy.start(.socks5(user: "anna", password: "pw"))
        defer { proxy.stop() }
        let c = ProxyConfig(type: .socks5, host: "127.0.0.1", port: proxy.port, user: "anna", password: "pw")
        try await assertEcho(try await NetProxy.connect(c, host: "1.2.3.4", port: 80, timeout: 5))
        XCTAssertEqual(proxy.targets, ["1.2.3.4:80"])
        XCTAssertEqual(proxy.methods, [2])
        var wrong = c
        wrong.password = "falsch"
        await failsWith(.authFailed) { try await NetProxy.connect(wrong, host: "x.example", port: 80, timeout: 5) }
        await failsWith(.authRequired) { try await NetProxy.connect(ProxyConfig(type: .socks5, host: "127.0.0.1", port: proxy.port), host: "x.example", port: 80, timeout: 5) }
    }

    func testSocks5TargetRefused() async throws {
        let proxy = try await TestProxy.start(.socks5(reply: 5))
        defer { proxy.stop() }
        await failsWith(.targetFailed) { try await NetProxy.connect(ProxyConfig(type: .socks5, host: "127.0.0.1", port: proxy.port), host: "x.example", port: 1, timeout: 5) }
    }

    func testWrongTypeIsProtocolError() async throws {
        let proxy = try await TestProxy.start(.http())
        defer { proxy.stop() }
        await failsWith(.protocol) { try await NetProxy.connect(ProxyConfig(type: .socks5, host: "127.0.0.1", port: proxy.port), host: "x.example", port: 80, timeout: 2) }
    }

    func testUnreachableProxyNeverGoesDirect() async throws {
        // Port 1 auf diesem Rechner: dort lauscht nichts (ein eben geschlossener Test-Proxy nähme noch kurz an).
        let port = 1
        await failsWith(.unreachable) { try await NetProxy.connect(ProxyConfig(type: .socks5, host: "127.0.0.1", port: port), host: "127.0.0.1", port: 80, timeout: 2) }
        // Mit eingestelltem Proxy geht auch [NetProxy.dial] nicht daran vorbei – und merkt sich das für die Anzeige.
        NetProxy.update(ProxyConfig(type: .socks5, host: "127.0.0.1", port: port))
        await failsWith(.unreachable) { try await NetProxy.dial(host: "mesh-node1.3xd.eu", port: 47480, timeout: 2, own: true) }
        XCTAssertEqual(NetProxy.lastFailure, .unreachable)
        let result = await NetProxy.test(ProxyConfig(type: .socks5, host: "127.0.0.1", port: port), host: "mesh-node1.3xd.eu", port: 47480, timeout: 2)
        guard case .failed(.unreachable, _) = result else { return XCTFail("\(result)") }
    }

    // ---------------------------------------------------------------- HTTP CONNECT

    func testHttpConnectTunnelsWithoutLosingBytes() async throws {
        let proxy = try await TestProxy.start(.http(user: "anna", password: "pw", greeting: Data("hallo".utf8)))
        defer { proxy.stop() }
        let c = ProxyConfig(type: .http, host: "127.0.0.1", port: proxy.port, user: "anna", password: "pw")
        let s = try await NetProxy.connect(c, host: "mesh-node1.3xd.eu", port: 47480, timeout: 5)
        let greeting = try await s.read(exactly: 5)
        XCTAssertEqual(String(decoding: greeting, as: UTF8.self), "hallo")
        try await assertEcho(s)
        XCTAssertEqual(proxy.requestLines, ["CONNECT mesh-node1.3xd.eu:47480 HTTP/1.1"])
        await failsWith(.authRequired) { try await NetProxy.connect(ProxyConfig(type: .http, host: "127.0.0.1", port: proxy.port), host: "x.example", port: 80, timeout: 5) }
        let ok = await NetProxy.test(c, host: "mesh-node1.3xd.eu", port: 47480, timeout: 5)
        guard case .ok = ok else { return XCTFail("\(ok)") }
    }

    func testHttpConnectWithIpv6Target() async throws {
        let proxy = try await TestProxy.start(.http())
        defer { proxy.stop() }
        try await assertEcho(try await NetProxy.connect(ProxyConfig(type: .http, host: "127.0.0.1", port: proxy.port), host: "2001:db8::1", port: 443, timeout: 5))
        XCTAssertEqual(proxy.requestLines, ["CONNECT [2001:db8::1]:443 HTTP/1.1"])
    }

    /// Ende zu Ende: Ada geht über einen SOCKS5-Proxy zum Node (unter einem Namen – den löst erst der Proxy auf), Bob direkt.
    /// Steuerverbindung, Tunnel und Postfach laufen über den Proxy; ohne Proxy (abgeschaltet) bricht nichts direkt durch.
    func testMessengerReachesNodeOnlyThroughProxy() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let proxy = try await TestProxy.start(.socks5(forward: Int(port)))
        defer { proxy.stop() }
        NetProxy.update(ProxyConfig(type: .socks5, host: "127.0.0.1", port: proxy.port))
        let policy = MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5)
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: ["node.invalid:\(port)"], allowLocalNodes: true, mailbox: policy))
        let b = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true, mailbox: policy))
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await a.setContactNodesEnabled(false)
        await b.setContactNodesEnabled(false)
        await a.start()
        await b.start()
        try await eventually("Ada über den Proxy am Node") { await a.connectionStatus().nodes == ["node.invalid:\(port)"] }
        XCTAssertTrue(proxy.targets.contains("node.invalid:\(port)"))
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        let id = try await a.sendText("Durch den Proxy", to: b.myKey)
        try await eventually("bei Bob") { await b.messages(chat: a.myKey).contains { $0.id == id } }
        try await eventually("✓✓") { await a.status(id, chat: b.myKey) == .delivered }
        XCTAssertGreaterThan(proxy.targets.count, 1, "Tunnel ebenfalls über den Proxy")
        XCTAssertNil(NetProxy.lastFailure)
        // Proxy weg: Ada verliert den Node und geht nicht direkt (der Name ist ohnehin nur über den Proxy auflösbar).
        proxy.stop()
        await a.proxyChanged()
        try await eventually("ohne Proxy kein Node") { await a.connectionStatus().nodes.isEmpty }
        try await eventually("Proxy nicht erreichbar") { NetProxy.lastFailure == .unreachable }
        await a.stop()
        await b.stop()
    }

    func testUrlSessionGetsProxyWithoutFailover() throws {
        XCTAssertTrue(NetProxy.proxyConfigurations(nil).isEmpty)
        let configs = NetProxy.proxyConfigurations(ProxyConfig(type: .socks5, host: "127.0.0.1", port: 9050, user: "a", password: "b"))
        XCTAssertEqual(configs.count, 1)
        XCTAssertFalse(configs[0].allowFailover)
    }

    /// Linkvorschau über den Proxy (Transport/ProxiedPage.swift): Open Graph vor <title>, Attribute in beliebiger Reihenfolge.
    func testProxiedPagePreviewParsing() {
        let html = """
            <html><head><title> Seite &amp; mehr </title>
            <meta content='Ein &quot;Titel&quot;' property="og:title">
            <META NAME="twitter:image" CONTENT="/bild.png"></head></html>
            """
        XCTAssertEqual(ProxiedPage.meta(html, "og:title"), "Ein \"Titel\"")
        XCTAssertEqual(ProxiedPage.meta(html, "twitter:image"), "/bild.png")
        XCTAssertNil(ProxiedPage.meta(html, "og:image"))
        XCTAssertEqual(ProxiedPage.titleTag(html), "Seite & mehr")
        XCTAssertNil(ProxiedPage.titleTag("<p>kein Titel</p>"))
    }

    // ---------------------------------------------------------------- Hilfen

    private func assertEcho(_ s: TCPStream) async throws {
        defer { s.close() }
        s.send(Data("ping".utf8))
        let back = try await s.read(exactly: 4)
        XCTAssertEqual(String(decoding: back, as: UTF8.self), "ping")
    }

    private func failsWith(_ failure: ProxyFailure, file: StaticString = #filePath, line: UInt = #line, _ operation: () async throws -> TCPStream) async {
        do {
            let s = try await operation()
            s.close()
            XCTFail("kein Fehler", file: file, line: line)
        } catch let e as ProxyError {
            XCTAssertEqual(e.failure, failure, e.message, file: file, line: line)
        } catch {
            XCTFail("\(error)", file: file, line: line)
        }
    }
}

/// Ein Proxy für die Tests: nimmt eine Verbindung nach der anderen an, spricht SOCKS5 bzw. HTTP CONNECT und spiegelt danach alles
/// zurück (wie TestSocks5/TestHttpProxy in NetProxyTest der App).
final class TestProxy: @unchecked Sendable {
    enum Kind {
        /// [forward]: statt zu spiegeln an 127.0.0.1:[forward] weiterreichen (ein Node auf diesem Rechner, gleich welcher Name).
        case socks5(user: String? = nil, password: String? = nil, reply: UInt8 = 0, forward: Int? = nil)
        case http(user: String? = nil, password: String? = nil, greeting: Data = Data())
    }

    private let listener: NWListener
    private let kind: Kind
    private let lock = NSLock()
    private var _targets = [String]()
    private var _methods = [Int]()
    private var _requestLines = [String]()
    private(set) var port = 0

    var targets: [String] { lock.withLock { _targets } }
    var methods: [Int] { lock.withLock { _methods } }
    var requestLines: [String] { lock.withLock { _requestLines } }

    private init(kind: Kind) throws {
        self.kind = kind
        listener = try NWListener(using: .tcp, on: .any)
    }

    static func start(_ kind: Kind) async throws -> TestProxy {
        let p = try TestProxy(kind: kind)
        p.listener.newConnectionHandler = { [weak p] connection in
            guard let p else { return connection.cancel() }
            Task { await p.serve(connection) }
        }
        let queue = DispatchQueue(label: "meshup.test.proxy")
        let port: UInt16 = try await withCheckedThrowingContinuation { c in
            let once = OnceFlag()
            p.listener.stateUpdateHandler = { [weak p] state in
                switch state {
                case .ready: if once.set() { c.resume(returning: p?.listener.port?.rawValue ?? 0) }
                case .failed(let e): if once.set() { c.resume(throwing: e) }
                default: break
                }
            }
            p.listener.start(queue: queue)
        }
        p.port = Int(port)
        return p
    }

    func stop() { listener.cancel() }

    private func serve(_ connection: NWConnection) async {
        guard let s = try? await TCPStream.accept(connection, timeout: 5) else { return }
        defer { s.close() }
        do {
            switch kind {
            case let .socks5(user, password, reply, forward):
                let head = try await s.read(exactly: 2)
                let offered = [UInt8](try await s.read(exactly: Int(head[1])))
                let method: UInt8 = user != nil ? (offered.contains(2) ? 2 : 0xff) : 0
                lock.withLock { _methods.append(Int(method)) }
                s.send(Data([5, method]))
                if method == 0xff { return await drain(s) }
                if method == 2 {
                    _ = try await s.read(exactly: 1)
                    let u = String(decoding: try await s.read(exactly: Int(try await s.read(exactly: 1)[0])), as: UTF8.self)
                    let p = String(decoding: try await s.read(exactly: Int(try await s.read(exactly: 1)[0])), as: UTF8.self)
                    let ok = u == user && p == password
                    s.send(Data([1, ok ? 0 : 1]))
                    if !ok { return await drain(s) }
                }
                let request = try await s.read(exactly: 4)
                let host: String
                switch request[3] {
                case 1: host = [UInt8](try await s.read(exactly: 4)).map(String.init).joined(separator: ".")
                case 3: host = String(decoding: try await s.read(exactly: Int(try await s.read(exactly: 1)[0])), as: UTF8.self)
                default: host = "?"
                }
                let portBytes = try await s.read(exactly: 2)
                lock.withLock { _targets.append("\(host):\(Int(portBytes[0]) << 8 | Int(portBytes[1]))") }
                s.send(Data([5, reply, 0, 1, 0, 0, 0, 0, 0, 0]))
                if reply != 0 { return await drain(s) }
                if let forward {
                    let up = try await TCPStream.connect(host: "127.0.0.1", port: forward)
                    defer { up.close() }
                    let back = Task { while let b = try? await up.read(exactly: 1) { s.send(b) }; s.close() }
                    defer { back.cancel() }
                    while let b = try? await s.read(exactly: 1) { up.send(b) }
                    return
                }
            case let .http(user, password, greeting):
                var head = Data()
                while !(head.count >= 4 && Array(head.suffix(4)) == [13, 10, 13, 10]) { head.append(try await s.read(exactly: 1)) }
                let lines = String(decoding: head, as: UTF8.self).components(separatedBy: "\r\n")
                lock.withLock { _requestLines.append(lines[0]) }
                if let user, let password {
                    let expected = "Proxy-Authorization: Basic " + Data("\(user):\(password)".utf8).base64EncodedString()
                    guard lines.contains(expected) else {
                        s.send(Data("HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n".utf8))
                        return await drain(s)
                    }
                }
                s.send(Data("HTTP/1.1 200 Connection established\r\n\r\n".utf8) + greeting)
            }
            // Danach spiegeln, bis die Gegenseite schließt.
            while true { s.send(try await s.read(exactly: 1)) }
        } catch {
            return
        }
    }

    /// Nach einer Absage offen bleiben, bis der Client schließt – sofortiges Schließen könnte die Antwort verwerfen.
    private func drain(_ s: TCPStream) async {
        while (try? await s.read(exactly: 1)) != nil {}
    }
}
