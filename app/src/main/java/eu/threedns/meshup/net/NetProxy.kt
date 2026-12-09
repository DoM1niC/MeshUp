package eu.threedns.meshup.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLConnection
import java.util.Base64

/** Art des Proxys: SOCKS5 (RFC 1928, Anmeldung RFC 1929) oder HTTP mit CONNECT. */
enum class ProxyType(val scheme: String) {
    SOCKS5("socks5"),
    HTTP("http"),
}

/**
 * Ein Proxy für alle Internet-Verbindungen der App (siehe [NetProxy]). [user] leer = ohne Anmeldung. Als Text gilt dieselbe
 * Form wie am Computer, am Gateway und in der Bridge: `socks5://[user[:pass]@]host:port` bzw. `http://…`.
 */
data class ProxyConfig(
    val type: ProxyType,
    val host: String,
    val port: Int,
    val user: String = "",
    val password: String = "",
) {
    val hasAuth: Boolean get() = user.isNotEmpty()

    /** Für Anzeigen, ohne Zugangsdaten: „SOCKS5 · 127.0.0.1:9050“. */
    val label: String get() = "${if (type == ProxyType.SOCKS5) "SOCKS5" else "HTTP"} · ${bracketed(host)}:$port"

    /** Als URL (Zugangsdaten prozentkodiert). */
    fun toUrl(): String {
        val auth = if (hasAuth) encode(user) + (if (password.isNotEmpty()) ":" + encode(password) else "") + "@" else ""
        return "${type.scheme}://$auth${bracketed(host)}:$port"
    }

    /** Ohne Passwort – für Logs. */
    override fun toString(): String = "ProxyConfig($label${if (hasAuth) ", mit Anmeldung" else ""})"

    companion object {
        /** `socks5://…`, `socks5h://…` (dasselbe: DNS immer beim Proxy) oder `http://…`; ohne Port bzw. sonst ungültig → null. */
        fun parse(text: String): ProxyConfig? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            val type = when (uri.scheme?.lowercase()) {
                "socks5", "socks5h", "socks" -> ProxyType.SOCKS5
                "http" -> ProxyType.HTTP
                else -> return null
            }
            if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
            val host = uri.host?.removeSurrounding("[", "]") ?: return null
            if (!validHost(host) || uri.port !in 1..65535) return null
            val info = uri.rawUserInfo.orEmpty()
            val user = decode(info.substringBefore(':'))
            val password = if (':' in info) decode(info.substringAfter(':')) else ""
            if (user == null || password == null) return null
            return ProxyConfig(type, host, uri.port, user, password)
        }

        /** Nutzername bzw. Passwort: höchstens 255 Byte (UTF-8, wie SOCKS5 es zulässt), ohne Steuerzeichen. */
        fun validCredential(s: String): Boolean = s.toByteArray(Charsets.UTF_8).size <= 255 && s.none { it.isISOControl() }

        /** Rechnername oder IP-Adresse (IPv6 ohne Klammern), ohne Leer- und Sonderzeichen. */
        fun validHost(host: String): Boolean {
            if (host.isEmpty() || host.length > 253) return false
            if (':' in host) return NetProxy.ipLiteral(host) != null
            return host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' } && !host.startsWith('.') && !host.startsWith('-')
        }

        private fun bracketed(host: String) = if (':' in host) "[$host]" else host

        private const val UNRESERVED = "-._~"

        private fun encode(s: String): String = buildString {
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in UNRESERVED)) append(c.toChar()) else append("%%%02X".format(c))
            }
        }

        private fun decode(s: String): String? {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%') {
                    if (i + 2 >= s.length) return null
                    out.write(s.substring(i + 1, i + 3).toIntOrNull(16) ?: return null)
                    i += 3
                } else {
                    out.write(c.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}

/** Warum der Weg über den Proxy scheiterte – die Oberfläche macht daraus einen Satz. */
enum class ProxyFailure {
    /** Proxy selbst nicht erreichbar (Adresse, Port, Netz). */
    UNREACHABLE,
    /** Proxy verlangt eine Anmeldung, es ist aber keine eingetragen. */
    AUTH_REQUIRED,
    /** Nutzername oder Passwort abgelehnt. */
    AUTH_FAILED,
    /** Proxy erreichbar, aber er kommt nicht zum Ziel bzw. verweigert es. */
    TARGET_FAILED,
    /** Antwort passt nicht zum Protokoll (falsche Art eingestellt?). */
    PROTOCOL,
}

class ProxyException(val failure: ProxyFailure, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Proxy für alles, was die App ins Internet schickt: Mesh-Nodes (eigene und Gast-Nodes, Steuer- und Datenverbindungen),
 * Linkvorschauen, Kartenkacheln, App-Updates, Weckrufe an Push-Adressen, Modell-Downloads und die Anmelde-WebView der Netze
 * ([WebViewProxy]). Ist einer eingestellt ([current]), geht nichts davon direkt – scheitert der Proxy, scheitert die Verbindung
 * (nie still am Proxy vorbei). Das Ziel geht als Name an den Proxy: kein DNS auf dem Gerät, .onion-Adressen gehen über Tor.
 *
 * Direkt bleiben die lokalen Wege: WLAN-Direktverbindungen, Bluetooth, Computer im selben WLAN – und Ziele mit lokaler
 * IP-Adresse ([isLocalLiteral]), etwa ein Node im eigenen Netz; die verlassen das LAN nicht.
 *
 * Eingestellt wird je Gerät (ProxySettings, eigene Datei – nicht im Backup und nicht im Abgleich der eigenen Geräte).
 */
object NetProxy {
    private val _config = MutableStateFlow<ProxyConfig?>(null)

    /** Eingestellter Proxy (null = direkt); jede Änderung trennt die Verbindungen zu den Nodes (AppContainer). */
    val config: StateFlow<ProxyConfig?> = _config.asStateFlow()

    val current: ProxyConfig? get() = _config.value

    fun update(config: ProxyConfig?) {
        installAuthenticator()
        _config.value = config
        if (config == null) LocalSocks.stop()
    }

    /** Proxy für eine Verbindung zu [host]: null = direkt (kein Proxy oder lokales Ziel). */
    fun forHost(host: String, config: ProxyConfig? = current): ProxyConfig? = config?.takeUnless { isLocalLiteral(host) }

    /**
     * URL öffnen – über den Proxy, wenn einer eingestellt ist: durch die lokale Weiche [LocalSocks], die über [connect]
     * weiterreicht. Ohne Proxy wie bisher (`openConnection()`, also mit dem Proxy aus den Android-WLAN-Einstellungen, falls
     * dort einer steht).
     */
    fun open(url: URL, config: ProxyConfig? = current): URLConnection {
        forHost(url.host.orEmpty(), config) ?: return url.openConnection()
        return url.openConnection(LocalSocks.proxy())
    }

    /** Für Bibliotheken, die einen java.net.Proxy nehmen (osmdroid): die lokale Weiche; null = kein Proxy eingestellt. */
    fun javaProxy(): Proxy? = if (current != null) LocalSocks.proxy() else null

    /**
     * TCP-Verbindung zu [host]:[port] durch den Proxy [config]; danach ist der Socket ein Tunnel zum Ziel. [timeoutMs] gilt für
     * den Aufbau zum Proxy und für jede Antwort im Handschlag; danach steht soTimeout wieder auf 0 (der Aufrufer setzt seinen).
     */
    fun connect(config: ProxyConfig, host: String, port: Int, timeoutMs: Int): Socket {
        if (!ProxyConfig.validHost(config.host) || config.port !in 1..65535) {
            throw ProxyException(ProxyFailure.UNREACHABLE, "Proxy ${config.label}: Adresse ungültig")
        }
        if (!ProxyConfig.validCredential(config.user) || !ProxyConfig.validCredential(config.password)) {
            throw ProxyException(ProxyFailure.AUTH_FAILED, "Proxy ${config.label}: Zugangsdaten ungültig")
        }
        val socket = openToProxy(config, timeoutMs)
        try {
            socket.soTimeout = timeoutMs
            when (config.type) {
                ProxyType.SOCKS5 -> socks5(socket, config, host, port)
                ProxyType.HTTP -> httpConnect(socket, config, host, port)
            }
            socket.soTimeout = 0
            return socket
        } catch (e: ProxyException) {
            runCatching { socket.close() }
            throw e
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw ProxyException(ProxyFailure.PROTOCOL, "Proxy ${config.label}: ${e.message}", e)
        }
    }

    private fun openToProxy(config: ProxyConfig, timeoutMs: Int): Socket {
        val addresses = try {
            InetAddress.getAllByName(config.host)
        } catch (e: IOException) {
            throw ProxyException(ProxyFailure.UNREACHABLE, "Proxy ${config.label}: Adresse unbekannt", e)
        }
        var last: Exception? = null
        for (address in addresses) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, config.port), timeoutMs)
                socket.tcpNoDelay = true
                return socket
            } catch (e: Exception) {
                runCatching { socket.close() }
                last = e
            }
        }
        throw ProxyException(ProxyFailure.UNREACHABLE, "Proxy ${config.label} nicht erreichbar: ${last?.message}", last)
    }

    // ---------------------------------------------------------------- SOCKS5

    private fun socks5(socket: Socket, config: ProxyConfig, host: String, port: Int) {
        val out = socket.getOutputStream()
        val inp = socket.getInputStream()
        // Begrüßung: ohne Anmeldung, mit Benutzername/Passwort nur, wenn eingetragen.
        out.write(if (config.hasAuth) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
        out.flush()
        val hello = readExactly(inp, 2)
        if (hello[0].toInt() != 5) throw ProxyException(ProxyFailure.PROTOCOL, "Proxy ${config.label} spricht kein SOCKS5")
        when (hello[1].toInt() and 0xff) {
            0 -> Unit
            2 -> {
                if (!config.hasAuth) throw ProxyException(ProxyFailure.AUTH_REQUIRED, "Proxy ${config.label} verlangt eine Anmeldung")
                val u = config.user.toByteArray(Charsets.UTF_8)
                val p = config.password.toByteArray(Charsets.UTF_8)
                if (u.size > 255 || p.size > 255) throw ProxyException(ProxyFailure.AUTH_FAILED, "Nutzername oder Passwort zu lang")
                out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                out.flush()
                val status = readExactly(inp, 2)
                if (status[1].toInt() != 0) throw ProxyException(ProxyFailure.AUTH_FAILED, "Proxy ${config.label}: Anmeldung abgelehnt")
            }
            0xff -> throw ProxyException(
                if (config.hasAuth) ProxyFailure.AUTH_FAILED else ProxyFailure.AUTH_REQUIRED,
                "Proxy ${config.label} nimmt keine der Anmeldearten an",
            )
            else -> throw ProxyException(ProxyFailure.PROTOCOL, "Proxy ${config.label}: unbekannte Anmeldeart")
        }
        out.write(byteArrayOf(5, 1, 0) + socksAddress(host) + byteArrayOf((port shr 8).toByte(), port.toByte()))
        out.flush()
        val reply = readExactly(inp, 4)
        if (reply[0].toInt() != 5) throw ProxyException(ProxyFailure.PROTOCOL, "Proxy ${config.label}: ungültige Antwort")
        val code = reply[1].toInt() and 0xff
        // Gebundene Adresse überlesen – erst danach beginnt der Tunnel.
        val skip = when (reply[3].toInt()) {
            1 -> 4
            4 -> 16
            3 -> readExactly(inp, 1)[0].toInt() and 0xff
            else -> throw ProxyException(ProxyFailure.PROTOCOL, "Proxy ${config.label}: unbekannte Adressart")
        }
        readExactly(inp, skip + 2)
        if (code != 0) throw ProxyException(ProxyFailure.TARGET_FAILED, "Proxy ${config.label}: ${socksReason(code)} ($host:$port)")
    }

    /** Ziel für die SOCKS5-Anfrage: IP-Adressen als solche, alles andere als Name (DNS beim Proxy). */
    private fun socksAddress(host: String): ByteArray {
        ipLiteral(host)?.let { ip -> return byteArrayOf(if (ip.size == 4) 1 else 4) + ip }
        val name = host.toByteArray(Charsets.US_ASCII)
        if (name.isEmpty() || name.size > 255) throw ProxyException(ProxyFailure.TARGET_FAILED, "Ungültiger Rechnername")
        return byteArrayOf(3, name.size.toByte()) + name
    }

    private fun socksReason(code: Int): String = when (code) {
        1 -> "Fehler im Proxy"
        2 -> "Regeln des Proxys verbieten das Ziel"
        3 -> "Netz nicht erreichbar"
        4 -> "Ziel nicht erreichbar"
        5 -> "Ziel lehnt ab"
        6 -> "Zeit abgelaufen"
        7 -> "Befehl nicht unterstützt"
        8 -> "Adressart nicht unterstützt"
        else -> "Fehler $code"
    }

    // ---------------------------------------------------------------- HTTP CONNECT

    private fun httpConnect(socket: Socket, config: ProxyConfig, host: String, port: Int) {
        val target = "${if (':' in host) "[$host]" else host}:$port"
        val request = buildString {
            append("CONNECT ").append(target).append(" HTTP/1.1\r\n")
            append("Host: ").append(target).append("\r\n")
            if (config.hasAuth) {
                val token = Base64.getEncoder().encodeToString("${config.user}:${config.password}".toByteArray(Charsets.UTF_8))
                append("Proxy-Authorization: Basic ").append(token).append("\r\n")
            }
            append("\r\n")
        }
        val out = socket.getOutputStream()
        out.write(request.toByteArray(Charsets.ISO_8859_1))
        out.flush()
        val head = readHead(socket.getInputStream())
        val status = Regex("""^HTTP/1\.[01] (\d{3})""").find(head)?.groupValues?.get(1)?.toInt()
            ?: throw ProxyException(ProxyFailure.PROTOCOL, "Proxy ${config.label} spricht kein HTTP")
        when {
            status in 200..299 -> Unit
            status == 407 -> throw ProxyException(
                if (config.hasAuth) ProxyFailure.AUTH_FAILED else ProxyFailure.AUTH_REQUIRED,
                "Proxy ${config.label}: Anmeldung ${if (config.hasAuth) "abgelehnt" else "verlangt"}",
            )
            else -> throw ProxyException(ProxyFailure.TARGET_FAILED, "Proxy ${config.label}: HTTP $status ($target)")
        }
    }

    /** Statuszeile und Kopfzeilen bis zur Leerzeile – byteweise, damit nichts vom Tunnel verloren geht. */
    private fun readHead(inp: InputStream): String {
        val buf = ByteArrayOutputStream()
        var tail = 0
        while (true) {
            val b = inp.read()
            if (b < 0) throw IOException("Proxy hat die Verbindung geschlossen")
            buf.write(b)
            tail = (tail shl 8) or b // die letzten vier Bytes
            if (tail == HEAD_END) break
            if (buf.size() > MAX_HEAD) throw IOException("Antwort des Proxys zu lang")
        }
        return buf.toString(Charsets.ISO_8859_1.name())
    }

    private fun readExactly(inp: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(b, off, n - off)
            if (r < 0) throw IOException("Proxy hat die Verbindung geschlossen")
            off += r
        }
        return b
    }

    // ---------------------------------------------------------------- Adressen

    /** IPv4- oder IPv6-Literal als Bytes, sonst null – ohne DNS (Namen bleiben Namen). */
    fun ipLiteral(host: String): ByteArray? {
        val h = host.removeSurrounding("[", "]")
        if (IPV4.matches(h)) {
            val parts = h.split('.').map { it.toInt() }
            if (parts.any { it > 255 }) return null
            return ByteArray(4) { parts[it].toByte() }
        }
        if (':' !in h || h.any { !(it.isLetterOrDigit() || it == ':' || it == '.' || it == '%') }) return null
        if (h.any { it.isLetter() && it.lowercaseChar() !in 'a'..'f' }) return null
        // Ein Literal mit „:“ löst InetAddress nicht über DNS auf.
        return runCatching { InetAddress.getByName(h).address }.getOrNull()?.takeIf { it.size == 16 || it.size == 4 }
    }

    /**
     * Lokales Ziel, das ohne Proxy erreichbar bleibt: „localhost“ und IP-Adressen aus Loopback, privaten Netzen (RFC 1918,
     * fc00::/7), Link-local und dem Bereich für Carrier-NAT bzw. VPNs wie Tailscale (100.64.0.0/10). Namen zählen nie als lokal.
     */
    fun isLocalLiteral(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) return true
        val ip = ipLiteral(host) ?: return false
        val b = ip.map { it.toInt() and 0xff }
        if (ip.size == 4) return isLocalV4(b)
        // IPv4 in IPv6 (::ffff:a.b.c.d)
        if (b.subList(0, 10).all { it == 0 } && b[10] == 0xff && b[11] == 0xff) return isLocalV4(b.subList(12, 16))
        return (b.subList(0, 15).all { it == 0 } && b[15] == 1) || // ::1
            (b[0] and 0xfe) == 0xfc || // fc00::/7
            (b[0] == 0xfe && (b[1] and 0xc0) == 0x80) // fe80::/10
    }

    private fun isLocalV4(b: List<Int>): Boolean =
        b[0] == 127 || b[0] == 10 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) ||
            (b[0] == 169 && b[1] == 254) || (b[0] == 100 && b[1] in 64..127)

    // ---------------------------------------------------------------- Anmeldung für HttpURLConnection

    @Volatile
    private var authenticatorInstalled = false

    /**
     * Javas SOCKS-Socket fragt die Zugangsdaten der lokalen Weiche ([LocalSocks]) beim globalen Authenticator ab. Er nennt
     * nur sie und nur der Weiche – die echten Zugangsdaten des Proxys verlassen [connect] nie, an Webserver geht nichts.
     */
    private fun installAuthenticator() {
        if (authenticatorInstalled) return
        synchronized(this) {
            if (authenticatorInstalled) return
            Authenticator.setDefault(ProxyAuthenticator)
            authenticatorInstalled = true
        }
    }

    internal object ProxyAuthenticator : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? =
            if (current == null) null else LocalSocks.credentials(requestingProtocol, requestingHost, requestingPort)
    }

    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    private const val MAX_HEAD = 16 * 1024

    /** „\r\n\r\n“ */
    private const val HEAD_END = 0x0d0a0d0a
}
