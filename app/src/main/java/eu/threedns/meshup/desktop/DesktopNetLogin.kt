package eu.threedns.meshup.desktop

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.mesh.protocol.NetNetwork
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.LoginFields
import eu.threedns.meshup.networks.NetLoginTexts
import eu.threedns.meshup.networks.NetStatus
import eu.threedns.meshup.networks.Networks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Base64

/**
 * Anmelden in einem Netz am Computer (Funktionsstufe 27) – vor allem für QR-Codes: Signal, WhatsApp, Telegram und Discord
 * zeigen ihn an, die Handy-App des Netzes scannt ihn; am selben Handy geht das nicht. Es sind dieselben Login-Vorgänge wie
 * in der App (Networks.logins, je Bridge einer): Handy und Computer sehen denselben Stand. Ohne Android, damit es sich
 * testen lässt; beantwortet wird in [DesktopApi], das Ereignis startet DesktopBridge.
 *
 * Anfragen:
 *  - `{t: "netLogins"}` → [json]: `{networks: […], active: […]}`
 *  - `{t: "netLoginStart", bridge, network, flow}` → `{}`; nur angebotene Wege ([phoneOnly] nicht)
 *  - `{t: "netLoginSubmit", bridge, process, input: {Feld-ID: Wert}}` → `{}` (Schritt `user_input`)
 *  - `{t: "netLoginClose", bridge}` → `{}`: abbrechen bzw. einen fertigen Vorgang vergessen (Networks.closeLogin)
 *
 * Ereignis `{t: "event", e: "netLogins", …}` wie die Antwort, gleich beim Verbinden und bei jeder Änderung – nur an Computer
 * ab Stufe [API] ([eventWanted]).
 *
 * Je Netz einer gekoppelten Bridge (`networks[]`): `bridge` (Schlüssel), `bridgeName`, `network`, `name`, `online` (Bridge
 * erreichbar und mit dem Gateway verbunden), `flows[]` (`id`, `name`, `text`, `phoneOnly`) und `logins[]` (`id`, `name`,
 * `status` = Kleinschreibung von [NetStatus.Kind], `statusText`). Laufende Vorgänge (`active[]`): `bridge`, `network`,
 * `name`, `flow`, `process`, `error` und `step` ([stepJson]).
 */
internal object DesktopNetLogin {
    /** Ab dieser Stufe des Handys gibt es Anfragen und Ereignis (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 27

    const val REQUEST = "netLogins"
    const val START = "netLoginStart"
    const val SUBMIT = "netLoginSubmit"
    const val CLOSE = "netLoginClose"
    const val EVENT = "netLogins"

    /** Schritte, die der Computer selbst zeigt. Cookies (Web-Ansicht des Netzes) und WebAuthn gehen nur am Handy. */
    private val SHOWN = setOf("display_and_wait", "user_input", "complete", "error", "cancelled")

    /** Bekommt dieser Computer ([remoteApi] aus seiner Info im Handshake) das Ereignis? */
    fun eventWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    /** Ein Netz einer gekoppelten Bridge mit ihren Logins darin; [reachable] = das Gateway ist gerade verbunden. */
    class Entry(val bridge: BridgeEntity, val reachable: Boolean, val network: NetNetwork, val logins: List<NetLoginEntity>)

    /** Geht dieser Weg nur am Handy (Web-Anmeldung des Netzes)? */
    fun phoneOnly(network: String, flow: String): Boolean = NetLoginTexts.phoneOnly(network, flow)

    fun json(entries: List<Entry>, views: Map<String, Networks.LoginView>, texts: TextSource, now: Long): JsonObject {
        val names = entries.associate { (it.bridge.key to it.network.id) to it.network.displayName }
        return obj(
            "networks" to JsonArray(entries.map { networkJson(it, texts, now) }),
            "active" to JsonArray(
                views.map { (bridge, v) ->
                    val name = names[bridge to v.network] ?: v.network
                    obj(
                        "bridge" to bridge,
                        "network" to v.network,
                        "name" to name,
                        "flow" to v.flow,
                        "process" to (v.process ?: v.step?.process),
                        "error" to v.error,
                        "step" to v.step?.let { stepJson(it, name, texts) },
                    )
                },
            ),
        )
    }

