package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.NetError
import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.NetLoginFieldSource
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bridge-Link 1.11 (cookielogin.v1): Cookie-Login in NetLoginStep und NetLoginField – neue Felder alle optional mit
 * Standardwert, Feldnamen wie im Bridge-Link, ältere Gateways und ältere Apps verstehen sich weiter.
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class NetCookieLoginPayloadTest {

    private fun roundTrip(p: Payload): Payload = Codec.decodePayload(Codec.encodePayload(p))

    private fun text(p: Payload) = String(Codec.encodePayload(p), Charsets.ISO_8859_1)

    /** So schickt die Bridge den Cookie-Schritt von Snapchat (Beispiel; netzneutral gebaut). */
    private val snapchat = Payload.NetLoginStep(
        process = "p1",
        type = "cookies",
        network = "snapchat",
        flow = "cookies",
        step = "eu.threedns.meshup.snapchat.cookies",
        instructions = "Log in to Snapchat Web",
        fields = listOf(
            NetLoginField(
                id = "session",
                type = "cookie",
                name = "Session",
                required = true,
                pattern = "^.+$",
                sources = listOf(
                    NetLoginFieldSource("cookie", "__Host-sc-a-auth-session", cookieDomain = "www.snapchat.com"),
                    NetLoginFieldSource("local_storage", "sc-session"),
                ),
            ),
            NetLoginField(
                id = "bearer",
                type = "cookie",
                name = "Bearer",
                sources = listOf(NetLoginFieldSource("request_header", "Authorization", requestUrlRegex = "^https://web\\.snapchat\\.com/.*")),
            ),
        ),
        url = "https://accounts.snapchat.com/accounts/v2/login?continue=https%3A%2F%2Fwww.snapchat.com%2Fweb",
        userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36",
        waitForUrl = "^https://www\\.snapchat\\.com/web",
        extractJs = "new Promise(r => r({}))",
        hidden = false,
    )

    @Test
    fun cookieStepSurvivesTheRoundTrip() {
        assertEquals(snapchat, roundTrip(snapchat))
        val hidden = snapchat.copy(hidden = true, extractJs = null)
        assertEquals(hidden, roundTrip(hidden))
        val submit = Payload.NetLoginSubmit("p1", cookies = mapOf("session" to "abc=def", "bearer" to "Bearer x"))
        assertEquals(submit, roundTrip(submit))
    }

    /** Die CBOR-Schlüssel sind die Feldnamen des Bridge-Links (das Gateway übernimmt sie ohne Umbenennung). */
    @Test
    fun fieldNamesMatchTheBridgeLink() {
        val t = text(snapchat.copy(hidden = true))
        for (key in listOf("userAgent", "waitForUrl", "extractJs", "hidden", "required", "sources", "cookieDomain", "requestUrlRegex", "local_storage")) {
            assertTrue(key, t.contains(key))
        }
    }

    /**
     * Ohne die neuen Felder ist die Kodierung genau die bisherige (Standardwerte fehlen, encodeDefaults = false) – die
     * Vektoren für das Gateway (relay/test/vectors/kotlin.json) bleiben gleich.
     */
    @Test
    fun defaultsAreNotEncoded() {
        val step = Payload.NetLoginStep(
            "p1",
            "user_input",
            "whatsapp",
            "phone",
            fields = listOf(NetLoginField("phone_number", "phone_number", "Telefonnummer", pattern = "^\\+[0-9]+$")),
        )
        val t = text(step)
        for (key in listOf("userAgent", "waitForUrl", "extractJs", "hidden", "required", "sources")) assertFalse(key, t.contains(key))
        val legacy = Cbor { ignoreUnknownKeys = true }.encodeToByteArray(LegacyLogin.serializer(), LegacyLogin.Step("p1", "user_input", "whatsapp", "phone", fields = listOf(LegacyField("phone_number", "phone_number", "Telefonnummer", pattern = "^\\+[0-9]+$"))))
        assertEquals(legacy.toList(), Codec.encodePayload(step).toList())
    }

    /** Älteres Gateway (ohne 1.11): Der Schritt kommt ohne die neuen Felder – Standardwerte, nur „von Hand“ möglich. */
    @Test
    fun olderGatewayStepsDecodeWithDefaults() {
        val old = Cbor { ignoreUnknownKeys = true }.encodeToByteArray(
            LegacyLogin.serializer(),
            LegacyLogin.Step("p1", "cookies", "snapchat", "cookies", fields = listOf(LegacyField("session", "cookie", "Session")), url = "https://www.snapchat.com/web"),
        )
        val step = Codec.decodePayload(old) as Payload.NetLoginStep
        assertEquals("https://www.snapchat.com/web", step.url)
        assertNull(step.userAgent)
        assertNull(step.waitForUrl)
        assertNull(step.extractJs)
        assertFalse(step.hidden)
        val f = step.fields.single()
        assertFalse(f.required)
        assertTrue(f.sources.isEmpty())
    }

    /** Ältere App: Sie überliest die neuen Felder und zeigt wie bisher die Erklärung (Typ cookies). */
    @Test
    fun olderAppsIgnoreTheNewFields() {
        val legacy = Cbor { ignoreUnknownKeys = true }.decodeFromByteArray(LegacyLogin.serializer(), Codec.encodePayload(snapchat)) as LegacyLogin.Step
        assertEquals("cookies", legacy.type)
        assertEquals(snapchat.url, legacy.url)
        assertEquals(listOf("session", "bearer"), legacy.fields.map { it.id })
    }

    /**
     * Ältere Apps verlangen type und name an jedem Feld – fehlen sie, verwerfen sie den ganzen Schritt. Das Gateway muss sie
     * deshalb immer schreiben (bei Cookie-Feldern notfalls type „cookie“ und name = id); diese Version liest beides auch ohne.
     */
    @Test
    fun olderAppsNeedTypeAndName() {
        val bare = Codec.encodePayload(Payload.NetLoginStep("p1", "cookies", fields = listOf(NetLoginField("session", required = true))))
        try {
            Cbor { ignoreUnknownKeys = true }.decodeFromByteArray(LegacyLogin.serializer(), bare)
            org.junit.Assert.fail("Ohne type und name hätte die ältere App den Schritt nicht lesen dürfen")
        } catch (expected: kotlinx.serialization.SerializationException) {
            // So verhält sich eine ältere App: runCatching { Codec.decodePayload(…) } – verworfen.
        }
        assertEquals("session", (Codec.decodePayload(bare) as Payload.NetLoginStep).fields.single().id)
    }

    /** bridgev2 kennt für Cookie-Felder nur ID, Pflicht, Quellen und Muster – ohne type und name dekodiert es trotzdem. */
    @Test
    fun cookieFieldsWithoutTypeAndName() {
        val bare = Cbor { ignoreUnknownKeys = true }.encodeToByteArray(BareLogin.serializer(), BareLogin.Step("p1", "cookies", listOf(BareField("session", true))))
        val step = Codec.decodePayload(bare) as Payload.NetLoginStep
        val f = step.fields.single()
        assertEquals("session", f.id)
        assertEquals("", f.type)
        assertEquals("", f.name)
        assertTrue(f.required)
    }

    /**
     * Gegen die Testvektoren des Bridge-Links (relay/test/vectors/bridge-link.json, aus meshup-bridge): Jeder net.login und
     * net.login.submit dort lässt sich ohne unbekannte Felder als NetLoginStep bzw. NetLoginSubmit lesen – auch die
     * Cookie-Felder von 1.11, sobald die Datei sie enthält. Das Gateway reicht die Felder unter denselben Namen weiter.
     */
    @Test
    fun bridgeLinkVectorsFitThePayloads() {
        val file = java.io.File("../relay/test/vectors/bridge-link.json")
        if (!file.exists()) return
        val strict = kotlinx.serialization.json.Json { ignoreUnknownKeys = false }
        val vectors = strict.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonArray
        var seen = 0
        for (v in vectors) {
            val o = v as kotlinx.serialization.json.JsonObject
            val type = (o["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val body = ((o["decoded"] as? kotlinx.serialization.json.JsonObject)?.get("b") as? kotlinx.serialization.json.JsonObject) ?: continue
            when (type) {
                "net.login" -> strict.decodeFromJsonElement(Payload.NetLoginStep.serializer(), body).also { seen++ }
                "net.login.submit" -> strict.decodeFromJsonElement(Payload.NetLoginSubmit.serializer(), body).also { seen++ }
            }
        }
        assertTrue("net.login-Vektoren gefunden", seen >= 2)
    }

    @Test
    fun errorStepStillWorks() {
        val e = Payload.NetLoginStep("p1", "error", "snapchat", error = NetError("login_failed", "bad cookies"))
        assertEquals(e, roundTrip(e))
    }

    /** NetLoginStep und NetLoginField, wie sie eine ältere Version kannte (vor Bridge-Link 1.11). */
    @Serializable
    sealed class LegacyLogin {
        @Serializable
        @SerialName("net-login")
        data class Step(
            val process: String,
            val type: String,
            val network: String = "",
            val flow: String = "",
            val step: String? = null,
            val instructions: String? = null,
            val display: LegacyDisplay? = null,
            val fields: List<LegacyField> = emptyList(),
            @ByteString val webauthn: ByteArray? = null,
            val url: String? = null,
            val loginId: String? = null,
            val error: NetError? = null,
        ) : LegacyLogin()
    }

    /** Ein Schritt, wie ihn ein Gateway mit Feldern ohne type und name schicken kann. */
    @Serializable
    sealed class BareLogin {
        @Serializable
        @SerialName("net-login")
        data class Step(val process: String, val type: String, val fields: List<BareField> = emptyList()) : BareLogin()
    }

    @Serializable
    data class LegacyDisplay(val type: String, val data: String? = null, val expiresAt: Long = 0)

    @Serializable
    data class LegacyField(
        val id: String,
        val type: String,
        val name: String,
        val description: String? = null,
        val pattern: String? = null,
        val options: List<String> = emptyList(),
    )

    @Serializable
    data class BareField(val id: String, val required: Boolean = false)
}
