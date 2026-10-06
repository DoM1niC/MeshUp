package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.NetLoginField

/**
 * Regeln für das Formular eines `user_input`-Schritts einer Bridge (Bridge-Link `net.login`), ohne Android, damit sie
 * sich testen lassen. Das Formular selbst ist ui.networks.NetLoginScreen (InputStep).
 *
 * Pflicht oder nicht: `user_input`-Felder sind Pflicht. **Kann-Feld** ist eines, dessen (nicht leeres) Muster die leere
 * Eingabe zulässt – so sagt eine Bridge „darf leer bleiben“, ohne neues Feld im Bridge-Link (docs/bridge-link.md,
 * `fields[]`); erstes Beispiel ist der Wiederherstellungsschlüssel bei Matrix. Ältere Apps verlangen auch dort etwas;
 * die Bridge nimmt dann „-“ als leer.
 */
object LoginFields {
    /** Darf [f] leer bleiben? Ohne Muster oder bei unlesbarem Muster nicht. */
    fun optional(f: NetLoginField): Boolean {
        val pattern = f.pattern?.takeIf { it.isNotBlank() } ?: return false
        return runCatching { Regex(pattern).matches("") }.getOrDefault(false)
    }

    /** Muster der Bridge (Go-Regex, meist auch in Java gültig); ein unlesbares Muster prüft nichts. */
    fun matches(f: NetLoginField, value: String): Boolean {
        val pattern = f.pattern?.takeIf { it.isNotBlank() } ?: return true
        return runCatching { Regex(pattern).matches(value.trim()) }.getOrDefault(true)
    }

    /** Lässt sich absenden? Jedes Pflichtfeld ausgefüllt, jedes ausgefüllte Feld passt zu seinem Muster. */
    fun ready(fields: List<NetLoginField>, values: Map<String, String>): Boolean = fields.all { f ->
        val value = values[f.id].orEmpty()
        if (value.isBlank()) optional(f) else matches(f, value)
    }
}