    private fun networkJson(e: Entry, texts: TextSource, now: Long): JsonObject {
        val n = e.network
        return obj(
            "bridge" to e.bridge.key,
            "bridgeName" to e.bridge.name,
            "network" to n.id,
            "name" to n.displayName,
            "online" to (e.reachable && e.bridge.connected),
            "flows" to JsonArray(
                n.loginFlows.map { f ->
                    val kind = NetLoginTexts.flowKind(n.id, f.id)
                    obj(
                        "id" to f.id,
                        "name" to (NetLoginTexts.labelRes(kind)?.let { texts.get(it) } ?: f.name.ifBlank { f.id }),
                        "text" to (NetLoginTexts.textRes(kind)?.let { texts.get(it, n.displayName) } ?: f.description),
                        "phoneOnly" to phoneOnly(n.id, f.id),
                    )
                },
            ),
            "logins" to JsonArray(
                e.logins.map { l ->
                    val status = NetStatus.of(l.state, l.stateError, l.phoneLastSeen, now)
                    val text = when (status.kind) {
                        NetStatus.Kind.PHONE_OFFLINE -> texts.get(NetLoginTexts.statusRes(status.kind), status.offlineDays)
                        NetStatus.Kind.ERROR -> texts.get(NetLoginTexts.statusRes(status.kind), l.stateMessage ?: l.stateError ?: l.state)
                        else -> texts.get(NetLoginTexts.statusRes(status.kind))
                    }
                    obj(
                        "id" to l.loginId,
                        "name" to (l.remoteName ?: l.remoteProfile ?: l.loginId),
                        "status" to status.kind.name.lowercase(),
                        "statusText" to text,
                    )
                },
            ),
        )
    }

    /**
     * Ein Schritt der Bridge für den Computer: `type`, `step`, `instructions` (der Bridge), `how` (Anleitung zum QR-Code in der
     * App-Sprache), `display` (`type` qr bzw. code, `data`, `expiresAt`, bei QR zusätzlich `qr` als SVG-Data-URL), `fields`
     * (`id`, `type`, `name`, `hint`, `pattern`, `optional`, bei Auswahlfeldern `options` mit `value` und `label`), `loginId` (fertig), `error` und `phoneOnly` (Cookies, WebAuthn).
     */
    fun stepJson(step: Payload.NetLoginStep, networkName: String, texts: TextSource): JsonObject {
        val display = step.display
        return obj(
            "type" to step.type,
            "step" to step.step,
            "instructions" to step.instructions,
            "how" to (if (display?.type == "qr") texts.get(NetLoginTexts.qrHowRes(step.network), networkName) else null),
            "display" to display?.let { d ->
                obj(
                    "type" to d.type,
                    "data" to d.data,
                    "expiresAt" to d.expiresAt.takeIf { it > 0 },
                    "qr" to (if (d.type == "qr") d.data?.let(::qrSvg) else null),
                )
            },
            "fields" to JsonArray(
                step.fields.map { f ->
                    obj(
                        "id" to f.id,
                        "type" to f.type,
                        "name" to (NetLoginTexts.fieldRes(f)?.let { texts.get(it) } ?: f.name.ifBlank { f.id }),
                        "hint" to (f.description ?: NetLoginTexts.fieldHintRes(f)?.let { texts.get(it) }),
                        "pattern" to f.pattern?.takeIf { it.isNotBlank() },
                        "optional" to LoginFields.optional(f),
                        "options" to f.options.takeIf { it.isNotEmpty() }?.let { list ->
                            JsonArray(list.map { o -> obj("value" to o, "label" to (NetLoginTexts.optionRes(o)?.let { texts.get(it) } ?: o)) })
                        },
                    )
                },
            ),
            "loginId" to step.loginId,
            "error" to step.error?.let { obj("code" to it.code, "message" to it.message) },
            "phoneOnly" to (step.type !in SHOWN),
        )
    }

    /** QR-Code als SVG (Data-URL): je dunklem Modul ein Quadrat, schwarz auf weiß, ein Modul Rand. */
    fun qrSvg(data: String): String? = runCatching {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 1)
        val m = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 0, 0, hints)
        val path = StringBuilder()
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y)) path.append("M").append(x).append(',').append(y).append("h1v1h-1z")
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ${m.width} ${m.height}\" shape-rendering=\"crispEdges\">" +
            "<rect width=\"100%\" height=\"100%\" fill=\"#fff\"/><path fill=\"#000\" d=\"$path\"/></svg>"
        "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.toByteArray())
    }.getOrNull()
}
