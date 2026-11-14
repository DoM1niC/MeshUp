package eu.threedns.meshup.net

import android.util.Log
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Lokale SOCKS5-Weiche für HttpURLConnection und Bibliotheken mit java.net.Proxy (osmdroid): Sie hören auf 127.0.0.1 (Port
 * zufällig) und reichen jede Verbindung über [NetProxy.connect] an den eingestellten Proxy weiter.
 *
 * Warum nicht gleich java.net.Proxy auf den echten Proxy: Androids HttpURLConnection (OkHttp 2.x) versucht die Anmeldung beim
 * HTTP-Proxy nach „407“ auf derselben Verbindung – schließt der Proxy sie (tinyproxy u. a.), scheitert jeder Abruf. Und Java
 * schickt SOCKS-Zugangsdaten als Latin-1, [NetProxy.connect] als UTF-8. So gehen alle Wege durch denselben Code: gleiche
 * Anmeldung, DNS beim Proxy, gleiche Fehler – und nie direkt (ohne Proxy lehnt die Weiche ab).
 *
 * Andere Apps auf dem Gerät können die Weiche nicht nutzen: Sie verlangt SOCKS5-Zugangsdaten, die nur dieser Prozess kennt
 * (zufällig je Start; HttpURLConnection holt sie beim [NetProxy]-Authenticator).
 */
internal object LocalSocks {
    private const val TAG = "LocalSocks"
    private const val HANDSHAKE_TIMEOUT_MS = 15_000
    private const val CONNECT_TIMEOUT_MS = 15_000

    private val random = SecureRandom()
    private val user = token(12)
    private val password = token(24)

    @Volatile
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null

    /** java.net.Proxy auf die Weiche (startet sie bei Bedarf). Ziel bleibt unaufgelöst: der Name geht weiter an den Proxy. */
    fun proxy(): Proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(InetAddress.getLoopbackAddress(), port()))

    @Synchronized
    private fun port(): Int {
        server?.takeUnless { it.isClosed }?.let { return it.localPort }
        val s = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val p = Executors.newCachedThreadPool { r -> Thread(r, "LocalSocks").apply { isDaemon = true } }
        server = s
        pool = p
        p.execute {
            while (!s.isClosed) {
                val client = try {
                    s.accept()
                } catch (e: IOException) {
                    break
                }
                runCatching { p.execute { serve(client, p) } }.onFailure { runCatching { client.close() } }
            }
        }
        return s.localPort
    }

    /** Weiche schließen (Proxy aus): kein offener Port mehr; laufende Tunnel enden mit ihren Verbindungen. */
    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        pool?.shutdown()
        pool = null
    }

    /** Zugangsdaten für die Weiche – nur, wenn wirklich sie fragt (SOCKS5 auf ihrem Port, Loopback). */
    fun credentials(protocol: String?, host: String?, port: Int): PasswordAuthentication? {
        val s = server ?: return null
        if (!protocol.equals("SOCKS5", ignoreCase = true) || port != s.localPort) return null
        val loopback = host == null || host == "localhost" || runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
        if (!loopback) return null
        return PasswordAuthentication(user, password.toCharArray())
    }

    private fun serve(client: Socket, pool: ExecutorService) {
        var upstream: Socket? = null
        var handedOff = false
        try {
            client.soTimeout = HANDSHAKE_TIMEOUT_MS
            client.tcpNoDelay = true
            val inp = DataInputStream(client.getInputStream())
            val out = client.getOutputStream()
            if (inp.readUnsignedByte() != 5) return
            val methods = ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }
            if (2.toByte() !in methods) {
                out.write(byteArrayOf(5, 0xff.toByte()))
                return
            }
            out.write(byteArrayOf(5, 2))
            out.flush()
            if (inp.readUnsignedByte() != 1) return
            val u = ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }
            val p = ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }
            // Beide vergleichen (ohne Abkürzung), damit die Antwortzeit nichts über einen Teil verrät.
            val okUser = MessageDigest.isEqual(u, user.toByteArray())
            val okPassword = MessageDigest.isEqual(p, password.toByteArray())
            if (!(okUser and okPassword)) {
                out.write(byteArrayOf(1, 1))
                return
            }
            out.write(byteArrayOf(1, 0))
            out.flush()
            if (inp.readUnsignedByte() != 5) return
            val cmd = inp.readUnsignedByte()
            inp.readUnsignedByte()
            val host = when (inp.readUnsignedByte()) {
                1 -> InetAddress.getByAddress(ByteArray(4).also { inp.readFully(it) }).hostAddress!!
                4 -> InetAddress.getByAddress(ByteArray(16).also { inp.readFully(it) }).hostAddress!!
                3 -> String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }, Charsets.US_ASCII)
                else -> return reply(out, 8)
            }
            val port = inp.readUnsignedShort()
            if (cmd != 1) return reply(out, 7)
            // Ohne Proxy (inzwischen ausgeschaltet) nie direkt.
            val config = NetProxy.current ?: return reply(out, 2)
            upstream = try {
                NetProxy.connect(config, host, port, CONNECT_TIMEOUT_MS)
            } catch (e: ProxyException) {
                Log.d(TAG, "Über den Proxy nach $host:$port gescheitert: ${e.message}")
                return reply(out, if (e.failure == ProxyFailure.TARGET_FAILED) 4 else 1)
            }
            reply(out, 0)
            client.soTimeout = 0
            val up = upstream
            // Nimmt der Pool nichts mehr an (Proxy gerade ausgeschaltet, stop()), schließt finally beide Seiten.
            pool.execute { pump(up.getInputStream(), client.getOutputStream(), client, up) }
            handedOff = true // ab hier schließt pump beide Seiten
            pump(inp, up.getOutputStream(), up, client)
        } catch (e: Exception) {
            Log.d(TAG, "Weiche: ${e.message}")
        } finally {
            if (!handedOff) {
                runCatching { upstream?.close() }
                runCatching { client.close() }
            }
        }
    }

    private fun reply(out: OutputStream, code: Int) {
        out.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
        out.flush()
    }

    /** Eine Richtung kopieren; am Ende beide Seiten schließen (die andere Richtung endet damit auch). */
    private fun pump(from: InputStream, to: OutputStream, vararg close: Socket) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                to.write(buf, 0, n)
                to.flush()
            }
        } catch (_: IOException) {
        } finally {
            close.forEach { runCatching { it.close() } }
        }
    }

    private fun token(bytes: Int): String = ByteArray(bytes).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
}
