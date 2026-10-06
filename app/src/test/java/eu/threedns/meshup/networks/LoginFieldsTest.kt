package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.NetLoginField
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
