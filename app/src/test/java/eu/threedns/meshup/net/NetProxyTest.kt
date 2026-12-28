package eu.threedns.meshup.net

import eu.threedns.meshup.mesh.transport.TcpTransport
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class NetProxyTest {
    @After
    fun reset() = NetProxy.update(null)

    // ---------------------------------------------------------------- Angabe als URL

    @Test
    fun parsesAndWritesUrls() {
        val c = ProxyConfig.parse("socks5://anna:p%40ss%3Aw%C3%B6rd@127.0.0.1:9050")!!
        assertEquals(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", 9050, "anna", "p@ss:wörd"), c)
        assertEquals(c, ProxyConfig.parse(c.toUrl()))
        assertEquals(ProxyType.SOCKS5, ProxyConfig.parse("socks5h://proxy.example:1080")?.type)
        assertEquals(ProxyConfig(ProxyType.HTTP, "::1", 8080), ProxyConfig.parse("http://[::1]:8080"))
        assertEquals("http://[::1]:8080", ProxyConfig(ProxyType.HTTP, "::1", 8080).toUrl())
        assertEquals(ProxyConfig(ProxyType.HTTP, "proxy", 3128, "u", ""), ProxyConfig.parse("http://u@proxy:3128/"))
    }

    @Test
    fun rejectsIncompleteUrls() {
        assertNull("ohne Port", ProxyConfig.parse("socks5://127.0.0.1"))
        assertNull("Port 0", ProxyConfig.parse("socks5://127.0.0.1:0"))
        assertNull("falsche Art", ProxyConfig.parse("ftp://127.0.0.1:21"))
        assertNull("https-Proxy nicht unterstützt", ProxyConfig.parse("https://proxy:443"))
        assertNull("Pfad", ProxyConfig.parse("http://proxy:8080/pfad"))
        assertNull("kaputte Kodierung", ProxyConfig.parse("socks5://a%zz@proxy:1080"))
        assertFalse(ProxyConfig.validHost("pro xy"))
        assertFalse(ProxyConfig.validHost(""))
        assertTrue(ProxyConfig.validHost("abc.onion"))
    }

    @Test
    fun credentialsAndBrokenSettings() {
        assertTrue(ProxyConfig.validCredential("p@ss:wörd !~"))
        assertTrue(ProxyConfig.validCredential(""))
        assertFalse("Steuerzeichen", ProxyConfig.validCredential("a\nb"))
        assertFalse("zu lang", ProxyConfig.validCredential("ä".repeat(128)))
        assertTrue(ProxyPrefs(true, ProxyType.SOCKS5, "127.0.0.1", 9050, "anna", "pässwort").complete)
        assertFalse(ProxyPrefs(true, ProxyType.SOCKS5, "127.0.0.1", 9050, "anna", "a\nb").complete)
        // Eingeschaltet, aber ungültig: trotzdem Proxy (scheitert) – nie still direkt.
        val broken = ProxyPrefs(true, ProxyType.SOCKS5, "127.0.0.1", 9050, "anna", "a\nb").active!!
        failsWith(ProxyFailure.AUTH_FAILED) { NetProxy.connect(broken, "x.example", 80, 1000) }
        failsWith(ProxyFailure.UNREACHABLE) { NetProxy.connect(ProxyPrefs(true).active!!, "x.example", 80, 1000) }
        assertNull(ProxyPrefs(false, ProxyType.SOCKS5, "127.0.0.1", 9050).active)
    }

    @Test
    fun labelHasNoPassword() {
        val c = ProxyConfig(ProxyType.SOCKS5, "10.0.0.1", 1080, "anna", "geheim")
        assertEquals("SOCKS5 · 10.0.0.1:1080", c.label)
        assertFalse("geheim" in c.toString())
    }

    // ---------------------------------------------------------------- Lokale Ziele

    @Test
    fun localLiteralsStayDirect() {
        for (h in listOf("localhost", "127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.178.20", "169.254.1.1", "100.64.0.1", "100.127.1.1", "::1", "fe80::1", "fd12:3456::1", "::ffff:10.0.0.1", "[::1]")) {
            assertTrue(h, NetProxy.isLocalLiteral(h))
        }
        for (h in listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:db8::1", "mesh-node1.3xd.eu", "abc.onion", "10.example")) {
            assertFalse(h, NetProxy.isLocalLiteral(h))
        }
        val c = ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", 9050)
        assertNull(NetProxy.forHost("192.168.1.5", c))
        assertEquals(c, NetProxy.forHost("mesh-node1.3xd.eu", c))
        assertNull(NetProxy.forHost("mesh-node1.3xd.eu", null))
    }

    @Test
    fun ipLiteralsWithoutDns() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), NetProxy.ipLiteral("1.2.3.4"))
        assertNull(NetProxy.ipLiteral("1.2.3.256"))
        assertNull(NetProxy.ipLiteral("example.com"))
        assertNull(NetProxy.ipLiteral("cafe.example"))
        assertEquals(16, NetProxy.ipLiteral("2001:db8::1")?.size)
    }

    // ---------------------------------------------------------------- SOCKS5

    @Test
    fun socks5SendsHostnameAndTunnels() {
        TestSocks5().use { proxy ->
            val c = ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", proxy.port)
            NetProxy.connect(c, "mesh-node1.3xd.eu", 47480, 5000).use { s -> assertEcho(s) }
            assertEquals(listOf("mesh-node1.3xd.eu:47480"), proxy.targets)
            assertEquals(listOf(0), proxy.methods)
        }
    }

    @Test
    fun socks5WithLogin() {
        TestSocks5(user = "anna", password = "p@ss").use { proxy ->
            val c = ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", proxy.port, "anna", "p@ss")
            NetProxy.connect(c, "1.2.3.4", 80, 5000).use { s -> assertEcho(s) }
            assertEquals(listOf("1.2.3.4:80"), proxy.targets)
            assertEquals(listOf(2), proxy.methods)
            failsWith(ProxyFailure.AUTH_FAILED) { NetProxy.connect(c.copy(password = "falsch"), "x.example", 80, 5000) }
            failsWith(ProxyFailure.AUTH_REQUIRED) { NetProxy.connect(c.copy(user = "", password = ""), "x.example", 80, 5000) }
        }
    }

    @Test
    fun socks5TargetRefused() {
        TestSocks5(reply = 5).use { proxy ->
            failsWith(ProxyFailure.TARGET_FAILED) { NetProxy.connect(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", proxy.port), "x.example", 1, 5000) }
        }
    }

    @Test
    fun wrongTypeIsProtocolError() {
        TestHttpProxy().use { proxy ->
            failsWith(ProxyFailure.PROTOCOL) { NetProxy.connect(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", proxy.port), "x.example", 80, 2000) }
        }
    }

    @Test
    fun unreachableProxyNeverGoesDirect() {
        val port = ServerSocket(0).use { it.localPort } // jetzt frei
        failsWith(ProxyFailure.UNREACHABLE) { NetProxy.connect(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", port), "127.0.0.1", 80, 2000) }
    }

    // ---------------------------------------------------------------- HTTP CONNECT

    @Test
    fun httpConnectTunnelsWithoutLosingBytes() {
        TestHttpProxy(user = "anna", password = "pw", greeting = "hallo".toByteArray()).use { proxy ->
            val c = ProxyConfig(ProxyType.HTTP, "127.0.0.1", proxy.port, "anna", "pw")
            NetProxy.connect(c, "mesh-node1.3xd.eu", 47480, 5000).use { s ->
                // Was der Proxy direkt hinter seine Antwort schreibt, gehört schon zum Tunnel.
                assertEquals("hallo", String(DataInputStream(s.getInputStream()).let { d -> ByteArray(5).also { d.readFully(it) } }))
                assertEcho(s)
            }
            assertEquals(listOf("CONNECT mesh-node1.3xd.eu:47480 HTTP/1.1"), proxy.requestLines)
            failsWith(ProxyFailure.AUTH_FAILED) { NetProxy.connect(c.copy(password = "falsch"), "x.example", 443, 5000) }
            failsWith(ProxyFailure.AUTH_REQUIRED) { NetProxy.connect(c.copy(user = "", password = ""), "x.example", 443, 5000) }
        }
    }

    @Test
    fun httpConnectIpv6Target() {
        TestHttpProxy().use { proxy ->
            NetProxy.connect(ProxyConfig(ProxyType.HTTP, "127.0.0.1", proxy.port), "2001:db8::1", 443, 5000).close()
            assertEquals(listOf("CONNECT [2001:db8::1]:443 HTTP/1.1"), proxy.requestLines)
        }
    }

    // ---------------------------------------------------------------- HttpURLConnection

    @Test
    fun urlConnectionGoesThroughHttpProxy() {
        // Ein Proxy, der nach 407 die Verbindung schließt (wie tinyproxy) – die Weiche meldet sich gleich mit an.
        TestHttpProxy(user = "anna", password = "pässwort", http = true).use { proxy ->
            NetProxy.update(ProxyConfig(ProxyType.HTTP, "127.0.0.1", proxy.port, "anna", "pässwort"))
            // .invalid lässt sich nicht auflösen: Klappt der Abruf, hat nur der Proxy den Namen gesehen.
            val conn = NetProxy.open(URI("http://seite.invalid/a").toURL()) as HttpURLConnection
            assertEquals(200, conn.responseCode)
            assertEquals("ok", conn.inputStream.readBytes().decodeToString())
            assertEquals(listOf("CONNECT seite.invalid:80 HTTP/1.1"), proxy.requestLines)
        }
    }

    @Test
    fun urlConnectionGoesThroughSocks5WithLogin() {
        TestSocks5(user = "anna", password = "pässwort", http = true).use { proxy ->
            NetProxy.update(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", proxy.port, "anna", "pässwort"))
            val conn = NetProxy.open(URI("http://seite.invalid/b").toURL()) as HttpURLConnection
            assertEquals(200, conn.responseCode)
            assertEquals(listOf("seite.invalid:80"), proxy.targets)
        }
    }

    @Test
    fun urlConnectionFailsWhenProxyIsDown() {
        val port = ServerSocket(0).use { it.localPort }
        NetProxy.update(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", port))
        val conn = NetProxy.open(URI("http://seite.invalid/c").toURL()) as HttpURLConnection
        conn.connectTimeout = 5000
        try {
            conn.responseCode
            fail("ohne Proxy darf nichts ankommen")
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun localBridgeOnlyForThisProcess() {
        NetProxy.update(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", 9))
        val address = LocalSocks.proxy().address() as java.net.InetSocketAddress
        assertTrue(address.address.isLoopbackAddress)
        // Ohne Anmeldung: abgelehnt.
        Socket(address.address, address.port).use { s ->
            s.getOutputStream().write(byteArrayOf(5, 1, 0))
            val r = ByteArray(2).also { DataInputStream(s.getInputStream()).readFully(it) }
            assertEquals(0xff, r[1].toInt() and 0xff)
        }
        // Falsche Zugangsdaten: abgelehnt.
        Socket(address.address, address.port).use { s ->
            val out = s.getOutputStream()
            val inp = DataInputStream(s.getInputStream())
            out.write(byteArrayOf(5, 1, 2))
            inp.readFully(ByteArray(2))
            out.write(byteArrayOf(1, 1, 'x'.code.toByte(), 1, 'y'.code.toByte()))
            val r = ByteArray(2).also { inp.readFully(it) }
            assertEquals(1, r[1].toInt())
        }
        // Zugangsdaten nur für die Weiche selbst.
        assertNull(LocalSocks.credentials("SOCKS5", "127.0.0.1", address.port + 1))
        assertNull(LocalSocks.credentials("http", "127.0.0.1", address.port))
        assertNull(LocalSocks.credentials("SOCKS5", "8.8.8.8", address.port))
        assertTrue(LocalSocks.credentials("SOCKS5", "127.0.0.1", address.port) != null)
        // Proxy aus: Weiche zu.
        NetProxy.update(null)
        assertNull(NetProxy.javaProxy())
        try {
            Socket(address.address, address.port).close()
            fail("Weiche lauscht noch")
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun urlConnectionToLocalAddressStaysDirect() {
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) { server.accept().use { s -> readHead(s.getInputStream()); s.getOutputStream().write(OK) } }
            // Ein Proxy, den es nicht gibt – lokale Ziele gehen trotzdem.
            NetProxy.update(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", 1))
            val conn = NetProxy.open(URI("http://127.0.0.1:${server.localPort}/").toURL()) as HttpURLConnection
            assertEquals(200, conn.responseCode)
        }
    }

    // ---------------------------------------------------------------- Feste Adressen (TcpTransport)

    @Test
    fun fixedAddressesGoThroughTheProxyUnlessLocal() {
        TestSocks5().use { proxy ->
            NetProxy.update(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", proxy.port))
            // Name und öffentliche Adresse: über den Proxy, ohne eigene Namensauflösung (.invalid löst nie auf).
            TcpTransport.openFixed("handy.invalid", 47474).use { assertEcho(it) }
            TcpTransport.openFixed("203.0.113.5", 47474).use { assertEcho(it) }
            assertEquals(listOf("handy.invalid:47474", "203.0.113.5:47474"), proxy.targets)
            // Lokal (WLAN, VPN): weiter direkt.
            ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
                TcpTransport.openFixed("127.0.0.1", server.localPort).close()
            }
            assertEquals(2, proxy.targets.size)
        }
        // Proxy weg: scheitert, statt direkt zu gehen.
        val port = ServerSocket(0).use { it.localPort }
        NetProxy.update(ProxyConfig(ProxyType.SOCKS5, "127.0.0.1", port))
        failsWith(ProxyFailure.UNREACHABLE) { TcpTransport.openFixed("203.0.113.5", 47474) }
    }

    /** mDNS-Antworten gibt irgendwer im WLAN: Mit Proxy zählen daraus nur lokale Adressen. */
    @Test
    fun discoveredAddressesMustBeLocalBehindAProxy() {
        val public = InetAddress.getByName("203.0.113.5")
        val lan = InetAddress.getByName("192.168.1.20")
        val linkLocal = InetAddress.getByName("fe80::1")
        assertEquals(public, TcpTransport.lanAddress(listOf(linkLocal, public, lan), proxied = false))
        assertEquals(lan, TcpTransport.lanAddress(listOf(linkLocal, public, lan), proxied = true))
        assertEquals(linkLocal, TcpTransport.lanAddress(listOf(public, linkLocal), proxied = true))
        assertNull(TcpTransport.lanAddress(listOf(public, InetAddress.getByName("2001:db8::1")), proxied = true))
    }

    // ---------------------------------------------------------------- Hilfen

    private fun assertEcho(s: Socket) {
        s.getOutputStream().apply { write("ping".toByteArray()); flush() }
        val back = ByteArray(4)
        DataInputStream(s.getInputStream()).readFully(back)
        assertEquals("ping", String(back))
    }

    private fun failsWith(failure: ProxyFailure, block: () -> Unit) {
        try {
            block()
            fail("erwartet: $failure")
        } catch (e: ProxyException) {
            assertEquals(e.message, failure, e.failure)
        }
    }

    /** SOCKS5-Testproxy: merkt sich Anmeldeart und Ziele; danach Echo bzw. eine kleine HTTP-Antwort ([http]). */
    private class TestSocks5(val user: String? = null, val password: String? = null, val reply: Int = 0, val http: Boolean = false) : AutoCloseable {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port = server.localPort
        val targets = CopyOnWriteArrayList<String>()
        val methods = CopyOnWriteArrayList<Int>()

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { s.use { serve(it) } } }
                }
            }
        }

        private fun serve(s: Socket) {
            val inp = DataInputStream(s.getInputStream())
            val out = s.getOutputStream()
            check(inp.readUnsignedByte() == 5)
            val offered = ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }.map { it.toInt() }
            if (user != null) {
                if (2 !in offered) return out.write(byteArrayOf(5, 0xff.toByte()))
                out.write(byteArrayOf(5, 2))
                methods += 2
                check(inp.readUnsignedByte() == 1)
                val u = String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) })
                val p = String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }, Charsets.UTF_8)
                if (u != user || p != password) return out.write(byteArrayOf(1, 1))
                out.write(byteArrayOf(1, 0))
            } else {
                out.write(byteArrayOf(5, 0))
                methods += 0
            }
            check(inp.readUnsignedByte() == 5 && inp.readUnsignedByte() == 1)
            inp.readUnsignedByte()
            val host = when (inp.readUnsignedByte()) {
                1 -> ByteArray(4).also { inp.readFully(it) }.joinToString(".") { (it.toInt() and 0xff).toString() }
                3 -> String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) })
                else -> InetAddress.getByAddress(ByteArray(16).also { inp.readFully(it) }).hostAddress
            }
            val port = inp.readUnsignedShort()
            targets += "$host:$port"
            out.write(byteArrayOf(5, reply.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
            if (reply != 0) return
            if (http) {
                readHead(inp)
                out.write(OK)
            } else {
                echo(inp, out)
            }
        }

        override fun close() = server.close()
    }

    /** HTTP-Testproxy: CONNECT mit Echo dahinter, absolute GETs mit „ok“; Anmeldung per Basic, wenn [user] gesetzt. */
    private class TestHttpProxy(val user: String? = null, val password: String? = null, val greeting: ByteArray = ByteArray(0), val http: Boolean = false) : AutoCloseable {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port = server.localPort
        val requestLines = CopyOnWriteArrayList<String>()

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { s.use { serve(it) } } }
                }
            }
        }

        private fun serve(s: Socket) {
            val inp = s.getInputStream()
            val out = s.getOutputStream()
            while (true) {
                val head = readHead(inp)
                val line = head.substringBefore("\r\n")
                requestLines += line
                val auth = Regex("(?im)^Proxy-Authorization: Basic (.+)$").find(head)?.groupValues?.get(1)?.trim()
                val expected = user?.let { Base64.getEncoder().encodeToString("$it:$password".toByteArray(Charsets.UTF_8)) }
                if (expected != null && auth != expected) {
                    // Wie tinyproxy: nach 407 ist die Verbindung zu.
                    out.write("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"test\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                if (line.startsWith("CONNECT ")) {
                    out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray() + greeting)
                    out.flush()
                    if (http) {
                        readHead(inp)
                        out.write(OK)
                        out.flush()
                    } else {
                        echo(inp, out)
                    }
                } else {
                    out.write(OK)
                    out.flush()
                }
                return
            }
        }

        override fun close() = server.close()
    }

    companion object {
        private val OK = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray()

        private fun echo(inp: InputStream, out: OutputStream) {
            val buf = ByteArray(1024)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) return
                out.write(buf, 0, n)
                out.flush()
            }
        }

        private fun readHead(inp: InputStream): String {
            val sb = StringBuilder()
            while (!sb.endsWith("\r\n\r\n")) {
                val b = inp.read()
                if (b < 0) break
                sb.append(b.toChar())
            }
            return sb.toString()
        }
    }
}
