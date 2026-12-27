package eu.threedns.meshup.integrations

import eu.threedns.meshup.net.NetProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException

/** Adresse eines eigenen Servers (3DNS Music, KI), wie sie jemand eintippt oder aus dem Browser kopiert. */
object ServerUrl {
    /** Was am Ende einer kopierten Adresse stehen kann und nicht zum Server gehört. */
    private val TAILS = listOf("/chat/completions", "/models", "/api/v1", "/v1", "/api")

    /**
     * Grundadresse ohne Schrägstrich am Ende: „music.example.org/“ → „https://music.example.org“, „https://ki.example/v1“ →
     * „https://ki.example“ (die Pfade hängt der jeweilige Client an). null = keine brauchbare https-Adresse: Klartext-HTTP lässt
     * Android nicht zu, und das Token ginge sonst offen durchs Netz.
     */
    fun normalize(input: String): String? {
        val typed = input.trim()
        if (typed.isEmpty() || typed.any { it.isWhitespace() }) return null
        val full = if ("://" in typed) typed else "https://$typed"
        val uri = try {
            URI(full)
        } catch (e: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return null
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
        var path = uri.rawPath.orEmpty().trimEnd('/')
        // „…/v1/chat/completions“ hat zwei solche Teile; mehr als ein paar Runden braucht es nie.
        repeat(TAILS.size) {
            val tail = TAILS.firstOrNull { path.endsWith(it, ignoreCase = true) } ?: return@repeat
            path = path.dropLast(tail.length).trimEnd('/')
        }
        val port = if (uri.port in 1..65535 && uri.port != 443) ":${uri.port}" else ""
        return "https://${host.lowercase()}$port$path"
    }

    /** Nur der Name des Servers, für Anzeigen. */
    fun label(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url
}

/** Warum eine Anfrage an einen eigenen Server scheiterte – für den passenden Text auf der Seite. */
enum class ServerFailure {
    /** Keine Verbindung (Netz, Name, Zertifikat, Zeitlimit). */
    UNREACHABLE,

    /** 401/403: Token fehlt, ist falsch oder darf das nicht. */
    DENIED,

    /** 429/503: Kontingent verbraucht bzw. gerade ausgelastet. */
    BUSY,

    /** Weiterleitung: Die Adresse stimmt nicht (mehr) – das Token wird nicht hinterhergeschickt. */
    MOVED,

    /** Der Server antwortet, aber nicht so, wie es dieser Dienst täte. */
    UNEXPECTED,
}

/** [detail]: Status, Ziel der Weiterleitung bzw. Text des Servers – nie das Token. */
class ServerException(val failure: ServerFailure, val detail: String = "", val retryAfterMs: Long = 0) :
    IOException("$failure${if (detail.isEmpty()) "" else ": $detail"}")

/**
 * Anfragen an einen eigenen Server mit Token (`Authorization: Bearer …`): über den Proxy der App, ohne Weiterleitungen (das Token
 * ginge sonst an einen fremden Server) und mit Obergrenze für die Antwort. Ein Abbruch der Coroutine schließt die Verbindung.
 */
class ServerApi(private val base: String, private val token: String, private val readTimeoutMs: Int = 15_000) {
    class Answer(val bytes: ByteArray, val contentType: String) {
        val text: String get() = bytes.decodeToString()
    }

    suspend fun get(path: String, accept: String = "application/json", limit: Int = MAX_JSON): Answer = request("GET", path, null, accept, limit)

    suspend fun postJson(path: String, body: String): Answer = request("POST", path, body.encodeToByteArray(), "application/json", MAX_JSON)

    /**
     * Datei nach [target] laden, höchstens [limit] Bytes. [wanted] entscheidet nach den Kopfzeilen (Länge in Bytes, −1 = unbekannt),
     * ob sie überhaupt geladen wird – sonst false, ohne den Inhalt zu lesen. [onProgress]: geladene Bytes und Länge.
     */
    suspend fun download(
        path: String,
        accept: String,
        target: File,
        limit: Long,
        wanted: (Long) -> Boolean = { true },
        onProgress: (Long, Long) -> Unit,
    ): Boolean = exchange("GET", path, null, accept) { connection ->
        val length = connection.contentLengthLong
        if (!wanted(length)) return@exchange false
        if (length > limit) throw ServerException(ServerFailure.UNEXPECTED, "mehr als $limit Bytes")
        var done = 0L
        connection.inputStream.use { input ->
            target.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    done += n
                    if (done > limit) throw ServerException(ServerFailure.UNEXPECTED, "mehr als $limit Bytes")
                    out.write(buffer, 0, n)
                    onProgress(done, length)
                }
            }
        }
        // Abgebrochen übertragen: lieber gar keine Datei als eine halbe.
        if (done == 0L || length in (done + 1)..Long.MAX_VALUE) throw ServerException(ServerFailure.UNREACHABLE, "$done von $length Bytes")
        true
    }

    private suspend fun request(method: String, path: String, body: ByteArray?, accept: String, limit: Int): Answer =
        exchange(method, path, body, accept) { connection ->
            Answer(connection.inputStream.use { it.readUpTo(limit) }, connection.contentType.orEmpty().lowercase())
        }

    /** Eine Anfrage; [read] liest die Antwort (nur bei Status 2xx). */
    private suspend fun <T> exchange(
        method: String,
        path: String,
        body: ByteArray?,
        accept: String,
        read: (HttpURLConnection) -> T,
    ): T = withContext(Dispatchers.IO) {
        val connection = try {
            NetProxy.open(URI(base + path).toURL()) as HttpURLConnection
        } catch (e: Exception) {
            throw ServerException(ServerFailure.UNREACHABLE, e.message.orEmpty())
        }
        // Lesen blockiert: Beim Abbruch die Verbindung schließen, sonst liefe die Anfrage bis zum Zeitlimit weiter.
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                runCatching { connection.disconnect() }
            }
        }
        try {
            connection.requestMethod = method
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "MeshUp")
            connection.setRequestProperty("Accept", accept)
            if (token.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw failure(connection, status)
            read(connection)
        } catch (e: ServerException) {
            throw e
        } catch (e: IOException) {
            // Abgebrochen heißt abgebrochen, nicht „nicht erreichbar“.
            ensureActive()
            throw ServerException(ServerFailure.UNREACHABLE, e.message ?: e.javaClass.simpleName)
        } finally {
            watcher.cancel()
        }
    }

    private fun failure(connection: HttpURLConnection, status: Int): ServerException {
        val retry = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0, 3600)?.times(1000) ?: 0
        return when (status) {
            in 300..399 -> ServerException(ServerFailure.MOVED, connection.getHeaderField("Location").orEmpty().take(200))
            401, 403 -> ServerException(ServerFailure.DENIED, "HTTP $status")
            429, 503 -> ServerException(ServerFailure.BUSY, "HTTP $status", retry)
            else -> ServerException(ServerFailure.UNEXPECTED, "HTTP $status")
        }
    }

    private fun InputStream.readUpTo(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > limit) throw ServerException(ServerFailure.UNEXPECTED, "mehr als $limit Bytes")
            out.write(buffer, 0, n)
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        const val MAX_JSON = 2 * 1024 * 1024
    }
}
