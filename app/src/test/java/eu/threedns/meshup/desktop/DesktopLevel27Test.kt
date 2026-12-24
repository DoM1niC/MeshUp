package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.mesh.protocol.NetLoginDisplay
import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.NetLoginFlow
import eu.threedns.meshup.mesh.protocol.NetNetwork
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.Networks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/** Stufe 27: in einem Netz anmelden am Computer (QR-Code für die Handy-App des Netzes). */
class DesktopLevel27Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private val texts = object : TextSource {
        override fun get(id: Int, vararg args: Any): String = when (id) {
            R.string.net_login_flow_qr -> "QR-Code"
            R.string.net_login_flow_qr_text -> "Zum Scannen mit dem Handy"
            R.string.net_login_flow_web -> "Im Browser anmelden"
            R.string.net_login_qr_signal -> "In Signal: Verknüpfte Geräte"
            R.string.net_login_field_phone -> "Telefonnummer"
            R.string.net_state_connected -> "Verbunden"
            R.string.net_login_option_authenticator -> "Code aus der Authenticator-App"
            else -> "?$id"
        }

        override fun plural(id: Int, count: Int, vararg args: Any): String = "?"
    }

    private val bridge = BridgeEntity(key = "b".repeat(64), name = "Meine Bridge", ownerAccount = "a".repeat(64), pairedAt = 1, connected = true, createdAt = 0)

    @Test
    fun level27OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 27)
        assertEquals(27, DesktopNetLogin.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 27)
        assertTrue(compat.contains("netLogin: 27,"))
        assertTrue(compat.contains("const LEVEL_27 = 'netLogins netLoginStart netLoginSubmit netLoginClose';"))
        assertTrue(api.contains("DesktopNetLogin.REQUEST -> netLoginsJson()"))
        assertTrue(DesktopNetLogin.eventWanted(27))
        assertFalse(DesktopNetLogin.eventWanted(26))
    }

    @Test
    fun networksWithFlowsAndLogins() {
        val signal = NetNetwork("signal", "Signal", listOf(NetLoginFlow("qr", "QR", "Scan a QR code")))
        val linkedin = NetNetwork("linkedin", "LinkedIn", listOf(NetLoginFlow("cookies", "Cookies")))
        val login = NetLoginEntity(bridgeKey = bridge.key, loginId = "u1", network = "signal", remoteName = "+49 170", state = "CONNECTED", updatedAt = 0)
        val json = DesktopNetLogin.json(
            listOf(DesktopNetLogin.Entry(bridge, true, signal, listOf(login)), DesktopNetLogin.Entry(bridge, false, linkedin, emptyList())),
            emptyMap(),
            texts,
            now = 1000,
        )
        val nets = json["networks"]!!.jsonArray
        val s = nets[0].jsonObject
        assertEquals("signal", s.str("network"))
        assertEquals(true, s.bool("online"))
        val flow = s["flows"]!!.jsonArray[0].jsonObject
        assertEquals("QR-Code", flow.str("name"))
        assertEquals(false, flow.bool("phoneOnly"))
        val l = s["logins"]!!.jsonArray[0].jsonObject
        assertEquals("+49 170", l.str("name"))
        assertEquals("connected", l.str("status"))
        assertEquals("Verbunden", l.str("statusText"))
        // LinkedIn per Cookies geht nur am Handy (Web-Ansicht), die Bridge ist hier nicht erreichbar.
        val li = nets[1].jsonObject
        assertEquals(false, li.bool("online"))
        assertEquals(true, li["flows"]!!.jsonArray[0].jsonObject.bool("phoneOnly"))
        assertTrue(DesktopNetLogin.phoneOnly("snapchat", "cookies"))
        assertTrue(DesktopNetLogin.phoneOnly("matrix", "sso"))
        assertFalse(DesktopNetLogin.phoneOnly("matrix", "password"))
        assertFalse(DesktopNetLogin.phoneOnly("telegram", "phone"))
    }

    @Test
    fun qrStepCarriesSvgAndHowTo() {
        val step = Payload.NetLoginStep(
            process = "p1", type = "display_and_wait", network = "signal", flow = "qr", step = "fi.mau.signal.login.qr",
            display = NetLoginDisplay("qr", "sgnl://linkdevice?uuid=abc&pub_key=xyz", expiresAt = 5000),
        )
        val view = Networks.LoginView("signal", "qr", step, process = "p1")
        val json = DesktopNetLogin.json(emptyList(), mapOf(bridge.key to view), texts, now = 0)
        val a = json["active"]!!.jsonArray[0].jsonObject
        assertEquals(bridge.key, a.str("bridge"))
        assertEquals("p1", a.str("process"))
        val s = a["step"]!!.jsonObject
        assertEquals("In Signal: Verknüpfte Geräte", s.str("how"))
        assertEquals(false, s.bool("phoneOnly"))
        val d = s["display"]!!.jsonObject
        assertEquals(5000L, d["expiresAt"]!!.jsonPrimitive.content.toLong())
        val qr = d.str("qr")!!
        assertTrue(qr.startsWith("data:image/svg+xml;base64,"))
        val svg = String(Base64.getDecoder().decode(qr.substringAfter(",")))
        assertTrue(svg.startsWith("<svg") && svg.contains("<path"))
    }

    @Test
    fun inputAndCookieSteps() {
        val input = Payload.NetLoginStep(
            process = "p2", type = "user_input", network = "telegram", flow = "phone",
            fields = listOf(NetLoginField("phone", type = "phone_number", name = "Phone number"), NetLoginField("pw", type = "password", name = "Password", pattern = ".*")),
        )
        val s = DesktopNetLogin.stepJson(input, "Telegram", texts)
        val fields = s["fields"] as JsonArray
        assertEquals("Telefonnummer", fields[0].jsonObject.str("name"))
        assertEquals(false, fields[0].jsonObject.bool("optional"))
        assertEquals("Password", fields[1].jsonObject.str("name"))
        assertEquals(true, fields[1].jsonObject.bool("optional"))
        assertNull(s.str("how"))
        assertNull("Textfelder ohne Auswahl", fields[0].jsonObject["options"]?.takeIf { it is JsonArray })
        // Auswahlfeld: Wert der Bridge und Text in der App-Sprache; Unbekanntes wie von der Bridge.
        val mfa = Payload.NetLoginStep(
            process = "p4", type = "user_input", network = "discord", flow = "machine",
            fields = listOf(NetLoginField("mfa_method", type = "select", name = "Verification Method", options = listOf("Use my authenticator app", "Carrier pigeon"))),
        )
        val options = (DesktopNetLogin.stepJson(mfa, "Discord", texts)["fields"] as JsonArray)[0].jsonObject["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("Use my authenticator app", "Carrier pigeon"), options.map { it.str("value") })
        assertEquals("Carrier pigeon", options[1].str("label"))
        assertEquals("Code aus der Authenticator-App", options[0].str("label"))
        val cookies = Payload.NetLoginStep(process = "p3", type = "cookies", network = "discord", flow = "token", url = "https://discord.com/login")
        assertEquals(true, DesktopNetLogin.stepJson(cookies, "Discord", texts).bool("phoneOnly"))
    }
}
