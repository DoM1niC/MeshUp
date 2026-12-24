package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.NetLoginField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Formular eines user_input-Schritts: Pflicht- und Kann-Felder (Muster lässt Leer zu), Prüfung nach dem Muster. */
class LoginFieldsTest {

    private fun field(id: String, pattern: String? = null, type: String = "text") = NetLoginField(id = id, type = type, name = id, pattern = pattern)

    @Test
    fun optionalOnlyWhenThePatternAllowsEmpty() {
        assertFalse("ohne Muster Pflicht (wie bisher)", LoginFields.optional(field("a")))
        assertFalse("Muster ohne Leer", LoginFields.optional(field("phone", "^\\+?[0-9 ]{6,}$")))
        assertTrue("Wiederherstellungsschlüssel bei Matrix", LoginFields.optional(field("recovery_key", "^(|-|.{8,})$")))
        assertFalse("unlesbares Muster: Pflicht", LoginFields.optional(field("x", "(")))
    }

    @Test
    fun choiceTakesOneOfTheOptions() {
        // Discord: Weg der Zwei-Faktor-Anmeldung.
        val sms = "Text me a code"
        val app = "Use my authenticator app"
        val method = NetLoginField(id = "mfa_method", type = "select", name = "Verification Method", options = listOf(sms, app))
        assertTrue(LoginFields.choice(method))
        assertFalse(LoginFields.choice(field("mfa_totp_code", type = "2fa_code")))
        assertFalse("Pflicht", LoginFields.ready(listOf(method), emptyMap()))
        assertFalse("nur die genannten Werte", LoginFields.ready(listOf(method), mapOf("mfa_method" to "123456")))
        assertTrue(LoginFields.ready(listOf(method), mapOf("mfa_method" to app)))
        assertTrue("zwei Möglichkeiten: nichts vorbelegt", LoginFields.initial(listOf(method, field("a"))).isEmpty())
        assertEquals(mapOf("mfa_method" to app), LoginFields.initial(listOf(method.copy(options = listOf(app)), field("a"))))
    }

    @Test
    fun readyWithEmptyOptionalField() {
        // Matrix: erst Matrix-ID und Passwort (beide Pflicht), danach der Wiederherstellungsschlüssel (Kann-Feld).
        val login = listOf(field("user", "^@[^:]+:.+$", "username"), field("password", type = "password"))
        assertFalse(LoginFields.ready(login, mapOf("user" to "@dom:3dns.eu")))
        assertFalse("Matrix-ID passt nicht", LoginFields.ready(login, mapOf("user" to "dom", "password" to "x")))
        assertTrue(LoginFields.ready(login, mapOf("user" to "@dom:3dns.eu", "password" to "geheim")))
        val recovery = listOf(field("recovery_key", "^(|-|.{8,})$", "password"))
        assertTrue("leer = überspringen", LoginFields.ready(recovery, emptyMap()))
        assertTrue("„-“ wie bei älteren Apps", LoginFields.ready(recovery, mapOf("recovery_key" to "-")))
        assertFalse("zu kurz", LoginFields.ready(recovery, mapOf("recovery_key" to "abc")))
        assertTrue(LoginFields.ready(recovery, mapOf("recovery_key" to "EsTc LW2K PGiF wKEA")))
    }
}
